package com.arnab.stackcam.ui.theme

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun TactilePillButton(
    text: String,
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = 32.dp,
    fontSize: TextUnit = 12.sp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp)
) {
    val c = LocalStackColors.current
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(if (isPressed) 0.95f else 1f, label = "pillScale")
    val elevation by animateDpAsState(if (isPressed) 1.dp else 5.dp, label = "pillElev")
    val shape = RoundedCornerShape(50)

    val fill = if (isActive) c.accent else c.buttonSurface
    val sheen = Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = if (isActive) 0.20f else 0.09f),
            Color.Transparent,
            Color.Black.copy(alpha = 0.14f)
        )
    )
    val bevel = Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = if (c.isDark) (if (isActive) 0.55f else 0.28f) else 0.90f),
            Color.Black.copy(alpha = if (c.isDark) 0.52f else 0.22f)
        )
    )

    Box(
        modifier = modifier
            .height(height)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationY = if (isPressed) 2f else 0f
                alpha = if (enabled) 1f else 0.45f
            }
            .shadow(
                elevation = elevation,
                shape = shape,
                ambientColor = Color.Black.copy(alpha = if (c.isDark) 0.65f else 0.22f),
                spotColor = Color.Black.copy(alpha = if (c.isDark) 0.80f else 0.30f)
            )
            .clip(shape)
            .background(fill)
            .background(sheen)
            .border(1.dp, bevel, shape)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .padding(contentPadding),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (isActive) c.onAccent else c.textPrimary,
            fontSize = fontSize,
            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
fun TactileCircleButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    isActive: Boolean = false,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val c = LocalStackColors.current
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(if (isPressed) 0.94f else 1f, label = "circleScale")
    val elevation by animateDpAsState(if (isPressed) 1.dp else 5.dp, label = "circleElev")

    val fill = if (isActive) c.accent else c.buttonSurface
    val sheen = Brush.verticalGradient(
        listOf(Color.White.copy(alpha = 0.12f), Color.Transparent, Color.Black.copy(alpha = 0.16f))
    )
    val bevel = Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = if (c.isDark) 0.32f else 0.90f),
            Color.Black.copy(alpha = if (c.isDark) 0.55f else 0.22f)
        )
    )

    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationY = if (isPressed) 2f else 0f
                alpha = if (enabled) 1f else 0.45f
            }
            .shadow(
                elevation = elevation,
                shape = CircleShape,
                ambientColor = Color.Black.copy(alpha = if (c.isDark) 0.65f else 0.22f),
                spotColor = Color.Black.copy(alpha = if (c.isDark) 0.80f else 0.30f)
            )
            .clip(CircleShape)
            .background(fill)
            .background(sheen)
            .border(1.dp, bevel, CircleShape)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
fun TactileSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val c = LocalStackColors.current
    val haptic = LocalHapticFeedback.current
    val thumbBias by animateFloatAsState(if (checked) 1f else 0f, label = "switchBias")

    Box(
        modifier = modifier
            .width(46.dp)
            .height(26.dp)
            .clip(RoundedCornerShape(50))
            .background(if (checked) c.buttonSurface else c.trackWell)
            .border(1.dp, c.surfaceBorder, RoundedCornerShape(50))
            .clickable(enabled = enabled) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(!checked)
            }
            .padding(3.dp)
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val radius = size.height / 2f
            val cx = radius + thumbBias * (size.width - radius * 2f)
            drawCircle(
                color = Color.Black.copy(alpha = 0.35f),
                radius = radius,
                center = Offset(cx, radius + 1.5f)
            )
            drawCircle(
                color = if (checked) c.accent else c.textSecondary,
                radius = radius,
                center = Offset(cx, radius)
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.35f),
                radius = radius - 0.8f,
                center = Offset(cx, radius),
                style = Stroke(width = 1f)
            )
        }
    }
}
