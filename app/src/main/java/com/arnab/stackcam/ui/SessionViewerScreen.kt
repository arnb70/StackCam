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
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.arnab.stackcam.ProcessingState
import com.arnab.stackcam.storage.SessionRecord
import com.arnab.stackcam.storage.SessionStore
import com.arnab.stackcam.util.DeviceTier
import com.arnab.stackcam.ui.theme.StackObsidian
import com.arnab.stackcam.ui.theme.StackSurface
import com.arnab.stackcam.ui.theme.StackSurfaceVariant
import com.arnab.stackcam.ui.theme.StackTextPrimary
import com.arnab.stackcam.ui.theme.StackTextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

private const val STRIP_THUMB_EDGE = 200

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

    var isRefocusMode by remember(activeRecord?.sessionDir?.name) { mutableStateOf(false) }
    var targetPlanePos by remember(activeRecord?.sessionDir?.name) { mutableFloatStateOf(0f) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showRawInfo by remember(activeRecord?.sessionDir?.name) { mutableStateOf(false) }

    var mergedBitmap by remember(activeRecord?.sessionDir?.name) { mutableStateOf<Bitmap?>(null) }
    var focusMapBitmap by remember(activeRecord?.sessionDir?.name) { mutableStateOf<Bitmap?>(null) }
    var cacheTick by remember(activeRecord?.sessionDir?.name) { mutableIntStateOf(0) }
    val planeLruCache = remember(activeRecord?.sessionDir?.name, cacheCapacity) {
        object : LruCache<Int, Bitmap>(cacheCapacity) {
            override fun entryRemoved(
                evicted: Boolean,
                key: Int,
                oldValue: Bitmap,
                newValue: Bitmap?
            ) {
                if (evicted && newValue !== oldValue && !oldValue.isRecycled) {
                    oldValue.recycle()
                }
            }
        }
    }
    val stripThumbs = remember { mutableStateMapOf<String, Bitmap>() }

    var zoomScale by remember(activeRecord?.sessionDir?.name) { mutableFloatStateOf(1f) }
    var panOffset by remember(activeRecord?.sessionDir?.name) { mutableStateOf(Offset.Zero) }
    var tapReticle by remember(activeRecord?.sessionDir?.name) { mutableStateOf<Offset?>(null) }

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
            kotlinx.coroutines.delay(900)
            tapReticle = null
        }
    }

    // Load active session's preview merged image & focus_map.png.
    // On high-mem devices (>= 12 GB), pre-decode ALL aligned planes in parallel for zero-stutter 60-120 fps scrubbing.
    LaunchedEffect(activeRecord?.sessionDir?.absolutePath, previewMaxEdge, deviceTier.isHighMemDevice) {
        val rec = activeRecord ?: return@LaunchedEffect
        val loadedMerged = withContext(Dispatchers.IO) {
            SessionStore.decodeMergedBitmap(rec.mergedFile, rec.metadata.rotationDegrees, previewMaxEdge)
        }
        val loadedMap = withContext(Dispatchers.IO) {
            if (rec.focusMapFile.exists()) {
                BitmapFactory.decodeFile(rec.focusMapFile.absolutePath)
            } else {
                null
            }
        }
        mergedBitmap = loadedMerged
        focusMapBitmap = loadedMap
        if (rec.metadata.frameCount > 0) {
            targetPlanePos = (rec.metadata.frameCount / 2).toFloat()
        }

        if (deviceTier.isHighMemDevice && rec.metadata.frameCount >= 2 && rec.planeFile(0).exists()) {
            val semaphore = Semaphore(deviceTier.workerThreads)
            val decoded = coroutineScope {
                (0 until rec.metadata.frameCount).map { idx ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            if (planeLruCache.get(idx) == null) {
                                val bmp = SessionStore.decodeOrientedBitmap(
                                    rec.planeFile(idx),
                                    rec.metadata.rotationDegrees,
                                    previewMaxEdge
                                )
                                idx to bmp
                            } else {
                                idx to null
                            }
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

    // Standard-RAM fallback: preload adjacent preview planes (i-1, i, i+1) into bounded LruCache when scrubbing
    LaunchedEffect(activeRecord?.sessionDir?.absolutePath, isRefocusMode, floor(animatedPlanePos).toInt(), previewMaxEdge) {
        val rec = activeRecord ?: return@LaunchedEffect
        if (deviceTier.isHighMemDevice || !isRefocusMode || !canRefocus) return@LaunchedEffect
        val center = floor(animatedPlanePos).toInt().coerceIn(0, rec.metadata.frameCount - 1)
        val needed = listOf(center, center + 1, center - 1, center + 2)
            .filter { it in 0 until rec.metadata.frameCount }

        var updated = false
        for (idx in needed) {
            if (planeLruCache.get(idx) == null) {
                val bmp = withContext(Dispatchers.IO) {
                    SessionStore.decodeOrientedBitmap(
                        rec.planeFile(idx),
                        rec.metadata.rotationDegrees,
                        previewMaxEdge
                    )
                }
                if (bmp != null) {
                    planeLruCache.put(idx, bmp)
                    updated = true
                }
            }
        }
        if (updated) cacheTick++
    }

    // Load strip thumbnails lazily
    LaunchedEffect(sessions) {
        for (rec in sessions) {
            val key = rec.sessionDir.absolutePath
            if (!stripThumbs.containsKey(key)) {
                val thumb = withContext(Dispatchers.IO) {
                    SessionStore.decodeMergedBitmap(
                        rec.mergedFile,
                        rec.metadata.rotationDegrees,
                        STRIP_THUMB_EDGE
                    )
                }
                if (thumb != null) stripThumbs[key] = thumb
            }
        }
    }

    // Recycle session bitmaps on session switch / dispose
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

    if (showDeleteConfirm && activeRecord != null) {
        val reclaimLabel = SessionStore.formatSizeMb(activeRecord.sizeBytes)
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = StackSurface,
            title = { Text("Delete Session ($reclaimLabel)?", color = StackTextPrimary) },
            text = {
                Text(
                    buildString {
                        append("Deletes merged photo, aligned focus planes")
                        if (activeRecord.rawCount > 0) {
                            append(", and ${activeRecord.rawCount} full-resolution RAW DNGs")
                        }
                        append(". Reclaims ~$reclaimLabel of storage.")
                    },
                    color = StackTextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirm = false
                        onDeleteSession(activeRecord)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                ) {
                    Text("Delete & Free $reclaimLabel", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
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
        ) {
            // Top bar with disk-size badge
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back to camera",
                        tint = StackTextPrimary
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activeRecord?.metadata?.timestamp ?: "Sessions",
                        style = MaterialTheme.typography.titleSmall,
                        color = StackTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (activeRecord != null) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MiniBadge(activeRecord.badgeLabel, Color(0xFF94A3B8))
                            activeRecord.metadata.lensSummary?.let { lens ->
                                MiniBadge(lens, Color(0xFFFBBF24))
                            }
                            if (activeRecord.metadata.hasHdr) {
                                MiniBadge("HDR", MaterialTheme.colorScheme.secondary)
                            }
                        }
                    }
                }

                if (activeRecord != null) {
                    IconButton(onClick = { shareSession(context, activeRecord) }) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = "Share photo",
                            tint = StackTextPrimary
                        )
                    }
                    IconButton(onClick = { onExportMergedCopy(activeRecord) }) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = "Save copy to gallery",
                            tint = StackTextPrimary
                        )
                    }
                    IconButton(onClick = { showDeleteConfirm = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = "Delete session",
                            tint = Color(0xFFF87171)
                        )
                    }
                }
            }

            // Main zoomable image canvas
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .clipToBounds()
                    .background(StackSurface),
                contentAlignment = Alignment.Center
            ) {
                if (activeRecord == null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("No saved sessions yet", color = StackTextPrimary)
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(onClick = { onOpenSystemGallery(null) }) {
                            Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("System Gallery")
                        }
                    }
                } else {
                    val idxA = floor(animatedPlanePos)
                        .toInt()
                        .coerceIn(0, max(0, activeRecord.metadata.frameCount - 1))
                    val idxB = min(idxA + 1, max(0, activeRecord.metadata.frameCount - 1))
                    val frac = (animatedPlanePos - idxA).coerceIn(0f, 1f)
                    // Read cacheTick so recomposition picks up newly cached planes
                    val bmpA = remember(cacheTick, idxA) { planeLruCache.get(idxA) }
                    val bmpB = remember(cacheTick, idxB) { planeLruCache.get(idxB) }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(activeRecord.sessionDir.absolutePath) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    val newScale = (zoomScale * zoom).coerceIn(1f, 5f)
                                    zoomScale = newScale
                                    panOffset = if (newScale > 1f) {
                                        val maxPanX = (size.width * (newScale - 1f)) / 2f
                                        val maxPanY = (size.height * (newScale - 1f)) / 2f
                                        Offset(
                                            (panOffset.x + pan.x).coerceIn(-maxPanX, maxPanX),
                                            (panOffset.y + pan.y).coerceIn(-maxPanY, maxPanY)
                                        )
                                    } else {
                                        Offset.Zero
                                    }
                                }
                            }
                            .pointerInput(activeRecord.sessionDir.absolutePath, focusMapBitmap, canRefocus) {
                                detectTapGestures(
                                    onDoubleTap = {
                                        zoomScale = if (zoomScale > 1.2f) 1f else 2.5f
                                        panOffset = Offset.Zero
                                    },
                                    onTap = { tapOffset ->
                                        val fmap = focusMapBitmap
                                        if (canRefocus && fmap != null && size.width > 0 && size.height > 0) {
                                            val cx = size.width / 2f
                                            val cy = size.height / 2f
                                            val unzoomedX = (tapOffset.x - cx - panOffset.x) / zoomScale + cx
                                            val unzoomedY = (tapOffset.y - cy - panOffset.y) / zoomScale + cy
                                            val nx = (unzoomedX / size.width).coerceIn(0f, 1f)
                                            val ny = (unzoomedY / size.height).coerceIn(0f, 1f)

                                            val (mapNx, mapNy) = unrotateNormalized(
                                                nx, ny, activeRecord.metadata.rotationDegrees
                                            )
                                            val px = (mapNx * (fmap.width - 1)).toInt().coerceIn(0, fmap.width - 1)
                                            val py = (mapNy * (fmap.height - 1)).toInt().coerceIn(0, fmap.height - 1)
                                            val planeIdx = (fmap.getPixel(px, py) and 0xFF)
                                                .coerceIn(0, activeRecord.metadata.frameCount - 1)

                                            isRefocusMode = true
                                            targetPlanePos = planeIdx.toFloat()
                                            tapReticle = tapOffset
                                        }
                                    }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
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
                            if (isRefocusMode && canRefocus && bmpA != null && !bmpA.isRecycled) {
                                Image(
                                    bitmap = bmpA.asImageBitmap(),
                                    contentDescription = "Refocused plane $idxA",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                                if (bmpB != null && !bmpB.isRecycled && idxB != idxA && frac > 0.01f) {
                                    Image(
                                        bitmap = bmpB.asImageBitmap(),
                                        contentDescription = "Refocused plane $idxB",
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .alpha(frac)
                                    )
                                }
                            } else if (mergedBitmap != null && !mergedBitmap!!.isRecycled) {
                                Image(
                                    bitmap = mergedBitmap!!.asImageBitmap(),
                                    contentDescription = "All-in-focus stacked image",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                            }
                        }

                        tapReticle?.let { pt ->
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                drawCircle(
                                    color = Color(0xFFFFB74D),
                                    radius = 28.dp.toPx(),
                                    center = pt,
                                    style = Stroke(width = 2.dp.toPx())
                                )
                            }
                        }
                    }

                    if (processingState is ProcessingState.Merging) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = Color(0xD90A0B0E),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 12.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(processingState.label, color = StackTextPrimary, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Controls + expandable RAW Info row
            if (activeRecord != null) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = StackSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ModePillButton(
                                text = "All-in-Focus",
                                selected = !isRefocusMode,
                                modifier = Modifier.weight(1f),
                                onClick = { isRefocusMode = false }
                            )
                            ModePillButton(
                                text = "Refocus",
                                selected = isRefocusMode,
                                enabled = canRefocus,
                                modifier = Modifier.weight(1f),
                                onClick = { isRefocusMode = true }
                            )
                        }

                        AnimatedVisibility(visible = isRefocusMode && canRefocus) {
                            val diopters = activeRecord.metadata.diopters
                            val currentIdx = floor(animatedPlanePos).toInt()
                                .coerceIn(0, max(0, diopters.lastIndex))
                            val nextIdx = min(currentIdx + 1, max(0, diopters.lastIndex))
                            val frac = (animatedPlanePos - currentIdx).coerceIn(0f, 1f)
                            val displayDiopter = if (diopters.isNotEmpty()) {
                                diopters[currentIdx] + (diopters[nextIdx] - diopters[currentIdx]) * frac
                            } else {
                                0f
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Near", color = StackTextSecondary, fontSize = 11.sp)
                                    Slider(
                                        value = targetPlanePos,
                                        onValueChange = { targetPlanePos = it },
                                        valueRange = 0f..(activeRecord.metadata.frameCount - 1).toFloat(),
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(horizontal = 6.dp)
                                            .height(30.dp),
                                        colors = SliderDefaults.colors(
                                            thumbColor = MaterialTheme.colorScheme.primary,
                                            activeTrackColor = MaterialTheme.colorScheme.primary,
                                            inactiveTrackColor = StackSurfaceVariant
                                        )
                                    )
                                    Text("Far", color = StackTextSecondary, fontSize = 11.sp)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = String.format(Locale.US, "%.2f D", displayDiopter),
                                        color = StackTextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedButton(
                                        onClick = { onExportFocusRackMp4(activeRecord) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Export Rack MP4", fontSize = 11.sp, maxLines = 1)
                                    }
                                    Button(
                                        onClick = { onExportRefocusedCopy(activeRecord, animatedPlanePos) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.weight(1f),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.primary,
                                            contentColor = MaterialTheme.colorScheme.onPrimary
                                        )
                                    ) {
                                        Text("Export Focus JPG", fontSize = 11.sp, maxLines = 1)
                                    }
                                }
                            }
                        }

                        // Expandable RAW Info row
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { showRawInfo = !showRawInfo }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "RAW Info • ${activeRecord.badgeLabel}",
                                style = MaterialTheme.typography.labelSmall,
                                color = StackTextSecondary
                            )
                            Icon(
                                imageVector = if (showRawInfo) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = "Toggle RAW Info",
                                tint = StackTextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        AnimatedVisibility(visible = showRawInfo) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(StackSurfaceVariant)
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    text = "DNGs: ${activeRecord.rawCount} files" +
                                        if (activeRecord.perRawFrameBytes > 0L) {
                                            " (~${SessionStore.formatSizeMb(activeRecord.perRawFrameBytes)} / frame)"
                                        } else {
                                            ""
                                        },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StackTextPrimary
                                )
                                activeRecord.metadata.timingSummary?.let { timings ->
                                    Text(
                                        text = timings,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                activeRecord.metadata.resolutionSummary?.let { resSummary ->
                                    Text(
                                        text = "Resolution: $resSummary",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = StackTextSecondary
                                    )
                                }
                                Text(
                                    text = "Session size: ${SessionStore.formatSizeMb(activeRecord.sizeBytes)} • All sessions: ${SessionStore.formatSizeMb(totalSessionsSizeBytes)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StackTextSecondary
                                )
                                Text(
                                    text = "Path: ${activeRecord.sessionDir.absolutePath}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StackTextSecondary
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Horizontal session strip with disk size badges + System Gallery button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LazyRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(sessions) { idx, rec ->
                        val isSelected = idx == selectedIndex
                        val thumb = stripThumbs[rec.sessionDir.absolutePath]
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(StackSurfaceVariant)
                                .border(
                                    width = if (isSelected) 2.dp else 1.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else Color(0xFF2B313D),
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .clickable { onSelectSession(idx) },
                            contentAlignment = Alignment.Center
                        ) {
                            if (thumb != null && !thumb.isRecycled) {
                                Image(
                                    bitmap = thumb.asImageBitmap(),
                                    contentDescription = rec.metadata.timestamp,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            Surface(
                                color = Color(0xCC0A0B0E),
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                            ) {
                                Text(
                                    text = if (rec.rawCount > 0) {
                                        "${SessionStore.formatSizeMb(rec.sizeBytes)}•${rec.rawCount}R"
                                    } else {
                                        SessionStore.formatSizeMb(rec.sizeBytes)
                                    },
                                    color = Color.White,
                                    fontSize = 8.sp,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 3.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(
                    onClick = {
                        val uri = activeRecord?.metadata?.mergedUri?.let(Uri::parse)
                        onOpenSystemGallery(uri)
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PhotoLibrary,
                        contentDescription = "System Gallery",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Gallery", fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun MiniBadge(text: String, tint: Color) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = tint.copy(alpha = 0.2f)
    ) {
        Text(
            text = text,
            color = tint,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
        )
    }
}

@Composable
private fun ModePillButton(
    text: String,
    selected: Boolean,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (selected) MaterialTheme.colorScheme.primary else StackSurfaceVariant,
        modifier = modifier
            .alpha(if (enabled) 1f else 0.4f)
            .clip(RoundedCornerShape(50))
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Box(
            modifier = Modifier.padding(vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = text,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.onPrimary else StackTextPrimary
            )
        }
    }
}

private fun unrotateNormalized(nx: Float, ny: Float, rotationDegrees: Int): Pair<Float, Float> {
    return when ((rotationDegrees % 360 + 360) % 360) {
        90 -> Pair(ny, 1f - nx)
        270 -> Pair(1f - ny, nx)
        180 -> Pair(1f - nx, 1f - ny)
        else -> Pair(nx, ny)
    }
}

private fun shareSession(context: android.content.Context, record: SessionRecord) {
    if (!record.mergedFile.exists()) return
    val uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        record.mergedFile
    )
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "image/jpeg"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, "Share StackCam Photo"))
    }
}
