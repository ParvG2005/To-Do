package com.parvg.daylight.track

import daylight.core.*
import org.junit.Assert.*
import org.junit.Test

class TrackRulesTest {
    private val count = TrackField("n", "Count", "count")
    private fun entry(day: String, value: String) = TrackEntry("$day/$value", "t", 0, "UTC", day, listOf(TrackValue("n", value)))

    @Test fun largeCountGoalsOpenTheLogSheetInsteadOfAddingOne() {
        val steps = Tracker("steps", "Steps", listOf(count), goal = TrackGoal("day", 8000.0, "n"))
        assertFalse(steps.quickIncrement)
        assertFalse(steps.copy(goal = TrackGoal("day", 100.0, "n")).quickIncrement)
        assertTrue(steps.copy(goal = TrackGoal("day", 99.0, "n")).quickIncrement)
        assertTrue(steps.copy(goal = null).quickIncrement)
        val yes = Tracker("walk", "Walk", listOf(TrackField("y", "Done", "yesNo")), goal = TrackGoal("day", 1000.0))
        assertTrue(yes.quickIncrement)
        val form = Tracker("note", "Note", listOf(TrackField("x", "Text", "text")))
        assertFalse(form.quickIncrement)
    }

    @Test fun sharedWeekDrivesTheDots() {
        val water = Tracker("t", "Water", listOf(count), goal = TrackGoal("day", 9.0, "n"))
        val days = listOf(TrackDay("2026-12-14", true, true), TrackDay("2026-12-15", true, false),
            TrackDay("2026-12-16", false, false), TrackDay("2026-12-17", false, null, excused = true),
            TrackDay("2026-12-18", true, null), TrackDay("2026-12-19", false, null), TrackDay("2026-12-20", false, null))
        // Local entries are ignored when the shared week is present.
        val local = mapOf("2026-12-16" to listOf(entry("2026-12-16", "9")))
        assertEquals(listOf(WeekDot.Met, WeekDot.Logged, WeekDot.None, WeekDot.Excused, WeekDot.Logged, WeekDot.None, WeekDot.None),
            water.weekDots(TrackProgress("t", week = days), java.time.LocalDate.of(2026, 12, 14), local))
    }

    @Test fun localFallbackJudgesOnlyDailyGoals() {
        val water = Tracker("t", "Water", listOf(count), goal = TrackGoal("day", 9.0, "n"))
        assertEquals(WeekDot.None, water.weekDot(emptyList()))
        assertEquals(WeekDot.Logged, water.weekDot(listOf(entry("2026-12-14", "3"))))
        assertEquals(WeekDot.Met, water.weekDot(listOf(entry("2026-12-14", "4"), entry("2026-12-14", "5"))))
        val limit = water.copy(goal = TrackGoal("day", 2.0, "n", atMost = true))
        assertEquals(WeekDot.Met, limit.weekDot(listOf(entry("2026-12-14", "1"))))
        assertEquals(WeekDot.Logged, limit.weekDot(listOf(entry("2026-12-14", "3"))))
        assertEquals(WeekDot.Logged, water.copy(goal = TrackGoal("week", 3.0)).weekDot(listOf(entry("2026-12-14", "1"))))
        assertEquals(WeekDot.Logged, water.copy(goal = null).weekDot(listOf(entry("2026-12-14", "1"))))
        val start = java.time.LocalDate.of(2026, 12, 14)
        assertEquals(listOf(WeekDot.None, WeekDot.Met) + List(5) { WeekDot.None },
            water.weekDots(TrackProgress("t"), start, mapOf("2026-12-15" to listOf(entry("2026-12-15", "9")))))
    }

    @Test fun theLogSheetKeepsEveryMillilitre() {
        val water = TrackField("amount", "Amount", "count", unit = "glasses", displayUnit = "ml")
        assertEquals("1.32", water.stored(TrackValue("amount", "330"), null).value)
        assertEquals("1.0", water.stored(TrackValue("amount", "250"), null).value)
    }
}
