package com.artcanvas.app

import android.graphics.Bitmap
import kotlin.math.abs

object FloodFill {

    /** 참조 이미지에서 (sx,sy)와 비슷한 색으로 이어진 영역 마스크 */
    fun computeMask(ref: IntArray, w: Int, h: Int, sx: Int, sy: Int, tolerance: Int, gap: Int): BooleanArray? {
        if (sx < 0 || sy < 0 || sx >= w || sy >= h) return null
        val target = ref[sy * w + sx]
        val ta = target ushr 24
        val tr = (target shr 16) and 0xFF
        val tg = (target shr 8) and 0xFF
        val tb = target and 0xFF
        val n = w * h
        val match = BooleanArray(n)
        for (i in 0 until n) {
            val c = ref[i]
            val a = c ushr 24
            if (ta == 0 && a == 0) {
                match[i] = true; continue
            }
            match[i] = abs(a - ta) <= tolerance &&
                abs(((c shr 16) and 0xFF) - tr) <= tolerance &&
                abs(((c shr 8) and 0xFF) - tg) <= tolerance &&
                abs((c and 0xFF) - tb) <= tolerance
        }
        val seed = sy * w + sx
        if (gap > 0) {
            val eroded = erode(match, w, h, gap)
            if (eroded[seed]) {
                val region = scanFill(eroded, w, h, sx, sy)
                val grown = dilate(region, w, h, gap + 1)
                for (i in 0 until n) grown[i] = grown[i] && match[i]
                return grown
            }
        }
        return scanFill(match, w, h, sx, sy)
    }

    fun scanFill(fill: BooleanArray, w: Int, h: Int, sx: Int, sy: Int): BooleanArray {
        val out = BooleanArray(w * h)
        var stack = IntArray(4096)
        var sp = 0
        stack[sp++] = sy * w + sx
        while (sp > 0) {
            val i = stack[--sp]
            if (out[i] || !fill[i]) continue
            val y = i / w
            val x = i - y * w
            val row = y * w
            var l = x
            while (l > 0 && fill[row + l - 1] && !out[row + l - 1]) l--
            var r = x
            while (r < w - 1 && fill[row + r + 1] && !out[row + r + 1]) r++
            for (xx in l..r) out[row + xx] = true
            for (ny in intArrayOf(y - 1, y + 1)) {
                if (ny < 0 || ny >= h) continue
                val nrow = ny * w
                var inSpan = false
                for (xx in l..r) {
                    val j = nrow + xx
                    if (fill[j] && !out[j]) {
                        if (!inSpan) {
                            if (sp >= stack.size) stack = stack.copyOf(stack.size * 2)
                            stack[sp++] = j
                            inSpan = true
                        }
                    } else inSpan = false
                }
            }
        }
        return out
    }

    fun dilate(m: BooleanArray, w: Int, h: Int, n: Int): BooleanArray {
        var cur = m.copyOf()
        repeat(n) { step ->
            val nx = cur.copyOf()
            val diag = step % 2 == 1
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    val i = row + x
                    if (cur[i]) continue
                    if ((x > 0 && cur[i - 1]) || (x < w - 1 && cur[i + 1]) ||
                        (y > 0 && cur[i - w]) || (y < h - 1 && cur[i + w])
                    ) {
                        nx[i] = true; continue
                    }
                    if (diag && ((x > 0 && y > 0 && cur[i - w - 1]) || (x < w - 1 && y > 0 && cur[i - w + 1]) ||
                                (x > 0 && y < h - 1 && cur[i + w - 1]) || (x < w - 1 && y < h - 1 && cur[i + w + 1]))
                    ) nx[i] = true
                }
            }
            cur = nx
        }
        return cur
    }

    fun erode(m: BooleanArray, w: Int, h: Int, n: Int): BooleanArray {
        val inv = BooleanArray(m.size) { !m[it] }
        val d = dilate(inv, w, h, n)
        for (i in d.indices) d[i] = !d[i]
        return d
    }

    /** 레이어(또는 합성 이미지)를 참조로 픽셀 배열 생성 */
    fun pixelsOf(b: Bitmap): IntArray {
        val arr = IntArray(b.width * b.height)
        b.getPixels(arr, 0, b.width, 0, 0, b.width, b.height)
        return arr
    }

    /** 마스크를 color 로 칠한 비트맵과 그 위치. 마스크가 비면 null */
    fun maskToFill(mask: BooleanArray, w: Int, h: Int, color: Int): Pair<Bitmap, android.graphics.Rect>? {
        var minX = w; var minY = h; var maxX = -1; var maxY = -1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) if (mask[row + x]) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        if (maxX < 0) return null
        val bw = maxX - minX + 1
        val bh = maxY - minY + 1
        val px = IntArray(bw * bh)
        val c = color or (0xFF shl 24)
        for (y in 0 until bh) {
            val row = (y + minY) * w + minX
            val o = y * bw
            for (x in 0 until bw) if (mask[row + x]) px[o + x] = c
        }
        val b = Bitmap.createBitmap(px, bw, bh, Bitmap.Config.ARGB_8888)
        return Pair(b, android.graphics.Rect(minX, minY, maxX + 1, maxY + 1))
    }
}
