package com.example.forphone

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Color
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
 * - Pinning Keep-Awake (or switching it to capsule) detaches it into [FloatingKeepAwake] so
 *   [EdgeHandle] remains continuously available at the screen edge for other tools.
 * - Any panel pinned in-place (such as Reference or Snippet control panels) supports 2D free-screen
 *   dragging per the universal rule in DEVELOPMENT.md.
 */
internal class LightSidebar(
    context: Context,
    private val onStart: (Int) -> Unit,
    private val onExtend: (Int) -> Unit,
    private val onStop: () -> Unit,
    private val onDetachKeepAwake: (KeepAwakeFloatMode, Int, Int) -> Unit,
    private val onFocusDetachedKeepAwake: () -> Unit,
    private val onCloseReference: () -> Unit,
    private val onSpawnSnippet: () -> Unit,
    private val onHideSnippets: () -> Unit,
    private val onClearSnippets: () -> Unit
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
    private var temporarilyHidden = false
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

    private enum class Page { GRIP, TOOLS, TIMER, DEFAULT, REFERENCE, SNIPPETS, RECEIPT }
    private var page = Page.GRIP
    private var dockOnLeft = false
    private var until = 0L
    private var sessionTotalMs = 0L
    private var keepAwakeDetached = false
    private var hasReference = false
    private var activeSnippetCount = 0
    private var visibleToolsKey = ""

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

    private var progressTrack: View? = null
    private var progressFill: View? = null

    private val glide = PathInterpolator(0.24f, 0.84f, 0.16f, 1f)
    private val dismissReceipt = Runnable { if (page == Page.RECEIPT) collapse() }
    private val liveSecondTick = object : Runnable {
        override fun run() {
            if (!openTarget || until <= 0L || page != Page.TIMER) return
            val leftMs = (until - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            updateLiveReadouts(leftMs)
            if (leftMs > 0L) {
                val wait = (leftMs % 1000L).let { if (it < 45L) 1000L else it }
                root.postDelayed(this, wait)
            }
        }
    }

    private fun enabledSidebarTools(): List<ToolItem> =
        sidebarTools.filter { ctx.isToolShownInSidebar(requireNotNull(it.edge)) }

    private fun widthOf(p: Page) = when (p) {
        Page.GRIP -> 0
        Page.TOOLS -> 54
        Page.TIMER, Page.DEFAULT, Page.REFERENCE, Page.SNIPPETS -> 174
        Page.RECEIPT -> 114
    }

    private val sideGravity get() = if (dockOnLeft) Gravity.LEFT else Gravity.RIGHT

    fun setTemporarilyHidden(hidden: Boolean) {
        temporarilyHidden = hidden
        if (hidden) {
            if (handle.isAttachedToWindow) handle.visibility = View.INVISIBLE
            if (root.isAttachedToWindow) root.visibility = View.INVISIBLE
        } else {
            if (root.isAttachedToWindow) root.visibility = View.VISIBLE
            paintOpen(openness)
        }
    }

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
        isKeepAwakeDetached: Boolean,
        hasReference: Boolean,
        snippetCount: Int
    ) {
        val previousEnd = until
        val previousRef = this.hasReference
        val previousSnippets = this.activeSnippetCount
        val previousToolsKey = visibleToolsKey
        val currentToolsKey = enabledSidebarTools().joinToString(",") { it.name }

        val movedSide = leftEdge != dockOnLeft
        val movedY = abs(offsetYFraction - this.offsetYFraction) > 0.002f
        dockOnLeft = leftEdge
        this.offsetYFraction = offsetYFraction.coerceIn(MIN_EDGE_OFFSET_Y, MAX_EDGE_OFFSET_Y)
        until = deadline
        sessionTotalMs = totalMs
        keepAwakeDetached = isKeepAwakeDetached
        this.hasReference = hasReference
        this.activeSnippetCount = snippetCount
        visibleToolsKey = currentToolsKey

        params.gravity = Gravity.CENTER_VERTICAL or sideGravity
        params.y = computeHomeYOffsetPx(this.offsetYFraction)
        handleParams.gravity = params.gravity
        handleParams.y = params.y
        handle.dockLeft = dockOnLeft
        handle.active = deadline > 0L || hasReference || snippetCount > 0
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

        val stateChanged = previousEnd != deadline ||
            previousRef != hasReference ||
            previousSnippets != snippetCount ||
            previousToolsKey != currentToolsKey

        if (!stateChanged) {
            if (deadline > 0L && page == Page.TIMER) scheduleLiveTick()
            return
        }

        if (page == Page.TIMER && previousEnd > 0L && deadline == 0L && openTarget) {
            Haptics.tap(handle)
            show(Page.RECEIPT)
            root.postDelayed(dismissReceipt, 1400)
        } else if (openTarget && page in listOf(Page.TIMER, Page.TOOLS, Page.REFERENCE, Page.SNIPPETS)) {
            show(page, animate = previousEnd != deadline && (previousEnd == 0L || deadline == 0L))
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
        if (!temporarilyHidden) {
            handle.alpha = 1f - openness
            handle.visibility = if (openness == 1f && !handle.tracking) View.INVISIBLE else View.VISIBLE
        }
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

    private fun detachKeepAwakeToFloating(mode: KeepAwakeFloatMode) {
        val loc = IntArray(2)
        val refView = surface ?: root
        refView.getLocationOnScreen(loc)
        val padOffset = ctx.dp(6)
        finishClosed()
        onDetachKeepAwake(mode, loc[0] - padOffset, loc[1] - padOffset)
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
        val preservePin = next == page && pinned
        previousPanel?.animate()?.cancel()
        pinned = preservePin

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
        if (temporarilyHidden) root.visibility = View.INVISIBLE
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
                previousPanel.animate().alpha(0f).setDuration(105).start()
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
        if (openTarget && until > 0L && page == Page.TIMER) {
            val leftMs = (until - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            updateLiveReadouts(leftMs)
            val wait = (leftMs % 1000L).let { if (it < 45L) 1000L else it }
            root.postDelayed(liveSecondTick, wait)
        }
    }

    private fun updateLiveReadouts(leftMs: Long) {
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
        progressTrack = null
        progressFill = null
        root.clipChildren = false

        val cornerDp = when (page) {
            Page.RECEIPT -> 19
            Page.TIMER, Page.DEFAULT, Page.REFERENCE, Page.SNIPPETS -> 16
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
            Page.SNIPPETS -> snippetsPanel()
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
        val items = enabledSidebarTools()
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(5), ctx.dp(5), ctx.dp(5), ctx.dp(4))
        }

        if (items.isEmpty()) {
            val emptyBtn = FrameLayout(ctx).apply {
                addView(
                    ImageView(ctx).apply {
                        setImageResource(R.drawable.rail_adjust)
                        setColorFilter(accent)
                    },
                    FrameLayout.LayoutParams(ctx.dp(18), ctx.dp(18), Gravity.CENTER)
                )
                contentDescription = "配置侧边栏显示的工具"
            }
            bindTactile(emptyBtn, lilac, 0xFFE0D5F0.toInt(), 11, 0.92f, HapticKind.Tap) {
                collapse()
                ctx.startActivity(
                    Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            column.addView(emptyBtn, -1, ctx.dp(48))
            surface?.addView(column)
            return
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
                EdgeAction.KeepAwake -> until > 0L || keepAwakeDetached
                EdgeAction.ReferenceImage -> hasReference
                EdgeAction.SnippetBlocks -> activeSnippetCount > 0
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
                    EdgeAction.SnippetBlocks -> R.drawable.ic_snippet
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
                    EdgeAction.KeepAwake -> {
                        if (settingsRow) {
                            show(Page.DEFAULT)
                        } else if (keepAwakeDetached) {
                            collapse()
                            onFocusDetachedKeepAwake()
                        } else {
                            show(Page.TIMER)
                        }
                    }
                    EdgeAction.ReferenceImage -> {
                        show(Page.REFERENCE)
                    }
                    EdgeAction.SnippetBlocks -> {
                        if (!settingsRow && activeSnippetCount == 0) {
                            collapse()
                            onSpawnSnippet()
                        } else {
                            show(Page.SNIPPETS)
                        }
                    }
                }
            }
            group.addView(row, -1, ctx.dp(48))
        }

        items.forEachIndexed { idx, item ->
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
        val contentH = ctx.dp(48) * items.size + ctx.dp(1).coerceAtLeast(1) * (items.size - 1).coerceAtLeast(0)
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
        val count = enabledSidebarTools().size.coerceAtLeast(1)
        val w = ctx.dp(44)
        val h = ctx.dp(49) * count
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

    private fun inPlacePinButton(): ImageButton {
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

    private fun detachPinButton(): ImageButton {
        return ImageButton(ctx).apply {
            setImageResource(R.drawable.rail_pin)
            setColorFilter(0xFF706979.toInt())
            setPadding(ctx.dp(6), ctx.dp(6), ctx.dp(6), ctx.dp(6))
            contentDescription = "置顶到屏幕（侧边栏仍可继续使用其他工具）"
            bindTactile(
                view = this,
                normalColor = Color.TRANSPARENT,
                pressedColor = lilac,
                radiusDp = 8,
                scaleDown = 0.88f,
                haptic = HapticKind.Confirm
            ) {
                detachKeepAwakeToFloating(KeepAwakeFloatMode.EXPANDED)
            }
        }
    }

    /**
     * Sidebar Reference Image panel with dual primary entries: Live Screen Snip + Gallery Pick.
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
        bindTactile(back, Color.TRANSPARENT, lilac, 8, 0.95f, HapticKind.Tap) { show(Page.TOOLS) }
        head.addView(back, LinearLayout.LayoutParams(0, -1, 1f))
        head.addView(inPlacePinButton(), LinearLayout.LayoutParams(ctx.dp(27), ctx.dp(27)))
        col.addView(head, -1, ctx.dp(29))

        // Dual capture sources: Live Screen Snip vs Photo Picker
        val sourceRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val snipScreenBtn = label("抓当前屏", 11f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
        }
        bindTactile(snipScreenBtn, accent, 0xFF473589.toInt(), 9, 0.93f, HapticKind.Confirm) {
            collapse()
            ReferenceCropActivity.openScreenCapture(ctx)
        }
        sourceRow.addView(snipScreenBtn, LinearLayout.LayoutParams(0, ctx.dp(32), 1f).apply { rightMargin = ctx.dp(5) })

        val pickAlbumBtn = label("选相册图", 11f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(accent)
        }
        bindTactile(pickAlbumBtn, lilac, 0xFFE0D5F0.toInt(), 9, 0.93f, HapticKind.Tap) {
            collapse()
            ReferenceCropActivity.openPicker(ctx)
        }
        sourceRow.addView(pickAlbumBtn, LinearLayout.LayoutParams(0, ctx.dp(32), 1f))
        col.addView(sourceRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(6) })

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
                bindTactile(recropBtn, 0xFFF3EFFA.toInt(), lilac, 8, 0.93f, HapticKind.Tap) {
                    if (!pinned) collapse()
                    ReferenceCropActivity.openRecrop(ctx)
                }
                subRow.addView(recropBtn, LinearLayout.LayoutParams(0, ctx.dp(26), 1f).apply { rightMargin = ctx.dp(5) })
            }
            val closeBtn = label("关闭贴图", 10.5f).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(0xFF3E3159.toInt())
            }
            bindTactile(closeBtn, 0xFFEDEAF4.toInt(), 0xFFDFDAE9.toInt(), 8, 0.93f, HapticKind.Stop) {
                onCloseReference()
            }
            subRow.addView(closeBtn, LinearLayout.LayoutParams(0, ctx.dp(26), 1f))
            col.addView(subRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(5) })
        } else {
            col.addView(
                label("抓屏不存相册，框出即贴屏", 10f).apply { setTextColor(0xFF716A79.toInt()) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(6) }
            )
        }

        surface?.addView(col)
    }

    /**
     * Sidebar Snippet Blocks quick-control panel.
     */
    private fun snippetsPanel() {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(8), ctx.dp(7), ctx.dp(8), ctx.dp(8))
        }
        val head = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        val back = label("分段浮块", 12f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            contentDescription = "返回工具"
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.rail_back, 0, 0, 0)
            compoundDrawablePadding = ctx.dp(1)
            setPadding(ctx.dp(2), 0, ctx.dp(4), 0)
        }
        bindTactile(back, Color.TRANSPARENT, lilac, 8, 0.95f, HapticKind.Tap) { show(Page.TOOLS) }
        head.addView(back, LinearLayout.LayoutParams(0, -1, 1f))
        head.addView(inPlacePinButton(), LinearLayout.LayoutParams(ctx.dp(27), ctx.dp(27)))
        col.addView(head, -1, ctx.dp(29))

        val spawnBtn = label(if (activeSnippetCount > 0) "+ 新建空白浮块" else "呼出空白浮块", 11.5f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
        }
        bindTactile(spawnBtn, accent, 0xFF473589.toInt(), 9, 0.94f, HapticKind.Confirm) {
            if (!pinned) collapse()
            onSpawnSnippet()
        }
        col.addView(spawnBtn, LinearLayout.LayoutParams(-1, ctx.dp(31)).apply { topMargin = ctx.dp(6) })

        if (activeSnippetCount > 0) {
            val subRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val hideBtn = label("暂时隐藏", 10.5f).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(accent)
            }
            bindTactile(hideBtn, lilac, 0xFFE0D6F0.toInt(), 8, 0.93f, HapticKind.Tap) {
                onHideSnippets()
                if (!pinned) collapse()
            }
            subRow.addView(hideBtn, LinearLayout.LayoutParams(0, ctx.dp(26), 1f).apply { rightMargin = ctx.dp(5) })

            val clearBtn = label("全部清空", 10.5f).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(0xFF3E3159.toInt())
            }
            bindTactile(clearBtn, 0xFFEDEAF4.toInt(), 0xFFDFDAE9.toInt(), 8, 0.93f, HapticKind.Stop) {
                onClearSnippets()
            }
            subRow.addView(clearBtn, LinearLayout.LayoutParams(0, ctx.dp(26), 1f))
            col.addView(subRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(5) })
        } else {
            col.addView(
                label("多块拖到一起自动生成一、二、三、", 10f).apply { setTextColor(0xFF716A79.toInt()) },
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
        bindTactile(back, Color.TRANSPARENT, lilac, 8, 0.95f, HapticKind.Tap) { show(Page.TOOLS) }
        head.addView(back, LinearLayout.LayoutParams(0, -1, 1f))

        val pinView = if (editDefault) inPlacePinButton() else detachPinButton()
        head.addView(pinView, LinearLayout.LayoutParams(ctx.dp(27), ctx.dp(27)).apply { rightMargin = ctx.dp(3) })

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
                contentDescription = "点按独立为迷你悬浮胶囊"
            }
            bindTactile(countdown, scaleDown = 0.97f, haptic = HapticKind.Tap) {
                detachKeepAwakeToFloating(KeepAwakeFloatMode.CAPSULE)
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
            val capsuleBtn = label("收窄胶囊", 10f).apply {
                setTextColor(0xFF6B617A.toInt())
                setPadding(ctx.dp(6), 0, ctx.dp(6), 0)
            }
            bindTactile(capsuleBtn, 0xFFF3F0FA.toInt(), lilac, 7, 0.93f, HapticKind.Confirm) {
                detachKeepAwakeToFloating(KeepAwakeFloatMode.CAPSULE)
            }
            footRow.addView(capsuleBtn, LinearLayout.LayoutParams(0, ctx.dp(22), 1f).apply { rightMargin = ctx.dp(5) })

            val extendChip = label("+5分", 10.5f).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(accent)
            }
            bindTactile(extendChip, lilac, 0xFFE0D6F0.toInt(), 7, 0.92f, HapticKind.Confirm) {
                onExtend(300)
            }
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
                bindTactile(chip, scaleDown = 0.91f, haptic = HapticKind.Tick) {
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

    private inner class EdgeFrame(context: Context) : FrameLayout(context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var x0 = 0f
        private var y0 = 0f

        private var startProgress = 0f
        private var edgeDragging = false
        private var canFold = false
        private var fold = false
        private var crossedDetent = false
        private var velocity: VelocityTracker? = null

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
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> floatingDragging = false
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
                        Page.TIMER, Page.DEFAULT, Page.REFERENCE, Page.SNIPPETS -> event.y <= ctx.dp(42)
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
