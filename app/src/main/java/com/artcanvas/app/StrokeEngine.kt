package com.artcanvas.app

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

enum class Symmetry { NONE, MIRROR, RADIAL }

/**
 * 획(stroke) 처리: 손떨림 보정 → 간격 보간 → 대칭/자 적용 → 점 찍기.
 * 일반 브러시/지우개는 strokeBmp 에 그린 뒤 끝날 때 레이어에 합성(불투명도 일정).
 * 손가락/흐림은 레이어에 직접 그린다.
 */
class StrokeEngine {
    lateinit var doc: Document
    lateinit var history: History

    var strokeBmp: Bitmap? = null
        private set
    private var strokeCanvas: Canvas? = null
    val dirty = RectF()

    var preset: BrushPreset = BrushLibrary.all[0]
    var color: Int = Color.BLACK
    var stabilizer = 3          // 0..20

    // 자
    var symmetry = Symmetry.NONE
    var symCount = 6
    val symCenter = PointF()
    var rulerOn = false
    val rulerA = PointF()
    val rulerB = PointF()

    var active = false
        private set
    var stylus = false

    private var sx = 0f; private var sy = 0f
    private var lastX = 0f; private var lastY = 0f; private var lastP = 1f
    private var rawX = 0f; private var rawY = 0f; private var rawP = 1f
    private var startX = 0f; private var startY = 0f
    private var sinceDab = 0f
    private var total = 0f
    private val dabs = ArrayList<FloatArray>()
    private var fullBefore: Bitmap? = null
    private var pickup: Bitmap? = null
    private var tmp: Bitmap? = null
    private val symBuf = FloatArray(2 * 64)

    val isDirect get() = preset.cat == ToolCat.SMUDGE || preset.cat == ToolCat.BLUR

    fun ensureBitmap() {
        val b = strokeBmp
        if (b == null || b.width != doc.width || b.height != doc.height) {
            b?.recycle()
            val nb = Bitmap.createBitmap(doc.width, doc.height, Bitmap.Config.ARGB_8888)
            strokeBmp = nb
            strokeCanvas = Canvas(nb)
        }
    }

    fun strokeCanvas(): Canvas {
        ensureBitmap(); return strokeCanvas!!
    }

    /** 미리보기/커밋 때 쓸 합성 모드 */
    fun compositeMode(layer: Layer): BlendMode = when {
        preset.cat == ToolCat.ERASER -> BlendMode.DST_OUT
        layer.alphaLock -> BlendMode.SRC_ATOP
        else -> BlendMode.SRC_OVER
    }

    // ------------------------------------------------------------ 입력

    fun begin(x: Float, y: Float, p: Float) {
        ensureBitmap()
        active = true
        dirty.setEmpty()
        dabs.clear()
        startX = x; startY = y
        sx = x; sy = y
        lastX = x; lastY = y; lastP = p
        rawX = x; rawY = y; rawP = p
        sinceDab = 0f; total = 0f
        if (isDirect) {
            val layer = doc.activeLayer()
            fullBefore = layer.bitmap.copy(Bitmap.Config.ARGB_8888, true)
            pickup?.recycle(); pickup = null
        }
        emitDab(x, y, p, 0f, 1f)
    }

    fun move(x: Float, y: Float, p: Float) {
        if (!active) return
        val q = applyRuler(x, y)
        rawX = q[0]; rawY = q[1]; rawP = p
        val k = 1f / (1f + stabilizer * 0.55f)
        sx += (rawX - sx) * k
        sy += (rawY - sy) * k
        segmentTo(sx, sy, p)
    }

    /** 획 종료 → 레이어에 반영하고 실행취소 기록 */
    fun end() {
        if (!active) return
        segmentTo(rawX, rawY, rawP)
        if (!isDirect && preset.taperEnd > 0f && preset.shape != DabShape.SPRAY && dabs.size > 1) {
            replayWithEndTaper()
        }
        if (isDirect) commitDirect() else {
            val layer = doc.activeLayer()
            commitStroke(preset.opacity, compositeMode(layer))
        }
        active = false
    }

    fun cancel() {
        if (!active) return
        active = false
        if (isDirect) {
            val fb = fullBefore
            if (fb != null) {
                val layer = doc.activeLayer()
                Canvas(layer.bitmap).drawBitmap(fb, 0f, 0f, Paints.src)
                layer.touch()
                fb.recycle()
            }
            fullBefore = null
        } else clearStroke()
    }

    fun clearStroke() {
        strokeBmp?.eraseColor(0)
        dirty.setEmpty()
    }

    // ------------------------------------------------------------ 내부

    private val ptmp = FloatArray(2)
    private fun applyRuler(x: Float, y: Float): FloatArray {
        if (!rulerOn) {
            ptmp[0] = x; ptmp[1] = y; return ptmp
        }
        var dx = rulerB.x - rulerA.x
        var dy = rulerB.y - rulerA.y
        val len = hypot(dx, dy)
        if (len < 1f) {
            ptmp[0] = x; ptmp[1] = y; return ptmp
        }
        dx /= len; dy /= len
        val t = (x - startX) * dx + (y - startY) * dy
        ptmp[0] = startX + dx * t
        ptmp[1] = startY + dy * t
        return ptmp
    }

    private fun spacingPx(p: Float): Float {
        var s = preset.size
        if (stylus && preset.pressureSize) s *= (preset.minRatio + (1 - preset.minRatio) * p).coerceAtLeast(0.2f)
        return (s * preset.spacing).coerceAtLeast(0.5f)
    }

    private fun segmentTo(tx: Float, ty: Float, tp: Float) {
        val dx = tx - lastX
        val dy = ty - lastY
        val len = hypot(dx, dy)
        if (len < 0.01f) return
        val sp = spacingPx(tp)
        var t = sp - sinceDab
        while (t <= len) {
            val f = t / len
            emitDab(lastX + dx * f, lastY + dy * f, lastP + (tp - lastP) * f, total + t, 1f)
            t += sp
        }
        sinceDab = len - (t - sp)
        total += len
        lastX = tx; lastY = ty; lastP = tp
    }

    private fun taperLen(v: Float) = (preset.size * 8f * v).coerceAtLeast(1f)

    private fun emitDab(x: Float, y: Float, p: Float, dist: Float, endFactor: Float) {
        dabs.add(floatArrayOf(x, y, p, dist))
        renderDab(x, y, p, dist, endFactor)
    }

    private fun replayWithEndTaper() {
        val tl = taperLen(preset.taperEnd)
        clearStroke()
        for (d in dabs) {
            val ef = ((total - d[3]) / tl).coerceIn(0f, 1f)
            renderDab(d[0], d[1], d[2], d[3], 0.08f + 0.92f * ef)
        }
    }

    private fun renderDab(x: Float, y: Float, p: Float, dist: Float, endFactor: Float) {
        var size = preset.size
        var alpha = preset.flow
        if (stylus) {
            if (preset.pressureSize) size *= preset.minRatio + (1 - preset.minRatio) * p
            if (preset.pressureAlpha) alpha *= p.coerceIn(0.05f, 1f)
        } else if (preset.pressureAlpha && preset.shape == DabShape.PENCIL) {
            alpha *= 0.85f
        }
        if (preset.taperStart > 0f) {
            val f = (dist / taperLen(preset.taperStart)).coerceIn(0f, 1f)
            size *= 0.08f + 0.92f * f
        }
        size *= endFactor
        size = size.coerceAtLeast(0.3f)

        when (preset.shape) {
            DabShape.SMUDGE -> {
                smudgeDab(x, y, preset.size); return
            }
            DabShape.BLUR -> {
                blurDab(x, y, preset.size); return
            }
            else -> {}
        }
        var c = color
        if (preset.shape == DabShape.WATER) c = waterColor(x, y)
        val canvas = strokeCanvas()
        val n = symPoints(x, y)
        val r = size / 2f + 2f
        for (i in 0 until n) {
            val qx = symBuf[i * 2]
            val qy = symBuf[i * 2 + 1]
            DabRenderer.stamp(canvas, preset.shape, qx, qy, size, c, alpha)
            dirty.union(qx - r, qy - r, qx + r, qy + r)
        }
    }

    private fun symPoints(x: Float, y: Float): Int {
        symBuf[0] = x; symBuf[1] = y
        when (symmetry) {
            Symmetry.NONE -> return 1
            Symmetry.MIRROR -> {
                symBuf[2] = 2 * symCenter.x - x; symBuf[3] = y
                return 2
            }
            Symmetry.RADIAL -> {
                val n = symCount.coerceIn(2, 32)
                val dx = x - symCenter.x
                val dy = y - symCenter.y
                for (k in 1 until n) {
                    val a = (Math.PI * 2 * k / n).toFloat()
                    val ca = cos(a); val sa = sin(a)
                    symBuf[k * 2] = symCenter.x + dx * ca - dy * sa
                    symBuf[k * 2 + 1] = symCenter.y + dx * sa + dy * ca
                }
                return n
            }
        }
    }

    private fun waterColor(x: Float, y: Float): Int {
        val b = doc.activeLayer().bitmap
        val ix = x.toInt(); val iy = y.toInt()
        if (ix < 0 || iy < 0 || ix >= b.width || iy >= b.height) return color
        val under = b.getPixel(ix, iy)
        val ua = Color.alpha(under) / 255f
        if (ua < 0.05f) return color
        val m = 0.35f * ua
        val r = (Color.red(color) * (1 - m) + Color.red(under) * m).toInt()
        val g = (Color.green(color) * (1 - m) + Color.green(under) * m).toInt()
        val bl = (Color.blue(color) * (1 - m) + Color.blue(under) * m).toInt()
        return Color.rgb(r, g, bl)
    }

    private val directPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val mixPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val maskRect = Rect()

    private fun tmpBitmap(d: Int): Bitmap {
        val old = tmp
        val t: Bitmap
        if (old == null || old.width != d || old.height != d) {
            old?.recycle()
            t = Bitmap.createBitmap(d, d, Bitmap.Config.ARGB_8888)
            tmp = t
        } else t = old
        t.eraseColor(0)
        return t
    }

    private fun smudgeDab(x: Float, y: Float, size: Float) {
        val layer = doc.activeLayer()
        val d = ceil(size).toInt().coerceAtLeast(3)
        val left = (x - d / 2f).toInt()
        val top = (y - d / 2f).toInt()
        var pk = pickup
        if (pk == null || pk.width != d) {
            pk?.recycle()
            pk = Bitmap.createBitmap(d, d, Bitmap.Config.ARGB_8888)
            Canvas(pk).drawBitmap(layer.bitmap, -left.toFloat(), -top.toFloat(), null)
            pickup = pk
            dirty.union(left.toFloat(), top.toFloat(), (left + d).toFloat(), (top + d).toFloat())
            return
        }
        val strength = preset.opacity.coerceIn(0.05f, 1f)
        val t = tmpBitmap(d)
        val tc = Canvas(t)
        tc.drawBitmap(pk, 0f, 0f, null)
        maskRect.set(0, 0, d, d)
        tc.drawBitmap(DabRenderer.softMask, null, maskRect, Paints.dstIn)
        doc.selection?.let { tc.drawBitmap(it, -left.toFloat(), -top.toFloat(), Paints.dstIn) }
        directPaint.alpha = (strength * 255).toInt()
        directPaint.blendMode = if (layer.alphaLock) BlendMode.SRC_ATOP else BlendMode.SRC_OVER
        Canvas(layer.bitmap).drawBitmap(t, left.toFloat(), top.toFloat(), directPaint)
        // 손가락에 묻은 색을 현재 위치 색으로 조금씩 갱신
        mixPaint.alpha = ((1f - strength) * 255 * 0.6f).toInt().coerceIn(8, 255)
        Canvas(pk).drawBitmap(layer.bitmap, -left.toFloat(), -top.toFloat(), mixPaint)
        dirty.union(left.toFloat(), top.toFloat(), (left + d).toFloat(), (top + d).toFloat())
        layer.touch()
    }

    private val maskPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val addPaint = Paint().apply { blendMode = BlendMode.PLUS }
    private val atopPaint = Paint().apply { blendMode = BlendMode.SRC_ATOP }

    private fun blurDab(x: Float, y: Float, size: Float) {
        val layer = doc.activeLayer()
        val d = ceil(size).toInt().coerceAtLeast(4)
        val pad = (d / 6).coerceAtLeast(2)
        val full = d + pad * 2
        val left = (x - full / 2f).toInt()
        val top = (y - full / 2f).toInt()
        val blurred = blurredRegion(layer, left, top, full)
        // 섞을 비율 마스크
        val mask = Bitmap.createBitmap(full, full, Bitmap.Config.ALPHA_8)
        val mc = Canvas(mask)
        maskRect.set(pad, pad, pad + d, pad + d)
        maskPaint.alpha = (preset.opacity.coerceIn(0.05f, 1f) * 255).toInt()
        mc.drawBitmap(DabRenderer.softMask, null, maskRect, maskPaint)
        doc.selection?.let { mc.drawBitmap(it, -left.toFloat(), -top.toFloat(), Paints.dstIn) }
        // layer = layer*(1-m) + blurred*m
        Canvas(blurred).drawBitmap(mask, 0f, 0f, Paints.dstIn)
        val lc = Canvas(layer.bitmap)
        if (layer.alphaLock) {
            lc.drawBitmap(blurred, left.toFloat(), top.toFloat(), atopPaint)
        } else {
            lc.drawBitmap(mask, left.toFloat(), top.toFloat(), Paints.dstOut)
            lc.drawBitmap(blurred, left.toFloat(), top.toFloat(), addPaint)
        }
        mask.recycle(); blurred.recycle()
        dirty.union(left.toFloat(), top.toFloat(), (left + full).toFloat(), (top + full).toFloat())
        layer.touch()
    }

    private fun blurredRegion(layer: Layer, left: Int, top: Int, full: Int): Bitmap {
        val src = Bitmap.createBitmap(full, full, Bitmap.Config.ARGB_8888)
        Canvas(src).drawBitmap(layer.bitmap, -left.toFloat(), -top.toFloat(), null)
        val sm = (full / 6).coerceAtLeast(2)
        val small = Bitmap.createScaledBitmap(src, sm, sm, true)
        val out = Bitmap.createScaledBitmap(small, full, full, true)
        small.recycle(); src.recycle()
        return if (out.isMutable) out else out.copy(Bitmap.Config.ARGB_8888, true).also { out.recycle() }
    }

    private fun dirtyRect(): Rect? {
        val r = Rect()
        dirty.roundOut(r)
        if (!r.intersect(0, 0, doc.width, doc.height)) return null
        if (r.isEmpty) return null
        return r
    }

    private fun commitDirect() {
        val fb = fullBefore ?: return
        fullBefore = null
        pickup?.recycle(); pickup = null
        val layer = doc.activeLayer()
        val r = dirtyRect()
        if (r == null) {
            fb.recycle(); return
        }
        val before = Bmp.crop(fb, r)
        fb.recycle()
        history.push(PixelAction.capture(layer, r, before))
        layer.touch()
    }

    private val commitPaint = Paint()

    /** strokeBmp 내용을 활성 레이어에 합성 (그라데이션·도형 도구도 사용) */
    fun commitStroke(opacity: Float, mode: BlendMode) {
        val layer = doc.activeLayer()
        val r = dirtyRect()
        val sb = strokeBmp
        if (r == null || sb == null) {
            clearStroke(); return
        }
        val sc = strokeCanvas()
        doc.selection?.let { sc.drawBitmap(it, 0f, 0f, Paints.dstIn) }
        val before = Bmp.crop(layer.bitmap, r)
        commitPaint.alpha = (opacity * 255).toInt().coerceIn(0, 255)
        commitPaint.blendMode = mode
        Canvas(layer.bitmap).drawBitmap(sb, r, r, commitPaint)
        history.push(PixelAction.capture(layer, r, before))
        layer.touch()
        clearStroke()
    }

    /** 활성 레이어 그룹 안에서 진행 중인 획 미리보기 */
    private val previewPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    fun drawPreview(c: Canvas, layer: Layer, filter: Boolean, opacity: Float = preset.opacity, mode: BlendMode = compositeMode(layer)) {
        val sb = strokeBmp ?: return
        previewPaint.isFilterBitmap = filter
        previewPaint.alpha = (opacity * 255).toInt().coerceIn(0, 255)
        previewPaint.blendMode = mode
        val sel = doc.selection
        if (sel == null) {
            c.drawBitmap(sb, 0f, 0f, previewPaint)
        } else {
            c.saveLayer(0f, 0f, doc.width.toFloat(), doc.height.toFloat(), previewPaint)
            c.drawBitmap(sb, 0f, 0f, null)
            c.drawBitmap(sel, 0f, 0f, Paints.dstIn)
            c.restore()
        }
    }

    @Suppress("unused")
    fun angleOf(dx: Float, dy: Float) = atan2(dy, dx)
}
