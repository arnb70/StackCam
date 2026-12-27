package com.arnab.stackcam.storage

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Bulletproof 30 FPS H.264 Focus-Rack MP4 exporter using `COLOR_FormatSurface`
 * (zero manual YUV ByteBuffer conversion), strict multiples-of-16 dimensions (<= 1440px),
 * software encoder fallback (`c2.android.avc.encoder`), monotonic PTS, and safe
 * `cacheDir` -> `MediaStore.Video` copy into `DCIM/StackCam`.
 */
object FocusRackVideoExporter {
    private const val TAG = "FocusRackExporter"
    private const val MIME_TYPE = MediaFormat.MIMETYPE_VIDEO_AVC
    private const val FPS = 30
    private const val TOTAL_FRAMES = 75 // 2.5 seconds @ 30fps
    private const val MAX_VIDEO_EDGE = 1440
    private const val BIT_RATE = 12_000_000
    private const val TIMEOUT_US = 10_000L

    fun exportToMovies(
        context: Context,
        record: SessionRecord,
        rangeStartIdx: Int = 0,
        rangeEndIdx: Int = -1
    ): Uri? {
        val totalPlanes = record.metadata.frameCount
        if (totalPlanes < 2 || !record.planeFile(0).exists()) {
            Log.w(TAG, "Session lacks >= 2 aligned planes for focus-rack export")
            return null
        }

        val useStart: Int
        val useEnd: Int
        if (rangeEndIdx > rangeStartIdx && rangeStartIdx >= 0 && rangeEndIdx < totalPlanes) {
            useStart = rangeStartIdx
            useEnd = rangeEndIdx
        } else {
            useStart = 0
            useEnd = totalPlanes - 1
        }
        val activeCount = useEnd - useStart + 1
        if (activeCount < 2) return null

        val planes = ArrayList<Bitmap>(activeCount)
        val tmpMp4 = File(context.cacheDir, "focus_rack_${System.currentTimeMillis()}.mp4")
        var encoder: MediaCodec? = null
        var inputSurface: Surface? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var muxedFrameIndex = 0L

        try {
            // Decode selected aligned planes downscaled cleanly to <= 1440px
            for (i in useStart..useEnd) {
                val bmp = SessionStore.decodeOrientedBitmap(
                    record.planeFile(i),
                    record.metadata.rotationDegrees,
                    MAX_VIDEO_EDGE
                ) ?: return null
                planes.add(bmp)
            }

            // Guarantee multiples of 16, preserving aspect ratio, in [256, 1440]
            val srcW = planes[0].width.toFloat().coerceAtLeast(1f)
            val srcH = planes[0].height.toFloat().coerceAtLeast(1f)
            val scale = min(1f, MAX_VIDEO_EDGE.toFloat() / max(srcW, srcH))
            val videoW = ((srcW * scale).toInt() / 16 * 16).coerceAtLeast(256)
            val videoH = ((srcH * scale).toInt() / 16 * 16).coerceAtLeast(256)

            val format = MediaFormat.createVideoFormat(MIME_TYPE, videoW, videoH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }

            encoder = try {
                MediaCodec.createEncoderByType(MIME_TYPE).also {
                    it.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                }
            } catch (e: MediaCodec.CodecException) {
                Log.w(TAG, "Hardware AVC configure failed, falling back to c2.android.avc.encoder", e)
                MediaCodec.createByCodecName("c2.android.avc.encoder").also {
                    it.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                }
            }

            inputSurface = encoder.createInputSurface()
            encoder.start()

            muxer = MediaMuxer(tmpMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var trackIndex = -1
            val bufferInfo = MediaCodec.BufferInfo()
            val frameDurationUs = 1_000_000L / FPS
            val dstRect = Rect(0, 0, videoW, videoH)
            val paintA = Paint(Paint.FILTER_BITMAP_FLAG)
            val paintB = Paint(Paint.FILTER_BITMAP_FLAG)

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
                            val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (outBuf != null && bufferInfo.size > 0 && muxerStarted && !isConfig) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                bufferInfo.presentationTimeUs = muxedFrameIndex * frameDurationUs
                                muxer.writeSampleData(trackIndex, outBuf, bufferInfo)
                                muxedFrameIndex++
                            }
                            encoder.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                break
                            }
                        }
                    }
                }
            }

            for (frameIdx in 0 until TOTAL_FRAMES) {
                val progress = frameIdx.toFloat() / (TOTAL_FRAMES - 1).toFloat()
                // Ping-pong triangle wave: Near -> Far -> Near
                val triangle = if (progress <= 0.5f) progress * 2f else (1f - progress) * 2f
                val planePos = triangle * (activeCount - 1)
                val idxA = floor(planePos).toInt().coerceIn(0, activeCount - 1)
                val idxB = min(idxA + 1, activeCount - 1)
                val frac = (planePos - idxA).coerceIn(0f, 1f)

                val canvas = inputSurface.lockCanvas(null)
                try {
                    canvas.drawBitmap(planes[idxA], null, dstRect, paintA)
                    if (idxB != idxA && frac > 0.01f) {
                        paintB.alpha = (frac * 255f).toInt().coerceIn(0, 255)
                        canvas.drawBitmap(planes[idxB], null, dstRect, paintB)
                    }
                } finally {
                    inputSurface.unlockCanvasAndPost(canvas)
                }
                drainEncoder(endOfStream = false)
            }
            drainEncoder(endOfStream = true)

            if (muxerStarted && muxedFrameIndex > 0L) {
                muxer.stop()
            } else {
                Log.e(TAG, "Muxer produced zero frames")
                return null
            }

            if (!tmpMp4.exists() || tmpMp4.length() == 0L) {
                Log.e(TAG, "Encoded MP4 file is empty")
                return null
            }

            return copyToDcimStackCam(context, tmpMp4)
        } catch (e: Exception) {
            Log.e(TAG, "Focus-rack MP4 export failed", e)
            return null
        } finally {
            planes.forEach { if (!it.isRecycled) it.recycle() }
            runCatching { inputSurface?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { muxer?.release() }
            runCatching { tmpMp4.delete() }
        }
    }

    private fun copyToDcimStackCam(context: Context, tmpMp4: File): Uri? {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val displayName = "STACK_RACK_$ts.mp4"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/StackCam")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(tmpMp4).use { inp -> inp.copyTo(out) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.update(uri, ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }, null, null)
            }
            Log.i(TAG, "Saved Focus Rack MP4 to DCIM/StackCam: $displayName")
            uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            Log.e(TAG, "Failed writing MP4 to MediaStore", e)
            null
        }
    }
}
