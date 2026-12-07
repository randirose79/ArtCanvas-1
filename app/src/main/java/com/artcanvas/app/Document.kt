package com.artcanvas.app

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import java.nio.ByteBuffer
import java.util.UUID

/** 레이어 속성 묶음 (실행취소용) */
data class LayerProps(
    val name: String,
    val visible: Boolean,
    val opacity: Float,
    val blend: BlendMode,
    val clipping: Boolean,
    val alphaLock: Boolean
)

class Layer(val bitmap: Bitmap, var name: String) {
    var uid: String = UUID.randomUUID().toString().replace("-", "").substring(0, 12)
    var visible = true
    var opacity = 1f
    var blend: BlendMode = BlendMode.SRC_OVER
    var clipping = false
    var alphaLock = false

    /** 픽셀이 바뀔 때마다 증가 (저장·썸네일 갱신 판단용) */
    var version = 1
    var savedVersion = 0

    fun touch() {
        version++
    }

    fun props() = LayerProps(name, visible, opacity, blend, clipping, alphaLock)
    fun applyProps(p: LayerProps) {
        name = p.name; visible = p.visible; opacity = p.opacity
        blend = p.blend; clipping = p.clipping; alphaLock = p.alphaLock
    }
}

object Blends {
    val list: List<Pair<String, BlendMode>> = listOf(
        "표준" to BlendMode.SRC_OVER,
        "곱하기" to BlendMode.MULTIPLY,
        "스크린" to BlendMode.SCREEN,
        "오버레이" to BlendMode.OVERLAY,
        "어둡게" to BlendMode.DARKEN,
        "밝게" to BlendMode.LIGHTEN,
        "색상 닷지" to BlendMode.COLOR_DODGE,
        "색상 번" to BlendMode.COLOR_BURN,
        "하드 라이트" to BlendMode.HARD_LIGHT,
        "소프트 라이트" to BlendMode.SOFT_LIGHT,
        "차이" to BlendMode.DIFFERENCE,
        "제외" to BlendMode.EXCLUSION,
        "더하기(발광)" to BlendMode.PLUS,
        "색조" to BlendMode.HUE,
        "채도" to BlendMode.SATURATION,
        "컬러" to BlendMode.COLOR,
        "광도" to BlendMode.LUMINOSITY
    )

    fun label(m: BlendMode): String = list.firstOrNull { it.second == m }?.first ?: "표준"
}

class Document(val width: Int, val height: Int) {
    val layers = ArrayList<Layer>()   // 0 = 맨 아래
    var active = 0
    var bgColor: Int = Color.WHITE
    var bgVisible = true
    var name: String = "무제"

    /** 선택 영역 마스크 (ALPHA_8). null = 선택 없음. 한번 설정된 비트맵은 수정하지 않는다. */
    var selection: Bitmap? = null
        private set

    /** 선택 영역 바깥을 어둡게 표시하는 오버레이 */
    var selectionOverlay: Bitmap? = null
        private set

    fun activeLayer(): Layer = layers[active.coerceIn(0, layers.size - 1)]

    fun newBitmap(): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)

    fun addLayer(name: String, index: Int = active + 1): Layer {
        val l = Layer(newBitmap(), name)
        val i = index.coerceIn(0, layers.size)
        layers.add(i, l)
        active = i
        return l
    }

    fun nextLayerName(): String {
        var n = layers.size + 1
        while (layers.any { it.name == "레이어 $n" }) n++
        return "레이어 $n"
    }

    fun setSelection(mask: Bitmap?) {
        selection = mask
        selectionOverlay?.recycle()
        selectionOverlay = null
        if (mask != null) {
            val ov = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            ov.eraseColor(Color.argb(90, 10, 40, 110))
            Canvas(ov).drawBitmap(mask, 0f, 0f, Paints.dstOut)
            selectionOverlay = ov
        }
    }

    // ---------------------------------------------------------------- 합성

    private val layerPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val plainPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dstInPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { blendMode = BlendMode.DST_IN }

    /**
     * 레이어들을 c 에 합성한다 (배경 제외).
     * activeOverride 가 있으면 활성 레이어는 비트맵 대신 그 함수로 그린다 (그룹 안에서 호출됨).
     */
    fun drawLayers(c: Canvas, filter: Boolean, activeOverride: ((Canvas, Layer) -> Unit)?) {
        layerPaint.isFilterBitmap = filter
        plainPaint.isFilterBitmap = filter
        dstInPaint.isFilterBitmap = filter
        val act = if (layers.isEmpty()) null else activeLayer()
        var baseIdx = -1
        for (i in layers.indices) {
            val l = layers[i]
            var clipBase: Layer? = null
            if (l.clipping && baseIdx >= 0) {
                clipBase = layers[baseIdx]
                if (!clipBase.visible) continue
            } else {
                baseIdx = i
            }
            if (!l.visible) continue
            val override = if (l === act) activeOverride else null
            layerPaint.alpha = (l.opacity * 255).toInt().coerceIn(0, 255)
            layerPaint.blendMode = l.blend
            if (override == null && clipBase == null) {
                c.drawBitmap(l.bitmap, 0f, 0f, layerPaint)
                continue
            }
            c.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), layerPaint)
            if (override != null) override(c, l) else c.drawBitmap(l.bitmap, 0f, 0f, plainPaint)
            if (clipBase != null) c.drawBitmap(clipBase.bitmap, 0f, 0f, dstInPaint)
            c.restore()
        }
    }

    /** 내보내기/썸네일용 합성 이미지 */
    fun composite(withBg: Boolean, scale: Float = 1f): Bitmap {
        val w = (width * scale).toInt().coerceAtLeast(1)
        val h = (height * scale).toInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.scale(w.toFloat() / width, h.toFloat() / height)
        if (withBg && bgVisible) c.drawColor(bgColor)
        drawLayers(c, scale < 1f, null)
        return out
    }
}

object Paints {
    val src = Paint().apply { blendMode = BlendMode.SRC }
    val dstOut = Paint(Paint.FILTER_BITMAP_FLAG).apply { blendMode = BlendMode.DST_OUT }
    val dstIn = Paint(Paint.FILTER_BITMAP_FLAG).apply { blendMode = BlendMode.DST_IN }
    val clear = Paint().apply { blendMode = BlendMode.CLEAR }
}

object Bmp {
    /** 영역 복사 (항상 새 가변 비트맵) */
    fun crop(src: Bitmap, r: Rect): Bitmap {
        val b = Bitmap.createBitmap(r.width(), r.height(), src.config ?: Bitmap.Config.ARGB_8888)
        Canvas(b).drawBitmap(src, -r.left.toFloat(), -r.top.toFloat(), Paints.src)
        return b
    }

    /** 불투명 픽셀이 있는 영역. 없으면 null */
    fun contentBounds(b: Bitmap): Rect? {
        val w = b.width
        val h = b.height
        val row = IntArray(w)
        var minX = w; var minY = h; var maxX = -1; var maxY = -1
        for (y in 0 until h) {
            b.getPixels(row, 0, w, 0, y, w, 1)
            var any = false
            for (x in 0 until w) {
                if ((row[x] ushr 24) != 0) {
                    any = true
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                }
            }
            if (any) {
                if (y < minY) minY = y
                maxY = y
            }
        }
        if (maxX < 0) return null
        return Rect(minX, minY, maxX + 1, maxY + 1)
    }

    fun maskToBytes(mask: Bitmap): ByteArray {
        val w = mask.width
        val h = mask.height
        val stride = mask.rowBytes
        val buf = ByteBuffer.allocate(stride * h)
        mask.copyPixelsToBuffer(buf)
        val raw = buf.array()
        if (stride == w) return raw
        val out = ByteArray(w * h)
        for (y in 0 until h) System.arraycopy(raw, y * stride, out, y * w, w)
        return out
    }

    fun boolsToMask(m: BooleanArray, w: Int, h: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        val stride = b.rowBytes
        val raw = ByteArray(stride * h)
        for (y in 0 until h) {
            val o = y * stride
            val i0 = y * w
            for (x in 0 until w) if (m[i0 + x]) raw[o + x] = 0xFF.toByte()
        }
        b.copyPixelsFromBuffer(ByteBuffer.wrap(raw))
        return b
    }

    /** 결과 이미지를 선택영역 안에서만 원본에 적용한 새 비트맵 */
    fun maskBlend(orig: Bitmap, result: Bitmap, sel: Bitmap?): Bitmap {
        if (sel == null) return result
        val inside = result.copy(Bitmap.Config.ARGB_8888, true)
        Canvas(inside).drawBitmap(sel, 0f, 0f, Paints.dstIn)
        val out = orig.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out)
        c.drawBitmap(sel, 0f, 0f, Paints.dstOut)
        c.drawBitmap(inside, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply { blendMode = BlendMode.PLUS })
        inside.recycle()
        return out
    }
}
