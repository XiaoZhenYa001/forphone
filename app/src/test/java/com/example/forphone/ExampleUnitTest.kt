package com.example.forphone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class ExampleUnitTest {
    @Test
    fun formatDurationCompact_handlesCommonUnits() {
        assertEquals("0秒", formatDurationCompact(0))
        assertEquals("45秒", formatDurationCompact(45))
        assertEquals("5分", formatDurationCompact(300))
        assertEquals("1分30秒", formatDurationCompact(90))
        assertEquals("1小时", formatDurationCompact(3600))
        assertEquals("1时15分", formatDurationCompact(4500))
        assertEquals("99时59分59秒", formatDurationCompact(MAX_SECONDS + 500))
    }

    @Test
    fun formatCountdownClock_formatsTabularReadout() {
        assertEquals("00:00", formatCountdownClock(0))
        assertEquals("04:59", formatCountdownClock(299))
        assertEquals("59:59", formatCountdownClock(3599))
        assertEquals("01:00:00", formatCountdownClock(3600))
        assertEquals("99:59:59", formatCountdownClock(MAX_SECONDS.toLong()))
    }

    @Test
    fun edgeVerticalAnchor_defaultsTo65PercentAndRespectsBounds() {
        val defaultPercent = ((0.5f + DEFAULT_EDGE_OFFSET_Y) * 100f).roundToInt()
        val minPercent = ((0.5f + MIN_EDGE_OFFSET_Y) * 100f).roundToInt()
        val maxPercent = ((0.5f + MAX_EDGE_OFFSET_Y) * 100f).roundToInt()
        assertEquals(65, defaultPercent)
        assertEquals(20, minPercent)
        assertEquals(85, maxPercent)
        assertTrue(DEFAULT_EDGE_OFFSET_Y in MIN_EDGE_OFFSET_Y..MAX_EDGE_OFFSET_Y)
    }
}
