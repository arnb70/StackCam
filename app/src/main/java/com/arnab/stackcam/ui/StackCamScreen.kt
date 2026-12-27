package com.arnab.stackcam.ui

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.util.Size
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.NoPhotography
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.platform.LocalView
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
import androidx.compose.ui.window.DialogWindowProvider
import com.arnab.stackcam.BuildConfig
import com.arnab.stackcam.ExposureControl
import com.arnab.stackcam.ProcessingState
import com.arnab.stackcam.RangePickerStep
import com.arnab.stackcam.StackUiState
import com.arnab.stackcam.camera.CameraModule
import com.arnab.stackcam.ui.theme.LocalStackColors
import com.arnab.stackcam.ui.theme.StackCamPalette
import com.arnab.stackcam.ui.theme.applyOriginOsWindowBlur
import com.arnab.stackcam.ui.theme.liquidGlass
import com.arnab.stackcam.util.CrashLogger
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.haze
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
    return if (cm >= 100) String.format(Locale.US, "%.2fm", cm / 100f) else "${cm}cm"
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
    val hazeState = remember { HazeState() }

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
        GlassDialog(onDismiss = onDismissLowStorageWarning) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlass(RoundedCornerShape(28.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Low Storage for RAW Burst", style = MaterialTheme.typography.titleMedium, color = c.textPrimary)
                Text(warningMsg, style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismissLowStorageWarning) {
                        Text("Cancel", color = c.textSecondary)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onConfirmLowStorageCapture,
                        colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.onAccent),
                        shape = RoundedCornerShape(50)
                    ) {
                        Text("Shoot Anyway", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.obsidianBg)
    ) {
        // FULL-BLEED CAMERA PREVIEW LAYER (wrapped in Haze source)
        if (hasCameraPermission) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .haze(state = hazeState)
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

            // HUD Overlay Canvas (grid, focus peaking, IMU horizon, tap-to-focus reticle)
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures { offset ->
                            if (size.width > 0 && size.height > 0) {
                                focusTapOffset = offset
                                lastTapNorm = Offset(
                                    (offset.x / size.width).coerceIn(0f, 1f),
                                    (offset.y / size.height).coerceIn(0f, 1f)
                                )
                                onTapToFocus(lastTapNorm.x, lastTapNorm.y)
                            }
                        }
                    }
            ) {
                if (uiState.showGrid) {
                    val gridColor = c.light.copy(alpha = 0.12f)
                    val thirdW = size.width / 3f
                    val thirdH = size.height / 3f
                    drawLine(gridColor, Offset(thirdW, 0f), Offset(thirdW, size.height), strokeWidth = 1f)
                    drawLine(gridColor, Offset(thirdW * 2f, 0f), Offset(thirdW * 2f, size.height), strokeWidth = 1f)
                    drawLine(gridColor, Offset(0f, thirdH), Offset(size.width, thirdH), strokeWidth = 1f)
                    drawLine(gridColor, Offset(0f, thirdH * 2f), Offset(size.width, thirdH * 2f), strokeWidth = 1f)
                }

                // Live Focus Peaking Overlay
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

                // IMU Horizon Level Line (snaps bright within ±1°)
                if (uiState.showHorizon) {
                    val isLevel = abs(rollDegrees) <= 1.0f
                    val lineColor = if (isLevel) c.accent else c.light.copy(alpha = 0.45f)
                    val halfSpan = 56.dp.toPx()
                    val center = Offset(size.width / 2f, size.height / 2f)
                    rotate(degrees = -rollDegrees, pivot = center) {
                        drawLine(lineColor, Offset(center.x - halfSpan, center.y), Offset(center.x - 16.dp.toPx(), center.y), strokeWidth = if (isLevel) 2.5.dp.toPx() else 1.3.dp.toPx(), cap = StrokeCap.Round)
                        drawLine(lineColor, Offset(center.x + 16.dp.toPx(), center.y), Offset(center.x + halfSpan, center.y), strokeWidth = if (isLevel) 2.5.dp.toPx() else 1.3.dp.toPx(), cap = StrokeCap.Round)
                    }
                }

                // Minimal L-shaped tap-to-focus reticle
                focusTapOffset?.let { pt ->
                    val r = 28.dp.toPx()
                    val len = 10.dp.toPx()
                    val stroke = 2.dp.toPx()
                    val col = c.accent
                    // Top-left
                    drawLine(col, Offset(pt.x - r, pt.y - r), Offset(pt.x - r + len, pt.y - r), stroke, StrokeCap.Round)
                    drawLine(col, Offset(pt.x - r, pt.y - r), Offset(pt.x - r, pt.y - r + len), stroke, StrokeCap.Round)
                    // Top-right
                    drawLine(col, Offset(pt.x + r, pt.y - r), Offset(pt.x + r - len, pt.y - r), stroke, StrokeCap.Round)
                    drawLine(col, Offset(pt.x + r, pt.y - r), Offset(pt.x + r, pt.y - r + len), stroke, StrokeCap.Round)
                    // Bottom-left
                    drawLine(col, Offset(pt.x - r, pt.y + r), Offset(pt.x - r + len, pt.y + r), stroke, StrokeCap.Round)
                    drawLine(col, Offset(pt.x - r, pt.y + r), Offset(pt.x - r, pt.y + r - len), stroke, StrokeCap.Round)
                    // Bottom-right
                    drawLine(col, Offset(pt.x + r, pt.y + r), Offset(pt.x + r - len, pt.y + r), stroke, StrokeCap.Round)
                    drawLine(col, Offset(pt.x + r, pt.y + r), Offset(pt.x + r, pt.y + r - len), stroke, StrokeCap.Round)
                }
            }

            // Frosted focus distance pill under reticle
            focusTapOffset?.let { pt ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                ) {
                    val estDiopter = if (uiState.rangePickerStep == RangePickerStep.PICK_FAR) uiState.farDiopter else uiState.nearDiopter
                    Surface(
                        color = Color.Transparent,
                        shape = RoundedCornerShape(50),
                        modifier = Modifier
                            .offset { IntOffset((pt.x - 44.dp.toPx()).toInt().coerceAtLeast(16), (pt.y + 34.dp.toPx()).toInt()) }
                            .liquidGlass(RoundedCornerShape(50), isInnerLayer = true, hazeState = hazeState)
                    ) {
                        Text(
                            text = String.format(Locale.US, "%.1f D • %s", estDiopter, formatDistance(estDiopter)),
                            style = tabular(MaterialTheme.typography.labelSmall),
                            color = c.textPrimary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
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

            // 2.5x Focus-Check Magnifier Loupe in top-right while dragging Near/Far sliders
            AnimatedVisibility(
                visible = isDraggingFocusSlider && !uiState.isBusy && loupeBitmap != null,
                enter = fadeIn(tween(100)),
                exit = fadeOut(tween(400)),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 104.dp, end = 16.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(116.dp)
                        .clip(CircleShape)
                        .border(2.dp, c.accent, CircleShape)
                        .background(c.obsidianBg),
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
                        drawLine(c.accent.copy(alpha = 0.8f), Offset(center.x - 10.dp.toPx(), center.y), Offset(center.x + 10.dp.toPx(), center.y), 1.5f)
                        drawLine(c.accent.copy(alpha = 0.8f), Offset(center.x, center.y - 10.dp.toPx()), Offset(center.x, center.y + 10.dp.toPx()), 1.5f)
                    }
                    Surface(
                        color = Color.Transparent,
                        shape = RoundedCornerShape(50),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 6.dp)
                            .liquidGlass(RoundedCornerShape(50), isInnerLayer = true)
                    ) {
                        Text(
                            text = "2.5x",
                            style = tabular(MaterialTheme.typography.labelSmall),
                            color = c.textPrimary,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                        )
                    }
                }
            }
        } else {
            // Permission prompt on frosted surface
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(32.dp)
                    .liquidGlass(RoundedCornerShape(28.dp))
                    .padding(24.dp)
            ) {
                Icon(Icons.Rounded.NoPhotography, contentDescription = null, tint = c.accent, modifier = Modifier.size(44.dp))
                Spacer(modifier = Modifier.height(10.dp))
                Text("Camera Permission Needed", style = MaterialTheme.typography.titleMedium, color = c.textPrimary)
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    "Grant access so StackCam can capture focus & HDR stacks.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.textSecondary,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = onRequestCameraPermission,
                    colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.onAccent),
                    shape = RoundedCornerShape(50)
                ) {
                    Text("Grant Camera Permission", fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // FLOATING TOP BAR + TELEMETRY/HISTOGRAM SUB-ROW
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlass(RoundedCornerShape(50), hazeState = hazeState)
                    .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "StackCam ${BuildConfig.VERSION_NAME}",
                    style = tabular(MaterialTheme.typography.titleSmall),
                    fontWeight = FontWeight.Bold,
                    color = c.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    GlassToggleChip("Peak", uiState.isFocusPeakingEnabled, !uiState.isBusy, hazeState, onToggleFocusPeaking)
                    GlassToggleChip("AI", uiState.isAiMergeEnabled, !uiState.isBusy, hazeState, onToggleAiMerge)
                    GlassToggleChip(
                        "RAW",
                        uiState.isRawEnabled,
                        uiState.supportsRaw && !uiState.isBusy,
                        hazeState,
                        onToggleRaw
                    )
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .liquidGlass(CircleShape, isInnerLayer = true, hazeState = hazeState)
                            .clickable(enabled = !uiState.isBusy) { onOpenCalibrationDialog() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Menu,
                            contentDescription = "Settings & themes",
                            tint = c.textPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            // Telemetry + Mini Histogram Sub-Row
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val activeExp = uiState.manualShutterNs ?: uiState.liveShutterNs
                val activeIso = uiState.manualIso ?: uiState.liveIso
                val isManualExp = uiState.manualIso != null || uiState.manualShutterNs != null
                Row(
                    modifier = Modifier
                        .liquidGlass(RoundedCornerShape(50), isInnerLayer = true, hazeState = hazeState)
                        .padding(horizontal = 12.dp, vertical = 5.dp),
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
                        color = c.textPrimary
                    )
                }

                if (uiState.showHistogram) {
                    MiniHistogramPill(
                        bins = histogramBins,
                        hazeState = hazeState
                    )
                }
            }
        }

        // FLOATING BOTTOM AREA: Lens Switcher -> Collapsible Pro Drawer -> Shutter Row
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Range picker pill or processing overlay pill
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
                        .liquidGlass(RoundedCornerShape(50), isInnerLayer = false, hazeState = hazeState)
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
                        color = c.textPrimary
                    )
                }
            }

            // Floating Animated Lens Switcher Pill
            if (uiState.availableModules.size > 1 && !uiState.isBusy) {
                AnimatedLensSwitcher(
                    modules = uiState.availableModules,
                    selectedKey = uiState.selectedModuleId,
                    hazeState = hazeState,
                    onSelect = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectCameraModule(it)
                    }
                )
            }

            // Collapsible Layered Liquid-Glass Pro Control Drawer
            CollapsibleProDrawer(
                uiState = uiState,
                hazeState = hazeState,
                onCollapsedChange = onDrawerCollapsedChange,
                onToggleRangePicker = onToggleRangePicker,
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

            // Bottom Shutter Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Left: Squircle gallery thumbnail
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .liquidGlass(RoundedCornerShape(14.dp), hazeState = hazeState)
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
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp))
                        )
                    } else {
                        Icon(Icons.Rounded.PhotoLibrary, contentDescription = "Gallery", tint = c.textSecondary, modifier = Modifier.size(22.dp))
                    }
                }

                // Center: Luminous accent shutter button with segmented progress arc ring
                SegmentedShutterButton(
                    enabled = hasCameraPermission && !uiState.isBusy,
                    processingState = uiState.processingState,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        shutterBlink = true
                        onShutterPressed()
                    }
                )

                // Right: Quick Theme circular split-swatch button
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .liquidGlass(CircleShape, hazeState = hazeState)
                        .clickable { showQuickThemeSheet = true },
                    contentAlignment = Alignment.Center
                ) {
                    SplitSwatchCircle(palette = uiState.selectedPalette, size = 28.dp, isActive = true)
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 98.dp)
        )
    }
}

@Composable
private fun GlassToggleChip(
    label: String,
    active: Boolean,
    enabled: Boolean,
    hazeState: HazeState,
    onClick: () -> Unit
) {
    val c = LocalStackColors.current
    Box(
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.38f)
            .then(
                if (active) {
                    Modifier.clip(RoundedCornerShape(50)).background(c.accent)
                } else {
                    Modifier.liquidGlass(RoundedCornerShape(50), isInnerLayer = true, hazeState = hazeState)
                }
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = if (active) c.onAccent else c.textPrimary,
            maxLines = 1
        )
    }
}

@Composable
private fun MiniHistogramPill(bins: FloatArray, hazeState: HazeState) {
    val c = LocalStackColors.current
    Box(
        modifier = Modifier
            .width(68.dp)
            .height(24.dp)
            .liquidGlass(RoundedCornerShape(50), isInnerLayer = true, hazeState = hazeState)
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
            drawPath(path, color = c.light.copy(alpha = 0.28f))
            drawPath(path, color = c.accent, style = Stroke(width = 1.2.dp.toPx()))
        }
    }
}

@Composable
private fun AnimatedLensSwitcher(
    modules: List<CameraModule>,
    selectedKey: String?,
    hazeState: HazeState,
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
            .liquidGlass(RoundedCornerShape(50), hazeState = hazeState)
            .padding(4.dp)
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .width(pillWidth)
                .height(28.dp)
                .clip(RoundedCornerShape(50))
                .background(c.accent)
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            modules.forEach { mod ->
                val isSel = mod.selectionKey == selectedKey
                Box(
                    modifier = Modifier
                        .width(pillWidth)
                        .height(28.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable { if (!isSel) onSelect(mod) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = mod.label,
                        style = tabular(MaterialTheme.typography.labelSmall),
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                        color = if (isSel) c.onAccent else c.textPrimary
                    )
                }
            }
        }
    }
}

@Composable
private fun CollapsibleProDrawer(
    uiState: StackUiState,
    hazeState: HazeState,
    onCollapsedChange: (Boolean) -> Unit,
    onToggleRangePicker: () -> Unit,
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
    val haptic = LocalHapticFeedback.current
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
            .liquidGlass(RoundedCornerShape(28.dp), hazeState = hazeState)
            .pointerInput(uiState.isDrawerCollapsed) {
                detectVerticalDragGestures { _, dragAmount ->
                    if (dragAmount > 16f && !uiState.isDrawerCollapsed) onCollapsedChange(true)
                    if (dragAmount < -16f && uiState.isDrawerCollapsed) onCollapsedChange(false)
                }
            }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        // Drag handle
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onCollapsedChange(!uiState.isDrawerCollapsed) }
                .padding(vertical = 2.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(38.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(c.light.copy(alpha = 0.42f))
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
                    .padding(bottom = 4.dp)
            )
            return@Column
        }

        // Header row: Focus Range + solid accent Pick Range pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (uiState.isFixedFocusLens) "Fixed Focus (HDR Only)" else "Focus Range",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (uiState.isFixedFocusLens) c.accent else c.textPrimary
            )
            val pickActive = uiState.rangePickerStep != RangePickerStep.OFF
            Box(
                modifier = Modifier
                    .alpha(if (uiState.isFixedFocusLens) 0.4f else 1f)
                    .clip(RoundedCornerShape(50))
                    .background(if (pickActive) c.danger else c.accent)
                    .clickable(enabled = enabled && !uiState.isFixedFocusLens) { onToggleRangePicker() }
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (pickActive) "Cancel Pick" else "Pick Range",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (pickActive) Color.White else c.onAccent
                )
            }
        }

        // Inner Card 1: Dual-Thumb Focus Range Bar
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(RoundedCornerShape(16.dp), isInnerLayer = true)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = String.format(Locale.US, "%.1f D (%s)", uiState.nearDiopter, formatDistance(uiState.nearDiopter)),
                    style = tabular(MaterialTheme.typography.labelSmall),
                    color = c.textPrimary,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = String.format(Locale.US, "%.1f D (%s)", uiState.farDiopter, formatDistance(uiState.farDiopter)),
                    style = tabular(MaterialTheme.typography.labelSmall),
                    color = c.textSecondary
                )
            }
            val lo = min(uiState.farDiopter, uiState.nearDiopter).coerceIn(0f, maxDiopter)
            val hi = max(uiState.farDiopter, uiState.nearDiopter).coerceIn(0f, maxDiopter)
            Box(modifier = Modifier.fillMaxWidth().height(30.dp), contentAlignment = Alignment.Center) {
                // Fine engraved vernier ticks
                Canvas(modifier = Modifier.fillMaxWidth().height(10.dp)) {
                    val ticks = 24
                    for (i in 0..ticks) {
                        val x = size.width * (i.toFloat() / ticks)
                        val h = if (i % 6 == 0) size.height else size.height * 0.45f
                        drawLine(c.light.copy(alpha = 0.25f), Offset(x, size.height - h), Offset(x, size.height), 1f)
                    }
                }
                RangeSlider(
                    value = lo..hi,
                    onValueChange = { range ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onFocusDragStateChange(true)
                        onFarDiopterChange(range.start)
                        onNearDiopterChange(range.endInclusive)
                    },
                    onValueChangeFinished = { onFocusDragStateChange(false) },
                    valueRange = 0f..maxDiopter,
                    enabled = enabled && !uiState.isFixedFocusLens,
                    colors = SliderDefaults.colors(
                        thumbColor = c.accent,
                        activeTrackColor = c.accent,
                        inactiveTrackColor = c.light.copy(alpha = 0.16f)
                    )
                )
            }
        }

        // Inner Card 2: Frames Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(RoundedCornerShape(16.dp), isInnerLayer = true)
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Frames", style = MaterialTheme.typography.labelMedium, color = c.textPrimary)
            Spacer(modifier = Modifier.width(6.dp))
            val autoN = uiState.recommendedFocusFrameCount
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (uiState.focusFrameCount == autoN) c.accent else c.glassInnerFill)
                    .clickable(enabled = enabled && !uiState.isFixedFocusLens) { onFocusFrameCountChange(autoN) }
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = "Auto ($autoN)",
                    style = tabular(MaterialTheme.typography.labelSmall),
                    fontWeight = FontWeight.SemiBold,
                    color = if (uiState.focusFrameCount == autoN) c.onAccent else c.textSecondary
                )
            }
            Slider(
                value = uiState.focusFrameCount.toFloat(),
                onValueChange = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onFocusFrameCountChange(it.roundToInt())
                },
                valueRange = 3f..15f,
                steps = 11,
                enabled = enabled,
                modifier = Modifier.weight(1f).height(28.dp).padding(horizontal = 6.dp),
                colors = SliderDefaults.colors(
                    thumbColor = c.accent,
                    activeTrackColor = c.accent,
                    inactiveTrackColor = c.light.copy(alpha = 0.18f),
                    activeTickColor = c.onAccent,
                    inactiveTickColor = c.light.copy(alpha = 0.3f)
                )
            )
            Text(
                text = "${uiState.focusFrameCount}",
                style = tabular(MaterialTheme.typography.labelMedium),
                fontWeight = FontWeight.Bold,
                color = c.textPrimary,
                modifier = Modifier.width(24.dp),
                textAlign = TextAlign.End
            )
        }

        // Inner Card 3: Exposure (ISO / Shutter) & HDR + Inline Vernier Scrubber
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(RoundedCornerShape(16.dp), isInnerLayer = true)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    val isoManual = uiState.manualIso != null
                    val isoLabel = if (isoManual) "ISO ${uiState.manualIso}" else "ISO A"
                    ExposurePill(
                        label = isoLabel,
                        highlighted = isoManual || uiState.activeExposureControl == ExposureControl.ISO,
                        enabled = enabled && uiState.supportsManualControl
                    ) { onToggleExposureControl(ExposureControl.ISO) }

                    val shutterManual = uiState.manualShutterNs != null
                    val shutterLabel = if (shutterManual) formatShutter(uiState.manualShutterNs!!) else "S Auto"
                    ExposurePill(
                        label = shutterLabel,
                        highlighted = shutterManual || uiState.activeExposureControl == ExposureControl.SHUTTER,
                        enabled = enabled && uiState.supportsManualControl
                    ) { onToggleExposureControl(ExposureControl.SHUTTER) }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("HDR", style = MaterialTheme.typography.labelMedium, color = c.textPrimary)
                    Switch(
                        checked = uiState.isHdrEnabled,
                        onCheckedChange = onHdrEnabledChange,
                        enabled = enabled,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = c.onAccent,
                            checkedTrackColor = c.accent,
                            uncheckedThumbColor = c.light,
                            uncheckedTrackColor = c.glassInnerFill
                        )
                    )
                }
            }

            AnimatedVisibility(visible = uiState.activeExposureControl != ExposureControl.NONE) {
                val isIso = uiState.activeExposureControl == ExposureControl.ISO
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(c.glassInnerFill)
                            .clickable {
                                if (isIso) onManualIsoChange(null) else onManualShutterChange(null)
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text("Auto", style = MaterialTheme.typography.labelSmall, color = c.textPrimary, fontWeight = FontWeight.SemiBold)
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (isIso) {
                            STANDARD_ISO_STOPS.filter { it in uiState.minIso..uiState.maxIso }.forEach { iso ->
                                val sel = uiState.manualIso == iso
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (sel) c.accent else c.glassInnerFill)
                                        .clickable {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onManualIsoChange(iso)
                                        }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = "$iso",
                                        style = tabular(MaterialTheme.typography.labelSmall),
                                        color = if (sel) c.onAccent else c.textPrimary,
                                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal
                                    )
                                }
                            }
                        } else {
                            STANDARD_SHUTTER_NS.filter { it in uiState.minShutterNs..uiState.maxShutterNs }.forEach { ns ->
                                val sel = uiState.manualShutterNs == ns
                                val safe50 = ns in FLICKER_SAFE_50HZ
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (sel) c.accent else c.glassInnerFill)
                                        .border(
                                            width = if (safe50 && !sel) 1.dp else 0.dp,
                                            color = if (safe50 && !sel) c.accent.copy(alpha = 0.55f) else Color.Transparent,
                                            shape = RoundedCornerShape(8.dp)
                                        )
                                        .clickable {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onManualShutterChange(ns)
                                        }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = formatShutter(ns),
                                        style = tabular(MaterialTheme.typography.labelSmall),
                                        color = if (sel) c.onAccent else c.textPrimary,
                                        fontWeight = if (sel || safe50) FontWeight.Bold else FontWeight.Normal
                                    )
                                }
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(visible = uiState.isHdrEnabled) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("EV Step", style = MaterialTheme.typography.labelSmall, color = c.textSecondary)
                    Slider(
                        value = uiState.evStep,
                        onValueChange = { onEvStepChange((it * 2f).roundToInt() / 2f) },
                        valueRange = 0.5f..3.0f,
                        steps = 4,
                        enabled = enabled,
                        modifier = Modifier.weight(1f).height(26.dp).padding(horizontal = 8.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = c.accent,
                            activeTrackColor = c.accent,
                            inactiveTrackColor = c.light.copy(alpha = 0.16f)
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
private fun ExposurePill(
    label: String,
    highlighted: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val c = LocalStackColors.current
    Box(
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.4f)
            .clip(RoundedCornerShape(50))
            .background(if (highlighted) c.accent else c.glassInnerFill)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            style = tabular(MaterialTheme.typography.labelSmall),
            fontWeight = FontWeight.Bold,
            color = if (highlighted) c.onAccent else c.textPrimary
        )
    }
}

@Composable
private fun SegmentedShutterButton(
    enabled: Boolean,
    processingState: ProcessingState,
    onClick: () -> Unit
) {
    val c = LocalStackColors.current
    val infinite = rememberInfiniteTransition(label = "mergePulse")
    val pulseAlpha by infinite.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(700)),
        label = "pulseAlpha"
    )

    Box(
        modifier = Modifier
            .size(78.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stroke = 3.5.dp.toPx()
            when (processingState) {
                is ProcessingState.Capturing -> {
                    val total = max(1, processingState.total)
                    val sweep = 360f / total
                    for (i in 0 until total) {
                        val filled = i < processingState.current
                        drawArc(
                            color = if (filled) c.accent else c.light.copy(alpha = 0.22f),
                            startAngle = -90f + i * sweep + 2f,
                            sweepAngle = (sweep - 4f).coerceAtLeast(1f),
                            useCenter = false,
                            style = Stroke(width = stroke, cap = StrokeCap.Round)
                        )
                    }
                }
                is ProcessingState.Merging -> {
                    drawCircle(
                        color = c.accent.copy(alpha = pulseAlpha),
                        style = Stroke(width = stroke)
                    )
                }
                else -> {
                    drawCircle(
                        color = c.light.copy(alpha = 0.65f),
                        style = Stroke(width = 2.5.dp.toPx())
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .size(62.dp)
                .clip(CircleShape)
                .background(if (enabled) c.accent else c.glassInnerFill)
        )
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
                else Modifier.border(1.dp, c.light.copy(alpha = 0.25f), CircleShape)
            )
    ) {
        drawArc(color = Color(palette.deepHex), startAngle = 90f, sweepAngle = 180f, useCenter = true)
        drawArc(color = Color(palette.lightHex), startAngle = -90f, sweepAngle = 180f, useCenter = true)
    }
}

@Composable
private fun GlassDialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        LaunchedEffect(window) {
            applyOriginOsWindowBlur(window)
        }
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
    GlassDialog(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(RoundedCornerShape(28.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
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
                        .liquidGlass(RoundedCornerShape(14.dp), isInnerLayer = true)
                        .border(
                            width = if (isSel) 1.5.dp else 0.dp,
                            color = if (isSel) c.accent else Color.Transparent,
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

    GlassDialog(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(RoundedCornerShape(28.dp))
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column {
                Text("Settings & Calibration", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = c.textPrimary)
                if (uiState.sensorProfileBadge.isNotBlank()) {
                    Text(uiState.sensorProfileBadge, style = MaterialTheme.typography.labelSmall, color = c.accent)
                }
            }

            // 7-Theme Swatch Row
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlass(RoundedCornerShape(16.dp), isInnerLayer = true)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("App Theme", style = MaterialTheme.typography.labelLarge, color = c.textPrimary)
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
                    .liquidGlass(RoundedCornerShape(16.dp), isInnerLayer = true)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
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
                    .liquidGlass(RoundedCornerShape(16.dp), isInnerLayer = true)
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
                Button(
                    onClick = onCaptureDarkFrame,
                    colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.onAccent),
                    shape = RoundedCornerShape(50),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.padding(top = 4.dp)
                ) {
                    Text("Capture Dark Frame", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            // Camera IDs Diagnostics
            if (uiState.availableModules.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidGlass(RoundedCornerShape(16.dp), isInnerLayer = true)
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
                    .liquidGlass(RoundedCornerShape(16.dp), isInnerLayer = true)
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
                TextButton(onClick = onDismiss) {
                    Text("Close", color = c.accent, fontWeight = FontWeight.Bold)
                }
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
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = c.onAccent,
                checkedTrackColor = c.accent,
                uncheckedThumbColor = c.light,
                uncheckedTrackColor = c.glassInnerFill
            )
        )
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
