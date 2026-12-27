package com.arnab.stackcam.ai

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.objects.DetectedObject
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.ObjectDetector
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

enum class FocusAutoMode(val label: String) {
    MANUAL("Manual"),
    ALL_IN_FOCUS("All"),
    HUMAN("Human"),
    PET("Pet"),
    SUBJECT("Subject")
}

data class DetectedSubject(
    val normalizedBox: RectF,          // 0f..1f in portrait viewfinder coordinates
    val label: String,                 // "Human", "Pet", "Subject"
    val confidence: Float,
    val centerPoint: PointF,           // 0f..1f AF metering target
    val trackingId: Int? = null
)

/**
 * 100% bundled, offline local AI subject detector powered by ML Kit:
 * - SelfieSegmenter (STREAM_MODE) for full-person foreground mask
 * - FaceDetector (FAST + tracking) for eye-line AF anchor & filtering human faces in PET mode
 * - ObjectDetector (STREAM_MODE + multiple + classification) for pets and general subjects
 *
 * Zero Play Services dynamic downloads; works offline in Airplane Mode from first launch.
 */
class SubjectFocusDetector : Closeable {

    companion object {
        private const val TAG = "SubjectFocusDetector"
        private const val MIN_INTERVAL_MS = 100L // ~10 FPS
        private const val MASK_FOREGROUND_THRESHOLD = 0.55f
        private const val CLIENT_TIMEOUT_MS = 450L
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val isRunning = AtomicBoolean(false)
    private val isClosed = AtomicBoolean(false)
    @Volatile
    private var lastRunMs: Long = 0L

    @Volatile
    private var lockedTrackingId: Int? = null

    private val selfieSegmenter: Segmenter by lazy {
        val opts = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.STREAM_MODE)
            .build()
        Segmentation.getClient(opts)
    }

    private val faceDetector: FaceDetector by lazy {
        val opts = FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .enableTracking()
            .build()
        FaceDetection.getClient(opts)
    }

    private val objectDetector: ObjectDetector by lazy {
        val opts = ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
            .enableMultipleObjects()
            .enableClassification()
            .build()
        ObjectDetection.getClient(opts)
    }

    fun clearLock() {
        lockedTrackingId = null
    }

    fun lockOnSubject(subject: DetectedSubject) {
        lockedTrackingId = subject.trackingId
    }

    /**
     * Submits a lightweight portrait [bitmap] (e.g. 480-640px wide) for offline ML inference.
     * Drops frames immediately if [mode] does not use AI, throttled (<100ms), or previous run is busy.
     * Always recycles [bitmap] when done.
     */
    fun processFrameAsync(
        bitmap: Bitmap,
        mode: FocusAutoMode,
        onResult: (List<DetectedSubject>, DetectedSubject?) -> Unit
    ) {
        if (isClosed.get() || (mode != FocusAutoMode.HUMAN && mode != FocusAutoMode.PET && mode != FocusAutoMode.SUBJECT)) {
            if (!bitmap.isRecycled) bitmap.recycle()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastRunMs < MIN_INTERVAL_MS || !isRunning.compareAndSet(false, true)) {
            if (!bitmap.isRecycled) bitmap.recycle()
            return
        }
        lastRunMs = now

        executor.execute {
            try {
                if (isClosed.get() || bitmap.isRecycled) return@execute
                val image = InputImage.fromBitmap(bitmap, 0)
                val w = bitmap.width.toFloat().coerceAtLeast(1f)
                val h = bitmap.height.toFloat().coerceAtLeast(1f)

                val subjects = when (mode) {
                    FocusAutoMode.HUMAN -> detectHuman(image, w, h)
                    FocusAutoMode.PET -> detectPet(image, w, h)
                    FocusAutoMode.SUBJECT -> detectSubject(image, bitmap, w, h)
                    else -> emptyList()
                }
                val primary = pickPrimary(subjects)
                if (!isClosed.get()) {
                    onResult(subjects, primary)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Offline subject detection skipped: ${e.message}")
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
                isRunning.set(false)
            }
        }
    }

    private fun detectHuman(image: InputImage, w: Float, h: Float): List<DetectedSubject> {
        val segTask = selfieSegmenter.process(image)
        val faceTask = faceDetector.process(image)
        val maskBox = runCatching {
            val mask = Tasks.await(segTask, CLIENT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            computeMaskBoundingBox(mask.buffer, mask.width, mask.height)
        }.getOrNull()

        val faces = runCatching {
            Tasks.await(faceTask, CLIENT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }.getOrDefault(emptyList())

        val primaryFace = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
        val faceCenter = primaryFace?.boundingBox?.let { r ->
            PointF(
                (r.centerX() / w).coerceIn(0f, 1f),
                ((r.top + r.height() * 0.38f) / h).coerceIn(0f, 1f)
            )
        }

        if (maskBox != null) {
            val center = faceCenter ?: PointF(
                maskBox.centerX().coerceIn(0f, 1f),
                (maskBox.top + maskBox.height() * 0.28f).coerceIn(0f, 1f)
            )
            return listOf(
                DetectedSubject(
                    normalizedBox = maskBox,
                    label = "Human",
                    confidence = if (primaryFace != null) 0.95f else 0.80f,
                    centerPoint = center,
                    trackingId = primaryFace?.trackingId
                )
            )
        }

        if (primaryFace != null) {
            val fb = normalizeRect(primaryFace.boundingBox, w, h)
            val expanded = RectF(
                (fb.left - fb.width() * 0.45f).coerceIn(0f, 1f),
                (fb.top - fb.height() * 0.25f).coerceIn(0f, 1f),
                (fb.right + fb.width() * 0.45f).coerceIn(0f, 1f),
                (fb.bottom + fb.height() * 1.9f).coerceIn(0f, 1f)
            )
            return listOf(
                DetectedSubject(
                    normalizedBox = expanded,
                    label = "Human",
                    confidence = 0.85f,
                    centerPoint = faceCenter ?: PointF(fb.centerX(), fb.centerY()),
                    trackingId = primaryFace.trackingId
                )
            )
        }
        return emptyList()
    }

    private fun detectPet(image: InputImage, w: Float, h: Float): List<DetectedSubject> {
        val objTask = objectDetector.process(image)
        val faceTask = faceDetector.process(image)
        val objects = runCatching {
            Tasks.await(objTask, CLIENT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }.getOrDefault(emptyList())
        val humanFaces = runCatching {
            Tasks.await(faceTask, CLIENT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }.getOrDefault(emptyList()).map { normalizeRect(it.boundingBox, w, h) }

        val candidates = objects.mapNotNull { obj ->
            val box = normalizeRect(obj.boundingBox, w, h)
            if (box.width() < 0.06f || box.height() < 0.06f) return@mapNotNull null
            val overlapsHumanFace = humanFaces.any { face -> RectF.intersects(box, face) }
            if (overlapsHumanFace) return@mapNotNull null
            val conf = obj.labels.maxOfOrNull { it.confidence } ?: 0.65f
            val anchor = PointF(
                box.centerX().coerceIn(0f, 1f),
                (box.top + box.height() * 0.35f).coerceIn(0f, 1f)
            )
            DetectedSubject(
                normalizedBox = box,
                label = "Pet",
                confidence = conf,
                centerPoint = anchor,
                trackingId = obj.trackingId
            )
        }

        return candidates.sortedByDescending { scoreObject(it) }
    }

    private fun detectSubject(
        image: InputImage,
        bitmap: Bitmap,
        w: Float,
        h: Float
    ): List<DetectedSubject> {
        val objects: List<DetectedObject> = runCatching {
            Tasks.await(objectDetector.process(image), CLIENT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }.getOrDefault(emptyList())

        val mapped = objects.mapNotNull { obj ->
            val box = normalizeRect(obj.boundingBox, w, h)
            if (box.width() < 0.05f || box.height() < 0.05f) return@mapNotNull null
            val conf = obj.labels.maxOfOrNull { it.confidence } ?: 0.65f
            DetectedSubject(
                normalizedBox = box,
                label = "Subject",
                confidence = conf,
                centerPoint = PointF(box.centerX().coerceIn(0f, 1f), box.centerY().coerceIn(0f, 1f)),
                trackingId = obj.trackingId
            )
        }.sortedByDescending { scoreObject(it) }

        if (mapped.isNotEmpty()) return mapped

        // Offline fallback: fast local edge-energy centroid box for macro/tabletop subjects
        val fallbackBox = computeEdgeEnergyBox(bitmap) ?: RectF(0.30f, 0.30f, 0.70f, 0.70f)
        return listOf(
            DetectedSubject(
                normalizedBox = fallbackBox,
                label = "Subject",
                confidence = 0.50f,
                centerPoint = PointF(fallbackBox.centerX(), fallbackBox.centerY()),
                trackingId = null
            )
        )
    }

    private fun pickPrimary(subjects: List<DetectedSubject>): DetectedSubject? {
        if (subjects.isEmpty()) return null
        val lockedId = lockedTrackingId
        if (lockedId != null) {
            subjects.firstOrNull { it.trackingId == lockedId }?.let { return it }
            lockedTrackingId = null
        }
        return subjects.first()
    }

    private fun scoreObject(s: DetectedSubject): Float {
        val area = s.normalizedBox.width() * s.normalizedBox.height()
        val dist = hypot((s.centerPoint.x - 0.5f).toDouble(), (s.centerPoint.y - 0.5f).toDouble()).toFloat()
        val centerBonus = (1f - dist).coerceIn(0.2f, 1f)
        return area * centerBonus * (0.5f + s.confidence * 0.5f)
    }

    private fun computeMaskBoundingBox(
        buffer: java.nio.ByteBuffer,
        mw: Int,
        mh: Int
    ): RectF? {
        if (mw <= 0 || mh <= 0) return null
        buffer.rewind()
        var minX = mw
        var minY = mh
        var maxX = -1
        var maxY = -1
        var count = 0
        val step = 2
        for (y in 0 until mh step step) {
            val rowOffset = y * mw * 4
            for (x in 0 until mw step step) {
                val conf = buffer.getFloat(rowOffset + x * 4)
                if (conf >= MASK_FOREGROUND_THRESHOLD) {
                    count++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        val minPixels = max(12, ((mw / step) * (mh / step)) / 80)
        if (count < minPixels || maxX <= minX || maxY <= minY) return null
        return RectF(
            (minX.toFloat() / mw).coerceIn(0f, 1f),
            (minY.toFloat() / mh).coerceIn(0f, 1f),
            (maxX.toFloat() / mw).coerceIn(0f, 1f),
            (maxY.toFloat() / mh).coerceIn(0f, 1f)
        )
    }

    private fun computeEdgeEnergyBox(bitmap: Bitmap): RectF? {
        val sw = 48
        val sh = max(24, (sw * bitmap.height) / max(1, bitmap.width))
        val scaled = Bitmap.createScaledBitmap(bitmap, sw, sh, false)
        val pixels = IntArray(sw * sh)
        scaled.getPixels(pixels, 0, sw, 0, 0, sw, sh)
        if (scaled !== bitmap) scaled.recycle()

        var sumX = 0f
        var sumY = 0f
        var sumE = 0f
        for (y in 2 until sh - 2) {
            val row = y * sw
            for (x in 2 until sw - 2) {
                val c = luma(pixels[row + x])
                val e = abs(c - luma(pixels[row + x + 1])) + abs(c - luma(pixels[row + sw + x]))
                if (e > 22f) {
                    sumX += x * e
                    sumY += y * e
                    sumE += e
                }
            }
        }
        if (sumE <= 100f) return null
        val cx = ((sumX / sumE) / sw).coerceIn(0.22f, 0.78f)
        val cy = ((sumY / sumE) / sh).coerceIn(0.22f, 0.78f)
        val halfW = 0.22f
        val halfH = 0.22f
        return RectF(
            (cx - halfW).coerceIn(0f, 1f),
            (cy - halfH).coerceIn(0f, 1f),
            (cx + halfW).coerceIn(0f, 1f),
            (cy + halfH).coerceIn(0f, 1f)
        )
    }

    private fun luma(argb: Int): Float {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return 0.299f * r + 0.587f * g + 0.114f * b
    }

    private fun normalizeRect(rect: Rect, w: Float, h: Float): RectF = RectF(
        (rect.left / w).coerceIn(0f, 1f),
        (rect.top / h).coerceIn(0f, 1f),
        (rect.right / w).coerceIn(0f, 1f),
        (rect.bottom / h).coerceIn(0f, 1f)
    )

    override fun close() {
        if (!isClosed.compareAndSet(false, true)) return
        executor.shutdown()
        runCatching { selfieSegmenter.close() }
        runCatching { faceDetector.close() }
        runCatching { objectDetector.close() }
    }
}
