package com.arnab.stackcam.camera

import android.graphics.Bitmap
import android.media.Image
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Zero-GC-churn live focus peaking processor operating on the Y (luma) plane of a
 * lightweight `YUV_420_888` preview frame (~480–640 px wide).
 *
 * Uses a fast 3×3 Sobel L1 gradient magnitude (`|Gx| + |Gy|`) and double-buffered
 * `ARGB_8888` bitmaps rotated to portrait orientation so the Compose `Canvas` overlay
 * aligns directly over the live Camera2 preview at 60 fps.
 */
class FocusPeakingProcessor {
    private var yRowBuf: ByteArray = ByteArray(0)
    private var lumaBuf: ByteArray = ByteArray(0)
    private var pixelBuf: IntArray = IntArray(0)

    private var bitmapA: Bitmap? = null
    private var bitmapB: Bitmap? = null
    private var useA = true
    private var outW = 0
    private var outH = 0

    fun process(image: Image, sensorOrientation: Int): Bitmap? {
        val srcW = image.width
        val srcH = image.height
        if (srcW < 8 || srcH < 8) return null

        val targetW = min(srcW, TARGET_ANALYSIS_WIDTH)
        val strideStep = max(1, (srcW + targetW - 1) / targetW)
        val dw = srcW / strideStep
        val dh = srcH / strideStep
        if (dw < 4 || dh < 4) return null

        val needLuma = dw * dh
        if (lumaBuf.size != needLuma) {
            lumaBuf = ByteArray(needLuma)
        }

        val yPlane = image.planes[0]
        val yBuf = yPlane.buffer
        val rowStride = yPlane.rowStride
        val pixelStride = yPlane.pixelStride
        if (yRowBuf.size < rowStride) {
            yRowBuf = ByteArray(rowStride)
        }

        var dstPos = 0
        for (y in 0 until dh) {
            val srcRow = y * strideStep
            val rowOffset = srcRow * rowStride
            val avail = yBuf.limit() - rowOffset
            if (avail <= 0) {
                dstPos += dw
                continue
            }
            val toRead = min(rowStride, avail)
            yBuf.position(rowOffset)
            yBuf.get(yRowBuf, 0, toRead)
            if (pixelStride == 1 && strideStep == 1) {
                System.arraycopy(yRowBuf, 0, lumaBuf, dstPos, min(dw, toRead))
                dstPos += dw
            } else {
                for (x in 0 until dw) {
                    val idx = x * strideStep * pixelStride
                    lumaBuf[dstPos++] = if (idx < toRead) yRowBuf[idx] else 0
                }
            }
        }

        val rot = ((sensorOrientation % 360) + 360) % 360
        val targetOutW = if (rot == 90 || rot == 270) dh else dw
        val targetOutH = if (rot == 90 || rot == 270) dw else dh
        ensureOutputBuffers(targetOutW, targetOutH)

        // Clear borders
        pixelBuf.fill(0)

        for (y in 1 until dh - 1) {
            val rowUp = (y - 1) * dw
            val rowMid = y * dw
            val rowDn = (y + 1) * dw
            for (x in 1 until dw - 1) {
                val tl = lumaBuf[rowUp + x - 1].toInt() and 0xFF
                val t = lumaBuf[rowUp + x].toInt() and 0xFF
                val tr = lumaBuf[rowUp + x + 1].toInt() and 0xFF
                val l = lumaBuf[rowMid + x - 1].toInt() and 0xFF
                val r = lumaBuf[rowMid + x + 1].toInt() and 0xFF
                val bl = lumaBuf[rowDn + x - 1].toInt() and 0xFF
                val b = lumaBuf[rowDn + x].toInt() and 0xFF
                val br = lumaBuf[rowDn + x + 1].toInt() and 0xFF

                val gx = -tl + tr - (l shl 1) + (r shl 1) - bl + br
                val gy = -tl - (t shl 1) - tr + bl + (b shl 1) + br
                val mag = abs(gx) + abs(gy)

                if (mag >= THRESHOLD_GREEN) {
                    val color = if (mag >= THRESHOLD_AMBER) COLOR_PEAK_AMBER else COLOR_PEAK_GREEN
                    val outIdx = when (rot) {
                        90 -> x * targetOutW + (dh - 1 - y)
                        270 -> (dw - 1 - x) * targetOutW + y
                        180 -> (dh - 1 - y) * targetOutW + (dw - 1 - x)
                        else -> y * targetOutW + x
                    }
                    pixelBuf[outIdx] = color
                }
            }
        }

        val targetBmp = if (useA) bitmapA else bitmapB
        useA = !useA
        targetBmp?.setPixels(pixelBuf, 0, targetOutW, 0, 0, targetOutW, targetOutH)
        return targetBmp
    }

    private fun ensureOutputBuffers(w: Int, h: Int) {
        if (w == outW && h == outH && bitmapA != null && bitmapB != null) return
        recycle()
        outW = w
        outH = h
        pixelBuf = IntArray(w * h)
        bitmapA = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bitmapB = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    }

    fun recycle() {
        bitmapA?.takeIf { !it.isRecycled }?.recycle()
        bitmapB?.takeIf { !it.isRecycled }?.recycle()
        bitmapA = null
        bitmapB = null
        outW = 0
        outH = 0
    }

    companion object {
        private const val TARGET_ANALYSIS_WIDTH = 480
        private const val THRESHOLD_GREEN = 175
        private const val THRESHOLD_AMBER = 300
        private const val COLOR_PEAK_GREEN: Int = 0xE600E676.toInt()
        private const val COLOR_PEAK_AMBER: Int = 0xFFFFC107.toInt()
    }
}
