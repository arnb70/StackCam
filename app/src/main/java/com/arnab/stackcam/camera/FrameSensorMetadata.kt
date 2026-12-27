package com.arnab.stackcam.camera

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Per-frame Camera2 + IMU hardware metadata captured alongside each bracket frame.
 */
data class FrameSensorMetadata(
    val index: Int,
    val focusDistanceDiopter: Float,
    val exposureTimeNs: Long,
    val iso: Int,
    val gyroShiftMagnitude: Float,
    val blackLevel: IntArray?,
    val whiteLevel: Int?,
    val lensShadingAvailable: Boolean
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("index", index)
        put("focus_distance_diopter", focusDistanceDiopter.toDouble())
        put("exposure_time_ns", exposureTimeNs)
        put("iso", iso)
        put("gyro_shift_magnitude", gyroShiftMagnitude.toDouble())
        blackLevel?.let { arr -> put("black_level", JSONArray().apply { arr.forEach(::put) }) }
        whiteLevel?.let { put("white_level", it) }
        put("lens_shading_available", lensShadingAvailable)
    }
}

/**
 * Structured sensor fusion bundle passed alongside captured frame paths to [com.arnab.stackcam.ai.AiMergeEngine]
 * and the native C++ OpenCV stacking engine.
 */
data class SensorFusionBundle(
    val frames: List<FrameSensorMetadata>,
    val imuHomographies: FloatArray? = null,
    val shakeScores: FloatArray? = null
) {
    companion object {
        private const val TAG = "SensorFusionBundle"
        const val SENSOR_META_FILENAME = "sensor_meta.json"
    }

    val averageIso: Int
        get() = if (frames.isEmpty()) 0 else frames.map { it.iso }.average().roundToInt()

    /**
     * Writes `sensor_meta.json` into [cacheTmpDir] for inspection or optional external tools.
     */
    fun writeSensorMetaJson(cacheTmpDir: File): File? {
        return try {
            if (!cacheTmpDir.exists()) cacheTmpDir.mkdirs()
            val array = JSONArray()
            frames.forEach { array.put(it.toJson()) }
            val outFile = File(cacheTmpDir, SENSOR_META_FILENAME)
            outFile.writeText(array.toString(2))
            Log.d(TAG, "Wrote ${frames.size} entries -> ${outFile.absolutePath}")
            outFile
        } catch (e: Exception) {
            Log.w(TAG, "Failed writing $SENSOR_META_FILENAME", e)
            null
        }
    }

    /**
     * Computes normalized reliability weights (0.1..1.0) per frame from hardware sensor telemetry:
     * - Higher ISO lowers reliability (higher shot/read noise).
     * - Slow shutter speed combined with high gyro shake strongly penalizes motion-blur risk.
     */
    fun computeReliabilityWeights(): FloatArray {
        if (frames.isEmpty()) return FloatArray(0)
        val raw = FloatArray(frames.size)
        var maxScore = 0f

        for (i in frames.indices) {
            val f = frames[i]
            val isoPenalty = 1.0f / (1.0f + (max(100, f.iso) - 100) / 800.0f)
            val expSec = f.exposureTimeNs / 1_000_000_000.0
            val motionProduct = (expSec * 30.0) * f.gyroShiftMagnitude.toDouble()
            val blurPenalty = exp(-motionProduct * 2.5).toFloat().coerceIn(0.15f, 1.0f)
            val score = (isoPenalty * blurPenalty).coerceAtLeast(0.05f)
            raw[i] = score
            if (score > maxScore) maxScore = score
        }

        if (maxScore <= 1e-5f) {
            return FloatArray(frames.size) { 1.0f }
        }
        return FloatArray(frames.size) { i -> (raw[i] / maxScore).coerceIn(0.1f, 1.0f) }
    }

    /**
     * Returns indices ordered monotonically from near focus (highest diopter) to far focus (0 D).
     */
    fun monotonicFocusOrdering(): List<Int> {
        return frames.indices.sortedByDescending { frames[it].focusDistanceDiopter }
    }
}
