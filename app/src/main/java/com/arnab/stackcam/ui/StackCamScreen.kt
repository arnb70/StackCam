package com.arnab.stackcam.ui

import android.graphics.SurfaceTexture
import android.net.Uri
import android.util.Size
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Exposure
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arnab.stackcam.NativeStacker
import com.arnab.stackcam.ProcessingState
import com.arnab.stackcam.StackUiState
import com.arnab.stackcam.ui.theme.StackObsidian
import com.arnab.stackcam.ui.theme.StackSurface
import com.arnab.stackcam.ui.theme.StackSurfaceVariant
import com.arnab.stackcam.ui.theme.StackTextPrimary
import com.arnab.stackcam.ui.theme.StackTextSecondary
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

enum class StackMode(val label: String) {
    FOCUS("Focus"),
    EXPOSURE("Exposure")
}

@Composable
fun StackCamScreen(
    uiState: StackUiState,
    hasCameraPermission: Boolean,
    previewSize: Size,
    onRequestCameraPermission: () -> Unit,
    onSurfaceAvailable: (SurfaceTexture) -> Unit,
    onSurfaceDestroyed: () -> Unit,
    onModeSelected: (StackMode) -> Unit,
    onToggleRaw: () -> Unit,
    onToggleAiMerge: () -> Unit,
    onOpenCalibrationDialog: () -> Unit,
    onDismissCalibrationDialog: () -> Unit,
    onCaptureDarkFrame: () -> Unit,
    onToggleDarkFrameSubtraction: (Boolean) -> Unit,
    onNearDiopterChange: (Float) -> Unit,
    onFarDiopterChange: (Float) -> Unit,
    onFocusFrameCountChange: (Int) -> Unit,
    onEvStepChange: (Float) -> Unit,
    onExposureFrameCountChange: (Int) -> Unit,
    onExposureModeChange: (Int) -> Unit,
    onShutterPressed: () -> Unit,
    onOpenGalleryItem: (Uri) -> Unit,
    onTapToFocus: (normX: Float, normY: Float) -> Unit,
    onTransientConsumed: () -> Unit
) {
    val snackbarHostState = remember { SnackbarHostState() }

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
            onToggleDarkFrameSubtraction = onToggleDarkFrameSubtraction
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
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top bar
            TopStatusBar(
                uiState = uiState,
                onToggleRaw = onToggleRaw,
                onToggleAiMerge = onToggleAiMerge,
                onOpenCalibrationDialog = onOpenCalibrationDialog
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Viewfinder area
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                ViewfinderArea(
                    hasCameraPermission = hasCameraPermission,
                    previewSize = previewSize,
                    processingState = uiState.processingState,
                    onSurfaceAvailable = onSurfaceAvailable,
                    onSurfaceDestroyed = onSurfaceDestroyed,
                    onTapToFocus = onTapToFocus,
                    onRequestCameraPermission = onRequestCameraPermission
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Bottom control drawer above shutter row
            ControlDrawer(
                uiState = uiState,
                onNearDiopterChange = onNearDiopterChange,
                onFarDiopterChange = onFarDiopterChange,
                onFocusFrameCountChange = onFocusFrameCountChange,
                onEvStepChange = onEvStepChange,
                onExposureFrameCountChange = onExposureFrameCountChange,
                onExposureModeChange = onExposureModeChange
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Shutter row: [Thumbnail]  [Shutter]  [Mode Toggle]
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                GalleryThumbnailButton(
                    thumbnail = uiState.lastThumbnail,
                    enabled = uiState.lastSavedUri != null && !uiState.isBusy,
                    onClick = { uiState.lastSavedUri?.let(onOpenGalleryItem) }
                )

                ShutterButton(
                    enabled = hasCameraPermission && !uiState.isBusy,
                    isBusy = uiState.isBusy,
                    onClick = onShutterPressed
                )

                CompactModeToggle(
                    selectedMode = uiState.mode,
                    enabled = !uiState.isBusy,
                    onModeSelected = onModeSelected
                )
            }
        }
    }
}

@Composable
private fun TopStatusBar(
    uiState: StackUiState,
    onToggleRaw: () -> Unit,
    onToggleAiMerge: () -> Unit,
    onOpenCalibrationDialog: () -> Unit
) {
    val summary = when (uiState.mode) {
        StackMode.FOCUS -> String.format(
            Locale.US,
            "Focus • %df • %.1f–%.1fD",
            uiState.focusFrameCount,
            uiState.nearDiopter,
            uiState.farDiopter
        )

        StackMode.EXPOSURE -> if (uiState.exposureMode == NativeStacker.EXPOSURE_MODE_MERTENS) {
            String.format(
                Locale.US,
                "HDR • %df • ±%.1f EV",
                uiState.exposureFrameCount,
                uiState.evStep
            )
        } else {
            String.format(Locale.US, "NR • %df", uiState.exposureFrameCount)
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "StackCam",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = StackTextPrimary
            )
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = StackTextSecondary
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
    onToggleDarkFrameSubtraction: (Boolean) -> Unit
) {
    val info = uiState.calibrationInfo
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StackSurface,
        title = {
            Text(
                text = "Lens & Sensor Calibration",
                color = StackTextPrimary,
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CalibrationRow("Focus Distance Cal", info.focusDistanceCalibration)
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
                                    text = "Apply on Exposure Stacks",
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
    hasCameraPermission: Boolean,
    previewSize: Size,
    processingState: ProcessingState,
    onSurfaceAvailable: (SurfaceTexture) -> Unit,
    onSurfaceDestroyed: () -> Unit,
    onTapToFocus: (normX: Float, normY: Float) -> Unit,
    onRequestCameraPermission: () -> Unit
) {
    var focusTapOffset by remember { mutableStateOf<Offset?>(null) }

    LaunchedEffect(focusTapOffset) {
        if (focusTapOffset != null) {
            kotlinx.coroutines.delay(1_400)
            focusTapOffset = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(3f / 4f)
            .clip(RoundedCornerShape(22.dp))
            .background(StackSurface)
            .border(1.dp, Color(0xFF282E3A), RoundedCornerShape(22.dp)),
        contentAlignment = Alignment.Center
    ) {
        if (hasCameraPermission) {
            CameraPreview(
                previewSize = previewSize,
                modifier = Modifier.fillMaxSize(),
                onSurfaceAvailable = onSurfaceAvailable,
                onSurfaceDestroyed = onSurfaceDestroyed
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

            val overlayText = when (processingState) {
                is ProcessingState.Capturing ->
                    "Capturing (${processingState.current}/${processingState.total})"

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
                    text = "Grant access so StackCam can capture focus and exposure brackets.",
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
private fun ControlDrawer(
    uiState: StackUiState,
    onNearDiopterChange: (Float) -> Unit,
    onFarDiopterChange: (Float) -> Unit,
    onFocusFrameCountChange: (Int) -> Unit,
    onEvStepChange: (Float) -> Unit,
    onExposureFrameCountChange: (Int) -> Unit,
    onExposureModeChange: (Int) -> Unit
) {
    val enabled = !uiState.isBusy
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
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (uiState.mode == StackMode.FOCUS) {
                val maxDiopter = max(0.1f, uiState.minFocusDistance)
                LabeledSliderRow(
                    label = "Near Focus",
                    valueText = String.format(Locale.US, "%.1f D", uiState.nearDiopter),
                    value = uiState.nearDiopter.coerceIn(0f, maxDiopter),
                    valueRange = 0f..maxDiopter,
                    enabled = enabled && uiState.minFocusDistance > 0f,
                    onValueChange = onNearDiopterChange
                )
                LabeledSliderRow(
                    label = "Far Focus",
                    valueText = String.format(Locale.US, "%.1f D", uiState.farDiopter),
                    value = uiState.farDiopter.coerceIn(0f, maxDiopter),
                    valueRange = 0f..maxDiopter,
                    enabled = enabled && uiState.minFocusDistance > 0f,
                    onValueChange = onFarDiopterChange
                )
                LabeledSliderRow(
                    label = "Frames",
                    valueText = "${uiState.focusFrameCount}",
                    value = uiState.focusFrameCount.toFloat(),
                    valueRange = 3f..15f,
                    steps = 11,
                    enabled = enabled,
                    onValueChange = { onFocusFrameCountChange(it.roundToInt()) }
                )
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(50))
                        .background(StackSurfaceVariant)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    SegmentedOption(
                        text = "HDR Fusion",
                        selected = uiState.exposureMode == NativeStacker.EXPOSURE_MODE_MERTENS,
                        enabled = enabled,
                        modifier = Modifier.weight(1f),
                        onClick = { onExposureModeChange(NativeStacker.EXPOSURE_MODE_MERTENS) }
                    )
                    SegmentedOption(
                        text = "Noise Reduction",
                        selected = uiState.exposureMode == NativeStacker.EXPOSURE_MODE_NOISE_REDUCTION,
                        enabled = enabled,
                        modifier = Modifier.weight(1f),
                        onClick = { onExposureModeChange(NativeStacker.EXPOSURE_MODE_NOISE_REDUCTION) }
                    )
                }

                AnimatedVisibility(visible = uiState.exposureMode == NativeStacker.EXPOSURE_MODE_MERTENS) {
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

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Frames",
                        style = MaterialTheme.typography.labelMedium,
                        color = StackTextSecondary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(3, 5).forEach { count ->
                            val selected = uiState.exposureFrameCount == count
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = if (selected) MaterialTheme.colorScheme.primary else StackSurfaceVariant,
                                modifier = Modifier.clickable(enabled = enabled) {
                                    onExposureFrameCountChange(count)
                                }
                            ) {
                                Text(
                                    text = "$count frames",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimary else StackTextPrimary,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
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
    onValueChange: (Float) -> Unit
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
private fun SegmentedOption(
    text: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
        label = "segBg"
    )
    val fg by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onPrimary else StackTextSecondary,
        label = "segFg"
    )
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = fg,
            maxLines = 1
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

@Composable
private fun CompactModeToggle(
    selectedMode: StackMode,
    enabled: Boolean,
    onModeSelected: (StackMode) -> Unit
) {
    val nextMode = if (selectedMode == StackMode.FOCUS) StackMode.EXPOSURE else StackMode.FOCUS
    val icon = if (selectedMode == StackMode.FOCUS) {
        Icons.Rounded.CenterFocusStrong
    } else {
        Icons.Rounded.Exposure
    }

    Surface(
        shape = RoundedCornerShape(50),
        color = StackSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(enabled = enabled) { onModeSelected(nextMode) }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = selectedMode.label,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = selectedMode.label,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = StackTextPrimary,
                maxLines = 1
            )
        }
    }
}
