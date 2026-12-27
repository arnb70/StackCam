package com.arnab.stackcam.storage

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Encodes a smooth ~2.5 s 30 fps H.264 MP4 pulling focus from Near -> Far -> Near
 * strictly across a session's real aligned optical planes (`plane_00.jpg .. plane_{N-1}.jpg`),
 * using Android `MediaCodec` + `MediaMuxer`, and saves it to `Movies/StackCam` via `MediaStore`.
 */
object FocusRackVideoExporter {
    private const val TAG = "FocusRackExporter"
    private const val MIME_TYPE = MediaFormat.MIMETYPE_VIDEO_AVC
    private const val FPS = 30
    private const val TOTAL_FRAMES = 75 // 2.5 seconds @ 30fps
    private const val MAX_VIDEO_EDGE = 1080
    private const val BIT_RATE = 8_000_000
    private const val TIMEOUT_US = 10_000L

    fun exportToMovies(context: Context, record: SessionRecord): Uri? {
        val frameCount = record.metadata.frameCount
        if (frameCount < 2 || !record.planeFile(0).exists()) {
            Log.w(TAG, "Session lacks >= 2 aligned planes for focus-rack export")
            return null
        }

        val planes = ArrayList<Bitmap>(frameCount)
        val tmpMp4 = File(context.cacheDir, "focus_rack_${System.currentTimeMillis()}.mp4")
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            // Decode aligned planes downscaled cleanly to <= 1080px max edge
            for (i in 0 until frameCount) {
                val bmp = SessionStore.decodeOrientedBitmap(
                    record.planeFile(i),
                    record.metadata.rotationDegrees,
                    MAX_VIDEO_EDGE
                ) ?: return null
                planes.add(bmp)
            }

            // Ensure even dimensions for H.264 encoder compatibility
            val rawW = planes[0].width
            val rawH = planes[0].height
            val width = (rawW / 2) * 2
            val height = (rawH / 2) * 2
            if (width < 64 || height < 64) return null

            val format = MediaFormat.createVideoFormat(MIME_TYPE, width, height).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
                )
                setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }

            encoder = MediaCodec.createEncoderByType(MIME_TYPE)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            muxer = MediaMuxer(tmpMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var trackIndex = -1
            val bufferInfo = MediaCodec.BufferInfo()

            val compositeBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(compositeBmp)
            val paintA = Paint(Paint.FILTER_BITMAP_FLAG)
            val paintB = Paint(Paint.FILTER_BITMAP_FLAG)
            val argbBuf = IntArray(width * height)
            val nv12Buf = ByteArray(width * height * 3 / 2)

            var inputDone = false
            var frameIndex = 0
            val frameDurationUs = 1_000_000L / FPS

            fun drainEncoder(endOfStream: Boolean) {
                if (endOfStream) {
                    runCatching { encoder.signalEndOfInputStream() }
                }
                while (true) {
                    val outIdx = encoder.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) break
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                trackIndex = muxer.addTrack(encoder.outputFormat)
                                muxer.start()
                                muxerStarted = true
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = encoder.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0 && muxerStarted) {
                                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                                    outBuf.position(bufferInfo.offset)
                                    outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                    muxer.writeSampleData(trackIndex, outBuf, bufferInfo)
                                }
                            }
                            encoder.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                break
                            }
                        }
                    }
                }
            }

            while (!inputDone) {
                val inIdx = encoder.dequeueInputBuffer(TIMEOUT_US)
                if (inIdx >= 0) {
                    if (frameIndex >= TOTAL_FRAMES) {
                        encoder.queueInputBuffer(
                            inIdx, 0, 0, frameIndex * frameDurationUs,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM
                        )
                        inputDone = true
                    } else {
                        // Ping-pong triangle wave: Near (0) -> Far (N-1) -> Near (0)
                        val progress = frameIndex.toFloat() / (TOTAL_FRAMES - 1).toFloat()
                        val triangle = if (progress <= 0.5f) progress * 2f else (1f - progress) * 2f
                        val planePos = triangle * (frameCount - 1)
                        val idxA = floor(planePos).toInt().coerceIn(0, frameCount - 1)
                        val idxB = min(idxA + 1, frameCount - 1)
                        val frac = (planePos - idxA).coerceIn(0f, 1f)

                        canvas.drawBitmap(planes[idxA], 0f, 0f, paintA)
                        if (idxB != idxA && frac > 0.01f) {
                            paintB.alpha = (frac * 255f).toInt().coerceIn(0, 255)
                            canvas.drawBitmap(planes[idxB], 0f, 0f, paintB)
                        }

                        compositeBmp.getPixels(argbBuf, 0, width, 0, 0, width, height)
                        argbToNv12(argbBuf, nv12Buf, width, height)

                        val inBuf = encoder.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            val putLen = min(inBuf.capacity(), nv12Buf.size)
                            inBuf.put(nv12Buf, 0, putLen)
                            encoder.queueInputBuffer(
                                inIdx, 0, putLen, frameIndex * frameDurationUs, 0
                            )
                        }
                        frameIndex++
                    }
                }
                drainEncoder(endOfStream = false)
            }
            drainEncoder(endOfStream = true)
            compositeBmp.recycle()

            if (!tmpMp4.exists() || tmpMp4.length() == 0L) {
                Log.e(TAG, "Encoded MP4 file is empty")
                return null
            }

            return saveMp4ToMediaStore(context, tmpMp4)
        } catch (e: Exception) {
            Log.e(TAG, "Focus-rack MP4 export failed", e)
            return null
        } finally {
            planes.forEach { if (!it.isRecycled) it.recycle() }
            planes.clear()
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            if (muxerStarted) {
                runCatching { muxer?.stop() }
            }
            runCatching { muxer?.release() }
            if (tmpMp4.exists()) tmpMp4.delete()
        }
    }

    private fun argbToNv12(argb: IntArray, nv12: ByteArray, width: Int, height: Int) {
        val frameSize = width * height
        var yIndex = 0
        var uvIndex = frameSize

        for (j in 0 until height) {
            for (i in 0 until width) {
                val c = argb[j * width + i]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF

                val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                nv12[yIndex++] = y.coerceIn(0, 255).toByte()

                if ((j and 1) == 0 && (i and 1) == 0) {
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    nv12[uvIndex++] = u.coerceIn(0, 255).toByte()
                    nv12[uvIndex++] = v.coerceIn(0, 255).toByte()
                }
            }
        }
    }

    private fun saveMp4ToMediaStore(context: Context, srcMp4: File): Uri? {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "STACK_RACK_$stamp.mp4"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/StackCam")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(srcMp4).use { inp -> inp.copyTo(out) }
            } ?: return null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            Log.i(TAG, "Exported focus-rack MP4 -> Movies/StackCam/$fileName ($uri)")
            uri
        } catch (e: Exception) {
            Log.e(TAG, "Failed writing MP4 to MediaStore", e)
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }
}
