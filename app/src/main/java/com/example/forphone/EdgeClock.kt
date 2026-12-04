package com.example.forphone

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.animation.doOnEnd
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Compact three-column 3D inertial wheel picker inside the non-focus-stealing sidebar overlay. */
internal class EdgeClock(
    ctx: Context,
    initial: Int,
    onChange: (Int) -> Unit
) : TimeWheelGroup(
    ctx = ctx,
    initialSeconds = initial,
    drumHeightDp = 64,
    strideDp = 21f,
    centerTextDp = 18.5f,
    unitTextSp = 10f,
    bandHeightDp = 23,
    bandRadiusDp = 7,
    activeColor = 0xFF47375E.toInt(),
    mutedColor = 0xFF8E8599.toInt(),
    onChange = onChange
)

internal open class TimeWheelGroup(
    ctx: Context,
    initialSeconds: Int,
    drumHeightDp: Int,
    strideDp: Float,
    centerTextDp: Float,
    unitTextSp: Float,
    bandHeightDp: Int,
    bandRadiusDp: Int,
    activeColor: Int,
    mutedColor: Int,
    private val onChange: (Int) -> Unit
) : FrameLayout(ctx) {
    private val reels = mutableListOf<WheelDrum>()
    private val colonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = activeColor
        alpha = 110
    }
    private val drumHeightPx = ctx.dp(drumHeightDp)
    private var pendingTargetSeconds: Int? = null

    val seconds: Int
        get() = pendingTargetSeconds ?: (reels[0].value * 3600 + reels[1].value * 60 + reels[2].value)

    init {
        setWillNotDraw(false)
        val bandTop = (drumHeightPx - ctx.dp(bandHeightDp)) / 2
        addView(
            View(ctx).apply {
                background = GradientDrawable().apply {
                    setColor(0xFFEEEAF7.toInt())
                    cornerRadius = ctx.dp(bandRadiusDp).toFloat()
                    setStroke(ctx.dp(1).coerceAtLeast(1), 0x225843A4)
                }
            },
            LayoutParams(-1, ctx.dp(bandHeightDp)).apply { topMargin = bandTop }
        )

        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val clamped = initialSeconds.coerceIn(0, MAX_SECONDS)
        val values = listOf(clamped / 3600, clamped / 60 % 60, clamped % 60)
        listOf("时", "分", "秒").forEachIndexed { i, name ->
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            val wheel = WheelDrum(
                ctx = ctx,
                unit = name,
                max = if (i == 0) 99 else 59,
                initial = values[i],
                stridePx = ctx.dpf(strideDp),
                centerTextPx = ctx.dpf(centerTextDp),
                activeColor = activeColor,
                mutedColor = mutedColor,
                onUserTouch = { pendingTargetSeconds = null },
                changed = {
                    pendingTargetSeconds = null
                    onChange(seconds)
                }
            )
            reels += wheel
            col.addView(wheel, LayoutParams(-1, drumHeightPx))
            col.addView(
                TextView(ctx).apply {
                    text = name
                    textSize = unitTextSp
                    includeFontPadding = false
                    gravity = Gravity.CENTER
                    setTextColor(mutedColor)
                },
                LayoutParams(-1, ctx.dp(17))
            )
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        }
        addView(row)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val cy = drumHeightPx / 2f
        val dotGap = context.dpf(3.4f)
        val dotRadius = context.dpf(1.35f)
        for (i in 1..2) {
            val x = width * i / 3f
            canvas.drawCircle(x, cy - dotGap, dotRadius, colonPaint)
            canvas.drawCircle(x, cy + dotGap, dotRadius, colonPaint)
        }
    }

    fun setSeconds(totalSeconds: Int, animate: Boolean = true) {
        val safe = totalSeconds.coerceIn(0, MAX_SECONDS)
        pendingTargetSeconds = safe
        val targets = listOf(safe / 3600, safe / 60 % 60, safe % 60)
        reels.forEachIndexed { index, drum ->
            drum.moveToValue(targets[index], animate = animate) {
                if (reels.none { it.isAnimating }) {
                    pendingTargetSeconds = null
                }
            }
        }
        onChange(safe)
    }

    private class WheelDrum(
        ctx: Context,
        private val unit: String,
        private val max: Int,
        initial: Int,
        private val stridePx: Float,
        private val centerTextPx: Float,
        private val activeColor: Int,
        private val mutedColor: Int,
        private val onUserTouch: () -> Unit,
        private val changed: () -> Unit
    ) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            fontFeatureSettings = "tnum"
        }
        private val semiBold = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        private val regular = Typeface.create("sans-serif", Typeface.NORMAL)
        private val labels = Array(max + 1) { String.format(Locale.ROOT, "%02d", it) }
        private val settleCurve = PathInterpolator(0.18f, 0.88f, 0.24f, 1f)
        private val cyclic = max == 59

        private var offset = initial.toFloat()
        private var downY = 0f
        private var startOffset = 0f
        private var dragged = false
        private var tracker: VelocityTracker? = null
        private var settling: ValueAnimator? = null

        val isAnimating: Boolean get() = settling?.isRunning == true
        private fun normalized(n: Int) = if (cyclic) n.mod(60) else n.coerceIn(0, max)
        val value: Int get() = normalized(offset.roundToInt())

        init {
            isFocusable = true
            isClickable = true
            isHapticFeedbackEnabled = true
            contentDescription = "$unit，$value"
        }

        private fun updatePosition(next: Float, userDriven: Boolean) {
            val previous = value
            offset = if (cyclic) next else next.coerceIn(0f, max.toFloat())
            val current = value
            if (previous != current) {
                contentDescription = "$unit，$current"
                if (userDriven) {
                    Haptics.tick(this, throttleMs = 20L)
                    changed()
                }
            }
            invalidate()
        }

        fun moveToValue(targetValue: Int, animate: Boolean, onFinished: () -> Unit) {
            settling?.cancel()
            val clamped = targetValue.coerceIn(0, max)
            val destination = if (cyclic) {
                val base = offset.roundToInt()
                val currentMod = base.mod(60)
                val shortestDelta = (clamped - currentMod + 30).mod(60) - 30
                (base + shortestDelta).toFloat()
            } else {
                clamped.toFloat()
            }
            if (!animate || !ValueAnimator.areAnimatorsEnabled() || abs(destination - offset) < 0.01f) {
                updatePosition(destination, userDriven = false)
                onFinished()
                return
            }
            val anim = ValueAnimator.ofFloat(offset, destination)
            settling = anim
            anim.duration = (165 + 48 * sqrt(abs(destination - offset))).roundToInt().coerceIn(165, 360).toLong()
            anim.interpolator = settleCurve
            anim.addUpdateListener { updatePosition(it.animatedValue as Float, userDriven = false) }
            anim.doOnEnd {
                if (settling === anim) {
                    settling = null
                    onFinished()
                }
            }
            anim.start()
        }

        private fun snapTo(rawTarget: Int) {
            val end = if (cyclic) rawTarget else rawTarget.coerceIn(0, max)
            settling?.cancel()
            val distance = abs(end - offset)
            if (!ValueAnimator.areAnimatorsEnabled() || distance < 0.005f) {
                updatePosition(end.toFloat(), userDriven = true)
                return
            }
            val anim = ValueAnimator.ofFloat(offset, end.toFloat())
            settling = anim
            anim.duration = (155 + 58 * sqrt(distance)).roundToInt().coerceIn(155, 450).toLong()
            anim.interpolator = settleCurve
            anim.addUpdateListener { updatePosition(it.animatedValue as Float, userDriven = true) }
            anim.doOnEnd { if (settling === anim) settling = null }
            anim.start()
        }

        override fun onDraw(canvas: Canvas) {
            val center = offset.roundToInt()
            val radius = stridePx * 2.18f
            val cx = width / 2f
            val cy = height / 2f
            for (n in center - 2..center + 2) {
                if (!cyclic && n !in 0..max) continue
                val distance = n - offset
                if (abs(distance) > 2.25f) continue
                val angle = (distance * 0.44f).coerceIn(-1.35f, 1.35f)
                val cosVal = cos(angle)
                val y = cy + sin(angle) * radius
                val focus = (1f - abs(distance)).coerceIn(0f, 1f)

                canvas.save()
                canvas.scale(0.88f + 0.12f * cosVal, cosVal.coerceAtLeast(0.45f), cx, y)
                paint.textSize = centerTextPx * (0.82f + 0.18f * focus)
                paint.typeface = if (abs(distance) < 0.48f) semiBold else regular
                paint.color = if (abs(distance) < 0.48f) activeColor else mutedColor
                paint.alpha = ((0.30f + 0.70f * cosVal * cosVal) * 255f).roundToInt().coerceIn(45, 255)
                val baseline = y - (paint.ascent() + paint.descent()) / 2f
                canvas.drawText(labels[normalized(n)], cx, baseline, paint)
                canvas.restore()
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    settling?.cancel()
                    settling = null
                    onUserTouch()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    tracker?.recycle()
                    tracker = VelocityTracker.obtain().also { it.addMovement(e) }
                    downY = e.y
                    startOffset = offset
                    dragged = false
                }
                MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(e)
                    val dy = downY - e.y
                    if (!dragged && abs(dy) > context.dp(3)) {
                        dragged = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (dragged) {
                        updatePosition(startOffset + dy / stridePx, userDriven = true)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    tracker?.addMovement(e)
                    tracker?.computeCurrentVelocity(1000)
                    val vy = tracker?.yVelocity ?: 0f
                    val delta = when {
                        e.actionMasked == MotionEvent.ACTION_CANCEL -> 0f
                        dragged -> (-vy * 0.115f / stridePx).coerceIn(-24f, 24f)
                        else -> {
                            performClick()
                            ((e.y - height / 2f) / stridePx).roundToInt().coerceIn(-2, 2).toFloat()
                        }
                    }
                    snapTo((offset + delta).roundToInt())
                    tracker?.recycle()
                    tracker = null
                    return true
                }
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = "android.widget.NumberPicker"
            info.isScrollable = true
            info.rangeInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                AccessibilityNodeInfo.RangeInfo(
                    AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT,
                    0f,
                    max.toFloat(),
                    value.toFloat()
                )
            } else {
                @Suppress("DEPRECATION")
                AccessibilityNodeInfo.RangeInfo.obtain(
                    AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT,
                    0f,
                    max.toFloat(),
                    value.toFloat()
                )
            }
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }

        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
                onUserTouch()
                snapTo(offset.roundToInt() + if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) 1 else -1)
                return true
            }
            return super.performAccessibilityAction(action, arguments)
        }

        override fun onDetachedFromWindow() {
            settling?.cancel()
            settling = null
            tracker?.recycle()
            tracker = null
            super.onDetachedFromWindow()
        }
    }
}
