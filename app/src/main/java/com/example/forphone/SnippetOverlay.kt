package com.example.forphone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class SnippetSection(
    val id: String = UUID.randomUUID().toString(),
    val text: String = ""
)

internal data class SnippetBlock(
    val id: String = UUID.randomUUID().toString(),
    val sections: List<SnippetSection> = listOf(SnippetSection()),
    val x: Int = -1,
    val y: Int = -1,
    val collapsed: Boolean = false
) {
    fun formattedCopyText(): String {
        if (sections.size <= 1) return sections.firstOrNull()?.text.orEmpty()
        return sections.mapIndexed { index, sec ->
            val prefix = chineseSectionPrefix(index)
            val trimmed = sec.text.trim()
            if (trimmed.startsWith(prefix)) trimmed else "$prefix$trimmed"
        }.joinToString("\n")
    }

    fun summaryTitle(): String {
        val firstNonEmpty = sections.firstOrNull { it.text.isNotBlank() }?.text?.trim().orEmpty()
        return when {
            sections.size >= 2 && firstNonEmpty.isNotEmpty() -> {
                val short = if (firstNonEmpty.length > 5) firstNonEmpty.take(5) + "…" else firstNonEmpty
                "分段·${sections.size} $short"
            }
            sections.size >= 2 -> "分段组 · ${sections.size}"
            firstNonEmpty.isNotEmpty() -> if (firstNonEmpty.length > 7) firstNonEmpty.take(7) + "…" else firstNonEmpty
            else -> "空白浮块"
        }
    }
}

/**
 * Reactive store for floating snippet blocks with lightweight JSON persistence.
 */
internal object SnippetStore {
    private const val MAX_BLOCKS = 8
    private var initialized = false
    private val _blocks = MutableStateFlow<List<SnippetBlock>>(emptyList())
    val blocks = _blocks.asStateFlow()

    private val _overlayVisible = MutableStateFlow(false)
    val overlayVisible = _overlayVisible.asStateFlow()

    fun ensureLoaded(context: Context) {
        if (initialized) return
        initialized = true
        val raw = context.options().getString(SAVED_SNIPPETS_JSON, null) ?: return
        runCatching {
            val arr = JSONArray(raw)
            val parsed = mutableListOf<SnippetBlock>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val secArr = obj.optJSONArray("sections") ?: JSONArray()
                val secs = mutableListOf<SnippetSection>()
                for (j in 0 until secArr.length()) {
                    val sObj = secArr.getJSONObject(j)
                    secs += SnippetSection(
                        id = sObj.optString("id", UUID.randomUUID().toString()),
                        text = sObj.optString("text", "")
                    )
                }
                if (secs.isEmpty()) secs += SnippetSection()
                parsed += SnippetBlock(
                    id = obj.optString("id", UUID.randomUUID().toString()),
                    sections = secs,
                    x = obj.optInt("x", -1),
                    y = obj.optInt("y", -1),
                    collapsed = obj.optBoolean("collapsed", false)
                )
            }
            _blocks.value = parsed.take(MAX_BLOCKS)
        }
    }

    private fun save(context: Context) {
        val arr = JSONArray()
        for (b in _blocks.value) {
            val secArr = JSONArray()
            for (s in b.sections) {
                secArr.put(JSONObject().put("id", s.id).put("text", s.text))
            }
            arr.put(
                JSONObject()
                    .put("id", b.id)
                    .put("x", b.x)
                    .put("y", b.y)
                    .put("collapsed", b.collapsed)
                    .put("sections", secArr)
            )
        }
        context.options().edit().putString(SAVED_SNIPPETS_JSON, arr.toString()).apply()
    }

    fun showOrSpawnFirst(context: Context): Boolean {
        ensureLoaded(context)
        if (_blocks.value.isEmpty()) {
            val dm = context.resources.displayMetrics
            val initX = (dm.widthPixels * 0.18f).roundToInt()
            val initY = (dm.heightPixels * 0.24f).roundToInt()
            _blocks.value = listOf(SnippetBlock(x = initX, y = initY))
            save(context)
        }
        _overlayVisible.value = true
        return true
    }

    fun spawnNewAfter(context: Context, anchorBlockId: String? = null): Boolean {
        ensureLoaded(context)
        val current = _blocks.value
        if (current.size >= MAX_BLOCKS) {
            Toast.makeText(context, "最多同时悬浮 $MAX_BLOCKS 个独立块，可拖动合并整理", Toast.LENGTH_SHORT).show()
            return false
        }
        val dm = context.resources.displayMetrics
        val anchor = current.firstOrNull { it.id == anchorBlockId } ?: current.lastOrNull()
        val step = context.dp(26)
        val nextX = if (anchor != null && anchor.x >= 0) {
            (anchor.x + step).coerceIn(context.dp(8), (dm.widthPixels - context.dp(224)).coerceAtLeast(context.dp(8)))
        } else {
            (dm.widthPixels * 0.18f + current.size * step).roundToInt()
        }
        val nextY = if (anchor != null && anchor.y >= 0) {
            (anchor.y + context.dp(54)).coerceIn(context.dp(32), (dm.heightPixels * 0.72f).roundToInt())
        } else {
            (dm.heightPixels * 0.24f + current.size * step).roundToInt()
        }
        _blocks.value = current + SnippetBlock(x = nextX, y = nextY)
        _overlayVisible.value = true
        save(context)
        return true
    }

    fun updateSectionText(context: Context, blockId: String, sectionId: String, newText: String) {
        val current = _blocks.value
        var changed = false
        val updated = current.map { b ->
            if (b.id != blockId) b
            else {
                val newSecs = b.sections.map { s ->
                    if (s.id == sectionId && s.text != newText) {
                        changed = true
                        s.copy(text = newText)
                    } else s
                }
                if (changed) b.copy(sections = newSecs) else b
            }
        }
        if (changed) {
            _blocks.value = updated
            save(context)
        }
    }

    fun updatePosition(context: Context, blockId: String, x: Int, y: Int, persistNow: Boolean) {
        _blocks.value = _blocks.value.map { b ->
            if (b.id == blockId) b.copy(x = x, y = y) else b
        }
        if (persistNow) save(context)
    }

    fun setCollapsed(context: Context, blockId: String, collapsed: Boolean) {
        _blocks.value = _blocks.value.map { b ->
            if (b.id == blockId) b.copy(collapsed = collapsed) else b
        }
        save(context)
    }

    /**
     * Merges [draggedId] as subordinate section(s) appended into [targetId],
     * automatically generating Chinese section prefixes (一、 二、 三、...).
     */
    fun mergeDraggedIntoTarget(context: Context, draggedId: String, targetId: String): Boolean {
        if (draggedId == targetId) return false
        val current = _blocks.value
        val dragged = current.firstOrNull { it.id == draggedId } ?: return false
        val target = current.firstOrNull { it.id == targetId } ?: return false
        val combinedSections = target.sections + dragged.sections
        _blocks.value = current.mapNotNull { b ->
            when (b.id) {
                draggedId -> null
                targetId -> b.copy(sections = combinedSections, collapsed = false)
                else -> b
            }
        }
        save(context)
        return true
    }

    /**
     * Detaches a single section out of a merged multi-section block back into an independent block.
     */
    fun detachSection(context: Context, blockId: String, sectionId: String) {
        val current = _blocks.value
        val host = current.firstOrNull { it.id == blockId } ?: return
        if (host.sections.size <= 1) return
        val extracted = host.sections.firstOrNull { it.id == sectionId } ?: return
        val remaining = host.sections.filterNot { it.id == sectionId }
        val dm = context.resources.displayMetrics
        val detachedBlock = SnippetBlock(
            sections = listOf(extracted),
            x = (host.x + context.dp(22)).coerceIn(context.dp(8), (dm.widthPixels - context.dp(224)).coerceAtLeast(context.dp(8))),
            y = (host.y + context.dp(48)).coerceIn(context.dp(28), (dm.heightPixels * 0.75f).roundToInt()),
            collapsed = false
        )
        _blocks.value = current.map { b ->
            if (b.id == blockId) b.copy(sections = remaining) else b
        } + detachedBlock
        save(context)
    }

    fun removeBlock(context: Context, blockId: String) {
        val next = _blocks.value.filterNot { it.id == blockId }
        _blocks.value = next
        if (next.isEmpty()) _overlayVisible.value = false
        save(context)
    }

    fun hideAllOverlays() {
        _overlayVisible.value = false
    }

    fun clearAll(context: Context) {
        _blocks.value = emptyList()
        _overlayVisible.value = false
        save(context)
    }
}

/**
 * Multi-window overlay controller rendering floating blank/text blocks, trailing '+' spawn controls,
 * magnetic drag-to-merge subordination with automatic Chinese ordinals (一、 二、 三、...),
 * soft keyboard focus switching, and 2D draggable compact capsules.
 */
internal class SnippetOverlayManager(
    private val serviceContext: Context,
    private val onEmptyOrHidden: () -> Unit
) {
    private val ctx = ContextThemeWrapper(serviceContext, android.R.style.Theme_Material_Light_NoActionBar)
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val imm = ctx.getSystemService(InputMethodManager::class.java)
    private val clipboard = ctx.getSystemService(ClipboardManager::class.java)
    private val glide = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    private val windows = LinkedHashMap<String, BlockWindowHolder>()
    private var focusedBlockId: String? = null
    private var hoveredTargetId: String? = null

    val hasActiveWindows: Boolean
        get() = windows.isNotEmpty()

    fun setTemporarilyHidden(hidden: Boolean) {
        windows.values.forEach { holder ->
            if (holder.root.isAttachedToWindow) {
                holder.root.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
            }
        }
    }

    fun sync() {
        if (!SnippetStore.overlayVisible.value) {
            removeAll()
            return
        }
        val desired = SnippetStore.blocks.value
        if (desired.isEmpty()) {
            removeAll()
            return
        }
        val desiredIds = desired.map { it.id }.toSet()
        val staleIds = windows.keys.filter { it !in desiredIds }
        staleIds.forEach { id ->
            if (focusedBlockId == id) focusedBlockId = null
            windows.remove(id)?.detach()
        }

        desired.forEach { block ->
            val existing = windows[block.id]
            if (existing == null) {
                val created = BlockWindowHolder(block)
                windows[block.id] = created
                created.attach()
            } else {
                existing.updateModel(block)
            }
        }
    }

    fun removeAll() {
        releaseEditorFocus()
        hoveredTargetId = null
        windows.values.forEach { it.detach() }
        windows.clear()
    }

    private fun requestEditorFocus(holder: BlockWindowHolder, editor: EditText) {
        if (focusedBlockId != null && focusedBlockId != holder.block.id) {
            windows[focusedBlockId]?.setWindowFocusable(false)
        }
        focusedBlockId = holder.block.id
        holder.setWindowFocusable(true)
        editor.post {
            editor.requestFocus()
            editor.setSelection(editor.text?.length ?: 0)
            imm?.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun releaseEditorFocus() {
        val currentId = focusedBlockId ?: return
        focusedBlockId = null
        windows[currentId]?.let { holder ->
            imm?.hideSoftInputFromWindow(holder.root.windowToken, 0)
            holder.root.clearFocus()
            holder.setWindowFocusable(false)
        }
    }

    private fun evaluateMergeCandidate(dragged: BlockWindowHolder): BlockWindowHolder? {
        if (dragged.block.collapsed) return null
        val dRect = dragged.screenBounds()
        val dCenterX = dRect.centerX()
        val dCenterY = dRect.centerY()
        var best: BlockWindowHolder? = null
        var bestDist = Float.MAX_VALUE
        for (candidate in windows.values) {
            if (candidate.block.id == dragged.block.id || candidate.block.collapsed) continue
            val cRect = candidate.screenBounds()
            val expanded = Rect(
                cRect.left - ctx.dp(18),
                cRect.top - ctx.dp(18),
                cRect.right + ctx.dp(18),
                cRect.bottom + ctx.dp(18)
            )
            if (expanded.contains(dCenterX, dCenterY) || overlapRatio(dRect, cRect) >= 0.24f) {
                val dist = hypot((dCenterX - cRect.centerX()).toFloat(), (dCenterY - cRect.centerY()).toFloat())
                if (dist < bestDist) {
                    bestDist = dist
                    best = candidate
                }
            }
        }
        return best
    }

    private fun overlapRatio(a: Rect, b: Rect): Float {
        val interL = max(a.left, b.left)
        val interT = max(a.top, b.top)
        val interR = min(a.right, b.right)
        val interB = min(a.bottom, b.bottom)
        if (interR <= interL || interB <= interT) return 0f
        val interArea = (interR - interL).toFloat() * (interB - interT).toFloat()
        val minArea = min(a.width() * a.height(), b.width() * b.height()).coerceAtLeast(1).toFloat()
        return interArea / minArea
    }

    private fun updateHoverHighlight(dragged: BlockWindowHolder) {
        val candidate = evaluateMergeCandidate(dragged)
        val nextTargetId = candidate?.block?.id
        if (nextTargetId != hoveredTargetId) {
            hoveredTargetId?.let { oldId -> windows[oldId]?.setMergeTargetHighlight(false) }
            hoveredTargetId = nextTargetId
            if (candidate != null) {
                candidate.setMergeTargetHighlight(true)
                dragged.setSubordinatePreview(true)
                Haptics.tick(dragged.root, throttleMs = 45L)
            } else {
                dragged.setSubordinatePreview(false)
            }
        }
    }

    private fun finishDragAndMaybeMerge(dragged: BlockWindowHolder) {
        val targetId = hoveredTargetId
        hoveredTargetId = null
        windows.values.forEach { it.setMergeTargetHighlight(false) }
        dragged.setSubordinatePreview(false)

        if (targetId != null && SnippetStore.mergeDraggedIntoTarget(ctx, dragged.block.id, targetId)) {
            Haptics.confirm(dragged.root)
            sync()
            windows[targetId]?.pulseMerged()
        } else {
            SnippetStore.updatePosition(ctx, dragged.block.id, dragged.params.x, dragged.params.y, persistNow = true)
            Haptics.gestureEnd(dragged.root)
        }
    }

    private fun statusBarOffsetPx(): Int {
        val resId = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) ctx.resources.getDimensionPixelSize(resId) else 0
    }

    private inner class BlockWindowHolder(var block: SnippetBlock) {
        private val paper = Color.rgb(252, 251, 255)
        private val lilac = Color.rgb(238, 232, 246)
        private val accent = 0xFF5843A4.toInt()
        private val ink = Color.rgb(46, 39, 58)

        val root = BlockRootView(ctx)
        private var card: FrameLayout? = null
        private var headerTitleView: TextView? = null
        private var defaultTitleText: String = ""
        private var structureSignature: String = ""

        val params = WindowManager.LayoutParams(
            -2, -2,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
            title = "ForPhone 分段浮块"
        }

        private fun computeSignature(b: SnippetBlock): String =
            "${b.collapsed}|" + b.sections.joinToString(",") { it.id }

        fun screenBounds(): Rect {
            val loc = IntArray(2)
            root.getLocationOnScreen(loc)
            val w = root.width.takeIf { it > 0 } ?: params.width
            val h = root.height.takeIf { it > 0 } ?: params.height
            return Rect(loc[0], loc[1], loc[0] + w, loc[1] + h)
        }

        fun setWindowFocusable(focusable: Boolean) {
            params.flags = if (focusable) {
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
            } else {
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
            }
            if (root.isAttachedToWindow) {
                wm.updateViewLayout(root, params)
            }
        }

        fun setMergeTargetHighlight(highlighted: Boolean) {
            val c = card ?: return
            val corner = if (block.collapsed) 17 else 14
            c.background = GradientDrawable().apply {
                setColor(if (highlighted) 0xFFF3EEFC.toInt() else paper)
                cornerRadius = ctx.dpf(corner.toFloat())
                setStroke(
                    ctx.dp(if (highlighted) 2 else 1).coerceAtLeast(1),
                    if (highlighted) accent else 0xFFD7D1E4.toInt()
                )
            }
            headerTitleView?.text = if (highlighted) {
                "松手并入 → 第 ${block.sections.size + 1} 段"
            } else {
                defaultTitleText
            }
            headerTitleView?.setTextColor(if (highlighted) accent else 0xFF6B6279.toInt())
        }

        fun setSubordinatePreview(subordinate: Boolean) {
            val c = card ?: return
            c.animate()
                .scaleX(if (subordinate) 0.93f else 1.02f)
                .scaleY(if (subordinate) 0.93f else 1.02f)
                .alpha(if (subordinate) 0.85f else 1f)
                .setDuration(105)
                .start()
        }

        fun pulseMerged() {
            val c = card ?: return
            c.scaleX = 1.05f
            c.scaleY = 1.05f
            c.animate().scaleX(1f).scaleY(1f).setDuration(170).setInterpolator(glide).start()
        }

        fun attach() {
            rebuildUI()
            applyMeasuredBounds(initialAttach = true)
            card?.apply {
                alpha = 0f
                scaleX = 0.92f
                scaleY = 0.92f
            }
            wm.addView(root, params)
            card?.animate()
                ?.alpha(1f)
                ?.scaleX(1f)
                ?.scaleY(1f)
                ?.setDuration(170)
                ?.setInterpolator(glide)
                ?.start()
        }

        fun updateModel(next: SnippetBlock) {
            val sig = computeSignature(next)
            val prevCollapsed = block.collapsed
            block = next
            if (sig != structureSignature) {
                if (focusedBlockId == block.id) releaseEditorFocus()
                rebuildUI()
                applyMeasuredBounds(initialAttach = false)
            } else if (prevCollapsed != next.collapsed) {
                rebuildUI()
                applyMeasuredBounds(initialAttach = false)
            } else if (block.collapsed) {
                headerTitleView?.text = block.summaryTitle()
            }
        }

        fun detach() {
            root.removeAllViews()
            if (root.isAttachedToWindow) {
                wm.removeViewImmediate(root)
            }
        }

        private fun cardWidthDp(): Int = when {
            block.collapsed -> 136
            block.sections.size >= 2 -> 236
            else -> 212
        }

        private fun applyMeasuredBounds(initialAttach: Boolean) {
            val c = card ?: return
            val contentW = ctx.dp(cardWidthDp())
            c.measure(
                View.MeasureSpec.makeMeasureSpec(contentW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val pad = ctx.dp(10)
            val winW = contentW + pad
            val winH = c.measuredHeight.coerceAtLeast(ctx.dp(34)) + pad
            val dm = ctx.resources.displayMetrics
            val rawX = if (block.x >= 0) block.x else (dm.widthPixels * 0.18f).roundToInt()
            val rawY = if (block.y >= 0) block.y else (dm.heightPixels * 0.24f).roundToInt()
            val (cx, cy) = clampPosition(rawX, rawY, winW, winH)

            params.width = winW
            params.height = winH
            params.x = cx
            params.y = cy
            if (!initialAttach && root.isAttachedToWindow) {
                wm.updateViewLayout(root, params)
            }
        }

        private fun clampPosition(x: Int, y: Int, w: Int, h: Int): Pair<Int, Int> {
            val dm = ctx.resources.displayMetrics
            val maxX = (dm.widthPixels - w).coerceAtLeast(0)
            val maxY = (dm.heightPixels - statusBarOffsetPx() - h - ctx.dp(10)).coerceAtLeast(0)
            return x.coerceIn(0, maxX) to y.coerceIn(ctx.dp(4), maxY.coerceAtLeast(ctx.dp(4)))
        }

        private fun shape(color: Int, radiusDp: Int, strokeColor: Int = 0, strokeDp: Int = 1) =
            GradientDrawable().apply {
                setColor(color)
                cornerRadius = ctx.dpf(radiusDp.toFloat())
                if (strokeColor != 0) setStroke(ctx.dp(strokeDp).coerceAtLeast(1), strokeColor)
            }

        private fun smallChip(
            text: String,
            textColor: Int,
            bgColor: Int,
            pressedBg: Int,
            haptic: HapticKind = HapticKind.Tap,
            onClick: () -> Unit
        ): TextView {
            return TextView(ctx).apply {
                this.text = text
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(textColor)
                gravity = Gravity.CENTER
                includeFontPadding = false
                background = shape(bgColor, 7)
                isClickable = true
                isFocusable = false
                setOnTouchListener { v, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            v.animate().scaleX(0.91f).scaleY(0.91f).setDuration(80).start()
                            v.background = shape(pressedBg, 7)
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            v.animate().scaleX(1f).scaleY(1f).setDuration(130).start()
                            v.background = shape(bgColor, 7)
                        }
                    }
                    false
                }
                setOnClickListener {
                    Haptics.perform(it, haptic)
                    onClick()
                }
            }
        }

        private fun rebuildUI() {
            structureSignature = computeSignature(block)
            root.removeAllViews()
            val corner = if (block.collapsed) 17 else 14
            val container = FrameLayout(ctx).apply {
                background = shape(paper, corner, 0xFFD7D1E4.toInt())
                clipToOutline = true
                elevation = ctx.dpf(5f)
            }
            val pad = ctx.dp(5)
            root.addView(
                container,
                FrameLayout.LayoutParams(ctx.dp(cardWidthDp()), -2).apply {
                    setMargins(pad, pad, pad, pad)
                }
            )
            card = container

            if (block.collapsed) {
                buildCollapsedCapsule(container)
            } else {
                buildExpandedCard(container)
            }
        }

        private fun buildCollapsedCapsule(container: FrameLayout) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.dp(9), ctx.dp(4), ctx.dp(5), ctx.dp(4))
            }
            val expandBtn = TextView(ctx).apply {
                defaultTitleText = block.summaryTitle()
                text = defaultTitleText
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(accent)
                maxLines = 1
                includeFontPadding = false
                gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
                setOnClickListener {
                    Haptics.tap(it)
                    SnippetStore.setCollapsed(ctx, block.id, false)
                    sync()
                }
            }
            headerTitleView = expandBtn
            row.addView(expandBtn, LinearLayout.LayoutParams(0, ctx.dp(26), 1f))

            val closeChip = smallChip("×", 0xFF5D536B.toInt(), 0xFFF1EEF7.toInt(), lilac, HapticKind.Stop) {
                SnippetStore.removeBlock(ctx, block.id)
                sync()
                if (!hasActiveWindows) onEmptyOrHidden()
            }
            row.addView(closeChip, LinearLayout.LayoutParams(ctx.dp(24), ctx.dp(24)))
            container.addView(row, -1, ctx.dp(34))
        }

        private fun buildExpandedCard(container: FrameLayout) {
            val isMulti = block.sections.size >= 2
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(ctx.dp(8), ctx.dp(6), ctx.dp(8), ctx.dp(8))
            }

            // Header bar: drag handle + dynamic merge hint + Copy / Collapse / Close
            val head = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val gripDots = object : View(ctx) {
                private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF9C93AB.toInt() }
                override fun onDraw(canvas: Canvas) {
                    val r = context.dpf(1.2f)
                    for (rx in listOf(0.32f, 0.68f)) {
                        for (ry in listOf(0.28f, 0.50f, 0.72f)) {
                            canvas.drawCircle(width * rx, height * ry, r, p)
                        }
                    }
                }
            }
            head.addView(gripDots, LinearLayout.LayoutParams(ctx.dp(11), ctx.dp(18)))

            defaultTitleText = if (isMulti) "分段组 · ${block.sections.size} 段" else "浮块（拖至他块可合并）"
            val titleTv = TextView(ctx).apply {
                text = defaultTitleText
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(if (isMulti) accent else 0xFF6B6279.toInt())
                includeFontPadding = false
                maxLines = 1
                setPadding(ctx.dp(3), 0, ctx.dp(4), 0)
            }
            headerTitleView = titleTv
            head.addView(titleTv, LinearLayout.LayoutParams(0, -2, 1f))

            val copyBtn = smallChip("复制", accent, lilac, 0xFFE0D5F0.toInt(), HapticKind.Confirm) {
                val content = block.formattedCopyText()
                if (content.isBlank()) {
                    Toast.makeText(ctx, "当前浮块暂无文字", Toast.LENGTH_SHORT).show()
                } else {
                    clipboard?.setPrimaryClip(ClipData.newPlainText("ForPhone 分段浮块", content))
                    Toast.makeText(ctx, if (isMulti) "已复制全部编号分段" else "已复制内容", Toast.LENGTH_SHORT).show()
                }
            }
            head.addView(copyBtn, LinearLayout.LayoutParams(ctx.dp(34), ctx.dp(22)).apply { rightMargin = ctx.dp(4) })

            val collapseBtn = smallChip("收窄", 0xFF635A72.toInt(), 0xFFF2EFF8.toInt(), lilac, HapticKind.Tap) {
                releaseEditorFocus()
                SnippetStore.setCollapsed(ctx, block.id, true)
                sync()
            }
            head.addView(collapseBtn, LinearLayout.LayoutParams(ctx.dp(34), ctx.dp(22)).apply { rightMargin = ctx.dp(4) })

            val closeBtn = smallChip("×", 0xFF5A5068.toInt(), 0xFFF2EFF8.toInt(), 0xFFE4DFEE.toInt(), HapticKind.Stop) {
                if (focusedBlockId == block.id) releaseEditorFocus()
                SnippetStore.removeBlock(ctx, block.id)
                sync()
                if (!hasActiveWindows) onEmptyOrHidden()
            }
            head.addView(closeBtn, LinearLayout.LayoutParams(ctx.dp(22), ctx.dp(22)))
            col.addView(head, -1, ctx.dp(24))

            if (!isMulti) {
                // Single blank block: [ EditText ] + trailing [ + ] control right after it
                val section = block.sections.first()
                val bodyRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.BOTTOM
                }
                val editor = buildSectionEditText(
                    section = section,
                    hintText = "输入文字…",
                    maxLinesCount = 5
                )
                bodyRow.addView(
                    editor,
                    LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = ctx.dp(6) }
                )
                val spawnBtn = smallChip("+", Color.WHITE, accent, 0xFF463387.toInt(), HapticKind.Confirm) {
                    releaseEditorFocus()
                    if (SnippetStore.spawnNewAfter(ctx, block.id)) {
                        sync()
                    }
                }.apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    contentDescription = "新建另一个独立空白浮块"
                }
                bodyRow.addView(spawnBtn, LinearLayout.LayoutParams(ctx.dp(30), ctx.dp(30)))
                col.addView(bodyRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(6) })
            } else {
                // Multi-section merged block: automatically numbered 一、 二、 三、...
                val listLayout = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                block.sections.forEachIndexed { idx, section ->
                    if (idx > 0) {
                        listLayout.addView(
                            View(ctx).apply { background = shape(0xFFE9E4F2.toInt(), 1) },
                            LinearLayout.LayoutParams(-1, ctx.dp(1).coerceAtLeast(1)).apply {
                                topMargin = ctx.dp(4)
                                bottomMargin = ctx.dp(4)
                            }
                        )
                    }
                    val secRow = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.TOP
                    }
                    val prefixTv = TextView(ctx).apply {
                        text = chineseSectionPrefix(idx)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextColor(accent)
                        includeFontPadding = false
                        setPadding(ctx.dp(2), ctx.dp(6), ctx.dp(2), 0)
                    }
                    secRow.addView(prefixTv, LinearLayout.LayoutParams(-2, -2))

                    val editor = buildSectionEditText(
                        section = section,
                        hintText = "第 ${idx + 1} 段内容…",
                        maxLinesCount = 4
                    )
                    secRow.addView(editor, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = ctx.dp(4) })

                    val detachBtn = smallChip("拆", accent, 0xFFF2EEF9.toInt(), lilac, HapticKind.Tap) {
                        releaseEditorFocus()
                        SnippetStore.detachSection(ctx, block.id, section.id)
                        sync()
                    }.apply {
                        contentDescription = "拆出为独立浮块"
                    }
                    secRow.addView(
                        detachBtn,
                        LinearLayout.LayoutParams(ctx.dp(24), ctx.dp(24)).apply { topMargin = ctx.dp(3) }
                    )
                    listLayout.addView(secRow, -1, -2)
                }

                val scroll = ScrollView(ctx).apply {
                    isVerticalScrollBarEnabled = true
                    addView(listLayout)
                }
                listLayout.measure(
                    View.MeasureSpec.makeMeasureSpec(ctx.dp(220), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                )
                val scrollH = min(listLayout.measuredHeight.coerceAtLeast(ctx.dp(56)), ctx.dp(196))
                col.addView(scroll, LinearLayout.LayoutParams(-1, scrollH).apply { topMargin = ctx.dp(6) })

                // Trailing footer with '+' to spawn another independent blank block anytime
                val footRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL or Gravity.END
                }
                val hintTv = TextView(ctx).apply {
                    text = "其他块拖入此处将续编为「${chineseSectionPrefix(block.sections.size)}」"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                    setTextColor(0xFF7B7389.toInt())
                    includeFontPadding = false
                }
                footRow.addView(hintTv, LinearLayout.LayoutParams(0, -2, 1f))

                val spawnBtn = smallChip("+ 新建块", Color.WHITE, accent, 0xFF463387.toInt(), HapticKind.Confirm) {
                    releaseEditorFocus()
                    if (SnippetStore.spawnNewAfter(ctx, block.id)) {
                        sync()
                    }
                }
                footRow.addView(spawnBtn, LinearLayout.LayoutParams(ctx.dp(54), ctx.dp(24)))
                col.addView(footRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(6) })
            }

            container.addView(col)
        }

        private fun buildSectionEditText(
            section: SnippetSection,
            hintText: String,
            maxLinesCount: Int
        ): EditText {
            return EditText(ctx).apply {
                setText(section.text)
                hint = hintText
                setHintTextColor(0xFF9E96AC.toInt())
                setTextColor(ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                background = shape(0xFFF6F4FB.toInt(), 8)
                setPadding(ctx.dp(8), ctx.dp(6), ctx.dp(8), ctx.dp(6))
                minLines = 1
                maxLines = maxLinesCount
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                isFocusable = true
                isFocusableInTouchMode = true

                var downX = 0f
                var downY = 0f
                setOnTouchListener { v, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downX = ev.rawX
                            downY = ev.rawY
                        }
                        MotionEvent.ACTION_UP -> {
                            if (hypot(ev.rawX - downX, ev.rawY - downY) < ViewConfiguration.get(ctx).scaledTouchSlop) {
                                requestEditorFocus(this@BlockWindowHolder, v as EditText)
                            }
                        }
                    }
                    false
                }

                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(s: Editable?) {
                        val updated = s?.toString().orEmpty()
                        val previousLineCount = lineCount
                        SnippetStore.updateSectionText(ctx, block.id, section.id, updated)
                        block = SnippetStore.blocks.value.firstOrNull { it.id == block.id } ?: block
                        post {
                            if (root.isAttachedToWindow && lineCount != previousLineCount) {
                                applyMeasuredBounds(initialAttach = false)
                            }
                        }
                    }
                })
            }
        }

        inner class BlockRootView(context: Context) : FrameLayout(context) {
            private val slop = ViewConfiguration.get(context).scaledTouchSlop
            private var downRawX = 0f
            private var downRawY = 0f
            private var startX = 0
            private var startY = 0
            private var dragging = false
            private var startedInHeader = false

            init {
                clipChildren = false
                clipToPadding = false
                isHapticFeedbackEnabled = true
            }

            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
            }

            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && focusedBlockId == block.id) {
                    if (event.action == KeyEvent.ACTION_UP) {
                        releaseEditorFocus()
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }

            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    if (focusedBlockId == block.id) {
                        releaseEditorFocus()
                    }
                    return true
                }
                return super.dispatchTouchEvent(ev)
            }

            override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = ev.rawX
                        downRawY = ev.rawY
                        startX = params.x
                        startY = params.y
                        dragging = false
                        // Header zone or collapsed capsule drags immediately on slop; body allows vertical text scroll
                        startedInHeader = block.collapsed || ev.y <= context.dp(38)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = ev.rawX - downRawX
                        val dy = ev.rawY - downRawY
                        val dist = hypot(dx, dy)
                        val shouldDrag = if (startedInHeader) {
                            dist > slop
                        } else {
                            dist > slop * 1.35f && kotlin.math.abs(dx) > kotlin.math.abs(dy)
                        }
                        if (shouldDrag) {
                            beginDrag()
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
                            beginDrag()
                        }
                        if (dragging) {
                            val (cx, cy) = clampPosition(
                                startX + dx.roundToInt(),
                                startY + dy.roundToInt(),
                                params.width,
                                params.height
                            )
                            params.x = cx
                            params.y = cy
                            if (isAttachedToWindow) wm.updateViewLayout(this, params)
                            updateHoverHighlight(this@BlockWindowHolder)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (dragging) {
                            dragging = false
                            card?.animate()?.scaleX(1f)?.scaleY(1f)?.alpha(1f)?.setDuration(130)?.start()
                            finishDragAndMaybeMerge(this@BlockWindowHolder)
                        }
                        return true
                    }
                }
                return super.onTouchEvent(ev)
            }

            private fun beginDrag() {
                dragging = true
                releaseEditorFocus()
                Haptics.tick(this, throttleMs = 60L)
                card?.animate()?.scaleX(1.02f)?.scaleY(1.02f)?.setDuration(95)?.start()
            }
        }
    }
}
