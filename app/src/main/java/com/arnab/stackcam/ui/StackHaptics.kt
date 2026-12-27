package com.arnab.stackcam.ui

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView

/**
 * Tactile camera haptics engine tuned for flagship X-axis linear vibration motors
 * using VibrationEffect.Composition (API 30+) with clean HapticFeedbackConstants fallbacks.
 */
class StackHaptics(
    private val view: View?,
    private val context: Context?,
    private val enabled: Boolean
) {
    private val vibrator: Vibrator? by lazy {
        val ctx = context ?: return@lazy null
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        }.getOrNull()?.takeIf { it.hasVibrator() }
    }

    @Volatile
    private var lastFrameStepMs = 0L

    private fun playComposition(build: VibrationEffect.Composition.() -> Unit, fallbackConst: Int) {
        if (!enabled) return
        val vib = vibrator
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && vib != null) {
            val ok = runCatching {
                val comp = VibrationEffect.startComposition()
                comp.build()
                vib.vibrate(comp.compose())
                true
            }.getOrDefault(false)
            if (ok) return
        }
        runCatching { view?.performHapticFeedback(fallbackConst) }
    }

    private fun playFallback(constant: Int) {
        if (!enabled) return
        runCatching { view?.performHapticFeedback(constant) }
    }

    /** Knurled Focus Range every 0.25 D, Refocus dual-thumb per frame step, Dotted Frames per notch. */
    fun detentTick() {
        playComposition(
            build = { addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.45f) },
            fallbackConst = HapticFeedbackConstants.CLOCK_TICK
        )
    }

    /** Slider hits min/max limit or Near & Far thumbs touch. */
    fun endStopThud() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            playComposition(
                build = { addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.65f) },
                fallbackConst = HapticFeedbackConstants.CONTEXT_CLICK
            )
        } else {
            playFallback(HapticFeedbackConstants.CONTEXT_CLICK)
        }
    }

    /** TactilePillButton, TactileCircleButton, lens switcher, ISO/shutter pills, theme swatches. */
    fun buttonClick() {
        playComposition(
            build = { addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.55f) },
            fallbackConst = HapticFeedbackConstants.VIRTUAL_KEY
        )
    }

    /** TactileSwitch for HDR, Peak, RAW, Flash, Star, and all Settings switches. */
    fun toggleSwitch(checked: Boolean) {
        if (!enabled) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            playFallback(
                if (checked) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.TOGGLE_OFF
            )
            return
        }
        if (checked) {
            playComposition(
                build = { addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.60f) },
                fallbackConst = HapticFeedbackConstants.VIRTUAL_KEY
            )
        } else {
            playComposition(
                build = { addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.40f) },
                fallbackConst = HapticFeedbackConstants.CLOCK_TICK
            )
        }
    }

    /** Physical shutter press: crisp click + soft trailing thud. */
    fun shutterPress() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            playComposition(
                build = {
                    addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.90f)
                    addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.45f, 18)
                },
                fallbackConst = HapticFeedbackConstants.LONG_PRESS
            )
        } else {
            playComposition(
                build = {
                    addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.90f)
                    addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.45f, 18)
                },
                fallbackConst = HapticFeedbackConstants.LONG_PRESS
            )
        }
    }

    /** Per-frame capture tick during focus-stack bursts (throttled to >= 40 ms). */
    fun frameStepTick() {
        if (!enabled) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastFrameStepMs < 40L) return
        lastFrameStepMs = now
        playComposition(
            build = { addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.30f) },
            fallbackConst = HapticFeedbackConstants.CLOCK_TICK
        )
    }

    /** Tap-to-Focus & Tap-to-Refocus lock confirmation. */
    fun focusLock() {
        playComposition(
            build = {
                addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.40f)
                addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.55f, 35)
            },
            fallbackConst = HapticFeedbackConstants.CONTEXT_CLICK
        )
    }

    /** Horizontal level line crosses into isLevel == true with hysteresis. */
    fun horizonLevelSnap() {
        playComposition(
            build = { addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.35f) },
            fallbackConst = HapticFeedbackConstants.CLOCK_TICK
        )
    }

    /** Stack finished, Export JPG/MP4 saved, Compact finished. */
    fun confirmSuccess() {
        val fb = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.VIRTUAL_KEY
        }
        playComposition(
            build = {
                addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.65f)
                addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.55f, 65)
            },
            fallbackConst = fb
        )
    }

    /** Delete session, error, or blocked tap. */
    fun destructiveReject() {
        val fb = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.REJECT
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            playComposition(
                build = {
                    addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.70f)
                    addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.55f, 50)
                },
                fallbackConst = fb
            )
        } else {
            playFallback(fb)
        }
    }
}

val LocalStackHaptics = staticCompositionLocalOf {
    StackHaptics(view = null, context = null, enabled = false)
}

@Composable
fun rememberStackHaptics(enabled: Boolean): StackHaptics {
    val view = LocalView.current
    val context = LocalContext.current
    return remember(view, context, enabled) {
        StackHaptics(view = view, context = context, enabled = enabled)
    }
}
