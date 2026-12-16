package com.parvg.daylight

import androidx.compose.ui.geometry.Offset
import daylight.core.*
import java.time.LocalDate
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

/** Rules behind the 16 Dec 2026 walkthrough fixes (design/demo-walkthrough). */
class WalkthroughFixesTest {
    private val today = LocalDate.of(2026, 12, 16)

    @Test fun postponeNeverProposesAPastDate() {
        // A missed 6 Nov occurrence moves to tomorrow, keeping its time and zone.
        val missed = Deadline("2026-11-06", "11:00", "Europe/Berlin", epochMillis = 1L)
        assertEquals(Deadline("2026-12-17", "11:00", "Europe/Berlin"), postponeDefault(missed, today))
        // Today and later occurrences move one day after themselves.
        assertEquals(Deadline("2026-12-17", "09:30"), postponeDefault(Deadline("2026-12-16", "09:30"), today))
        assertEquals(Deadline("2026-12-21"), postponeDefault(Deadline("2026-12-20"), today))
        // Yesterday is already in the past.
        assertEquals(Deadline("2026-12-17"), postponeDefault(Deadline("2026-12-15"), today))
    }

    @Test fun longOverdueListsStartCollapsedUntilTheUserChooses() {
        assertTrue(overdueExpanded(null, 3))
        assertFalse(overdueExpanded(null, 4))
        assertFalse(overdueExpanded(null, 12))
        assertTrue(overdueExpanded(true, 12))
        assertFalse(overdueExpanded(false, 1))
    }

    @Test fun closedDaysAreNotReportedAsOverload() {
        assertEquals("Day off", loadLabel(0, true))
        assertEquals("Closed · " + duration(210), loadLabel(210, true))
        assertEquals(duration(210), loadLabel(210, false))
    }

    @Test fun dailyRepeatsDoNotSaturateMonthDensity() {
        fun event(task: String, occurrence: String? = null, kind: String = "block", done: Boolean = false) =
            PlanEvent(task, occurrence, kind, null, Deadline("2026-12-16"), 30, false, done, emptyList(), 0, "open")
        val events = listOf(event("prep", "prep@1"), event("dough", "dough@1"), event("order", "order@1"),
            event("cake"), event("cake", kind = "deadline"), event("call", done = true))
        val day = DayPlan("2026-12-16", 90, 480, 90, 5, 1, 1, 0, events)
        assertEquals(2, monthDots(day, 0))
        assertEquals(1, monthDots(day, 1))
        assertEquals(3, monthDots(day, 2))
        assertEquals(1, monthDots(day, 3))
    }

    @Test fun completedTasksFollowOpenOnesInManualOrder() {
        val tasks = listOf(Task("a", "A", order = 0, done = true), Task("b", "B", order = 1),
            Task("c", "C", order = 2, done = true), Task("d", "D", order = 3),
            Task("d1", "D1", parentId = "d", order = 0, done = true), Task("d2", "D2", parentId = "d", order = 1))
        assertEquals(listOf("b", "d", "d2", "d1", "a", "c"), libraryRows(tasks, emptySet()).map { it.task.id })
        assertEquals(listOf(0, 0, 1, 1, 0, 0), libraryRows(tasks, emptySet()).map { it.depth })
    }

    @Test fun unblockedDependentsBecomeAReadyNotice() {
        fun reply(json: String) = codec.parseToJsonElement(json).jsonObject
        assertNull(readyNotice(reply("""{"ok":true,"id":"a"}""")))
        assertNull(readyNotice(reply("""{"ok":true,"unblocked":[]}""")))
        assertEquals("“Stollen production” is ready",
            readyNotice(reply("""{"ok":true,"unblocked":[{"id":"s","title":"Stollen production","readyToStart":true}]}""")))
        assertEquals("2 tasks are ready",
            readyNotice(reply("""{"ok":true,"unblocked":[{"id":"a","title":"A"},{"id":"b","title":"B"}]}""")))
    }

    @Test fun suggestedListsKeepTheStoreOrder() {
        assertEquals(listOf("shop" to "Shop & maintenance", "home" to "Home"),
            suggestedLists("""[{"id":"shop","name":"Shop & maintenance"},{"id":"home","name":"Home"}]"""))
        assertTrue(suggestedLists("[]").isEmpty())
    }

    @Test fun midnightBlocksKeepTheirWholeRange() {
        val start = 1_000_000_000_000L
        val hour = 3_600_000L
        val block = WorkBlock("b", "2026-12-15", "22:30", durationMin = 180, epochMillis = start)
        fun part(from: Long, to: Long) = PlanEvent("t", null, "block", block, block.start(), ((to - from) / 60000).toInt(),
            false, false, emptyList(), 0, "open", segmentStart = from, segmentEnd = to)
        assertEquals(BlockSpan(start, start + 3 * hour, false), blockSpan(part(start, start + 90 * 60000L)))
        assertEquals(BlockSpan(start, start + 3 * hour, true), blockSpan(part(start + 90 * 60000L, start + 3 * hour)))
        assertNull(blockSpan(part(start, start + 3 * hour)))
        assertNull(blockSpan(part(start, start + 3 * hour).copy(segmentStart = null, segmentEnd = null)))
    }

    @Test fun orbSnapsToTheNearerSideEdge() {
        assertEquals(Offset(0f, .3f), snapOrb(Offset(.2f, .3f)))
        assertEquals(Offset(1f, .9f), snapOrb(Offset(.5f, .9f)))
        assertEquals(Offset(1f, 0f), snapOrb(Offset(1f, 0f)))
    }
}
