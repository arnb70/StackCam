package com.arnab.stackcam

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.arnab.stackcam.ai.AiMergeEngine
import com.arnab.stackcam.camera.CalibrationManager
import com.arnab.stackcam.camera.Camera2BracketingManager
import com.arnab.stackcam.camera.CameraCalibrationInfo
import com.arnab.stackcam.camera.CameraModule
import com.arnab.stackcam.camera.FlashMode
import com.arnab.stackcam.camera.SensorProfile
import com.arnab.stackcam.storage.FocusRackVideoExporter
import com.arnab.stackcam.storage.GallerySaver
import com.arnab.stackcam.storage.HeifEncoder
import com.arnab.stackcam.storage.RawStorageManager
import com.arnab.stackcam.storage.SessionMetadata
import com.arnab.stackcam.storage.SessionRecord
import com.arnab.stackcam.storage.SessionStore
import com.arnab.stackcam.storage.StackPrefs
import com.arnab.stackcam.storage.StackSettings
import com.arnab.stackcam.storage.StorageBreakdown
import com.arnab.stackcam.ui.theme.StackCamPalette
import com.arnab.stackcam.util.CrashLogger
import com.arnab.stackcam.util.DeviceTier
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
    data class Capturing(val current: Int, val total: Int, val isRaw: Boolean = false) : ProcessingState
    data class Merging(val label: String) : ProcessingState
    data class Saved(
        val uri: Uri,
        val thumbnail: Bitmap?,
        val message: String = "Saved to Pictures/StackCam"
    ) : ProcessingState
    data class Info(val message: String) : ProcessingState
    data class Error(val message: String) : ProcessingState
}

enum class RangePickerStep {
    OFF,
    PICK_NEAR,
    PICK_FAR
}

enum class ExposureControl {
    NONE,
    ISO,
    SHUTTER
}

data class StackUiState(
    val minFocusDistance: Float = 0f,
    val supportsManualControl: Boolean = false,
    val supportsRaw: Boolean = false,
    val isRawEnabled: Boolean = false,
    val supportsFlash: Boolean = false,
    val flashMode: FlashMode = FlashMode.OFF,
    val isAiMergeEnabled: Boolean = false,
    val isFocusPeakingEnabled: Boolean = false,
    val isFixedFocusLens: Boolean = false,
    val availableModules: List<CameraModule> = emptyList(),
    val selectedModuleId: String? = null,
    val activeCameraLabel: String = "",
    val totalZoom: Float = 1f,
    val localZoom: Float = 1f,
    val minTotalZoom: Float = 1f,
    val sensorProfileBadge: String = "",
    val selectedPalette: StackCamPalette = StackCamPalette.FOREST_LEAF,
    val liveShutterNs: Long = 10_000_000L,
    val liveIso: Int = 100,
    val liveAperture: Float = 1.8f,
    val manualIso: Int? = null,
    val manualShutterNs: Long? = null,
    val minIso: Int = 50,
    val maxIso: Int = 3200,
    val minShutterNs: Long = 100_000L,
    val maxShutterNs: Long = 250_000_000L,
    val activeExposureControl: ExposureControl = ExposureControl.NONE,
    val showGrid: Boolean = true,
    val showHorizon: Boolean = true,
    val showHistogram: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val peakingSensitivity: Int = 1,
    val autoDropSourceRaws: Boolean = true,
    val maxRawCacheGb: Int = 5,
    val autoCompactDays: Int = 14,
    val showSettingsScreen: Boolean = false,
    val storageBreakdown: StorageBreakdown = StorageBreakdown(0L, 0L, 0L, 0L),
    val isDrawerCollapsed: Boolean = false,
    val lensFocalLengthMm: Float = 6.9f,
    val lensAperture: Float = 1.8f,
    val sensorDiagMm: Float = 12.0f,
    val rangePickerStep: RangePickerStep = RangePickerStep.OFF,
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
    val deviceTierLabel: String = "",
    val showCalibrationDialog: Boolean = false,
    val lowStorageWarningMessage: String? = null,
    val showSessionViewer: Boolean = false,
    val sessions: List<SessionRecord> = emptyList(),
    val totalSessionsSizeBytes: Long = 0L,
    val selectedSessionIndex: Int = 0,
    val processingState: ProcessingState = ProcessingState.Idle,
    val lastThumbnail: Bitmap? = null,
    val lastSavedUri: Uri? = null
) {
    val isBusy: Boolean
        get() = processingState is ProcessingState.Capturing ||
            processingState is ProcessingState.Merging

    val hasFocusRange: Boolean
        get() = abs(nearDiopter - farDiopter) >= StackCamViewModel.MIN_FOCUS_RANGE_DIOPTER

    /**
     * DOF-based recommended minimum focus frame count so circles of confusion overlap cleanly.
     * Step in diopters: ΔD = 1000 * 2 * N * CoC / f² (where CoC = sensorDiagMm / 1500).
     */
    val recommendedFocusFrameCount: Int
        get() {
            val rangeD = abs(nearDiopter - farDiopter)
            if (rangeD < 0.05f || lensFocalLengthMm <= 0.1f || lensAperture <= 0.1f) {
                return focusFrameCount
            }
            val cocMm = sensorDiagMm / 1500f
            val stepD = (1000f * 2f * lensAperture * cocMm) / (lensFocalLengthMm * lensFocalLengthMm)
            if (stepD <= 1e-4f) return focusFrameCount
            return (kotlin.math.ceil(rangeD / stepD).toInt() + 1).coerceIn(3, 15)
        }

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

    val deviceTier: DeviceTier = DeviceTier.detect(application)

    private val _uiState = MutableStateFlow(
        StackPrefs.load(application).let { s ->
            StackUiState(
                deviceTierLabel = deviceTier.summaryLabel,
                selectedPalette = StackCamPalette.load(application),
                hapticsEnabled = s.hapticsEnabled,
                autoDropSourceRaws = s.autoDropSourceRaws,
                maxRawCacheGb = s.maxRawCacheGb,
                autoCompactDays = s.autoCompactDays,
                peakingSensitivity = s.peakingSensitivity,
                showGrid = s.showGrid,
                showHorizon = s.showHorizon,
                showHistogram = s.showHistogram,
                isAiMergeEnabled = s.aiMergeEnabled
            )
        }
    )
    val uiState: StateFlow<StackUiState> = _uiState.asStateFlow()
    private val userOverrodeFrameCountByLens = mutableMapOf<String, Boolean>()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            RawStorageManager.enforcePolicy(getApplication(), openSessionName = null)
            refreshSessions()
        }
    }

    private fun persistSettings() {
        val st = _uiState.value
        StackPrefs.save(
            getApplication(),
            StackSettings(
                hapticsEnabled = st.hapticsEnabled,
                autoDropSourceRaws = st.autoDropSourceRaws,
                maxRawCacheGb = st.maxRawCacheGb,
                autoCompactDays = st.autoCompactDays,
                peakingSensitivity = st.peakingSensitivity,
                showGrid = st.showGrid,
                showHorizon = st.showHorizon,
                showHistogram = st.showHistogram,
                aiMergeEnabled = st.isAiMergeEnabled
            )
        )
    }

    fun openSettings() {
        refreshSessions()
        _uiState.update { it.copy(showSettingsScreen = true) }
    }

    fun closeSettings() {
        _uiState.update { it.copy(showSettingsScreen = false) }
    }

    fun setHapticsEnabled(enabled: Boolean) {
        _uiState.update { it.copy(hapticsEnabled = enabled) }
        persistSettings()
    }

    fun setPeakingSensitivity(level: Int) {
        _uiState.update { it.copy(peakingSensitivity = level.coerceIn(0, 2)) }
        persistSettings()
    }

    fun setAutoDropSourceRaws(enabled: Boolean) {
        _uiState.update { it.copy(autoDropSourceRaws = enabled) }
        persistSettings()
    }

    fun setMaxRawCacheGb(gb: Int) {
        _uiState.update { it.copy(maxRawCacheGb = gb) }
        persistSettings()
    }

    fun setAutoCompactDays(days: Int) {
        _uiState.update { it.copy(autoCompactDays = days) }
        persistSettings()
    }

    fun setAiMergeEnabled(enabled: Boolean) {
        _uiState.update {
            it.copy(
                isAiMergeEnabled = enabled,
                aiStatusLabel = if (enabled) "LiteRT GPU + Sensor fusion" else "Off"
            )
        }
        persistSettings()
    }

    fun toggleSessionStar(record: SessionRecord) {
        viewModelScope.launch(Dispatchers.IO) {
            SessionStore.setStarred(record, !record.metadata.isStarred)
            refreshSessions()
        }
    }

    fun compactKeepMergedRaw(record: SessionRecord) {
        viewModelScope.launch(Dispatchers.IO) {
            val freed = RawStorageManager.compactKeepMergedRaw(getApplication(), record)
            refreshSessions()
            _uiState.update {
                it.copy(
                    processingState = if (freed > 0L) {
                        ProcessingState.Info("Kept merged 16-bit RAW — freed ${SessionStore.formatSizeMb(freed)}")
                    } else {
                        ProcessingState.Info("Merged RAW already compacted")
                    }
                )
            }
        }
    }

    fun compactToJpgOnly(record: SessionRecord) {
        viewModelScope.launch(Dispatchers.IO) {
            val freed = RawStorageManager.compactToJpgOnly(getApplication(), record)
            refreshSessions()
            _uiState.update {
                it.copy(
                    processingState = ProcessingState.Info(
                        "Compacted to JPG/Refocus — freed ${SessionStore.formatSizeMb(freed)}"
                    )
                )
            }
        }
    }

    fun compactAllUnstarred() {
        viewModelScope.launch(Dispatchers.IO) {
            val openName = if (_uiState.value.showSessionViewer) {
                _uiState.value.sessions.getOrNull(_uiState.value.selectedSessionIndex)?.sessionDir?.name
            } else null
            val freed = RawStorageManager.compactAllUnstarred(getApplication(), openName)
            refreshSessions()
            _uiState.update {
                it.copy(
                    processingState = ProcessingState.Info(
                        "Compacted unstarred sessions — freed ${SessionStore.formatSizeMb(freed)}"
                    )
                )
            }
        }
    }

    fun refreshSessions() {
        viewModelScope.launch(Dispatchers.IO) {
            val loaded = SessionStore.listSessions(getApplication())
            val totalBytes = SessionStore.getTotalSessionsSizeBytes(getApplication())
            val breakdown = RawStorageManager.computeBreakdown(getApplication())
            val latestThumb = loaded.firstOrNull()?.let { record ->
                SessionStore.decodeMergedBitmap(
                    record.mergedFile,
                    record.metadata.rotationDegrees,
                    THUMBNAIL_MAX_WIDTH
                )
            }
            val latestUri = loaded.firstOrNull()?.metadata?.mergedUri?.let(Uri::parse)
            _uiState.update { state ->
                state.copy(
                    sessions = loaded,
                    totalSessionsSizeBytes = totalBytes,
                    storageBreakdown = breakdown,
                    selectedSessionIndex = state.selectedSessionIndex.coerceIn(
                        0,
                        (loaded.size - 1).coerceAtLeast(0)
                    ),
                    lastThumbnail = latestThumb ?: state.lastThumbnail,
                    lastSavedUri = latestUri ?: state.lastSavedUri
                )
            }
        }
    }

    fun openSessionViewer() {
        refreshSessions()
        _uiState.update { it.copy(showSessionViewer = true, selectedSessionIndex = 0) }
    }

    fun closeSessionViewer() {
        _uiState.update { it.copy(showSessionViewer = false) }
    }

    fun selectSession(index: Int) {
        _uiState.update { state ->
            if (state.sessions.isEmpty()) state
            else state.copy(selectedSessionIndex = index.coerceIn(0, state.sessions.lastIndex))
        }
    }

    fun deleteSession(record: SessionRecord) {
        viewModelScope.launch(Dispatchers.IO) {
            val reclaimed = SessionStore.deleteSession(getApplication(), record.sessionDir.name)
            val remaining = SessionStore.listSessions(getApplication())
            val totalBytes = SessionStore.getTotalSessionsSizeBytes(getApplication())
            val newThumb = remaining.firstOrNull()?.let {
                SessionStore.decodeMergedBitmap(it.mergedFile, it.metadata.rotationDegrees, THUMBNAIL_MAX_WIDTH)
            }
            _uiState.update { state ->
                state.copy(
                    sessions = remaining,
                    totalSessionsSizeBytes = totalBytes,
                    selectedSessionIndex = state.selectedSessionIndex.coerceIn(
                        0,
                        (remaining.size - 1).coerceAtLeast(0)
                    ),
                    lastThumbnail = newThumb,
                    showSessionViewer = if (remaining.isEmpty()) false else state.showSessionViewer,
                    processingState = if (reclaimed > 0L) {
                        ProcessingState.Info("Deleted session — reclaimed ${SessionStore.formatSizeMb(reclaimed)}")
                    } else {
                        ProcessingState.Error("Failed deleting session")
                    }
                )
            }
        }
    }

    fun exportRefocusedCopy(record: SessionRecord, planePosition: Float) {
        viewModelScope.launch {
            _uiState.update { it.copy(processingState = ProcessingState.Merging("Exporting refocused copy...")) }
            val uri = withContext(Dispatchers.IO) {
                SessionStore.exportRefocusedCopy(getApplication(), record, planePosition)
            }
            _uiState.update {
                it.copy(
                    processingState = if (uri != null) {
                        ProcessingState.Info("Saved refocused copy to Pictures/StackCam")
                    } else {
                        ProcessingState.Error("Failed exporting refocused copy")
                    }
                )
            }
        }
    }

    fun exportMergedCopy(record: SessionRecord) {
        viewModelScope.launch {
            val uri = withContext(Dispatchers.IO) {
                SessionStore.exportMergedCopy(getApplication(), record)
            }
            _uiState.update {
                it.copy(
                    processingState = if (uri != null) {
                        ProcessingState.Info("Saved copy to Pictures/StackCam")
                    } else {
                        ProcessingState.Error("Failed exporting copy")
                    }
                )
            }
        }
    }

    fun setTotalZoom(
        cameraManager: Camera2BracketingManager,
        newTotalZoom: Float,
        onLensSwapNeeded: (CameraModule) -> Unit
    ) {
        val state = _uiState.value
        val minZ = state.minTotalZoom
        val clamped = newTotalZoom.coerceIn(minZ, 10.0f)
        val modules = state.availableModules
        val ultra = modules.firstOrNull { it.eqFocalLength35mm in 1f..19f }
        val main = modules.firstOrNull { it.eqFocalLength35mm in 19f..40f } ?: modules.firstOrNull()
        val tele = modules.firstOrNull { it.eqFocalLength35mm > 40f }
        val curId = state.selectedModuleId

        // Anti-thrash 0.05x hysteresis before switching physical rear lenses
        val targetMod = when {
            ultra != null && clamped < (if (curId == ultra.selectionKey) 1.05f else 0.95f) -> ultra
            tele != null && clamped >= (if (curId == tele.selectionKey) 2.95f else 3.05f) -> tele
            main != null -> main
            else -> null
        }

        val baseFactor = when {
            targetMod == ultra && ultra != null -> 0.6f
            targetMod == tele && tele != null -> 3.0f
            else -> 1.0f
        }
        val localZ = (clamped / baseFactor).coerceIn(1f, 3.34f)
        _uiState.update { it.copy(totalZoom = clamped, localZoom = localZ) }
        cameraManager.updateZoomState(clamped, localZ, refreshPreview = targetMod?.selectionKey == curId)

        if (targetMod != null && targetMod.selectionKey != curId) {
            onLensSwapNeeded(targetMod)
        }
    }

    fun exportMergedHeic(record: SessionRecord) {
        viewModelScope.launch {
            _uiState.update { it.copy(processingState = ProcessingState.Merging("Encoding HEIF...")) }
            val uri = withContext(Dispatchers.IO) {
                val bmp = SessionStore.decodeMergedBitmap(record.mergedFile, record.metadata.rotationDegrees, 4096)
                    ?: return@withContext null
                val tmp = File(getApplication<Application>().cacheDir, "export_merged_${System.currentTimeMillis()}.heic")
                val ok = HeifEncoder.encodeBitmapToHeic(bmp, tmp, quality = 92, rotationDegrees = 0)
                bmp.recycle()
                val res = if (ok) HeifEncoder.publishHeicToDcim(getApplication(), tmp, "AllFocus") else null
                runCatching { tmp.delete() }
                res
            }
            _uiState.update {
                it.copy(
                    processingState = if (uri != null) {
                        ProcessingState.Info("Saved HEIF to DCIM/StackCam")
                    } else {
                        ProcessingState.Error("Failed exporting HEIF")
                    }
                )
            }
        }
    }

    fun exportSelectedRangeHeic(record: SessionRecord, startIdx: Int, endIdx: Int) {
        viewModelScope.launch {
            val lo = startIdx.coerceIn(0, (record.metadata.frameCount - 1).coerceAtLeast(0))
            val hi = endIdx.coerceIn(lo, (record.metadata.frameCount - 1).coerceAtLeast(0))
            _uiState.update { it.copy(processingState = ProcessingState.Merging("Encoding HEIF...")) }
            val uri = withContext(Dispatchers.Default) {
                val tmp = File(getApplication<Application>().cacheDir, "export_focus_${System.currentTimeMillis()}.heic")
                val bmp: Bitmap? = if (lo == hi) {
                    SessionStore.decodeOrientedBitmap(record.planeFile(lo), record.metadata.rotationDegrees, 4096)
                } else {
                    val paths = (lo..hi).map { record.planeFile(it) }.filter { it.exists() }.map { it.absolutePath }.toTypedArray()
                    if (paths.isEmpty()) null else {
                        val stackTmp = File(getApplication<Application>().cacheDir, "selective_heic_tmp.jpg")
                        val ok = NativeStacker.alignAndFocusStack(
                            imagePaths = paths,
                            outputPath = stackTmp.absolutePath,
                            workerThreads = deviceTier.workerThreads
                        )
                        val decoded = if (ok && stackTmp.exists()) {
                            SessionStore.decodeOrientedBitmap(stackTmp, record.metadata.rotationDegrees, 4096)
                        } else null
                        runCatching { stackTmp.delete() }
                        decoded
                    }
                }
                if (bmp == null) return@withContext null
                val ok = HeifEncoder.encodeBitmapToHeic(bmp, tmp, quality = 92, rotationDegrees = 0)
                bmp.recycle()
                val tag = if (lo == hi) "Refocus_F${lo + 1}" else "Bracket_F${lo + 1}-F${hi + 1}"
                val res = if (ok) HeifEncoder.publishHeicToDcim(getApplication(), tmp, tag) else null
                runCatching { tmp.delete() }
                res
            }
            _uiState.update {
                it.copy(
                    processingState = if (uri != null) {
                        ProcessingState.Info("Saved HEIF to DCIM/StackCam")
                    } else {
                        ProcessingState.Error("Failed exporting HEIF")
                    }
                )
            }
        }
    }

    fun exportSelectedRangeDng(record: SessionRecord, startIdx: Int, endIdx: Int, allInFocus: Boolean = false) {
        viewModelScope.launch {
            _uiState.update { it.copy(processingState = ProcessingState.Merging("Preparing DNG export...")) }
            val resultMsg = withContext(Dispatchers.IO) {
                val ts = GallerySaver.createSessionTimestamp()
                val lo = startIdx.coerceIn(0, (record.metadata.frameCount - 1).coerceAtLeast(0))
                val hi = endIdx.coerceIn(lo, (record.metadata.frameCount - 1).coerceAtLeast(0))

                // Case 1: Single-frame untouched source RAW copy
                if (!allInFocus && lo == hi) {
                    val srcRaw = File(record.rawDir, String.format(Locale.US, "raw_%02d.dng", lo))
                    if (srcRaw.exists() && srcRaw.length() > 0L) {
                        val uri = HeifEncoder.publishDngToDcim(
                            getApplication(),
                            srcRaw,
                            "StackCam_Refocus_F${lo + 1}_$ts.dng"
                        )
                        return@withContext if (uri != null) "Saved single-frame DNG to DCIM/StackCam" else null
                    }
                }

                // Case 2: All-in-Focus or compacted session -> merged_stack.dng
                if (allInFocus || !File(record.rawDir, String.format(Locale.US, "raw_%02d.dng", lo)).exists()) {
                    RawStorageManager.ensureMergedLinearDng(record)
                    val mergedDng = RawStorageManager.mergedDngFile(record)
                    if (mergedDng.exists() && mergedDng.length() > 0L) {
                        val outName = if (allInFocus) "StackCam_AllFocus_$ts.dng" else "StackCam_Merged_$ts.dng"
                        val uri = HeifEncoder.publishDngToDcim(
                            getApplication(),
                            mergedDng,
                            outName
                        )
                        return@withContext if (uri != null) {
                            if (allInFocus) "All-in-Focus DNG saved to DCIM/StackCam"
                            else "Source RAWs compacted — exported All-in-Focus DNG"
                        } else null
                    }
                }

                // Case 3: Dual-thumb bracketed 16-bit Linear DNG
                val paths = (lo..hi).map { record.planeFile(it) }.filter { it.exists() }.map { it.absolutePath }.toTypedArray()
                if (paths.isEmpty()) return@withContext null
                val stackTmp = File(getApplication<Application>().cacheDir, "bracket_dng_src.jpg")
                val dngTmp = File(getApplication<Application>().cacheDir, "bracket_out.dng")
                val okStack = NativeStacker.alignAndFocusStack(
                    imagePaths = paths,
                    outputPath = stackTmp.absolutePath,
                    workerThreads = deviceTier.workerThreads
                )
                val okDng = okStack && NativeStacker.writeLinearDngFromJpeg(
                    stackTmp.absolutePath,
                    dngTmp.absolutePath,
                    "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim(),
                    record.metadata.rotationDegrees
                )
                val uri = if (okDng && dngTmp.exists()) {
                    HeifEncoder.publishDngToDcim(
                        getApplication(),
                        dngTmp,
                        "StackCam_Bracket_F${lo + 1}-F${hi + 1}_$ts.dng"
                    )
                } else null
                runCatching { stackTmp.delete() }
                runCatching { dngTmp.delete() }
                if (uri != null) "Saved 16-bit Bracket DNG to DCIM/StackCam" else null
            }
            _uiState.update {
                it.copy(
                    processingState = if (resultMsg != null) {
                        ProcessingState.Info(resultMsg)
                    } else {
                        ProcessingState.Error("Failed exporting DNG")
                    }
                )
            }
        }
    }

    fun exportSelectedRangeJpg(record: SessionRecord, startIdx: Int, endIdx: Int) {
        viewModelScope.launch {
            val lo = startIdx.coerceIn(0, (record.metadata.frameCount - 1).coerceAtLeast(0))
            val hi = endIdx.coerceIn(lo, (record.metadata.frameCount - 1).coerceAtLeast(0))
            if (lo == hi) {
                exportRefocusedCopy(record, lo.toFloat())
                return@launch
            }
            _uiState.update { it.copy(processingState = ProcessingState.Merging("Stacking ${hi - lo + 1} selected planes...")) }
            val uri = withContext(Dispatchers.Default) {
                val paths = (lo..hi).map { record.planeFile(it) }.filter { it.exists() }.map { it.absolutePath }.toTypedArray()
                if (paths.isEmpty()) return@withContext null
                val outFile = File(getApplication<Application>().cacheDir, "selective_focus_export.jpg")
                val ok = NativeStacker.alignAndFocusStack(
                    imagePaths = paths,
                    outputPath = outFile.absolutePath,
                    workerThreads = deviceTier.workerThreads
                )
                if (!ok || !outFile.exists()) return@withContext null
                val saved = GallerySaver.saveStackedJpeg(
                    context = getApplication(),
                    sourceFile = outFile,
                    prefix = "STACK_SELECT",
                    rotationDegrees = record.metadata.rotationDegrees
                )
                runCatching { outFile.delete() }
                saved
            }
            _uiState.update {
                it.copy(
                    processingState = if (uri != null) {
                        ProcessingState.Info("Saved selective stack (${hi - lo + 1}f) to Pictures/StackCam")
                    } else {
                        ProcessingState.Error("Failed exporting selective stack")
                    }
                )
            }
        }
    }

    fun exportFocusRackMp4(record: SessionRecord, startIdx: Int = 0, endIdx: Int = -1) {
        viewModelScope.launch {
            _uiState.update { it.copy(processingState = ProcessingState.Merging("Encoding focus-rack MP4...")) }
            val uri = withContext(Dispatchers.IO) {
                FocusRackVideoExporter.exportToMovies(getApplication(), record, startIdx, endIdx)
            }
            _uiState.update {
                it.copy(
                    processingState = if (uri != null) {
                        ProcessingState.Info("Saved Focus Rack MP4 to DCIM/StackCam")
                    } else {
                        ProcessingState.Error("Failed exporting Focus Rack MP4")
                    }
                )
            }
        }
    }

    fun syncHardwareCapabilities(
        minFocusDistance: Float,
        supportsManualControl: Boolean,
        supportsRaw: Boolean,
        supportsFlash: Boolean = false,
        nativeEngineReady: Boolean,
        calibrationInfo: CameraCalibrationInfo,
        imuSensorStatus: String = "Unavailable",
        availableModules: List<CameraModule> = emptyList(),
        selectedModuleId: String? = null,
        activeCameraLabel: String = "",
        isFixedFocusLens: Boolean = minFocusDistance <= 0f,
        resetFocusRange: Boolean = false,
        sensorProfile: SensorProfile = SensorProfile.DEFAULT_MAIN,
        lensFocalLengthMm: Float = 6.9f,
        lensAperture: Float = 1.8f,
        sensorDiagMm: Float = 12.0f,
        minIso: Int = 50,
        maxIso: Int = 3200,
        minShutterNs: Long = 100_000L,
        maxShutterNs: Long = 250_000_000L
    ) {
        val safeMax = max(0f, minFocusDistance)
        val existingDark = CalibrationManager.loadDarkFrameMeta(getApplication())
        _uiState.update { state ->
            val initializedNear = when {
                isFixedFocusLens -> 0f
                resetFocusRange || (state.nearDiopter == 0f && state.minFocusDistance == 0f && safeMax > 0f) ->
                    safeMax.coerceAtMost(6.0f)
                else -> state.nearDiopter.coerceIn(0f, safeMax)
            }
            val initializedFar = if (isFixedFocusLens || resetFocusRange) 0f else state.farDiopter.coerceIn(0f, safeMax)
            val lensKey = selectedModuleId ?: state.selectedModuleId ?: "default"
            val nextFrameCount = if (userOverrodeFrameCountByLens[lensKey] == true) {
                state.focusFrameCount
            } else {
                sensorProfile.defaultFocusFrameCount
            }
            CrashLogger.updateRuntimeState(
                lensId = lensKey,
                resolutionLabel = "NativeMax4:3",
                isRaw = if (supportsRaw) state.isRawEnabled else false,
                isHdr = if (isFixedFocusLens) true else state.isHdrEnabled
            )
            state.copy(
                minFocusDistance = safeMax,
                supportsManualControl = supportsManualControl,
                supportsRaw = supportsRaw,
                isRawEnabled = if (supportsRaw) state.isRawEnabled else false,
                supportsFlash = supportsFlash,
                flashMode = if (supportsFlash) state.flashMode else FlashMode.OFF,
                isFixedFocusLens = isFixedFocusLens,
                isHdrEnabled = if (isFixedFocusLens) true else state.isHdrEnabled,
                rangePickerStep = if (isFixedFocusLens) RangePickerStep.OFF else state.rangePickerStep,
                availableModules = if (availableModules.isNotEmpty()) availableModules else state.availableModules,
                minTotalZoom = if (availableModules.any { it.eqFocalLength35mm in 1f..19f }) 0.6f else 1.0f,
                selectedModuleId = selectedModuleId ?: state.selectedModuleId,
                activeCameraLabel = activeCameraLabel.ifBlank { state.activeCameraLabel },
                sensorProfileBadge = sensorProfile.badgeText,
                liveAperture = if (lensAperture > 0.1f) lensAperture else state.liveAperture,
                manualIso = if (resetFocusRange) null else state.manualIso?.coerceIn(minIso, maxIso),
                manualShutterNs = if (resetFocusRange) null else state.manualShutterNs?.coerceIn(minShutterNs, maxShutterNs),
                activeExposureControl = if (resetFocusRange) ExposureControl.NONE else state.activeExposureControl,
                minIso = minIso,
                maxIso = maxIso,
                minShutterNs = minShutterNs,
                maxShutterNs = maxShutterNs,
                lensFocalLengthMm = if (lensFocalLengthMm > 0.1f) lensFocalLengthMm else state.lensFocalLengthMm,
                lensAperture = if (lensAperture > 0.1f) lensAperture else state.lensAperture,
                sensorDiagMm = if (sensorDiagMm > 0.1f) sensorDiagMm else state.sensorDiagMm,
                focusFrameCount = nextFrameCount,
                nativeEngineReady = nativeEngineReady,
                nearDiopter = initializedNear,
                farDiopter = initializedFar,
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

    fun showTransientInfo(message: String) {
        _uiState.update { it.copy(processingState = ProcessingState.Info(message)) }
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

    fun cycleFlashMode(cameraManager: Camera2BracketingManager) {
        val state = _uiState.value
        if (state.isBusy || !state.supportsFlash) return
        val next = when (state.flashMode) {
            FlashMode.OFF -> FlashMode.TORCH
            FlashMode.TORCH -> FlashMode.AUTO
            FlashMode.AUTO -> FlashMode.OFF
        }
        cameraManager.setFlashMode(next)
        _uiState.update {
            it.copy(
                flashMode = next,
                processingState = if (next == FlashMode.AUTO) {
                    ProcessingState.Info("Auto Flash: single/reference shots only (use Torch for focus stacks)")
                } else {
                    it.processingState
                }
            )
        }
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

    fun toggleFocusPeaking(cameraManager: Camera2BracketingManager) {
        val state = _uiState.value
        if (state.isBusy) return
        val next = !state.isFocusPeakingEnabled
        _uiState.update { it.copy(isFocusPeakingEnabled = next) }
        cameraManager.setFocusPeakingEnabled(next)
    }

    fun toggleRangePicker() {
        val state = _uiState.value
        if (state.isBusy || state.minFocusDistance <= 0f) return
        _uiState.update {
            it.copy(
                rangePickerStep = if (it.rangePickerStep == RangePickerStep.OFF) {
                    RangePickerStep.PICK_NEAR
                } else {
                    RangePickerStep.OFF
                }
            )
        }
    }

    fun cancelRangePicker() {
        _uiState.update { it.copy(rangePickerStep = RangePickerStep.OFF) }
    }

    fun onRangePointLocked(diopter: Float) {
        _uiState.update { state ->
            val clamped = diopter.coerceIn(0f, state.minFocusDistance)
            when (state.rangePickerStep) {
                RangePickerStep.PICK_NEAR -> state.copy(
                    nearDiopter = clamped,
                    rangePickerStep = RangePickerStep.PICK_FAR
                )

                RangePickerStep.PICK_FAR -> {
                    val finalNear = max(state.nearDiopter, clamped)
                    val finalFar = kotlin.math.min(state.nearDiopter, clamped)
                    state.copy(
                        nearDiopter = finalNear,
                        farDiopter = finalFar,
                        rangePickerStep = RangePickerStep.OFF,
                        processingState = ProcessingState.Info(
                            String.format(Locale.US, "Range set: %.2f D – %.2f D", finalNear, finalFar)
                        )
                    )
                }

                RangePickerStep.OFF -> state
            }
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

    fun selectPalette(palette: StackCamPalette) {
        StackCamPalette.save(getApplication(), palette)
        _uiState.update { it.copy(selectedPalette = palette) }
    }

    fun updateLiveTelemetry(shutterNs: Long, iso: Int) {
        _uiState.update { state ->
            if (state.liveShutterNs == shutterNs && state.liveIso == iso) state
            else state.copy(liveShutterNs = shutterNs, liveIso = iso)
        }
    }

    fun toggleExposureControl(control: ExposureControl) {
        if (_uiState.value.isBusy) return
        _uiState.update {
            it.copy(
                activeExposureControl = if (it.activeExposureControl == control) {
                    ExposureControl.NONE
                } else {
                    control
                }
            )
        }
    }

    fun setManualIso(cameraManager: Camera2BracketingManager, iso: Int?) {
        val state = _uiState.value
        if (state.isBusy || !state.supportsManualControl) return
        val clamped = iso?.coerceIn(state.minIso, state.maxIso)
        _uiState.update { it.copy(manualIso = clamped) }
        cameraManager.setManualExposure(clamped, state.manualShutterNs)
    }

    fun setManualShutterNs(cameraManager: Camera2BracketingManager, shutterNs: Long?) {
        val state = _uiState.value
        if (state.isBusy || !state.supportsManualControl) return
        val clamped = shutterNs?.coerceIn(state.minShutterNs, state.maxShutterNs)
        _uiState.update { it.copy(manualShutterNs = clamped) }
        cameraManager.setManualExposure(state.manualIso, clamped)
    }

    fun setShowGrid(show: Boolean) {
        _uiState.update { it.copy(showGrid = show) }
        persistSettings()
    }

    fun setShowHorizon(show: Boolean) {
        _uiState.update { it.copy(showHorizon = show) }
        persistSettings()
    }

    fun setShowHistogram(cameraManager: Camera2BracketingManager, show: Boolean) {
        _uiState.update { it.copy(showHistogram = show) }
        cameraManager.setHistogramEnabled(show)
        persistSettings()
    }

    fun setDrawerCollapsed(collapsed: Boolean) {
        _uiState.update { it.copy(isDrawerCollapsed = collapsed) }
    }

    fun setFocusFrameCount(count: Int) {
        if (_uiState.value.isBusy) return
        _uiState.value.selectedModuleId?.let { userOverrodeFrameCountByLens[it] = true }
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

    fun dismissLowStorageWarning() {
        _uiState.update { it.copy(lowStorageWarningMessage = null) }
    }

    /**
     * Unified Stack capture & merge pipeline with full-RAW session bundle persistence
     * and StatFs free-space preflight check (< 1.5 GB warns before starting a RAW burst).
     */
    fun triggerCaptureAndStack(
        cameraManager: Camera2BracketingManager,
        bypassStorageCheck: Boolean = false
    ) {
        val snapshot = _uiState.value
        if (snapshot.isBusy) return

        val appContext = getApplication<Application>()
        val rawActive = snapshot.isRawEnabled && snapshot.supportsRaw

        if (rawActive && !bypassStorageCheck) {
            val available = SessionStore.getAvailableStorageBytes(appContext)
            if (available < SessionStore.MIN_RAW_FREE_BYTES) {
                val freeStr = SessionStore.formatSizeMb(available)
                _uiState.update {
                    it.copy(
                        lowStorageWarningMessage =
                            "Only $freeStr free (< 1.5 GB recommended for full-RAW burst). Continue anyway?"
                    )
                }
                return
            }
        }

        val isPureHdr = snapshot.isHdrEnabled && !snapshot.hasFocusRange
        val isHybrid = snapshot.isHdrEnabled && snapshot.hasFocusRange
        val targetTotal = when {
            isPureHdr -> PURE_HDR_FRAME_COUNT
            isHybrid -> snapshot.focusFrameCount + 2
            else -> snapshot.focusFrameCount
        }
        _uiState.update {
            it.copy(
                lowStorageWarningMessage = null,
                rangePickerStep = RangePickerStep.OFF,
                processingState = ProcessingState.Capturing(0, targetTotal, isRaw = rawActive)
            )
        }

        viewModelScope.launch {
            val sessionTimestamp = GallerySaver.createSessionTimestamp()
            val sessionDir = SessionStore.createSessionDir(appContext, sessionTimestamp)
            val sessionPlanesDir = File(sessionDir, SessionStore.PLANES_DIR)
            val sessionRawDir = File(sessionDir, SessionStore.RAW_DIR)
            val focusMapFile = File(sessionDir, SessionStore.FOCUS_MAP_FILE)
            val sessionMergedFile = File(sessionDir, SessionStore.MERGED_FILE)

            val mergedFile = File(appContext.cacheDir, "stack_merged_output.jpg")
            val focusHybridTempFile = File(appContext.cacheDir, "stack_focus_hybrid_tmp.jpg")
            val stackTmpDir = File(appContext.cacheDir, "stack_tmp")
            val aiEngine = if (snapshot.isAiMergeEnabled) AiMergeEngine(appContext) else null
            var sessionCommitted = false

            try {
                CrashLogger.breadcrumb(
                    "Capture start: lens=${snapshot.activeCameraLabel} " +
                        "frames=$targetTotal raw=$rawActive hdr=${snapshot.isHdrEnabled}"
                )
                // 1. Capture frames according to unified routing
                val tCapStart = SystemClock.elapsedRealtime()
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
                        hdrEvStep = if (isHybrid) snapshot.evStep else null,
                        sessionTimestampOverride = sessionTimestamp,
                        sessionRawDir = if (rawActive) sessionRawDir else null
                    ) { current, total ->
                        _uiState.update {
                            it.copy(processingState = ProcessingState.Capturing(current, total, isRaw = rawActive))
                        }
                    }
                }
                val captureMs = (SystemClock.elapsedRealtime() - tCapStart).coerceAtLeast(0L)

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

                // 3. Native OpenCV merge (saving aligned planes + focus_map.png for focus/hybrid stacks)
                val prefix: String
                val mergeSucceeded: Boolean
                val denoiseAvgIso: Int
                val primaryTimings = LongArray(4)
                val secondaryTimings = LongArray(4)

                val profile = cameraManager.activeSensorProfile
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
                            deghostMaskPath = deghostMaskFile?.absolutePath,
                            workerThreads = deviceTier.workerThreads,
                            timingsOut = primaryTimings
                        )
                    }
                } else if (isHybrid &&
                    captureResult.underExposedPath != null &&
                    captureResult.overExposedPath != null
                ) {
                    _uiState.update { it.copy(processingState = ProcessingState.Merging("Merging focus planes...")) }
                    val focusOk = withContext(Dispatchers.Default) {
                        if (!NativeStacker.ensureLoaded()) return@withContext false
                        if (captureResult.yuvFrames.size >= 2) {
                            val yArr = captureResult.yuvFrames.map { it.yBuffer }.toTypedArray()
                            val uArr = captureResult.yuvFrames.map { it.uBuffer }.toTypedArray()
                            val vArr = captureResult.yuvFrames.map { it.vBuffer }.toTypedArray()
                            NativeStacker.alignAndFocusStackYuv(
                                yBuffers = yArr,
                                uBuffers = uArr,
                                vBuffers = vArr,
                                width = captureResult.yuvFrames[0].width,
                                height = captureResult.yuvFrames[0].height,
                                outputPath = focusHybridTempFile.absolutePath,
                                imuHomographies = captureResult.imuHomographies,
                                shakeScores = captureResult.shakeScores,
                                frameWeights = frameWeights,
                                deghostMaskPath = deghostMaskFile?.absolutePath,
                                sessionPlanesDir = sessionPlanesDir.absolutePath,
                                focusMapOutputPath = focusMapFile.absolutePath,
                                workerThreads = deviceTier.workerThreads,
                                highMemMode = deviceTier.isHighMemDevice,
                                timingsOut = primaryTimings,
                                noiseFloorScale = profile.noiseFloorScale,
                                alignRoiMargin = profile.alignRoiMargin,
                                maxScaleDelta = profile.maxScaleDelta
                            )
                        } else {
                            NativeStacker.alignAndFocusStack(
                                imagePaths = captureResult.framePaths.toTypedArray(),
                                outputPath = focusHybridTempFile.absolutePath,
                                imuHomographies = captureResult.imuHomographies,
                                shakeScores = captureResult.shakeScores,
                                frameWeights = frameWeights,
                                deghostMaskPath = deghostMaskFile?.absolutePath,
                                sessionPlanesDir = sessionPlanesDir.absolutePath,
                                focusMapOutputPath = focusMapFile.absolutePath,
                                workerThreads = deviceTier.workerThreads,
                                highMemMode = deviceTier.isHighMemDevice,
                                timingsOut = primaryTimings,
                                noiseFloorScale = profile.noiseFloorScale,
                                alignRoiMargin = profile.alignRoiMargin,
                                maxScaleDelta = profile.maxScaleDelta
                            )
                        }
                    }
                    if (!focusOk || !focusHybridTempFile.exists() || focusHybridTempFile.length() == 0L) {
                        _uiState.update {
                            it.copy(processingState = ProcessingState.Error("Focus stage failed in hybrid stack."))
                        }
                        return@launch
                    }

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
                            deghostMaskPath = deghostMaskFile?.absolutePath,
                            workerThreads = deviceTier.workerThreads,
                            timingsOut = secondaryTimings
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
                        if (captureResult.yuvFrames.size >= 2) {
                            val yArr = captureResult.yuvFrames.map { it.yBuffer }.toTypedArray()
                            val uArr = captureResult.yuvFrames.map { it.uBuffer }.toTypedArray()
                            val vArr = captureResult.yuvFrames.map { it.vBuffer }.toTypedArray()
                            NativeStacker.alignAndFocusStackYuv(
                                yBuffers = yArr,
                                uBuffers = uArr,
                                vBuffers = vArr,
                                width = captureResult.yuvFrames[0].width,
                                height = captureResult.yuvFrames[0].height,
                                outputPath = mergedFile.absolutePath,
                                imuHomographies = captureResult.imuHomographies,
                                shakeScores = captureResult.shakeScores,
                                frameWeights = frameWeights,
                                deghostMaskPath = deghostMaskFile?.absolutePath,
                                sessionPlanesDir = sessionPlanesDir.absolutePath,
                                focusMapOutputPath = focusMapFile.absolutePath,
                                workerThreads = deviceTier.workerThreads,
                                highMemMode = deviceTier.isHighMemDevice,
                                timingsOut = primaryTimings,
                                noiseFloorScale = profile.noiseFloorScale,
                                alignRoiMargin = profile.alignRoiMargin,
                                maxScaleDelta = profile.maxScaleDelta
                            )
                        } else {
                            NativeStacker.alignAndFocusStack(
                                imagePaths = captureResult.framePaths.toTypedArray(),
                                outputPath = mergedFile.absolutePath,
                                imuHomographies = captureResult.imuHomographies,
                                shakeScores = captureResult.shakeScores,
                                frameWeights = frameWeights,
                                deghostMaskPath = deghostMaskFile?.absolutePath,
                                sessionPlanesDir = sessionPlanesDir.absolutePath,
                                focusMapOutputPath = focusMapFile.absolutePath,
                                workerThreads = deviceTier.workerThreads,
                                highMemMode = deviceTier.isHighMemDevice,
                                timingsOut = primaryTimings,
                                noiseFloorScale = profile.noiseFloorScale,
                                alignRoiMargin = profile.alignRoiMargin,
                                maxScaleDelta = profile.maxScaleDelta
                            )
                        }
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

                // Save to Pictures/StackCam in MediaStore (preserving existing behavior)
                val tMediaSaveStart = SystemClock.elapsedRealtime()
                val savedUri = withContext(Dispatchers.IO) {
                    GallerySaver.saveStackedJpeg(
                        context = appContext,
                        sourceFile = mergedFile,
                        prefix = prefix,
                        rotationDegrees = cameraManager.sensorOrientation
                    )
                }
                val mediaStoreSaveMs = (SystemClock.elapsedRealtime() - tMediaSaveStart).coerceAtLeast(0L)

                if (savedUri == null) {
                    _uiState.update {
                        it.copy(processingState = ProcessingState.Error("Failed to save image to gallery."))
                    }
                    return@launch
                }

                val alignMs = primaryTimings[1] + secondaryTimings[1]
                val mergeMs = primaryTimings[2] + secondaryTimings[2]
                val saveMs = primaryTimings[3] + secondaryTimings[3] + mediaStoreSaveMs

                // Persist merged.jpg (atomic rename/move) + meta.json inside sessions/<timestamp>/
                withContext(Dispatchers.IO) {
                    SessionStore.moveFileAtomicOrRename(mergedFile, sessionMergedFile)
                    val diopters = if (isPureHdr) {
                        emptyList()
                    } else {
                        captureResult.sensorBundle.frames.map { it.focusDistanceDiopter }
                    }
                    val fullRawPaths = captureResult.sessionRawFiles.map { name ->
                        File(sessionRawDir, name).absolutePath
                    }
                    val fullRawSizes = fullRawPaths.map { path -> File(path).length() }
                    val sizeBytes = SessionStore.computeFolderSizeBytes(sessionDir)
                    val meta = SessionMetadata(
                        timestamp = sessionTimestamp,
                        frameCount = diopters.size,
                        nearDiopter = snapshot.nearDiopter,
                        farDiopter = snapshot.farDiopter,
                        diopters = diopters,
                        hasRaw = fullRawPaths.isNotEmpty(),
                        hasHdr = isPureHdr || (isHybrid && prefix == "STACK_HYBRID"),
                        mergedUri = savedUri.toString(),
                        rotationDegrees = cameraManager.sensorOrientation,
                        totalSizeBytes = sizeBytes,
                        rawFileNames = captureResult.sessionRawFiles,
                        rawPaths = fullRawPaths,
                        rawSizes = fullRawSizes,
                        captureMs = captureMs,
                        alignMs = alignMs,
                        mergeMs = mergeMs,
                        saveMs = saveMs,
                        peakMode = snapshot.isFocusPeakingEnabled,
                        cameraLabel = cameraManager.activeModule?.label.orEmpty(),
                        eqFocalLength35mm = cameraManager.activeModule?.eqFocalLength35mm ?: 0f,
                        sensorProfile = profile.displayName,
                        oisEnabled = cameraManager.supportsOis && profile.enableOis,
                        hiResEnabled = false,
                        resolutionWidth = cameraManager.captureSize.width,
                        resolutionHeight = cameraManager.captureSize.height,
                        resolutionMegapixels = kotlin.math.round(
                            (cameraManager.captureSize.width.toLong() * cameraManager.captureSize.height.toLong()) / 1_000_000.0
                        ).toInt(),
                        isMaxResPixelMode = false,
                        totalZoom = snapshot.totalZoom,
                        localZoom = snapshot.localZoom
                    )
                    SessionStore.saveMetadata(sessionDir, meta)
                    if (snapshot.isRawEnabled && snapshot.supportsRaw) {
                        val rec = SessionRecord(sessionDir, meta)
                        if (RawStorageManager.ensureMergedLinearDng(rec) && snapshot.autoDropSourceRaws) {
                            RawStorageManager.compactKeepMergedRaw(appContext, rec)
                        }
                    }
                    RawStorageManager.enforcePolicy(appContext, openSessionName = sessionDir.name)
                    sessionCommitted = true
                    Log.i(
                        "StackCamPerf",
                        "[$prefix] frames=${captureResult.framePaths.size} raw=${fullRawPaths.size} " +
                            "yuvDirect=${captureResult.yuvFrames.isNotEmpty()} " +
                            "peak=${snapshot.isFocusPeakingEnabled} highMem=${deviceTier.isHighMemDevice} | " +
                            "cap=${captureMs}ms align=${alignMs}ms merge=${mergeMs}ms save=${saveMs}ms " +
                            "total=${captureMs + alignMs + mergeMs + saveMs}ms"
                    )
                }

                val thumbnail = withContext(Dispatchers.IO) {
                    SessionStore.decodeMergedBitmap(
                        sessionMergedFile,
                        cameraManager.sensorOrientation,
                        THUMBNAIL_MAX_WIDTH
                    )
                }

                val refreshedSessions = withContext(Dispatchers.IO) {
                    SessionStore.listSessions(appContext)
                }
                val totalSessionsBytes = withContext(Dispatchers.IO) {
                    SessionStore.getTotalSessionsSizeBytes(appContext)
                }

                val savedMsg = if (snapshot.isRawEnabled && snapshot.supportsRaw) {
                    "Saved session + RAW DNGs & Pictures/StackCam"
                } else {
                    "Saved to Pictures/StackCam"
                }

                Log.i(TAG, "Stack pipeline complete ($prefix): $savedUri | session=${sessionDir.absolutePath}")
                _uiState.update {
                    it.copy(
                        sessions = refreshedSessions,
                        totalSessionsSizeBytes = totalSessionsBytes,
                        selectedSessionIndex = 0,
                        processingState = ProcessingState.Saved(savedUri, thumbnail, savedMsg),
                        lastThumbnail = thumbnail ?: it.lastThumbnail,
                        lastSavedUri = savedUri
                    )
                }
            } catch (e: Exception) {
                CrashLogger.logError(TAG, "Capture/stack pipeline failed", e)
                _uiState.update {
                    it.copy(processingState = ProcessingState.Error(e.message ?: "Unexpected error"))
                }
            } finally {
                runCatching { aiEngine?.close() }
                withContext(Dispatchers.IO) {
                    if (!sessionCommitted) {
                        SessionStore.deleteSession(sessionDir)
                    }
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
}
