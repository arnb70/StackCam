package com.arnab.stackcam.ui

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.util.Size
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NoPhotography
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.arnab.stackcam.BuildConfig
import com.arnab.stackcam.ProcessingState
import com.arnab.stackcam.RangePickerStep
import com.arnab.stackcam.StackUiState
import com.arnab.stackcam.camera.CameraModule
import com.arnab.stackcam.camera.ResolutionTier
import com.arnab.stackcam.util.CrashLogger
import com.arnab.stackcam.ui.theme.StackObsidian
import com.arnab.stackcam.ui.theme.StackSurface
import com.arnab.stackcam.ui.theme.StackSurfaceVariant
import com.arnab.stackcam.ui.theme.StackTextPrimary
import com.arnab.stackcam.ui.theme.StackTextSecondary
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
fun StackCamScreen(
    uiState: StackUiState,
    hasCameraPermission: Boolean,
    previewSize: Size,
    peakingBitmap: Bitmap?,
    peakingTick: Int,
    onRequestCameraPermission: () -> Unit,
    onSurfaceAvailable: (SurfaceTexture) -> Unit,
    onSurfaceDestroyed: () -> Unit,
    onToggleRaw: () -> Unit,
    onToggleAiMerge: () -> Unit,
    onToggleFocusPeaking: () -> Unit,
    onToggleRangePicker: () -> Unit,
    onCancelRangePicker: () -> Unit,
    onSelectCameraModule: (CameraModule) -> Unit,
    onSelectResolutionTier: (ResolutionTier) -> Unit,
    onToggleHiRes: () -> Unit,
    onOpenCalibrationDialog: () -> Unit,
    onDismissCalibrationDialog: () -> Unit,
    onCaptureDarkFrame: () -> Unit,
    onToggleDarkFrameSubtraction: (Boolean) -> Unit,
    onNearDiopterChange: (Float) -> Unit,
    onFarDiopterChange: (Float) -> Unit,
    onFocusFrameCountChange: (Int) -> Unit,
    onHdrEnabledChange: (Boolean) -> Unit,
    onEvStepChange: (Float) -> Unit,
    onShutterPressed: () -> Unit,
    onConfirmLowStorageCapture: () -> Unit,
    onDismissLowStorageWarning: () -> Unit,
    onOpenSessionViewer: () -> Unit,
    onTapToFocus: (normX: Float, normY: Float) -> Unit,
    onTransientConsumed: () -> Unit
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var isDraggingFocusSlider by remember { mutableStateOf(false) }
    var lastTapNorm by remember { mutableStateOf(Offset(0.5f, 0.5f)) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }

    LaunchedEffect(uiState.processingState) {
        when (val state = uiState.processingState) {
            is ProcessingState.Saved -> {
                snackbarHostState.showSnackbar(state.message)
                onTransientConsumed()
            }

            is ProcessingState.Info -> {
                snackbarHostState.showSnackbar(state.message)
                onTransientConsumed()
            }

            is ProcessingState.Error -> {
                snackbarHostState.showSnackbar(state.message)
                onTransientConsumed()
            }

            else -> Unit
        }
    }

    if (uiState.showCalibrationDialog) {
        CalibrationDialog(
            uiState = uiState,
            onDismiss = onDismissCalibrationDialog,
            onCaptureDarkFrame = onCaptureDarkFrame,
            onToggleDarkFrameSubtraction = onToggleDarkFrameSubtraction,
            onToggleHiRes = onToggleHiRes
        )
    }

    uiState.lowStorageWarningMessage?.let { warningMsg ->
        AlertDialog(
            onDismissRequest = onDismissLowStorageWarning,
            containerColor = StackSurface,
            title = { Text("Low Storage for RAW Burst", color = StackTextPrimary) },
            text = { Text(warningMsg, color = StackTextSecondary) },
            confirmButton = {
                Button(
                    onClick = onConfirmLowStorageCapture,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Text("Shoot Anyway")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissLowStorageWarning) {
                    Text("Cancel", color = StackTextSecondary)
                }
            }
        )
    }

    Scaffold(
        containerColor = StackObsidian,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(StackObsidian)
                .padding(innerPadding)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top bar with live unified status summary
            TopStatusBar(
                uiState = uiState,
                onToggleRaw = onToggleRaw,
                onToggleAiMerge = onToggleAiMerge,
                onToggleFocusPeaking = onToggleFocusPeaking,
                onOpenCalibrationDialog = onOpenCalibrationDialog
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Viewfinder area bounded strictly inside maxWidth x maxHeight so it never overlaps TopStatusBar
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .clipToBounds(),
                contentAlignment = Alignment.Center
            ) {
                val targetRatio = 3f / 4f
                val containerRatio = if (maxHeight > 0.dp) maxWidth / maxHeight else targetRatio
                val fittedModifier = if (containerRatio > targetRatio) {
                    Modifier
                        .height(maxHeight)
                        .width(maxHeight * targetRatio)
                } else {
                    Modifier
                        .width(maxWidth)
                        .height(maxWidth / targetRatio)
                }
                ViewfinderArea(
                    modifier = fittedModifier,
                    hasCameraPermission = hasCameraPermission,
                    previewSize = previewSize,
                    peakingBitmap = if (uiState.isFocusPeakingEnabled) peakingBitmap else null,
                    peakingTick = peakingTick,
                    showLoupe = isDraggingFocusSlider && !uiState.isBusy,
                    loupeCenterNorm = lastTapNorm,
                    textureViewRef = textureViewRef,
                    onTextureViewReady = { textureViewRef = it },
                    processingState = uiState.processingState,
                    availableModules = uiState.availableModules,
                    selectedModuleId = uiState.selectedModuleId,
                    isBusy = uiState.isBusy,
                    onSelectCameraModule = onSelectCameraModule,
                    onSurfaceAvailable = onSurfaceAvailable,
                    onSurfaceDestroyed = onSurfaceDestroyed,
                    onTapToFocus = { x, y ->
                        lastTapNorm = Offset(x, y)
                        onTapToFocus(x, y)
                    },
                    onRequestCameraPermission = onRequestCameraPermission
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Unified Stack control drawer
            UnifiedStackControlDrawer(
                uiState = uiState,
                onNearDiopterChange = onNearDiopterChange,
                onFarDiopterChange = onFarDiopterChange,
                onFocusFrameCountChange = onFocusFrameCountChange,
                onHdrEnabledChange = onHdrEnabledChange,
                onEvStepChange = onEvStepChange,
                onToggleRangePicker = onToggleRangePicker,
                onSelectResolutionTier = onSelectResolutionTier,
                onFocusDragStateChange = { dragging -> isDraggingFocusSlider = dragging }
            )

            AnimatedVisibility(visible = uiState.rangePickerStep != RangePickerStep.OFF) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = Color(0xE62B2212),
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .border(1.dp, Color(0xFFFFB74D), RoundedCornerShape(50))
                        .clip(RoundedCornerShape(50))
                        .clickable { onCancelRangePicker() }
                ) {
                    Text(
                        text = if (uiState.rangePickerStep == RangePickerStep.PICK_NEAR) {
                            "Tap NEAR subject  ×"
                        } else {
                            "Tap FAR subject  ×"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFFFCC80),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Shutter row: [Thumbnail]  [Shutter]  [Spacer for centering]
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                GalleryThumbnailButton(
                    thumbnail = uiState.lastThumbnail,
                    enabled = (uiState.sessions.isNotEmpty() || uiState.lastSavedUri != null) && !uiState.isBusy,
                    onClick = onOpenSessionViewer
                )

                ShutterButton(
                    enabled = hasCameraPermission && !uiState.isBusy,
                    isBusy = uiState.isBusy,
                    onClick = onShutterPressed
                )

                // Balances the thumbnail width so the shutter stays centered.
                Spacer(modifier = Modifier.size(56.dp))
            }
        }
    }
}

@Composable
private fun TopStatusBar(
    uiState: StackUiState,
    onToggleRaw: () -> Unit,
    onToggleAiMerge: () -> Unit,
    onToggleFocusPeaking: () -> Unit,
    onOpenCalibrationDialog: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "StackCam ${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = StackTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.alignByBaseline()
                )
            }
            Text(
                text = uiState.statusSummary,
                style = MaterialTheme.typography.bodySmall,
                color = StackTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (!uiState.supportsManualControl) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = Color(0xFF3A2A14)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = "Limited manual control",
                        tint = Color(0xFFFBBF24),
                        modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                            .size(16.dp)
                    )
                }
            }

            // Focus peaking toggle chip (default OFF)
            val peakBg = if (uiState.isFocusPeakingEnabled) Color(0xFF00E676) else StackSurfaceVariant
            val peakFg = if (uiState.isFocusPeakingEnabled) Color(0xFF062112) else StackTextPrimary
            Surface(
                shape = RoundedCornerShape(50),
                color = peakBg,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(enabled = !uiState.isBusy) { onToggleFocusPeaking() }
            ) {
                Text(
                    text = "Peak",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = peakFg,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                )
            }

            // AI toggle chip next to RAW
            val aiBg = if (uiState.isAiMergeEnabled) MaterialTheme.colorScheme.secondary else StackSurfaceVariant
            val aiFg = if (uiState.isAiMergeEnabled) MaterialTheme.colorScheme.onSecondary else StackTextPrimary
            Surface(
                shape = RoundedCornerShape(50),
                color = aiBg,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(enabled = !uiState.isBusy) { onToggleAiMerge() }
            ) {
                Text(
                    text = "AI",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = aiFg,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }

            // RAW toggle chip (dimmed/disabled if device does not support RAW_SENSOR)
            val rawBg = when {
                !uiState.supportsRaw -> StackSurfaceVariant
                uiState.isRawEnabled -> MaterialTheme.colorScheme.primary
                else -> StackSurfaceVariant
            }
            val rawFg = when {
                !uiState.supportsRaw -> StackTextSecondary
                uiState.isRawEnabled -> MaterialTheme.colorScheme.onPrimary
                else -> StackTextPrimary
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = rawBg,
                modifier = Modifier
                    .alpha(if (uiState.supportsRaw) 1f else 0.4f)
                    .clip(RoundedCornerShape(50))
                    .clickable(enabled = uiState.supportsRaw && !uiState.isBusy) { onToggleRaw() }
            ) {
                Text(
                    text = "RAW",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = rawFg,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }

            // Calibrate dialog button
            IconButton(
                onClick = onOpenCalibrationDialog,
                enabled = !uiState.isBusy,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = "Lens & sensor calibration",
                    tint = if (uiState.hasDarkFrame && uiState.useDarkFrameSubtraction) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        StackTextPrimary
                    }
                )
            }
        }
    }
}

@Composable
private fun CalibrationDialog(
    uiState: StackUiState,
    onDismiss: () -> Unit,
    onCaptureDarkFrame: () -> Unit,
    onToggleDarkFrameSubtraction: (Boolean) -> Unit,
    onToggleHiRes: () -> Unit
) {
    val info = uiState.calibrationInfo
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StackSurface,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Lens & Sensor Calibration",
                    color = StackTextPrimary,
                    style = MaterialTheme.typography.titleMedium
                )
                if (uiState.sensorProfileBadge.isNotBlank()) {
                    Text(
                        text = uiState.sensorProfileBadge,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (uiState.supportsHiResMode) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Hi-Res Sensor (${uiState.hiResLabel ?: "Full"})",
                            style = MaterialTheme.typography.bodySmall,
                            color = StackTextPrimary
                        )
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (uiState.isHiResEnabled) MaterialTheme.colorScheme.primary else StackSurfaceVariant,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable { onToggleHiRes() }
                        ) {
                            Text(
                                text = if (uiState.isHiResEnabled) "Hi-Res ON" else "Hi-Res OFF",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (uiState.isHiResEnabled) MaterialTheme.colorScheme.onPrimary else StackTextPrimary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
                CalibrationRow("Focus Distance Cal", info.focusDistanceCalibration)
                if (uiState.deviceTierLabel.isNotBlank()) {
                    CalibrationRow("Compute Profile", uiState.deviceTierLabel)
                }
                CalibrationRow("IMU Stabilization", uiState.imuSensorStatus)
                CalibrationRow("Lens Shading Map", if (info.supportsLensShadingMap) "Supported" else "Unavailable")
                CalibrationRow(
                    "Intrinsics / Distortion",
                    buildString {
                        append(if (info.intrinsicCalibration != null) "Intrinsics ✓" else "Intrinsics —")
                        append("  ")
                        append(if (info.lensDistortion != null) "Distortion ✓" else "Distortion —")
                    }
                )
                CalibrationRow(
                    "Black / White Level",
                    "${info.blackLevelPattern?.joinToString("/") ?: "—"}  |  ${info.whiteLevel ?: "—"}"
                )

                if (uiState.availableModules.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = StackSurfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Camera IDs (${uiState.availableModules.size} rear)",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = StackTextPrimary
                            )
                            uiState.availableModules.forEach { mod ->
                                val activeMark = if (mod.selectionKey == uiState.selectedModuleId) "● " else ""
                                val physPart = if (mod.physicalId != null) "/p${mod.physicalId}" else ""
                                val rawPart = if (mod.supportsRaw) "RAW" else "noRAW"
                                val defYuvStr = mod.defaultYuvMax?.let { "${it.width}×${it.height}" } ?: "-"
                                val defRawStr = mod.defaultRawMax?.let { "${it.width}×${it.height}" } ?: "-"
                                val maxYuvStr = mod.maxResYuvMax?.let { "${it.width}×${it.height}" } ?: "-"
                                val maxRawStr = mod.maxResRawMax?.let { "${it.width}×${it.height}" } ?: "-"
                                Text(
                                    text = "$activeMark${mod.label}  id=${mod.id}$physPart  " +
                                        String.format(
                                            Locale.US,
                                            "%.1fmm(%.0f)  d=%.1f  %s",
                                            mod.focalLengthMm,
                                            mod.eqFocalLength35mm,
                                            mod.minFocusDistance,
                                            rawPart
                                        ) + "\n   Def: $defYuvStr / R:$defRawStr | Max: $maxYuvStr / R:$maxRawStr",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (mod.selectionKey == uiState.selectedModuleId) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        StackTextSecondary
                                    }
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = StackSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Dark Frame Subtraction",
                            style = MaterialTheme.typography.labelLarge,
                            color = StackTextPrimary
                        )
                        Text(
                            text = uiState.darkFrameSummary
                                ?: "Place phone face-down on a table to cover the lens, then capture 3 dark frames.",
                            style = MaterialTheme.typography.bodySmall,
                            color = StackTextSecondary
                        )
                        if (uiState.hasDarkFrame) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Apply when HDR is on",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = StackTextPrimary
                                )
                                Switch(
                                    checked = uiState.useDarkFrameSubtraction,
                                    onCheckedChange = onToggleDarkFrameSubtraction
                                )
                            }
                        }
                    }
                }

                // Persistent Crash Logs section
                val ctx = LocalContext.current
                var crashSummary by remember { mutableStateOf(CrashLogger.getLatestCrashSummary(ctx)) }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = StackSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Crash Logs",
                            style = MaterialTheme.typography.labelLarge,
                            color = StackTextPrimary
                        )
                        Text(
                            text = crashSummary ?: "No crashes recorded",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (crashSummary != null) Color(0xFFFCA5A5) else StackTextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (crashSummary != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                TextButton(
                                    onClick = { CrashLogger.copyLatestToClipboard(ctx) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Copy Log", maxLines = 1, color = StackTextPrimary)
                                }
                                TextButton(
                                    onClick = { CrashLogger.shareLatest(ctx) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Share Log", maxLines = 1, color = StackTextPrimary)
                                }
                                TextButton(
                                    onClick = {
                                        CrashLogger.clearLogs(ctx)
                                        crashSummary = null
                                    }
                                ) {
                                    Text("Clear", color = Color(0xFFF87171))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onCaptureDarkFrame,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Text("Capture Dark Frame")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = StackTextSecondary)
            }
        }
    )
}

@Composable
private fun CalibrationRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = StackTextSecondary
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = StackTextPrimary
        )
    }
}

@Composable
private fun ViewfinderArea(
    modifier: Modifier = Modifier,
    hasCameraPermission: Boolean,
    previewSize: Size,
    peakingBitmap: Bitmap?,
    peakingTick: Int,
    showLoupe: Boolean,
    loupeCenterNorm: Offset,
    textureViewRef: TextureView?,
    onTextureViewReady: (TextureView) -> Unit,
    processingState: ProcessingState,
    availableModules: List<CameraModule>,
    selectedModuleId: String?,
    isBusy: Boolean,
    onSelectCameraModule: (CameraModule) -> Unit,
    onSurfaceAvailable: (SurfaceTexture) -> Unit,
    onSurfaceDestroyed: () -> Unit,
    onTapToFocus: (normX: Float, normY: Float) -> Unit,
    onRequestCameraPermission: () -> Unit
) {
    var focusTapOffset by remember { mutableStateOf<Offset?>(null) }
    var loupeBitmap by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(showLoupe, textureViewRef, loupeCenterNorm) {
        if (!showLoupe) return@LaunchedEffect
        while (showLoupe) {
            val tv = textureViewRef
            if (tv != null && tv.isAvailable && tv.width > 16 && tv.height > 16) {
                val full = runCatching { tv.getBitmap(tv.width / 2, tv.height / 2) }.getOrNull()
                if (full != null) {
                    val patchW = (full.width / 2.5f).toInt().coerceIn(32, full.width)
                    val patchH = (full.height / 2.5f).toInt().coerceIn(32, full.height)
                    val side = kotlin.math.min(patchW, patchH)
                    val cx = (loupeCenterNorm.x * full.width).toInt()
                    val cy = (loupeCenterNorm.y * full.height).toInt()
                    val left = (cx - side / 2).coerceIn(0, full.width - side)
                    val top = (cy - side / 2).coerceIn(0, full.height - side)
                    val crop = runCatching { Bitmap.createBitmap(full, left, top, side, side) }.getOrNull()
                    if (crop != null) {
                        val old = loupeBitmap
                        loupeBitmap = crop
                        if (old != null && old !== crop && !old.isRecycled) old.recycle()
                    }
                    full.recycle()
                }
            }
            kotlinx.coroutines.delay(45L)
        }
    }

    LaunchedEffect(focusTapOffset) {
        if (focusTapOffset != null) {
            kotlinx.coroutines.delay(1_400)
            focusTapOffset = null
        }
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(StackSurface)
            .border(1.dp, Color(0xFF282E3A), RoundedCornerShape(20.dp)),
        contentAlignment = Alignment.Center
    ) {
        if (hasCameraPermission) {
            CameraPreview(
                previewSize = previewSize,
                modifier = Modifier.fillMaxSize(),
                onSurfaceAvailable = onSurfaceAvailable,
                onSurfaceDestroyed = onSurfaceDestroyed,
                onTextureViewReady = onTextureViewReady
            )

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures { offset ->
                            if (size.width > 0 && size.height > 0) {
                                focusTapOffset = offset
                                onTapToFocus(
                                    (offset.x / size.width).coerceIn(0f, 1f),
                                    (offset.y / size.height).coerceIn(0f, 1f)
                                )
                            }
                        }
                    }
            ) {
                val gridColor = Color(0x33FFFFFF)
                val thirdW = size.width / 3f
                val thirdH = size.height / 3f
                drawLine(gridColor, Offset(thirdW, 0f), Offset(thirdW, size.height), strokeWidth = 1f)
                drawLine(gridColor, Offset(thirdW * 2f, 0f), Offset(thirdW * 2f, size.height), strokeWidth = 1f)
                drawLine(gridColor, Offset(0f, thirdH), Offset(size.width, thirdH), strokeWidth = 1f)
                drawLine(gridColor, Offset(0f, thirdH * 2f), Offset(size.width, thirdH * 2f), strokeWidth = 1f)

                // Read peakingTick so each double-buffered frame triggers crisp 60fps overlay redraw
                val peak = if (peakingTick >= 0) peakingBitmap else null
                if (peak != null && !peak.isRecycled && peak.width > 0 && peak.height > 0) {
                    val viewRatio = size.width / size.height.coerceAtLeast(1f)
                    val bmpRatio = peak.width.toFloat() / peak.height.toFloat()
                    val srcW: Int
                    val srcH: Int
                    val srcX: Int
                    val srcY: Int
                    if (bmpRatio > viewRatio) {
                        srcH = peak.height
                        srcW = (srcH * viewRatio).toInt().coerceIn(1, peak.width)
                        srcX = (peak.width - srcW) / 2
                        srcY = 0
                    } else {
                        srcW = peak.width
                        srcH = (srcW / viewRatio).toInt().coerceIn(1, peak.height)
                        srcX = 0
                        srcY = (peak.height - srcH) / 2
                    }
                    drawImage(
                        image = peak.asImageBitmap(),
                        srcOffset = IntOffset(srcX, srcY),
                        srcSize = IntSize(srcW, srcH),
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(size.width.toInt(), size.height.toInt())
                    )
                }

                focusTapOffset?.let { pt ->
                    drawCircle(
                        color = Color(0xFFFFB74D),
                        radius = 34.dp.toPx(),
                        center = pt,
                        style = Stroke(width = 2.dp.toPx())
                    )
                    drawCircle(
                        color = Color(0xFFFFB74D),
                        radius = 3.dp.toPx(),
                        center = pt
                    )
                }
            }

            // 2.5x circular Focus-Check Magnifier Loupe in top-right corner while dragging Near/Far sliders
            AnimatedVisibility(
                visible = showLoupe && loupeBitmap != null,
                enter = fadeIn(tween(120)),
                exit = fadeOut(tween(400)),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(112.dp)
                        .clip(CircleShape)
                        .border(2.dp, Color(0xFFFFB74D), CircleShape)
                        .background(StackObsidian),
                    contentAlignment = Alignment.Center
                ) {
                    val lb = loupeBitmap
                    if (lb != null && !lb.isRecycled) {
                        Image(
                            bitmap = lb.asImageBitmap(),
                            contentDescription = "2.5x focus magnifier",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val c = Offset(size.width / 2f, size.height / 2f)
                        drawLine(Color(0x99FFB74D), Offset(c.x - 10.dp.toPx(), c.y), Offset(c.x + 10.dp.toPx(), c.y), 1.5f)
                        drawLine(Color(0x99FFB74D), Offset(c.x, c.y - 10.dp.toPx()), Offset(c.x, c.y + 10.dp.toPx()), 1.5f)
                    }
                    Surface(
                        color = Color(0xAA0A0B0E),
                        shape = RoundedCornerShape(4.dp),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 6.dp)
                    ) {
                        Text(
                            text = "2.5x",
                            color = Color(0xFFFFCC80),
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                }
            }

            val overlayText = when (processingState) {
                is ProcessingState.Capturing -> if (processingState.isRaw) {
                    "Saving RAW ${processingState.current}/${processingState.total}..."
                } else {
                    "Capturing (${processingState.current}/${processingState.total})"
                }

                is ProcessingState.Merging -> processingState.label
                else -> null
            }

            if (overlayText != null) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xD90A0B0E),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 14.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = overlayText,
                            style = MaterialTheme.typography.labelMedium,
                            color = StackTextPrimary
                        )
                    }
                }
            } else if (availableModules.size > 1 && !isBusy) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = Color(0x990A0B0E),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp)
                        .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(50))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        availableModules.forEach { mod ->
                            val selected = mod.selectionKey == selectedModuleId
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = if (selected) Color(0xE6FFFFFF) else Color.Transparent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .clickable { if (!selected) onSelectCameraModule(mod) }
                            ) {
                                Text(
                                    text = mod.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) Color(0xFF0A0B0E) else Color.White,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(24.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.NoPhotography,
                    contentDescription = "Camera permission required",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(48.dp)
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Camera Permission Needed",
                    style = MaterialTheme.typography.titleMedium,
                    color = StackTextPrimary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Grant access so StackCam can capture focus and exposure stacks.",
                    style = MaterialTheme.typography.bodySmall,
                    color = StackTextSecondary,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = onRequestCameraPermission,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Text("Grant Camera Permission")
                }
            }
        }
    }
}

@Composable
private fun UnifiedStackControlDrawer(
    uiState: StackUiState,
    onNearDiopterChange: (Float) -> Unit,
    onFarDiopterChange: (Float) -> Unit,
    onFocusFrameCountChange: (Int) -> Unit,
    onHdrEnabledChange: (Boolean) -> Unit,
    onEvStepChange: (Float) -> Unit,
    onToggleRangePicker: () -> Unit,
    onSelectResolutionTier: (ResolutionTier) -> Unit,
    onFocusDragStateChange: (Boolean) -> Unit
) {
    val enabled = !uiState.isBusy
    val maxDiopter = max(0.1f, uiState.minFocusDistance)

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = StackSurface,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Color(0xFF232833), RoundedCornerShape(18.dp))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Focus Range",
                    style = MaterialTheme.typography.labelSmall,
                    color = StackTextSecondary
                )
                val pickActive = uiState.rangePickerStep != RangePickerStep.OFF
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (pickActive) Color(0xFFFFB74D) else StackSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(enabled = enabled && uiState.minFocusDistance > 0f) {
                            onToggleRangePicker()
                        }
                ) {
                    Text(
                        text = if (pickActive) "Cancel Pick" else "Pick Range",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (pickActive) Color(0xFF1A1205) else StackTextPrimary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                    )
                }
            }
            if (uiState.isFixedFocusLens) {
                Text(
                    text = "Fixed focus (HDR only)",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFFBBF24),
                    modifier = Modifier.padding(bottom = 2.dp)
                )
            }
            LabeledSliderRow(
                label = "Near Focus",
                valueText = String.format(Locale.US, "%.1f D", uiState.nearDiopter),
                value = uiState.nearDiopter.coerceIn(0f, maxDiopter),
                valueRange = 0f..maxDiopter,
                enabled = enabled && uiState.minFocusDistance > 0f,
                onValueChange = {
                    onFocusDragStateChange(true)
                    onNearDiopterChange(it)
                },
                onValueChangeFinished = { onFocusDragStateChange(false) }
            )
            LabeledSliderRow(
                label = "Far Focus",
                valueText = String.format(Locale.US, "%.1f D", uiState.farDiopter),
                value = uiState.farDiopter.coerceIn(0f, maxDiopter),
                valueRange = 0f..maxDiopter,
                enabled = enabled && uiState.minFocusDistance > 0f,
                onValueChange = {
                    onFocusDragStateChange(true)
                    onFarDiopterChange(it)
                },
                onValueChangeFinished = { onFocusDragStateChange(false) }
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Frames",
                    style = MaterialTheme.typography.labelMedium,
                    color = StackTextSecondary,
                    modifier = Modifier.width(52.dp)
                )
                val autoN = uiState.recommendedFocusFrameCount
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (uiState.focusFrameCount == autoN) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                    } else {
                        StackSurfaceVariant
                    },
                    modifier = Modifier
                        .padding(end = 6.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable(enabled = enabled && uiState.minFocusDistance > 0f) {
                            onFocusFrameCountChange(autoN)
                        }
                ) {
                    Text(
                        text = "Auto ($autoN)",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (uiState.focusFrameCount == autoN) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            StackTextSecondary
                        },
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Slider(
                    value = uiState.focusFrameCount.toFloat(),
                    onValueChange = { onFocusFrameCountChange(it.roundToInt()) },
                    valueRange = 3f..15f,
                    steps = 11,
                    enabled = enabled,
                    modifier = Modifier
                        .weight(1f)
                        .height(34.dp),
                    colors = SliderDefaults.colors(
                        thumbColor = MaterialTheme.colorScheme.primary,
                        activeTrackColor = MaterialTheme.colorScheme.primary,
                        inactiveTrackColor = StackSurfaceVariant
                    )
                )
                Text(
                    text = "${uiState.focusFrameCount}",
                    style = MaterialTheme.typography.labelMedium,
                    color = StackTextPrimary,
                    textAlign = TextAlign.End,
                    modifier = Modifier.width(30.dp)
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "HDR",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = StackTextPrimary
                )
                if (uiState.resolutionOptions.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(StackSurfaceVariant)
                            .padding(2.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        uiState.resolutionOptions.forEach { opt ->
                            val selected = opt.tier == uiState.selectedResolutionTier
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                                modifier = Modifier
                                    .alpha(if (opt.available) 1f else 0.35f)
                                    .clip(RoundedCornerShape(50))
                                    .clickable(enabled = enabled && opt.available) {
                                        onSelectResolutionTier(opt.tier)
                                    }
                            ) {
                                Text(
                                    text = "${opt.megapixels}MP",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimary else StackTextPrimary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }
                Switch(
                    checked = uiState.isHdrEnabled,
                    onCheckedChange = onHdrEnabledChange,
                    enabled = enabled
                )
            }

            AnimatedVisibility(visible = uiState.isHdrEnabled) {
                LabeledSliderRow(
                    label = "EV Step",
                    valueText = String.format(Locale.US, "±%.1f EV", uiState.evStep),
                    value = uiState.evStep,
                    valueRange = 0.5f..3.0f,
                    steps = 4,
                    enabled = enabled,
                    onValueChange = { raw ->
                        val snapped = (raw * 2f).roundToInt() / 2f
                        onEvStepChange(snapped)
                    }
                )
            }
        }
    }
}

@Composable
private fun LabeledSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    steps: Int = 0,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = StackTextSecondary,
            modifier = Modifier.width(74.dp)
        )
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            steps = steps,
            enabled = enabled,
            modifier = Modifier
                .weight(1f)
                .height(34.dp),
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = StackSurfaceVariant
            )
        )
        Text(
            text = valueText,
            style = MaterialTheme.typography.labelMedium,
            color = StackTextPrimary,
            textAlign = TextAlign.End,
            modifier = Modifier.width(56.dp)
        )
    }
}

@Composable
private fun GalleryThumbnailButton(
    thumbnail: android.graphics.Bitmap?,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(56.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(StackSurfaceVariant)
            .border(1.dp, Color(0xFF323946), RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (thumbnail != null) {
            Image(
                bitmap = thumbnail.asImageBitmap(),
                contentDescription = "Last stacked photo",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.PhotoLibrary,
                contentDescription = "Gallery preview",
                tint = StackTextSecondary,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

@Composable
private fun ShutterButton(
    enabled: Boolean,
    isBusy: Boolean,
    onClick: () -> Unit
) {
    val ringColor = if (enabled || isBusy) StackTextPrimary else Color(0xFF475060)
    val coreColor = if (enabled) StackTextPrimary else Color(0xFF2D3340)

    Box(
        modifier = Modifier
            .size(76.dp)
            .clip(CircleShape)
            .border(4.dp, ringColor, CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(7.dp),
        contentAlignment = Alignment.Center
    ) {
        if (isBusy) {
            CircularProgressIndicator(
                modifier = Modifier.size(36.dp),
                strokeWidth = 3.5.dp,
                color = MaterialTheme.colorScheme.primary
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(coreColor)
            )
        }
    }
}
