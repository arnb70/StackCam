package com.arnab.stackcam.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val StackObsidian = Color(0xFF0A0B0E)
val StackSurface = Color(0xFF14171D)
val StackSurfaceVariant = Color(0xFF1F242E)
val StackAccent = Color(0xFFFFB74D)
val StackAccentMuted = Color(0xFF3E2D18)
val StackCyan = Color(0xFF4DD0E1)
val StackTextPrimary = Color(0xFFF3F5F8)
val StackTextSecondary = Color(0xFF9AA3B2)

private val StackCamDarkColorScheme = darkColorScheme(
    primary = StackAccent,
    onPrimary = Color(0xFF1A1205),
    primaryContainer = StackAccentMuted,
    onPrimaryContainer = StackAccent,
    secondary = StackCyan,
    onSecondary = Color(0xFF071E22),
    background = StackObsidian,
    onBackground = StackTextPrimary,
    surface = StackSurface,
    onSurface = StackTextPrimary,
    surfaceVariant = StackSurfaceVariant,
    onSurfaceVariant = StackTextSecondary
)

@Composable
fun StackCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = StackCamDarkColorScheme,
        content = content
    )
}
