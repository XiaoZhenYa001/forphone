package com.example.forphone.ext.host

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import com.example.forphone.DURATION
import com.example.forphone.EdgeClock
import com.example.forphone.FlipCountdown
import com.example.forphone.HapticKind
import com.example.forphone.KeepAwakeFloatMode
import com.example.forphone.R
import com.example.forphone.ReferenceCropActivity
import com.example.forphone.ReferenceStore
import com.example.forphone.SnippetStore
import com.example.forphone.defaultSeconds
import com.example.forphone.dp
import com.example.forphone.ext.model.ReceiptTone
import com.example.forphone.ext.registry.BuiltInExtensions
import com.example.forphone.options

/**
 * First-party [SidebarSlotProvider] for Keep-Awake (supports both tool panel and Settings-face default duration editor).
 */
internal class BuiltInKeepAwakeSlot(
    private val keepAwakeOverlay: KeepAwakeManagedOverlay,
    private val onStart: (Int) -> Unit,
    private val onExtend: (Int) -> Unit,
    private val onStop: () -> Unit
) : SidebarSlotProvider {
    override val descriptor = BuiltInExtensions.KeepAwake

    private var lastObservedDeadline = 0L
    private var activeRootView: View? = null
    private var progressFill: View? = null
    private var liveTick: Runnable? = null

    override fun isRunning(): Boolean = keepAwakeOverlay.activeDeadlineMs > 0L || keepAwakeOverlay.isDetachedShowing

    override fun stateSignature(): String = "${keepAwakeOverlay.activeDeadlineMs}:${keepAwakeOverlay.isDetachedShowing}"

    override fun hasQuickSettings(): Boolean = true

    override fun onToolFaceClick(context: Context, host: SidebarHostCallbacks) {
        if (keepAwakeOverlay.isDetachedShowing) {
            host.collapseSidebar()
            keepAwakeOverlay.focusOrExpand()
        } else {
            host.openInlinePanel(descriptor.id, isSettingsFace = false)
        }
    }

    override fun onHostStateSynced(
        isPanelOpen: Boolean,
        isSettingsFace: Boolean,
        host: SidebarHostCallbacks
    ): Boolean {
        val prev = lastObservedDeadline
        val curr = keepAwakeOverlay.activeDeadlineMs
        lastObservedDeadline = curr
        if (isPanelOpen && !isSettingsFace && prev > 0L && curr == 0L) {
            host.showReceipt("✓  已结束常亮", ReceiptTone.Success, 1400L)
            return false
        }
        return prev != curr && (prev == 0L || curr == 0L)
    }

    override fun onPanelDetachedFromSidebar() {
        val tick = liveTick
        if (tick != null) activeRootView?.removeCallbacks(tick)
        liveTick = null
        activeRootView = null
        progressFill = null
    }

    override fun buildPanelView(
        context: Context,
        isSettingsFace: Boolean,
        host: SidebarHostCallbacks
    ): View {
        onPanelDetachedFromSidebar()
        val editDefault = isSettingsFace
        val until = keepAwakeOverlay.activeDeadlineMs
        val sessionTotalMs = keepAwakeOverlay.totalSessionMs
        lastObservedDeadline = until
        val active = !editDefault && until > 0L

        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(8), context.dp(7), context.dp(8), context.dp(8))
        }
        val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val title = when {
            editDefault -> "默认时长"
            active -> "常亮中"
            else -> "屏幕常亮"
        }
        val back = TactileBinder.label(context, title, 12f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            contentDescription = if (editDefault) "返回设置面" else "返回工具"
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.rail_back, 0, 0, 0)
            compoundDrawablePadding = context.dp(1)
            setPadding(context.dp(2), 0, context.dp(4), 0)
        }
        TactileBinder.bind(back, context, Color.TRANSPARENT, TactilePalette.LILAC, 8, 0.95f, HapticKind.Tap) {
            host.backToTools()
        }
        head.addView(back, LinearLayout.LayoutParams(0, -1, 1f))

        val pinView = if (editDefault) {
            host.createInPlacePinButton()
        } else {
            ImageButton(context).apply {
                setImageResource(R.drawable.rail_pin)
                setColorFilter(0xFF706979.toInt())
                setPadding(context.dp(6), context.dp(6), context.dp(6), context.dp(6))
                contentDescription = "置顶到屏幕（侧边栏仍可继续使用其他工具）"
                TactileBinder.bind(
                    view = this,
                    ctx = context,
                    normalColor = Color.TRANSPARENT,
                    pressedColor = TactilePalette.LILAC,
                    radiusDp = 8,
                    scaleDown = 0.88f,
                    haptic = HapticKind.Confirm
                ) {
                    host.detachCurrentPanel { sx, sy ->
                        keepAwakeOverlay.showDetached(KeepAwakeFloatMode.EXPANDED, sx, sy)
                        host.requestServiceRefresh()
                    }
                }
            }
        }
        head.addView(pinView, LinearLayout.LayoutParams(context.dp(27), context.dp(27)).apply { rightMargin = context.dp(3) })

        val verb = when {
            editDefault -> "保存"
            active -> "结束"
            else -> "开始"
        }
        var picker: EdgeClock? = null
        val ctaNormal = if (active) TactilePalette.DARK else TactilePalette.ACCENT
        val ctaPressed = if (active) TactilePalette.DARK_PRESSED else TactilePalette.ACCENT_PRESSED
        val button = TactileBinder.label(context, verb, 11f, color = Color.WHITE).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            contentDescription = if (editDefault) "保存默认时长" else "${verb}常亮"
        }
        TactileBinder.bind(
            view = button,
            ctx = context,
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
                        context.options().edit().putInt(DURATION, sec).apply()
                        host.backToTools()
                    }
                }
                else -> {
                    val sec = requireNotNull(picker).seconds
                    if (sec > 0) onStart(sec)
                }
            }
        }
        head.addView(button, context.dp(39), context.dp(26))
        col.addView(head, -1, context.dp(30))

        if (active) {
            val countdown = FlipCountdown(context, until).apply {
                contentDescription = "点按独立为迷你悬浮胶囊"
            }
            TactileBinder.bind(countdown, context, scaleDown = 0.97f, haptic = HapticKind.Tap) {
                host.detachCurrentPanel { sx, sy ->
                    keepAwakeOverlay.showDetached(KeepAwakeFloatMode.CAPSULE, sx, sy)
                    host.requestServiceRefresh()
                }
            }
            col.addView(countdown, LinearLayout.LayoutParams(-1, context.dp(54)).apply { topMargin = context.dp(5) })

            val track = FrameLayout(context).apply { background = TactileBinder.shape(context, 0xFFECE7F6.toInt(), 2) }
            val fill = View(context).apply {
                background = TactileBinder.shape(context, TactilePalette.ACCENT, 2)
                pivotX = 0f
            }
            track.addView(fill, FrameLayout.LayoutParams(-1, -1))
            progressFill = fill
            col.addView(track, LinearLayout.LayoutParams(-1, context.dp(3)).apply { topMargin = context.dp(5) })

            // Zero-relayout scaleX progress ticker (INTERACTION_SPEC.md Scenario 4)
            activeRootView = col
            fun updateFill(leftMs: Long) {
                if (sessionTotalMs > 0L) {
                    val frac = (leftMs.toFloat() / sessionTotalMs.toFloat()).coerceIn(0f, 1f)
                    fill.pivotX = 0f
                    fill.scaleX = if (leftMs > 0L) frac.coerceAtLeast(0.02f) else 0f
                }
            }
            val tickRunnable = object : Runnable {
                override fun run() {
                    if (activeRootView !== col) return
                    val leftMs = (until - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                    updateFill(leftMs)
                    if (leftMs > 0L) {
                        val wait = (leftMs % 1000L).let { if (it < 45L) 1000L else it }
                        col.postDelayed(this, wait)
                    }
                }
            }
            liveTick = tickRunnable
            updateFill((until - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            col.post(tickRunnable)

            val footRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val capsuleBtn = TactileBinder.label(context, "收窄胶囊", 10f, color = 0xFF6B617A.toInt()).apply {
                setPadding(context.dp(6), 0, context.dp(6), 0)
            }
            TactileBinder.bind(
                view = capsuleBtn,
                ctx = context,
                normalColor = 0xFFF3F0FA.toInt(),
                pressedColor = TactilePalette.LILAC,
                radiusDp = 7,
                scaleDown = 0.93f,
                haptic = HapticKind.Confirm
            ) {
                host.detachCurrentPanel { sx, sy ->
                    keepAwakeOverlay.showDetached(KeepAwakeFloatMode.CAPSULE, sx, sy)
                    host.requestServiceRefresh()
                }
            }
            footRow.addView(capsuleBtn, LinearLayout.LayoutParams(0, context.dp(22), 1f).apply { rightMargin = context.dp(5) })

            val extendChip = TactileBinder.label(context, "+5分", 10.5f, color = TactilePalette.ACCENT).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            TactileBinder.bind(
                view = extendChip,
                ctx = context,
                normalColor = TactilePalette.LILAC,
                pressedColor = TactilePalette.LILAC_PRESSED,
                radiusDp = 7,
                scaleDown = 0.92f,
                haptic = HapticKind.Confirm
            ) { onExtend(300) }
            footRow.addView(extendChip, LinearLayout.LayoutParams(context.dp(48), context.dp(22)))
            col.addView(footRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(6) })
        } else {
            val presetButtons = mutableListOf<Pair<Int, TextView>>()
            fun syncPresetSelection(currentSec: Int) {
                button.isEnabled = currentSec > 0
                button.alpha = if (button.isEnabled) 1f else 0.35f
                presetButtons.forEach { (sec, chip) ->
                    val match = currentSec == sec
                    chip.setTextColor(if (match) TactilePalette.ACCENT else 0xFF6A6275.toInt())
                    chip.background = TactileBinder.shape(context, if (match) TactilePalette.LILAC else 0xFFF3F1F8.toInt(), 7)
                }
            }
            val initialSec = context.defaultSeconds()
            val clock = EdgeClock(context, initialSec) { seconds -> syncPresetSelection(seconds) }
            picker = clock
            col.addView(clock, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(3) })

            val presetsRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            listOf(300 to "5分", 900 to "15分", 1800 to "30分").forEachIndexed { index, (sec, text) ->
                val chip = TactileBinder.label(context, text, 10.5f).apply {
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                }
                presetButtons += sec to chip
                TactileBinder.bind(chip, context, scaleDown = 0.91f, haptic = HapticKind.Tick) {
                    clock.setSeconds(sec, animate = true)
                    syncPresetSelection(sec)
                }
                presetsRow.addView(
                    chip,
                    LinearLayout.LayoutParams(0, context.dp(22), 1f).apply {
                        if (index > 0) leftMargin = context.dp(5)
                    }
                )
            }
            syncPresetSelection(initialSec)
            col.addView(presetsRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(5) })
        }
        return col
    }
}

/**
 * First-party [SidebarSlotProvider] for Floating Reference Image.
 */
internal class BuiltInReferenceSlot(
    private val onCloseReference: () -> Unit
) : SidebarSlotProvider {
    override val descriptor = BuiltInExtensions.ReferenceImage

    override fun isRunning(): Boolean = ReferenceStore.activeBitmap.value != null

    override fun stateSignature(): String = "${isRunning()}:${ReferenceStore.sourceBitmap != null}"

    override fun onToolFaceClick(context: Context, host: SidebarHostCallbacks) {
        host.openInlinePanel(descriptor.id, isSettingsFace = false)
    }

    override fun buildPanelView(
        context: Context,
        isSettingsFace: Boolean,
        host: SidebarHostCallbacks
    ): View {
        val hasReference = isRunning()
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(8), context.dp(7), context.dp(8), context.dp(8))
        }
        val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val back = TactileBinder.label(context, "悬浮参考图", 12f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            contentDescription = "返回工具"
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.rail_back, 0, 0, 0)
            compoundDrawablePadding = context.dp(1)
            setPadding(context.dp(2), 0, context.dp(4), 0)
        }
        TactileBinder.bind(back, context, Color.TRANSPARENT, TactilePalette.LILAC, 8, 0.95f, HapticKind.Tap) {
            host.backToTools()
        }
        head.addView(back, LinearLayout.LayoutParams(0, -1, 1f))
        head.addView(host.createInPlacePinButton(), LinearLayout.LayoutParams(context.dp(27), context.dp(27)))
        col.addView(head, -1, context.dp(29))

        val sourceRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val snipScreenBtn = TactileBinder.label(context, "抓当前屏", 11f, color = Color.WHITE).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        TactileBinder.bind(
            view = snipScreenBtn,
            ctx = context,
            normalColor = TactilePalette.ACCENT,
            pressedColor = TactilePalette.ACCENT_PRESSED,
            radiusDp = 9,
            scaleDown = 0.93f,
            haptic = HapticKind.Confirm
        ) {
            host.collapseSidebar()
            ReferenceCropActivity.openScreenCapture(context)
        }
        sourceRow.addView(snipScreenBtn, LinearLayout.LayoutParams(0, context.dp(32), 1f).apply { rightMargin = context.dp(5) })

        val pickAlbumBtn = TactileBinder.label(context, "选相册图", 11f, color = TactilePalette.ACCENT).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        TactileBinder.bind(
            view = pickAlbumBtn,
            ctx = context,
            normalColor = TactilePalette.LILAC,
            pressedColor = TactilePalette.LILAC_PRESSED,
            radiusDp = 9,
            scaleDown = 0.93f,
            haptic = HapticKind.Tap
        ) {
            host.collapseSidebar()
            ReferenceCropActivity.openPicker(context)
        }
        sourceRow.addView(pickAlbumBtn, LinearLayout.LayoutParams(0, context.dp(32), 1f))
        col.addView(sourceRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(6) })

        if (hasReference) {
            val subRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            if (ReferenceStore.sourceBitmap != null) {
                val recropBtn = TactileBinder.label(context, "重裁选区", 10.5f, color = TactilePalette.ACCENT).apply {
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                }
                TactileBinder.bind(
                    view = recropBtn,
                    ctx = context,
                    normalColor = 0xFFF3EFFA.toInt(),
                    pressedColor = TactilePalette.LILAC,
                    radiusDp = 8,
                    scaleDown = 0.93f,
                    haptic = HapticKind.Tap
                ) {
                    host.collapseIfNotPinned()
                    ReferenceCropActivity.openRecrop(context)
                }
                subRow.addView(recropBtn, LinearLayout.LayoutParams(0, context.dp(26), 1f).apply { rightMargin = context.dp(5) })
            }
            val closeBtn = TactileBinder.label(context, "关闭贴图", 10.5f, color = TactilePalette.DARK).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            TactileBinder.bind(
                view = closeBtn,
                ctx = context,
                normalColor = 0xFFEDEAF4.toInt(),
                pressedColor = 0xFFDFDAE9.toInt(),
                radiusDp = 8,
                scaleDown = 0.93f,
                haptic = HapticKind.Stop
            ) { onCloseReference() }
            subRow.addView(closeBtn, LinearLayout.LayoutParams(0, context.dp(26), 1f))
            col.addView(subRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(5) })
        } else {
            col.addView(
                TactileBinder.label(context, "抓屏不存相册，框出即贴屏", 10f, color = 0xFF716A79.toInt()),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(6) }
            )
        }
        return col
    }
}

/**
 * First-party [SidebarSlotProvider] for Floating Snippet Blocks.
 */
internal class BuiltInSnippetSlot(
    private val onSpawnSnippet: () -> Unit,
    private val onHideSnippets: () -> Unit,
    private val onClearSnippets: () -> Unit
) : SidebarSlotProvider {
    override val descriptor = BuiltInExtensions.SnippetBlocks

    private fun activeCount(): Int =
        if (SnippetStore.overlayVisible.value) SnippetStore.blocks.value.size else 0

    override fun isRunning(): Boolean = activeCount() > 0

    override fun stateSignature(): String = activeCount().toString()

    override fun onToolFaceClick(context: Context, host: SidebarHostCallbacks) {
        if (activeCount() == 0) {
            host.collapseSidebar()
            onSpawnSnippet()
        } else {
            host.openInlinePanel(descriptor.id, isSettingsFace = false)
        }
    }

    override fun buildPanelView(
        context: Context,
        isSettingsFace: Boolean,
        host: SidebarHostCallbacks
    ): View {
        val activeSnippetCount = activeCount()
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(8), context.dp(7), context.dp(8), context.dp(8))
        }
        val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val back = TactileBinder.label(context, "分段浮块", 12f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            contentDescription = "返回工具"
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.rail_back, 0, 0, 0)
            compoundDrawablePadding = context.dp(1)
            setPadding(context.dp(2), 0, context.dp(4), 0)
        }
        TactileBinder.bind(back, context, Color.TRANSPARENT, TactilePalette.LILAC, 8, 0.95f, HapticKind.Tap) {
            host.backToTools()
        }
        head.addView(back, LinearLayout.LayoutParams(0, -1, 1f))
        head.addView(host.createInPlacePinButton(), LinearLayout.LayoutParams(context.dp(27), context.dp(27)))
        col.addView(head, -1, context.dp(29))

        val spawnBtn = TactileBinder.label(
            context,
            if (activeSnippetCount > 0) "+ 新建空白浮块" else "呼出空白浮块",
            11.5f,
            color = Color.WHITE
        ).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        TactileBinder.bind(
            view = spawnBtn,
            ctx = context,
            normalColor = TactilePalette.ACCENT,
            pressedColor = TactilePalette.ACCENT_PRESSED,
            radiusDp = 9,
            scaleDown = 0.94f,
            haptic = HapticKind.Confirm
        ) {
            host.collapseIfNotPinned()
            onSpawnSnippet()
        }
        col.addView(spawnBtn, LinearLayout.LayoutParams(-1, context.dp(31)).apply { topMargin = context.dp(6) })

        if (activeSnippetCount > 0) {
            val subRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val hideBtn = TactileBinder.label(context, "暂时隐藏", 10.5f, color = TactilePalette.ACCENT).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            TactileBinder.bind(
                view = hideBtn,
                ctx = context,
                normalColor = TactilePalette.LILAC,
                pressedColor = TactilePalette.LILAC_PRESSED,
                radiusDp = 8,
                scaleDown = 0.93f,
                haptic = HapticKind.Tap
            ) {
                onHideSnippets()
                host.collapseIfNotPinned()
            }
            subRow.addView(hideBtn, LinearLayout.LayoutParams(0, context.dp(26), 1f).apply { rightMargin = context.dp(5) })

            val clearBtn = TactileBinder.label(context, "全部清空", 10.5f, color = TactilePalette.DARK).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            TactileBinder.bind(
                view = clearBtn,
                ctx = context,
                normalColor = 0xFFEDEAF4.toInt(),
                pressedColor = 0xFFDFDAE9.toInt(),
                radiusDp = 8,
                scaleDown = 0.93f,
                haptic = HapticKind.Stop
            ) { onClearSnippets() }
            subRow.addView(clearBtn, LinearLayout.LayoutParams(0, context.dp(26), 1f))
            col.addView(subRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(5) })
        } else {
            col.addView(
                TactileBinder.label(context, "多块拖到一起自动生成一、二、三、", 10f, color = 0xFF716A79.toInt()),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(6) }
            )
        }
        return col
    }
}
