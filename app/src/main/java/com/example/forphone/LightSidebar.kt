package com.example.forphone

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.animation.doOnEnd
import androidx.core.view.doOnPreDraw
import com.example.forphone.ext.host.AppRoute
import com.example.forphone.ext.host.SidebarHostCallbacks
import com.example.forphone.ext.host.SidebarSlotProvider
import com.example.forphone.ext.host.TactileBinder
import com.example.forphone.ext.host.TactilePalette
import com.example.forphone.ext.model.ExtensionIconSpec
import com.example.forphone.ext.model.ExtensionId
import com.example.forphone.ext.model.ReceiptTone
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Edge-anchored quick sidebar and pinned floating panel shell.
 *
 * Fully decoupled from concrete tool business logic via [SidebarSlotProvider] and
 * [SidebarHostCallbacks]: manages a 4-state shell ([Page.Grip], [Page.Tools],
 * [Page.Panel], [Page.Receipt]), edge gesture tracking, tool/settings face flip,
 * and 2D free-screen dragging for in-place pinned panels.
 */
internal class LightSidebar(
    context: Context,
    private val slotProvidersProvider: () -> List<SidebarSlotProvider>,
    private val onOpenAppRoute: (AppRoute) -> Unit,
    private val onRequestRefresh: () -> Unit
) {
    private val ctx = ContextThemeWrapper(context, android.R.style.Theme_Material_Light_NoActionBar)
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val ink = TactilePalette.INK
    private val paper = TactilePalette.PAPER
    private val lilac = TactilePalette.LILAC
    private val accent = TactilePalette.ACCENT
    private val glide = TactileBinder.GLIDE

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

    private sealed interface Page {
        data object Grip : Page
        data object Tools : Page
        data class Panel(val extensionId: ExtensionId, val isSettingsFace: Boolean) : Page
        data class Receipt(val text: String, val tone: ReceiptTone) : Page
    }

    private var page: Page = Page.Grip
    private var activePanelProvider: SidebarSlotProvider? = null
    private var dockOnLeft = false
    private var lastSyncKey = ""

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

    private val dismissReceipt = Runnable { if (page is Page.Receipt) collapse() }

    private val hostCallbacks = object : SidebarHostCallbacks {
        override fun openInlinePanel(extensionId: ExtensionId, isSettingsFace: Boolean) {
            show(Page.Panel(extensionId, isSettingsFace))
        }

        override fun showReceipt(text: String, tone: ReceiptTone, durationMs: Long) {
            Haptics.tap(handle)
            show(Page.Receipt(text, tone))
            root.postDelayed(dismissReceipt, durationMs.coerceIn(700L, 4000L))
        }

        override fun backToTools() {
            show(Page.Tools)
        }

        override fun collapseSidebar() {
            collapse()
        }

        override fun collapseIfNotPinned() {
            if (!pinned) collapse()
        }

        override fun createInPlacePinButton(): View = inPlacePinButton()

        override fun detachCurrentPanel(onDetached: (screenX: Int, screenY: Int) -> Unit) {
            val loc = IntArray(2)
            val refView = surface ?: root
            refView.getLocationOnScreen(loc)
            val padOffset = ctx.dp(6)
            finishClosed()
            onDetached(loc[0] - padOffset, loc[1] - padOffset)
        }

        override fun openAppRoute(route: AppRoute) {
            onOpenAppRoute(route)
        }

        override fun requestServiceRefresh() {
            onRequestRefresh()
        }
    }

    private fun currentSlots(): List<SidebarSlotProvider> = slotProvidersProvider()

    private fun findSlot(id: ExtensionId): SidebarSlotProvider? =
        currentSlots().firstOrNull { it.descriptor.id == id }

    private fun widthOf(p: Page): Int = when (p) {
        Page.Grip -> 0
        Page.Tools -> 54
        is Page.Panel -> findSlot(p.extensionId)?.panelWidthDp(p.isSettingsFace)?.coerceIn(148, 280) ?: 174
        is Page.Receipt -> 114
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
        anyOverlayActive: Boolean
    ) {
        val slots = currentSlots()
        val previousSyncKey = lastSyncKey
        val currentSyncKey = slots.joinToString("|") { "${it.descriptor.id.raw}:${it.stateSignature()}" }

        val movedSide = leftEdge != dockOnLeft
        val movedY = abs(offsetYFraction - this.offsetYFraction) > 0.002f
        dockOnLeft = leftEdge
        this.offsetYFraction = offsetYFraction.coerceIn(MIN_EDGE_OFFSET_Y, MAX_EDGE_OFFSET_Y)
        lastSyncKey = currentSyncKey

        params.gravity = Gravity.CENTER_VERTICAL or sideGravity
        params.y = computeHomeYOffsetPx(this.offsetYFraction)
        handleParams.gravity = params.gravity
        handleParams.y = params.y
        handle.dockLeft = dockOnLeft
        handle.active = anyOverlayActive || slots.any { it.isRunning() }
        handle.invalidate()

        if (!handle.isAttachedToWindow) wm.addView(handle, handleParams)
        else if (movedSide || movedY) wm.updateViewLayout(handle, handleParams)

        if (movedSide && page != Page.Grip) {
            finishClosed()
            return
        } else if (movedY && !floatingMoved && root.isAttachedToWindow) {
            activeBounds?.let { b ->
                b.y = params.y
                floatingCenterY = params.y
                wm.updateViewLayout(root, b)
            }
        }

        val currentPanel = page as? Page.Panel
        var animateRefresh = false
        for (slot in slots) {
            val isOpen = openTarget && currentPanel?.extensionId == slot.descriptor.id
            val wantAnim = slot.onHostStateSynced(
                isPanelOpen = isOpen,
                isSettingsFace = currentPanel?.isSettingsFace == true,
                host = hostCallbacks
            )
            if (isOpen && wantAnim) animateRefresh = true
        }

        // If a slot transitioned the sidebar to a Receipt during onHostStateSynced, leave it as-is.
        if (page is Page.Receipt || page == Page.Grip) return
        if (previousSyncKey == currentSyncKey) return

        if (openTarget && (page == Page.Tools || page is Page.Panel)) {
            show(page, animate = animateRefresh)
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

    private fun detachActivePanelProvider() {
        activePanelProvider?.onPanelDetachedFromSidebar()
        activePanelProvider = null
    }

    private fun finishClosed() {
        detachActivePanelProvider()
        removeOutgoing()
        cancelOpening()
        dockReturnMotion?.cancel()
        dockReturnMotion = null
        motion?.cancel()
        root.removeCallbacks(dismissReceipt)
        surface?.animate()?.cancel()
        root.removeAllViews()
        if (root.isAttachedToWindow) wm.removeViewImmediate(root)
        activeBounds = null
        page = Page.Grip
        surface = null
        pinned = false
        resetFloatingToHome()
        settings = false
        railScroll = null
        openTarget = false
        paintOpen(0f)
    }

    private fun prepareOpen() {
        if (page == Page.Grip) {
            resetFloatingToHome()
            show(Page.Tools, false)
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

    private fun show(next: Page, animate: Boolean = true) {
        detachActivePanelProvider()
        root.removeCallbacks(dismissReceipt)
        dockReturnMotion?.cancel()
        dockReturnMotion = null
        motion?.cancel()
        removeOutgoing()

        val resolvedNext = if (next is Page.Panel && findSlot(next.extensionId) == null) Page.Tools else next
        val previousRoot = root
        val previousPanel = surface
        val preservePin = resolvedNext == page && pinned
        previousPanel?.animate()?.cancel()
        pinned = preservePin

        if (!pinned || resolvedNext == Page.Tools || resolvedNext == Page.Grip) {
            resetFloatingToHome()
        }

        page = resolvedNext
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
        root.clipChildren = false

        val cornerDp = when (page) {
            is Page.Receipt -> 19
            is Page.Panel -> 16
            else -> 17
        }
        val panel = FrameLayout(ctx).apply {
            background = TactileBinder.shape(ctx, paper, cornerDp, TactilePalette.BORDER)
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

        when (val p = page) {
            Page.Tools -> toolColumn()
            is Page.Panel -> {
                val provider = findSlot(p.extensionId)
                val body = provider?.buildPanelView(ctx, p.isSettingsFace, hostCallbacks)
                if (provider != null && body != null) {
                    activePanelProvider = provider
                    panel.addView(body)
                } else {
                    toolColumn()
                }
            }
            is Page.Receipt -> {
                val textColor = when (p.tone) {
                    ReceiptTone.Success -> TactilePalette.EMERALD
                    ReceiptTone.Info -> accent
                    ReceiptTone.Warn -> TactilePalette.WARN
                    ReceiptTone.Danger -> TactilePalette.DANGER
                }
                panel.addView(
                    TactileBinder.label(ctx, p.text, 12f, color = textColor).apply {
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                    },
                    -1,
                    ctx.dp(40)
                )
            }
            Page.Grip -> Unit
        }
    }

    private fun buildSlotIconView(spec: ExtensionIconSpec, tintColor: Int, sizePx: Int): View = when (spec) {
        is ExtensionIconSpec.Drawable -> ImageView(ctx).apply {
            setImageResource(spec.resId)
            setColorFilter(tintColor)
            layoutParams = FrameLayout.LayoutParams(sizePx, sizePx, Gravity.CENTER)
        }
        is ExtensionIconSpec.Emoji -> TactileBinder.label(ctx, spec.glyph, 15f, color = tintColor).apply {
            layoutParams = FrameLayout.LayoutParams(sizePx, sizePx, Gravity.CENTER)
        }
        is ExtensionIconSpec.Preset, is ExtensionIconSpec.AssetFile -> ImageView(ctx).apply {
            setImageResource(R.drawable.design_layers)
            setColorFilter(tintColor)
            layoutParams = FrameLayout.LayoutParams(sizePx, sizePx, Gravity.CENTER)
        }
    }

    private fun toolColumn() {
        val slots = currentSlots()
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(5), ctx.dp(5), ctx.dp(5), ctx.dp(4))
        }

        if (slots.isEmpty()) {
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
            TactileBinder.bind(emptyBtn, ctx, lilac, TactilePalette.LILAC_PRESSED, 11, 0.92f, HapticKind.Tap) {
                collapse()
                onOpenAppRoute(AppRoute.Layout)
            }
            column.addView(emptyBtn, -1, ctx.dp(48))
            surface?.addView(column)
            return
        }

        val stack = FrameLayout(ctx)
        val tools = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val prefs = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = TactileBinder.shape(ctx, lilac, 12)
        }

        fun addRow(group: LinearLayout, slot: SidebarSlotProvider, index: Int, settingsRow: Boolean) {
            if (index > 0) {
                group.addView(
                    View(ctx).apply { background = TactileBinder.shape(ctx, 0x2BA796B8, 1) },
                    LinearLayout.LayoutParams(-1, ctx.dp(1).coerceAtLeast(1)).apply {
                        leftMargin = ctx.dp(9)
                        rightMargin = ctx.dp(9)
                    }
                )
            }
            val isRunningRow = !settingsRow && slot.isRunning()
            val baseBg = when {
                settingsRow -> Color.TRANSPARENT
                isRunningRow -> lilac
                else -> Color.TRANSPARENT
            }
            val pressedBg = if (settingsRow) 0xFFE2D8EE.toInt() else 0xFFEAE3F5.toInt()
            val row = FrameLayout(ctx).apply {
                val size = ctx.dp(if (settingsRow) 18 else 19)
                val iconView = buildSlotIconView(
                    spec = slot.descriptor.sidebarIcon,
                    tintColor = if (isRunningRow) accent else ink,
                    sizePx = size
                ).apply {
                    if (settingsRow) {
                        translationX = -ctx.dp(2).toFloat()
                        translationY = translationX
                    }
                }
                addView(iconView)
                if (settingsRow) {
                    addView(
                        ImageView(ctx).apply {
                            setImageResource(R.drawable.rail_adjust)
                            background = TactileBinder.shape(ctx, lilac, 4)
                        },
                        FrameLayout.LayoutParams(ctx.dp(13), ctx.dp(12)).apply {
                            leftMargin = ctx.dp(23)
                            topMargin = ctx.dp(26)
                        }
                    )
                } else if (isRunningRow) {
                    addView(
                        View(ctx).apply { background = TactileBinder.shape(ctx, accent, 3) },
                        FrameLayout.LayoutParams(ctx.dp(5), ctx.dp(5), Gravity.TOP or Gravity.END).apply {
                            topMargin = ctx.dp(8)
                            rightMargin = ctx.dp(8)
                        }
                    )
                }
                contentDescription = slot.descriptor.name + if (settingsRow) "设置" else if (isRunningRow) "（运行中）" else ""
            }
            TactileBinder.bind(
                view = row,
                ctx = ctx,
                normalColor = baseBg,
                pressedColor = pressedBg,
                radiusDp = 10,
                scaleDown = 0.92f,
                haptic = HapticKind.Tap
            ) {
                if (settingsRow) {
                    slot.onSettingsFaceClick(ctx, hostCallbacks)
                } else {
                    slot.onToolFaceClick(ctx, hostCallbacks)
                }
            }
            group.addView(row, -1, ctx.dp(48))
        }

        slots.forEachIndexed { idx, slot ->
            addRow(tools, slot, idx, false)
            addRow(prefs, slot, idx, true)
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
        val contentH = ctx.dp(48) * slots.size + ctx.dp(1).coerceAtLeast(1) * (slots.size - 1).coerceAtLeast(0)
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
        pager = TactileBinder.label(ctx, "", 9.5f, color = 0xFF73687F.toInt())
        foot.addView(pager)
        val dots = FrameLayout(ctx)
        for (x in listOf(0, 10)) {
            dots.addView(
                View(ctx).apply { background = TactileBinder.shape(ctx, 0xFFD6CCDF.toInt(), 2) },
                FrameLayout.LayoutParams(ctx.dp(8), -1).apply { leftMargin = ctx.dp(x) }
            )
        }
        pip = View(ctx).apply { background = TactileBinder.shape(ctx, 0xFF806394.toInt(), 2) }
        dots.addView(pip, ctx.dp(8), -1)
        foot.addView(dots, LinearLayout.LayoutParams(ctx.dp(18), ctx.dp(3)).apply { topMargin = ctx.dp(3) })
        TactileBinder.bind(
            view = foot,
            ctx = ctx,
            normalColor = Color.TRANSPARENT,
            pressedColor = lilac,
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
        val count = currentSlots().size.coerceAtLeast(1)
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
            button.background = TactileBinder.shape(ctx, if (pinned) lilac else Color.TRANSPARENT, 8)
            button.isSelected = pinned
            button.contentDescription = if (pinned) "取消置顶（恢复贴边）" else "置顶面板（可自由拖动位置）"
        }
        button.setPadding(ctx.dp(6), ctx.dp(6), ctx.dp(6), ctx.dp(6))
        reflect()
        TactileBinder.bind(button, ctx, scaleDown = 0.88f, haptic = HapticKind.Tap) {
            pinned = !pinned
            reflect()
            if (!pinned && floatingMoved) {
                animateBackToHomeDock()
            }
        }
        return button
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
            if (this !== root || !pinned || page !is Page.Panel) {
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
            if (this === root && pinned && page is Page.Panel) {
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
            if (pinned && page is Page.Panel) {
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
                        Page.Tools -> event.y >= height - ctx.dp(42)
                        is Page.Panel -> event.y <= ctx.dp(42)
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
                    if (canFold || page == Page.Tools) {
                        if (!edgeDragging && abs(dx) > slop && abs(dx) > 1.15f * abs(event.rawY - y0)) {
                            fold = canFold && (if (dockOnLeft) dx < 0f else dx > 0f)
                            if (!fold && page != Page.Tools) return super.dispatchTouchEvent(event)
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
