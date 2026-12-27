package com.arnab.stackcam

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.arnab.stackcam.ai.AiMergeEngine
import com.arnab.stackcam.camera.CalibrationManager
import com.arnab.stackcam.camera.Camera2BracketingManager
import com.arnab.stackcam.camera.CameraCalibrationInfo
import com.arnab.stackcam.storage.GallerySaver
import com.arnab.stackcam.ui.StackMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.max

sealed interface ProcessingState {
    data object Idle : ProcessingState
    data class Capturing(val current: Int, val total: Int) : ProcessingState
    data class Merging(val label: String) : ProcessingState
    data class Saved(val uri: Uri, val thumbnail: Bitmap?, val message: String = "Saved to Pictures/StackCam") : ProcessingState
    data class Info(val message: String) : ProcessingState
    data class Error(val message: String) : ProcessingState
}

data class StackUiState(
    val mode: StackMode = StackMode.FOCUS,
    val minFocusDistance: Float = 0f,
    val supportsManualControl: Boolean = false,
    val supportsRaw: Boolean = false,
    val isRawEnabled: Boolean = false,
    val isAiMergeEnabled: Boolean = false,
    val aiStatusLabel: String = "Off",
    val nativeEngineReady: Boolean = false,
    val nearDiopter: Float = 0f,
    val farDiopter: Float = 0f,
    val focusFrameCount: Int = 7,
    val evStep: Float = 2.0f,
    val exposureFrameCount: Int = 3,
    val exposureMode: Int = NativeStacker.EXPOSURE_MODE_MERTENS,
    val calibrationInfo: CameraCalibrationInfo = CameraCalibrationInfo(),
    val hasDarkFrame: Boolean = false,
    val darkFrameSummary: String? = null,
    val useDarkFrameSubtraction: Boolean = false,
    val imuSensorStatus: String = "Unavailable",
    val showCalibrationDialog: Boolean = false,
    val processingState: ProcessingState = ProcessingState.Idle,
    val lastThumbnail: Bitmap? = null,
    val lastSavedUri: Uri? = null
) {
    val isBusy: Boolean
        get() = processingState is ProcessingState.Capturing ||
            processingState is ProcessingState.Merging
}

class StackCamViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "StackCamViewModel"
        private const val THUMBNAIL_MAX_WIDTH = 256
    }

    private val _uiState = MutableStateFlow(StackUiState())
    val uiState: StateFlow<StackUiState> = _uiState.asStateFlow()

    fun syncHardwareCapabilities(
        minFocusDistance: Float,
        supportsManualControl: Boolean,
        supportsRaw: Boolean,
        nativeEngineReady: Boolean,
        calibrationInfo: CameraCalibrationInfo,
        imuSensorStatus: String = "Unavailable"
    ) {
        val safeMax = max(0f, minFocusDistance)
        val existingDark = CalibrationManager.loadDarkFrameMeta(getApplication())
        _uiState.update { state ->
            val initializedNear = if (state.nearDiopter == 0f && state.minFocusDistance == 0f && safeMax > 0f) {
                safeMax.coerceAtMost(6.0f)
            } else {
                state.nearDiopter.coerceIn(0f, safeMax)
            }
            state.copy(
                minFocusDistance = safeMax,
                supportsManualControl = supportsManualControl,
                supportsRaw = supportsRaw,
                isRawEnabled = if (supportsRaw) state.isRawEnabled else false,
                nativeEngineReady = nativeEngineReady,
                nearDiopter = initializedNear,
                farDiopter = state.farDiopter.coerceIn(0f, safeMax),
                calibrationInfo = calibrationInfo,
                imuSensorStatus = imuSensorStatus,
                hasDarkFrame = existingDark != null,
                darkFrameSummary = existingDark?.let {
                    String.format(
                        Locale.US,
                        "%dx%d • ISO %d • %.1f ms",
                        it.width,
                        it.height,
                        it.iso,
                        it.exposureTimeNs / 1_000_000.0
                    )
                }
            )
        }
    }

    fun setMode(mode: StackMode) {
        if (_uiState.value.isBusy) return
        _uiState.update { it.copy(mode = mode) }
    }

    fun toggleRaw(cameraManager: Camera2BracketingManager) {
        val state = _uiState.value
        if (state.isBusy || !state.supportsRaw) return
        val next = !state.isRawEnabled
        _uiState.update { it.copy(isRawEnabled = next) }
        cameraManager.reconfigureRawOutput(next)
    }

    fun toggleAiMerge() {
        val state = _uiState.value
        if (state.isBusy) return
        val next = !state.isAiMergeEnabled
        _uiState.update {
            it.copy(
                isAiMergeEnabled = next,
                aiStatusLabel = if (next) "LiteRT GPU + Sensor fusion" else "Off"
            )
        }
    }

    fun setShowCalibrationDialog(show: Boolean) {
        if (_uiState.value.isBusy && show) return
        _uiState.update { it.copy(showCalibrationDialog = show) }
    }

    fun setUseDarkFrameSubtraction(enabled: Boolean) {
        if (_uiState.value.isBusy || !_uiState.value.hasDarkFrame) return
        _uiState.update { it.copy(useDarkFrameSubtraction = enabled) }
    }

    fun setNearDiopter(value: Float) {
        if (_uiState.value.isBusy) return
        _uiState.update { it.copy(nearDiopter = value.coerceIn(0f, it.minFocusDistance)) }
    }

    fun setFarDiopter(value: Float) {
        if (_uiState.value.isBusy) return
        _uiState.update { it.copy(farDiopter = value.coerceIn(0f, it.minFocusDistance)) }
    }

    fun setFocusFrameCount(count: Int) {
        if (_uiState.value.isBusy) return
        _uiState.update { it.copy(focusFrameCount = count.coerceIn(3, 15)) }
    }

    fun setEvStep(step: Float) {
        if (_uiState.value.isBusy) return
        _uiState.update { it.copy(evStep = step.coerceIn(0.5f, 3.0f)) }
    }

    fun setExposureFrameCount(count: Int) {
        if (_uiState.value.isBusy) return
        _uiState.update { it.copy(exposureFrameCount = if (count >= 5) 5 else 3) }
    }

    fun setExposureMode(mode: Int) {
        if (_uiState.value.isBusy) return
        _uiState.update { it.copy(exposureMode = mode) }
    }

    fun clearTransientState() {
        _uiState.update { state ->
            when (state.processingState) {
                is ProcessingState.Saved,
                is ProcessingState.Info,
                is ProcessingState.Error -> state.copy(processingState = ProcessingState.Idle)
                else -> state
            }
        }
    }

    fun captureMasterDarkFrame(cameraManager: Camera2BracketingManager) {
        if (_uiState.value.isBusy) return
        val appContext = getApplication<Application>()
        _uiState.update {
            it.copy(
                showCalibrationDialog = false,
                processingState = ProcessingState.Capturing(0, 3)
            )
        }

        viewModelScope.launch {
            try {
                val batch = cameraManager.captureDarkFrames(frameCount = 3) { current, total ->
                    _uiState.update {
                        it.copy(processingState = ProcessingState.Capturing(current, total))
                    }
                }
                if (batch == null || batch.framePaths.isEmpty()) {
                    _uiState.update {
                        it.copy(processingState = ProcessingState.Error("Dark frame capture failed."))
                    }
                    return@launch
                }

                _uiState.update {
                    it.copy(processingState = ProcessingState.Merging("Building master dark frame..."))
                }

                val meta = withContext(Dispatchers.Default) {
                    CalibrationManager.buildAndSaveMasterDarkFrame(
                        context = appContext,
                        framePaths = batch.framePaths,
                        iso = batch.iso,
                        exposureTimeNs = batch.exposureTimeNs
                    )
                }

                if (meta == null) {
                    _uiState.update {
                        it.copy(processingState = ProcessingState.Error("Failed saving master dark frame."))
                    }
                    return@launch
                }

                _uiState.update {
                    it.copy(
                        hasDarkFrame = true,
                        useDarkFrameSubtraction = true,
                        darkFrameSummary = String.format(
                            Locale.US,
                            "%dx%d • ISO %d • %.1f ms",
                            meta.width,
                            meta.height,
                            meta.iso,
                            meta.exposureTimeNs / 1_000_000.0
                        ),
                        processingState = ProcessingState.Info("Master dark frame calibrated")
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Dark frame calibration failed", e)
                _uiState.update {
                    it.copy(processingState = ProcessingState.Error(e.message ?: "Dark calibration error"))
                }
            } finally {
                withContext(Dispatchers.IO) {
                    File(appContext.cacheDir, "stack_tmp").listFiles()?.forEach { it.delete() }
                }
            }
        }
    }

    /**
     * Runs the full capture -> optional RAW DNG save -> native OpenCV merge -> MediaStore save -> temp cleanup pipeline.
     */
    fun triggerCaptureAndStack(cameraManager: Camera2BracketingManager) {
        val snapshot = _uiState.value
        if (snapshot.isBusy) return

        val appContext = getApplication<Application>()
        val targetTotal = when (snapshot.mode) {
            StackMode.FOCUS -> snapshot.focusFrameCount
            StackMode.EXPOSURE -> snapshot.exposureFrameCount
        }
        _uiState.update { it.copy(processingState = ProcessingState.Capturing(0, targetTotal)) }

        viewModelScope.launch {
            val mergedFile = File(appContext.cacheDir, "stack_merged_output.jpg")
            val stackTmpDir = File(appContext.cacheDir, "stack_tmp")
            val aiEngine = if (snapshot.isAiMergeEnabled) AiMergeEngine(appContext) else null
            try {
                // 1. Capture bracketed frames (with IMU 3D orientation + sensor fusion bundle + optional RAW DNGs)
                val captureResult = when (snapshot.mode) {
                    StackMode.FOCUS -> cameraManager.captureFocusBracket(
                        nearDiopter = snapshot.nearDiopter,
                        farDiopter = snapshot.farDiopter,
                        frameCount = snapshot.focusFrameCount,
                        isRawEnabled = snapshot.isRawEnabled
                    ) { current, total ->
                        _uiState.update {
                            it.copy(processingState = ProcessingState.Capturing(current, total))
                        }
                    }

                    StackMode.EXPOSURE -> cameraManager.captureExposureBracket(
                        evStep = snapshot.evStep,
                        frameCount = snapshot.exposureFrameCount,
                        mode = snapshot.exposureMode,
                        isRawEnabled = snapshot.isRawEnabled
                    ) { current, total ->
                        _uiState.update {
                            it.copy(processingState = ProcessingState.Capturing(current, total))
                        }
                    }
                }

                if (captureResult.framePaths.isEmpty()) {
                    _uiState.update {
                        it.copy(processingState = ProcessingState.Error("No frames captured. Check camera preview."))
                    }
                    return@launch
                }

                // 2. Optional AI-Assisted Merge: sensor prior + LiteRT de-ghost/subject mask
                var frameWeights: FloatArray? = null
                var deghostMaskFile: File? = null
                if (aiEngine != null) {
                    _uiState.update {
                        it.copy(processingState = ProcessingState.Merging("Analyzing sensor data & AI masks..."))
                    }
                    frameWeights = aiEngine.computeSensorWeights(captureResult.sensorBundle)
                    deghostMaskFile = aiEngine.generateDeghostMask(captureResult.framePaths, stackTmpDir)
                    _uiState.update { it.copy(aiStatusLabel = aiEngine.statusLabel) }
                }

                // 3. Native OpenCV IMU-guided alignment + anti-watercolor merging on Dispatchers.Default
                _uiState.update {
                    it.copy(processingState = ProcessingState.Merging("Merging stack..."))
                }

                val darkFramePath = if (
                    snapshot.mode == StackMode.EXPOSURE &&
                    snapshot.useDarkFrameSubtraction &&
                    snapshot.hasDarkFrame
                ) {
                    CalibrationManager.getMasterDarkFile(appContext).takeIf { it.exists() }?.absolutePath
                } else {
                    null
                }

                val mergeSucceeded = withContext(Dispatchers.Default) {
                    if (!NativeStacker.ensureLoaded()) {
                        return@withContext false
                    }
                    val pathArray = captureResult.framePaths.toTypedArray()
                    when (snapshot.mode) {
                        StackMode.FOCUS -> NativeStacker.alignAndFocusStack(
                            imagePaths = pathArray,
                            outputPath = mergedFile.absolutePath,
                            imuHomographies = captureResult.imuHomographies,
                            shakeScores = captureResult.shakeScores,
                            frameWeights = frameWeights,
                            deghostMaskPath = deghostMaskFile?.absolutePath
                        )

                        StackMode.EXPOSURE -> NativeStacker.alignAndExposureStack(
                            imagePaths = pathArray,
                            outputPath = mergedFile.absolutePath,
                            mode = snapshot.exposureMode,
                            darkFramePath = darkFramePath,
                            imuHomographies = captureResult.imuHomographies,
                            shakeScores = captureResult.shakeScores,
                            frameWeights = frameWeights,
                            deghostMaskPath = deghostMaskFile?.absolutePath
                        )
                    }
                }

                if (!mergeSucceeded || !mergedFile.exists() || mergedFile.length() == 0L) {
                    _uiState.update {
                        it.copy(processingState = ProcessingState.Error("Native stacking failed. Check Logcat."))
                    }
                    return@launch
                }

                // Stage 4: Optional high-ISO post-stack AI denoiser hook (ISO >= 800 only)
                aiEngine?.denoiseIfNeeded(mergedFile.absolutePath, captureResult.sensorBundle.averageIso)

                // 3. Save merged JPEG to MediaStore gallery & decode preview thumbnail
                val prefix = when (snapshot.mode) {
                    StackMode.FOCUS -> "STACK_FOCUS"
                    StackMode.EXPOSURE -> if (snapshot.exposureMode == NativeStacker.EXPOSURE_MODE_MERTENS) {
                        "STACK_HDR"
                    } else {
                        "STACK_NR"
                    }
                }

                val savedUri = withContext(Dispatchers.IO) {
                    GallerySaver.saveStackedJpeg(
                        context = appContext,
                        sourceFile = mergedFile,
                        prefix = prefix,
                        rotationDegrees = cameraManager.sensorOrientation
                    )
                }

                if (savedUri == null) {
                    _uiState.update {
                        it.copy(processingState = ProcessingState.Error("Failed to save image to gallery."))
                    }
                    return@launch
                }

                val thumbnail = withContext(Dispatchers.IO) {
                    decodeThumbnail(mergedFile, THUMBNAIL_MAX_WIDTH)
                }

                val savedMsg = if (snapshot.isRawEnabled && snapshot.supportsRaw) {
                    "Saved JPEG + RAW DNGs to Pictures/StackCam"
                } else {
                    "Saved to Pictures/StackCam"
                }

                Log.i(TAG, "Stack pipeline complete: $savedUri")
                _uiState.update {
                    it.copy(
                        processingState = ProcessingState.Saved(savedUri, thumbnail, savedMsg),
                        lastThumbnail = thumbnail ?: it.lastThumbnail,
                        lastSavedUri = savedUri
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Capture/stack pipeline failed", e)
                _uiState.update {
                    it.copy(processingState = ProcessingState.Error(e.message ?: "Unexpected error"))
                }
            } finally {
                // Always release LiteRT resources and delete temporary frames/masks/JSON.
                runCatching { aiEngine?.close() }
                withContext(Dispatchers.IO) {
                    if (stackTmpDir.exists()) {
                        stackTmpDir.listFiles()?.forEach { it.delete() }
                    }
                    if (mergedFile.exists()) {
                        mergedFile.delete()
                    }
                }
            }
        }
    }

    private fun decodeThumbnail(file: File, maxWidth: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sampleSize = 1
            while (bounds.outWidth / sampleSize > maxWidth) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to decode thumbnail", e)
            null
        }
    }
}
