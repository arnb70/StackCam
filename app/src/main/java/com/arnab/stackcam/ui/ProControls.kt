package com.arnab.stackcam.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arnab.stackcam.ui.theme.LocalStackColors
import com.arnab.stackcam.ui.theme.TactilePillButton
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private fun formatDiopterDistance(diopter: Float): String {
    if (diopter < 0.1f) return "∞"
    val cm = (100f / diopter).roundToInt()
    return if (cm >= 100) String.format(Locale.US, "%.1f m", cm / 100f) else "$cm cm"
}

@Composable
fun KnurledFocusRangeSlider(
    nearDiopter: Float,
    farDiopter: Float,
    maxDiopter: Float,
    enabled: Boolean,
    onNearChange: (Float) -> Unit,
    onFarChange: (Float) -> Unit,
    onDragStateChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val c = LocalStackColors.current
    val haptics = LocalStackHaptics.current
    val safeMax = maxDiopter.coerceAtLeast(0.1f)
    val nearFrac = (1f - (nearDiopter.coerceIn(0f, safeMax) / safeMax)).coerceIn(0f, 1f)
    val farFrac = (1f - (farDiopter.coerceIn(0f, safeMax) / safeMax)).coerceIn(0f, 1f)
    var activeThumb by remember { mutableIntStateOf(0) }

    val currentNear by rememberUpdatedState(nearDiopter)
    val currentFar by rememberUpdatedState(farDiopter)
    val currentMax by rememberUpdatedState(safeMax)
    val currentOnNear by rememberUpdatedState(onNearChange)
    val currentOnFar by rememberUpdatedState(onFarChange)
    val currentOnDragState by rememberUpdatedState(onDragStateChange)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.surfaceInner)
            .border(1.dp, c.surfaceBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = c.textPrimary, fontWeight = FontWeight.SemiBold)) {
                        append(String.format(Locale.US, "%.1f D ", nearDiopter))
                    }
                    withStyle(SpanStyle(color = c.textSecondary, fontWeight = FontWeight.Normal)) {
                        append("(${formatDiopterDistance(nearDiopter)})")
                    }
                },
                style = TextStyle(fontSize = 13.sp, fontFeatureSettings = "tnum")
            )
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = c.textPrimary, fontWeight = FontWeight.SemiBold)) {
                        append(String.format(Locale.US, "%.1f D ", farDiopter))
                    }
                    withStyle(SpanStyle(color = c.textSecondary, fontWeight = FontWeight.Normal)) {
                        append("(${formatDiopterDistance(farDiopter)})")
                    }
                },
                style = TextStyle(fontSize = 13.sp, fontFeatureSettings = "tnum")
            )
        }

        Spacer(modifier = Modifier.height(2.dp))

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()

                        val pad = 12.dp.toPx()
                        val usable = (size.width - pad * 2f).coerceAtLeast(1f)
                        fun xToFrac(x: Float): Float = ((x - pad) / usable).coerceIn(0f, 1f)

                        val downFrac = xToFrac(down.position.x)
                        val curNearFrac = (1f - (currentNear.coerceIn(0f, currentMax) / currentMax)).coerceIn(0f, 1f)
                        val curFarFrac = (1f - (currentFar.coerceIn(0f, currentMax) / currentMax)).coerceIn(0f, 1f)

                        val thumb = when {
                            abs(curNearFrac - curFarFrac) < 0.02f -> if (downFrac <= curNearFrac) 1 else 2
                            abs(downFrac - curNearFrac) <= abs(downFrac - curFarFrac) -> 1
                            else -> 2
                        }
                        activeThumb = thumb
                        currentOnDragState(true)
                        haptics.detentTick()
                        var lastStepBucket = ((if (thumb == 1) currentNear else currentFar) * 4f).roundToInt()
                        var hitEndStop = false

                        fun applyX(x: Float) {
                            val rawD = ((1f - xToFrac(x)) * currentMax).coerceIn(0f, currentMax)
                            val clamped = if (thumb == 1) rawD.coerceAtLeast(currentFar) else rawD.coerceAtMost(currentNear)
                            val atEdge = clamped <= 0.01f || clamped >= currentMax - 0.01f || abs(currentNear - currentFar) < 0.05f
                            val bucket = (clamped * 4f).roundToInt()
                            if (atEdge && !hitEndStop) {
                                hitEndStop = true
                                haptics.endStopThud()
                            } else if (!atEdge) {
                                hitEndStop = false
                                if (bucket != lastStepBucket) {
                                    lastStepBucket = bucket
                                    haptics.detentTick()
                                }
                            }
                            if (thumb == 1) {
                                currentOnNear(clamped)
                            } else {
                                currentOnFar(clamped)
                            }
                        }

                        applyX(down.position.x)

                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                            applyX(change.position.x)
                        }
                        activeThumb = 0
                        currentOnDragState(false)
                    }
                }
        ) {
            val pad = 12.dp.toPx()
            val cy = size.height / 2f
            val trackStart = pad
            val trackEnd = size.width - pad
            val usable = (trackEnd - trackStart).coerceAtLeast(1f)

            val tickCount = 44
            for (i in 0..tickCount) {
                val tx = trackStart + (i.toFloat() / tickCount) * usable
                val isMajor = (i % 4 == 0)
                val halfH = if (isMajor) 5.5.dp.toPx() else 3.dp.toPx()
                drawLine(
                    color = c.textSecondary.copy(alpha = if (isMajor) 0.36f else 0.18f),
                    start = Offset(tx, cy - halfH),
                    end = Offset(tx, cy + halfH),
                    strokeWidth = if (isMajor) 1.2.dp.toPx() else 0.9.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            val xNear = trackStart + nearFrac * usable
            val xFar = trackStart + farFrac * usable
            drawLine(
                color = c.accent,
                start = Offset(minOf(xNear, xFar), cy),
                end = Offset(maxOf(xNear, xFar), cy),
                strokeWidth = 3.dp.toPx(),
                cap = StrokeCap.Round
            )

            val thumbR = 11.dp.toPx()
            listOf(Pair(1, xNear), Pair(2, xFar)).forEach { (id, cx) ->
                val r = if (activeThumb == id) thumbR * 1.08f else thumbR
                drawCircle(Color.Black.copy(alpha = 0.45f), r, Offset(cx, cy + 2.dp.toPx()))
                drawCircle(c.buttonSurface, r, Offset(cx, cy))
                drawCircle(
                    brush = Brush.verticalGradient(
                        listOf(c.textPrimary.copy(alpha = 0.42f), Color.Black.copy(alpha = 0.55f))
                    ),
                    radius = r - 0.6.dp.toPx(),
                    center = Offset(cx, cy),
                    style = Stroke(width = 1.2.dp.toPx())
                )
                val gripH = 4.5.dp.toPx()
                val gripGap = 3.dp.toPx()
                listOf(-gripGap, 0f, gripGap).forEach { dx ->
                    drawLine(
                        color = c.textSecondary.copy(alpha = 0.65f),
                        start = Offset(cx + dx, cy - gripH),
                        end = Offset(cx + dx, cy + gripH),
                        strokeWidth = 1.1.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }
        }
    }
}

@Composable
fun DottedFramesSlider(
    frameCount: Int,
    recommendedCount: Int,
    enabled: Boolean,
    onFrameCountChange: (Int) -> Unit,
    onAutoClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalStackColors.current
    val haptics = LocalStackHaptics.current
    val minFrames = 3
    val maxFrames = 15
    val totalSteps = maxFrames - minFrames

    val currentFrameCount by rememberUpdatedState(frameCount)
    val currentOnFrameChange by rememberUpdatedState(onFrameCountChange)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.surfaceInner)
            .border(1.dp, c.surfaceBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Frames", color = c.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        TactilePillButton(
            text = "Auto ($recommendedCount)",
            isActive = frameCount == recommendedCount,
            onClick = onAutoClick,
            enabled = enabled,
            height = 26.dp,
            fontSize = 11.sp
        )
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(32.dp)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()

                        val pad = 10.dp.toPx()
                        val usable = (size.width - pad * 2f).coerceAtLeast(1f)

                        fun applyX(x: Float) {
                            val idx = (((x - pad) / usable).coerceIn(0f, 1f) * totalSteps).roundToInt()
                            val next = (minFrames + idx).coerceIn(minFrames, maxFrames)
                            if (next != currentFrameCount) {
                                if (next == minFrames || next == maxFrames) haptics.endStopThud() else haptics.detentTick()
                                currentOnFrameChange(next)
                            }
                        }

                        applyX(down.position.x)

                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                            applyX(change.position.x)
                        }
                    }
                }
        ) {
            val pad = 10.dp.toPx()
            val cy = size.height / 2f
            val trackH = 14.dp.toPx()
            val usable = (size.width - pad * 2f).coerceAtLeast(1f)

            drawRoundRect(
                color = c.trackWell,
                topLeft = Offset(0f, cy - trackH / 2f),
                size = Size(size.width, trackH),
                cornerRadius = CornerRadius(trackH / 2f, trackH / 2f)
            )
            drawRoundRect(
                color = c.surfaceBorder,
                topLeft = Offset(0f, cy - trackH / 2f),
                size = Size(size.width, trackH),
                cornerRadius = CornerRadius(trackH / 2f, trackH / 2f),
                style = Stroke(width = 1.dp.toPx())
            )

            val selectedIdx = (frameCount - minFrames).coerceIn(0, totalSteps)
            for (i in 0..totalSteps) {
                val dx = pad + (i.toFloat() / totalSteps) * usable
                drawCircle(
                    color = if (i <= selectedIdx) c.accent else c.textSecondary.copy(alpha = 0.45f),
                    radius = 2.dp.toPx(),
                    center = Offset(dx, cy)
                )
            }

            val thumbX = pad + (selectedIdx.toFloat() / totalSteps) * usable
            val thumbR = 7.5.dp.toPx()
            drawCircle(Color.Black.copy(alpha = 0.45f), thumbR, Offset(thumbX, cy + 1.5.dp.toPx()))
            drawCircle(c.accent, thumbR, Offset(thumbX, cy))
            drawCircle(
                color = Color.White.copy(alpha = 0.45f),
                radius = thumbR - 0.6.dp.toPx(),
                center = Offset(thumbX, cy),
                style = Stroke(width = 1.dp.toPx())
            )
        }
        Text(
            text = "$frameCount",
            color = c.textPrimary,
            style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
            modifier = Modifier.width(22.dp)
        )
    }
}

@Composable
fun PhysicalShutterButton(
    enabled: Boolean,
    isBusy: Boolean,
    captureProgress: Float?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalStackColors.current
    val haptics = LocalStackHaptics.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val discScale by animateFloatAsState(if (isPressed) 0.90f else 1f, label = "shutterDisc")

    val infinite = rememberInfiniteTransition(label = "mergeSpin")
    val spinAngle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart),
        label = "spin"
    )

    Box(
        modifier = modifier
            .size(78.dp)
            .shadow(6.dp, CircleShape, ambientColor = Color.Black.copy(0.7f), spotColor = Color.Black.copy(0.85f))
            .clip(CircleShape)
            .clickable(
                enabled = enabled && !isBusy,
                interactionSource = interactionSource,
                indication = null
            ) {
                haptics.shutterPress()
                onClick()
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(78.dp)) {
            val rOuter = size.minDimension / 2f
            val center = Offset(rOuter, rOuter)

            drawCircle(c.buttonSurface, rOuter, center)
            drawCircle(
                brush = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = if (c.isDark) 0.35f else 0.90f), Color.Black.copy(alpha = 0.55f))
                ),
                radius = rOuter - 1.dp.toPx(),
                center = center,
                style = Stroke(width = 1.6.dp.toPx())
            )

            val rWell = 33.dp.toPx()
            drawCircle(c.obsidianBg, rWell, center)

            val rArc = 29.5.dp.toPx()
            val arcTopLeft = Offset(center.x - rArc, center.y - rArc)
            val arcSize = Size(rArc * 2f, rArc * 2f)
            drawCircle(c.textSecondary.copy(alpha = 0.18f), rArc, center, style = Stroke(width = 2.dp.toPx()))
            when {
                captureProgress != null -> drawArc(
                    color = c.accent,
                    startAngle = -90f,
                    sweepAngle = (captureProgress.coerceIn(0f, 1f) * 360f).coerceAtLeast(18f),
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
                )
                isBusy -> drawArc(
                    color = c.accent,
                    startAngle = spinAngle,
                    sweepAngle = 110f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
                )
                else -> drawArc(
                    color = c.accent.copy(alpha = 0.85f),
                    startAngle = -75f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            val rDisc = 24.5.dp.toPx() * discScale
            drawCircle(Color.Black.copy(alpha = 0.45f), rDisc, Offset(center.x, center.y + 2.dp.toPx()))
            drawCircle(c.accent, rDisc, center)
            drawCircle(
                brush = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.30f), Color.Transparent, Color.Black.copy(alpha = 0.12f))
                ),
                radius = rDisc,
                center = center
            )
        }
    }
}

@Composable
fun RefocusBracketSlider(
    startIdx: Int,
    endIdx: Int,
    frameCount: Int,
    diopters: List<Float>,
    onRangeChange: (start: Int, end: Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalStackColors.current
    val haptics = LocalStackHaptics.current
    val maxIdx = (frameCount - 1).coerceAtLeast(1)
    val safeStart = startIdx.coerceIn(0, maxIdx)
    val safeEnd = endIdx.coerceIn(safeStart, maxIdx)
    val startFrac = safeStart.toFloat() / maxIdx.toFloat()
    val endFrac = safeEnd.toFloat() / maxIdx.toFloat()
    var activeThumb by remember { mutableIntStateOf(0) }

    val curStart by rememberUpdatedState(safeStart)
    val curEnd by rememberUpdatedState(safeEnd)
    val curMaxIdx by rememberUpdatedState(maxIdx)
    val curOnChange by rememberUpdatedState(onRangeChange)

    val startD = diopters.getOrElse(safeStart) { 0f }
    val endD = diopters.getOrElse(safeEnd) { startD }
    val spanCount = (safeEnd - safeStart + 1).coerceAtLeast(1)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.surfaceInner)
            .border(1.dp, c.surfaceBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (safeStart == safeEnd) {
                    String.format(Locale.US, "%.2f D (%s) • 1 frame", startD, formatDiopterDistance(startD))
                } else {
                    String.format(
                        Locale.US,
                        "Near %.1f D (%s) → Far %.1f D (%s) • %d frames",
                        maxOf(startD, endD),
                        formatDiopterDistance(maxOf(startD, endD)),
                        minOf(startD, endD),
                        formatDiopterDistance(minOf(startD, endD)),
                        spanCount
                    )
                },
                style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                color = c.textPrimary
            )
        }

        Spacer(modifier = Modifier.height(2.dp))

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .pointerInput(frameCount) {
                    if (frameCount <= 1) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()

                        val pad = 12.dp.toPx()
                        val usable = (size.width - pad * 2f).coerceAtLeast(1f)
                        fun xToIdx(x: Float): Int =
                            (((x - pad) / usable).coerceIn(0f, 1f) * curMaxIdx).roundToInt().coerceIn(0, curMaxIdx)

                        val downIdx = xToIdx(down.position.x)
                        val thumb = when {
                            curStart == curEnd -> if (downIdx <= curStart) 1 else 2
                            abs(downIdx - curStart) <= abs(downIdx - curEnd) -> 1
                            else -> 2
                        }
                        activeThumb = thumb
                        var lastEmitted = if (thumb == 1) curStart else curEnd

                        fun applyX(x: Float) {
                            val idx = xToIdx(x)
                            val nextStart = if (thumb == 1) idx.coerceAtMost(curEnd) else curStart
                            val nextEnd = if (thumb == 2) idx.coerceAtLeast(curStart) else curEnd
                            val activeVal = if (thumb == 1) nextStart else nextEnd
                            if (activeVal != lastEmitted) {
                                lastEmitted = activeVal
                                if (activeVal == 0 || activeVal == curMaxIdx || nextStart == nextEnd) {
                                    haptics.endStopThud()
                                } else {
                                    haptics.detentTick()
                                }
                                curOnChange(nextStart, nextEnd)
                            }
                        }

                        applyX(down.position.x)

                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                            applyX(change.position.x)
                        }
                        activeThumb = 0
                    }
                }
        ) {
            val pad = 12.dp.toPx()
            val cy = size.height / 2f
            val trackStart = pad
            val trackEnd = size.width - pad
            val usable = (trackEnd - trackStart).coerceAtLeast(1f)

            drawLine(
                color = c.trackWell,
                start = Offset(trackStart, cy),
                end = Offset(trackEnd, cy),
                strokeWidth = 4.dp.toPx(),
                cap = StrokeCap.Round
            )
            for (i in 0..maxIdx) {
                val tx = trackStart + (i.toFloat() / maxIdx) * usable
                drawCircle(
                    color = if (i in safeStart..safeEnd) c.accent else c.textSecondary.copy(alpha = 0.4f),
                    radius = 2.2.dp.toPx(),
                    center = Offset(tx, cy)
                )
            }

            val xS = trackStart + startFrac * usable
            val xE = trackStart + endFrac * usable
            if (safeStart < safeEnd) {
                drawLine(
                    color = c.accent,
                    start = Offset(xS, cy),
                    end = Offset(xE, cy),
                    strokeWidth = 3.5.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            val thumbR = 11.dp.toPx()
            val thumbs = if (safeStart == safeEnd) listOf(Pair(1, xS)) else listOf(Pair(1, xS), Pair(2, xE))
            thumbs.forEach { (id, cx) ->
                val r = if (activeThumb == id) thumbR * 1.08f else thumbR
                drawCircle(Color.Black.copy(alpha = 0.45f), r, Offset(cx, cy + 2.dp.toPx()))
                drawCircle(c.buttonSurface, r, Offset(cx, cy))
                drawCircle(
                    brush = Brush.verticalGradient(
                        listOf(c.textPrimary.copy(alpha = 0.42f), Color.Black.copy(alpha = 0.55f))
                    ),
                    radius = r - 0.6.dp.toPx(),
                    center = Offset(cx, cy),
                    style = Stroke(width = 1.2.dp.toPx())
                )
                val gripH = 4.5.dp.toPx()
                val gripGap = 3.dp.toPx()
                listOf(-gripGap, 0f, gripGap).forEach { dx ->
                    drawLine(
                        color = c.textSecondary.copy(alpha = 0.65f),
                        start = Offset(cx + dx, cy - gripH),
                        end = Offset(cx + dx, cy + gripH),
                        strokeWidth = 1.1.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }
        }
    }
}

@Composable
fun SplitCircleThemeIcon(color: Color, modifier: Modifier = Modifier.size(22.dp)) {
    Canvas(modifier = modifier) {
        val r = size.minDimension / 2f
        val stroke = 2.dp.toPx()
        drawCircle(color = color, radius = r - stroke / 2f, style = Stroke(width = stroke))
        drawArc(
            color = color,
            startAngle = -90f,
            sweepAngle = 180f,
            useCenter = true,
            topLeft = Offset(stroke / 2f, stroke / 2f),
            size = Size(size.width - stroke, size.height - stroke)
        )
    }
}
