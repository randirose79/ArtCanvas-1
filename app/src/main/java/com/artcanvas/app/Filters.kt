package com.artcanvas.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class FilterParam(val name: String, val min: Int, val max: Int, val def: Int, val unit: String = "")

enum class FilterType(val label: String) {
    BLUR("가우시안 흐림"),
    MOTION("모션 흐림(가로)"),
    HSV("색조·채도·명도"),
    BC("밝기·대비"),
    LEVELS("색 균형"),
    INVERT("색 반전"),
    GRAY("흑백"),
    SEPIA("세피아"),
    POSTERIZE("포스터화"),
    MOSAIC("모자이크"),
    LINEART("선화 추출"),
    BINARIZE("2계조화"),
    NOISE("노이즈"),
    SHARPEN("선명하게"),
    GLOW("발광(글로우)")
}

object Filters {

    fun params(t: FilterType): List<FilterParam> = when (t) {
        FilterType.BLUR -> listOf(FilterParam("반경", 1, 100, 8, "px"))
        FilterType.MOTION -> listOf(FilterParam("거리", 1, 150, 20, "px"))
        FilterType.HSV -> listOf(FilterParam("색조", -180, 180, 0, "°"), FilterParam("채도", -100, 100, 0), FilterParam("명도", -100, 100, 0))
        FilterType.BC -> listOf(FilterParam("밝기", -100, 100, 0), FilterParam("대비", -100, 100, 0))
        FilterType.LEVELS -> listOf(FilterParam("빨강", -100, 100, 0), FilterParam("초록", -100, 100, 0), FilterParam("파랑", -100, 100, 0))
        FilterType.POSTERIZE -> listOf(FilterParam("단계", 2, 16, 4))
        FilterType.MOSAIC -> listOf(FilterParam("크기", 2, 100, 12, "px"))
        FilterType.LINEART -> listOf(FilterParam("강도", 10, 300, 100, "%"))
        FilterType.BINARIZE -> listOf(FilterParam("임계값", 1, 254, 128))
        FilterType.NOISE -> listOf(FilterParam("양", 1, 100, 20))
        FilterType.SHARPEN -> listOf(FilterParam("강도", 1, 300, 100, "%"))
        FilterType.GLOW -> listOf(FilterParam("반경", 2, 100, 20, "px"), FilterParam("세기", 10, 200, 80, "%"))
        else -> emptyList()
    }

    fun apply(t: FilterType, src: Bitmap, v: IntArray): Bitmap = when (t) {
        FilterType.BLUR -> gaussian(src, v[0])
        FilterType.MOTION -> motion(src, v[0])
        FilterType.HSV -> withMatrix(src, hsvMatrix(v[0].toFloat(), v[1], v[2]))
        FilterType.BC -> withMatrix(src, bcMatrix(v[0], v[1]))
        FilterType.LEVELS -> withMatrix(src, ColorMatrix(floatArrayOf(
            1f, 0f, 0f, 0f, v[0] * 1.27f,
            0f, 1f, 0f, 0f, v[1] * 1.27f,
            0f, 0f, 1f, 0f, v[2] * 1.27f,
            0f, 0f, 0f, 1f, 0f)))
        FilterType.INVERT -> withMatrix(src, ColorMatrix(floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f)))
        FilterType.GRAY -> withMatrix(src, ColorMatrix().apply { setSaturation(0f) })
        FilterType.SEPIA -> withMatrix(src, ColorMatrix(floatArrayOf(
            0.393f, 0.769f, 0.189f, 0f, 0f,
            0.349f, 0.686f, 0.168f, 0f, 0f,
            0.272f, 0.534f, 0.131f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f)))
        FilterType.POSTERIZE -> {
            val n = (v[0] - 1).coerceAtLeast(1)
            val lut = IntArray(256) { c -> (c * n / 255f).roundToInt() * 255 / n }
            perPixel(src) { a, r, g, b -> argb(a, lut[r], lut[g], lut[b]) }
        }
        FilterType.MOSAIC -> mosaic(src, v[0])
        FilterType.LINEART -> perPixel(src) { a, r, g, b ->
            val lum = (r * 299 + g * 587 + b * 114) / 1000
            val na = ((255 - lum) * v[0] / 100 * a / 255).coerceIn(0, 255)
            argb(na, 0, 0, 0)
        }
        FilterType.BINARIZE -> perPixel(src) { a, r, g, b ->
            val lum = (r * 299 + g * 587 + b * 114) / 1000
            val c = if (lum >= v[0]) 255 else 0
            argb(if (a > 127) 255 else 0, c, c, c)
        }
        FilterType.NOISE -> {
            val rnd = Random(1234)
            perPixel(src) { a, r, g, b ->
                val n = ((rnd.nextFloat() * 2 - 1) * v[0] * 1.5f).toInt()
                argb(a, (r + n).coerceIn(0, 255), (g + n).coerceIn(0, 255), (b + n).coerceIn(0, 255))
            }
        }
        FilterType.SHARPEN -> sharpen(src, v[0])
        FilterType.GLOW -> glow(src, v[0], v[1])
    }

    private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

    private inline fun perPixel(src: Bitmap, f: (Int, Int, Int, Int) -> Int): Bitmap {
        val w = src.width; val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) {
            val c = px[i]
            px[i] = f(c ushr 24, (c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF)
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }

    private fun withMatrix(src: Bitmap, m: ColorMatrix): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(src, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(m) })
        return out
    }

    private fun hsvMatrix(hue: Float, sat: Int, value: Int): ColorMatrix {
        val m = ColorMatrix()
        if (hue != 0f) {
            val a = Math.toRadians(hue.toDouble())
            val c = cos(a).toFloat(); val s = sin(a).toFloat()
            val lr = 0.213f; val lg = 0.715f; val lb = 0.072f
            m.set(floatArrayOf(
                lr + c * (1 - lr) + s * (-lr), lg + c * (-lg) + s * (-lg), lb + c * (-lb) + s * (1 - lb), 0f, 0f,
                lr + c * (-lr) + s * 0.143f, lg + c * (1 - lg) + s * 0.140f, lb + c * (-lb) + s * (-0.283f), 0f, 0f,
                lr + c * (-lr) + s * (-(1 - lr)), lg + c * (-lg) + s * lg, lb + c * (1 - lb) + s * lb, 0f, 0f,
                0f, 0f, 0f, 1f, 0f))
        }
        if (sat != 0) m.postConcat(ColorMatrix().apply { setSaturation(1f + sat / 100f) })
        if (value != 0) {
            val t = value * 2.55f
            m.postConcat(ColorMatrix(floatArrayOf(1f, 0f, 0f, 0f, t, 0f, 1f, 0f, 0f, t, 0f, 0f, 1f, 0f, t, 0f, 0f, 0f, 1f, 0f)))
        }
        return m
    }

    private fun bcMatrix(bright: Int, contrast: Int): ColorMatrix {
        val k = if (contrast >= 0) 1f + contrast / 33f else 1f + contrast / 100f
        val t = 128f * (1 - k) + bright * 2.55f
        return ColorMatrix(floatArrayOf(k, 0f, 0f, 0f, t, 0f, k, 0f, 0f, t, 0f, 0f, k, 0f, t, 0f, 0f, 0f, 1f, 0f))
    }

    private fun mosaic(src: Bitmap, block: Int): Bitmap {
        val sw = ((src.width + block - 1) / block).coerceAtLeast(1)
        val sh = ((src.height + block - 1) / block).coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(src, sw, sh, true)
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.scale(block.toFloat(), block.toFloat())
        c.drawBitmap(small, 0f, 0f, Paint().apply { isFilterBitmap = false })
        small.recycle()
        return out
    }

    // ---- 프리멀티플라이 상태로 박스 블러 3회 (가우시안 근사)

    private fun premul(px: IntArray) {
        for (i in px.indices) {
            val c = px[i]
            val a = c ushr 24
            if (a == 255) continue
            val r = ((c shr 16) and 0xFF) * a / 255
            val g = ((c shr 8) and 0xFF) * a / 255
            val b = (c and 0xFF) * a / 255
            px[i] = argb(a, r, g, b)
        }
    }

    private fun unpremul(px: IntArray) {
        for (i in px.indices) {
            val c = px[i]
            val a = c ushr 24
            if (a == 255) continue
            if (a == 0) {
                px[i] = 0; continue
            }
            val r = (((c shr 16) and 0xFF) * 255 / a).coerceAtMost(255)
            val g = (((c shr 8) and 0xFF) * 255 / a).coerceAtMost(255)
            val b = ((c and 0xFF) * 255 / a).coerceAtMost(255)
            px[i] = argb(a, r, g, b)
        }
    }

    private fun boxH(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = 2 * r + 1
        for (y in 0 until h) {
            val row = y * w
            var sa = 0; var sr = 0; var sg = 0; var sb = 0
            for (k in -r..r) {
                val c = src[row + k.coerceIn(0, w - 1)]
                sa += c ushr 24; sr += (c shr 16) and 0xFF; sg += (c shr 8) and 0xFF; sb += c and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = argb(sa / div, sr / div, sg / div, sb / div)
                val o = src[row + (x - r).coerceIn(0, w - 1)]
                val n = src[row + (x + r + 1).coerceIn(0, w - 1)]
                sa += (n ushr 24) - (o ushr 24)
                sr += ((n shr 16) and 0xFF) - ((o shr 16) and 0xFF)
                sg += ((n shr 8) and 0xFF) - ((o shr 8) and 0xFF)
                sb += (n and 0xFF) - (o and 0xFF)
            }
        }
    }

    private fun boxV(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = 2 * r + 1
        for (x in 0 until w) {
            var sa = 0; var sr = 0; var sg = 0; var sb = 0
            for (k in -r..r) {
                val c = src[k.coerceIn(0, h - 1) * w + x]
                sa += c ushr 24; sr += (c shr 16) and 0xFF; sg += (c shr 8) and 0xFF; sb += c and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = argb(sa / div, sr / div, sg / div, sb / div)
                val o = src[(y - r).coerceIn(0, h - 1) * w + x]
                val n = src[(y + r + 1).coerceIn(0, h - 1) * w + x]
                sa += (n ushr 24) - (o ushr 24)
                sr += ((n shr 16) and 0xFF) - ((o shr 16) and 0xFF)
                sg += ((n shr 8) and 0xFF) - ((o shr 8) and 0xFF)
                sb += (n and 0xFF) - (o and 0xFF)
            }
        }
    }

    private fun blurPixels(px: IntArray, w: Int, h: Int, radius: Int, horizontalOnly: Boolean = false) {
        val r = (radius / 1.7f).roundToInt().coerceAtLeast(1)
        val tmp = IntArray(px.size)
        premul(px)
        repeat(3) {
            boxH(px, tmp, w, h, r)
            if (horizontalOnly) System.arraycopy(tmp, 0, px, 0, px.size) else boxV(tmp, px, w, h, r)
        }
        unpremul(px)
    }

    fun gaussian(src: Bitmap, radius: Int): Bitmap {
        val w = src.width; val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        blurPixels(px, w, h, radius)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }

    private fun motion(src: Bitmap, dist: Int): Bitmap {
        val w = src.width; val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        blurPixels(px, w, h, dist, horizontalOnly = true)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }

    private fun sharpen(src: Bitmap, amount: Int): Bitmap {
        val w = src.width; val h = src.height
        val orig = IntArray(w * h)
        src.getPixels(orig, 0, w, 0, 0, w, h)
        val bl = orig.copyOf()
        blurPixels(bl, w, h, 3)
        val k = amount / 100f
        for (i in orig.indices) {
            val o = orig[i]; val b = bl[i]
            fun ch(s: Int): Int {
                val ov = (o shr s) and 0xFF
                val bv = (b shr s) and 0xFF
                return (ov + (ov - bv) * k).roundToInt().coerceIn(0, 255)
            }
            orig[i] = argb(o ushr 24, ch(16), ch(8), ch(0))
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(orig, 0, w, 0, 0, w, h)
        return out
    }

    private fun glow(src: Bitmap, radius: Int, strength: Int): Bitmap {
        val blurred = gaussian(src, radius)
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val p = Paint().apply {
            blendMode = android.graphics.BlendMode.SCREEN
            alpha = (strength * 255 / 100).coerceIn(0, 255)
        }
        val c = Canvas(out)
        c.drawBitmap(blurred, 0f, 0f, p)
        if (strength > 100) {
            p.alpha = ((strength - 100) * 255 / 100).coerceIn(0, 255)
            c.drawBitmap(blurred, 0f, 0f, p)
        }
        blurred.recycle()
        return out
    }
}
