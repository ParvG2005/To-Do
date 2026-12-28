package com.parvg.daylight

import androidx.compose.ui.test.*
import daylight.core.*
import daylight.store.androidPlan
import com.parvg.daylight.surfaces.projectDay
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

/** Deadlines apart from work, on one task and on the dates of a repeat. */
class DeadlineEditingTest : CoreScreenTest() {
    private fun due(id: String, occurrence: String?) = codec.decodeFromString<DeadlineState>(store.deadline(id, occurrence)!!).deadline?.date
    /** Every Friday from 18 Dec, due the same day at 5 PM. */
    private fun lab() = save(CreateTask("Lab record", deadline = Deadline("2026-12-18", "17:00"),
        repeatRule = RepeatRule("weekly", "2026-12-18", weekdays = listOf(6))))
    private fun open(id: String, date: String) {
        model.nextId = "$id@$date"
        show("task/$id")
    }

    @Test fun aRepeatOpensTheDeadlineOfTheDateOnScreen() {
        val id = lab()
        open(id, "2026-12-25")
        seen("Fri 25 Dec 5 PM")
        tap("Deadline")
        assertEquals("deadline/$id/$id@2026-12-25", model.modal)
        seen("Only Fri 25 Dec")
        tap("Tomorrow")
        tap("Save")
        assertEquals("2026-12-16", due(id, "$id@2026-12-25"))
        assertEquals("2026-12-18", due(id, "$id@2026-12-18"))
        assertEquals("2027-01-01", due(id, "$id@2027-01-01"))
    }

    @Test fun aRepeatWithNoDateGivenUsesItsNextOne() {
        val id = lab()
        save(EditOccurrence(id, "$id@2026-12-18", "skipped"))
        model.sheet("deadline/$id")
        show("inbox")
        seen("Only Fri 25 Dec")
        seen("5 PM")
    }

    @Test fun removingAsksForThisOneTheFutureOrAll() {
        val id = lab()
        open(id, "2026-12-25")
        tap("Deadline")
        tap("Remove deadline")
        assertEquals(listOf("2026-12-18", null, "2027-01-01"), listOf("2026-12-18", "2026-12-25", "2027-01-01").map { due(id, "$id@$it") })
        tap("Deadline")
        tap("This and future dates")
        tap("Remove deadline")
        assertEquals(listOf("2026-12-18", null, null), listOf("2026-12-18", "2026-12-25", "2027-01-01").map { due(id, "$id@$it") })
        model.sheet("deadline/$id/$id@2026-12-18")
        ui.waitForIdle()
        tap("All dates")
        tap("Remove deadline")
        assertNull(due(id, "$id@2026-12-18"))
        model.undo(model.message!!.change!!)
        assertEquals("2026-12-18", due(id, "$id@2026-12-18"))
    }

    @Test fun aTaskThatDoesNotRepeatIsNotAsked() {
        val id = save(CreateTask("Essay", deadline = Deadline("2026-12-18")))
        model.sheet("deadline/$id")
        show("inbox")
        gone("Apply to")
        tap("Remove deadline")
        assertNull(task("Essay").deadline)
    }

    @Test fun rowsNameTheDeadlineAndSayWhenItIsSoon() {
        save(CreateTask("Far", deadline = Deadline("2026-12-18", "17:00")))
        save(CreateTask("Near", deadline = Deadline("2026-12-16")))
        save(CreateTask("Late", deadline = Deadline("2026-12-14")))
        show("inbox")
        seen("Due Fri 18 Dec 5 PM")
        seen("Due soon, tomorrow")
        seen("Due yesterday")
        // Near is ink with a word. Red is only for what is late.
        assertEquals(ink("Near"), ink("Due soon, tomorrow"))
        assertEquals(3, setOf(ink("Due Fri 18 Dec 5 PM"), ink("Due soon, tomorrow"), ink("Due yesterday")).size)
    }

    @Test fun widgetsSayWhichTimesAreDeadlines() {
        save(CreateTask("Hand in", deadline = Deadline(day, "17:00")))
        save(CreateTask("Lecture", block = block(day, "12:00")))
        val items = projectDay(model.state, store.androidPlan(day, day, null, null), ZoneOffset.UTC, false, Locale.US).tasks
        assertEquals(mapOf("Hand in" to "Due 5 PM", "Lecture" to "12 PM"), items.associate { it.title to it.label })
    }

    @Test fun lateWorkNamesTheDeadlineItMisses() {
        val id = save(CreateTask("Essay", deadline = Deadline("2026-12-18", "17:00"), block = block("2026-12-18", "16:30", 60)))
        show("task/$id")
        seen("Ends after the deadline, Fri 18 Dec 5 PM")
        model.sheet("deadline/$id")
        ui.waitForIdle()
        find(hasText("Ends after the deadline, Fri 18 Dec 5 PM") and hasAnyAncestor(hasTestTag("sheet-content")))
        tap("End of day instead")
        ui.onAllNodes(hasText(ENDS_LATE, substring = true) and hasAnyAncestor(hasTestTag("sheet-content"))).assertCountEquals(0)
    }

    /** Dragging and the menus end in these commands. */
    @Test fun noWayOfMovingWorkChangesTheDeadline() {
        val due = Deadline("2026-12-18", "17:00")
        val once = save(CreateTask("Once", deadline = due, block = block("2026-12-14", "09:00")))
        val series = save(CreateTask("Series", deadline = due, block = block("2026-12-18", "09:00"),
            repeatRule = RepeatRule("weekly", "2026-12-18", weekdays = listOf(6))))
        fun kept(what: String) {
            assertEquals(what, "2026-12-18" to "17:00", task("Once").deadline?.let { it.date to it.time })
            assertEquals(what, "2026-12-18", due(series, "$series@2026-12-18"))
        }
        val block = task("Once").blocks.single()
        model.sheet("schedule/$once/${block.id}/"); show("inbox")
        tap("Tomorrow"); tap("Save"); kept("sheet")
        model.sheet("postpone/$series/$series@2026-12-18"); ui.waitForIdle()
        seen("The deadline stays")
        tap("Tomorrow"); tap("Save"); kept("postpone")
        assertTrue(model.send(EditBlock(once, block.copy(date = "2026-12-14", epochMillis = null)))); kept("edited")
        assertTrue(model.catchUp(model.focus().missed.map { CatchUpItem(it.taskId, it.occurrenceId) }, LocalDate.parse("2026-12-17"))); kept("catch up")
        assertEquals("2026-12-17", task("Once").blocks.first { it.id == block.id }.date)
        assertTrue(model.send(ScheduleBlocks(listOf(once), block("2026-12-17", "08:00")))); kept("more work")
        assertTrue(model.send(DeleteBlock(once, block.id))); kept("removed")
    }

    @Test fun postponeSaysWhenItMovesTheDeadline() {
        val id = lab()
        model.sheet("postpone/$id/$id@2026-12-18"); show("inbox")
        seen("The deadline moves with it.")
        tap("Save")
        assertEquals("2026-12-19", due(id, "$id@2026-12-18"))
    }

    @Test fun theHistoryListsEveryChangeAfterTheFirstDate() {
        val id = save(CreateTask("Essay"))
        for (date in listOf("2026-12-18", "2026-12-20", null, "2026-12-22")) save(ScheduleTasks(listOf(id), date?.let { Deadline(it) }))
        show("task/$id")
        seen("Deadline changed from Fri 18 Dec to Sun 20 Dec")
        seen("Deadline removed, was Sun 20 Dec")
        seen("Deadline set to Tue 22 Dec")
        // Read later, "tomorrow" would name another day.
        save(ScheduleTasks(listOf(id), Deadline("2026-12-16", "17:00")))
        seen("Deadline changed from Tue 22 Dec to Wed 16 Dec 5 PM")
        ui.onAllNodesWithText("Deadline changed", substring = true).assertCountEquals(2)
    }

    @Test fun theHistorySaysWhichDatesOfARepeatChanged() {
        val id = lab()
        assertTrue(model.setDeadline(DeadlineChange(id, null, "$id@2026-12-18", "future"), "Deadline removed"))
        show("task/$id")
        seen("Deadline removed for this and future dates, was")
    }

    @Test fun aDateOnlyDeadlineStaysOnItsDayInAnotherZone() {
        // The clocks change in New York on 14 March 2027.
        val id = save(CreateTask("Taxes", deadline = Deadline("2027-03-14")))
        for (zone in listOf("America/New_York", "Pacific/Auckland", "Asia/Kolkata")) {
            place = kotlinx.datetime.TimeZone.of(zone)
            model.refresh()
            assertEquals(zone, "2027-03-14", due(id, null))
            assertEquals("Sun 14 Mar", model.due(task("Taxes").deadline!!))
            assertTrue(model.schedule(LocalDate.parse("2027-03-14")).days.single().events.any { it.taskId == id })
        }
    }

    @Test fun theFourDatesChangeAndClearOnTheirOwn() {
        val id = save(CreateTask("Assignment", deadline = Deadline("2026-12-18", "17:00"), block = block(day, "18:00", 90)))
        save(SaveAlert(id, Alert(zone = "UTC", epochMillis = java.time.Instant.parse("2026-12-16T09:00:00Z").toEpochMilli())))
        fun facts() = task("Assignment").let { t ->
            Triple(t.deadline?.date, t.blocks.map { it.date }, t.alerts.count { it.anchor == "none" })
        }
        assertEquals(Triple("2026-12-18", listOf(day), 1), facts())
        model.sheet("deadline/$id"); show("task/$id")
        tap("Tomorrow"); tap("Save")
        assertEquals(Triple("2026-12-16", listOf(day), 1), facts())
        model.sheet("schedule/$id/${task("Assignment").blocks.single().id}/"); ui.waitForIdle()
        tap("Tomorrow"); tap("Save")
        assertEquals(Triple("2026-12-16", listOf("2026-12-16"), 1), facts())
        model.sheet("deadline/$id"); ui.waitForIdle()
        tap("Remove deadline")
        assertEquals(Triple(null, listOf("2026-12-16"), 1), facts())
        model.sheet("schedule/$id/${task("Assignment").blocks.single().id}/"); ui.waitForIdle()
        tap("Remove work time")
        assertEquals(Triple(null, emptyList<String>(), 1), facts())
        save(DeleteAlert(id, task("Assignment").alerts.single { it.anchor == "none" }.id))
        assertEquals(Triple(null, emptyList<String>(), 0), facts())
    }
}
