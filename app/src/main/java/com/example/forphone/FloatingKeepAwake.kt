package com.example.forphone

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.animation.doOnEnd
import kotlin.math.hypot
import kotlin.math.roundToInt

internal enum class KeepAwakeFloatMode { NONE, EXPANDED, CAPSULE, RECEIPT }

/**
 * Independent detached floating window for pinned Keep-Awake panels and compact capsules.
 *
 * Because this window is decoupled from [LightSidebar], pinning or collapsing Keep-Awake into a
 * capsule leaves the edge handle ([EdgeHandle]) continuously available at the screen edge so the
 * user can invoke other tools (Reference Image, Screen Snip, Snippet Blocks) concurrently.
 */
internal class FloatingKeepAwake(
    context: Context,
    private val onStart: (Int) -> Unit,
    private val onExtend: (Int) -> Unit,
    private val onStop: () -> Unit,
    private val onDismissed: () -> Unit
) {
    private val ctx = ContextThemeWrapper(context, android.R.style.Theme_Material_Light_NoActionBar)
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val ink = Color.rgb(52, 43, 66)
    private val paper = Color.rgb(251, 250, 255)
    private val lilac = Color.rgb(238, 232, 246)
    private val accent = 0xFF5843A4.toInt()
    private val glide = PathInterpolator(0.24f, 0.84f, 0.16f, 1f)

    var mode: KeepAwakeFloatMode = KeepAwakeFloatMode.NONE
        private set

    private var until = 0L
    private var sessionTotalMs = 0L
    private var hasPosition = false
    private var winX = 0
    private var winY = 0

    private val root = DraggableRoot(ctx)
    private var surface: FrameLayout? = null
    private var miniTimeView: TextView? = null
    private var progressTrack: View? = null
    private var progressFill: View? = null

    private val params = WindowManager.LayoutParams(
        -2, -2,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        title = "ForPhone 常亮置顶浮窗"
    }

    private val autoDismissReceipt = Runnable {
        if (mode == KeepAwakeFloatMode.RECEIPT) dismiss()
    }

    private val liveTick = object : Runnable {
        override fun run() {
            if (mode != KeepAwakeFloatMode.EXPANDED && mode != KeepAwakeFloatMode.CAPSULE) return
            if (until <= 0L) return
            val leftMs = (until - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            updateLiveReadouts(leftMs)
            if (leftMs > 0L) {
                val wait = (leftMs % 1000L).let { if (it < 45L) 1000L else it }
                root.postDelayed(this, wait)
            }
        }
    }

    val isShowing: Boolean
        get() = mode != KeepAwakeFloatMode.NONE && root.isAttachedToWindow

    fun setTemporarilyHidden(hidden: Boolean) {
        if (root.isAttachedToWindow) {
            root.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        }
    }

    fun showDetached(
        targetMode: KeepAwakeFloatMode,
        initialScreenX: Int?,
        initialScreenY: Int?,
        deadline: Long,
        totalMs: Long
    ) {
        root.removeCallbacks(autoDismissReceipt)
        until = deadline
        sessionTotalMs = totalMs
        if (initialScreenX != null && initialScreenY != null && !hasPosition) {
            winX = initialScreenX
            winY = initialScreenY - statusBarOffsetPx()
            hasPosition = true
        }
        switchToMode(targetMode, pulse = false)
    }

    fun focusOrExpand() {
        if (!isShowing) return
        if (mode == KeepAwakeFloatMode.CAPSULE) {
            switchToMode(KeepAwakeFloatMode.EXPANDED, pulse = true)
        } else {
            pulseAttention()
        }
    }

    fun sync(deadline: Long, totalMs: Long) {
        if (mode == KeepAwakeFloatMode.NONE) {
            until = deadline
            sessionTotalMs = totalMs
            return
        }
        val prevUntil = until
        until = deadline
        sessionTotalMs = totalMs

        if (prevUntil > 0L && deadline == 0L) {
            Haptics.tap(root)
            switchToMode(KeepAwakeFloatMode.RECEIPT, pulse = false)
            root.postDelayed(autoDismissReceipt, 1350L)
        } else if (prevUntil != deadline) {
            val target = if (mode == KeepAwakeFloatMode.CAPSULE && deadline > 0L) {
                KeepAwakeFloatMode.CAPSULE
            } else {
                KeepAwakeFloatMode.EXPANDED
            }
            switchToMode(target, pulse = false)
        } else {
            scheduleTick()
        }
    }

    fun dismiss() {
        root.removeCallbacks(autoDismissReceipt)
        root.removeCallbacks(liveTick)
        if (!root.isAttachedToWindow) {
            mode = KeepAwakeFloatMode.NONE
            hasPosition = false
            onDismissed()
            return
        }
        val panel = surface
        if (panel != null && ValueAnimator.areAnimatorsEnabled()) {
            ValueAnimator.ofFloat(1f, 0f).apply {
                duration = 135
                interpolator = glide
                addUpdateListener {
                    val v = it.animatedValue as Float
                    panel.alpha = v
                    val s = 0.90f + 0.10f * v
                    panel.scaleX = s
                    panel.scaleY = s
                }
                doOnEnd {
                    removeImmediate()
                    onDismissed()
                }
                start()
            }
        } else {
            removeImmediate()
            onDismissed()
        }
    }

    fun removeImmediate() {
        root.removeCallbacks(autoDismissReceipt)
        root.removeCallbacks(liveTick)
        mode = KeepAwakeFloatMode.NONE
        hasPosition = false
        surface = null
        miniTimeView = null
        progressTrack = null
        progressFill = null
        root.removeAllViews()
        if (root.isAttachedToWindow) {
            wm.removeViewImmediate(root)
        }
    }

    private fun pulseAttention() {
        val panel = surface ?: return
        Haptics.tap(root)
        panel.animate().scaleX(1.05f).scaleY(1.05f).setDuration(95).withEndAction {
            panel.animate().scaleX(1f).scaleY(1f).setDuration(140).setInterpolator(glide).start()
        }.start()
    }

    private fun widthDpFor(m: KeepAwakeFloatMode): Int = when (m) {
        KeepAwakeFloatMode.EXPANDED -> 174
        KeepAwakeFloatMode.CAPSULE -> 150
        KeepAwakeFloatMode.RECEIPT -> 114
        KeepAwakeFloatMode.NONE -> 0
    }

    private fun switchToMode(next: KeepAwakeFloatMode, pulse: Boolean) {
        if (next == KeepAwakeFloatMode.NONE) {
            dismiss()
            return
        }
        root.removeCallbacks(liveTick)
        mode = next
        renderContent()

        val panel = requireNotNull(surface)
        val contentW = ctx.dp(widthDpFor(mode))
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(contentW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val contentH = panel.measuredHeight.coerceAtLeast(1)
        val pad = ctx.dp(12)
        val winW = contentW + pad
        val winH = contentH + pad

        val dm = ctx.resources.displayMetrics
        if (!hasPosition) {
            val leftDock = ctx.options().getBoolean(LEFT, false)
            winX = if (leftDock) ctx.dp(10) else dm.widthPixels - winW - ctx.dp(10)
            winY = (dm.heightPixels * (0.5f + ctx.edgeOffsetY()) - winH / 2f).roundToInt()
            hasPosition = true
        }
        val (cx, cy) = clampToScreen(winX, winY, winW, winH)
        winX = cx
        winY = cy
        params.width = winW
        params.height = winH
        params.x = cx
        params.y = cy

        if (!root.isAttachedToWindow) {
            root.visibility = View.VISIBLE
            panel.alpha = 0f
            panel.scaleX = 0.93f
            panel.scaleY = 0.93f
            wm.addView(root, params)
            panel.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(175)
                .setInterpolator(glide)
                .start()
        } else {
            root.visibility = View.VISIBLE
            wm.updateViewLayout(root, params)
            if (pulse) pulseAttention()
        }
        scheduleTick()
    }

    private fun clampToScreen(x: Int, y: Int, w: Int, h: Int): Pair<Int, Int> {
        val dm = ctx.resources.displayMetrics
        val maxX = (dm.widthPixels - w).coerceAtLeast(0)
        val maxY = (dm.heightPixels - statusBarOffsetPx() - h - ctx.dp(12)).coerceAtLeast(0)
        return x.coerceIn(0, maxX) to y.coerceIn(ctx.dp(4), maxY.coerceAtLeast(ctx.dp(4)))
    }

    private fun statusBarOffsetPx(): Int {
        val resId = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) ctx.resources.getDimensionPixelSize(resId) else 0
    }

    private fun scheduleTick() {
        root.removeCallbacks(liveTick)
        if (until > 0L && (mode == KeepAwakeFloatMode.EXPANDED || mode == KeepAwakeFloatMode.CAPSULE)) {
            val leftMs = (until - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            updateLiveReadouts(leftMs)
            val wait = (leftMs % 1000L).let { if (it < 45L) 1000L else it }
            root.postDelayed(liveTick, wait)
        }
    }

    private fun updateLiveReadouts(leftMs: Long) {
        miniTimeView?.text = formatCountdownClock((leftMs + 999L) / 1000L)
        val track = progressTrack
        val fill = progressFill
        if (track != null && fill != null && sessionTotalMs > 0L) {
            val fraction = (leftMs.toFloat() / sessionTotalMs.toFloat()).coerceIn(0f, 1f)
            val totalW = track.width.takeIf { it > 0 } ?: ctx.dp(158)
            val targetW = (totalW * fraction).roundToInt().coerceAtLeast(if (leftMs > 0L) ctx.dp(3) else 0)
            if (fill.layoutParams.width != targetW) {
                fill.layoutParams = fill.layoutParams.apply { width = targetW }
            }
        }
    }

    private fun shape(color: Int, radius: Int, strokeColor: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = ctx.dp(radius).toFloat()
        if (strokeColor != 0) setStroke(ctx.dp(1).coerceAtLeast(1), strokeColor)
    }

    private fun label(value: String, size: Float = 13f, tabular: Boolean = false) = TextView(ctx).apply {
        text = value
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(ink)
        includeFontPadding = false
        if (tabular) fontFeatureSettings = "tnum"
    }

    private fun <T : View> bindTactile(
        view: T,
        normalColor: Int? = null,
        pressedColor: Int? = null,
        radiusDp: Int = 9,
        scaleDown: Float = 0.93f,
        haptic: HapticKind = HapticKind.Tap,
        onClick: () -> Unit
    ): T {
        view.isClickable = true
        view.isFocusable = true
        view.isHapticFeedbackEnabled = true
        if (normalColor != null) view.background = shape(normalColor, radiusDp)
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (v.isEnabled) {
                    v.animate().scaleX(scaleDown).scaleY(scaleDown).setDuration(85).setInterpolator(glide).start()
                    if (pressedColor != null) v.background = shape(pressedColor, radiusDp)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(145).setInterpolator(glide).start()
                    if (normalColor != null) v.background = shape(normalColor, radiusDp)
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

    private fun renderContent() {
        root.removeAllViews()
        surface = null
        miniTimeView = null
        progressTrack = null
        progressFill = null

        val cornerDp = if (mode == KeepAwakeFloatMode.EXPANDED) 16 else 19
        val panel = FrameLayout(ctx).apply {
            background = shape(paper, cornerDp, 0xFFD9D5E4.toInt())
            clipToOutline = true
            elevation = ctx.dpf(5f)
        }
        val pad = ctx.dp(6)
        val lp = FrameLayout.LayoutParams(ctx.dp(widthDpFor(mode)), -2).apply {
            setMargins(pad, pad, pad, pad)
        }
        root.addView(panel, lp)
        surface = panel

        when (mode) {
            KeepAwakeFloatMode.EXPANDED -> buildExpandedPanel(panel)
            KeepAwakeFloatMode.CAPSULE -> buildCapsulePanel(panel)
            KeepAwakeFloatMode.RECEIPT -> {
                panel.addView(
                    label("✓  已结束常亮", 12f).apply {
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextColor(0xFF26775A.toInt())
                    },
                    -1,
                    ctx.dp(40)
                )
            }
            KeepAwakeFloatMode.NONE -> Unit
        }
    }

    private fun buildExpandedPanel(panel: FrameLayout) {
        val active = until > 0L
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(8), ctx.dp(7), ctx.dp(8), ctx.dp(8))
        }
        val head = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        val titleView = label(if (active) "常亮中" else "屏幕常亮", 12f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            setPadding(ctx.dp(3), 0, ctx.dp(4), 0)
        }
        head.addView(titleView, LinearLayout.LayoutParams(0, -1, 1f))

        // Active Pin button: tapping unpins and dismisses this floating widget back to sidebar
        val unpinBtn = ImageButton(ctx).apply {
            setImageResource(R.drawable.rail_pin)
            setColorFilter(accent)
            setPadding(ctx.dp(6), ctx.dp(6), ctx.dp(6), ctx.dp(6))
            contentDescription = "取消置顶并收起浮窗"
        }
        bindTactile(
            view = unpinBtn,
            normalColor = lilac,
            pressedColor = 0xFFE0D5F0.toInt(),
            radiusDp = 8,
            scaleDown = 0.88f,
            haptic = HapticKind.Tap
        ) { dismiss() }
        head.addView(unpinBtn, LinearLayout.LayoutParams(ctx.dp(27), ctx.dp(27)).apply { rightMargin = ctx.dp(3) })

        var picker: EdgeClock? = null
        val verb = if (active) "结束" else "开始"
        val ctaBtn = label(verb, 11f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
        }
        bindTactile(
            view = ctaBtn,
            normalColor = if (active) 0xFF3E3159.toInt() else accent,
            pressedColor = if (active) 0xFF2B2140.toInt() else 0xFF473589.toInt(),
            radiusDp = 8,
            scaleDown = 0.92f,
            haptic = if (active) HapticKind.Stop else HapticKind.Confirm
        ) {
            if (active) {
                onStop()
            } else {
                val sec = requireNotNull(picker).seconds
                if (sec > 0) onStart(sec)
            }
        }
        head.addView(ctaBtn, ctx.dp(39), ctx.dp(26))
        col.addView(head, -1, ctx.dp(30))

        if (active) {
            val countdown = FlipCountdown(ctx, until).apply {
                contentDescription = "点按切换迷你胶囊，按住可拖动"
            }
            bindTactile(countdown, scaleDown = 0.97f, haptic = HapticKind.Tap) {
                switchToMode(KeepAwakeFloatMode.CAPSULE, pulse = false)
            }
            col.addView(countdown, LinearLayout.LayoutParams(-1, ctx.dp(54)).apply { topMargin = ctx.dp(5) })

            val track = FrameLayout(ctx).apply { background = shape(0xFFECE7F6.toInt(), 2) }
            val fill = View(ctx).apply { background = shape(accent, 2) }
            track.addView(fill, FrameLayout.LayoutParams(ctx.dp(158), -1))
            progressTrack = track
            progressFill = fill
            col.addView(track, LinearLayout.LayoutParams(-1, ctx.dp(3)).apply { topMargin = ctx.dp(5) })

            val footRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val capsuleBtn = label("收窄胶囊", 10f).apply { setTextColor(0xFF6B617A.toInt()) }
            bindTactile(
                view = capsuleBtn,
                normalColor = 0xFFF3F0FA.toInt(),
                pressedColor = lilac,
                radiusDp = 7,
                scaleDown = 0.93f,
                haptic = HapticKind.Tap
            ) { switchToMode(KeepAwakeFloatMode.CAPSULE, pulse = false) }
            footRow.addView(capsuleBtn, LinearLayout.LayoutParams(0, ctx.dp(22), 1f).apply { rightMargin = ctx.dp(5) })

            val extendChip = label("+5分", 10.5f).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(accent)
            }
            bindTactile(
                view = extendChip,
                normalColor = lilac,
                pressedColor = 0xFFE0D6F0.toInt(),
                radiusDp = 7,
                scaleDown = 0.92f,
                haptic = HapticKind.Confirm
            ) { onExtend(300) }
            footRow.addView(extendChip, LinearLayout.LayoutParams(ctx.dp(48), ctx.dp(22)))
            col.addView(footRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(6) })
        } else {
            val presetButtons = mutableListOf<Pair<Int, TextView>>()
            fun syncPreset(currentSec: Int) {
                ctaBtn.isEnabled = currentSec > 0
                ctaBtn.alpha = if (ctaBtn.isEnabled) 1f else 0.35f
                presetButtons.forEach { (sec, chip) ->
                    val match = currentSec == sec
                    chip.setTextColor(if (match) accent else 0xFF6A6275.toInt())
                    chip.background = shape(if (match) lilac else 0xFFF3F1F8.toInt(), 7)
                }
            }
            val initialSec = ctx.defaultSeconds()
            val clock = EdgeClock(ctx, initialSec) { sec -> syncPreset(sec) }
            picker = clock
            col.addView(clock, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(3) })

            val presetsRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            listOf(300 to "5分", 900 to "15分", 1800 to "30分").forEachIndexed { i, (sec, text) ->
                val chip = label(text, 10.5f).apply {
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                }
                presetButtons += sec to chip
                bindTactile(chip, scaleDown = 0.91f, haptic = HapticKind.Tick) {
                    clock.setSeconds(sec, animate = true)
                    syncPreset(sec)
                }
                presetsRow.addView(chip, LinearLayout.LayoutParams(0, ctx.dp(22), 1f).apply {
                    if (i > 0) leftMargin = ctx.dp(5)
                })
            }
            syncPreset(initialSec)
            col.addView(presetsRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(5) })
        }
        panel.addView(col)
    }

    private fun buildCapsulePanel(panel: FrameLayout) {
        val leftMs = (until - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(8), ctx.dp(5), ctx.dp(5), ctx.dp(5))
        }
        val expandZone = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "点按展开常亮面板，按住可自由拖动"
        }
        expandZone.addView(
            ImageView(ctx).apply {
                setImageResource(R.drawable.ic_sun)
                setColorFilter(accent)
            },
            LinearLayout.LayoutParams(ctx.dp(14), ctx.dp(14))
        )
        val clockLabel = label(formatCountdownClock((leftMs + 999L) / 1000L), 12.5f, tabular = true).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(accent)
            setPadding(ctx.dp(4), 0, ctx.dp(3), 0)
        }
        miniTimeView = clockLabel
        expandZone.addView(clockLabel)
        bindTactile(
            view = expandZone,
            normalColor = Color.TRANSPARENT,
            pressedColor = lilac,
            radiusDp = 12,
            scaleDown = 0.95f,
            haptic = HapticKind.Tap
        ) { switchToMode(KeepAwakeFloatMode.EXPANDED, pulse = false) }
        row.addView(expandZone, LinearLayout.LayoutParams(0, ctx.dp(28), 1f))

        val stopChip = label("结束", 10.5f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            contentDescription = "结束常亮"
        }
        bindTactile(
            view = stopChip,
            normalColor = 0xFF3E3159.toInt(),
            pressedColor = 0xFF2D2242.toInt(),
            radiusDp = 11,
            scaleDown = 0.91f,
            haptic = HapticKind.Stop
        ) { onStop() }
        row.addView(stopChip, LinearLayout.LayoutParams(ctx.dp(35), ctx.dp(24)).apply { rightMargin = ctx.dp(3) })

        val hideBtn = object : View(ctx) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = context.dpf(1.6f)
                strokeCap = Paint.Cap.ROUND
                color = 0xFF6E657B.toInt()
            }
            override fun onDraw(canvas: Canvas) {
                val cx = width / 2f
                val cy = height / 2f
                val half = context.dpf(3.8f)
                canvas.drawLine(cx - half, cy, cx + half, cy, p)
            }
        }.apply {
            contentDescription = "隐藏胶囊，继续后台常亮"
        }
        bindTactile(
            view = hideBtn,
            normalColor = 0xFFF2EFF8.toInt(),
            pressedColor = lilac,
            radiusDp = 12,
            scaleDown = 0.88f,
            haptic = HapticKind.Tap
        ) { dismiss() }
        row.addView(hideBtn, LinearLayout.LayoutParams(ctx.dp(24), ctx.dp(24)))

        panel.addView(row, -1, ctx.dp(38))
    }

    private inner class DraggableRoot(context: Context) : FrameLayout(context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downRawX = 0f
        private var downRawY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false

        init {
            clipChildren = false
            clipToPadding = false
            isHapticFeedbackEnabled = true
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (hypot(ev.rawX - downRawX, ev.rawY - downRawY) > slop) {
                        dragging = true
                        Haptics.tick(this, throttleMs = 60L)
                        surface?.animate()?.scaleX(1.025f)?.scaleY(1.025f)?.setDuration(95)?.start()
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
            }
            return super.onInterceptTouchEvent(ev)
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!dragging && hypot(dx, dy) > slop) {
                        dragging = true
                        Haptics.tick(this, throttleMs = 60L)
                        surface?.animate()?.scaleX(1.025f)?.scaleY(1.025f)?.setDuration(95)?.start()
                    }
                    if (dragging) {
                        val (cx, cy) = clampToScreen(
                            startX + dx.roundToInt(),
                            startY + dy.roundToInt(),
                            params.width,
                            params.height
                        )
                        winX = cx
                        winY = cy
                        params.x = cx
                        params.y = cy
                        if (isAttachedToWindow) wm.updateViewLayout(this, params)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        surface?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(135)?.setInterpolator(glide)?.start()
                        Haptics.gestureEnd(this)
                    }
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }
    }
}
