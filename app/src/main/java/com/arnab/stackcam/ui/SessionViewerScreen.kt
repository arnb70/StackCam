package com.arnab.stackcam.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.arnab.stackcam.ProcessingState
import com.arnab.stackcam.ai.AutoSubjectResult
import com.arnab.stackcam.ai.RefocusAutoSubject
import com.arnab.stackcam.storage.RawStorageManager
import com.arnab.stackcam.storage.SessionRecord
import com.arnab.stackcam.storage.SessionStore
import com.arnab.stackcam.ui.theme.LocalStackColors
import com.arnab.stackcam.ui.theme.TactileCircleButton
import com.arnab.stackcam.ui.theme.TactilePillButton
import com.arnab.stackcam.util.DeviceTier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val STRIP_THUMB_EDGE = 200
private const val REFOCUS_PREVIEW_MAX_EDGE = 1600
private const val FOCUS_MAP_WIDTH = 240

private enum class ViewerMode(val label: String) {
    ALL_IN_FOCUS("All-in-Focus"),
    REFOCUS("Refocus"),
    COMPARE("Compare")
}

private fun formatReadableDate(timestamp: String): String {
    return runCatching {
        val inFmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        val outFmt = SimpleDateFormat("MMM d • HH:mm", Locale.US)
        val d = inFmt.parse(timestamp)
        if (d != null) outFmt.format(d) else timestamp
    }.getOrDefault(timestamp)
}

private fun diopterToDistLabel(diopter: Float): String {
    if (diopter < 0.1f) return "∞"
    val cm = (100f / diopter).roundToInt()
    return if (cm >= 100) String.format(Locale.US, "%.1f m", cm / 100f) else "$cm cm"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionViewerScreen(
    sessions: List<SessionRecord>,
    selectedIndex: Int,
    totalSessionsSizeBytes: Long,
    peakingSensitivity: Int = 1,
    processingState: ProcessingState,
    deviceTier: DeviceTier,
    onSelectSession: (Int) -> Unit,
    onBack: () -> Unit,
    onDeleteSession: (SessionRecord) -> Unit,
    onToggleStar: (SessionRecord) -> Unit = {},
    onCompactKeepMergedRaw: (SessionRecord) -> Unit = {},
    onCompactToJpgOnly: (SessionRecord) -> Unit = {},
    onExportMergedCopy: (SessionRecord) -> Unit,
    onExportRefocusedCopy: (SessionRecord, Float) -> Unit,
    onExportSelectedRangeJpg: (SessionRecord, Int, Int) -> Unit = { r, s, _ -> onExportRefocusedCopy(r, s.toFloat()) },
    onExportMergedHeic: (SessionRecord) -> Unit = onExportMergedCopy,
    onExportSelectedRangeHeic: (SessionRecord, Int, Int) -> Unit = onExportSelectedRangeJpg,
    onExportSelectedRangeDng: (SessionRecord, Int, Int, Boolean) -> Unit = { _, _, _, _ -> },
    onExportFocusRackMp4: (SessionRecord, Int, Int) -> Unit = { _, _, _ -> },
    onOpenSystemGallery: (Uri?) -> Unit,
    onTransientConsumed: () -> Unit
) {
    val c = LocalStackColors.current
    val haptics = LocalStackHaptics.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val activeRecord = sessions.getOrNull(selectedIndex.coerceIn(0, max(0, sessions.lastIndex)))
    val previewMaxEdge = min(deviceTier.viewerPreviewMaxEdge, REFOCUS_PREVIEW_MAX_EDGE)

    var viewerMode by remember(activeRecord?.sessionDir?.name) { mutableStateOf(ViewerMode.ALL_IN_FOCUS) }
    var targetPlanePos by remember(activeRecord?.sessionDir?.name) { mutableFloatStateOf(0f) }
    var startIdx by remember(activeRecord?.sessionDir?.name) { mutableIntStateOf(0) }
    var endIdx by remember(activeRecord?.sessionDir?.name) { mutableIntStateOf(0) }
    var splitRatio by remember(activeRecord?.sessionDir?.name) { mutableFloatStateOf(0.5f) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showInfoSheet by remember { mutableStateOf(false) }
    var showStorageSheet by remember { mutableStateOf(false) }
    var showExportSheet by remember { mutableStateOf(false) }
    var isPeakingEnabled by remember { mutableStateOf(false) }
    var peakingOverlay by remember { mutableStateOf<ImageBitmap?>(null) }
    var selectiveStackBitmap by remember(activeRecord?.sessionDir?.name) { mutableStateOf<ImageBitmap?>(null) }
    var isAutoSubjectActive by remember(activeRecord?.sessionDir?.name) { mutableStateOf(false) }
    var autoSubjectStatus by remember(activeRecord?.sessionDir?.name) { mutableStateOf<String?>(null) }
    var autoSubjectBox by remember(activeRecord?.sessionDir?.name) { mutableStateOf<android.graphics.RectF?>(null) }

    var mergedBitmap by remember(activeRecord?.sessionDir?.name) { mutableStateOf<Bitmap?>(null) }
    var previewRawBitmaps by remember(activeRecord?.sessionDir?.name) { mutableStateOf<List<Bitmap>>(emptyList()) }
    var previewBitmaps by remember(activeRecord?.sessionDir?.name) { mutableStateOf<List<ImageBitmap>>(emptyList()) }
    var sharpnessMaps by remember(activeRecord?.sessionDir?.name) { mutableStateOf<List<FloatArray>>(emptyList()) }
    var focusIndexMap by remember(activeRecord?.sessionDir?.name) { mutableStateOf<ByteArray?>(null) }
    var focusMapW by remember(activeRecord?.sessionDir?.name) { mutableIntStateOf(0) }
    var focusMapH by remember(activeRecord?.sessionDir?.name) { mutableIntStateOf(0) }
    val stripThumbs = remember { mutableStateMapOf<String, Bitmap>() }

    var zoomScale by remember(activeRecord?.sessionDir?.name) { mutableFloatStateOf(1f) }
    var panOffset by remember(activeRecord?.sessionDir?.name) { mutableStateOf(Offset.Zero) }
    var tapReticle by remember(activeRecord?.sessionDir?.name) { mutableStateOf<Offset?>(null) }
    var tappedDiopter by remember(activeRecord?.sessionDir?.name) { mutableFloatStateOf(0f) }

    val animatedPlanePos by animateFloatAsState(
        targetValue = targetPlanePos,
        animationSpec = tween(durationMillis = 220),
        label = "planePos"
    )

    val canRefocus = activeRecord != null &&
        activeRecord.metadata.frameCount >= 2 &&
        activeRecord.planeFile(0).exists()

    LaunchedEffect(processingState) {
        when (processingState) {
            is ProcessingState.Info -> {
                haptics.confirmSuccess()
                snackbarHostState.showSnackbar(processingState.message)
                onTransientConsumed()
            }
            is ProcessingState.Error -> {
                haptics.destructiveReject()
                snackbarHostState.showSnackbar(processingState.message)
                onTransientConsumed()
            }
            else -> Unit
        }
    }

    LaunchedEffect(tapReticle) {
        if (tapReticle != null) {
            delay(1_100)
            tapReticle = null
        }
    }

    LaunchedEffect(autoSubjectBox) {
        if (autoSubjectBox != null) {
            delay(1_200)
            autoSubjectBox = null
        }
    }

    LaunchedEffect(activeRecord?.sessionDir?.absolutePath, previewMaxEdge) {
        val rec = activeRecord ?: return@LaunchedEffect
        val loadedMerged = withContext(Dispatchers.IO) {
            SessionStore.decodeMergedBitmap(rec.mergedFile, rec.metadata.rotationDegrees, previewMaxEdge)
        }
        mergedBitmap = loadedMerged
        if (rec.metadata.frameCount > 0) {
            val mid = rec.metadata.frameCount / 2
            targetPlanePos = mid.toFloat()
            startIdx = mid
            endIdx = mid
        }

        // 1. Pre-cache ALL aligned preview frames as screen-resolution ImageBitmaps (max 1600px) in parallel
        if (rec.metadata.frameCount >= 2 && rec.planeFile(0).exists()) {
            val semaphore = Semaphore(deviceTier.workerThreads.coerceAtLeast(2))
            val decoded = withContext(Dispatchers.IO) {
                coroutineScope {
                    (0 until rec.metadata.frameCount).map { idx ->
                        async {
                            semaphore.withPermit {
                                SessionStore.decodeOrientedBitmap(
                                    rec.planeFile(idx),
                                    rec.metadata.rotationDegrees,
                                    previewMaxEdge
                                )
                            }
                        }
                    }.awaitAll()
                }
            }
            val validRaw = decoded.filterNotNull()
            previewRawBitmaps = validRaw
            previewBitmaps = validRaw.map { it.asImageBitmap() }

            // 2. Precompute compact O(1) ByteArray focus-index lookup map (240 x proportional H) + sharpness maps
            val mapResult = withContext(Dispatchers.Default) {
                if (rec.focusMapFile.exists()) {
                    val fmap = BitmapFactory.decodeFile(rec.focusMapFile.absolutePath)
                    if (fmap != null && fmap.width > 0 && fmap.height > 0) {
                        val res = sampleFocusMapToByteArray(
                            fmap = fmap,
                            rotationDegrees = rec.metadata.rotationDegrees,
                            frameCount = validRaw.size,
                            targetW = FOCUS_MAP_WIDTH
                        )
                        fmap.recycle()
                        res
                    } else {
                        computeFocusIndexMap(validRaw, FOCUS_MAP_WIDTH)
                    }
                } else {
                    computeFocusIndexMap(validRaw, FOCUS_MAP_WIDTH)
                }
            }
            if (mapResult != null) {
                focusIndexMap = mapResult.data
                focusMapW = mapResult.width
                focusMapH = mapResult.height
            }
            sharpnessMaps = withContext(Dispatchers.Default) {
                computeSharpnessMaps(validRaw, mapW = 160)
            }
        }
    }

    // Live selective-DoF preview when startIdx < endIdx
    LaunchedEffect(viewerMode, startIdx, endIdx, previewRawBitmaps, sharpnessMaps) {
        if (viewerMode != ViewerMode.REFOCUS || startIdx >= endIdx || previewRawBitmaps.isEmpty()) {
            selectiveStackBitmap = null
            return@LaunchedEffect
        }
        val stacked = withContext(Dispatchers.Default) {
            buildSelectiveStackPreview(previewRawBitmaps, sharpnessMaps, startIdx, endIdx)
        }
        selectiveStackBitmap = stacked?.asImageBitmap()
    }

    // Live Focus Peaking overlay (transparent ARGB_8888, #C8FF3D at ~85% alpha; never baked into exports)
    LaunchedEffect(isPeakingEnabled, viewerMode, startIdx, endIdx, mergedBitmap, previewRawBitmaps, selectiveStackBitmap, peakingSensitivity) {
        if (!isPeakingEnabled) {
            peakingOverlay = null
            return@LaunchedEffect
        }
        val srcBmp: Bitmap? = when (viewerMode) {
            ViewerMode.ALL_IN_FOCUS -> mergedBitmap
            ViewerMode.REFOCUS, ViewerMode.COMPARE -> previewRawBitmaps.getOrNull(startIdx)
        }
        if (srcBmp == null || srcBmp.isRecycled) {
            peakingOverlay = null
            return@LaunchedEffect
        }
        val overlay = withContext(Dispatchers.Default) {
            computePeakingOverlay(srcBmp, peakingSensitivity)
        }
        peakingOverlay = overlay?.asImageBitmap()
    }

    LaunchedEffect(sessions) {
        for (rec in sessions) {
            val key = rec.sessionDir.absolutePath
            if (!stripThumbs.containsKey(key)) {
                val thumb = withContext(Dispatchers.IO) {
                    SessionStore.decodeMergedBitmap(rec.mergedFile, rec.metadata.rotationDegrees, STRIP_THUMB_EDGE)
                }
                if (thumb != null) stripThumbs[key] = thumb
            }
        }
    }

    DisposableEffect(activeRecord?.sessionDir?.absolutePath) {
        onDispose {
            mergedBitmap?.recycle()
            mergedBitmap = null
            previewRawBitmaps.forEach { if (!it.isRecycled) it.recycle() }
            previewRawBitmaps = emptyList()
            previewBitmaps = emptyList()
            focusIndexMap = null
            focusMapW = 0
            focusMapH = 0
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            stripThumbs.values.forEach { if (!it.isRecycled) it.recycle() }
            stripThumbs.clear()
        }
    }

    // Delete confirm dialog (solid surfaceCard)
    if (showDeleteConfirm && activeRecord != null) {
        val reclaimLabel = SessionStore.formatSizeMb(activeRecord.sizeBytes)
        Dialog(onDismissRequest = { showDeleteConfirm = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(c.surfaceCard)
                    .border(1.dp, c.surfaceBorder, RoundedCornerShape(22.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Delete Session ($reclaimLabel)?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = c.textPrimary)
                Text(
                    buildString {
                        append("Deletes merged photo, aligned focus planes")
                        if (activeRecord.rawCount > 0) append(", and ${activeRecord.rawCount} lossless RAW DNGs")
                        append(". Reclaims ~$reclaimLabel.")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = c.textSecondary
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { showDeleteConfirm = false }) {
                        Text("Cancel", color = c.textSecondary)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            showDeleteConfirm = false
                            onDeleteSession(activeRecord)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = c.danger, contentColor = Color.White),
                        shape = RoundedCornerShape(50)
                    ) {
                        Text("Delete & Free $reclaimLabel", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    // One-tap Compact Session Storage Sheet
    if (showStorageSheet && activeRecord != null) {
        val detail = remember(activeRecord) { RawStorageManager.sessionDetail(activeRecord) }
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showStorageSheet = false },
            sheetState = sheetState,
            containerColor = c.surfaceCard,
            contentColor = c.textPrimary
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Session Storage", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = c.textPrimary)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.surfaceInner)
                        .border(1.dp, c.surfaceBorder, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    InfoRow("Source RAWs", SessionStore.formatSizeMb(detail.sourceRawBytes))
                    InfoRow("Merged 16-bit RAW", SessionStore.formatSizeMb(detail.mergedRawBytes))
                    InfoRow("Refocus & Final JPGs", SessionStore.formatSizeMb(detail.refocusJpgBytes))
                    InfoRow("Total Session", SessionStore.formatSizeMb(detail.totalBytes))
                }
                if (detail.sourceRawBytes > 0L) {
                    TactilePillButton(
                        text = "Keep Merged RAW Only (Free ${SessionStore.formatSizeMb(detail.sourceRawBytes)})",
                        isActive = true,
                        height = 36.dp,
                        fontSize = 11.sp,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            showStorageSheet = false
                            onCompactKeepMergedRaw(activeRecord)
                        }
                    )
                }
                if (detail.sourceRawBytes + detail.mergedRawBytes > 0L) {
                    val freeAll = detail.sourceRawBytes + detail.mergedRawBytes
                    TactilePillButton(
                        text = "Compact to HEIF/Refocus Only (Free ${SessionStore.formatSizeMb(freeAll)})",
                        isActive = false,
                        height = 36.dp,
                        fontSize = 11.sp,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            showStorageSheet = false
                            onCompactToJpgOnly(activeRecord)
                        }
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TactilePillButton("Close", false, { showStorageSheet = false }, height = 32.dp)
                }
            }
        }
    }

    // Clean 2-Option HEIF / DNG Export Sheet (shown only when session has RAW data)
    if (showExportSheet && activeRecord != null) {
        val isAllFocus = viewerMode == ViewerMode.ALL_IN_FOCUS
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showExportSheet = false },
            sheetState = sheetState,
            containerColor = c.surfaceCard,
            contentColor = c.textPrimary
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = if (isAllFocus) "Export Image" else "Export Focus",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = c.textPrimary
                )
                TactilePillButton(
                    text = "Export as HEIF (Ready to share)",
                    isActive = true,
                    height = 42.dp,
                    fontSize = 12.sp,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        showExportSheet = false
                        if (isAllFocus) onExportMergedHeic(activeRecord)
                        else onExportSelectedRangeHeic(activeRecord, startIdx, endIdx)
                    }
                )
                val dngDesc = when {
                    isAllFocus -> "Export as DNG (16-bit Merged Linear RAW)"
                    startIdx == endIdx -> "Export as DNG (Single-frame Bayer RAW)"
                    else -> "Export as DNG (16-bit Bracketed Linear RAW)"
                }
                TactilePillButton(
                    text = dngDesc,
                    isActive = false,
                    height = 42.dp,
                    fontSize = 12.sp,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        showExportSheet = false
                        onExportSelectedRangeDng(activeRecord, startIdx, endIdx, isAllFocus)
                    }
                )
                Spacer(modifier = Modifier.height(2.dp))
            }
        }
    }

    // Solid Info Bottom Sheet
    if (showInfoSheet && activeRecord != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showInfoSheet = false },
            sheetState = sheetState,
            containerColor = c.surfaceCard,
            contentColor = c.textPrimary
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Session Info", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = c.textPrimary)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.surfaceInner)
                        .border(1.dp, c.surfaceBorder, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    InfoRow("Captured", formatReadableDate(activeRecord.metadata.timestamp))
                    activeRecord.metadata.lensSummary?.let { InfoRow("Lens", it) }
                    activeRecord.metadata.resolutionSummary?.let { InfoRow("Resolution", it) }
                    activeRecord.metadata.timingSummary?.let { InfoRow("Timings", it) }
                    InfoRow(
                        "RAW DNGs",
                        if (activeRecord.rawCount > 0) "${activeRecord.rawCount} files (~${SessionStore.formatSizeMb(activeRecord.perRawFrameBytes)}/ea)" else "None"
                    )
                    InfoRow("Session / Total", "${SessionStore.formatSizeMb(activeRecord.sizeBytes)} / ${SessionStore.formatSizeMb(totalSessionsSizeBytes)}")
                }
                Text(
                    text = activeRecord.sessionDir.absolutePath,
                    style = MaterialTheme.typography.labelSmall,
                    color = c.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                ) {
                    TactilePillButton(
                        text = "Save Copy",
                        isActive = false,
                        height = 32.dp,
                        onClick = { onExportMergedCopy(activeRecord) }
                    )
                    TactilePillButton(
                        text = "Close",
                        isActive = true,
                        height = 32.dp,
                        onClick = { showInfoSheet = false }
                    )
                }
            }
        }
    }

    // STRICT VERTICAL COLUMN — SOLID FLAT + TACTILE 3D
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.obsidianBg)
    ) {
        val maxIdx = max(0, (activeRecord?.metadata?.frameCount ?: 1) - 1)
        val idxA = floor(animatedPlanePos).toInt().coerceIn(0, maxIdx)
        val idxB = min(idxA + 1, maxIdx)
        val frac = (animatedPlanePos - idxA).coerceIn(0f, 1f)
        val bmpA = previewBitmaps.getOrNull(idxA)
        val bmpB = previewBitmaps.getOrNull(idxB)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 1. TOP BAR (strictly above photo canvas)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TactileCircleButton(onClick = onBack, size = 34.dp) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = c.textPrimary, modifier = Modifier.size(18.dp))
                }
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activeRecord?.let { formatReadableDate(it.metadata.timestamp) } ?: "Sessions",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = c.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (activeRecord != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            activeRecord.metadata.lensSummary?.let { SolidBadge(it) }
                            Box(modifier = Modifier.clickable { showStorageSheet = true }) {
                                SolidBadge(activeRecord.badgeLabel)
                            }
                        }
                    }
                }
                if (activeRecord != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TactilePillButton(
                            text = "Peak",
                            isActive = isPeakingEnabled,
                            height = 30.dp,
                            fontSize = 11.sp,
                            contentPadding = PaddingValues(horizontal = 8.dp),
                            onClick = {
                                val next = !isPeakingEnabled
                                haptics.toggleSwitch(next)
                                isPeakingEnabled = next
                            }
                        )
                        TactileCircleButton(
                            onClick = {
                                haptics.toggleSwitch(!activeRecord.metadata.isStarred)
                                onToggleStar(activeRecord)
                            },
                            isActive = activeRecord.metadata.isStarred,
                            size = 30.dp
                        ) {
                            Icon(
                                imageVector = if (activeRecord.metadata.isStarred) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                contentDescription = "Star session",
                                tint = if (activeRecord.metadata.isStarred) c.onAccent else c.textPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        TactileCircleButton(onClick = { showInfoSheet = true }, size = 30.dp) {
                            Icon(Icons.Rounded.Info, "Info", tint = c.textPrimary, modifier = Modifier.size(15.dp))
                        }
                        TactileCircleButton(onClick = { shareSession(context, activeRecord) }, size = 30.dp) {
                            Icon(Icons.Rounded.Share, "Share", tint = c.textPrimary, modifier = Modifier.size(15.dp))
                        }
                        TactileCircleButton(onClick = {
                            haptics.destructiveReject()
                            showDeleteConfirm = true
                        }, size = 30.dp) {
                            Icon(Icons.Rounded.Delete, "Delete", tint = c.danger, modifier = Modifier.size(15.dp))
                        }
                    }
                }
            }

            // 2. STRICTLY BOUNDED PHOTO CANVAS
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .clipToBounds()
                    .background(Color.Black)
                    .border(1.dp, c.surfaceBorder, RoundedCornerShape(20.dp))
                    .pointerInput(activeRecord?.sessionDir?.absolutePath, viewerMode) {
                        if (viewerMode == ViewerMode.COMPARE) {
                            detectHorizontalDragGestures { change, _ ->
                                change.consume()
                                if (size.width > 0) {
                                    splitRatio = (change.position.x / size.width).coerceIn(0.05f, 0.95f)
                                }
                            }
                        } else {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val newScale = (zoomScale * zoom).coerceIn(1f, 5f)
                                zoomScale = newScale
                                panOffset = if (newScale > 1f) {
                                    val maxX = (size.width * (newScale - 1f)) / 2f
                                    val maxY = (size.height * (newScale - 1f)) / 2f
                                    Offset((panOffset.x + pan.x).coerceIn(-maxX, maxX), (panOffset.y + pan.y).coerceIn(-maxY, maxY))
                                } else Offset.Zero
                            }
                        }
                    }
                    .pointerInput(activeRecord?.sessionDir?.absolutePath, focusIndexMap, focusMapW, focusMapH, canRefocus, viewerMode) {
                        if (viewerMode == ViewerMode.REFOCUS) {
                            // Zero-latency single tap: NO onDoubleTap so Compose never delays 300ms
                            detectTapGestures(
                                onTap = { tapOffset ->
                                    val rec = activeRecord ?: return@detectTapGestures
                                    val fMap = focusIndexMap ?: return@detectTapGestures
                                    if (canRefocus && focusMapW > 0 && focusMapH > 0 && size.width > 0 && size.height > 0) {
                                        val cx = size.width / 2f
                                        val cy = size.height / 2f
                                        val nx = (((tapOffset.x - cx - panOffset.x) / zoomScale + cx) / size.width).coerceIn(0f, 1f)
                                        val ny = (((tapOffset.y - cy - panOffset.y) / zoomScale + cy) / size.height).coerceIn(0f, 1f)
                                        val planeIdx = lookupModePlaneIndex(fMap, focusMapW, focusMapH, nx, ny, rec.metadata.frameCount)
                                        haptics.focusLock()
                                        isAutoSubjectActive = false
                                        autoSubjectStatus = null
                                        startIdx = planeIdx
                                        endIdx = planeIdx
                                        targetPlanePos = planeIdx.toFloat()
                                        tappedDiopter = rec.metadata.diopters.getOrElse(planeIdx) { 0f }
                                        tapReticle = tapOffset
                                    }
                                }
                            )
                        } else {
                            detectTapGestures(
                                onDoubleTap = {
                                    if (viewerMode != ViewerMode.COMPARE) {
                                        zoomScale = if (zoomScale > 1.2f) 1f else 2.5f
                                        panOffset = Offset.Zero
                                    }
                                },
                                onTap = { tapOffset ->
                                    val rec = activeRecord ?: return@detectTapGestures
                                    val fMap = focusIndexMap ?: return@detectTapGestures
                                    if (canRefocus && viewerMode == ViewerMode.ALL_IN_FOCUS && focusMapW > 0 && focusMapH > 0 && size.width > 0 && size.height > 0) {
                                        val cx = size.width / 2f
                                        val cy = size.height / 2f
                                        val nx = (((tapOffset.x - cx - panOffset.x) / zoomScale + cx) / size.width).coerceIn(0f, 1f)
                                        val ny = (((tapOffset.y - cy - panOffset.y) / zoomScale + cy) / size.height).coerceIn(0f, 1f)
                                        val planeIdx = lookupModePlaneIndex(fMap, focusMapW, focusMapH, nx, ny, rec.metadata.frameCount)
                                        haptics.focusLock()
                                        viewerMode = ViewerMode.REFOCUS
                                        startIdx = planeIdx
                                        endIdx = planeIdx
                                        targetPlanePos = planeIdx.toFloat()
                                        tappedDiopter = rec.metadata.diopters.getOrElse(planeIdx) { 0f }
                                        tapReticle = tapOffset
                                    }
                                }
                            )
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (activeRecord == null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("No saved sessions yet", color = c.hudText)
                        Spacer(modifier = Modifier.height(10.dp))
                        TactilePillButton(
                            text = "System Gallery",
                            isActive = true,
                            onClick = { onOpenSystemGallery(null) }
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = zoomScale
                                scaleY = zoomScale
                                translationX = panOffset.x
                                translationY = panOffset.y
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        when (viewerMode) {
                            ViewerMode.ALL_IN_FOCUS -> {
                                mergedBitmap?.takeIf { !it.isRecycled }?.let {
                                    Image(it.asImageBitmap(), "All-in-focus", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                                } ?: CircularProgressIndicator(color = c.accent)
                            }
                            ViewerMode.REFOCUS -> {
                                val selStack = if (startIdx < endIdx) selectiveStackBitmap else null
                                if (selStack != null) {
                                    Image(selStack, "Selective focus stack", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                                } else {
                                    val single = previewBitmaps.getOrNull(startIdx) ?: bmpA
                                    if (single != null) {
                                        Image(single, "Refocus plane $startIdx", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                                    } else {
                                        mergedBitmap?.takeIf { !it.isRecycled }?.let {
                                            Image(it.asImageBitmap(), "All-in-focus", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                                        }
                                    }
                                }
                            }
                            ViewerMode.COMPARE -> {
                                bmpA?.let {
                                    Image(it, "Plane", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                                }
                                mergedBitmap?.takeIf { !it.isRecycled }?.let {
                                    Image(
                                        it.asImageBitmap(),
                                        "All-in-focus compare",
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .drawWithContent {
                                                clipRect(right = size.width * splitRatio) {
                                                    this@drawWithContent.drawContent()
                                                }
                                            }
                                    )
                                }
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    val x = size.width * splitRatio
                                    drawLine(c.accent, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2.dp.toPx())
                                    drawCircle(c.accent, radius = 14.dp.toPx(), center = Offset(x, size.height / 2f))
                                    drawCircle(c.onAccent, radius = 5.dp.toPx(), center = Offset(x, size.height / 2f))
                                }
                            }
                        }

                        // Live Focus Peaking Overlay (never baked into exports)
                        if (isPeakingEnabled && viewerMode != ViewerMode.COMPARE) {
                            peakingOverlay?.let { peakImg ->
                                Image(
                                    bitmap = peakImg,
                                    contentDescription = "Focus peaking overlay",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }

                        // 1.2s fading Auto Subject corner bracket
                        autoSubjectBox?.let { box ->
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val l = box.left * size.width
                                val t = box.top * size.height
                                val r = box.right * size.width
                                val b = box.bottom * size.height
                                val seg = min(r - l, b - t).times(0.18f).coerceIn(10.dp.toPx(), 28.dp.toPx())
                                val sw = 2.4.dp.toPx()
                                drawLine(c.accent, Offset(l, t), Offset(l + seg, t), sw)
                                drawLine(c.accent, Offset(l, t), Offset(l, t + seg), sw)
                                drawLine(c.accent, Offset(r, t), Offset(r - seg, t), sw)
                                drawLine(c.accent, Offset(r, t), Offset(r, t + seg), sw)
                                drawLine(c.accent, Offset(l, b), Offset(l + seg, b), sw)
                                drawLine(c.accent, Offset(l, b), Offset(l, b - seg), sw)
                                drawLine(c.accent, Offset(r, b), Offset(r - seg, b), sw)
                                drawLine(c.accent, Offset(r, b), Offset(r, b - seg), sw)
                            }
                        }
                    }

                    // Tap-to-focus reticle + dark HUD distance pill
                    tapReticle?.let { pt ->
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawCircle(c.accent, radius = 26.dp.toPx(), center = pt, style = Stroke(2.dp.toPx()))
                            drawLine(c.accent, Offset(pt.x - 10.dp.toPx(), pt.y), Offset(pt.x + 10.dp.toPx(), pt.y), 1.5.dp.toPx())
                            drawLine(c.accent, Offset(pt.x, pt.y - 10.dp.toPx()), Offset(pt.x, pt.y + 10.dp.toPx()), 1.5.dp.toPx())
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .offset {
                                    IntOffset(
                                        (pt.x - 46.dp.toPx()).toInt().coerceAtLeast(12),
                                        (pt.y + 32.dp.toPx()).toInt()
                                    )
                                }
                                .clip(RoundedCornerShape(50))
                                .background(c.hudBackdrop)
                                .border(1.dp, c.hudText.copy(alpha = 0.22f), RoundedCornerShape(50))
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = String.format(Locale.US, "%.2f D • %s", tappedDiopter, diopterToDistLabel(tappedDiopter)),
                                fontSize = 11.sp,
                                color = c.hudText
                            )
                        }
                    }
                }
            }

            // 3. SOLID REFOCUS DRAWER
            if (activeRecord != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(c.surfaceCard)
                        .border(1.dp, c.surfaceBorder, RoundedCornerShape(22.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // 3-Way TactilePillButton row: All-in-Focus | Refocus | Compare
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ViewerMode.entries.forEach { mode ->
                            val selected = mode == viewerMode
                            val enabled = mode == ViewerMode.ALL_IN_FOCUS || canRefocus
                            TactilePillButton(
                                text = mode.label,
                                isActive = selected,
                                enabled = enabled,
                                height = 32.dp,
                                fontSize = 11.sp,
                                contentPadding = PaddingValues(horizontal = 8.dp),
                                modifier = Modifier.weight(1f),
                                onClick = { viewerMode = mode }
                            )
                        }
                    }

                    // All-in-Focus 2-button export row (matches Refocus tab styling)
                    AnimatedVisibility(visible = viewerMode == ViewerMode.ALL_IN_FOCUS) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TactilePillButton(
                                text = "Export Rack MP4",
                                isActive = false,
                                enabled = canRefocus,
                                height = 34.dp,
                                fontSize = 11.sp,
                                modifier = Modifier.weight(1f),
                                onClick = { onExportFocusRackMp4(activeRecord, 0, activeRecord.metadata.frameCount - 1) }
                            )
                            TactilePillButton(
                                text = "Export All-in-Focus",
                                isActive = true,
                                height = 34.dp,
                                fontSize = 11.sp,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    val detail = RawStorageManager.sessionDetail(activeRecord)
                                    if (detail.sourceRawBytes + detail.mergedRawBytes > 0L) {
                                        showExportSheet = true
                                    } else {
                                        onExportMergedHeic(activeRecord)
                                    }
                                }
                            )
                        }
                    }

                    // Dual-Thumb Selective Focus Bracketing Bar + Offline Auto Subject
                    AnimatedVisibility(visible = viewerMode != ViewerMode.ALL_IN_FOCUS && canRefocus) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = autoSubjectStatus ?: "Selective Depth Bracket",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isAutoSubjectActive) c.accent else c.textSecondary
                                )
                                TactilePillButton(
                                    text = "Auto",
                                    isActive = isAutoSubjectActive,
                                    height = 26.dp,
                                    fontSize = 11.sp,
                                    contentPadding = PaddingValues(horizontal = 10.dp),
                                    onClick = {
                                        val merged = mergedBitmap ?: return@TactilePillButton
                                        val fMap = focusIndexMap ?: return@TactilePillButton
                                        if (focusMapW <= 0 || focusMapH <= 0) return@TactilePillButton
                                        scope.launch {
                                            val res: AutoSubjectResult? = RefocusAutoSubject.detectSubjectBracket(
                                                allInFocusPreview = merged,
                                                focusIndexMap = fMap,
                                                mapW = focusMapW,
                                                mapH = focusMapH,
                                                frameCount = activeRecord.metadata.frameCount
                                            )
                                            if (res != null) {
                                                startIdx = res.startIdx
                                                endIdx = res.endIdx
                                                targetPlanePos = res.startIdx.toFloat()
                                                autoSubjectBox = res.subjectBoxNorm
                                                isAutoSubjectActive = true
                                                val span = res.endIdx - res.startIdx + 1
                                                autoSubjectStatus = "Auto: ${res.label} • $span frames"
                                                haptics.focusLock()
                                            }
                                        }
                                    }
                                )
                            }
                            RefocusBracketSlider(
                                startIdx = startIdx,
                                endIdx = endIdx,
                                frameCount = activeRecord.metadata.frameCount,
                                diopters = activeRecord.metadata.diopters,
                                onRangeChange = { s, e ->
                                    isAutoSubjectActive = false
                                    autoSubjectStatus = null
                                    startIdx = s
                                    endIdx = e
                                    targetPlanePos = s.toFloat()
                                }
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TactilePillButton(
                                    text = "Export Rack MP4",
                                    isActive = false,
                                    height = 34.dp,
                                    fontSize = 11.sp,
                                    modifier = Modifier.weight(1f),
                                    onClick = { onExportFocusRackMp4(activeRecord, startIdx, endIdx) }
                                )
                                TactilePillButton(
                                    text = "Export Focus",
                                    isActive = true,
                                    height = 34.dp,
                                    fontSize = 11.sp,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        val detail = RawStorageManager.sessionDetail(activeRecord)
                                        if (detail.sourceRawBytes + detail.mergedRawBytes > 0L) {
                                            showExportSheet = true
                                        } else {
                                            onExportSelectedRangeHeic(activeRecord, startIdx, endIdx)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // 4. COMPACT FILMSTRIP + GALLERY BUTTON (on solid obsidianBg)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LazyRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(sessions) { idx, rec ->
                        val isSel = idx == selectedIndex
                        val thumb = stripThumbs[rec.sessionDir.absolutePath]
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(c.surfaceInner)
                                .border(
                                    width = if (isSel) 2.dp else 1.dp,
                                    color = if (isSel) c.accent else c.surfaceBorder,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .clickable { onSelectSession(idx) }
                        ) {
                            if (thumb != null && !thumb.isRecycled) {
                                Image(thumb.asImageBitmap(), rec.metadata.timestamp, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            }
                        }
                    }
                }
                TactilePillButton(
                    text = "Gallery",
                    isActive = false,
                    height = 36.dp,
                    fontSize = 12.sp,
                    onClick = { onOpenSystemGallery(activeRecord?.metadata?.mergedUri?.let(Uri::parse)) }
                )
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
private fun SolidBadge(text: String) {
    val c = LocalStackColors.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(c.surfaceInner)
            .border(1.dp, c.surfaceBorder, RoundedCornerShape(6.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        Text(text, fontSize = 9.sp, fontWeight = FontWeight.SemiBold, color = c.textSecondary)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    val c = LocalStackColors.current
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = c.textSecondary)
        Text(value, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium, color = c.textPrimary)
    }
}

private data class FocusMapData(val data: ByteArray, val width: Int, val height: Int)

private fun sampleFocusMapToByteArray(
    fmap: Bitmap,
    rotationDegrees: Int,
    frameCount: Int,
    targetW: Int
): FocusMapData? {
    if (fmap.width <= 0 || fmap.height <= 0 || frameCount <= 0) return null
    val rot = ((rotationDegrees % 360) + 360) % 360
    val srcW = if (rot == 90 || rot == 270) fmap.height else fmap.width
    val srcH = if (rot == 90 || rot == 270) fmap.width else fmap.height
    val w = targetW.coerceAtMost(srcW).coerceAtLeast(16)
    val h = ((w.toLong() * srcH) / srcW).toInt().coerceAtLeast(16)
    val out = ByteArray(w * h)
    val maxIdx = (frameCount - 1).coerceAtLeast(0)
    for (y in 0 until h) {
        val ny = y.toFloat() / (h - 1).coerceAtLeast(1)
        for (x in 0 until w) {
            val nx = x.toFloat() / (w - 1).coerceAtLeast(1)
            val (mx, my) = unrotateNorm(nx, ny, rot)
            val px = (mx * (fmap.width - 1)).toInt().coerceIn(0, fmap.width - 1)
            val py = (my * (fmap.height - 1)).toInt().coerceIn(0, fmap.height - 1)
            out[y * w + x] = (fmap.getPixel(px, py) and 0xFF).coerceIn(0, maxIdx).toByte()
        }
    }
    return FocusMapData(out, w, h)
}

private fun computeFocusIndexMap(frames: List<Bitmap>, targetW: Int): FocusMapData? {
    val first = frames.firstOrNull() ?: return null
    val n = frames.size
    if (n < 2 || first.width <= 0 || first.height <= 0) return null
    val w = targetW.coerceAtMost(first.width).coerceAtLeast(16)
    val h = ((w.toLong() * first.height) / first.width).toInt().coerceAtLeast(16)
    val size = w * h
    val bestScore = FloatArray(size) { -1f }
    val bestIdx = ByteArray(size)
    val pixels = IntArray(size)
    val gray = FloatArray(size)
    val grad = FloatArray(size)

    for (fIdx in 0 until n) {
        val src = frames[fIdx]
        if (src.isRecycled) continue
        val scaled = Bitmap.createScaledBitmap(src, w, h, true)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled !== src) scaled.recycle()
        for (i in 0 until size) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            gray[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }
        // 3x3 Laplacian magnitude
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val i = row + x
                val lap = 4f * gray[i] - gray[i - 1] - gray[i + 1] - gray[i - w] - gray[i + w]
                grad[i] = kotlin.math.abs(lap)
            }
        }
        // 5x5 box average into bestScore / bestIdx
        for (y in 2 until h - 2) {
            for (x in 2 until w - 2) {
                var sum = 0f
                for (dy in -2..2) {
                    val row = (y + dy) * w
                    for (dx in -2..2) {
                        sum += grad[row + x + dx]
                    }
                }
                val idx = y * w + x
                if (sum > bestScore[idx]) {
                    bestScore[idx] = sum
                    bestIdx[idx] = fIdx.toByte()
                }
            }
        }
    }
    return FocusMapData(bestIdx, w, h)
}

private fun lookupModePlaneIndex(
    map: ByteArray,
    mapW: Int,
    mapH: Int,
    normX: Float,
    normY: Float,
    frameCount: Int
): Int {
    if (frameCount <= 1 || mapW <= 0 || mapH <= 0) return 0
    val cx = (normX * (mapW - 1)).toInt().coerceIn(0, mapW - 1)
    val cy = (normY * (mapH - 1)).toInt().coerceIn(0, mapH - 1)
    val counts = IntArray(frameCount)
    var bestIdx = (map[cy * mapW + cx].toInt() and 0xFF).coerceIn(0, frameCount - 1)
    var bestCount = 0
    for (dy in -1..1) {
        val y = (cy + dy).coerceIn(0, mapH - 1)
        val row = y * mapW
        for (dx in -1..1) {
            val x = (cx + dx).coerceIn(0, mapW - 1)
            val idx = (map[row + x].toInt() and 0xFF).coerceIn(0, frameCount - 1)
            val c = ++counts[idx]
            if (c > bestCount) {
                bestCount = c
                bestIdx = idx
            }
        }
    }
    return bestIdx
}

private fun computeSharpnessMaps(frames: List<Bitmap>, mapW: Int = 160): List<FloatArray> {
    val first = frames.firstOrNull() ?: return emptyList()
    val w = mapW.coerceAtMost(first.width).coerceAtLeast(16)
    val h = ((w.toLong() * first.height) / first.width).toInt().coerceAtLeast(16)
    val size = w * h
    val pixels = IntArray(size)
    val gray = FloatArray(size)
    val lap = FloatArray(size)
    return frames.map { src ->
        val out = FloatArray(size)
        if (!src.isRecycled) {
            val scaled = Bitmap.createScaledBitmap(src, w, h, true)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            if (scaled !== src) scaled.recycle()
            for (i in 0 until size) {
                val p = pixels[i]
                gray[i] = 0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF)
            }
            for (y in 1 until h - 1) {
                val row = y * w
                for (x in 1 until w - 1) {
                    val i = row + x
                    lap[i] = kotlin.math.abs(4f * gray[i] - gray[i - 1] - gray[i + 1] - gray[i - w] - gray[i + w])
                }
            }
            // 3x3 box smooth
            for (y in 1 until h - 1) {
                for (x in 1 until w - 1) {
                    var sum = 0f
                    for (dy in -1..1) {
                        val r = (y + dy) * w
                        for (dx in -1..1) sum += lap[r + x + dx]
                    }
                    out[y * w + x] = sum
                }
            }
        }
        out
    }
}

private fun buildSelectiveStackPreview(
    frames: List<Bitmap>,
    sharpnessMaps: List<FloatArray>,
    startIdx: Int,
    endIdx: Int
): Bitmap? {
    val first = frames.getOrNull(startIdx) ?: return null
    val lo = startIdx.coerceIn(0, frames.lastIndex)
    val hi = endIdx.coerceIn(lo, frames.lastIndex)
    if (lo == hi || sharpnessMaps.size != frames.size) return first
    val w = first.width
    val h = first.height
    if (w <= 0 || h <= 0) return first
    val mapW = 160.coerceAtMost(w).coerceAtLeast(16)
    val mapH = ((mapW.toLong() * h) / w).toInt().coerceAtLeast(16)
    val count = hi - lo + 1
    val framePixels = Array(count) { i ->
        IntArray(w * h).also { arr ->
            frames[lo + i].takeIf { !it.isRecycled && it.width == w && it.height == h }
                ?.getPixels(arr, 0, w, 0, 0, w, h)
        }
    }
    val out = IntArray(w * h)
    for (y in 0 until h) {
        val my = ((y.toLong() * (mapH - 1)) / h.coerceAtLeast(1)).toInt().coerceIn(0, mapH - 1)
        val mRow = my * mapW
        val row = y * w
        for (x in 0 until w) {
            val mx = ((x.toLong() * (mapW - 1)) / w.coerceAtLeast(1)).toInt().coerceIn(0, mapW - 1)
            val mIdx = mRow + mx
            var bestK = 0
            var bestS = -1f
            for (k in 0 until count) {
                val s = sharpnessMaps[lo + k][mIdx]
                if (s > bestS) {
                    bestS = s
                    bestK = k
                }
            }
            out[row + x] = framePixels[bestK][row + x]
        }
    }
    return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
}

private fun computePeakingOverlay(src: Bitmap, sensitivity: Int): Bitmap? {
    val maxEdge = 640
    val scale = maxEdge.toFloat() / max(src.width, src.height).coerceAtLeast(1)
    val w = (src.width * scale).toInt().coerceIn(32, src.width)
    val h = (src.height * scale).toInt().coerceIn(32, src.height)
    val scaled = Bitmap.createScaledBitmap(src, w, h, true)
    val size = w * h
    val pixels = IntArray(size)
    val gray = FloatArray(size)
    val mag = FloatArray(size)
    scaled.getPixels(pixels, 0, w, 0, 0, w, h)
    if (scaled !== src) scaled.recycle()

    for (i in 0 until size) {
        val p = pixels[i]
        gray[i] = 0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF)
    }
    var maxMag = 0f
    for (y in 1 until h - 1) {
        val row = y * w
        for (x in 1 until w - 1) {
            val i = row + x
            val gx = gray[i + 1] - gray[i - 1]
            val gy = gray[i + w] - gray[i - w]
            val m = kotlin.math.abs(gx) + kotlin.math.abs(gy)
            mag[i] = m
            if (m > maxMag) maxMag = m
        }
    }
    val threshFrac = when (sensitivity) {
        0 -> 0.42f // Low
        2 -> 0.22f // High
        else -> 0.30f // Med
    }
    val threshold = max(24f, maxMag * threshFrac)
    val peakColor = 0xD8C8FF3D.toInt() // #C8FF3D at ~85% alpha
    val out = IntArray(size)
    for (i in 0 until size) {
        if (mag[i] >= threshold) out[i] = peakColor
    }
    return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
}

private fun unrotateNorm(nx: Float, ny: Float, rotationDegrees: Int): Pair<Float, Float> {
    return when (((rotationDegrees % 360) + 360) % 360) {
        90 -> Pair(ny, 1f - nx)
        270 -> Pair(1f - ny, nx)
        180 -> Pair(1f - nx, 1f - ny)
        else -> Pair(nx, ny)
    }
}

private fun shareSession(context: android.content.Context, record: SessionRecord) {
    val file = record.mergedFile
    if (!file.exists()) return
    val uri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull() ?: return
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "image/jpeg"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(Intent.createChooser(intent, "Share StackCam Photo")) }
}
