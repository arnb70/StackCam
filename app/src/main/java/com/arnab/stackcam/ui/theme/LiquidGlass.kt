package com.arnab.stackcam.ui.theme

import android.os.Build
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeChild

/**
 * Reusable Liquid Frosted-Glass modifier combining live Gaussian backdrop blur (via Haze
 * on Android 12+), milky luminous frosted tint, top specular sheen, and directional
 * top-left to bottom-right rim highlight.
 */
@Composable
fun Modifier.liquidGlass(
    shape: Shape = RoundedCornerShape(26.dp),
    isInnerLayer: Boolean = false,
    hazeState: HazeState? = null
): Modifier {
    val c = LocalStackColors.current
    val fill = if (isInnerLayer) c.glassInnerFill else c.glassOuterFill
    val topSheen = Brush.verticalGradient(
        colors = listOf(c.light.copy(alpha = if (isInnerLayer) 0.12f else 0.18f), Color.Transparent)
    )
    val rimBrush = Brush.linearGradient(
        colors = listOf(c.glassRimTopLeft, c.light.copy(alpha = 0.18f), c.glassRimBottomRight)
    )
    val hazeStyle = HazeStyle(
        backgroundColor = c.obsidianBg,
        tint = HazeTint(fill),
        blurRadius = 24.dp,
        noiseFactor = 0.02f
    )
    return this
        .clip(shape)
        .then(
            if (hazeState != null) {
                Modifier.hazeChild(state = hazeState, shape = shape, style = hazeStyle)
            } else {
                Modifier
            }
        )
        .background(fill)
        .background(topSheen)
        .border(width = 1.dp, brush = rimBrush, shape = shape)
}

/**
 * Applies OriginOS 7 / Android 12+ native compositor cross-window Gaussian glass blur
 * to floating Dialogs and ModalBottomSheets.
 */
fun applyOriginOsWindowBlur(window: Window?, blurRadiusPx: Int = 48) {
    if (window == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val wm = window.windowManager
    if (wm?.isCrossWindowBlurEnabled == true) {
        window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        window.attributes = window.attributes.apply { blurBehindRadius = blurRadiusPx }
        window.setBackgroundBlurRadius(36)
    }
}
