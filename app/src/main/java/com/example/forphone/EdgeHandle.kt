package com.example.forphone

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.abs

/**
 * Edge-anchored gesture handle supporting tap-to-open, velocity-aware inward drag/flick,
 * threshold detent haptics, and long-press vertical repositioning along the screen edge.
 */
internal class EdgeHandle(
    ctx: Context,
    private val onPress: () -> Float,
    private val dragTo: (Float) -> Unit,
    private val settle: (Boolean) -> Unit,
    private val onMoveVertical: (Float) -> Unit,
    private val onCommitVertical: () -> Unit
) : View(ctx) {
    var dockLeft = false
    var active = false
    var tracking = false
        private set

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val barPath = Path()
    private val barRect = RectF()
    private val pressEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    private var pressLevel = 0f
    private var pressAnim: ValueAnimator? = null
    private var repositioning = false
    private var crossedThreshold = false

    private var startRawX = 0f
    private var startRawY = 0f
    private var lastRawY = 0f
    private var initialOpen = 0f
    private var fraction = 0f
    private var horizontal = false
    private var verticalIgnored = false
    private var pointerId = -1
    private var velocityTracker: VelocityTracker? = null

    private val unlockVertical = Runnable {
        if (tracking && !horizontal && !verticalIgnored && initialOpen < 0.05f) {
            repositioning = true
            Haptics.heavy(this)
            animatePress(1f)
            invalidate()
        }
    }

    init {
        isClickable = true
        isFocusable = true
        isHapticFeedbackEnabled = true
        contentDescription = "展开侧栏，向内滑动展开，长按可上下移动位置"
    }

    private fun animatePress(target: Float) {
        pressAnim?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled() || abs(pressLevel - target) < 0.01f) {
            pressLevel = target
            invalidate()
            return
        }
        pressAnim = ValueAnimator.ofFloat(pressLevel, target).apply {
            duration = if (target > pressLevel) 110L else 170L
            interpolator = pressEase
            addUpdateListener {
                pressLevel = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
    }

    override fun onDraw(canvas: Canvas) {
        val baseW = context.dpf(6f)
        val extraW = context.dpf(if (repositioning) 3.8f else 2.4f) * pressLevel
        val barW = baseW + extraW
        val barH = context.dpf(70f) + context.dpf(if (repositioning) 8f else 4f) * pressLevel

        val left = if (dockLeft) 0f else width - barW
        val right = left + barW
        val top = (height - barH) / 2f
        val bottom = top + barH
        val r = barW * 0.62f

        val radii = if (dockLeft) {
            floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
        } else {
            floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
        }
        barRect.set(left, top, right, bottom)
        barPath.reset()
        barPath.addRoundRect(barRect, radii, Path.Direction.CW)

        paint.color = when {
            repositioning -> 0xFF5843A4.toInt()
            active -> 0xFF6650A4.toInt()
            pressLevel > 0.1f -> 0xFF77659D.toInt()
            else -> 0xFF8B7BA7.toInt()
        }
        canvas.drawPath(barPath, paint)

        strokePaint.strokeWidth = context.dpf(0.8f)
        strokePaint.color = 0x38FFFFFF
        canvas.drawPath(barPath, strokePaint)

        val cx = left + barW / 2f
        if (repositioning) {
            paint.color = 0xEEFFFFFF.toInt()
            val gap = context.dpf(4.5f)
            val dotR = context.dpf(1.4f)
            canvas.drawCircle(cx, height / 2f - gap, dotR, paint)
            canvas.drawCircle(cx, height / 2f, dotR, paint)
            canvas.drawCircle(cx, height / 2f + gap, dotR, paint)
        } else if (active) {
            paint.color = -1
            canvas.drawCircle(cx, top + context.dpf(8f), context.dpf(1.75f), paint)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tracking = true
                pointerId = e.getPointerId(0)
                startRawX = e.rawX
                startRawY = e.rawY
                lastRawY = e.rawY
                initialOpen = onPress()
                fraction = initialOpen
                crossedThreshold = initialOpen >= OPEN_THRESHOLD
                horizontal = false
                verticalIgnored = false
                repositioning = false
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().also { it.addMovement(e) }
                animatePress(1f)
                removeCallbacks(unlockVertical)
                if (initialOpen < 0.05f) {
                    postDelayed(unlockVertical, 260L)
                }
            }
            MotionEvent.ACTION_MOVE -> if (tracking && e.findPointerIndex(pointerId) >= 0) {
                velocityTracker?.addMovement(e)
                if (repositioning) {
                    val stepDy = e.rawY - lastRawY
                    lastRawY = e.rawY
                    if (abs(stepDy) > 0.2f) onMoveVertical(stepDy)
                    return true
                }
                val dx = (e.rawX - startRawX) * if (dockLeft) 1f else -1f
                val dy = abs(e.rawY - startRawY)
                if (!horizontal && !verticalIgnored && maxOf(abs(dx), dy) >= context.dp(4)) {
                    removeCallbacks(unlockVertical)
                    if (abs(dx) >= dy * 0.95f) {
                        horizontal = true
                    } else {
                        verticalIgnored = true
                        animatePress(0f)
                    }
                }
                if (horizontal) {
                    val nextFraction = (initialOpen + dx / context.dp(52)).coerceIn(0f, 1f)
                    val nowAbove = nextFraction >= OPEN_THRESHOLD
                    if (nowAbove != crossedThreshold) {
                        crossedThreshold = nowAbove
                        Haptics.tick(this, throttleMs = 45L)
                    }
                    fraction = nextFraction
                    dragTo(fraction)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> if (tracking) {
                removeCallbacks(unlockVertical)
                tracking = false
                velocityTracker?.addMovement(e)
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = (velocityTracker?.xVelocity ?: 0f) * if (dockLeft) 1f else -1f
                velocityTracker?.recycle()
                velocityTracker = null

                val wasRepositioning = repositioning
                repositioning = false
                animatePress(0f)

                when {
                    wasRepositioning -> {
                        Haptics.gestureEnd(this)
                        onCommitVertical()
                    }
                    e.actionMasked != MotionEvent.ACTION_UP || verticalIgnored -> {
                        settle(initialOpen >= 0.5f)
                    }
                    horizontal -> {
                        val flickSpeed = context.dpf(210f)
                        val shouldOpen = when {
                            vx >= flickSpeed -> true
                            vx <= -flickSpeed -> false
                            else -> fraction >= OPEN_THRESHOLD
                        }
                        settle(shouldOpen)
                    }
                    else -> {
                        Haptics.tap(this)
                        performClick()
                    }
                }
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        settle(true)
        return true
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(unlockVertical)
        pressAnim?.cancel()
        velocityTracker?.recycle()
        velocityTracker = null
        super.onDetachedFromWindow()
    }

    companion object {
        private const val OPEN_THRESHOLD = 0.38f
    }
}
