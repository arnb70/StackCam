package com.arnab.stackcam.ui.theme

import android.app.Activity
import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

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
    val isDark: Boolean,
    val deep: Color,
    val light: Color,
    val obsidianBg: Color,
    val surfaceCard: Color,
    val surfaceInner: Color,
    val trackWell: Color,
    val buttonSurface: Color,
    val accent: Color,
    val onAccent: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val surfaceBorder: Color,
    val hudBackdrop: Color,
    val hudText: Color,
    val danger: Color = Color(0xFFFF6B6B)
)

fun buildStackColors(palette: StackCamPalette, isDark: Boolean): StackColors {
    val deep = Color(palette.deepHex)
    val light = Color(palette.lightHex)
    return if (isDark) {
        StackColors(
            isDark = true,
            deep = deep,
            light = light,
            obsidianBg = lerp(Color(0xFF060E0B), deep, if (palette.useDeepAsAccent) 0.22f else 0.32f),
            surfaceCard = lerp(Color(0xFF0B1813), deep, if (palette.useDeepAsAccent) 0.30f else 0.56f),
            surfaceInner = lerp(Color(0xFF07110E), deep, if (palette.useDeepAsAccent) 0.20f else 0.40f),
            trackWell = lerp(Color(0xFF040A08), deep, 0.22f),
            buttonSurface = lerp(Color(0xFF12231D), deep, if (palette.useDeepAsAccent) 0.36f else 0.72f),
            accent = if (palette.useDeepAsAccent) deep else light,
            onAccent = if (palette.useDeepAsAccent) light else deep,
            textPrimary = light,
            textSecondary = light.copy(alpha = 0.68f),
            surfaceBorder = light.copy(alpha = 0.14f),
            hudBackdrop = Color(0xCC0A1612),
            hudText = light
        )
    } else {
        StackColors(
            isDark = false,
            deep = deep,
            light = light,
            obsidianBg = lerp(Color(0xFFF5F7F2), light, 0.72f),
            surfaceCard = lerp(Color.White, light, 0.42f),
            surfaceInner = lerp(light, deep, 0.08f),
            trackWell = lerp(light, deep, 0.18f),
            buttonSurface = lerp(Color.White, light, 0.22f),
            accent = deep,
            onAccent = light,
            textPrimary = deep,
            textSecondary = deep.copy(alpha = 0.68f),
            surfaceBorder = deep.copy(alpha = 0.16f),
            hudBackdrop = Color(0xCC0A1612),
            hudText = light
        )
    }
}

val LocalStackColors = staticCompositionLocalOf {
    buildStackColors(StackCamPalette.FOREST_LEAF, isDark = true)
}

@Composable
fun StackCamTheme(
    palette: StackCamPalette = StackCamPalette.FOREST_LEAF,
    content: @Composable () -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val colors = buildStackColors(palette, isDark)
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !isDark
            controller.isAppearanceLightNavigationBars = !isDark
        }
    }

    val colorScheme = if (isDark) {
        darkColorScheme(
            primary = colors.accent,
            onPrimary = colors.onAccent,
            background = colors.obsidianBg,
            onBackground = colors.textPrimary,
            surface = colors.surfaceCard,
            onSurface = colors.textPrimary,
            surfaceVariant = colors.surfaceInner,
            onSurfaceVariant = colors.textSecondary
        )
    } else {
        lightColorScheme(
            primary = colors.accent,
            onPrimary = colors.onAccent,
            background = colors.obsidianBg,
            onBackground = colors.textPrimary,
            surface = colors.surfaceCard,
            onSurface = colors.textPrimary,
            surfaceVariant = colors.surfaceInner,
            onSurfaceVariant = colors.textSecondary
        )
    }

    CompositionLocalProvider(LocalStackColors provides colors) {
        MaterialTheme(colorScheme = colorScheme, content = content)
    }
}
