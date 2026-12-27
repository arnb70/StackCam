package com.arnab.stackcam.camera

import java.util.Locale

enum class SensorProfileType {
    ULTRAWIDE,
    MAIN,
    TELEPHOTO
}

/**
 * Per-lens optical & algorithmic optimization profile derived dynamically from Camera2
 * characteristics (35mm-equivalent focal length, OIS, distortion correction, and focus).
 *
 * Tuned for the iQOO 12 rear array (S5KJN1 0.6x 15mm, OV50H 1x 23mm, OV64B 3x 70mm periscope)
 * while remaining completely safe on any Android device.
 */
data class SensorProfile(
    val type: SensorProfileType,
    val displayName: String,
    val badgeText: String,
    val defaultFocusFrameCount: Int,
    val enableOis: Boolean,
    val enableDistortionCorrection: Boolean,
    val disableVideoEis: Boolean,
    val settleTimeoutBonusMs: Long,
    val nonLinearDiopterSpacing: Boolean,
    val noiseFloorScale: Float,
    val alignRoiMargin: Float,
    val maxScaleDelta: Float
) {
    val summaryCompact: String
        get() = String.format(
            Locale.US,
            "%s • %df • noise×%.2f • roi=%.0f%% • scale±%.0f%%",
            type.name,
            defaultFocusFrameCount,
            noiseFloorScale,
            alignRoiMargin * 100f,
            maxScaleDelta * 100f
        )

    companion object {
        val DEFAULT_MAIN = SensorProfile(
            type = SensorProfileType.MAIN,
            displayName = "Main Profile",
            badgeText = "1x Main • OIS",
            defaultFocusFrameCount = 7,
            enableOis = true,
            enableDistortionCorrection = false,
            disableVideoEis = true,
            settleTimeoutBonusMs = 0L,
            nonLinearDiopterSpacing = false,
            noiseFloorScale = 0.85f,
            alignRoiMargin = 0.12f,
            maxScaleDelta = 0.10f
        )

        fun classify(
            eq35mm: Float,
            label: String,
            hasOis: Boolean,
            hasDistortionCorrection: Boolean,
            isFixedFocus: Boolean
        ): SensorProfile {
            return when {
                eq35mm in 0.1f..18.99f -> SensorProfile(
                    type = SensorProfileType.ULTRAWIDE,
                    displayName = "Ultrawide Profile",
                    badgeText = buildString {
                        append(label.ifBlank { "0.6x" })
                        append(" Ultrawide")
                        if (hasOis) append(" • OIS")
                        append(if (isFixedFocus) " • Fixed" else " • AF")
                    },
                    defaultFocusFrameCount = 5,
                    enableOis = hasOis,
                    enableDistortionCorrection = hasDistortionCorrection,
                    disableVideoEis = true,
                    settleTimeoutBonusMs = 0L,
                    nonLinearDiopterSpacing = false,
                    noiseFloorScale = 1.45f,
                    alignRoiMargin = 0.20f,
                    maxScaleDelta = 0.08f
                )

                eq35mm > 40f -> SensorProfile(
                    type = SensorProfileType.TELEPHOTO,
                    displayName = "Telephoto • Telemacro Profile",
                    badgeText = buildString {
                        append(label.ifBlank { "3x" })
                        append(" Telephoto")
                        if (hasOis) append(" • OIS")
                        if (!isFixedFocus) append(" • Telemacro Profile")
                    },
                    defaultFocusFrameCount = 11,
                    enableOis = hasOis,
                    enableDistortionCorrection = false,
                    disableVideoEis = true,
                    settleTimeoutBonusMs = 80L,
                    nonLinearDiopterSpacing = !isFixedFocus,
                    noiseFloorScale = 1.05f,
                    alignRoiMargin = 0.12f,
                    maxScaleDelta = 0.12f
                )

                else -> SensorProfile(
                    type = SensorProfileType.MAIN,
                    displayName = "Main Profile",
                    badgeText = buildString {
                        append(label.ifBlank { "1x" })
                        append(" Main")
                        if (hasOis) append(" • OIS")
                        if (isFixedFocus) append(" • Fixed")
                    },
                    defaultFocusFrameCount = 7,
                    enableOis = hasOis,
                    enableDistortionCorrection = false,
                    disableVideoEis = true,
                    settleTimeoutBonusMs = 0L,
                    nonLinearDiopterSpacing = false,
                    noiseFloorScale = 0.85f,
                    alignRoiMargin = 0.12f,
                    maxScaleDelta = 0.10f
                )
            }
        }
    }
}
