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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

sealed interface ProcessingState {
    data object Idle : ProcessingState
    data class Capturing(val current: Int, val total: Int) : ProcessingState
    data class Merging(val label: String) : ProcessingState
    data class Saved(
        val uri: Uri,
        val thumbnail: Bitmap?,
        val message: String = "Saved to Pictures/StackCam"
    ) : ProcessingState
    data class Info(val message: String) : ProcessingState
    data class Error(val message: String) : ProcessingState
}

data class StackUiState(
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
    val isHdrEnabled: Boolean = false,
    val evStep: Float = 2.0f,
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

    val hasFocusRange: Boolean
        get() = abs(nearDiopter - farDiopter) >= StackCamViewModel.MIN_FOCUS_RANGE_DIOPTER

    val statusSummary: String
        get() = when {
            !isHdrEnabled -> String.format(Locale.US, "%df Focus", focusFrameCount)
            !hasFocusRange -> String.format(Locale.US, "3f HDR ±%.1f EV", evStep)
            else -> String.format(Locale.US, "%df Focus + HDR ±%.1f EV", focusFrameCount, evStep)
        }
}

class StackCamViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "StackCamViewModel"
        private const val THUMBNAIL_MAX_WIDTH = 256
        const val MIN_FOCUS_RANGE_DIOPTER = 0.2f
        private const val PURE_HDR_FRAME_COUNT = 3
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
            val initializedNear =
                if (state.nearDiopter == 0f && state.minFocusDistance == 0f && safeMax > 0f) {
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

    fun setHdrEnabled(enabled: Boolean) {
        if (_uiState.value.isBusy) return
        _uiState.update { it.copy(isHdrEnabled = enabled) }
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
     * Unified Stack capture & merge pipeline:
     * - `!isHdrEnabled` -> Focus-only (N frames, `alignAndFocusStack`, `STACK_FOCUS`)
     * - `isHdrEnabled && |near - far| < 0.2D` -> Exposure-only (3 frames, `alignAndExposureStack`, `STACK_HDR`)
     * - `isHdrEnabled && |near - far| >= 0.2D` -> N + 2 Hybrid (focus-merge N frames to temp JPEG,
     *   then Mertens HDR-merge `[under, focusTemp, over]`, `STACK_HYBRID`)
     */
    fun triggerCaptureAndStack(cameraManager: Camera2BracketingManager) {
        val snapshot = _uiState.value
        if (snapshot.isBusy) return

        val appContext = getApplication<Application>()
        val isPureHdr = snapshot.isHdrEnabled && !snapshot.hasFocusRange
        val isHybrid = snapshot.isHdrEnabled && snapshot.hasFocusRange
        val targetTotal = when {
            isPureHdr -> PURE_HDR_FRAME_COUNT
            isHybrid -> snapshot.focusFrameCount + 2
            else -> snapshot.focusFrameCount
        }
        _uiState.update { it.copy(processingState = ProcessingState.Capturing(0, targetTotal)) }

        viewModelScope.launch {
            val mergedFile = File(appContext.cacheDir, "stack_merged_output.jpg")
            val focusHybridTempFile = File(appContext.cacheDir, "stack_focus_hybrid_tmp.jpg")
            val stackTmpDir = File(appContext.cacheDir, "stack_tmp")
            val aiEngine = if (snapshot.isAiMergeEnabled) AiMergeEngine(appContext) else null

            try {
                // 1. Capture frames according to unified routing
                val captureResult = if (isPureHdr) {
                    cameraManager.captureExposureBracket(
                        evStep = snapshot.evStep,
                        frameCount = PURE_HDR_FRAME_COUNT,
                        mode = snapshot.exposureMode,
                        isRawEnabled = snapshot.isRawEnabled
                    ) { current, total ->
                        _uiState.update {
                            it.copy(processingState = ProcessingState.Capturing(current, total))
                        }
                    }
                } else {
                    cameraManager.captureFocusBracket(
                        nearDiopter = snapshot.nearDiopter,
                        farDiopter = snapshot.farDiopter,
                        frameCount = snapshot.focusFrameCount,
                        isRawEnabled = snapshot.isRawEnabled,
                        hdrEvStep = if (isHybrid) snapshot.evStep else null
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
                var hybridWeights: FloatArray? = null
                var deghostMaskFile: File? = null
                if (aiEngine != null) {
                    _uiState.update {
                        it.copy(processingState = ProcessingState.Merging("Analyzing sensor data & AI masks..."))
                    }
                    frameWeights = aiEngine.computeSensorWeights(captureResult.sensorBundle)
                    captureResult.hybridSensorBundle?.let { hBundle ->
                        hybridWeights = aiEngine.computeSensorWeights(hBundle)
                    }
                    deghostMaskFile = aiEngine.generateDeghostMask(captureResult.framePaths, stackTmpDir)
                    _uiState.update { it.copy(aiStatusLabel = aiEngine.statusLabel) }
                }

                val darkFramePath = if (
                    snapshot.isHdrEnabled &&
                    snapshot.useDarkFrameSubtraction &&
                    snapshot.hasDarkFrame
                ) {
                    CalibrationManager.getMasterDarkFile(appContext).takeIf { it.exists() }?.absolutePath
                } else {
                    null
                }

                // 3. Native OpenCV merge
                val prefix: String
                val mergeSucceeded: Boolean
                val denoiseAvgIso: Int

                if (isPureHdr) {
                    _uiState.update { it.copy(processingState = ProcessingState.Merging("Merging HDR stack...")) }
                    prefix = "STACK_HDR"
                    denoiseAvgIso = captureResult.sensorBundle.averageIso
                    mergeSucceeded = withContext(Dispatchers.Default) {
                        if (!NativeStacker.ensureLoaded()) return@withContext false
                        NativeStacker.alignAndExposureStack(
                            imagePaths = captureResult.framePaths.toTypedArray(),
                            outputPath = mergedFile.absolutePath,
                            mode = NativeStacker.EXPOSURE_MODE_MERTENS,
                            darkFramePath = darkFramePath,
                            imuHomographies = captureResult.imuHomographies,
                            shakeScores = captureResult.shakeScores,
                            frameWeights = frameWeights,
                            deghostMaskPath = deghostMaskFile?.absolutePath
                        )
                    }
                } else if (isHybrid &&
                    captureResult.underExposedPath != null &&
                    captureResult.overExposedPath != null
                ) {
                    // Stage A: Merge the N locked-AE focus planes into a temp JPEG
                    _uiState.update { it.copy(processingState = ProcessingState.Merging("Merging focus planes...")) }
                    val focusOk = withContext(Dispatchers.Default) {
                        if (!NativeStacker.ensureLoaded()) return@withContext false
                        NativeStacker.alignAndFocusStack(
                            imagePaths = captureResult.framePaths.toTypedArray(),
                            outputPath = focusHybridTempFile.absolutePath,
                            imuHomographies = captureResult.imuHomographies,
                            shakeScores = captureResult.shakeScores,
                            frameWeights = frameWeights,
                            deghostMaskPath = deghostMaskFile?.absolutePath
                        )
                    }
                    if (!focusOk || !focusHybridTempFile.exists() || focusHybridTempFile.length() == 0L) {
                        _uiState.update {
                            it.copy(processingState = ProcessingState.Error("Focus stage failed in hybrid stack."))
                        }
                        return@launch
                    }

                    // Stage B: Mertens HDR merge of [underPath, focusStackedTempPath, overPath]
                    _uiState.update { it.copy(processingState = ProcessingState.Merging("Fusing HDR + focus...")) }
                    prefix = "STACK_HYBRID"
                    denoiseAvgIso = captureResult.hybridSensorBundle?.averageIso
                        ?: captureResult.sensorBundle.averageIso
                    mergeSucceeded = withContext(Dispatchers.Default) {
                        NativeStacker.alignAndExposureStack(
                            imagePaths = arrayOf(
                                captureResult.underExposedPath,
                                focusHybridTempFile.absolutePath,
                                captureResult.overExposedPath
                            ),
                            outputPath = mergedFile.absolutePath,
                            mode = NativeStacker.EXPOSURE_MODE_MERTENS,
                            darkFramePath = darkFramePath,
                            imuHomographies = captureResult.hybridImuHomographies,
                            shakeScores = captureResult.hybridShakeScores,
                            frameWeights = hybridWeights,
                            deghostMaskPath = deghostMaskFile?.absolutePath
                        )
                    }
                } else {
                    if (isHybrid) {
                        Log.w(TAG, "Hybrid extra EV frames incomplete; falling back to focus-only merge")
                    }
                    _uiState.update { it.copy(processingState = ProcessingState.Merging("Merging stack...")) }
                    prefix = "STACK_FOCUS"
                    denoiseAvgIso = captureResult.sensorBundle.averageIso
                    mergeSucceeded = withContext(Dispatchers.Default) {
                        if (!NativeStacker.ensureLoaded()) return@withContext false
                        NativeStacker.alignAndFocusStack(
                            imagePaths = captureResult.framePaths.toTypedArray(),
                            outputPath = mergedFile.absolutePath,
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
                aiEngine?.denoiseIfNeeded(mergedFile.absolutePath, denoiseAvgIso)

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

                Log.i(TAG, "Stack pipeline complete ($prefix): $savedUri")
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
                runCatching { aiEngine?.close() }
                withContext(Dispatchers.IO) {
                    if (stackTmpDir.exists()) {
                        stackTmpDir.listFiles()?.forEach { it.delete() }
                    }
                    if (focusHybridTempFile.exists()) {
                        focusHybridTempFile.delete()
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
