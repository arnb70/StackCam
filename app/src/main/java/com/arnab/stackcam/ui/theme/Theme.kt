package com.arnab.stackcam.ui.theme

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

enum class StackCamPalette(
    val id: String,
    val displayName: String,
    val deepHex: Long,
    val lightHex: Long,
    val useDeepAsAccent: Boolean = false
) {
    FOREST_LEAF("forest_leaf", "Forest & Leaf", 0xFF064734, 0xFFE0FFC2),
    CHERRY_ALABASTER("cherry_alabaster", "Cherry & Alabaster", 0xFF890149, 0xFFF3F3E7),
    MIDNIGHT_VANILLA("midnight_vanilla", "Midnight Indigo & Vanilla", 0xFF282B4A, 0xFFEEEBDA),
    PLUM_MILK("plum_milk", "Plum & Milk", 0xFF381932, 0xFFFFF3E6),
    ORANGE_MILK("orange_milk", "Orange & Milk", 0xFFEC5E27, 0xFFFDFDF1, useDeepAsAccent = true),
    WINE_SAND("wine_sand", "Wine Red & Light Sand", 0xFF7F011F, 0xFFF5EBD0),
    ROYAL_CREAM("royal_cream", "Royal Blue & Light Cream", 0xFF014BAA, 0xFFF8F3F0);

    companion object {
        private const val PREFS_NAME = "stackcam_prefs"
        private const val KEY_PALETTE_ID = "selected_palette_id"

        fun fromId(id: String?): StackCamPalette =
            entries.firstOrNull { it.id == id } ?: FOREST_LEAF

        fun load(context: Context): StackCamPalette {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return fromId(prefs.getString(KEY_PALETTE_ID, FOREST_LEAF.id))
        }

        fun save(context: Context, palette: StackCamPalette) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_PALETTE_ID, palette.id)
                .apply()
        }
    }
}

data class StackColors(
    val palette: StackCamPalette,
    val deep: Color,
    val light: Color,
    val obsidianBg: Color,
    val glassOuterFill: Color,
    val glassInnerFill: Color,
    val glassRimTopLeft: Color,
    val glassRimBottomRight: Color,
    val accent: Color,
    val onAccent: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val danger: Color = Color(0xFFFF6B6B)
)

fun stackColorsFor(palette: StackCamPalette): StackColors {
    val deep = Color(palette.deepHex)
    val light = Color(palette.lightHex)
    return StackColors(
        palette = palette,
        deep = deep,
        light = light,
        obsidianBg = lerp(Color(0xFF080A09), deep, if (palette.useDeepAsAccent) 0.22f else 0.36f),
        glassOuterFill = lerp(Color(0xFF101513), deep, 0.55f).copy(alpha = 0.62f),
        glassInnerFill = lerp(deep, light, 0.14f).copy(alpha = 0.34f),
        glassRimTopLeft = light.copy(alpha = 0.52f),
        glassRimBottomRight = light.copy(alpha = 0.12f),
        accent = if (palette.useDeepAsAccent) deep else light,
        onAccent = if (palette.useDeepAsAccent) light else deep,
        textPrimary = light,
        textSecondary = light.copy(alpha = 0.72f),
        danger = Color(0xFFFF6B6B)
    )
}

val LocalStackColors = staticCompositionLocalOf { stackColorsFor(StackCamPalette.FOREST_LEAF) }

@Composable
fun StackCamTheme(
    palette: StackCamPalette = StackCamPalette.FOREST_LEAF,
    content: @Composable () -> Unit
) {
    val c = stackColorsFor(palette)
    val colorScheme = darkColorScheme(
        primary = c.accent,
        onPrimary = c.onAccent,
        primaryContainer = c.glassInnerFill,
        onPrimaryContainer = c.textPrimary,
        secondary = c.accent,
        onSecondary = c.onAccent,
        background = c.obsidianBg,
        onBackground = c.textPrimary,
        surface = c.glassOuterFill,
        onSurface = c.textPrimary,
        surfaceVariant = c.glassInnerFill,
        onSurfaceVariant = c.textSecondary,
        error = c.danger,
        onError = Color(0xFF1A0606)
    )

    CompositionLocalProvider(LocalStackColors provides c) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content
        )
    }
}
