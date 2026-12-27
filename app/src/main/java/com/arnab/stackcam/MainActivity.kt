package com.arnab.stackcam

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.arnab.stackcam.camera.Camera2BracketingManager
import com.arnab.stackcam.camera.HorizonState
import com.arnab.stackcam.ui.LocalStackHaptics
import com.arnab.stackcam.ui.SessionViewerScreen
import com.arnab.stackcam.ui.SettingsScreen
import com.arnab.stackcam.ui.StackCamScreen
import com.arnab.stackcam.ui.rememberStackHaptics
import com.arnab.stackcam.ui.theme.StackCamTheme

class MainActivity : ComponentActivity() {

    private val viewModel: StackCamViewModel by viewModels()
    private lateinit var cameraManager: Camera2BracketingManager

    private var hasCameraPermission by mutableStateOf(false)
    private var activeSurfaceTexture: SurfaceTexture? = null
    private var peakingBitmap by mutableStateOf<Bitmap?>(null)
    private var peakingTick by mutableIntStateOf(0)
    private var histogramBins by mutableStateOf(FloatArray(32))
    private var rollDegrees by mutableFloatStateOf(0f)
    @Volatile
    private var latestHorizonState: HorizonState = HorizonState()

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (granted) {
            openCameraAndStartPreview()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.colorMode = ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT

        cameraManager = Camera2BracketingManager(this)
        cameraManager.setHorizonCallback { hs ->
            latestHorizonState = hs
        }
        cameraManager.setFocusPeakingCallback { bmp ->
            runOnUiThread {
                peakingBitmap = bmp
                peakingTick++
            }
        }
        cameraManager.setHistogramCallback { bins ->
            runOnUiThread {
                histogramBins = bins
            }
        }
        cameraManager.setTelemetryCallback { shutterNs, iso ->
            runOnUiThread {
                viewModel.updateLiveTelemetry(shutterNs, iso)
            }
        }
        cameraManager.setRollAngleCallback { deg ->
            runOnUiThread {
                rollDegrees = deg
            }
        }

        val nativeReady = NativeStacker.ensureLoaded()
        syncCapabilities(resetRange = false)

        hasCameraPermission = isCameraPermissionGranted()
        if (!hasCameraPermission) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }

        setContent {
            val uiState by viewModel.uiState.collectAsState()
            val haptics = rememberStackHaptics(enabled = uiState.hapticsEnabled)
            StackCamTheme(palette = uiState.selectedPalette) {
                CompositionLocalProvider(LocalStackHaptics provides haptics) {
                if (uiState.showSettingsScreen) {
                    SettingsScreen(
                        uiState = uiState,
                        storageBreakdown = uiState.storageBreakdown,
                        onBack = {
                            viewModel.closeSettings()
                            if (hasCameraPermission && activeSurfaceTexture != null) {
                                openCameraAndStartPreview()
                            }
                        },
                        onSelectPalette = viewModel::selectPalette,
                        onToggleAiMerge = viewModel::setAiMergeEnabled,
                        onToggleGrid = viewModel::setShowGrid,
                        onToggleHorizon = viewModel::setShowHorizon,
                        onToggleHistogram = { show -> viewModel.setShowHistogram(cameraManager, show) },
                        onPeakingSensitivityChange = viewModel::setPeakingSensitivity,
                        onHapticsEnabledChange = viewModel::setHapticsEnabled,
                        onAutoDropSourceRawsChange = viewModel::setAutoDropSourceRaws,
                        onMaxRawCacheGbChange = viewModel::setMaxRawCacheGb,
                        onAutoCompactDaysChange = viewModel::setAutoCompactDays,
                        onCompactAllUnstarred = viewModel::compactAllUnstarred,
                        onCaptureDarkFrame = {
                            viewModel.closeSettings()
                            viewModel.captureMasterDarkFrame(cameraManager)
                        },
                        onToggleDarkFrameSubtraction = viewModel::setUseDarkFrameSubtraction
                    )
                } else if (uiState.showSessionViewer) {
                    SessionViewerScreen(
                        sessions = uiState.sessions,
                        selectedIndex = uiState.selectedSessionIndex,
                        totalSessionsSizeBytes = uiState.totalSessionsSizeBytes,
                        peakingSensitivity = uiState.peakingSensitivity,
                        processingState = uiState.processingState,
                        deviceTier = viewModel.deviceTier,
                        onSelectSession = viewModel::selectSession,
                        onBack = viewModel::closeSessionViewer,
                        onDeleteSession = viewModel::deleteSession,
                        onToggleStar = viewModel::toggleSessionStar,
                        onCompactKeepMergedRaw = viewModel::compactKeepMergedRaw,
                        onCompactToJpgOnly = viewModel::compactToJpgOnly,
                        onExportMergedCopy = viewModel::exportMergedCopy,
                        onExportRefocusedCopy = viewModel::exportRefocusedCopy,
                        onExportSelectedRangeJpg = viewModel::exportSelectedRangeJpg,
                        onExportMergedHeic = viewModel::exportMergedHeic,
                        onExportSelectedRangeHeic = viewModel::exportSelectedRangeHeic,
                        onExportSelectedRangeDng = viewModel::exportSelectedRangeDng,
                        onExportFocusRackMp4 = { rec, s, e -> viewModel.exportFocusRackMp4(rec, s, e) },
                        onOpenSystemGallery = ::openImageInGallery,
                        onTransientConsumed = viewModel::clearTransientState
                    )
                } else {
                    StackCamScreen(
                        uiState = uiState,
                        hasCameraPermission = hasCameraPermission,
                        previewSize = cameraManager.previewSize,
                        peakingBitmap = peakingBitmap,
                        peakingTick = peakingTick,
                        histogramBins = histogramBins,
                        rollDegrees = rollDegrees,
                        horizonStateProvider = { latestHorizonState },
                        onRequestCameraPermission = {
                            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                        },
                        onSurfaceAvailable = { surface ->
                            activeSurfaceTexture = surface
                            if (hasCameraPermission) openCameraAndStartPreview()
                        },
                        onSurfaceDestroyed = {
                            activeSurfaceTexture = null
                            cameraManager.closeCamera()
                        },
                        onToggleRaw = { viewModel.toggleRaw(cameraManager) },
                        onCycleFlashMode = { viewModel.cycleFlashMode(cameraManager) },
                        onToggleAiMerge = viewModel::toggleAiMerge,
                        onToggleFocusPeaking = { viewModel.toggleFocusPeaking(cameraManager) },
                        onToggleRangePicker = viewModel::toggleRangePicker,
                        onCancelRangePicker = viewModel::cancelRangePicker,
                        onSelectCameraModule = { module ->
                            cameraManager.switchCamera(
                                module = module,
                                enableRawOutput = viewModel.uiState.value.isRawEnabled,
                                enablePeakingOutput = viewModel.uiState.value.isFocusPeakingEnabled,
                                onNotice = { msg -> runOnUiThread { viewModel.showTransientInfo(msg) } },
                                onSwitched = {
                                    runOnUiThread { syncCapabilities(resetRange = true) }
                                }
                            )
                        },
                        onZoomChange = { nextZoom ->
                            viewModel.setTotalZoom(cameraManager, nextZoom) { targetModule ->
                                cameraManager.switchCamera(
                                    module = targetModule,
                                    enableRawOutput = viewModel.uiState.value.isRawEnabled,
                                    enablePeakingOutput = viewModel.uiState.value.isFocusPeakingEnabled,
                                    onNotice = { msg -> runOnUiThread { viewModel.showTransientInfo(msg) } },
                                    onSwitched = {
                                        runOnUiThread { syncCapabilities(resetRange = false) }
                                    }
                                )
                            }
                        },
                        onSelectPalette = viewModel::selectPalette,
                        onToggleExposureControl = viewModel::toggleExposureControl,
                        onManualIsoChange = { iso -> viewModel.setManualIso(cameraManager, iso) },
                        onManualShutterChange = { ns -> viewModel.setManualShutterNs(cameraManager, ns) },
                        onToggleGrid = viewModel::setShowGrid,
                        onToggleHorizon = viewModel::setShowHorizon,
                        onToggleHistogram = { show -> viewModel.setShowHistogram(cameraManager, show) },
                        onDrawerCollapsedChange = viewModel::setDrawerCollapsed,
                        onOpenCalibrationDialog = {
                            cameraManager.closeCamera()
                            viewModel.openSettings()
                        },
                        onDismissCalibrationDialog = { viewModel.setShowCalibrationDialog(false) },
                        onCaptureDarkFrame = { viewModel.captureMasterDarkFrame(cameraManager) },
                        onToggleDarkFrameSubtraction = viewModel::setUseDarkFrameSubtraction,
                        onNearDiopterChange = { diopter ->
                            viewModel.setNearDiopter(diopter)
                            cameraManager.previewFocusDistance(diopter)
                        },
                        onFarDiopterChange = { diopter ->
                            viewModel.setFarDiopter(diopter)
                            cameraManager.previewFocusDistance(diopter)
                        },
                        onFocusFrameCountChange = viewModel::setFocusFrameCount,
                        onHdrEnabledChange = viewModel::setHdrEnabled,
                        onEvStepChange = viewModel::setEvStep,
                        onShutterPressed = { viewModel.triggerCaptureAndStack(cameraManager) },
                        onConfirmLowStorageCapture = {
                            viewModel.triggerCaptureAndStack(cameraManager, bypassStorageCheck = true)
                        },
                        onDismissLowStorageWarning = viewModel::dismissLowStorageWarning,
                        onOpenSessionViewer = viewModel::openSessionViewer,
                        onTapToFocus = { x, y ->
                            if (viewModel.uiState.value.rangePickerStep != RangePickerStep.OFF) {
                                cameraManager.focusAtPoint(x, y) { lockedDiopter ->
                                    runOnUiThread { viewModel.onRangePointLocked(lockedDiopter) }
                                }
                            } else {
                                cameraManager.focusAtPoint(x, y)
                            }
                        },
                        onTransientConsumed = viewModel::clearTransientState
                    )
                }
                }
            }
        }
    }

    private fun syncCapabilities(resetRange: Boolean) {
        val active = cameraManager.activeModule
        viewModel.syncHardwareCapabilities(
            minFocusDistance = cameraManager.minFocusDistance,
            supportsManualControl = cameraManager.supportsManualControl,
            supportsRaw = cameraManager.supportsRaw,
            supportsFlash = cameraManager.supportsFlash,
            nativeEngineReady = NativeStacker.ensureLoaded(),
            calibrationInfo = cameraManager.calibrationInfo,
            imuSensorStatus = cameraManager.imuSensorDescription,
            availableModules = cameraManager.availableModules,
            selectedModuleId = active?.selectionKey,
            activeCameraLabel = active?.label.orEmpty(),
            isFixedFocusLens = active?.isFixedFocus ?: (cameraManager.minFocusDistance <= 0f),
            resetFocusRange = resetRange,
            sensorProfile = cameraManager.activeSensorProfile,
            lensFocalLengthMm = active?.focalLengthMm ?: 6.9f,
            lensAperture = cameraManager.lensAperture,
            sensorDiagMm = cameraManager.sensorDiagMm,
            minIso = cameraManager.isoRange.lower,
            maxIso = cameraManager.isoRange.upper,
            minShutterNs = cameraManager.exposureTimeRange.lower,
            maxShutterNs = cameraManager.exposureTimeRange.upper
        )
    }

    override fun onResume() {
        super.onResume()
        hasCameraPermission = isCameraPermissionGranted()
        if (hasCameraPermission && activeSurfaceTexture != null) {
            openCameraAndStartPreview()
        }
    }

    override fun onPause() {
        cameraManager.closeCamera()
        super.onPause()
    }

    private fun openCameraAndStartPreview() {
        val surface = activeSurfaceTexture ?: return
        val rawEnabled = viewModel.uiState.value.isRawEnabled
        val peakingEnabled = viewModel.uiState.value.isFocusPeakingEnabled
        cameraManager.openCamera(
            onError = { err ->
                runOnUiThread {
                    Toast.makeText(this, "Camera error: $err", Toast.LENGTH_SHORT).show()
                }
            },
            onOpened = {
                cameraManager.startPreview(
                    surfaceTexture = surface,
                    enableRawOutput = rawEnabled,
                    enablePeakingOutput = peakingEnabled
                )
            }
        )
    }

    private fun openImageInGallery(uri: Uri?) {
        val intent = if (uri != null) {
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "image/jpeg")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_VIEW).apply { type = "image/*" }
        }
        runCatching { startActivity(intent) }
            .onFailure { Toast.makeText(this, "No gallery app found to open image", Toast.LENGTH_SHORT).show() }
    }

    private fun isCameraPermissionGranted(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }
}
