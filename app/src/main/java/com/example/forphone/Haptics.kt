package com.example.forphone

import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role

internal enum class HapticKind { None, Tick, Tap, Confirm, Stop, Heavy }

internal object Haptics {
    private var lastTickUptime = 0L

    fun perform(view: View, kind: HapticKind) {
        when (kind) {
            HapticKind.None -> Unit
            HapticKind.Tick -> tick(view)
            HapticKind.Tap -> tap(view)
            HapticKind.Confirm -> confirm(view)
            HapticKind.Stop -> stop(view)
            HapticKind.Heavy -> heavy(view)
        }
    }

    /** Crisp micro-detent for wheel steps, threshold crossings, and segmented switches. */
    fun tick(view: View, throttleMs: Long = 0L) {
        if (throttleMs > 0L) {
            val now = SystemClock.uptimeMillis()
            if (now - lastTickUptime < throttleMs) return
            lastTickUptime = now
        }
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /** Light tactile tap for cards, navigation buttons, and secondary actions. */
    fun tap(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    /** Positive confirmation for starting Keep-Awake, extending time, or saving defaults. */
    fun confirm(view: View) {
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.VIRTUAL_KEY
        }
        view.performHapticFeedback(code)
    }

    /** Distinct feedback when stopping an active session early. */
    fun stop(view: View) {
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.REJECT
        } else {
            HapticFeedbackConstants.VIRTUAL_KEY
        }
        view.performHapticFeedback(code)
    }

    /** Stronger feedback when unlocking long-press edge repositioning. */
    fun heavy(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    /** Subtle release cue when a drag gesture settles into place. */
    fun gestureEnd(view: View) {
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.GESTURE_END
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
        view.performHapticFeedback(code)
    }
}

/**
 * Adds spring-driven press scale, subtle luminance highlight, and semantic haptic feedback
 * to any interactive Compose element without layout jitter.
 */
internal fun Modifier.tactileClickable(
    enabled: Boolean = true,
    scaleDown: Float = 0.965f,
    highlightColor: Color = Purple,
    highlightAlpha: Float = 0.055f,
    role: Role? = Role.Button,
    haptic: HapticKind = HapticKind.Tap,
    onClick: () -> Unit
): Modifier = composed {
    val view = LocalView.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) scaleDown else 1f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = 780f),
        label = "tactileScale"
    )
    val overlay by animateFloatAsState(
        targetValue = if (pressed && enabled) highlightAlpha else 0f,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 900f),
        label = "tactileOverlay"
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .drawWithContent {
            drawContent()
            if (overlay > 0.001f) {
                drawRect(highlightColor.copy(alpha = overlay))
            }
        }
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = role
        ) {
            Haptics.perform(view, haptic)
            onClick()
        }
}

@Composable
internal fun rememberHapticView(): View = LocalView.current
