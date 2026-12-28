package com.parvg.daylight

import android.app.Application
import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import com.parvg.daylight.surfaces.projectDay
import daylight.core.*
import daylight.store.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*
import java.time.*
import java.util.Locale

/** Numbers that Plan and the widget used to count their own way and now take from My progress. Weeks start on Monday. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w411dp-h1600dp-mdpi")
class OldNumbersTest : ScreenTest("2026-12-07T08:00:00Z") {
    private fun block(date: String, minutes: Int, time: String = "09:00") = WorkBlock(date = date, time = time, durationMin = minutes)
    private fun day(date: String) = hasContentDescription(date, substring = true) and hasClickAction()
    /** The number over [label] at the foot of the page. The filter above has the same name. */
    private fun total(label: String) = ui.onAllNodes(hasText(label), true).onLast().fetchSemanticsNode().parent!!.children
        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.joinToString(" ")

    /** Finishing a project with four steps finished one task, not five. */
    @Test fun aProjectWithItsStepsIsDoneOnce() {
        val essay = save(CreateTask("Essay", block = block("2026-12-07", 60)))
        repeat(4) { save(CreateTask("Step $it", parentId = essay)) }
        done(essay)
        show("plan")
        tap("Month")
        seen("December")
        ui.waitUntil(8000) { count("Commitments") > 0 }
        assertEquals("1 Done", total("Done"))
        find(day("Monday 7 December, 1 commitments, 0 deadlines, 1 done"))
        tap("Done")
        assertEquals(1, ui.onAllNodes(hasText("Essay"), true).fetchSemanticsNodes().size)
        assertEquals(0, count("Step 1"))
    }

    /** Work that was finished at 11:30 PM stays on that evening after a flight east. */
    @Test fun aTaskFinishedInAnotherZoneKeepsItsDay() {
        val essay = save(CreateTask("Essay"))
        at("2026-12-08T23:30:00Z")
        done(essay)
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Kolkata"))
        at("2026-12-10T10:00:00+05:30[Asia/Kolkata]")
        show("plan")
        tap("Month")
        find(day("Tuesday 8 December, 0 commitments, 0 deadlines, 1 done"))
        find(day("Wednesday 9 December, 0 commitments, 0 deadlines, 0 done"))
    }

    /** Monday was planned for 5 hours against 4. Archiving a list or changing the capacity later doesn't rewrite it. */
    @Test fun aPastDayKeepsItsWorkAndItsCapacity() {
        save(Settings(capacity = List(7) { 240 }))
        val college = save(CreateList("College"))
        save(CreateTask("Lab record", college, block = block("2026-12-07", 180)))
        save(CreateTask("Essay", block = block("2026-12-07", 120, "13:00")))
        save(CreateTask("Reading", block = block("2026-12-10", 60)))
        at("2026-12-09T09:00:00Z")
        save(EditList(college, archived = true))
        save(Settings(capacity = List(7) { 480 }))
        show("plan")
        find(hasContentDescription("5 hours planned against 4 hours capacity"), true)
        seen("Over by 1h")
        // From today on it is the capacity of now.
        find(hasContentDescription("1 hour planned against 8 hours capacity"), true)
        seen("6h planned")
    }

    /** The widget used to add what is overdue to today's total. Now it says what My progress says. */
    @Test fun theWidgetCountsTheSameDay() {
        val library = SampleLibrary(app)
        store = library.store
        now = library.now
        restart()
        val day = "2026-12-16"
        val p = store.progressAnswer(ProgressRequest("day", day)).view!!.current
        val plan = store.androidPlan(day, day, null, null)
        val widget = projectDay(planner.state, plan, ZoneOffset.UTC, false, Locale.US, p)
        val done = plan.days.single().events.filter { it.done }.distinctBy { it.occurrenceId ?: it.taskId }.size
        assertEquals("the old count", "3 of 8", "$done of ${done + widget.remaining}")
        // Two are overdue and were not planned for today, though they are still in the list below.
        assertEquals("3 of 6", "${widget.done} of ${widget.planned}")
        assertEquals("${p.done.size} of ${p.planned.size}", "${widget.done} of ${widget.planned}")
        assertEquals(5, widget.remaining)
    }
}
