package com.arnab.stackcam.ui

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.util.Size
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.NoPhotography
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.arnab.stackcam.BuildConfig
import com.arnab.stackcam.ExposureControl
import com.arnab.stackcam.ProcessingState
import com.arnab.stackcam.RangePickerStep
import com.arnab.stackcam.StackUiState
import com.arnab.stackcam.ai.DetectedSubject
import com.arnab.stackcam.ai.FocusAutoMode
import com.arnab.stackcam.camera.CameraModule
import com.arnab.stackcam.camera.FlashMode
import com.arnab.stackcam.ui.theme.LocalStackColors
import com.arnab.stackcam.ui.theme.StackCamPalette
import com.arnab.stackcam.ui.theme.TactileCircleButton
import com.arnab.stackcam.ui.theme.TactilePillButton
import com.arnab.stackcam.ui.theme.TactileSwitch
import com.arnab.stackcam.util.CrashLogger
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val STANDARD_ISO_STOPS = listOf(50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 6400)
private val STANDARD_SHUTTER_NS = listOf(
    1_000_000_000L / 4000L,
    1_000_000_000L / 2000L,
    1_000_000_000L / 1000L,
    1_000_000_000L / 500L,
    1_000_000_000L / 250L,
    1_000_000_000L / 125L,
    10_000_000L, // 1/100s (50Hz flicker-safe)
    1_000_000_000L / 60L,
    20_000_000L, // 1/50s (50Hz flicker-safe)
    1_000_000_000L / 30L,
    40_000_000L, // 1/25s (50Hz flicker-safe)
    1_000_000_000L / 15L,
    1_000_000_000L / 8L,
    1_000_000_000L / 4L
)
private val FLICKER_SAFE_50HZ = setOf(10_000_000L, 20_000_000L, 40_000_000L)

private fun formatShutter(ns: Long): String {
    if (ns <= 0L) return "Auto"
    val sec = ns / 1_000_000_000.0
    return if (sec >= 0.4) {
        String.format(Locale.US, "%.1fs", sec)
    } else {
        val denom = max(1, (1.0 / sec).roundToInt())
        "1/${denom}s"
    }
}

private fun formatDistance(diopter: Float): String {
    if (diopter < 0.1f) return "∞"
    val cm = (100f / diopter).roundToInt()
    return if (cm >= 100) String.format(Locale.US, "%.1f m", cm / 100f) else "$cm cm"
}

private fun tabular(base: TextStyle): TextStyle = base.copy(fontFeatureSettings = "tnum")

@Composable
fun StackCamScreen(
    uiState: StackUiState,
    hasCameraPermission: Boolean,
    previewSize: Size,
    peakingBitmap: Bitmap?,
    peakingTick: Int,
    histogramBins: FloatArray,
    rollDegrees: Float,
    onRequestCameraPermission: () -> Unit,
    onSurfaceAvailable: (SurfaceTexture) -> Unit,
    onSurfaceDestroyed: () -> Unit,
    onToggleRaw: () -> Unit,
    onCycleFlashMode: () -> Unit,
    onToggleAiMerge: () -> Unit,
    onToggleFocusPeaking: () -> Unit,
    onToggleRangePicker: () -> Unit,
    onCancelRangePicker: () -> Unit,
    onSelectCameraModule: (CameraModule) -> Unit,
    onSelectPalette: (StackCamPalette) -> Unit,
    onToggleExposureControl: (ExposureControl) -> Unit,
    onManualIsoChange: (Int?) -> Unit,
    onManualShutterChange: (Long?) -> Unit,
    onToggleGrid: (Boolean) -> Unit,
    onToggleHorizon: (Boolean) -> Unit,
    onToggleHistogram: (Boolean) -> Unit,
    onDrawerCollapsedChange: (Boolean) -> Unit,
    onOpenCalibrationDialog: () -> Unit,
    onDismissCalibrationDialog: () -> Unit,
    onCaptureDarkFrame: () -> Unit,
    onToggleDarkFrameSubtraction: (Boolean) -> Unit,
    onNearDiopterChange: (Float) -> Unit,
    onFarDiopterChange: (Float) -> Unit,
    onFocusAutoModeChange: (FocusAutoMode) -> Unit,
    onLockSubject: (DetectedSubject) -> Unit,
    onAnalyzePreviewFrame: (Bitmap) -> Unit,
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
    val c = LocalStackColors.current
    val haptic = LocalHapticFeedback.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showQuickThemeSheet by remember { mutableStateOf(false) }
    var isDraggingFocusSlider by remember { mutableStateOf(false) }
    var lastTapNorm by remember { mutableStateOf(Offset(0.5f, 0.5f)) }
    var focusTapOffset by remember { mutableStateOf<Offset?>(null) }
    var shutterBlink by remember { mutableStateOf(false) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }
    var pinchAccum by remember { mutableFloatStateOf(1f) }
    var loupeBitmap by remember { mutableStateOf<Bitmap?>(null) }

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

    LaunchedEffect(focusTapOffset) {
        if (focusTapOffset != null) {
            delay(1_500)
            focusTapOffset = null
        }
    }

    LaunchedEffect(shutterBlink) {
        if (shutterBlink) {
            delay(80)
            shutterBlink = false
        }
    }

    LaunchedEffect(uiState.focusAutoMode, textureViewRef, uiState.isBusy, hasCameraPermission) {
        val mode = uiState.focusAutoMode
        if (!hasCameraPermission || uiState.isBusy ||
            (mode != FocusAutoMode.HUMAN && mode != FocusAutoMode.PET && mode != FocusAutoMode.SUBJECT)
        ) {
            return@LaunchedEffect
        }
        while (true) {
            val tv = textureViewRef
            if (tv != null && tv.isAvailable && tv.width > 32 && tv.height > 32) {
                val targetW = 480
                val targetH = ((targetW.toLong() * tv.height) / tv.width).toInt().coerceAtLeast(240)
                val frame = runCatching { tv.getBitmap(targetW, targetH) }.getOrNull()
                if (frame != null) {
                    onAnalyzePreviewFrame(frame)
                }
            }
            delay(110L)
        }
    }

    LaunchedEffect(isDraggingFocusSlider, textureViewRef, lastTapNorm) {
        if (!isDraggingFocusSlider) return@LaunchedEffect
        while (isDraggingFocusSlider) {
            val tv = textureViewRef
            if (tv != null && tv.isAvailable && tv.width > 16 && tv.height > 16) {
                val full = runCatching { tv.getBitmap(tv.width / 2, tv.height / 2) }.getOrNull()
                if (full != null) {
                    val side = min(full.width, full.height).div(2.5f).toInt().coerceIn(32, min(full.width, full.height))
                    val cx = (lastTapNorm.x * full.width).toInt()
                    val cy = (lastTapNorm.y * full.height).toInt()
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
            delay(45L)
        }
    }

    if (uiState.showCalibrationDialog) {
        SettingsCalibrationDialog(
            uiState = uiState,
            onDismiss = onDismissCalibrationDialog,
            onSelectPalette = onSelectPalette,
            onToggleGrid = onToggleGrid,
            onToggleHorizon = onToggleHorizon,
            onToggleHistogram = onToggleHistogram,
            onCaptureDarkFrame = onCaptureDarkFrame,
            onToggleDarkFrameSubtraction = onToggleDarkFrameSubtraction
        )
    }

    if (showQuickThemeSheet) {
        QuickThemeSheet(
            selected = uiState.selectedPalette,
            onSelect = {
                onSelectPalette(it)
                showQuickThemeSheet = false
            },
            onDismiss = { showQuickThemeSheet = false }
        )
    }

    uiState.lowStorageWarningMessage?.let { warningMsg ->
        SolidDialog(onDismiss = onDismissLowStorageWarning) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(c.surfaceCard)
                    .border(1.dp, c.surfaceBorder, RoundedCornerShape(22.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Low Storage for RAW Burst", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = c.textPrimary)
                Text(warningMsg, style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismissLowStorageWarning) {
                        Text("Cancel", color = c.textSecondary)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    TactilePillButton(
                        text = "Shoot Anyway",
                        isActive = true,
                        onClick = onConfirmLowStorageCapture,
                        height = 34.dp
                    )
                }
            }
        }
    }

    // STRICT VERTICAL COLUMN — ZERO OVERLAP, ZERO BLEEDING BEHIND PANELS
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.obsidianBg)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 1. TOP BAR (strictly above viewfinder on solid obsidianBg)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "StackCam ${BuildConfig.VERSION_NAME}",
                    style = TextStyle(
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                        color = c.textPrimary
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )

                Spacer(modifier = Modifier.width(6.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    TactilePillButton(
                        text = "Peak",
                        isActive = uiState.isFocusPeakingEnabled,
                        enabled = !uiState.isBusy,
                        height = 30.dp,
                        fontSize = 11.sp,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        onClick = onToggleFocusPeaking
                    )
                    TactilePillButton(
                        text = "AI",
                        isActive = uiState.isAiMergeEnabled,
                        enabled = !uiState.isBusy,
                        height = 30.dp,
                        fontSize = 11.sp,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        onClick = onToggleAiMerge
                    )
                    TactilePillButton(
                        text = "RAW",
                        isActive = uiState.isRawEnabled,
                        enabled = uiState.supportsRaw && !uiState.isBusy,
                        height = 30.dp,
                        fontSize = 11.sp,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        onClick = onToggleRaw
                    )
                    val flashIcon = when (uiState.flashMode) {
                        FlashMode.OFF -> Icons.Rounded.FlashOff
                        FlashMode.TORCH -> Icons.Rounded.FlashOn
                        FlashMode.AUTO -> Icons.Rounded.FlashAuto
                    }
                    TactileCircleButton(
                        onClick = onCycleFlashMode,
                        size = 32.dp,
                        isActive = uiState.flashMode != FlashMode.OFF,
                        enabled = uiState.supportsFlash && !uiState.isBusy
                    ) {
                        Icon(
                            imageVector = flashIcon,
                            contentDescription = "Flash / Torch mode",
                            tint = if (uiState.flashMode != FlashMode.OFF) c.onAccent else c.textPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    TactileCircleButton(
                        onClick = onOpenCalibrationDialog,
                        size = 32.dp,
                        enabled = !uiState.isBusy
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Menu,
                            contentDescription = "Settings & themes",
                            tint = c.textPrimary,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            }

            // 2. STRICTLY BOUNDED VIEWFINDER (never crosses behind Top Bar, Drawer, or Shutter)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .clipToBounds()
                    .background(Color.Black)
                    .border(1.dp, c.surfaceBorder, RoundedCornerShape(20.dp))
            ) {
                if (hasCameraPermission) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(uiState.availableModules, uiState.selectedModuleId, uiState.isBusy) {
                                detectTransformGestures { _, _, zoom, _ ->
                                    if (uiState.isBusy || uiState.availableModules.size <= 1) return@detectTransformGestures
                                    pinchAccum *= zoom
                                    val curIdx = uiState.availableModules.indexOfFirst { it.selectionKey == uiState.selectedModuleId }
                                    if (curIdx >= 0 && pinchAccum > 1.28f && curIdx < uiState.availableModules.lastIndex) {
                                        pinchAccum = 1f
                                        onSelectCameraModule(uiState.availableModules[curIdx + 1])
                                    } else if (curIdx > 0 && pinchAccum < 0.78f) {
                                        pinchAccum = 1f
                                        onSelectCameraModule(uiState.availableModules[curIdx - 1])
                                    }
                                }
                            }
                    ) {
                        CameraPreview(
                            previewSize = previewSize,
                            modifier = Modifier.fillMaxSize(),
                            onSurfaceAvailable = onSurfaceAvailable,
                            onSurfaceDestroyed = onSurfaceDestroyed,
                            onTextureViewReady = { textureViewRef = it }
                        )
                    }

                    // Viewfinder HUD Canvas (12% grid, peaking, horizon, center tick, L-reticle, subject brackets)
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(uiState.focusAutoMode, uiState.detectedSubjects) {
                                detectTapGestures { offset ->
                                    if (size.width > 0 && size.height > 0) {
                                        val nx = (offset.x / size.width).coerceIn(0f, 1f)
                                        val ny = (offset.y / size.height).coerceIn(0f, 1f)
                                        val hitSubject = if (
                                            uiState.focusAutoMode == FocusAutoMode.HUMAN ||
                                            uiState.focusAutoMode == FocusAutoMode.PET ||
                                            uiState.focusAutoMode == FocusAutoMode.SUBJECT
                                        ) {
                                            uiState.detectedSubjects.firstOrNull {
                                                it.normalizedBox.contains(nx, ny)
                                            }
                                        } else {
                                            null
                                        }
                                        if (hitSubject != null) {
                                            onLockSubject(hitSubject)
                                            focusTapOffset = Offset(hitSubject.centerPoint.x * size.width, hitSubject.centerPoint.y * size.height)
                                            lastTapNorm = Offset(hitSubject.centerPoint.x, hitSubject.centerPoint.y)
                                        } else {
                                            focusTapOffset = offset
                                            lastTapNorm = Offset(nx, ny)
                                            onTapToFocus(lastTapNorm.x, lastTapNorm.y)
                                        }
                                    }
                                }
                            }
                    ) {
                        if (uiState.showGrid) {
                            val gridColor = Color.White.copy(alpha = 0.12f)
                            val thirdW = size.width / 3f
                            val thirdH = size.height / 3f
                            drawLine(gridColor, Offset(thirdW, 0f), Offset(thirdW, size.height), strokeWidth = 1f)
                            drawLine(gridColor, Offset(thirdW * 2f, 0f), Offset(thirdW * 2f, size.height), strokeWidth = 1f)
                            drawLine(gridColor, Offset(0f, thirdH), Offset(size.width, thirdH), strokeWidth = 1f)
                            drawLine(gridColor, Offset(0f, thirdH * 2f), Offset(size.width, thirdH * 2f), strokeWidth = 1f)
                        }

                        // Focus peaking overlay
                        val peak = if (uiState.isFocusPeakingEnabled && peakingTick >= 0) peakingBitmap else null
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

                        // IMU Horizon level line + center tick
                        if (uiState.showHorizon) {
                            val isLevel = abs(rollDegrees) <= 1.0f
                            val lineColor = if (isLevel) c.accent else Color.White.copy(alpha = 0.50f)
                            val halfSpan = 56.dp.toPx()
                            val center = Offset(size.width / 2f, size.height / 2f)
                            // Fixed center tick
                            drawLine(
                                color = Color.White.copy(alpha = 0.45f),
                                start = Offset(center.x, center.y - 6.dp.toPx()),
                                end = Offset(center.x, center.y + 6.dp.toPx()),
                                strokeWidth = 1.2.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                            rotate(degrees = -rollDegrees, pivot = center) {
                                drawLine(
                                    lineColor,
                                    Offset(center.x - halfSpan, center.y),
                                    Offset(center.x - 14.dp.toPx(), center.y),
                                    strokeWidth = if (isLevel) 2.5.dp.toPx() else 1.4.dp.toPx(),
                                    cap = StrokeCap.Round
                                )
                                drawLine(
                                    lineColor,
                                    Offset(center.x + 14.dp.toPx(), center.y),
                                    Offset(center.x + halfSpan, center.y),
                                    strokeWidth = if (isLevel) 2.5.dp.toPx() else 1.4.dp.toPx(),
                                    cap = StrokeCap.Round
                                )
                            }
                        }

                        // L-shaped tap-to-focus reticle
                        focusTapOffset?.let { pt ->
                            val r = 28.dp.toPx()
                            val len = 10.dp.toPx()
                            val stroke = 2.dp.toPx()
                            val col = c.accent
                            drawLine(col, Offset(pt.x - r, pt.y - r), Offset(pt.x - r + len, pt.y - r), stroke, StrokeCap.Round)
                            drawLine(col, Offset(pt.x - r, pt.y - r), Offset(pt.x - r, pt.y - r + len), stroke, StrokeCap.Round)
                            drawLine(col, Offset(pt.x + r, pt.y - r), Offset(pt.x + r - len, pt.y - r), stroke, StrokeCap.Round)
                            drawLine(col, Offset(pt.x + r, pt.y - r), Offset(pt.x + r, pt.y - r + len), stroke, StrokeCap.Round)
                            drawLine(col, Offset(pt.x - r, pt.y + r), Offset(pt.x - r + len, pt.y + r), stroke, StrokeCap.Round)
                            drawLine(col, Offset(pt.x - r, pt.y + r), Offset(pt.x - r, pt.y + r - len), stroke, StrokeCap.Round)
                            drawLine(col, Offset(pt.x + r, pt.y + r), Offset(pt.x + r - len, pt.y + r), stroke, StrokeCap.Round)
                            drawLine(col, Offset(pt.x + r, pt.y + r), Offset(pt.x + r, pt.y + r - len), stroke, StrokeCap.Round)
                        }

                        // Offline AI Subject corner brackets (HUMAN, PET, SUBJECT)
                        if (uiState.focusAutoMode == FocusAutoMode.HUMAN ||
                            uiState.focusAutoMode == FocusAutoMode.PET ||
                            uiState.focusAutoMode == FocusAutoMode.SUBJECT
                        ) {
                            uiState.detectedSubjects.forEach { subj ->
                                val isPrimary = subj == uiState.activeSubject
                                val l = subj.normalizedBox.left * size.width
                                val t = subj.normalizedBox.top * size.height
                                val r = subj.normalizedBox.right * size.width
                                val b = subj.normalizedBox.bottom * size.height
                                val seg = min(r - l, b - t).times(0.18f).coerceIn(10.dp.toPx(), 26.dp.toPx())
                                val col = if (isPrimary) c.accent else Color.White.copy(alpha = 0.55f)
                                val sw = if (isPrimary) 2.4.dp.toPx() else 1.4.dp.toPx()
                                drawLine(col, Offset(l, t), Offset(l + seg, t), sw, StrokeCap.Round)
                                drawLine(col, Offset(l, t), Offset(l, t + seg), sw, StrokeCap.Round)
                                drawLine(col, Offset(r, t), Offset(r - seg, t), sw, StrokeCap.Round)
                                drawLine(col, Offset(r, t), Offset(r, t + seg), sw, StrokeCap.Round)
                                drawLine(col, Offset(l, b), Offset(l + seg, b), sw, StrokeCap.Round)
                                drawLine(col, Offset(l, b), Offset(l, b - seg), sw, StrokeCap.Round)
                                drawLine(col, Offset(r, b), Offset(r - seg, b), sw, StrokeCap.Round)
                                drawLine(col, Offset(r, b), Offset(r, b - seg), sw, StrokeCap.Round)
                                if (isPrimary) {
                                    val ax = subj.centerPoint.x * size.width
                                    val ay = subj.centerPoint.y * size.height
                                    drawCircle(col, radius = 3.dp.toPx(), center = Offset(ax, ay))
                                }
                            }
                        }
                    }

                    // Active Subject solid dark HUD badge
                    uiState.activeSubject?.takeIf {
                        uiState.focusAutoMode == FocusAutoMode.HUMAN ||
                            uiState.focusAutoMode == FocusAutoMode.PET ||
                            uiState.focusAutoMode == FocusAutoMode.SUBJECT
                    }?.let { subj ->
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(start = 12.dp, top = 40.dp)
                                .clip(RoundedCornerShape(50))
                                .background(c.hudBackdrop)
                                .border(1.dp, c.accent.copy(alpha = 0.6f), RoundedCornerShape(50))
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            val dVal = uiState.lastMeasuredDiopter
                            Text(
                                text = "${subj.label.uppercase(Locale.US)} • " +
                                    if (dVal >= 0.1f) String.format(Locale.US, "%.1f D", dVal) else "AF",
                                style = tabular(MaterialTheme.typography.labelSmall),
                                fontWeight = FontWeight.SemiBold,
                                color = c.hudText
                            )
                        }
                    }

                    // Focus distance pill under tap-to-focus reticle
                    focusTapOffset?.let { pt ->
                        val estDiopter = if (uiState.rangePickerStep == RangePickerStep.PICK_FAR) uiState.farDiopter else uiState.nearDiopter
                        Box(
                            modifier = Modifier
                                .offset {
                                    IntOffset(
                                        (pt.x - 44.dp.toPx()).toInt().coerceAtLeast(12),
                                        (pt.y + 34.dp.toPx()).toInt()
                                    )
                                }
                                .clip(RoundedCornerShape(50))
                                .background(c.hudBackdrop)
                                .border(1.dp, c.hudText.copy(alpha = 0.22f), RoundedCornerShape(50))
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = String.format(Locale.US, "%.1f D • %s", estDiopter, formatDistance(estDiopter)),
                                style = tabular(MaterialTheme.typography.labelSmall),
                                color = c.hudText
                            )
                        }
                    }

                    // 80ms shutter blink
                    if (shutterBlink) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.55f))
                        )
                    }

                    // Top-center dark HUD pills (telemetry + mini histogram)
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val activeExp = uiState.manualShutterNs ?: uiState.liveShutterNs
                        val activeIso = uiState.manualIso ?: uiState.liveIso
                        val isManualExp = uiState.manualIso != null || uiState.manualShutterNs != null
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(c.hudBackdrop)
                                .border(1.dp, c.hudText.copy(alpha = 0.20f), RoundedCornerShape(50))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            if (uiState.isBusy) {
                                Icon(Icons.Rounded.Lock, contentDescription = null, tint = c.accent, modifier = Modifier.size(12.dp))
                            } else if (isManualExp) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(c.accent)
                                        .padding(horizontal = 4.dp, vertical = 1.dp)
                                ) {
                                    Text("M", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = c.onAccent)
                                }
                            }
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "%s • ISO %d • f/%.2f",
                                    formatShutter(activeExp),
                                    activeIso,
                                    uiState.liveAperture
                                ),
                                style = tabular(MaterialTheme.typography.labelSmall),
                                color = c.hudText
                            )
                        }

                        if (uiState.showHistogram) {
                            MiniHistogramPill(bins = histogramBins)
                        }
                    }

                    // 2.5x Focus-Check Magnifier Loupe in top-right while dragging Near/Far sliders
                    androidx.compose.animation.AnimatedVisibility(
                        visible = isDraggingFocusSlider && !uiState.isBusy && loupeBitmap != null,
                        enter = fadeIn(tween(100)),
                        exit = fadeOut(tween(400)),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 46.dp, end = 12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(110.dp)
                                .clip(CircleShape)
                                .border(2.dp, c.accent, CircleShape)
                                .background(Color.Black),
                            contentAlignment = Alignment.Center
                        ) {
                            loupeBitmap?.takeIf { !it.isRecycled }?.let { lb ->
                                Image(
                                    bitmap = lb.asImageBitmap(),
                                    contentDescription = "2.5x focus magnifier",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val center = Offset(size.width / 2f, size.height / 2f)
                                drawLine(c.accent.copy(alpha = 0.85f), Offset(center.x - 10.dp.toPx(), center.y), Offset(center.x + 10.dp.toPx(), center.y), 1.5f)
                                drawLine(c.accent.copy(alpha = 0.85f), Offset(center.x, center.y - 10.dp.toPx()), Offset(center.x, center.y + 10.dp.toPx()), 1.5f)
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 6.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(c.hudBackdrop)
                                    .padding(horizontal = 6.dp, vertical = 1.dp)
                            ) {
                                Text("2.5x", style = tabular(MaterialTheme.typography.labelSmall), color = c.hudText)
                            }
                        }
                    }

                    // Bottom-center inside viewfinder: Range picker / status pill & Lens switcher
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val statusPillText = when {
                            uiState.processingState is ProcessingState.Capturing -> {
                                val s = uiState.processingState
                                if (s.isRaw) "Saving RAW ${s.current}/${s.total}…" else "Capturing ${s.current}/${s.total}…"
                            }
                            uiState.processingState is ProcessingState.Merging -> uiState.processingState.label
                            uiState.rangePickerStep == RangePickerStep.PICK_NEAR -> "Tap NEAR subject  ×"
                            uiState.rangePickerStep == RangePickerStep.PICK_FAR -> "Tap FAR subject  ×"
                            else -> null
                        }

                        AnimatedVisibility(visible = statusPillText != null, enter = fadeIn(), exit = fadeOut()) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(c.hudBackdrop)
                                    .border(1.dp, c.hudText.copy(alpha = 0.25f), RoundedCornerShape(50))
                                    .clickable(enabled = uiState.rangePickerStep != RangePickerStep.OFF) {
                                        onCancelRangePicker()
                                    }
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (uiState.isBusy) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = c.accent)
                                }
                                Text(
                                    text = statusPillText.orEmpty(),
                                    style = tabular(MaterialTheme.typography.labelMedium),
                                    fontWeight = FontWeight.SemiBold,
                                    color = c.hudText
                                )
                            }
                        }

                        if (uiState.availableModules.size > 1 && !uiState.isBusy) {
                            AnimatedLensSwitcher(
                                modules = uiState.availableModules,
                                selectedKey = uiState.selectedModuleId,
                                onSelect = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelectCameraModule(it)
                                }
                            )
                        }
                    }
                } else {
                    // Permission prompt inside bounded viewfinder
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(c.surfaceCard)
                            .border(1.dp, c.surfaceBorder, RoundedCornerShape(22.dp))
                            .padding(20.dp)
                    ) {
                        Icon(Icons.Rounded.NoPhotography, contentDescription = null, tint = c.accent, modifier = Modifier.size(40.dp))
                        Spacer(modifier = Modifier.height(10.dp))
                        Text("Camera Permission Needed", style = MaterialTheme.typography.titleMedium, color = c.textPrimary)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            "Grant access so StackCam can capture focus & HDR stacks.",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.textSecondary,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        TactilePillButton(
                            text = "Grant Camera Permission",
                            isActive = true,
                            height = 36.dp,
                            onClick = onRequestCameraPermission
                        )
                    }
                }
            }

            // 3. SOLID PRO CONTROL DRAWER (never overlaps viewfinder)
            CollapsibleProDrawer(
                uiState = uiState,
                onCollapsedChange = onDrawerCollapsedChange,
                onToggleRangePicker = onToggleRangePicker,
                onFocusAutoModeChange = onFocusAutoModeChange,
                onNearDiopterChange = onNearDiopterChange,
                onFarDiopterChange = onFarDiopterChange,
                onFocusDragStateChange = { isDraggingFocusSlider = it },
                onFocusFrameCountChange = onFocusFrameCountChange,
                onHdrEnabledChange = onHdrEnabledChange,
                onEvStepChange = onEvStepChange,
                onToggleExposureControl = onToggleExposureControl,
                onManualIsoChange = onManualIsoChange,
                onManualShutterChange = onManualShutterChange
            )

            // 4. BOTTOM SHUTTER ROW (on solid obsidianBg)
            val captureProgress: Float? = (uiState.processingState as? ProcessingState.Capturing)?.let { s ->
                if (s.total > 0) s.current.toFloat() / s.total.toFloat() else null
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Left: 52dp framed gallery thumbnail
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .shadow(4.dp, RoundedCornerShape(14.dp))
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.buttonSurface)
                        .border(1.dp, c.surfaceBorder, RoundedCornerShape(14.dp))
                        .clickable(
                            enabled = (uiState.sessions.isNotEmpty() || uiState.lastSavedUri != null) && !uiState.isBusy,
                            onClick = onOpenSessionViewer
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    val thumb = uiState.lastThumbnail
                    if (thumb != null && !thumb.isRecycled) {
                        Image(
                            bitmap = thumb.asImageBitmap(),
                            contentDescription = "Open session viewer",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(Icons.Rounded.PhotoLibrary, contentDescription = "Gallery", tint = c.textSecondary, modifier = Modifier.size(22.dp))
                    }
                }

                // Center: Tactile Physical Shutter Button
                PhysicalShutterButton(
                    enabled = hasCameraPermission,
                    isBusy = uiState.isBusy,
                    captureProgress = captureProgress,
                    onClick = {
                        shutterBlink = true
                        onShutterPressed()
                    }
                )

                // Right: Tactile circular Theme switcher
                TactileCircleButton(
                    onClick = { showQuickThemeSheet = true },
                    size = 52.dp
                ) {
                    SplitCircleThemeIcon(color = c.accent, modifier = Modifier.size(22.dp))
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 56.dp, start = 16.dp, end = 16.dp)
        )
    }
}

@Composable
private fun MiniHistogramPill(bins: FloatArray) {
    val c = LocalStackColors.current
    Box(
        modifier = Modifier
            .width(64.dp)
            .height(22.dp)
            .clip(RoundedCornerShape(50))
            .background(c.hudBackdrop)
            .border(1.dp, c.hudText.copy(alpha = 0.20f), RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (bins.isEmpty()) return@Canvas
            val path = Path()
            val stepX = size.width / (bins.size - 1).coerceAtLeast(1)
            path.moveTo(0f, size.height)
            bins.forEachIndexed { idx, v ->
                path.lineTo(idx * stepX, size.height * (1f - v.coerceIn(0f, 1f)))
            }
            path.lineTo(size.width, size.height)
            path.close()
            drawPath(path, color = c.hudText.copy(alpha = 0.25f))
            drawPath(path, color = c.accent, style = Stroke(width = 1.2.dp.toPx()))
        }
    }
}

@Composable
private fun AnimatedLensSwitcher(
    modules: List<CameraModule>,
    selectedKey: String?,
    onSelect: (CameraModule) -> Unit
) {
    val c = LocalStackColors.current
    val pillWidth = 46.dp
    val selIdx = modules.indexOfFirst { it.selectionKey == selectedKey }.coerceAtLeast(0)
    val thumbOffset by animateDpAsState(
        targetValue = pillWidth * selIdx,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy),
        label = "lensIndicator"
    )

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(c.hudBackdrop)
            .border(1.dp, c.hudText.copy(alpha = 0.22f), RoundedCornerShape(50))
            .padding(3.dp)
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .width(pillWidth)
                .height(26.dp)
                .shadow(2.dp, RoundedCornerShape(50))
                .clip(RoundedCornerShape(50))
                .background(c.accent)
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            modules.forEach { mod ->
                val isSel = mod.selectionKey == selectedKey
                Box(
                    modifier = Modifier
                        .width(pillWidth)
                        .height(26.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable { if (!isSel) onSelect(mod) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = mod.label,
                        style = tabular(MaterialTheme.typography.labelSmall),
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                        color = if (isSel) c.onAccent else c.hudText
                    )
                }
            }
        }
    }
}

@Composable
private fun CollapsibleProDrawer(
    uiState: StackUiState,
    onCollapsedChange: (Boolean) -> Unit,
    onToggleRangePicker: () -> Unit,
    onFocusAutoModeChange: (FocusAutoMode) -> Unit,
    onNearDiopterChange: (Float) -> Unit,
    onFarDiopterChange: (Float) -> Unit,
    onFocusDragStateChange: (Boolean) -> Unit,
    onFocusFrameCountChange: (Int) -> Unit,
    onHdrEnabledChange: (Boolean) -> Unit,
    onEvStepChange: (Float) -> Unit,
    onToggleExposureControl: (ExposureControl) -> Unit,
    onManualIsoChange: (Int?) -> Unit,
    onManualShutterChange: (Long?) -> Unit
) {
    val c = LocalStackColors.current
    val enabled = !uiState.isBusy
    val maxDiopter = max(0.1f, uiState.minFocusDistance)

    val summaryLine = String.format(
        Locale.US,
        "%.1fD–%.1fD • %df • ISO %d • %s",
        uiState.nearDiopter,
        uiState.farDiopter,
        uiState.focusFrameCount,
        uiState.manualIso ?: uiState.liveIso,
        formatShutter(uiState.manualShutterNs ?: uiState.liveShutterNs)
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(c.surfaceCard)
            .border(1.dp, c.surfaceBorder, RoundedCornerShape(22.dp))
            .pointerInput(uiState.isDrawerCollapsed) {
                detectVerticalDragGestures { _, dragAmount ->
                    if (dragAmount > 16f && !uiState.isDrawerCollapsed) onCollapsedChange(true)
                    if (dragAmount < -16f && uiState.isDrawerCollapsed) onCollapsedChange(false)
                }
            }
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Top drag handle
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onCollapsedChange(!uiState.isDrawerCollapsed) },
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(36.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(c.textSecondary.copy(alpha = 0.35f))
            )
        }

        if (uiState.isDrawerCollapsed) {
            Text(
                text = summaryLine,
                style = tabular(MaterialTheme.typography.labelMedium),
                color = c.textPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onCollapsedChange(false) }
                    .padding(vertical = 2.dp)
            )
            return@Column
        }

        // 5-Segment Focus Auto Mode bar: Manual | All | Human | Pet | Subject
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            FocusAutoMode.entries.forEach { mode ->
                TactilePillButton(
                    text = mode.label,
                    isActive = uiState.focusAutoMode == mode,
                    enabled = enabled && !uiState.isFixedFocusLens,
                    height = 28.dp,
                    fontSize = 11.sp,
                    contentPadding = PaddingValues(horizontal = 4.dp),
                    modifier = Modifier.weight(1f),
                    onClick = { onFocusAutoModeChange(mode) }
                )
            }
        }

        // Row 1: Focus Range + Pick Range (Manual) or Live Auto Status Pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (uiState.isFixedFocusLens) "Fixed Focus (HDR Only)" else "Focus Range",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = if (uiState.isFixedFocusLens) c.accent else c.textPrimary
            )
            if (uiState.focusAutoMode == FocusAutoMode.MANUAL) {
                val pickActive = uiState.rangePickerStep != RangePickerStep.OFF
                TactilePillButton(
                    text = if (pickActive) "Cancel Pick" else "Pick Range",
                    isActive = !pickActive,
                    enabled = enabled && !uiState.isFixedFocusLens,
                    height = 28.dp,
                    fontSize = 11.sp,
                    onClick = onToggleRangePicker
                )
            } else {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(c.surfaceInner)
                        .border(1.dp, c.surfaceBorder, RoundedCornerShape(50))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = uiState.autoFocusStatusLabel.ifBlank { uiState.focusAutoMode.label },
                        style = tabular(MaterialTheme.typography.labelSmall),
                        color = c.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Row 2: Knurled Focus Range Slider
        KnurledFocusRangeSlider(
            nearDiopter = uiState.nearDiopter,
            farDiopter = uiState.farDiopter,
            maxDiopter = maxDiopter,
            enabled = enabled && !uiState.isFixedFocusLens,
            onNearChange = onNearDiopterChange,
            onFarChange = onFarDiopterChange,
            onDragStateChange = onFocusDragStateChange
        )

        // Row 3: Dotted Frames Slider
        DottedFramesSlider(
            frameCount = uiState.focusFrameCount,
            recommendedCount = uiState.recommendedFocusFrameCount,
            enabled = enabled && !uiState.isFixedFocusLens,
            onFrameCountChange = onFocusFrameCountChange,
            onAutoClick = { onFocusFrameCountChange(uiState.recommendedFocusFrameCount) }
        )

        // Row 4: ISO / Shutter pills (left) + HDR TactileSwitch (right)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val isoLabel = if (uiState.manualIso != null) "ISO ${uiState.manualIso}" else "ISO A"
                    TactilePillButton(
                        text = isoLabel,
                        isActive = uiState.manualIso != null || uiState.activeExposureControl == ExposureControl.ISO,
                        enabled = enabled && uiState.supportsManualControl,
                        height = 28.dp,
                        fontSize = 11.sp,
                        onClick = { onToggleExposureControl(ExposureControl.ISO) }
                    )

                    val shutterLabel = if (uiState.manualShutterNs != null) formatShutter(uiState.manualShutterNs) else "S Auto"
                    TactilePillButton(
                        text = shutterLabel,
                        isActive = uiState.manualShutterNs != null || uiState.activeExposureControl == ExposureControl.SHUTTER,
                        enabled = enabled && uiState.supportsManualControl,
                        height = 28.dp,
                        fontSize = 11.sp,
                        onClick = { onToggleExposureControl(ExposureControl.SHUTTER) }
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "HDR",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        color = c.textPrimary
                    )
                    TactileSwitch(
                        checked = uiState.isHdrEnabled,
                        onCheckedChange = onHdrEnabledChange,
                        enabled = enabled
                    )
                }
            }

            // Expandable inline ISO / Shutter tactile stop row
            AnimatedVisibility(visible = uiState.activeExposureControl != ExposureControl.NONE) {
                val isIso = uiState.activeExposureControl == ExposureControl.ISO
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.surfaceInner)
                        .border(1.dp, c.surfaceBorder, RoundedCornerShape(12.dp))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TactilePillButton(
                        text = "Auto",
                        isActive = if (isIso) uiState.manualIso == null else uiState.manualShutterNs == null,
                        height = 26.dp,
                        fontSize = 11.sp,
                        contentPadding = PaddingValues(horizontal = 9.dp),
                        onClick = { if (isIso) onManualIsoChange(null) else onManualShutterChange(null) }
                    )
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (isIso) {
                            STANDARD_ISO_STOPS.filter { it in uiState.minIso..uiState.maxIso }.forEach { iso ->
                                TactilePillButton(
                                    text = "$iso",
                                    isActive = uiState.manualIso == iso,
                                    height = 26.dp,
                                    fontSize = 11.sp,
                                    contentPadding = PaddingValues(horizontal = 9.dp),
                                    onClick = { onManualIsoChange(iso) }
                                )
                            }
                        } else {
                            STANDARD_SHUTTER_NS.filter { it in uiState.minShutterNs..uiState.maxShutterNs }.forEach { ns ->
                                val safe50 = ns in FLICKER_SAFE_50HZ
                                TactilePillButton(
                                    text = if (safe50) "${formatShutter(ns)}•" else formatShutter(ns),
                                    isActive = uiState.manualShutterNs == ns,
                                    height = 26.dp,
                                    fontSize = 11.sp,
                                    contentPadding = PaddingValues(horizontal = 9.dp),
                                    onClick = { onManualShutterChange(ns) }
                                )
                            }
                        }
                    }
                }
            }

            // Expandable compact EV Step slider when HDR is ON
            AnimatedVisibility(visible = uiState.isHdrEnabled) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.surfaceInner)
                        .border(1.dp, c.surfaceBorder, RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("EV Step", style = MaterialTheme.typography.labelSmall, color = c.textSecondary)
                    Slider(
                        value = uiState.evStep,
                        onValueChange = { onEvStepChange((it * 2f).roundToInt() / 2f) },
                        valueRange = 0.5f..3.0f,
                        steps = 4,
                        enabled = enabled,
                        modifier = Modifier
                            .weight(1f)
                            .height(26.dp)
                            .padding(horizontal = 8.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = c.accent,
                            activeTrackColor = c.accent,
                            inactiveTrackColor = c.trackWell
                        )
                    )
                    Text(
                        text = String.format(Locale.US, "±%.1f EV", uiState.evStep),
                        style = tabular(MaterialTheme.typography.labelSmall),
                        color = c.textPrimary
                    )
                }
            }
        }
    }
}

@Composable
fun SplitSwatchCircle(palette: StackCamPalette, size: Dp, isActive: Boolean) {
    val c = LocalStackColors.current
    Canvas(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .then(
                if (isActive) Modifier.border(2.dp, c.accent, CircleShape)
                else Modifier.border(1.dp, c.surfaceBorder, CircleShape)
            )
    ) {
        drawArc(color = Color(palette.deepHex), startAngle = 90f, sweepAngle = 180f, useCenter = true)
        drawArc(color = Color(palette.lightHex), startAngle = -90f, sweepAngle = 180f, useCenter = true)
    }
}

@Composable
private fun SolidDialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center
        ) {
            content()
        }
    }
}

@Composable
private fun QuickThemeSheet(
    selected: StackCamPalette,
    onSelect: (StackCamPalette) -> Unit,
    onDismiss: () -> Unit
) {
    val c = LocalStackColors.current
    SolidDialog(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(c.surfaceCard)
                .border(1.dp, c.surfaceBorder, RoundedCornerShape(22.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "App Theme",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = c.textPrimary
            )
            StackCamPalette.entries.forEach { pal ->
                val isSel = pal == selected
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.surfaceInner)
                        .border(
                            width = if (isSel) 1.5.dp else 1.dp,
                            color = if (isSel) c.accent else c.surfaceBorder,
                            shape = RoundedCornerShape(14.dp)
                        )
                        .clickable { onSelect(pal) }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SplitSwatchCircle(palette = pal, size = 24.dp, isActive = isSel)
                    Text(
                        text = pal.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                        color = c.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsCalibrationDialog(
    uiState: StackUiState,
    onDismiss: () -> Unit,
    onSelectPalette: (StackCamPalette) -> Unit,
    onToggleGrid: (Boolean) -> Unit,
    onToggleHorizon: (Boolean) -> Unit,
    onToggleHistogram: (Boolean) -> Unit,
    onCaptureDarkFrame: () -> Unit,
    onToggleDarkFrameSubtraction: (Boolean) -> Unit
) {
    val c = LocalStackColors.current
    val ctx = LocalContext.current
    val info = uiState.calibrationInfo
    var crashSummary by remember { mutableStateOf(CrashLogger.getLatestCrashSummary(ctx)) }

    SolidDialog(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(c.surfaceCard)
                .border(1.dp, c.surfaceBorder, RoundedCornerShape(22.dp))
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column {
                Text(
                    "Settings & Calibration",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = c.textPrimary
                )
                if (uiState.sensorProfileBadge.isNotBlank()) {
                    Text(uiState.sensorProfileBadge, style = MaterialTheme.typography.labelSmall, color = c.accent)
                }
            }

            // 7-Theme Swatch Row
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.surfaceInner)
                    .border(1.dp, c.surfaceBorder, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("App Theme (follows System Day/Night)", style = MaterialTheme.typography.labelLarge, color = c.textPrimary)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    StackCamPalette.entries.forEach { pal ->
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { onSelectPalette(pal) }
                                .padding(2.dp)
                        ) {
                            SplitSwatchCircle(pal, size = 30.dp, isActive = pal == uiState.selectedPalette)
                        }
                    }
                }
                Text(uiState.selectedPalette.displayName, style = MaterialTheme.typography.labelSmall, color = c.textSecondary)
            }

            // Viewfinder HUD Toggles
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.surfaceInner)
                    .border(1.dp, c.surfaceBorder, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("Viewfinder HUD", style = MaterialTheme.typography.labelLarge, color = c.textPrimary)
                HudToggleRow("Rule-of-thirds grid", uiState.showGrid, onToggleGrid)
                HudToggleRow("Horizon level line", uiState.showHorizon, onToggleHorizon)
                HudToggleRow("Mini histogram", uiState.showHistogram, onToggleHistogram)
            }

            // Calibration & Dark Frame
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.surfaceInner)
                    .border(1.dp, c.surfaceBorder, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text("Calibration & Sensor", style = MaterialTheme.typography.labelLarge, color = c.textPrimary)
                CalibrationRow("Compute Profile", uiState.deviceTierLabel.ifBlank { "Standard" })
                CalibrationRow("Focus Cal", info.focusDistanceCalibration)
                CalibrationRow("IMU Stabilization", uiState.imuSensorStatus)
                CalibrationRow("Lens Shading", if (info.supportsLensShadingMap) "Supported" else "Unavailable")
                CalibrationRow(
                    "Black / White",
                    "${info.blackLevelPattern?.joinToString("/") ?: "—"} | ${info.whiteLevel ?: "—"}"
                )
                if (uiState.hasDarkFrame) {
                    HudToggleRow("Dark-frame subtract (HDR)", uiState.useDarkFrameSubtraction, onToggleDarkFrameSubtraction)
                }
                Spacer(modifier = Modifier.height(2.dp))
                TactilePillButton(
                    text = "Capture Dark Frame",
                    isActive = true,
                    height = 32.dp,
                    onClick = onCaptureDarkFrame
                )
            }

            // Camera IDs Diagnostics
            if (uiState.availableModules.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.surfaceInner)
                        .border(1.dp, c.surfaceBorder, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text("Camera IDs (${uiState.availableModules.size} rear)", style = MaterialTheme.typography.labelLarge, color = c.textPrimary)
                    uiState.availableModules.forEach { mod ->
                        val active = mod.selectionKey == uiState.selectedModuleId
                        val phys = if (mod.physicalId != null) "/p${mod.physicalId}" else ""
                        val defYuv = mod.defaultYuvMax?.let { "${it.width}×${it.height}" } ?: "-"
                        val defRaw = mod.defaultRawMax?.let { "${it.width}×${it.height}" } ?: "-"
                        Text(
                            text = "${if (active) "● " else ""}${mod.label} id=${mod.id}$phys " +
                                String.format(Locale.US, "%.1fmm(%.0f) d=%.1f", mod.focalLengthMm, mod.eqFocalLength35mm, mod.minFocusDistance) +
                                "\n   YUV:$defYuv RAW:$defRaw",
                            style = tabular(MaterialTheme.typography.labelSmall),
                            color = if (active) c.accent else c.textSecondary
                        )
                    }
                }
            }

            // Crash Logs Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.surfaceInner)
                    .border(1.dp, c.surfaceBorder, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("Crash Logs", style = MaterialTheme.typography.labelLarge, color = c.textPrimary)
                Text(
                    text = crashSummary ?: "No crashes recorded",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (crashSummary != null) c.danger else c.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (crashSummary != null) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = { CrashLogger.copyLatestToClipboard(ctx) }, modifier = Modifier.weight(1f)) {
                            Text("Copy Log", maxLines = 1, color = c.textPrimary)
                        }
                        TextButton(onClick = { CrashLogger.shareLatest(ctx) }, modifier = Modifier.weight(1f)) {
                            Text("Share Log", maxLines = 1, color = c.textPrimary)
                        }
                        TextButton(onClick = {
                            CrashLogger.clearLogs(ctx)
                            crashSummary = null
                        }) {
                            Text("Clear", color = c.danger)
                        }
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TactilePillButton(
                    text = "Close",
                    isActive = false,
                    height = 32.dp,
                    onClick = onDismiss
                )
            }
        }
    }
}

@Composable
private fun HudToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = LocalStackColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = c.textPrimary)
        TactileSwitch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun CalibrationRow(label: String, value: String) {
    val c = LocalStackColors.current
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
        Text(value, style = tabular(MaterialTheme.typography.bodySmall), fontWeight = FontWeight.Medium, color = c.textPrimary)
    }
}
