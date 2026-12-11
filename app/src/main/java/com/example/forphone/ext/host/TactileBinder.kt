package com.example.forphone.ext.host

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.TextView
import com.example.forphone.HapticKind
import com.example.forphone.Haptics
import com.example.forphone.dp
import com.example.forphone.dpf

/**
 * Shared warm-paper lilac color palette for native overlay panels & capsules.
 */
internal object TactilePalette {
    val INK: Int = Color.rgb(52, 43, 66)
    val PAPER: Int = Color.rgb(251, 250, 255)
    val LILAC: Int = Color.rgb(238, 232, 246)
    val LILAC_PRESSED: Int = 0xFFE0D5F0.toInt()
    val ACCENT: Int = 0xFF5843A4.toInt()
    val ACCENT_PRESSED: Int = 0xFF473589.toInt()
    val DARK: Int = 0xFF3E3159.toInt()
    val DARK_PRESSED: Int = 0xFF2B2140.toInt()
    val BORDER: Int = 0xFFD9D5E4.toInt()
    val EMERALD: Int = 0xFF26775A.toInt()
    val WARN: Int = 0xFF9A5B13.toInt()
    val DANGER: Int = 0xFF8A3854.toInt()
}

/**
 * Unified native-View tactile press binder & shape/label factory (INTERACTION_SPEC.md Scenario 8).
 *
 * Eliminates duplicate bindTactile / smallChip implementations across LightSidebar,
 * FloatingKeepAwake, and SnippetOverlay, reuses a single GradientDrawable (zero per-touch GC
 * allocation), and cleanly cancels press state if the pointer slides out of bounds.
 */
internal object TactileBinder {
    val GLIDE = PathInterpolator(0.24f, 0.84f, 0.16f, 1f)

    fun shape(
        ctx: Context,
        color: Int,
        radiusDp: Int,
        strokeColor: Int = 0,
        strokeDp: Int = 1
    ): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = ctx.dpf(radiusDp.toFloat())
        if (strokeColor != 0) setStroke(ctx.dp(strokeDp).coerceAtLeast(1), strokeColor)
    }

    fun label(
        ctx: Context,
        value: String,
        sizeSp: Float = 13f,
        tabular: Boolean = false,
        color: Int = TactilePalette.INK
    ): TextView = TextView(ctx).apply {
        text = value
        textSize = sizeSp
        gravity = Gravity.CENTER
        setTextColor(color)
        includeFontPadding = false
        if (tabular) fontFeatureSettings = "tnum"
    }

    fun <T : View> bind(
        view: T,
        ctx: Context,
        normalColor: Int? = null,
        pressedColor: Int? = null,
        radiusDp: Int = 9,
        scaleDown: Float = 0.93f,
        haptic: HapticKind = HapticKind.Tap,
        focusable: Boolean = true,
        onClick: () -> Unit
    ): T {
        view.isClickable = true
        view.isFocusable = focusable
        view.isHapticFeedbackEnabled = true

        val bgDrawable: GradientDrawable? = if (normalColor != null) {
            shape(ctx, normalColor, radiusDp).also { view.background = it }
        } else {
            null
        }

        var pressedVisual = false
        fun setPressedVisual(pressed: Boolean) {
            if (pressedVisual == pressed) return
            pressedVisual = pressed
            if (pressed) {
                view.animate().scaleX(scaleDown).scaleY(scaleDown).setDuration(75).setInterpolator(GLIDE).start()
                if (bgDrawable != null && pressedColor != null) {
                    bgDrawable.setColor(pressedColor)
                }
            } else {
                view.animate().scaleX(1f).scaleY(1f).setDuration(140).setInterpolator(GLIDE).start()
                if (bgDrawable != null && normalColor != null) {
                    bgDrawable.setColor(normalColor)
                }
            }
        }

        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (v.isEnabled) setPressedVisual(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (pressedVisual) {
                        val inside = ev.x >= 0f && ev.x <= v.width && ev.y >= 0f && ev.y <= v.height
                        if (!inside) setPressedVisual(false)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    setPressedVisual(false)
                }
            }
            false
        }
        view.setOnClickListener {
            Haptics.perform(it, haptic)
            onClick()
        }
        return view
    }

    fun smallChip(
        ctx: Context,
        text: String,
        textColor: Int,
        bgColor: Int,
        pressedBg: Int,
        radiusDp: Int = 7,
        haptic: HapticKind = HapticKind.Tap,
        onClick: () -> Unit
    ): TextView {
        val tv = TextView(ctx).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(textColor)
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        return bind(
            view = tv,
            ctx = ctx,
            normalColor = bgColor,
            pressedColor = pressedBg,
            radiusDp = radiusDp,
            scaleDown = 0.91f,
            haptic = haptic,
            focusable = false,
            onClick = onClick
        )
    }
}
