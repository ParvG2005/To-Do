package com.parvg.daylight

import daylight.core.WorkBlock
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class PeriodTests {
    private val sunday = LocalDate.of(2026, 12, 27)

    @Test fun firstWeekdayUsesCalendarNumbering() {
        assertEquals(sunday, planWeek(sunday, 1))
        assertEquals(sunday.minusDays(6), planWeek(sunday, 2))
        assertEquals(sunday.minusDays(1), planWeek(sunday, 7))
        assertEquals(sunday, planWeek(LocalDate.of(2027, 1, 2), 1))
    }

    @Test fun quarterAndDeadlineLimitsAreInclusive() {
        assertEquals(LocalDate.of(2026, 12, 31), quarterEnd(sunday))
        assertEquals(LocalDate.of(2027, 1, 1), quarterEnd(LocalDate.of(2026, 12, 31)))
        assertEquals(sunday.plusDays(1), boundedEnd(sunday, sunday))
        assertEquals(sunday.plusDays(91), boundedEnd(sunday, sunday.plusDays(150)))
        assertEquals(sunday.plusDays(13), boundedEnd(sunday, sunday.plusDays(13)))
    }

    @Test fun draggingMidnightContinuationPreservesDurationAndOriginalOffset() {
        val block = WorkBlock("a", "2026-12-26", "23:00", "America/New_York", 120, epochMillis = 12345)
        val moved = movedBlock(block, sunday, sunday.plusDays(4))
        assertEquals("2026-12-30", moved.date)
        assertEquals(block.durationMin, moved.durationMin)
        assertEquals(block.id, moved.id)
        assertEquals(block.zone, moved.zone)
        assertEquals("23:00", moved.time)
        assertNull(moved.epochMillis)
    }
}
