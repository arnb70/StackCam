package com.arnab.stackcam.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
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
    processingState: ProcessingState,
    deviceTier: DeviceTier,
    onSelectSession: (Int) -> Unit,
    onBack: () -> Unit,
    onDeleteSession: (SessionRecord) -> Unit,
    onExportMergedCopy: (SessionRecord) -> Unit,
    onExportRefocusedCopy: (SessionRecord, Float) -> Unit,
    onExportFocusRackMp4: (SessionRecord) -> Unit,
    onOpenSystemGallery: (Uri?) -> Unit,
    onTransientConsumed: () -> Unit
) {
    val c = LocalStackColors.current
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val activeRecord = sessions.getOrNull(selectedIndex.coerceIn(0, max(0, sessions.lastIndex)))
    val previewMaxEdge = deviceTier.viewerPreviewMaxEdge
    val cacheCapacity = remember(activeRecord?.sessionDir?.name, deviceTier) {
        if (deviceTier.isHighMemDevice && activeRecord != null) {
            max(activeRecord.metadata.frameCount, deviceTier.viewerLruMaxEntries)
        } else {
            deviceTier.viewerLruMaxEntries
        }
    }

    var viewerMode by remember(activeRecord?.sessionDir?.name) { mutableStateOf(ViewerMode.ALL_IN_FOCUS) }
    var targetPlanePos by remember(activeRecord?.sessionDir?.name) { mutableFloatStateOf(0f) }
    var splitRatio by remember(activeRecord?.sessionDir?.name) { mutableFloatStateOf(0.5f) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showInfoSheet by remember { mutableStateOf(false) }

    var mergedBitmap by remember(activeRecord?.sessionDir?.name) { mutableStateOf<Bitmap?>(null) }
    var focusMapBitmap by remember(activeRecord?.sessionDir?.name) { mutableStateOf<Bitmap?>(null) }
    var cacheTick by remember(activeRecord?.sessionDir?.name) { mutableIntStateOf(0) }
    val planeLruCache = remember(activeRecord?.sessionDir?.name, cacheCapacity) {
        object : LruCache<Int, Bitmap>(cacheCapacity) {
            override fun entryRemoved(evicted: Boolean, key: Int, oldValue: Bitmap, newValue: Bitmap?) {
                if (evicted && newValue !== oldValue && !oldValue.isRecycled) oldValue.recycle()
            }
        }
    }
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
                snackbarHostState.showSnackbar(processingState.message)
                onTransientConsumed()
            }
            is ProcessingState.Error -> {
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

    LaunchedEffect(activeRecord?.sessionDir?.absolutePath, previewMaxEdge, deviceTier.isHighMemDevice) {
        val rec = activeRecord ?: return@LaunchedEffect
        val loadedMerged = withContext(Dispatchers.IO) {
            SessionStore.decodeMergedBitmap(rec.mergedFile, rec.metadata.rotationDegrees, previewMaxEdge)
        }
        val loadedMap = withContext(Dispatchers.IO) {
            if (rec.focusMapFile.exists()) BitmapFactory.decodeFile(rec.focusMapFile.absolutePath) else null
        }
        mergedBitmap = loadedMerged
        focusMapBitmap = loadedMap
        if (rec.metadata.frameCount > 0) targetPlanePos = (rec.metadata.frameCount / 2).toFloat()

        if (deviceTier.isHighMemDevice && rec.metadata.frameCount >= 2 && rec.planeFile(0).exists()) {
            val semaphore = Semaphore(deviceTier.workerThreads)
            val decoded = coroutineScope {
                (0 until rec.metadata.frameCount).map { idx ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            if (planeLruCache.get(idx) == null) {
                                idx to SessionStore.decodeOrientedBitmap(rec.planeFile(idx), rec.metadata.rotationDegrees, previewMaxEdge)
                            } else idx to null
                        }
                    }
                }.awaitAll()
            }
            var added = false
            for ((idx, bmp) in decoded) {
                if (bmp != null) {
                    planeLruCache.put(idx, bmp)
                    added = true
                }
            }
            if (added) cacheTick++
        }
    }

    LaunchedEffect(activeRecord?.sessionDir?.absolutePath, viewerMode, floor(animatedPlanePos).toInt(), previewMaxEdge) {
        val rec = activeRecord ?: return@LaunchedEffect
        if (deviceTier.isHighMemDevice || viewerMode == ViewerMode.ALL_IN_FOCUS || !canRefocus) return@LaunchedEffect
        val center = floor(animatedPlanePos).toInt().coerceIn(0, rec.metadata.frameCount - 1)
        val needed = listOf(center, center + 1, center - 1, center + 2).filter { it in 0 until rec.metadata.frameCount }
        var updated = false
        for (idx in needed) {
            if (planeLruCache.get(idx) == null) {
                val bmp = withContext(Dispatchers.IO) {
                    SessionStore.decodeOrientedBitmap(rec.planeFile(idx), rec.metadata.rotationDegrees, previewMaxEdge)
                }
                if (bmp != null) {
                    planeLruCache.put(idx, bmp)
                    updated = true
                }
            }
        }
        if (updated) cacheTick++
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
            focusMapBitmap?.recycle()
            focusMapBitmap = null
            val snapshot = planeLruCache.snapshot()
            planeLruCache.evictAll()
            snapshot.values.forEach { if (!it.isRecycled) it.recycle() }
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
        val idxA = floor(animatedPlanePos).toInt().coerceIn(0, max(0, (activeRecord?.metadata?.frameCount ?: 1) - 1))
        val idxB = min(idxA + 1, max(0, (activeRecord?.metadata?.frameCount ?: 1) - 1))
        val frac = (animatedPlanePos - idxA).coerceIn(0f, 1f)
        val bmpA = remember(cacheTick, idxA) { planeLruCache.get(idxA) }
        val bmpB = remember(cacheTick, idxB) { planeLruCache.get(idxB) }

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
                            SolidBadge(activeRecord.badgeLabel)
                        }
                    }
                }
                if (activeRecord != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        TactileCircleButton(onClick = { showInfoSheet = true }, size = 32.dp) {
                            Icon(Icons.Rounded.Info, "Info", tint = c.textPrimary, modifier = Modifier.size(16.dp))
                        }
                        TactileCircleButton(onClick = { shareSession(context, activeRecord) }, size = 32.dp) {
                            Icon(Icons.Rounded.Share, "Share", tint = c.textPrimary, modifier = Modifier.size(16.dp))
                        }
                        TactileCircleButton(onClick = { showDeleteConfirm = true }, size = 32.dp) {
                            Icon(Icons.Rounded.Delete, "Delete", tint = c.danger, modifier = Modifier.size(16.dp))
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
                    .pointerInput(activeRecord?.sessionDir?.absolutePath, focusMapBitmap, canRefocus, viewerMode) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (viewerMode != ViewerMode.COMPARE) {
                                    zoomScale = if (zoomScale > 1.2f) 1f else 2.5f
                                    panOffset = Offset.Zero
                                }
                            },
                            onTap = { tapOffset ->
                                val rec = activeRecord ?: return@detectTapGestures
                                val fmap = focusMapBitmap
                                if (canRefocus && fmap != null && viewerMode != ViewerMode.COMPARE && size.width > 0 && size.height > 0) {
                                    val cx = size.width / 2f
                                    val cy = size.height / 2f
                                    val nx = (((tapOffset.x - cx - panOffset.x) / zoomScale + cx) / size.width).coerceIn(0f, 1f)
                                    val ny = (((tapOffset.y - cy - panOffset.y) / zoomScale + cy) / size.height).coerceIn(0f, 1f)
                                    val (mapNx, mapNy) = unrotateNorm(nx, ny, rec.metadata.rotationDegrees)
                                    val px = (mapNx * (fmap.width - 1)).toInt().coerceIn(0, fmap.width - 1)
                                    val py = (mapNy * (fmap.height - 1)).toInt().coerceIn(0, fmap.height - 1)
                                    val planeIdx = (fmap.getPixel(px, py) and 0xFF).coerceIn(0, rec.metadata.frameCount - 1)
                                    viewerMode = ViewerMode.REFOCUS
                                    targetPlanePos = planeIdx.toFloat()
                                    tappedDiopter = rec.metadata.diopters.getOrElse(planeIdx) { 0f }
                                    tapReticle = tapOffset
                                }
                            }
                        )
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
                                if (bmpA != null && !bmpA.isRecycled) {
                                    Image(bmpA.asImageBitmap(), "Refocus plane $idxA", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                                    if (bmpB != null && !bmpB.isRecycled && idxB != idxA && frac > 0.01f) {
                                        Image(
                                            bmpB.asImageBitmap(),
                                            "Refocus plane $idxB",
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier.fillMaxSize().alpha(frac)
                                        )
                                    }
                                } else {
                                    mergedBitmap?.takeIf { !it.isRecycled }?.let {
                                        Image(it.asImageBitmap(), "All-in-focus", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                                    }
                                }
                            }
                            ViewerMode.COMPARE -> {
                                bmpA?.takeIf { !it.isRecycled }?.let {
                                    Image(it.asImageBitmap(), "Plane", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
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

                    // Vernier Focus Slider with plane dots
                    AnimatedVisibility(visible = viewerMode != ViewerMode.ALL_IN_FOCUS && canRefocus) {
                        val diopters = activeRecord.metadata.diopters
                        val dIdx = floor(animatedPlanePos).toInt().coerceIn(0, max(0, diopters.lastIndex))
                        val dNext = min(dIdx + 1, max(0, diopters.lastIndex))
                        val f = (animatedPlanePos - dIdx).coerceIn(0f, 1f)
                        val curD = if (diopters.isNotEmpty()) diopters[dIdx] + (diopters[dNext] - diopters[dIdx]) * f else 0f

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(c.surfaceInner)
                                    .border(1.dp, c.surfaceBorder, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Near", style = MaterialTheme.typography.labelSmall, color = c.textSecondary)
                                    Text(
                                        text = String.format(Locale.US, "%.2f D (%s)", curD, diopterToDistLabel(curD)),
                                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                        fontWeight = FontWeight.Bold,
                                        color = c.accent
                                    )
                                    Text("Far", style = MaterialTheme.typography.labelSmall, color = c.textSecondary)
                                }
                                Box(modifier = Modifier.fillMaxWidth().height(28.dp), contentAlignment = Alignment.Center) {
                                    Canvas(modifier = Modifier.fillMaxWidth().height(10.dp)) {
                                        val count = max(2, activeRecord.metadata.frameCount)
                                        for (i in 0 until count) {
                                            val x = size.width * (i.toFloat() / (count - 1))
                                            drawCircle(c.textSecondary.copy(alpha = 0.45f), radius = 2.dp.toPx(), center = Offset(x, size.height / 2f))
                                        }
                                    }
                                    Slider(
                                        value = targetPlanePos,
                                        onValueChange = { targetPlanePos = it },
                                        valueRange = 0f..(activeRecord.metadata.frameCount - 1).toFloat(),
                                        colors = SliderDefaults.colors(
                                            thumbColor = c.accent,
                                            activeTrackColor = c.accent,
                                            inactiveTrackColor = c.trackWell
                                        )
                                    )
                                }
                            }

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
                                    onClick = { onExportFocusRackMp4(activeRecord) }
                                )
                                TactilePillButton(
                                    text = "Export Focus JPG",
                                    isActive = true,
                                    height = 34.dp,
                                    fontSize = 11.sp,
                                    modifier = Modifier.weight(1f),
                                    onClick = { onExportRefocusedCopy(activeRecord, animatedPlanePos) }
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
