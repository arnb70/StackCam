package com.arnab.stackcam.camera

import android.media.Image
import java.nio.ByteBuffer
import kotlin.math.min

/**
 * Tightly packed planar `I420` (`Y`, `U`, `V`) direct-memory frame buffer captured
 * straight from `ImageReader` (`YUV_420_888`) with zero JPEG encode/decode round-trip.
 */
class YuvFrameBuffer(
    val width: Int,
    val height: Int,
    val yBuffer: ByteBuffer,
    val uBuffer: ByteBuffer,
    val vBuffer: ByteBuffer
) {
    companion object {
        /**
         * Copies an `ImageFormat.YUV_420_888` [image] into tightly packed direct [ByteBuffer]s
         * (planar I420 layout) so the C++ OpenCV engine can consume the Y plane directly as
         * grayscale and convert aligned frames once via `COLOR_YUV2BGR_I420`.
         */
        fun fromImage(image: Image): YuvFrameBuffer {
            val w = image.width
            val h = image.height
            val cw = w / 2
            val ch = h / 2

            val yBuf = ByteBuffer.allocateDirect(w * h)
            val uBuf = ByteBuffer.allocateDirect(cw * ch)
            val vBuf = ByteBuffer.allocateDirect(cw * ch)

            copyPlane(image.planes[0], w, h, yBuf)
            copyPlane(image.planes[1], cw, ch, uBuf)
            copyPlane(image.planes[2], cw, ch, vBuf)

            yBuf.rewind()
            uBuf.rewind()
            vBuf.rewind()
            return YuvFrameBuffer(w, h, yBuf, uBuf, vBuf)
        }

        private fun copyPlane(
            plane: Image.Plane,
            width: Int,
            height: Int,
            dst: ByteBuffer
        ) {
            val src = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride

            if (pixelStride == 1 && rowStride == width) {
                val limit = src.limit()
                val need = width * height
                src.position(0)
                if (limit >= need) {
                    val dup = src.duplicate()
                    dup.limit(need)
                    dst.put(dup)
                    return
                }
            }

            val rowData = ByteArray(rowStride)
            for (row in 0 until height) {
                val rowOffset = row * rowStride
                val avail = src.limit() - rowOffset
                if (avail <= 0) {
                    for (col in 0 until width) dst.put(0)
                    continue
                }
                src.position(rowOffset)
                val toRead = min(rowStride, avail)
                src.get(rowData, 0, toRead)
                if (pixelStride == 1) {
                    dst.put(rowData, 0, min(width, toRead))
                    if (toRead < width) {
                        for (c in toRead until width) dst.put(0)
                    }
                } else {
                    for (col in 0 until width) {
                        val idx = col * pixelStride
                        dst.put(if (idx < toRead) rowData[idx] else 0)
                    }
                }
            }
        }
    }
}
