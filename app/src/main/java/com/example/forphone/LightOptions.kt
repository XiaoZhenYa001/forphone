package com.example.forphone

import android.content.Context
import java.util.Locale

internal const val MAX_SECONDS = 99 * 3600 + 59 * 60 + 59
internal const val LIGHT_HELP = "点「开始」后持续计时，触屏或切换应用不会重新计时。例如系统 30 秒熄屏，选 5 分钟后放下手机仍会保持亮屏；到点交回系统休眠，按电源键可随时锁屏。"
internal const val REFERENCE_HELP = "从系统截图或相册点「分享 → ForPhone」，也可在应用内或侧边栏点选图片，框出配料表、尺寸或地址后点「悬浮选区」即可贴在屏幕上方。支持单指自由拖动、双指捏合缩放，点右上角「×」一键关闭。"
internal const val DURATION = "durationSeconds"
internal const val SIDEBAR = "showSidebar"
internal const val LEFT = "leftEdge"

// Vertical anchor offset relative to screen center (0.0f = 50%, +0.15f = 65% default, range 20%..85% = -0.30f..+0.35f)
internal const val EDGE_OFFSET_Y = "edgeOffsetY_65"
internal const val DEFAULT_EDGE_OFFSET_Y = 0.15f
internal const val MIN_EDGE_OFFSET_Y = -0.30f
internal const val MAX_EDGE_OFFSET_Y = 0.35f

internal fun Context.options() = getSharedPreferences("light_options", Context.MODE_PRIVATE)
internal fun Context.defaultSeconds() = options().getInt(DURATION, 300).coerceIn(1, MAX_SECONDS)
internal fun Context.edgeOffsetY() =
    options().getFloat(EDGE_OFFSET_Y, DEFAULT_EDGE_OFFSET_Y).coerceIn(MIN_EDGE_OFFSET_Y, MAX_EDGE_OFFSET_Y)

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
