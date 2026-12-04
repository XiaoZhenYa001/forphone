package com.example.forphone

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min

/**
 * Mechanical split-flap countdown view synchronized to the service's monotonic deadline.
 * Wakes strictly on second boundaries when idle and renders 60/120fps leaf flips only during transitions.
 */
internal class FlipCountdown(ctx: Context, private val deadline: Long) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        fontFeatureSettings = "tnum"
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val digits = Array(100) { it.toString().padStart(2, '0') }
    private val units = arrayOf("时", "分", "秒")
    private val numbers = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val density = resources.displayMetrics.density
    private var displayed = -1L
    private var flipFrom = -1L
    private var visibleToUser = false
    private val wake = Runnable { invalidate() }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visibleToUser = isVisible
        removeCallbacks(wake)
        displayed = -1
        if (isVisible) invalidate()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(wake)
        super.onDetachedFromWindow()
    }

    private fun field(seconds: Long, index: Int): Int = when (index) {
        0 -> (seconds / 3600).toInt().coerceIn(0, 99)
        1 -> (seconds / 60 % 60).toInt()
        else -> (seconds % 60).toInt()
    }

    override fun onDraw(canvas: Canvas) {
        val leftMs = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        val seconds = (leftMs + 999L) / 1000L
        if (seconds != displayed) {
            flipFrom = if (displayed == seconds + 1) displayed else seconds
            displayed = seconds
            contentDescription = "剩余时间 ${digits[field(seconds, 0)]}:${digits[field(seconds, 1)]}:${digits[field(seconds, 2)]}"
        }
        val phaseMs = seconds * 1000L - leftMs
        val flipDuration = 260f
        val flipping = flipFrom != seconds && phaseMs < flipDuration && ValueAnimator.areAnimatorsEnabled()
        val rawPhase = if (flipping) (phaseMs / flipDuration).coerceIn(0f, 1f) else 1f
        val phase = rawPhase * rawPhase * (3f - 2f * rawPhase)

        val gap = min(9f * density, width * 0.042f)
        val w = (width - gap * 2f) / 3f
        val labelH = min(height * 0.24f, 20f * density)
        val h = height - labelH
        val urgent = seconds in 1L..10L

        for (i in 0..2) {
            val newNumber = field(seconds, i)
            val oldNumber = field(flipFrom, i)
            val cardUrgent = urgent && i == 2
            canvas.save()
            canvas.translate(i * (w + gap), 0f)
            val mid = h / 2f

            if (!flipping || oldNumber == newNumber) {
                face(canvas, w, h, newNumber, cardUrgent)
            } else {
                half(canvas, w, h, newNumber, upper = true, urgent = cardUrgent)
                half(canvas, w, h, oldNumber, upper = false, urgent = cardUrgent)
                val scale = abs(cos(PI * phase)).toFloat()
                canvas.save()
                canvas.scale(1f, scale.coerceAtLeast(0.02f), w / 2f, mid)
                half(
                    c = canvas,
                    w = w,
                    h = h,
                    number = if (phase < 0.5f) oldNumber else newNumber,
                    upper = phase < 0.5f,
                    urgent = cardUrgent,
                    shade = (1f - scale) * 0.22f
                )
                canvas.restore()
            }

            // Crisp mechanical center split seam + side notches
            paint.color = 0x29685984
            canvas.drawRect(density, mid - density * 0.4f, w - density, mid + density * 0.6f, paint)
            val notchR = min(density * 1.8f, h * 0.035f)
            paint.color = 0x44685984
            canvas.drawCircle(density * 1.2f, mid, notchR, paint)
            canvas.drawCircle(w - density * 1.2f, mid, notchR, paint)

            // Outer hairline border
            val radius = min(w * 0.17f, density * 10f)
            borderPaint.strokeWidth = density * 0.9f
            borderPaint.color = if (cardUrgent) 0x33A83B60 else 0x225843A4
            val inset = borderPaint.strokeWidth / 2f
            canvas.drawRoundRect(inset, inset, w - inset, h - inset, radius, radius, borderPaint)

            // Unit caption
            paint.color = if (cardUrgent) 0xFF9C3A5E.toInt() else 0xFF706979.toInt()
            paint.typeface = Typeface.DEFAULT
            paint.textSize = min(11.5f * density, labelH * 0.68f)
            canvas.drawText(units[i], w / 2f, h + labelH / 2f - (paint.ascent() + paint.descent()) / 2f, paint)
            canvas.restore()

            // Colon dots between cards
            if (i < 2) {
                val colonX = i * (w + gap) + w + gap / 2f
                val dotGap = min(h * 0.12f, density * 4.5f)
                val dotR = min(gap * 0.16f, density * 1.45f)
                paint.color = 0x665843A4
                canvas.drawCircle(colonX, mid - dotGap, dotR, paint)
                canvas.drawCircle(colonX, mid + dotGap, dotR, paint)
            }
        }

        removeCallbacks(wake)
        if (visibleToUser && leftMs > 0L) {
            if (flipping) postInvalidateOnAnimation()
            else postDelayed(wake, leftMs - (seconds - 1L) * 1000L)
        }
    }

    private fun half(
        c: Canvas,
        w: Float,
        h: Float,
        number: Int,
        upper: Boolean,
        urgent: Boolean,
        shade: Float = 0f
    ) {
        c.save()
        c.clipRect(0f, if (upper) 0f else h / 2f, w, if (upper) h / 2f else h)
        face(c, w, h, number, urgent)
        if (shade > 0f) {
            paint.color = 0xFF3A2F4A.toInt()
            paint.alpha = (255f * shade).toInt().coerceIn(0, 255)
            val radius = min(w * 0.17f, density * 10f)
            c.drawRoundRect(0f, 0f, w, h, radius, radius, paint)
        }
        c.restore()
    }

    private fun face(c: Canvas, w: Float, h: Float, number: Int, urgent: Boolean) {
        paint.color = if (urgent) Color.rgb(249, 236, 241) else Color.rgb(241, 237, 249)
        val radius = min(w * 0.17f, density * 10f)
        c.drawRoundRect(0f, 0f, w, h, radius, radius, paint)
        paint.color = if (urgent) Color.rgb(156, 54, 92) else Color.rgb(58, 46, 77)
        paint.typeface = numbers
        paint.textSize = min(h * 0.66f, w * 0.62f)
        c.drawText(digits[number], w / 2f, h / 2f - (paint.ascent() + paint.descent()) / 2f, paint)
    }
}
