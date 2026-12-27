package com.arnab.stackcam.ai

import android.graphics.Bitmap
import android.graphics.RectF
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class AutoSubjectResult(
    val label: String,
    val startIdx: Int,
    val endIdx: Int,
    val subjectBoxNorm: RectF
)

/**
 * 100% bundled, offline subject depth-bracket detector for the Refocus Editor ONLY.
 * Uses ML Kit SelfieSegmenter (SINGLE_IMAGE_MODE) + ObjectDetector (SINGLE_IMAGE_MODE).
 * Zero Play Services downloads; works completely offline in Airplane Mode.
 */
object RefocusAutoSubject {
    private const val TAG = "RefocusAutoSubject"
    private const val TIMEOUT_MS = 1_500L
    private const val MASK_THRESHOLD = 0.60f

    suspend fun detectSubjectBracket(
        allInFocusPreview: Bitmap,
        focusIndexMap: ByteArray,
        mapW: Int,
        mapH: Int,
        frameCount: Int
    ): AutoSubjectResult? = withContext(Dispatchers.Default) {
        if (allInFocusPreview.isRecycled || frameCount < 2 || mapW <= 0 || mapH <= 0 ||
            focusIndexMap.size < mapW * mapH
        ) {
            return@withContext null
        }

        val inputImage = InputImage.fromBitmap(allInFocusPreview, 0)
        val imgW = allInFocusPreview.width.toFloat().coerceAtLeast(1f)
        val imgH = allInFocusPreview.height.toFloat().coerceAtLeast(1f)

        // 1. Try SelfieSegmenter (Human full-person mask)
        val segOpts = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .build()
        val segmenter = Segmentation.getClient(segOpts)
        try {
            val mask = runCatching {
                Tasks.await(segmenter.process(inputImage), TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }.getOrNull()
            if (mask != null && mask.width > 0 && mask.height > 0) {
                val mw = mask.width
                val mh = mask.height
                val buf = mask.buffer
                buf.rewind()
                val fg = BooleanArray(mw * mh)
                var fgCount = 0
                for (i in 0 until mw * mh) {
                    val v = buf.getFloat(i * 4)
                    if (v >= MASK_THRESHOLD) {
                        fg[i] = true
                        fgCount++
                    }
                }
                val coverage = fgCount.toFloat() / (mw * mh).toFloat()
                if (coverage in 0.04f..0.85f) {
                    // Erode by 2 px to avoid background halo edges
                    val eroded = BooleanArray(mw * mh)
                    var minX = mw; var minY = mh; var maxX = -1; var maxY = -1
                    for (y in 2 until mh - 2) {
                        for (x in 2 until mw - 2) {
                            val idx = y * mw + x
                            if (!fg[idx]) continue
                            if (fg[idx - 2] && fg[idx + 2] && fg[idx - 2 * mw] && fg[idx + 2 * mw]) {
                                eroded[idx] = true
                                if (x < minX) minX = x
                                if (x > maxX) maxX = x
                                if (y < minY) minY = y
                                if (y > maxY) maxY = y
                            }
                        }
                    }
                    if (maxX > minX && maxY > minY) {
                        val hist = IntArray(frameCount)
                        var total = 0
                        for (my in 0 until mapH) {
                            val sy = (my * mh) / mapH
                            val sRow = sy * mw
                            val mRow = my * mapW
                            for (mx in 0 until mapW) {
                                val sx = (mx * mw) / mapW
                                if (eroded[sRow + sx]) {
                                    val idx = (focusIndexMap[mRow + mx].toInt() and 0xFF).coerceIn(0, frameCount - 1)
                                    hist[idx]++
                                    total++
                                }
                            }
                        }
                        if (total >= 8) {
                            val (sIdx, eIdx) = percentilesFromHistogram(hist, total)
                            val box = RectF(
                                (minX.toFloat() / mw).coerceIn(0f, 1f),
                                (minY.toFloat() / mh).coerceIn(0f, 1f),
                                (maxX.toFloat() / mw).coerceIn(0f, 1f),
                                (maxY.toFloat() / mh).coerceIn(0f, 1f)
                            )
                            return@withContext AutoSubjectResult("Human", sIdx, eIdx, box)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "SelfieSegmenter fallback: ${e.message}")
        } finally {
            runCatching { segmenter.close() }
        }

        // 2. Fallback to ObjectDetector (prominent central object)
        val objOpts = ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.SINGLE_IMAGE_MODE)
            .enableMultipleObjects()
            .enableClassification()
            .build()
        val detector = ObjectDetection.getClient(objOpts)
        var pickedBox: RectF? = null
        var pickedLabel = "Subject"
        try {
            val objs = runCatching {
                Tasks.await(detector.process(inputImage), TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }.getOrDefault(emptyList())
            val best = objs.maxByOrNull { obj ->
                val b = obj.boundingBox
                val area = (b.width() / imgW) * (b.height() / imgH)
                val dist = hypot((b.centerX() / imgW - 0.5f).toDouble(), (b.centerY() / imgH - 0.5f).toDouble()).toFloat()
                area * (1f - dist).coerceIn(0.2f, 1f)
            }
            if (best != null) {
                val r = best.boundingBox
                val rawBox = RectF(
                    (r.left / imgW).coerceIn(0f, 1f),
                    (r.top / imgH).coerceIn(0f, 1f),
                    (r.right / imgW).coerceIn(0f, 1f),
                    (r.bottom / imgH).coerceIn(0f, 1f)
                )
                // Inset by 12% on each side to avoid background corners
                val ix = rawBox.width() * 0.12f
                val iy = rawBox.height() * 0.12f
                pickedBox = RectF(
                    (rawBox.left + ix).coerceIn(0f, 1f),
                    (rawBox.top + iy).coerceIn(0f, 1f),
                    (rawBox.right - ix).coerceIn(0f, 1f),
                    (rawBox.bottom - iy).coerceIn(0f, 1f)
                )
                pickedLabel = best.labels.maxByOrNull { it.confidence }?.text?.ifBlank { "Subject" } ?: "Subject"
            }
        } catch (e: Exception) {
            Log.w(TAG, "ObjectDetector fallback: ${e.message}")
        } finally {
            runCatching { detector.close() }
        }

        // 3. Center 40% box fallback if nothing detected
        val box = pickedBox ?: RectF(0.30f, 0.30f, 0.70f, 0.70f)
        val x0 = (box.left * mapW).toInt().coerceIn(0, mapW - 1)
        val x1 = (box.right * mapW).toInt().coerceIn(x0, mapW - 1)
        val y0 = (box.top * mapH).toInt().coerceIn(0, mapH - 1)
        val y1 = (box.bottom * mapH).toInt().coerceIn(y0, mapH - 1)
        val hist = IntArray(frameCount)
        var total = 0
        for (y in y0..y1) {
            val row = y * mapW
            for (x in x0..x1) {
                val idx = (focusIndexMap[row + x].toInt() and 0xFF).coerceIn(0, frameCount - 1)
                hist[idx]++
                total++
            }
        }
        if (total == 0) return@withContext null
        val (sIdx, eIdx) = percentilesFromHistogram(hist, total)
        AutoSubjectResult(pickedLabel, sIdx, eIdx, box)
    }

    private fun percentilesFromHistogram(hist: IntArray, total: Int): Pair<Int, Int> {
        val loTarget = max(1, (total * 0.08f).toInt())
        val hiTarget = max(loTarget, (total * 0.92f).toInt())
        var cum = 0
        var startIdx = 0
        var endIdx = hist.lastIndex
        var gotStart = false
        for (i in hist.indices) {
            cum += hist[i]
            if (!gotStart && cum >= loTarget) {
                startIdx = i
                gotStart = true
            }
            if (cum >= hiTarget) {
                endIdx = i
                break
            }
        }
        return Pair(min(startIdx, endIdx), max(startIdx, endIdx))
    }
}
