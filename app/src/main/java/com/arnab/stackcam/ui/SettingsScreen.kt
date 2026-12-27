package com.arnab.stackcam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arnab.stackcam.BuildConfig
import com.arnab.stackcam.StackUiState
import com.arnab.stackcam.storage.SessionStore
import com.arnab.stackcam.storage.StorageBreakdown
import com.arnab.stackcam.ui.theme.LocalStackColors
import com.arnab.stackcam.ui.theme.StackCamPalette
import com.arnab.stackcam.ui.theme.TactileCircleButton
import com.arnab.stackcam.ui.theme.TactilePillButton
import com.arnab.stackcam.ui.theme.TactileSwitch
import com.arnab.stackcam.util.CrashLogger
import java.util.Locale

@Composable
fun SettingsScreen(
    uiState: StackUiState,
    storageBreakdown: StorageBreakdown,
    onBack: () -> Unit,
    onSelectPalette: (StackCamPalette) -> Unit,
    onToggleAiMerge: (Boolean) -> Unit,
    onToggleGrid: (Boolean) -> Unit,
    onToggleHorizon: (Boolean) -> Unit,
    onToggleHistogram: (Boolean) -> Unit,
    onPeakingSensitivityChange: (Int) -> Unit,
    onHapticsEnabledChange: (Boolean) -> Unit,
    onAutoDropSourceRawsChange: (Boolean) -> Unit,
    onMaxRawCacheGbChange: (Int) -> Unit,
    onAutoCompactDaysChange: (Int) -> Unit,
    onCompactAllUnstarred: () -> Unit,
    onCaptureDarkFrame: () -> Unit,
    onToggleDarkFrameSubtraction: (Boolean) -> Unit
) {
    val c = LocalStackColors.current
    val haptics = LocalStackHaptics.current
    val ctx = LocalContext.current
    var crashSummary by remember { mutableStateOf(CrashLogger.getLatestCrashSummary(ctx)) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.obsidianBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TactileCircleButton(onClick = onBack, size = 34.dp) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = c.textPrimary, modifier = Modifier.size(18.dp))
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Settings",
                    style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = c.textPrimary)
                )
                Text(
                    text = "StackCam ${BuildConfig.VERSION_NAME}",
                    style = TextStyle(fontSize = 11.sp, fontFeatureSettings = "tnum", color = c.textSecondary)
                )
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Appearance & Theme
            SettingsSectionCard("Appearance & Theme") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    StackCamPalette.entries.forEach { pal ->
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable {
                                    haptics.buttonClick()
                                    onSelectPalette(pal)
                                }
                                .padding(2.dp)
                        ) {
                            SplitSwatchCircle(pal, size = 32.dp, isActive = pal == uiState.selectedPalette)
                        }
                    }
                }
                Text(
                    text = uiState.selectedPalette.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = c.accent
                )
                SettingsKVRow("Theme Mode", "System Day / Night (Automatic)")
            }

            // 2. Camera & Viewfinder
            SettingsSectionCard("Camera & Viewfinder") {
                SettingsSwitchRow("AI Merge / Sensor Fusion", uiState.isAiMergeEnabled, onToggleAiMerge)
                SettingsSwitchRow("Horizon Level Line", uiState.showHorizon, onToggleHorizon)
                SettingsSwitchRow("Rule-of-Thirds Grid", uiState.showGrid, onToggleGrid)
                SettingsSwitchRow("Live Histogram", uiState.showHistogram, onToggleHistogram)

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Focus Peaking Sensitivity", style = MaterialTheme.typography.bodySmall, color = c.textPrimary)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0 to "Low", 1 to "Med", 2 to "High").forEach { (valInt, label) ->
                            TactilePillButton(
                                text = label,
                                isActive = uiState.peakingSensitivity == valInt,
                                height = 30.dp,
                                fontSize = 11.sp,
                                modifier = Modifier.weight(1f),
                                onClick = { onPeakingSensitivityChange(valInt) }
                            )
                        }
                    }
                }

                SettingsSwitchRow("Tactile Haptics", uiState.hapticsEnabled, onHapticsEnabledChange)
            }

            // 3. RAW & Storage Management
            SettingsSectionCard("RAW & Storage Management") {
                Text(
                    text = String.format(
                        Locale.US,
                        "Total: %s • RAW: %s • Refocus/HEIF: %s",
                        SessionStore.formatSizeMb(storageBreakdown.totalBytes),
                        SessionStore.formatSizeMb(storageBreakdown.rawBytes),
                        SessionStore.formatSizeMb(storageBreakdown.jpgRefocusBytes)
                    ),
                    style = TextStyle(fontSize = 11.sp, fontFeatureSettings = "tnum", fontWeight = FontWeight.Medium),
                    color = c.accent
                )
                SettingsSwitchRow("Auto-drop source RAWs after merge", uiState.autoDropSourceRaws, onAutoDropSourceRawsChange)

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Max RAW Cache Limit", style = MaterialTheme.typography.bodySmall, color = c.textPrimary)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(2 to "2 GB", 5 to "5 GB", 10 to "10 GB", 0 to "Off").forEach { (gb, label) ->
                            TactilePillButton(
                                text = label,
                                isActive = uiState.maxRawCacheGb == gb,
                                height = 30.dp,
                                fontSize = 11.sp,
                                contentPadding = PaddingValues(horizontal = 6.dp),
                                modifier = Modifier.weight(1f),
                                onClick = { onMaxRawCacheGbChange(gb) }
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Auto-compact unstarred RAWs after", style = MaterialTheme.typography.bodySmall, color = c.textPrimary)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0 to "Off", 7 to "7d", 14 to "14d", 30 to "30d").forEach { (days, label) ->
                            TactilePillButton(
                                text = label,
                                isActive = uiState.autoCompactDays == days,
                                height = 30.dp,
                                fontSize = 11.sp,
                                contentPadding = PaddingValues(horizontal = 6.dp),
                                modifier = Modifier.weight(1f),
                                onClick = { onAutoCompactDaysChange(days) }
                            )
                        }
                    }
                }

                val freeableLabel = SessionStore.formatSizeMb(storageBreakdown.unstarredCompactableBytes)
                TactilePillButton(
                    text = if (storageBreakdown.unstarredCompactableBytes > 0L) {
                        "Compact All Unstarred Now (Free $freeableLabel)"
                    } else {
                        "All Unstarred Sessions Compacted"
                    },
                    isActive = storageBreakdown.unstarredCompactableBytes > 0L,
                    enabled = storageBreakdown.unstarredCompactableBytes > 0L,
                    height = 36.dp,
                    fontSize = 12.sp,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onCompactAllUnstarred
                )
            }

            // 4. Diagnostics & About
            SettingsSectionCard("Diagnostics & About") {
                SettingsKVRow("Version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                SettingsKVRow("Compute Profile", uiState.deviceTierLabel.ifBlank { "Standard" })
                SettingsKVRow("Focus Calibration", uiState.calibrationInfo.focusDistanceCalibration)
                SettingsKVRow("IMU Stabilization", uiState.imuSensorStatus)

                if (uiState.hasDarkFrame) {
                    SettingsSwitchRow("Dark-frame subtract (HDR)", uiState.useDarkFrameSubtraction, onToggleDarkFrameSubtraction)
                }
                TactilePillButton(
                    text = "Capture Master Dark Frame",
                    isActive = false,
                    height = 32.dp,
                    fontSize = 11.sp,
                    onClick = {
                        onBack()
                        onCaptureDarkFrame()
                    }
                )

                if (uiState.availableModules.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.surfaceInner)
                            .border(1.dp, c.surfaceBorder, RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text("Rear Lenses (${uiState.availableModules.size})", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = c.textPrimary)
                        uiState.availableModules.forEach { mod ->
                            val active = mod.selectionKey == uiState.selectedModuleId
                            Text(
                                text = "${if (active) "● " else ""}${mod.label} • id=${mod.id} • max ${String.format(Locale.US, "%.1f D", mod.minFocusDistance)}",
                                style = TextStyle(fontSize = 11.sp, fontFeatureSettings = "tnum"),
                                color = if (active) c.accent else c.textSecondary
                            )
                        }
                    }
                }

                // Crash Logs
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.surfaceInner)
                        .border(1.dp, c.surfaceBorder, RoundedCornerShape(12.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = crashSummary ?: "No crashes recorded",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (crashSummary != null) c.danger else c.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (crashSummary != null) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TactilePillButton("Copy Log", false, { CrashLogger.copyLatestToClipboard(ctx) }, Modifier.weight(1f), height = 28.dp, fontSize = 11.sp)
                            TactilePillButton("Share Log", false, { CrashLogger.shareLatest(ctx) }, Modifier.weight(1f), height = 28.dp, fontSize = 11.sp)
                            TactilePillButton("Clear", false, {
                                CrashLogger.clearLogs(ctx)
                                crashSummary = null
                            }, height = 28.dp, fontSize = 11.sp)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    val c = LocalStackColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(c.surfaceCard)
            .border(1.dp, c.surfaceBorder, RoundedCornerShape(20.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = c.textPrimary
        )
        content()
    }
}

@Composable
private fun SettingsSwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = LocalStackColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = c.textPrimary, modifier = Modifier.weight(1f))
        Spacer(modifier = Modifier.width(8.dp))
        TactileSwitch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun SettingsKVRow(label: String, value: String) {
    val c = LocalStackColors.current
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
        Text(value, style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"), color = c.textPrimary)
    }
}
