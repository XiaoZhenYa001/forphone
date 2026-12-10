package com.example.forphone

import android.content.Context
import java.util.Locale

internal const val MAX_SECONDS = 99 * 3600 + 59 * 60 + 59
internal const val LIGHT_HELP = "点「开始」后持续计时，触屏或切换应用不会重新计时。常亮面板置顶或收窄为胶囊后可任意拖动位置，同时屏幕边缘细条依然保留，可继续呼出其他工具。"
internal const val REFERENCE_HELP = "支持两种来源：①「抓屏框选」直接截取当前屏幕画面框选（不向系统相册写入多余截图）；② 从相册/截图分享到 ForPhone 或选图框选。贴出后支持单指拖动、双指缩放，点右上角「×」一键关闭。"
internal const val SNIPPET_HELP = "在任意应用上方创建轻量空白输入块；点块尾的「+」可新建更多独立分段块。按住标题栏将一个块拖到另一个目标块上松手，即隶属并入目标块并自动生成「一、 二、 三、」分段编号；随时可一键复制全文或单段拆回。"

internal const val DURATION = "durationSeconds"
internal const val SIDEBAR = "showSidebar"
internal const val LEFT = "leftEdge"

// Vertical anchor offset relative to screen center (0.0f = 50%, +0.15f = 65% default, range 20%..85% = -0.30f..+0.35f)
internal const val EDGE_OFFSET_Y = "edgeOffsetY_65"
internal const val DEFAULT_EDGE_OFFSET_Y = 0.15f
internal const val MIN_EDGE_OFFSET_Y = -0.30f
internal const val MAX_EDGE_OFFSET_Y = 0.35f

// Per-tool sidebar visibility preferences
internal const val SHOW_IN_SIDEBAR_LIGHT = "sidebar_show_light"
internal const val SHOW_IN_SIDEBAR_REFERENCE = "sidebar_show_reference"
internal const val SHOW_IN_SIDEBAR_SNIPPET = "sidebar_show_snippet"
internal const val SAVED_SNIPPETS_JSON = "saved_snippet_blocks_v1"

internal fun sidebarPrefKey(action: EdgeAction): String = when (action) {
    EdgeAction.KeepAwake -> SHOW_IN_SIDEBAR_LIGHT
    EdgeAction.ReferenceImage -> SHOW_IN_SIDEBAR_REFERENCE
    EdgeAction.SnippetBlocks -> SHOW_IN_SIDEBAR_SNIPPET
}

internal fun Context.options() = getSharedPreferences("light_options", Context.MODE_PRIVATE)
internal fun Context.defaultSeconds() = options().getInt(DURATION, 300).coerceIn(1, MAX_SECONDS)
internal fun Context.edgeOffsetY() =
    options().getFloat(EDGE_OFFSET_Y, DEFAULT_EDGE_OFFSET_Y).coerceIn(MIN_EDGE_OFFSET_Y, MAX_EDGE_OFFSET_Y)

internal fun Context.isToolShownInSidebar(action: EdgeAction): Boolean =
    options().getBoolean(sidebarPrefKey(action), true)

internal fun Context.setToolShownInSidebar(action: EdgeAction, shown: Boolean) {
    options().edit().putBoolean(sidebarPrefKey(action), shown).apply()
}

internal val ChineseNumerals = arrayOf("零", "一", "二", "三", "四", "五", "六", "七", "八", "九")

internal fun chineseSectionPrefix(zeroBasedIndex: Int): String {
    val n = (zeroBasedIndex + 1).coerceAtLeast(1)
    val label = when {
        n < 10 -> ChineseNumerals[n]
        n == 10 -> "十"
        n < 20 -> "十" + ChineseNumerals[n % 10]
        n < 100 -> {
            val tens = ChineseNumerals[n / 10] + "十"
            val ones = if (n % 10 == 0) "" else ChineseNumerals[n % 10]
            tens + ones
        }
        else -> n.toString()
    }
    return "$label、"
}

internal fun formatDurationCompact(seconds: Int): String {
    val clamped = seconds.coerceIn(0, MAX_SECONDS)
    val h = clamped / 3600
    val m = clamped / 60 % 60
    val s = clamped % 60
    return buildString {
        if (h > 0) append(h).append(if (m == 0 && s == 0) "小时" else "时")
        if (m > 0) append(m).append("分")
        if (s > 0 || (h == 0 && m == 0)) append(s).append("秒")
    }
}

internal fun formatCountdownClock(totalSeconds: Long): String {
    val safe = totalSeconds.coerceAtLeast(0L)
    val h = (safe / 3600L).coerceAtMost(99L)
    val m = safe / 60L % 60L
    val s = safe % 60L
    return if (h > 0L) {
        String.format(Locale.ROOT, "%02d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.ROOT, "%02d:%02d", m, s)
    }
}
