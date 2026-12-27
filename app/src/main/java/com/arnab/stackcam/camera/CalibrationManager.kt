package com.arnab.stackcam.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraCharacteristics
import android.os.Build
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class CameraCalibrationInfo(
    val focusDistanceCalibration: String = "UNKNOWN",
    val intrinsicCalibration: FloatArray? = null,
    val lensDistortion: FloatArray? = null,
    val blackLevelPattern: IntArray? = null,
    val whiteLevel: Int? = null,
    val supportsLensShadingMap: Boolean = false
) {
    fun toJson(extraIso: Int? = null, extraExposureNs: Long? = null): JSONObject {
        return JSONObject().apply {
            put("focus_distance_calibration", focusDistanceCalibration)
            put("supports_lens_shading_map", supportsLensShadingMap)
            whiteLevel?.let { put("sensor_white_level", it) }
            blackLevelPattern?.let { pattern ->
                put("sensor_black_level_pattern", JSONArray().apply { pattern.forEach(::put) })
            }
            intrinsicCalibration?.let { arr ->
                put("lens_intrinsic_calibration", JSONArray().apply { arr.forEach { put(it.toDouble()) } })
            }
            lensDistortion?.let { arr ->
                put("lens_distortion", JSONArray().apply { arr.forEach { put(it.toDouble()) } })
            }
            extraIso?.let { put("last_iso", it) }
            extraExposureNs?.let { put("last_exposure_ns", it) }
        }
    }
}

data class DarkFrameMeta(
    val filePath: String,
    val iso: Int,
    val exposureTimeNs: Long,
    val width: Int,
    val height: Int
)

/**
 * Inspects hardware lens/sensor calibration characteristics, writes `calibration_meta.json`,
 * and manages optional master dark-frame calibration (`master_dark.png`).
 */
object CalibrationManager {
    private const val TAG = "CalibrationManager"
    private const val MASTER_DARK_FILE = "master_dark.png"
    private const val MASTER_DARK_META_FILE = "master_dark_meta.json"
    private const val CALIBRATION_META_FILE = "calibration_meta.json"

    fun inspectCharacteristics(
        characteristics: CameraCharacteristics?,
        supportsLensShadingMap: Boolean
    ): CameraCalibrationInfo {
        if (characteristics == null) return CameraCalibrationInfo()

        val focusCal = when (characteristics.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION)) {
            CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED -> "CALIBRATED"
            CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE -> "APPROXIMATE"
            CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED -> "UNCALIBRATED"
            else -> "UNKNOWN"
        }

        val intrinsics = characteristics.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
        val distortion = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            characteristics.get(CameraCharacteristics.LENS_DISTORTION)
        } else {
            null
        }

        val blackPatternObj = characteristics.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
        val blackLevels = blackPatternObj?.let { pattern ->
            IntArray(4).also { arr -> pattern.copyTo(arr, 0) }
        }
        val whiteLevel = characteristics.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL)

        return CameraCalibrationInfo(
            focusDistanceCalibration = focusCal,
            intrinsicCalibration = intrinsics,
            lensDistortion = distortion,
            blackLevelPattern = blackLevels,
            whiteLevel = whiteLevel,
            supportsLensShadingMap = supportsLensShadingMap
        )
    }

    /**
     * Saves a JSON summary of calibration metadata to app files (or an explicit directory).
     */
    fun saveCalibrationMetaJson(
        context: Context,
        info: CameraCalibrationInfo,
        outputDir: File = context.filesDir,
        iso: Int? = null,
        exposureTimeNs: Long? = null
    ): File? {
        return try {
            if (!outputDir.exists()) outputDir.mkdirs()
            val outFile = File(outputDir, CALIBRATION_META_FILE)
            outFile.writeText(info.toJson(iso, exposureTimeNs).toString(2))
            Log.i(TAG, "Saved calibration metadata -> ${outFile.absolutePath}")
            outFile
        } catch (e: Exception) {
            Log.e(TAG, "Failed saving calibration_meta.json", e)
            null
        }
    }

    fun getMasterDarkFile(context: Context): File = File(context.filesDir, MASTER_DARK_FILE)

    fun loadDarkFrameMeta(context: Context): DarkFrameMeta? {
        val metaFile = File(context.filesDir, MASTER_DARK_META_FILE)
        val darkFile = getMasterDarkFile(context)
        if (!metaFile.exists() || !darkFile.exists()) return null
        return try {
            val json = JSONObject(metaFile.readText())
            DarkFrameMeta(
                filePath = darkFile.absolutePath,
                iso = json.optInt("iso", 0),
                exposureTimeNs = json.optLong("exposure_time_ns", 0L),
                width = json.optInt("width", 0),
                height = json.optInt("height", 0)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed reading master dark metadata", e)
            null
        }
    }

    /**
     * Averages multiple dark frames pixel-by-pixel without alignment shifts and stores the
     * result as a lossless PNG in `context.filesDir/master_dark.png`.
     */
    fun buildAndSaveMasterDarkFrame(
        context: Context,
        framePaths: List<String>,
        iso: Int,
        exposureTimeNs: Long
    ): DarkFrameMeta? {
        if (framePaths.isEmpty()) return null

        return try {
            val first = BitmapFactory.decodeFile(framePaths.first()) ?: return null
            val width = first.width
            val height = first.height
            val totalPixels = width * height

            val sumR = IntArray(totalPixels)
            val sumG = IntArray(totalPixels)
            val sumB = IntArray(totalPixels)
            val rowPixels = IntArray(totalPixels)

            var validCount = 0
            for (path in framePaths) {
                val bmp = if (validCount == 0 && path == framePaths.first()) {
                    first
                } else {
                    BitmapFactory.decodeFile(path) ?: continue
                }
                if (bmp.width != width || bmp.height != height) {
                    bmp.recycle()
                    continue
                }
                bmp.getPixels(rowPixels, 0, width, 0, 0, width, height)
                for (i in 0 until totalPixels) {
                    val p = rowPixels[i]
                    sumR[i] += (p shr 16) and 0xFF
                    sumG[i] += (p shr 8) and 0xFF
                    sumB[i] += p and 0xFF
                }
                bmp.recycle()
                validCount++
            }

            if (validCount == 0) return null

            for (i in 0 until totalPixels) {
                val r = (sumR[i] / validCount).coerceIn(0, 255)
                val g = (sumG[i] / validCount).coerceIn(0, 255)
                val b = (sumB[i] / validCount).coerceIn(0, 255)
                rowPixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }

            val darkBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            darkBitmap.setPixels(rowPixels, 0, width, 0, 0, width, height)

            val darkFile = getMasterDarkFile(context)
            FileOutputStream(darkFile).use { out ->
                darkBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            darkBitmap.recycle()

            val metaJson = JSONObject().apply {
                put("iso", iso)
                put("exposure_time_ns", exposureTimeNs)
                put("width", width)
                put("height", height)
                put("frame_count", validCount)
            }
            File(context.filesDir, MASTER_DARK_META_FILE).writeText(metaJson.toString(2))

            Log.i(TAG, "Saved master dark frame (${width}x${height}, ISO $iso, ${exposureTimeNs}ns) -> ${darkFile.absolutePath}")
            DarkFrameMeta(darkFile.absolutePath, iso, exposureTimeNs, width, height)
        } catch (e: Exception) {
            Log.e(TAG, "Failed building master dark frame", e)
            null
        }
    }
}
