package com.tchno.cam

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.pow

class FrameResult(
    val histogram: FloatArray,
    val meanLinear: Float,
    val overlay: Bitmap?,
    val backdrop: Bitmap,
)

/** Analiza una copia pequeña del visor: histograma, zebras, peaking y fondo esmerilado. */
object FrameAnalyzer {
    private val linear = FloatArray(256) { (it / 255f).pow(2.2f) }

    fun analyze(src: Bitmap, zebra: Zebra, peaking: Boolean): FrameResult {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val luma = IntArray(w * h)
        val bins = IntArray(64)
        var sum = 0f
        for (i in px.indices) {
            val c = px[i]
            val y = (((c shr 16) and 255) * 54 + ((c shr 8) and 255) * 183 + (c and 255) * 19) shr 8
            luma[i] = y
            bins[y shr 2]++
            sum += linear[y]
        }
        val peak = bins.max().coerceAtLeast(1).toFloat()
        val histogram = FloatArray(64) { bins[it] / peak }

        var overlay: Bitmap? = null
        if (zebra != Zebra.OFF || peaking) {
            val out = IntArray(w * h)
            for (y in 1 until h - 1) for (x in 1 until w - 1) {
                val i = y * w + x
                if (zebra != Zebra.OFF && luma[i] >= zebra.threshold && ((x + y) / 3) % 2 == 0) {
                    out[i] = 0xCCFFFFFF.toInt()
                }
                if (peaking && abs(luma[i + 1] - luma[i - 1]) + abs(luma[i + w] - luma[i - w]) > 70) {
                    out[i] = 0xFFE84D26.toInt()
                }
            }
            overlay = Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
        }
        return FrameResult(histogram, sum / px.size, overlay, blur(px, w, h))
    }

    /** Reducción a 1/4 más dos pasadas de caja: equivale a unos 12-16 dp de desenfoque. */
    private fun blur(px: IntArray, w: Int, h: Int): Bitmap {
        val sw = (w / 4).coerceAtLeast(1)
        val sh = (h / 4).coerceAtLeast(1)
        var a = IntArray(sw * sh) { px[(it / sw) * 4 * w + (it % sw) * 4] }
        var b = IntArray(sw * sh)
        repeat(2) {
            box(a, b, sw, sh, 1, 0)
            box(b, a, sw, sh, 0, 1)
        }
        return Bitmap.createBitmap(a, sw, sh, Bitmap.Config.ARGB_8888)
    }

    private fun box(src: IntArray, dst: IntArray, w: Int, h: Int, dx: Int, dy: Int) {
        for (y in 0 until h) for (x in 0 until w) {
            var r = 0
            var g = 0
            var bl = 0
            for (k in -2..2) {
                val c = src[(y + k * dy).coerceIn(0, h - 1) * w + (x + k * dx).coerceIn(0, w - 1)]
                r += (c shr 16) and 255
                g += (c shr 8) and 255
                bl += c and 255
            }
            dst[y * w + x] = (255 shl 24) or ((r / 5) shl 16) or ((g / 5) shl 8) or (bl / 5)
        }
    }
}
