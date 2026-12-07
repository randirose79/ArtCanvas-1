package com.artcanvas.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import org.json.JSONObject
import kotlin.math.sqrt
import kotlin.random.Random

enum class DabShape { HARD, SOFT, PENCIL, CRAYON, SPRAY, WATER, SMUDGE, BLUR }
enum class ToolCat { BRUSH, ERASER, SMUDGE, BLUR }

class BrushPreset(
    val key: String,
    val name: String,
    val cat: ToolCat,
    val shape: DabShape,
    var size: Float,
    var opacity: Float,
    var flow: Float,
    var spacing: Float,
    var pressureSize: Boolean,
    var pressureAlpha: Boolean,
    var taperStart: Float,
    var taperEnd: Float,
    var minRatio: Float = 0.15f
) {
    private val defaults = floatArrayOf(size, opacity, flow, spacing, taperStart, taperEnd)
    private val defaultsB = booleanArrayOf(pressureSize, pressureAlpha)

    fun reset() {
        size = defaults[0]; opacity = defaults[1]; flow = defaults[2]; spacing = defaults[3]
        taperStart = defaults[4]; taperEnd = defaults[5]
        pressureSize = defaultsB[0]; pressureAlpha = defaultsB[1]
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("size", size.toDouble()); put("opacity", opacity.toDouble()); put("flow", flow.toDouble())
        put("spacing", spacing.toDouble()); put("ps", pressureSize); put("pa", pressureAlpha)
        put("ts", taperStart.toDouble()); put("te", taperEnd.toDouble())
    }

    fun fromJson(o: JSONObject) {
        size = o.optDouble("size", size.toDouble()).toFloat()
        opacity = o.optDouble("opacity", opacity.toDouble()).toFloat()
        flow = o.optDouble("flow", flow.toDouble()).toFloat()
        spacing = o.optDouble("spacing", spacing.toDouble()).toFloat()
        pressureSize = o.optBoolean("ps", pressureSize)
        pressureAlpha = o.optBoolean("pa", pressureAlpha)
        taperStart = o.optDouble("ts", taperStart.toDouble()).toFloat()
        taperEnd = o.optDouble("te", taperEnd.toDouble()).toFloat()
    }
}

object BrushLibrary {
    val all: List<BrushPreset> = listOf(
        BrushPreset("pen", "펜", ToolCat.BRUSH, DabShape.HARD, 8f, 1f, 1f, 0.08f, true, false, 0f, 0f),
        BrushPreset("gpen", "G펜", ToolCat.BRUSH, DabShape.HARD, 10f, 1f, 1f, 0.06f, true, false, 0.4f, 0.4f, 0.05f),
        BrushPreset("dippen", "딥펜", ToolCat.BRUSH, DabShape.HARD, 6f, 1f, 1f, 0.06f, true, false, 1f, 1f, 0.02f),
        BrushPreset("brushpen", "붓펜", ToolCat.BRUSH, DabShape.HARD, 22f, 1f, 1f, 0.05f, true, false, 0.6f, 0.8f, 0.05f),
        BrushPreset("pencil", "연필", ToolCat.BRUSH, DabShape.PENCIL, 7f, 1f, 0.6f, 0.15f, false, true, 0f, 0f),
        BrushPreset("crayon", "크레용", ToolCat.BRUSH, DabShape.CRAYON, 24f, 1f, 0.8f, 0.18f, false, true, 0f, 0f),
        BrushPreset("marker", "마커", ToolCat.BRUSH, DabShape.HARD, 26f, 0.5f, 1f, 0.06f, false, false, 0f, 0f),
        BrushPreset("airbrush", "에어브러시", ToolCat.BRUSH, DabShape.SOFT, 90f, 1f, 0.06f, 0.08f, false, true, 0f, 0f),
        BrushPreset("soft", "부드러운 브러시", ToolCat.BRUSH, DabShape.SOFT, 40f, 1f, 0.3f, 0.1f, true, false, 0f, 0f),
        BrushPreset("water", "수채", ToolCat.BRUSH, DabShape.WATER, 44f, 0.85f, 0.3f, 0.1f, true, false, 0f, 0f),
        BrushPreset("spray", "스프레이", ToolCat.BRUSH, DabShape.SPRAY, 60f, 1f, 1f, 0.3f, false, false, 0f, 0f),
        BrushPreset("smudge", "손가락", ToolCat.SMUDGE, DabShape.SMUDGE, 40f, 0.6f, 1f, 0.1f, false, false, 0f, 0f),
        BrushPreset("blur", "흐림", ToolCat.BLUR, DabShape.BLUR, 50f, 0.5f, 1f, 0.15f, false, false, 0f, 0f),
        BrushPreset("eraser", "지우개(딱딱)", ToolCat.ERASER, DabShape.HARD, 30f, 1f, 1f, 0.08f, false, false, 0f, 0f),
        BrushPreset("eraser_soft", "지우개(부드러움)", ToolCat.ERASER, DabShape.SOFT, 70f, 1f, 0.2f, 0.08f, false, false, 0f, 0f),
        BrushPreset("eraser_pencil", "지우개(연필)", ToolCat.ERASER, DabShape.PENCIL, 12f, 1f, 0.7f, 0.15f, false, false, 0f, 0f)
    )

    fun byKey(k: String?): BrushPreset? = all.firstOrNull { it.key == k }
    fun of(cat: ToolCat): List<BrushPreset> = all.filter { it.cat == cat }
}

/** 브러시 한 점(dab)을 찍는 렌더러 */
object DabRenderer {
    private const val M = 128
    val softMask: Bitmap by lazy { makeMask { d, _ -> val a = (1f - d).coerceIn(0f, 1f); a * a * (3 - 2 * a) } }
    val waterMask: Bitmap by lazy { makeMask { d, _ -> if (d < 0.65f) 1f else (1f - (d - 0.65f) / 0.35f).coerceIn(0f, 1f) } }
    val pencilMask: Bitmap by lazy {
        makeMask { d, r ->
            val edge = (1f - d).coerceIn(0f, 1f) * 3f
            val n = 0.25f + 0.75f * r.nextFloat()
            (edge.coerceAtMost(1f)) * n
        }
    }
    val crayonMask: Bitmap by lazy {
        val rnd = Random(7)
        val grain = FloatArray(M * M)
        // 2px 단위 거친 입자
        for (y in 0 until M step 3) for (x in 0 until M step 3) {
            val v = if (rnd.nextFloat() < 0.6f) 0.55f + 0.45f * rnd.nextFloat() else 0f
            for (yy in y until minOf(M, y + 3)) for (xx in x until minOf(M, x + 3)) grain[yy * M + xx] = v
        }
        var idx = 0
        makeMask { d, _ ->
            val i = idx++
            val edge = ((1f - d) * 4f).coerceIn(0f, 1f)
            edge * grain[i % (M * M)]
        }
    }

    private fun makeMask(f: (Float, Random) -> Float): Bitmap {
        val rnd = Random(42)
        val px = IntArray(M * M)
        val c = (M - 1) / 2f
        for (y in 0 until M) for (x in 0 until M) {
            val dx = (x - c) / c
            val dy = (y - c) / c
            val d = sqrt(dx * dx + dy * dy)
            val a = if (d > 1f) { f(1f, rnd); 0f } else f(d, rnd)
            val ai = (a.coerceIn(0f, 1f) * 255).toInt()
            px[y * M + x] = (ai shl 24) or 0xFFFFFF
        }
        val argb = Bitmap.createBitmap(px, M, M, Bitmap.Config.ARGB_8888)
        val alpha = argb.extractAlpha()
        argb.recycle()
        return alpha
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private val rnd = Random(System.nanoTime())

    fun maskFor(shape: DabShape): Bitmap = when (shape) {
        DabShape.PENCIL -> pencilMask
        DabShape.CRAYON -> crayonMask
        DabShape.WATER -> waterMask
        else -> softMask
    }

    /** alpha: 0..1 */
    fun stamp(c: Canvas, shape: DabShape, x: Float, y: Float, size: Float, color: Int, alpha: Float) {
        var a = alpha
        var s = size
        if (s < 1f) {
            a *= s; s = 1f
        }
        val r = s / 2f
        paint.color = color or (0xFF shl 24)
        paint.alpha = (a * 255f).toInt().coerceIn(0, 255)
        when (shape) {
            DabShape.HARD -> c.drawCircle(x, y, r, paint)
            DabShape.SPRAY -> {
                val n = (s * 0.35f).toInt().coerceIn(3, 70)
                val dot = (s * 0.018f).coerceAtLeast(0.6f)
                for (i in 0 until n) {
                    val ang = rnd.nextFloat() * 6.2832f
                    val rr = r * sqrt(rnd.nextFloat())
                    c.drawCircle(x + rr * kotlin.math.cos(ang), y + rr * kotlin.math.sin(ang), dot * (0.5f + rnd.nextFloat()), paint)
                }
            }
            DabShape.PENCIL, DabShape.CRAYON -> {
                c.save()
                c.rotate(rnd.nextFloat() * 360f, x, y)
                rect.set(x - r, y - r, x + r, y + r)
                c.drawBitmap(maskFor(shape), null, rect, paint)
                c.restore()
            }
            else -> {
                rect.set(x - r, y - r, x + r, y + r)
                c.drawBitmap(maskFor(shape), null, rect, paint)
            }
        }
    }

    /** 브러시 미리보기 이미지 */
    fun preview(p: BrushPreset, w: Int, h: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val stroke = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val sc = Canvas(stroke)
        val shape = when (p.shape) {
            DabShape.SMUDGE, DabShape.BLUR -> DabShape.SOFT
            else -> p.shape
        }
        val base = (h * 0.45f).coerceAtMost(p.size.coerceAtLeast(3f))
        val n = 160
        for (i in 0..n) {
            val t = i / n.toFloat()
            val x = w * 0.08f + t * w * 0.84f
            val y = h / 2f + kotlin.math.sin(t * 6.2832f) * h * 0.22f
            var s = base
            if (p.pressureSize) s *= (0.35f + 0.65f * kotlin.math.sin(t * 3.1416f))
            if (p.taperStart > 0f) s *= (t / 0.25f).coerceIn(0.1f, 1f)
            if (p.taperEnd > 0f) s *= ((1f - t) / 0.25f).coerceIn(0.1f, 1f)
            var a = p.flow
            if (p.pressureAlpha) a *= (0.3f + 0.7f * kotlin.math.sin(t * 3.1416f))
            stamp(sc, shape, x, y, s, Color.WHITE, a.coerceAtMost(1f).let { if (shape == DabShape.SOFT) (it * 3f).coerceAtMost(1f) else it })
        }
        val cp = Paint().apply { alpha = (p.opacity * 255).toInt().coerceIn(40, 255) }
        Canvas(b).drawBitmap(stroke, 0f, 0f, cp)
        stroke.recycle()
        return b
    }
}
