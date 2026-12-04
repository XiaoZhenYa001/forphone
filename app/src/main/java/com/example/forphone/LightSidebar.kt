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
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.animation.doOnEnd
import androidx.core.view.doOnPreDraw
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Edge-anchored quick sidebar and pinned floating tool panels.
 *
 * Universal Pinned / Capsule Interaction Rule:
 * Any sidebar tool panel in pinned state ([pinned] == true), as well as any compact capsule mode
 * ([Page.MINI]), supports free 2D single-finger dragging anywhere within safe screen bounds,
 * preserves floating coordinates across expanded <-> capsule transitions, and glides back to the
 * docked screen edge when unpinned or returning to [Page.TOOLS].
 */
internal class LightSidebar(
    context: Context,
    private val onStart: (Int) -> Unit,
    private val onExtend: (Int) -> Unit,
    private val onStop: () -> Unit,
    private val onCloseReference: () -> Unit
) {
    private val ctx = ContextThemeWrapper(context, android.R.style.Theme_Material_Light_NoActionBar)
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val ink = Color.rgb(52, 43, 66)
    private val paper = Color.rgb(251, 250, 255)
    private val lilac = Color.rgb(238, 232, 246)
    private val accent = 0xFF5843A4.toInt()

    private var root = EdgeFrame(ctx)
    private var activeBounds: WindowManager.LayoutParams? = null
    private var outgoing: EdgeFrame? = null
    private var openness = 0f
    private var openingMotion: ValueAnimator? = null
    private var dockReturnMotion: ValueAnimator? = null

    private var pinned = false
    private var offsetYFraction = DEFAULT_EDGE_OFFSET_Y
    private var floatingMoved = false
    private var floatingInwardX = 0
    private var floatingCenterY = 0

    private val handle = EdgeHandle(
        ctx = ctx,
        onPress = { cancelOpening(); openness },
        dragTo = { p -> prepareOpen(); paintOpen(p) },
        settle = { open -> settleOpen(open) },
        onMoveVertical = { dyPx -> moveVerticalBy(dyPx) },
        onCommitVertical = { ctx.options().edit().putFloat(EDGE_OFFSET_Y, offsetYFraction).apply() }
    )

    private val params = WindowManager.LayoutParams(
        -2, -2,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT
    ).apply { title = "ForPhone 侧栏面板" }

    private val handleParams = WindowManager.LayoutParams(
        ctx.dp(27), ctx.dp(96),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply { title = "ForPhone 侧栏把手" }

    private enum class Page { GRIP, TOOLS, TIMER, MINI, DEFAULT, REFERENCE, RECEIPT }
    private var page = Page.GRIP
    private var dockOnLeft = false
    private var until = 0L
    private var sessionTotalMs = 0L
    private var hasReference = false
    private var settings = false
    private var progress = 0f
    private var direction = 1f
    private var settingFace: View? = null
    private var toolFace: View? = null
    private var pager: TextView? = null
    private var motion: ValueAnimator? = null
    private var surface: FrameLayout? = null
    private var pip: View? = null
    private var railScroll: ScrollView? = null
    private var savedScroll = 0
    private var originY = 0.5f
    private var openTarget = false

    private var miniTimeView: TextView? = null
    private var progressTrack: View? = null
    private var progressFill: View? = null

    private val glide = PathInterpolator(0.24f, 0.84f, 0.16f, 1f)
    private val dismissReceipt = Runnable { if (page == Page.RECEIPT) collapse() }
    private val liveSecondTick = object : Runnable {
        override fun run() {
            if (!openTarget || until <= 0L || (page != Page.TIMER && page != Page.MINI)) return
            val leftMs = (until - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            updateLiveReadouts(leftMs)
            if (leftMs > 0L) {
                val wait = (leftMs % 1000L).let { if (it < 45L) 1000L else it }
                root.postDelayed(this, wait)
            }
        }
    }

    private fun widthOf(p: Page) = when (p) {
        Page.GRIP -> 0
        Page.TOOLS -> 54
        Page.TIMER, Page.DEFAULT, Page.REFERENCE -> 174
        Page.MINI -> 150
        Page.RECEIPT -> 114
    }

    private val sideGravity get() = if (dockOnLeft) Gravity.LEFT else Gravity.RIGHT

    private fun computeHomeYOffsetPx(fraction: Float = offsetYFraction): Int =
        (ctx.resources.displayMetrics.heightPixels * fraction.coerceIn(MIN_EDGE_OFFSET_Y, MAX_EDGE_OFFSET_Y)).roundToInt()

    private fun clampFloatingCoords(inwardX: Int, centerY: Int, winW: Int, winH: Int): Pair<Int, Int> {
        val dm = ctx.resources.displayMetrics
        val maxInwardX = (dm.widthPixels - winW).coerceAtLeast(0)
        val maxAbsY = ((dm.heightPixels - winH) / 2 - ctx.dp(20)).coerceAtLeast(0)
        return inwardX.coerceIn(0, maxInwardX) to centerY.coerceIn(-maxAbsY, maxAbsY)
    }

    private fun applyFloatingPosition(inwardX: Int, centerY: Int) {
        val bounds = activeBounds ?: return
        val w = bounds.width.takeIf { it > 0 } ?: (ctx.dp(widthOf(page)) + ctx.dp(14))
        val h = bounds.height.takeIf { it > 0 } ?: root.height.coerceAtLeast(ctx.dp(48))
        val (cx, cy) = clampFloatingCoords(inwardX, centerY, w, h)
        floatingInwardX = cx
        floatingCenterY = cy
        bounds.x = cx
        bounds.y = cy
        if (root.isAttachedToWindow) {
            wm.updateViewLayout(root, bounds)
        }
    }

    private fun animateBackToHomeDock() {
        dockReturnMotion?.cancel()
        if (!floatingMoved) return
        val targetX = 0
        val targetY = computeHomeYOffsetPx()
        if (!ValueAnimator.areAnimatorsEnabled() || !root.isAttachedToWindow) {
            floatingMoved = false
            applyFloatingPosition(targetX, targetY)
            return
        }
        val fromX = floatingInwardX
        val fromY = floatingCenterY
        dockReturnMotion = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 205
            interpolator = glide
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val curX = (fromX + (targetX - fromX) * f).roundToInt()
                val curY = (fromY + (targetY - fromY) * f).roundToInt()
                applyFloatingPosition(curX, curY)
            }
            doOnEnd {
                floatingMoved = false
                dockReturnMotion = null
            }
            start()
        }
    }

    private fun resetFloatingToHome() {
        dockReturnMotion?.cancel()
        dockReturnMotion = null
        floatingMoved = false
        floatingInwardX = 0
        floatingCenterY = computeHomeYOffsetPx()
    }

    private fun moveVerticalBy(dyPx: Float) {
        val screenH = ctx.resources.displayMetrics.heightPixels.coerceAtLeast(1)
        offsetYFraction = (offsetYFraction + dyPx / screenH).coerceIn(MIN_EDGE_OFFSET_Y, MAX_EDGE_OFFSET_Y)
        val yPx = computeHomeYOffsetPx(offsetYFraction)
        params.y = yPx
        handleParams.y = yPx
        if (handle.isAttachedToWindow) wm.updateViewLayout(handle, handleParams)
    }

    fun sync(
        leftEdge: Boolean,
        offsetYFraction: Float,
        deadline: Long,
        totalMs: Long,
        hasReference: Boolean
    ) {
        val previousEnd = until
        val previousRef = this.hasReference
        val movedSide = leftEdge != dockOnLeft
        val movedY = abs(offsetYFraction - this.offsetYFraction) > 0.002f
        dockOnLeft = leftEdge
        this.offsetYFraction = offsetYFraction.coerceIn(MIN_EDGE_OFFSET_Y, MAX_EDGE_OFFSET_Y)
        until = deadline
        sessionTotalMs = totalMs
        this.hasReference = hasReference

        params.gravity = Gravity.CENTER_VERTICAL or sideGravity
        params.y = computeHomeYOffsetPx(this.offsetYFraction)
        handleParams.gravity = params.gravity
        handleParams.y = params.y
        handle.dockLeft = dockOnLeft
        handle.active = deadline > 0L || hasReference
        handle.invalidate()

        if (!handle.isAttachedToWindow) wm.addView(handle, handleParams)
        else if (movedSide || movedY) wm.updateViewLayout(handle, handleParams)

        if (movedSide && page != Page.GRIP) {
            finishClosed()
            return
        } else if (movedY && !floatingMoved && root.isAttachedToWindow) {
            activeBounds?.let { b ->
                b.y = params.y
                floatingCenterY = params.y
                wm.updateViewLayout(root, b)
            }
        }

        if (page == Page.GRIP) return

        val refChanged = previousRef != hasReference
        val timerChanged = previousEnd != deadline
        if (!timerChanged && !refChanged) {
            if (deadline > 0L && (page == Page.TIMER || page == Page.MINI)) scheduleLiveTick()
            return
        }

        if ((page == Page.TIMER || page == Page.MINI) && previousEnd > 0L && deadline == 0L && openTarget) {
            Haptics.tap(handle)
            show(Page.RECEIPT)
            root.postDelayed(dismissReceipt, 1400)
        } else if (page == Page.REFERENCE && !hasReference && openTarget) {
            show(Page.TOOLS)
        } else if (openTarget && page in listOf(Page.TIMER, Page.MINI, Page.TOOLS, Page.REFERENCE)) {
            val targetPage = if (page == Page.MINI && deadline > 0L) Page.MINI else if (page == Page.MINI) Page.TIMER else page
            show(targetPage, animate = timerChanged && (previousEnd == 0L || deadline == 0L))
        }
    }

    fun collapse() {
        pinned = false
        settleOpen(false)
    }

    fun remove() {
        finishClosed()
        if (handle.isAttachedToWindow) wm.removeViewImmediate(handle)
    }

    private fun cancelOpening() {
        val old = openingMotion
        openingMotion = null
        old?.cancel()
    }

    private fun removeOutgoing() {
        val previous = outgoing ?: return
        outgoing = null
        previous.getChildAt(0)?.animate()?.cancel()
        if (previous.isAttachedToWindow) wm.removeViewImmediate(previous)
    }

    private fun finishClosed() {
        removeOutgoing()
        cancelOpening()
        dockReturnMotion?.cancel()
        dockReturnMotion = null
        motion?.cancel()
        root.removeCallbacks(dismissReceipt)
        root.removeCallbacks(liveSecondTick)
        surface?.animate()?.cancel()
        root.removeAllViews()
        if (root.isAttachedToWindow) wm.removeViewImmediate(root)
        activeBounds = null
        page = Page.GRIP
        surface = null
        miniTimeView = null
        progressTrack = null
        progressFill = null
        pinned = false
        resetFloatingToHome()
        settings = false
        railScroll = null
        openTarget = false
        paintOpen(0f)
    }

    private fun prepareOpen() {
        if (page == Page.GRIP) {
            resetFloatingToHome()
            show(Page.TOOLS, false)
        }
    }

    private fun settleOpen(open: Boolean) {
        cancelOpening()
        if (open) prepareOpen() else pinned = false
        openTarget = open
        val end = if (open) 1f else 0f
        if (end == openness || !ValueAnimator.areAnimatorsEnabled()) {
            if (open) {
                paintOpen(1f)
                scheduleLiveTick()
            } else {
                finishClosed()
            }
            return
        }
        val anim = ValueAnimator.ofFloat(openness, end)
        openingMotion = anim
        anim.duration = (210 * abs(end - openness)).toLong().coerceAtLeast(65)
        anim.interpolator = glide
        anim.addUpdateListener { paintOpen(it.animatedValue as Float) }
        anim.doOnEnd {
            if (openingMotion === anim) {
                openingMotion = null
                if (open) {
                    paintOpen(1f)
                    scheduleLiveTick()
                } else {
                    finishClosed()
                }
            }
        }
        anim.start()
    }

    private fun paintOpen(value: Float) {
        openness = value.coerceIn(0f, 1f)
        handle.alpha = 1f - openness
        handle.visibility = if (openness == 1f && !handle.tracking) View.INVISIBLE else View.VISIBLE
        root.alpha = openness
        surface?.apply {
            val fullW = ctx.dp(widthOf(page)).toFloat()
            if (floatingMoved) {
                pivotX = fullW / 2f
                pivotY = height / 2f
                translationX = 0f
                val s = 0.90f + 0.10f * openness
                scaleX = s
                scaleY = s
            } else {
                pivotX = if (dockOnLeft) 0f else fullW
                pivotY = height / 2f
                scaleX = 1f
                scaleY = 1f
                translationX = (if (dockOnLeft) -1f else 1f) * fullW * (1f - openness) * 0.85f
            }
        }
    }

    private fun show(next: Page, animate: Boolean = true) {
        root.removeCallbacks(dismissReceipt)
        root.removeCallbacks(liveSecondTick)
        dockReturnMotion?.cancel()
        dockReturnMotion = null
        motion?.cancel()
        removeOutgoing()

        val previousRoot = root
        val previousPanel = surface
        val preservePin = next == Page.MINI ||
            (next == Page.TIMER && page == Page.MINI) ||
            (next == page && pinned)

        previousPanel?.animate()?.cancel()
        pinned = if (next == Page.MINI) true else preservePin

        // Preserve custom floating position across pinned <-> capsule transitions; reset when returning to edge rail
        if (!pinned || next == Page.TOOLS || next == Page.GRIP) {
            resetFloatingToHome()
        }

        page = next
        root = EdgeFrame(ctx)
        render()

        val panel = requireNotNull(surface)
        val w = ctx.dp(widthOf(page))
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val h = panel.measuredHeight.coerceAtLeast(1)
        val winW = w + ctx.dp(14)
        val winH = h + ctx.dp(12)

        val (targetX, targetY) = if (floatingMoved) {
            clampFloatingCoords(floatingInwardX, floatingCenterY, winW, winH).also {
                floatingInwardX = it.first
                floatingCenterY = it.second
            }
        } else {
            0 to computeHomeYOffsetPx()
        }

        val bounds = WindowManager.LayoutParams().apply {
            copyFrom(params)
            width = winW
            height = winH
            x = targetX
            y = targetY
        }
        activeBounds = bounds

        if (previousRoot.isAttachedToWindow) outgoing = previousRoot
        wm.addView(root, bounds)
        paintOpen(openness)
        scheduleLiveTick()

        if (outgoing == null || previousPanel == null) return
        val morph = animate && openness == 1f && ValueAnimator.areAnimatorsEnabled()
        val prevW = previousPanel.width.coerceAtLeast(1)
        val prevH = previousPanel.height.coerceAtLeast(1)
        val expanding = w >= prevW

        if (morph) {
            panel.alpha = 0f
            panel.pivotX = if (dockOnLeft) 0f else w.toFloat()
            panel.pivotY = h / 2f
            if (expanding) {
                panel.scaleX = (prevW.toFloat() / w).coerceIn(0.25f, 1f)
                panel.scaleY = (prevH.toFloat() / h).coerceIn(0.25f, 1f)
            } else {
                panel.scaleX = 0.94f
                panel.scaleY = 0.94f
                panel.translationX = (if (dockOnLeft) -1f else 1f) * ctx.dpf(5f)
            }
        }

        val handoff = Runnable {
            if (surface !== panel || outgoing !== previousRoot) return@Runnable
            if (!morph || !openTarget) {
                panel.alpha = 1f; panel.scaleX = 1f; panel.scaleY = 1f; panel.translationX = 0f
                removeOutgoing()
                return@Runnable
            }
            previousPanel.pivotX = if (dockOnLeft) 0f else prevW.toFloat()
            previousPanel.pivotY = prevH / 2f
            if (expanding) {
                previousPanel.animate()
                    .alpha(0f)
                    .setDuration(105)
                    .start()
            } else {
                previousPanel.animate()
                    .scaleX((w.toFloat() / prevW).coerceIn(0.2f, 1f))
                    .scaleY((h.toFloat() / prevH).coerceIn(0.2f, 1f))
                    .alpha(0f)
                    .setDuration(165)
                    .setInterpolator(glide)
                    .start()
            }
            panel.animate()
                .scaleX(1f)
                .scaleY(1f)
                .translationX(0f)
                .alpha(1f)
                .setDuration(195)
                .setInterpolator(glide)
                .withEndAction { if (outgoing === previousRoot) removeOutgoing() }
                .start()
        }
        panel.doOnPreDraw {
            if (panel.isHardwareAccelerated) panel.viewTreeObserver.registerFrameCommitCallback(handoff)
            else panel.postOnAnimation(handoff)
        }
    }

    private fun scheduleLiveTick() {
        root.removeCallbacks(liveSecondTick)
        if (openTarget && until > 0L && (page == Page.TIMER || page == Page.MINI)) {
            val leftMs = (until - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            updateLiveReadouts(leftMs)
            val wait = (leftMs % 1000L).let { if (it < 45L) 1000L else it }
            root.postDelayed(liveSecondTick, wait)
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
        if (normalColor != null) {
            view.background = shape(normalColor, radiusDp)
        }
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (v.isEnabled) {
                        v.animate().scaleX(scaleDown).scaleY(scaleDown).setDuration(85).setInterpolator(glide).start()
                        if (pressedColor != null) v.background = shape(pressedColor, radiusDp)
                    }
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

    private fun render() {
        surface?.animate()?.cancel()
        railScroll?.let { savedScroll = it.scrollY }
        railScroll = null
        root.removeAllViews()
        surface = null
        toolFace = null
        settingFace = null
        pager = null
        pip = null
        miniTimeView = null
        progressTrack = null
        progressFill = null
        root.clipChildren = false

        val cornerDp = when (page) {
            Page.MINI, Page.RECEIPT -> 19
            Page.TIMER, Page.DEFAULT, Page.REFERENCE -> 16
            else -> 17
        }
        val panel = FrameLayout(ctx).apply {
            background = shape(paper, cornerDp, 0xFFD9D5E4.toInt())
            clipToOutline = true
            elevation = ctx.dp(4).toFloat()
            isFocusableInTouchMode = true
        }
        val frame = FrameLayout.LayoutParams(ctx.dp(widthOf(page)), -2, Gravity.CENTER_VERTICAL or sideGravity)
        if (dockOnLeft) frame.leftMargin = ctx.dp(9) else frame.rightMargin = ctx.dp(9)
        frame.topMargin = ctx.dp(6)
        frame.bottomMargin = ctx.dp(6)
        root.addView(panel, frame)
        surface = panel

        when (page) {
            Page.TOOLS -> toolColumn()
            Page.TIMER -> timePanel(editDefault = false)
            Page.DEFAULT -> timePanel(editDefault = true)
            Page.REFERENCE -> referencePanel()
            Page.MINI -> miniCapsulePanel()
            Page.RECEIPT -> {
                panel.addView(
                    label("✓  已结束常亮", 12f).apply {
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextColor(0xFF26775A.toInt())
                        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                    },
                    -1,
                    ctx.dp(40)
                )
            }
            Page.GRIP -> Unit
        }
    }

    private fun toolColumn() {
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(5), ctx.dp(5), ctx.dp(5), ctx.dp(4))
        }
        val stack = FrameLayout(ctx)
        val tools = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val prefs = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(lilac, 12)
        }

        fun addRow(group: LinearLayout, item: ToolItem, index: Int, settingsRow: Boolean) {
            if (index > 0) {
                group.addView(
                    View(ctx).apply { background = shape(0x2BA796B8, 1) },
                    LinearLayout.LayoutParams(-1, ctx.dp(1).coerceAtLeast(1)).apply {
                        leftMargin = ctx.dp(9)
                        rightMargin = ctx.dp(9)
                    }
                )
            }
            val action = requireNotNull(item.edge)
            val isRunningRow = !settingsRow && when (action) {
                EdgeAction.KeepAwake -> until > 0L
                EdgeAction.ReferenceImage -> hasReference
            }
            val baseBg = when {
                settingsRow -> Color.TRANSPARENT
                isRunningRow -> lilac
                else -> Color.TRANSPARENT
            }
            val pressedBg = if (settingsRow) 0xFFE2D8EE.toInt() else 0xFFEAE3F5.toInt()
            val row = FrameLayout(ctx).apply {
                val iconRes = when (action) {
                    EdgeAction.KeepAwake -> R.drawable.ic_sun
                    EdgeAction.ReferenceImage -> R.drawable.ic_crop
                }
                val icon = ImageView(ctx).apply {
                    setImageResource(iconRes)
                    setColorFilter(if (isRunningRow) accent else ink)
                    if (settingsRow) {
                        translationX = -ctx.dp(2).toFloat()
                        translationY = translationX
                    }
                }
                val size = ctx.dp(if (settingsRow) 18 else 19)
                addView(icon, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
                if (settingsRow) {
                    addView(
                        ImageView(ctx).apply {
                            setImageResource(R.drawable.rail_adjust)
                            background = shape(lilac, 4)
                        },
                        FrameLayout.LayoutParams(ctx.dp(13), ctx.dp(12)).apply {
                            leftMargin = ctx.dp(23)
                            topMargin = ctx.dp(26)
                        }
                    )
                } else if (isRunningRow) {
                    addView(
                        View(ctx).apply { background = shape(accent, 3) },
                        FrameLayout.LayoutParams(ctx.dp(5), ctx.dp(5), Gravity.TOP or Gravity.END).apply {
                            topMargin = ctx.dp(8)
                            rightMargin = ctx.dp(8)
                        }
                    )
                }
                contentDescription = item.name + if (settingsRow) "设置" else if (isRunningRow) "（运行中）" else ""
            }
            bindTactile(
                view = row,
                normalColor = baseBg,
                pressedColor = pressedBg,
                radiusDp = 10,
                scaleDown = 0.92f,
                haptic = HapticKind.Tap
            ) {
                when (action) {
                    EdgeAction.KeepAwake -> show(if (settingsRow) Page.DEFAULT else Page.TIMER)
                    EdgeAction.ReferenceImage -> {
                        if (!settingsRow && !hasReference) {
                            collapse()
                            ReferenceCropActivity.openPicker(ctx)
                        } else {
                            show(Page.REFERENCE)
                        }
                    }
                }
            }
            group.addView(row, -1, ctx.dp(48))
        }

        sidebarTools.forEachIndexed { idx, item ->
            addRow(tools, item, idx, false)
            addRow(prefs, item, idx, true)
        }
        stack.addView(tools, -1, -2)
        stack.addView(prefs, -1, -2)
        toolFace = tools
        settingFace = prefs

        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            addView(stack)
        }
        railScroll = scroll
        val contentH = ctx.dp(48) * sidebarTools.size + ctx.dp(1).coerceAtLeast(1) * (sidebarTools.size - 1).coerceAtLeast(0)
        val height = minOf(
            contentH,
            ctx.dp(250),
            (ctx.resources.displayMetrics.heightPixels * 0.4f).toInt()
        )
        column.addView(scroll, -1, height)
        scroll.post { scroll.scrollTo(0, savedScroll) }

        val foot = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            contentDescription = "切换工具和设置"
        }
        pager = label("", 9.5f).apply { setTextColor(0xFF73687F.toInt()) }
        foot.addView(pager)
        val dots = FrameLayout(ctx)
        for (x in listOf(0, 10)) {
            dots.addView(
                View(ctx).apply { background = shape(0xFFD6CCDF.toInt(), 2) },
                FrameLayout.LayoutParams(ctx.dp(8), -1).apply { leftMargin = ctx.dp(x) }
            )
        }
        pip = View(ctx).apply { background = shape(0xFF806394.toInt(), 2) }
        dots.addView(pip, ctx.dp(8), -1)
        foot.addView(dots, LinearLayout.LayoutParams(ctx.dp(18), ctx.dp(3)).apply { topMargin = ctx.dp(3) })
        bindTactile(
            view = foot,
            normalColor = Color.TRANSPARENT,
            pressedColor = 0xFFEEE8F6.toInt(),
            radiusDp = 8,
            scaleDown = 0.92f,
            haptic = HapticKind.Tick
        ) { animateFace(!settings) }
        column.addView(foot, -1, ctx.dp(31))

        surface?.addView(column)
        paintFace(if (settings) 1f else 0f)
        updateFaceActions()
    }

    private fun paintFace(value: Float) {
        progress = value.coerceIn(0f, 1f)
        val w = ctx.dp(44)
        val h = ctx.dp(49) * sidebarTools.size
        val viewport = railScroll?.height?.takeIf { it > 0 } ?: h
        val scrollY = railScroll?.scrollY ?: 0
        val cut = (w * (1 - progress)).roundToInt()
        val top = scrollY + (viewport * originY * (1 - progress)).roundToInt()
        val bottom = scrollY + viewport - (viewport * (1 - originY) * (1 - progress)).roundToInt()
        pip?.translationX = ctx.dp(10) * progress
        settingFace?.clipBounds = if (progress >= 1f) null else Rect(
            if (direction < 0) cut else 0,
            top,
            if (direction < 0) w else w - cut,
            bottom
        )
        settingFace?.visibility = if (progress == 0f) View.INVISIBLE else View.VISIBLE
    }

    private fun updateFaceActions() {
        toolFace?.importantForAccessibility =
            if (settings) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_YES
        settingFace?.importantForAccessibility =
            if (settings) View.IMPORTANT_FOR_ACCESSIBILITY_YES else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        pager?.text = if (settings) "设置" else "工具"
    }

    private fun animateFace(toSettings: Boolean) {
        motion?.cancel()
        settings = toSettings
        updateFaceActions()
        val end = if (settings) 1f else 0f
        if (!ValueAnimator.areAnimatorsEnabled() || progress == end) {
            paintFace(end)
            return
        }
        motion = ValueAnimator.ofFloat(progress, end).apply {
            duration = (155 * abs(end - progress)).toLong().coerceAtLeast(60)
            interpolator = DecelerateInterpolator()
            addUpdateListener { paintFace(it.animatedValue as Float) }
            start()
        }
    }

    private fun pinButton(): ImageButton {
        val button = ImageButton(ctx)
        fun reflect() {
            button.setImageResource(R.drawable.rail_pin)
            button.setColorFilter(if (pinned) accent else 0xFF706979.toInt())
            button.background = shape(if (pinned) lilac else Color.TRANSPARENT, 8)
            button.isSelected = pinned
            button.contentDescription = if (pinned) "取消置顶（恢复贴边）" else "置顶面板（可自由拖动位置）"
        }
        button.setPadding(ctx.dp(6), ctx.dp(6), ctx.dp(6), ctx.dp(6))
        reflect()
        bindTactile(button, scaleDown = 0.88f, haptic = HapticKind.Tap) {
            pinned = !pinned
            reflect()
            if (!pinned && floatingMoved) {
                animateBackToHomeDock()
            }
        }
        return button
    }

    /**
     * Compact capsule View: supports 2D free-screen dragging anywhere, 1-tap expand back to TIMER
     * (preserving floating position), 1-tap stop, and 1-tap hide-to-edge while keeping timer running.
     */
    private fun miniCapsulePanel() {
        val leftMs = (until - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(8), ctx.dp(5), ctx.dp(5), ctx.dp(5))
        }
        val expandZone = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "点按展开详情，按住可自由拖动"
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
        ) { show(Page.TIMER) }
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

        // Hide-to-edge icon button (keeps timer active in background)
        val foldIcon = object : View(ctx) {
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
            contentDescription = "收起胶囊至侧边，继续常亮"
        }
        bindTactile(
            view = foldIcon,
            normalColor = 0xFFF2EFF8.toInt(),
            pressedColor = lilac,
            radiusDp = 12,
            scaleDown = 0.88f,
            haptic = HapticKind.Tap
        ) { collapse() }
        row.addView(foldIcon, LinearLayout.LayoutParams(ctx.dp(24), ctx.dp(24)))

        surface?.addView(row, -1, ctx.dp(38))
    }

    /**
     * Sidebar Reference Image quick-control panel (also supports Pin + 2D free drag per universal rule).
     */
    private fun referencePanel() {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(8), ctx.dp(7), ctx.dp(8), ctx.dp(8))
        }
        val head = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        val back = label("悬浮参考图", 12f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            contentDescription = "返回工具"
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.rail_back, 0, 0, 0)
            compoundDrawablePadding = ctx.dp(1)
            setPadding(ctx.dp(2), 0, ctx.dp(4), 0)
        }
        bindTactile(
            view = back,
            normalColor = Color.TRANSPARENT,
            pressedColor = lilac,
            radiusDp = 8,
            scaleDown = 0.95f,
            haptic = HapticKind.Tap
        ) { show(Page.TOOLS) }
        head.addView(back, LinearLayout.LayoutParams(0, -1, 1f))
        head.addView(pinButton(), LinearLayout.LayoutParams(ctx.dp(27), ctx.dp(27)))
        col.addView(head, -1, ctx.dp(29))

        val pickBtn = label(if (hasReference) "换一张图" else "选图框选", 11.5f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
        }
        bindTactile(
            view = pickBtn,
            normalColor = accent,
            pressedColor = 0xFF473589.toInt(),
            radiusDp = 9,
            scaleDown = 0.94f,
            haptic = HapticKind.Confirm
        ) {
            if (!pinned) collapse()
            ReferenceCropActivity.openPicker(ctx)
        }
        col.addView(pickBtn, LinearLayout.LayoutParams(-1, ctx.dp(31)).apply { topMargin = ctx.dp(6) })

        if (hasReference) {
            val subRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            if (ReferenceStore.sourceBitmap != null) {
                val recropBtn = label("重裁选区", 10.5f).apply {
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(accent)
                }
                bindTactile(
                    view = recropBtn,
                    normalColor = lilac,
                    pressedColor = 0xFFE0D6F0.toInt(),
                    radiusDp = 8,
                    scaleDown = 0.93f,
                    haptic = HapticKind.Tap
                ) {
                    if (!pinned) collapse()
                    ReferenceCropActivity.openRecrop(ctx)
                }
                subRow.addView(recropBtn, LinearLayout.LayoutParams(0, ctx.dp(26), 1f).apply { rightMargin = ctx.dp(5) })
            }
            val closeBtn = label("关闭贴图", 10.5f).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(0xFF3E3159.toInt())
            }
            bindTactile(
                view = closeBtn,
                normalColor = 0xFFEDEAF4.toInt(),
                pressedColor = 0xFFDFDAE9.toInt(),
                radiusDp = 8,
                scaleDown = 0.93f,
                haptic = HapticKind.Stop
            ) { onCloseReference() }
            subRow.addView(closeBtn, LinearLayout.LayoutParams(0, ctx.dp(26), 1f))
            col.addView(subRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(5) })
        } else {
            col.addView(
                label("也可从相册分享到 ForPhone", 10f).apply { setTextColor(0xFF716A79.toInt()) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(6) }
            )
        }

        surface?.addView(col)
    }

    private fun timePanel(editDefault: Boolean) {
        val active = !editDefault && until > 0L
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(8), ctx.dp(7), ctx.dp(8), ctx.dp(8))
        }
        val head = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        val title = when {
            editDefault -> "默认时长"
            active -> "常亮中"
            else -> "屏幕常亮"
        }
        val back = label(title, 12f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            contentDescription = if (editDefault) "返回设置面" else "返回工具"
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.rail_back, 0, 0, 0)
            compoundDrawablePadding = ctx.dp(1)
            setPadding(ctx.dp(2), 0, ctx.dp(4), 0)
        }
        bindTactile(
            view = back,
            normalColor = Color.TRANSPARENT,
            pressedColor = lilac,
            radiusDp = 8,
            scaleDown = 0.95f,
            haptic = HapticKind.Tap
        ) { show(Page.TOOLS) }
        head.addView(back, LinearLayout.LayoutParams(0, -1, 1f))

        head.addView(pinButton(), LinearLayout.LayoutParams(ctx.dp(27), ctx.dp(27)).apply { rightMargin = ctx.dp(3) })

        val verb = when {
            editDefault -> "保存"
            active -> "结束"
            else -> "开始"
        }
        var picker: EdgeClock? = null
        val ctaNormal = if (active) 0xFF3E3159.toInt() else accent
        val ctaPressed = if (active) 0xFF2B2140.toInt() else 0xFF473589.toInt()
        val button = label(verb, 11f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            contentDescription = if (editDefault) "保存默认时长" else "${verb}常亮"
        }
        bindTactile(
            view = button,
            normalColor = ctaNormal,
            pressedColor = ctaPressed,
            radiusDp = 8,
            scaleDown = 0.92f,
            haptic = if (active) HapticKind.Stop else HapticKind.Confirm
        ) {
            when {
                active -> onStop()
                editDefault -> {
                    val sec = requireNotNull(picker).seconds
                    if (sec > 0) {
                        ctx.options().edit().putInt(DURATION, sec).apply()
                        show(Page.TOOLS)
                    }
                }
                else -> {
                    val sec = requireNotNull(picker).seconds
                    if (sec > 0) onStart(sec)
                }
            }
        }
        head.addView(button, ctx.dp(39), ctx.dp(26))
        col.addView(head, -1, ctx.dp(30))

        if (active) {
            val countdown = FlipCountdown(ctx, until).apply {
                contentDescription = "点按切换迷你悬浮胶囊"
            }
            bindTactile(
                view = countdown,
                scaleDown = 0.97f,
                haptic = HapticKind.Tap
            ) { show(Page.MINI) }
            col.addView(countdown, LinearLayout.LayoutParams(-1, ctx.dp(54)).apply { topMargin = ctx.dp(5) })

            val track = FrameLayout(ctx).apply {
                background = shape(0xFFECE7F6.toInt(), 2)
            }
            val fill = View(ctx).apply {
                background = shape(accent, 2)
            }
            track.addView(fill, FrameLayout.LayoutParams(ctx.dp(158), -1))
            progressTrack = track
            progressFill = fill
            col.addView(track, LinearLayout.LayoutParams(-1, ctx.dp(3)).apply { topMargin = ctx.dp(5) })

            val footRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val capsuleBtn = label("收窄胶囊", 10f).apply {
                setTextColor(0xFF6B617A.toInt())
                setPadding(ctx.dp(6), 0, ctx.dp(6), 0)
            }
            bindTactile(
                view = capsuleBtn,
                normalColor = 0xFFF3F0FA.toInt(),
                pressedColor = lilac,
                radiusDp = 7,
                scaleDown = 0.93f,
                haptic = HapticKind.Tap
            ) { show(Page.MINI) }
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
            fun syncPresetSelection(currentSec: Int) {
                button.isEnabled = currentSec > 0
                button.alpha = if (button.isEnabled) 1f else 0.35f
                presetButtons.forEach { (sec, chip) ->
                    val match = currentSec == sec
                    chip.setTextColor(if (match) accent else 0xFF6A6275.toInt())
                    chip.background = shape(if (match) lilac else 0xFFF3F1F8.toInt(), 7)
                }
            }
            val initialSec = ctx.defaultSeconds()
            val clock = EdgeClock(ctx, initialSec) { seconds -> syncPresetSelection(seconds) }
            picker = clock
            col.addView(clock, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(3) })

            val presetsRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            listOf(300 to "5分", 900 to "15分", 1800 to "30分").forEachIndexed { index, (sec, text) ->
                val chip = label(text, 10.5f).apply {
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                }
                presetButtons += sec to chip
                bindTactile(
                    view = chip,
                    scaleDown = 0.91f,
                    haptic = HapticKind.Tick
                ) {
                    clock.setSeconds(sec, animate = true)
                    syncPresetSelection(sec)
                }
                presetsRow.addView(
                    chip,
                    LinearLayout.LayoutParams(0, ctx.dp(22), 1f).apply {
                        if (index > 0) leftMargin = ctx.dp(5)
                    }
                )
            }
            syncPresetSelection(initialSec)
            col.addView(presetsRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(5) })
        }
        surface?.addView(col)
    }

    /**
     * Window root handling:
     * 1. When [pinned] is true (any pinned tool panel or [Page.MINI] capsule): standard ViewGroup
     *    interception enables smooth 2D free-screen dragging while allowing child controls
     *    (like [EdgeClock] drums calling requestDisallowInterceptTouchEvent) and button taps to work naturally.
     * 2. When [pinned] is false: edge-docked horizontal fold-to-close and rail face swipe gestures.
     */
    private inner class EdgeFrame(context: Context) : FrameLayout(context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var x0 = 0f
        private var y0 = 0f

        // Unpinned edge-gesture state
        private var startProgress = 0f
        private var edgeDragging = false
        private var canFold = false
        private var fold = false
        private var crossedDetent = false
        private var velocity: VelocityTracker? = null

        // Pinned 2D free-drag state
        private var floatingDragging = false
        private var dragStartInwardX = 0
        private var dragStartCenterY = 0

        init {
            isHapticFeedbackEnabled = true
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (this !== root || !pinned || page == Page.TOOLS || page == Page.GRIP) {
                return super.onInterceptTouchEvent(ev)
            }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = ev.rawX
                    y0 = ev.rawY
                    floatingDragging = false
                    val b = activeBounds
                    dragStartInwardX = b?.x ?: floatingInwardX
                    dragStartCenterY = b?.y ?: floatingCenterY
                }
                MotionEvent.ACTION_MOVE -> {
                    if (hypot(ev.rawX - x0, ev.rawY - y0) > slop) {
                        floatingDragging = true
                        dockReturnMotion?.cancel()
                        dockReturnMotion = null
                        Haptics.tick(this, throttleMs = 60L)
                        surface?.animate()?.scaleX(1.02f)?.scaleY(1.02f)?.setDuration(100)?.start()
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    floatingDragging = false
                }
            }
            return super.onInterceptTouchEvent(ev)
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (this === root && pinned && page != Page.TOOLS && page != Page.GRIP) {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        x0 = ev.rawX
                        y0 = ev.rawY
                        val b = activeBounds
                        dragStartInwardX = b?.x ?: floatingInwardX
                        dragStartCenterY = b?.y ?: floatingCenterY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = ev.rawX - x0
                        val dy = ev.rawY - y0
                        if (!floatingDragging && hypot(dx, dy) > slop) {
                            floatingDragging = true
                            dockReturnMotion?.cancel()
                            dockReturnMotion = null
                            Haptics.tick(this, throttleMs = 60L)
                            surface?.animate()?.scaleX(1.02f)?.scaleY(1.02f)?.setDuration(100)?.start()
                        }
                        if (floatingDragging) {
                            floatingMoved = true
                            val nextInwardX = dragStartInwardX + (if (dockOnLeft) dx else -dx).roundToInt()
                            val nextCenterY = dragStartCenterY + dy.roundToInt()
                            applyFloatingPosition(nextInwardX, nextCenterY)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (floatingDragging) {
                            floatingDragging = false
                            surface?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(140)?.setInterpolator(glide)?.start()
                            Haptics.gestureEnd(this)
                        }
                        return true
                    }
                }
            }
            return super.onTouchEvent(ev)
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (this !== root) return false
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                if (openTarget && !pinned && !handle.tracking) collapse()
                return true
            }
            // When pinned (including MINI capsule), delegate to standard ViewGroup intercept/touch for 2D free drag
            if (pinned && page != Page.TOOLS && page != Page.GRIP) {
                return super.dispatchTouchEvent(event)
            }

            val dx = event.rawX - x0
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = event.rawX
                    y0 = event.rawY
                    edgeDragging = false
                    fold = false
                    velocity?.recycle()
                    velocity = VelocityTracker.obtain().also { it.addMovement(event) }
                    canFold = when (page) {
                        Page.TOOLS -> event.y >= height - ctx.dp(42)
                        Page.TIMER, Page.DEFAULT, Page.REFERENCE -> event.y <= ctx.dp(42)
                        else -> false
                    }
                    val stack = railScroll
                    if (stack != null) {
                        val pos = IntArray(2)
                        stack.getLocationOnScreen(pos)
                        originY = ((event.rawY - pos[1]) / stack.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    velocity?.addMovement(event)
                    if (canFold || page == Page.TOOLS) {
                        if (!edgeDragging && abs(dx) > slop && abs(dx) > 1.15f * abs(event.rawY - y0)) {
                            fold = canFold && (if (dockOnLeft) dx < 0f else dx > 0f)
                            if (!fold && page != Page.TOOLS) return super.dispatchTouchEvent(event)
                            val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                            super.dispatchTouchEvent(cancel)
                            cancel.recycle()
                            edgeDragging = true
                            motion?.cancel()
                            if (fold) {
                                cancelOpening()
                                startProgress = openness
                                crossedDetent = openness >= 0.5f
                            } else {
                                startProgress = progress
                                crossedDetent = progress >= 0.5f
                                if (progress == 0f || progress == 1f) {
                                    direction = (if (dx > 0) 1f else -1f) * (if (settings) -1f else 1f)
                                }
                            }
                        }
                        if (edgeDragging) {
                            if (fold) {
                                val nextOpen = (startProgress + (if (dockOnLeft) dx else -dx) / ctx.dp(56)).coerceIn(0f, 1f)
                                val above = nextOpen >= 0.52f
                                if (above != crossedDetent) {
                                    crossedDetent = above
                                    Haptics.tick(this, throttleMs = 45L)
                                }
                                paintOpen(nextOpen)
                            } else {
                                val nextFace = (startProgress + dx * direction / ctx.dp(42)).coerceIn(0f, 1f)
                                val above = nextFace >= 0.5f
                                if (above != crossedDetent) {
                                    crossedDetent = above
                                    Haptics.tick(this, throttleMs = 45L)
                                }
                                paintFace(nextFace)
                            }
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    velocity?.addMovement(event)
                    velocity?.computeCurrentVelocity(1000)
                    val vx = velocity?.xVelocity ?: 0f
                    velocity?.recycle()
                    velocity = null
                    if (edgeDragging) {
                        edgeDragging = false
                        val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
                        val flickThreshold = ctx.dpf(220f)
                        if (fold) {
                            val outwardVx = if (dockOnLeft) -vx else vx
                            val stayOpen = when {
                                cancelled -> true
                                outwardVx >= flickThreshold -> false
                                outwardVx <= -flickThreshold -> true
                                else -> openness >= 0.52f
                            }
                            settleOpen(stayOpen)
                        } else {
                            val projectedVx = vx * direction
                            val target = when {
                                cancelled -> settings
                                projectedVx >= flickThreshold -> true
                                projectedVx <= -flickThreshold -> false
                                else -> progress >= 0.5f
                            }
                            if (target != settings) Haptics.tick(this)
                            animateFace(target)
                        }
                        return true
                    }
                }
            }
            return super.dispatchTouchEvent(event)
        }

        override fun onDetachedFromWindow() {
            velocity?.recycle()
            velocity = null
            super.onDetachedFromWindow()
        }
    }
}
