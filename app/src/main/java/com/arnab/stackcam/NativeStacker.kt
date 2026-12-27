package com.arnab.stackcam

import android.util.Log
import com.arnab.stackcam.util.CrashLogger

/**
 * JNI bridge to the native C++ OpenCV stacking engine (`libstacking_engine.so`).
 */
object NativeStacker {
    private const val TAG = "NativeStacker"

    const val EXPOSURE_MODE_MERTENS = 0
    const val EXPOSURE_MODE_NOISE_REDUCTION = 1

    @Volatile
    private var librariesLoaded = false

    init {
        ensureLoaded()
    }

    /**
     * Safely loads OpenCV and `stacking_engine` once without crashing on duplicate calls.
     */
    @Synchronized
    fun ensureLoaded(): Boolean {
        if (librariesLoaded) return true
        return try {
            try {
                System.loadLibrary("opencv_java4")
            } catch (e: UnsatisfiedLinkError) {
                Log.w(TAG, "opencv_java4 load notice: ${e.message}")
            }
            System.loadLibrary("stacking_engine")
            librariesLoaded = true
            CrashLogger.breadcrumb("JNI stacking_engine loaded")
            true
        } catch (e: UnsatisfiedLinkError) {
            CrashLogger.logError(TAG, "Failed to load native stacking libraries", e)
            false
        }
    }

    /**
     * Aligns (gyroscope/IMU homography + sequential ORB/ECC single-resample affine) and focus-stacks
     * [imagePaths] into [outputPath] using adaptive flat-region blending and 4–6 level [0,1] pyramids.
     *
     * @param sessionPlanesDir Optional directory where aligned `plane_00.jpg .. plane_{N-1}.jpg` (q95) are saved.
     * @param focusMapOutputPath Optional path where 8-bit grayscale best-plane index map `focus_map.png` is saved.
     * @param workerThreads OpenCV worker thread count (clamped natively to `[2, 6]`).
     * @param highMemMode On >= 12 GB devices, keeps aligned frames in RAM during merge and writes planes in parallel after `merged.jpg`.
     * @param timingsOut Optional length-4 array filled natively with `[loadMs, alignMs, mergeMs, saveMs]`.
     */
    external fun alignAndFocusStack(
        imagePaths: Array<String>,
        outputPath: String,
        imuHomographies: FloatArray? = null,
        shakeScores: FloatArray? = null,
        frameWeights: FloatArray? = null,
        deghostMaskPath: String? = null,
        sessionPlanesDir: String? = null,
        focusMapOutputPath: String? = null,
        workerThreads: Int = 4,
        highMemMode: Boolean = false,
        timingsOut: LongArray? = null,
        noiseFloorScale: Float = 1.0f,
        alignRoiMargin: Float = 0.12f,
        maxScaleDelta: Float = 0.10f
    ): Boolean

    /**
     * Zero-JPEG-roundtrip direct-buffer focus stacking entry point.
     * Consumes tightly packed planar I420 [yBuffers]/[uBuffers]/[vBuffers] directly from RAM:
     * - Full-res Y plane feeds IMU check, ORB/ECC alignment, and 0.5x Laplacian scoring directly (zero BGR2GRAY).
     * - Converts aligned frames once to BGR/CV_32FC3 right before photometric matching & pyramid blending.
     */
    external fun alignAndFocusStackYuv(
        yBuffers: Array<java.nio.ByteBuffer>,
        uBuffers: Array<java.nio.ByteBuffer>,
        vBuffers: Array<java.nio.ByteBuffer>,
        width: Int,
        height: Int,
        outputPath: String,
        imuHomographies: FloatArray? = null,
        shakeScores: FloatArray? = null,
        frameWeights: FloatArray? = null,
        deghostMaskPath: String? = null,
        sessionPlanesDir: String? = null,
        focusMapOutputPath: String? = null,
        workerThreads: Int = 4,
        highMemMode: Boolean = false,
        timingsOut: LongArray? = null,
        noiseFloorScale: Float = 1.0f,
        alignRoiMargin: Float = 0.12f,
        maxScaleDelta: Float = 0.10f
    ): Boolean

    /**
     * Aligns (gyroscope/IMU homography + MTB refinement) and exposure-stacks [imagePaths] into [outputPath].
     *
     * @param timingsOut Optional length-4 array filled natively with `[loadMs, alignMs, mergeMs, saveMs]`.
     */
    external fun alignAndExposureStack(
        imagePaths: Array<String>,
        outputPath: String,
        mode: Int,
        darkFramePath: String? = null,
        imuHomographies: FloatArray? = null,
        shakeScores: FloatArray? = null,
        frameWeights: FloatArray? = null,
        deghostMaskPath: String? = null,
        workerThreads: Int = 4,
        timingsOut: LongArray? = null
    ): Boolean

    /** Writes a 16-bit LinearRaw DNG 1.4 file (`merged_stack.dng`) from [jpegPath]. */
    external fun writeLinearDngFromJpeg(
        jpegPath: String,
        outputDngPath: String,
        cameraModel: String,
        orientationDeg: Int
    ): Boolean
}
