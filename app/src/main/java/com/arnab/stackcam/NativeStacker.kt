package com.arnab.stackcam

import android.util.Log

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
            true
        } catch (e: UnsatisfiedLinkError) {
            Log.e(TAG, "Failed to load native stacking libraries", e)
            false
        }
    }

    /**
     * Aligns (gyroscope/IMU homography + ORB affine refinement) and focus-stacks [imagePaths]
     * into [outputPath] using crisp anti-watercolor sharpness weighting.
     *
     * @param imuHomographies Optional flat `frameCount * 9` row-major 3x3 homographies from `K*R_rel*K^-1`.
     * @param shakeScores Optional per-frame gyroscope angular speed in rad/s (penalizes motion-blurred frames).
     * @param frameWeights Optional per-frame sensor-reliability weights (from ISO + shutter + motion).
     * @param deghostMaskPath Optional AI subject/moving-region confidence mask PNG path.
     * @param sessionPlanesDir Optional directory where aligned `plane_00.jpg .. plane_{N-1}.jpg` are saved (q93).
     * @param focusMapOutputPath Optional path where 8-bit grayscale best-plane index map `focus_map.png` is saved.
     */
    external fun alignAndFocusStack(
        imagePaths: Array<String>,
        outputPath: String,
        imuHomographies: FloatArray? = null,
        shakeScores: FloatArray? = null,
        frameWeights: FloatArray? = null,
        deghostMaskPath: String? = null,
        sessionPlanesDir: String? = null,
        focusMapOutputPath: String? = null
    ): Boolean

    /**
     * Aligns (gyroscope/IMU homography + MTB refinement) and exposure-stacks [imagePaths] into [outputPath].
     */
    external fun alignAndExposureStack(
        imagePaths: Array<String>,
        outputPath: String,
        mode: Int,
        darkFramePath: String? = null,
        imuHomographies: FloatArray? = null,
        shakeScores: FloatArray? = null,
        frameWeights: FloatArray? = null,
        deghostMaskPath: String? = null
    ): Boolean
}
