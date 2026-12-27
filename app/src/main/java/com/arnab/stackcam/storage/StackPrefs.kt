package com.arnab.stackcam.storage

import android.content.Context

data class StackSettings(
    val hapticsEnabled: Boolean = true,
    val autoDropSourceRaws: Boolean = false,
    val maxRawCacheGb: Int = 5,          // 2, 5, 10, or 0 = Off
    val autoCompactDays: Int = 14,       // 0 = Off, 7, 14, 30
    val peakingSensitivity: Int = 1,     // 0 = Low, 1 = Med, 2 = High
    val showGrid: Boolean = true,
    val showHorizon: Boolean = true,
    val showHistogram: Boolean = true,
    val aiMergeEnabled: Boolean = false
)

object StackPrefs {
    private const val PREFS_NAME = "stackcam_prefs"
    private const val KEY_HAPTICS = "haptics_enabled"
    private const val KEY_AUTO_DROP_RAWS = "auto_drop_source_raws"
    private const val KEY_MAX_RAW_GB = "max_raw_cache_gb"
    private const val KEY_AUTO_COMPACT_DAYS = "auto_compact_days"
    private const val KEY_PEAKING_SENS = "peaking_sensitivity"
    private const val KEY_SHOW_GRID = "show_grid"
    private const val KEY_SHOW_HORIZON = "show_horizon"
    private const val KEY_SHOW_HISTOGRAM = "show_histogram"
    private const val KEY_AI_MERGE = "ai_merge_enabled"

    fun load(context: Context): StackSettings {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return StackSettings(
            hapticsEnabled = p.getBoolean(KEY_HAPTICS, true),
            autoDropSourceRaws = p.getBoolean(KEY_AUTO_DROP_RAWS, false),
            maxRawCacheGb = p.getInt(KEY_MAX_RAW_GB, 5),
            autoCompactDays = p.getInt(KEY_AUTO_COMPACT_DAYS, 14),
            peakingSensitivity = p.getInt(KEY_PEAKING_SENS, 1).coerceIn(0, 2),
            showGrid = p.getBoolean(KEY_SHOW_GRID, true),
            showHorizon = p.getBoolean(KEY_SHOW_HORIZON, true),
            showHistogram = p.getBoolean(KEY_SHOW_HISTOGRAM, true),
            aiMergeEnabled = p.getBoolean(KEY_AI_MERGE, false)
        )
    }

    fun save(context: Context, s: StackSettings) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HAPTICS, s.hapticsEnabled)
            .putBoolean(KEY_AUTO_DROP_RAWS, s.autoDropSourceRaws)
            .putInt(KEY_MAX_RAW_GB, s.maxRawCacheGb)
            .putInt(KEY_AUTO_COMPACT_DAYS, s.autoCompactDays)
            .putInt(KEY_PEAKING_SENS, s.peakingSensitivity)
            .putBoolean(KEY_SHOW_GRID, s.showGrid)
            .putBoolean(KEY_SHOW_HORIZON, s.showHorizon)
            .putBoolean(KEY_SHOW_HISTOGRAM, s.showHistogram)
            .putBoolean(KEY_AI_MERGE, s.aiMergeEnabled)
            .apply()
    }
}
