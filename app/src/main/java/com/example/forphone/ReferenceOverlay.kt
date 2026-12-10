package com.example.forphone

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.animation.doOnEnd
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Event bus delivering one-shot captured screen frames from LightService to ReferenceCropActivity.
 */
internal object ScreenCaptureBus {
    private val _results = MutableSharedFlow<Bitmap?>(extraBufferCapacity = 1)
    val results = _results.asSharedFlow()

    fun publish(bitmap: Bitmap?) {
        _results.tryEmit(bitmap)
    }
}

/**
 * In-process holder for the single active floating reference image and its source crop context.
 */
internal object ReferenceStore {
    var sourceBitmap: Bitmap? = null
    var lastCropNorm: RectF = RectF(0.08f, 0.30f, 0.92f, 0.60f)
    var launchScreenRect: Rect? = null

    private val _activeBitmap = MutableStateFlow<Bitmap?>(null)
    val activeBitmap = _activeBitmap.asStateFlow()

    fun commitCrop(source: Bitmap, cropNorm: RectF, cropped: Bitmap, screenRect: Rect?) {
        sourceBitmap = source
        lastCropNorm = RectF(cropNorm)
        launchScreenRect = screenRect
        _activeBitmap.value = cropped
    }

    fun clearActive() {
        launchScreenRect = null
        _activeBitmap.value = null
    }
}

/**
 * Single-image floating overlay window supporting 1-finger free drag, 2-finger focal pinch-zoom
 * (with seamless contact rebasing when lifting a finger), and 1-tap close.
 */
internal class ReferenceOverlay(
    private val ctx: Context,
    private val onClose: () -> Unit
) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val glide = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private var currentBitmap: Bitmap? = null
    private var aspectRatio = 1f

    private val imageView = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.FIT_XY
    }

    private val closeBadge = CloseBadgeView(ctx)

    private val card = FrameLayout(ctx).apply {
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = ctx.dpf(8f)
            setStroke(ctx.dp(1).coerceAtLeast(1), 0x3D35253D)
        }
        clipToOutline = true
        elevation = ctx.dpf(6f)
        addView(imageView, FrameLayout.LayoutParams(-1, -1))
        addView(closeBadge, FrameLayout.LayoutParams(ctx.dp(36), ctx.dp(36), Gravity.TOP or Gravity.END))
    }

    private val root = FloatingTouchContainer(ctx).apply {
        clipChildren = false
        clipToPadding = false
        val pad = ctx.dp(6)
        setPadding(pad, pad, pad, pad)
        addView(card, FrameLayout.LayoutParams(-1, -1))
    }

    private val params = WindowManager.LayoutParams(
        ctx.dp(200),
        ctx.dp(140),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        title = "ForPhone 悬浮参考图"
    }

    private var exitAnim: ValueAnimator? = null

    fun setTemporarilyHidden(hidden: Boolean) {
        if (root.isAttachedToWindow) {
            root.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        }
    }

    fun sync(bitmap: Bitmap?) {
        if (bitmap == null) {
            remove()
            return
        }
        if (bitmap === currentBitmap && root.isAttachedToWindow) return
        exitAnim?.cancel()
        exitAnim = null
        currentBitmap = bitmap
        aspectRatio = (bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1).toFloat()).coerceIn(0.15f, 8f)
        imageView.setImageBitmap(bitmap)

        val dm = ctx.resources.displayMetrics
        val padTotal = ctx.dp(12)
        val launchRect = ReferenceStore.launchScreenRect
        ReferenceStore.launchScreenRect = null

        val targetCardW: Int
        val targetCardH: Int
        val startX: Int
        val startY: Int

        if (launchRect != null && launchRect.width() > 20 && launchRect.height() > 20) {
            val fitted = clampCardSize(launchRect.width(), dm.widthPixels, dm.heightPixels)
            targetCardW = fitted.first
            targetCardH = fitted.second
            startX = launchRect.left - padTotal / 2
            startY = (launchRect.top - statusBarOffsetPx() - padTotal / 2)
        } else {
            val defaultW = (dm.widthPixels * 0.62f).roundToInt()
            val fitted = clampCardSize(defaultW, dm.widthPixels, dm.heightPixels)
            targetCardW = fitted.first
            targetCardH = fitted.second
            startX = (dm.widthPixels - (targetCardW + padTotal)) / 2
            startY = (dm.heightPixels * 0.22f).roundToInt()
        }

        params.width = targetCardW + padTotal
        params.height = targetCardH + padTotal
        clampWindowPosition(startX, startY, params.width, params.height)

        if (!root.isAttachedToWindow) {
            root.visibility = View.VISIBLE
            card.alpha = 0f
            card.scaleX = 0.93f
            card.scaleY = 0.93f
            wm.addView(root, params)
            card.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(175)
                .setInterpolator(glide)
                .start()
        } else {
            root.visibility = View.VISIBLE
            card.alpha = 1f
            card.scaleX = 1f
            card.scaleY = 1f
            wm.updateViewLayout(root, params)
        }
    }

    fun dismissAnimated() {
        if (!root.isAttachedToWindow) {
            onClose()
            return
        }
        exitAnim?.cancel()
        exitAnim = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 125
            interpolator = glide
            addUpdateListener {
                val v = it.animatedValue as Float
                card.alpha = v
                val s = 0.88f + 0.12f * v
                card.scaleX = s
                card.scaleY = s
            }
            doOnEnd {
                exitAnim = null
                remove()
                onClose()
            }
            start()
        }
    }

    fun remove() {
        exitAnim?.cancel()
        exitAnim = null
        currentBitmap = null
        imageView.setImageDrawable(null)
        if (root.isAttachedToWindow) {
            wm.removeViewImmediate(root)
        }
    }

    private fun statusBarOffsetPx(): Int {
        val resId = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) ctx.resources.getDimensionPixelSize(resId) else 0
    }

    private fun clampCardSize(desiredCardW: Int, screenW: Int, screenH: Int): Pair<Int, Int> {
        val minSide = ctx.dp(72)
        val maxCardW = (screenW - ctx.dp(20)).coerceAtLeast(minSide)
        val maxCardH = (screenH * 0.76f).roundToInt().coerceAtLeast(minSide)

        val minCardW = if (aspectRatio >= 1f) (minSide * aspectRatio).roundToInt() else minSide
        val upperCardW = min(maxCardW, (maxCardH * aspectRatio).roundToInt()).coerceAtLeast(minCardW)
        val w = desiredCardW.coerceIn(minCardW, upperCardW)
        val h = (w / aspectRatio).roundToInt().coerceAtLeast(minSide)
        return w to h
    }

    private fun clampWindowPosition(rawX: Int, rawY: Int, winW: Int, winH: Int) {
        val dm = ctx.resources.displayMetrics
        val maxX = (dm.widthPixels - winW).coerceAtLeast(0)
        val maxY = (dm.heightPixels - statusBarOffsetPx() - winH - ctx.dp(12)).coerceAtLeast(0)
        params.x = rawX.coerceIn(0, maxX)
        params.y = rawY.coerceIn(ctx.dp(4), maxY.coerceAtLeast(ctx.dp(4)))
    }

    private inner class CloseBadgeView(context: Context) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xC6231E2E.toInt() }
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = context.dpf(0.9f)
            color = 0x55FFFFFF
        }
        private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = context.dpf(1.65f)
            strokeCap = Paint.Cap.ROUND
            color = Color.WHITE
        }

        init {
            contentDescription = "关闭悬浮参考图"
        }

        override fun onDraw(canvas: Canvas) {
            val r = context.dpf(11.5f)
            val cx = width - context.dpf(16f)
            val cy = context.dpf(16f)
            canvas.drawCircle(cx, cy, r, bgPaint)
            canvas.drawCircle(cx, cy, r, rimPaint)
            val arm = context.dpf(3.8f)
            canvas.drawLine(cx - arm, cy - arm, cx + arm, cy + arm, crossPaint)
            canvas.drawLine(cx + arm, cy - arm, cx - arm, cy + arm, crossPaint)
        }
    }

    private inner class FloatingTouchContainer(context: Context) : FrameLayout(context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private val contacts = LinkedHashMap<Int, PointF>()

        private var anchorMidX = 0f
        private var anchorMidY = 0f
        private var anchorSpan = 1f
        private var baseWinX = 0
        private var baseWinY = 0
        private var baseCardW = 0
        private var hittingClose = false
        private var movedBeyondSlop = false
        private var downX = 0f
        private var downY = 0f

        init {
            isHapticFeedbackEnabled = true
        }

        private fun snapshotState(): Triple<Float, Float, Float> {
            val pts = contacts.values.toList()
            return if (pts.size >= 2) {
                val a = pts[0]
                val b = pts[1]
                Triple((a.x + b.x) / 2f, (a.y + b.y) / 2f, max(1f, hypot(a.x - b.x, a.y - b.y)))
            } else {
                val a = pts[0]
                Triple(a.x, a.y, 1f)
            }
        }

        private fun rebaseAnchor() {
            if (contacts.isEmpty()) return
            val (mx, my, span) = snapshotState()
            anchorMidX = mx
            anchorMidY = my
            anchorSpan = span
            baseWinX = params.x
            baseWinY = params.y
            baseCardW = (params.width - context.dp(12)).coerceAtLeast(context.dp(72))
        }

        private fun isInsideCloseHitBox(localX: Float, localY: Float): Boolean {
            val zone = context.dp(42).toFloat()
            return localX >= width - zone && localY <= zone
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    contacts.clear()
                    val id = event.getPointerId(0)
                    contacts[id] = PointF(event.getRawX(0), event.getRawY(0))
                    downX = event.getRawX(0)
                    downY = event.getRawY(0)
                    movedBeyondSlop = false
                    hittingClose = isInsideCloseHitBox(event.x, event.y)
                    if (hittingClose) {
                        closeBadge.animate().scaleX(0.86f).scaleY(0.86f).setDuration(80).start()
                    }
                    rebaseAnchor()
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    val idx = event.actionIndex
                    if (contacts.size < 2) {
                        contacts[event.getPointerId(idx)] = PointF(event.getRawX(idx), event.getRawY(idx))
                        if (hittingClose) {
                            hittingClose = false
                            closeBadge.animate().scaleX(1f).scaleY(1f).setDuration(100).start()
                        }
                        movedBeyondSlop = true
                        Haptics.tick(this, throttleMs = 60L)
                        rebaseAnchor()
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (contacts.isEmpty()) return false
                    for (i in 0 until event.pointerCount) {
                        val id = event.getPointerId(i)
                        if (contacts.containsKey(id)) {
                            contacts[id]?.set(event.getRawX(i), event.getRawY(i))
                        }
                    }
                    val (mx, my, span) = snapshotState()
                    if (!movedBeyondSlop) {
                        if (hypot(mx - downX, my - downY) < slop) return true
                        movedBeyondSlop = true
                        if (hittingClose) {
                            hittingClose = false
                            closeBadge.animate().scaleX(1f).scaleY(1f).setDuration(100).start()
                        }
                    }
                    val dm = context.resources.displayMetrics
                    val padTotal = context.dp(12)
                    if (contacts.size >= 2) {
                        val rawScale = span / anchorSpan
                        val desiredCardW = (baseCardW * rawScale).roundToInt()
                        val (newCardW, newCardH) = clampCardSize(desiredCardW, dm.widthPixels, dm.heightPixels)
                        val effectiveScale = newCardW.toFloat() / baseCardW.toFloat()
                        val newWinW = newCardW + padTotal
                        val newWinH = newCardH + padTotal
                        val focalLocalX = anchorMidX - baseWinX
                        val focalLocalY = anchorMidY - baseWinY
                        val nextX = (mx - focalLocalX * effectiveScale).roundToInt()
                        val nextY = (my - focalLocalY * effectiveScale).roundToInt()
                        params.width = newWinW
                        params.height = newWinH
                        clampWindowPosition(nextX, nextY, newWinW, newWinH)
                    } else {
                        val dx = (mx - anchorMidX).roundToInt()
                        val dy = (my - anchorMidY).roundToInt()
                        clampWindowPosition(baseWinX + dx, baseWinY + dy, params.width, params.height)
                    }
                    if (isAttachedToWindow) wm.updateViewLayout(this, params)
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val idx = event.actionIndex
                    val liftedId = event.getPointerId(idx)
                    contacts.remove(liftedId)
                    for (i in 0 until event.pointerCount) {
                        if (i == idx) continue
                        val id = event.getPointerId(i)
                        if (contacts.containsKey(id)) {
                            contacts[id]?.set(event.getRawX(i), event.getRawY(i))
                        }
                    }
                    rebaseAnchor()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    contacts.clear()
                    if (hittingClose && !movedBeyondSlop) {
                        closeBadge.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
                        Haptics.tap(this)
                        dismissAnimated()
                    }
                    hittingClose = false
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    contacts.clear()
                    if (hittingClose) {
                        hittingClose = false
                        closeBadge.animate().scaleX(1f).scaleY(1f).setDuration(100).start()
                    }
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
