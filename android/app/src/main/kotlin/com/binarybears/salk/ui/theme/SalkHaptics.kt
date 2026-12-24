package com.binarybears.salk.ui.theme

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/**
 * Refined, crisp haptic feedback helper using native Android [HapticFeedbackConstants]
 * with clean API-level fallbacks so interactions feel tactile without being noisy.
 */
class SalkHaptics(private val view: View) {
    /** Subtle tactile click for switches, chips, pickers, and pager steps. */
    fun tick() {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /** Crisp light tap for primary controls, send, copy, and read-aloud. */
    fun tap() {
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    /** Positive confirmation pulse for saving, approving, or finishing a flow. */
    fun confirm() {
        val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.VIRTUAL_KEY
        }
        view.performHapticFeedback(constant)
    }

    /** Distinct long-press detent for organizing chats or opening contextual sheets. */
    fun longPress() {
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    /** Gentle warning/stop pulse for cancellations or destructive actions. */
    fun warning() {
        val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.REJECT
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        view.performHapticFeedback(constant)
    }
}

@Composable
fun rememberSalkHaptics(): SalkHaptics {
    val view = LocalView.current
    return remember(view) { SalkHaptics(view) }
}
