package com.arnab.stackcam

import android.Manifest
import android.content.Intent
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.arnab.stackcam.camera.Camera2BracketingManager
import com.arnab.stackcam.ui.SessionViewerScreen
import com.arnab.stackcam.ui.StackCamScreen
import com.arnab.stackcam.ui.theme.StackCamTheme

class MainActivity : ComponentActivity() {

    private val viewModel: StackCamViewModel by viewModels()
    private lateinit var cameraManager: Camera2BracketingManager

    private var hasCameraPermission by mutableStateOf(false)
    private var activeSurfaceTexture: SurfaceTexture? = null
    private var peakingBitmap by mutableStateOf<Bitmap?>(null)
    private var peakingTick by mutableIntStateOf(0)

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

        cameraManager = Camera2BracketingManager(this)
        cameraManager.setFocusPeakingCallback { bmp ->
            runOnUiThread {
                peakingBitmap = bmp
                peakingTick++
            }
        }
        val nativeReady = NativeStacker.ensureLoaded()
        viewModel.syncHardwareCapabilities(
            minFocusDistance = cameraManager.minFocusDistance,
            supportsManualControl = cameraManager.supportsManualControl,
            supportsRaw = cameraManager.supportsRaw,
            nativeEngineReady = nativeReady,
            calibrationInfo = cameraManager.calibrationInfo,
            imuSensorStatus = cameraManager.imuSensorDescription,
            availableModules = cameraManager.availableModules,
            selectedModuleId = cameraManager.activeModule?.selectionKey,
            activeCameraLabel = cameraManager.activeModule?.label.orEmpty(),
            isFixedFocusLens = cameraManager.activeModule?.isFixedFocus ?: (cameraManager.minFocusDistance <= 0f),
            sensorProfile = cameraManager.activeSensorProfile,
            supportsHiResMode = cameraManager.supportsHiResMode,
            isHiResEnabled = cameraManager.isHiResEnabled,
            hiResLabel = cameraManager.hiResSize?.let { "${it.width}×${it.height}" },
            resolutionOptions = cameraManager.resolutionOptions,
            selectedResolutionTier = cameraManager.activeResolutionOption?.tier
                ?: com.arnab.stackcam.camera.ResolutionTier.STANDARD,
            lensFocalLengthMm = cameraManager.activeModule?.focalLengthMm ?: 6.9f,
            lensAperture = cameraManager.lensAperture,
            sensorDiagMm = cameraManager.sensorDiagMm
        )

        hasCameraPermission = isCameraPermissionGranted()
        if (!hasCameraPermission) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }

        setContent {
            val uiState by viewModel.uiState.collectAsState()
            StackCamTheme {
                if (uiState.showSessionViewer) {
                    SessionViewerScreen(
                        sessions = uiState.sessions,
                        selectedIndex = uiState.selectedSessionIndex,
                        totalSessionsSizeBytes = uiState.totalSessionsSizeBytes,
                        processingState = uiState.processingState,
                        deviceTier = viewModel.deviceTier,
                        onSelectSession = viewModel::selectSession,
                        onBack = viewModel::closeSessionViewer,
                        onDeleteSession = viewModel::deleteSession,
                        onExportMergedCopy = viewModel::exportMergedCopy,
                        onExportRefocusedCopy = viewModel::exportRefocusedCopy,
                        onExportFocusRackMp4 = viewModel::exportFocusRackMp4,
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
                        onRequestCameraPermission = {
                            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                        },
                        onSurfaceAvailable = { surface ->
                            activeSurfaceTexture = surface
                            if (hasCameraPermission) {
                                openCameraAndStartPreview()
                            }
                        },
                        onSurfaceDestroyed = {
                            activeSurfaceTexture = null
                            cameraManager.closeCamera()
                        },
                        onToggleRaw = { viewModel.toggleRaw(cameraManager) },
                        onToggleAiMerge = viewModel::toggleAiMerge,
                        onToggleFocusPeaking = { viewModel.toggleFocusPeaking(cameraManager) },
                        onToggleRangePicker = viewModel::toggleRangePicker,
                        onCancelRangePicker = viewModel::cancelRangePicker,
                        onSelectCameraModule = { module ->
                            cameraManager.switchCamera(
                                module = module,
                                enableRawOutput = viewModel.uiState.value.isRawEnabled,
                                enablePeakingOutput = viewModel.uiState.value.isFocusPeakingEnabled,
                                onNotice = { msg ->
                                    runOnUiThread { viewModel.showTransientInfo(msg) }
                                },
                                onSwitched = { switched ->
                                    runOnUiThread {
                                        viewModel.syncHardwareCapabilities(
                                            minFocusDistance = cameraManager.minFocusDistance,
                                            supportsManualControl = cameraManager.supportsManualControl,
                                            supportsRaw = cameraManager.supportsRaw,
                                            nativeEngineReady = NativeStacker.ensureLoaded(),
                                            calibrationInfo = cameraManager.calibrationInfo,
                                            imuSensorStatus = cameraManager.imuSensorDescription,
                                            availableModules = cameraManager.availableModules,
                                            selectedModuleId = switched.selectionKey,
                                            activeCameraLabel = switched.label,
                                            isFixedFocusLens = switched.isFixedFocus,
                                            resetFocusRange = true,
                                            sensorProfile = cameraManager.activeSensorProfile,
                                            supportsHiResMode = cameraManager.supportsHiResMode,
                                            isHiResEnabled = cameraManager.isHiResEnabled,
                                            hiResLabel = cameraManager.hiResSize?.let { "${it.width}×${it.height}" },
                                            resolutionOptions = cameraManager.resolutionOptions,
                                            selectedResolutionTier = cameraManager.activeResolutionOption?.tier
                                                ?: com.arnab.stackcam.camera.ResolutionTier.STANDARD,
                                            lensFocalLengthMm = switched.focalLengthMm,
                                            lensAperture = cameraManager.lensAperture,
                                            sensorDiagMm = cameraManager.sensorDiagMm
                                        )
                                    }
                                }
                            )
                        },
                        onSelectResolutionTier = { tier -> viewModel.selectResolutionTier(cameraManager, tier) },
                        onToggleHiRes = { viewModel.toggleHiRes(cameraManager) },
                        onOpenCalibrationDialog = { viewModel.setShowCalibrationDialog(true) },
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
                            val step = viewModel.uiState.value.rangePickerStep
                            if (step != RangePickerStep.OFF) {
                                cameraManager.focusAtPoint(x, y) { lockedDiopter ->
                                    runOnUiThread {
                                        viewModel.onRangePointLocked(lockedDiopter)
                                    }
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
            Intent(Intent.ACTION_VIEW).apply {
                type = "image/*"
            }
        }
        runCatching { startActivity(intent) }
            .onFailure {
                Toast.makeText(this, "No gallery app found to open image", Toast.LENGTH_SHORT).show()
            }
    }

    private fun isCameraPermissionGranted(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }
}
