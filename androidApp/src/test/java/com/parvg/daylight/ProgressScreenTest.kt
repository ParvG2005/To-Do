package com.parvg.daylight

import android.app.Application
import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import daylight.core.*
import daylight.store.*
import kotlinx.serialization.encodeToString
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*
import java.time.*

/** My progress over a library counted by hand. Weeks start on Monday 14 Dec 2026; now is Wednesday 16 Dec, 10:29. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w411dp-h1200dp-mdpi")
class ProgressScreenTest : ScreenTest("2026-12-16T10:29:00Z") {
    private lateinit var library: SampleLibrary
    private fun sample() {
        library = SampleLibrary(app)
        store = library.store
        now = library.now
        restart()
    }
    private fun shown(ask: ProgressRequest = ProgressRequest("week")) = store.progressAnswer(ask).view!!
    private val isRow = SemanticsMatcher("row") { SemanticsProperties.Text in it.config }
    private fun ready() = ui.waitUntil(8000) { ui.onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).fetchSemanticsNodes().isEmpty() }
    private fun number(label: String): List<String> {
        ready()
        reach(hasText(label), "progress")
        return ui.onAllNodes(hasText(label) and isRow).onFirst().fetchSemanticsNode().config[SemanticsProperties.Text].map { it.toString() }
    }
    /** A row that comes with the next answer. The last one stays on screen until then. */
    private fun coming(label: String): List<String> { ui.waitUntil(8000) { runCatching { number(label) }.isSuccess }; return number(label) }
    private fun open(label: String) { ready(); reach(hasText(label), "progress"); find(hasText(label) and hasClickAction()).performClick(); follow() }
    private fun picture(start: String): String {
        val what = hasContentDescription(start, substring = true) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Image)
        ready()
        reach(what, "progress")
        return find(what, true).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
    }
    private fun scroll() = ui.onNodeWithTag("progress").fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    /** Monday to Wednesday: 10 tasks and 3 runs were planned, 5 tasks and 3 runs are done. Two of three deadlines were met. */
    @Test fun theWeekSaysWhatTheSharedCalculationSays() {
        sample()
        show("progress")
        seen("14 – 20 Dec")
        seen("Compared with last week")
        val p = shown().current
        seen("8 of 13 done")
        seen("62% of what was planned so far")
        for ((label, ids) in listOf("Remaining" to p.remaining, "Conflicts" to p.conflicts, "Finished" to p.finished, "On time" to p.onTime, "Late" to p.late,
            "Postponed" to p.postponed, "Carried over" to p.carriedOver)) assertTrue("$label ${number(label)}", ids.size.toString() in number(label))
        assertEquals(1, p.conflicts.size)
        assertTrue("8" in number("Finished"))
        assertTrue("2" in number("On time") && number("On time").any { "67% of 3 deadlines" in it })
        assertTrue("1" in number("Late"))
        assertTrue(number("Overdue").contains("2"))
    }

    @Test fun everyNumberOpensItsTasksAndTheWayBackKeepsThePlace() {
        sample()
        show("progress")
        press("Previous week")
        seen("7 – 13 Dec")
        find(hasText("Filter") and hasClickAction()).performClick(); follow()
        find(hasText("List") and hasText("All") and hasClickAction()).performClick(); follow()
        tap("Placement")
        tap("Done")
        ready()
        ui.onNodeWithTag("progress").performScrollToIndex(4)
        val at = scroll()
        assertTrue(at > 0f)
        val ask = ProgressRequest("week", "2026-12-07", listId = library.lists["Placement"])
        assertEquals(listOf(library.tasks["Aptitude set 2"]), shown(ask).current.postponed)
        open("Postponed")
        seen("Aptitude set 2")
        seen("7 – 13 Dec · Placement")
        assertEquals("only what is behind the number", 0, count("Groceries"))
        tap("Aptitude set 2", part = true)
        assertEquals("task/${library.tasks["Aptitude set 2"]}", pages.last())
        back(); back()
        // The answer that was there is on screen at once, at the same place.
        assertEquals(at, scroll(), 1f)
        ui.onNodeWithTag("progress").performScrollToIndex(0)
        seen("7 – 13 Dec")
        find(hasText("Placement  ×"))
        tap("Placement  ×")
        gone("Placement  ×")
    }

    @Test fun aChangeShowsOnTheWayBack() {
        sample()
        show("progress")
        val before = shown().current
        open("Remaining")
        press("Plan time for Company research")
        tap("Save")
        ui.runOnIdle { planner.toggle(listOf(library.tasks.getValue("Company research")), true) }
        follow()
        gone("Company research")
        back()
        val after = shown().current
        assertEquals(before.finished.size + 1, after.finished.size)
        assertTrue((after.finished.size).toString() in number("Finished"))
    }

    /** Thursday has 8 hours against 6. Nothing moves until a way out is tapped. */
    @Test fun workMovesFromADayThatIsTooFull() {
        sample()
        show("progress")
        reach(hasText("Thu 17 Dec is over by 2h", substring = true), "progress")
        val room = shown().current.days.single { it.date == "2026-12-17" }.room!!
        assertEquals("2026-12-18", room.date)
        seen("Fri 18 Dec has 4h 45m free")
        val before = planner.state.tasks
        tap("Move work")
        seen("Over by 2h")
        seen("Friday becomes")
        assertEquals(before, planner.state.tasks)
        find(hasText("Friday becomes", substring = true) and hasClickAction()).performClick()
        follow()
        gone("Thu 17 Dec is over by")
        assertEquals(0, shown().current.days.single { it.date == "2026-12-17" }.over)
    }

    @Test fun eachChartIsOneSentence() {
        sample()
        show("progress")
        val bars = picture("Planned time each day")
        assertTrue(bars, "Thursday 17, 8 hours of 6 hours, over by 2 hours" in bars && "Sunday 20, 30 minutes of" in bars)
        val parts = ui.onAllNodes(hasText("T") and hasNoClickAction()).fetchSemanticsNodes()
        assertEquals("the letters under the bars are not read", 0, parts.size)
        val week = shown().current.days
        val done = picture("Planned and done each day")
        assertTrue(done, "Monday 14 ${week[0].done.size} of ${week[0].planned.size}" in done)
        ui.onNodeWithTag("progress").performScrollToIndex(0)
        tap("Month")
        val map = picture("Planned time on 31 days")
        assertTrue(map, "Most on Thursday 17 December, 8 hours. Over capacity on 17 December." in map)
        ui.onNodeWithTag("progress").performScrollToIndex(0)
        tap("Day")
        val line = picture("The day in order")
        assertTrue(line, "9 AM Graph problems, 1 hour, done" in line && "11:30 AM Seminar slides, 1 hour 30 minutes, overlaps" in line)
    }

    /** Someone who has just begun gets one sentence, not a column of zeros. The rows come with the first finished task. */
    @Test fun aNewLibraryIsNotAColumnOfZeros() {
        val essay = save(CreateTask("Essay"))
        show("progress")
        reach(hasText("Nothing finished or moved yet."), "progress")
        for (label in listOf("On time", "Late", "Postponed", "Carried over")) assertEquals(label, 0, count(label))
        ui.runOnIdle { planner.toggle(listOf(essay), true) }
        assertTrue("1" in coming("Finished"))
        assertTrue("0" in number("Postponed"))
        assertEquals(0, count("Nothing finished or moved yet."))
    }

    /** Nothing went well or badly on days that have not come. A deadline there that is already met still counts. */
    @Test fun aWeekToComeHasNotGoneAnywhere() {
        sample()
        show("progress")
        press("Next week")
        seen("21 – 27 Dec")
        reach(hasText("Planned time"), "progress")
        ui.onNodeWithTag("progress").performScrollToIndex(0)
        assertEquals(0, count("How it went") + count("So far") + count("Postponed") + count("Compared with"))
        val fee = save(CreateTask("Exam fee", deadline = Deadline("2026-12-22")))
        done(fee)
        assertTrue("1" in coming("On time"))
        assertEquals(0, count("How it went"))
    }

    /** With nothing there, one sentence stands where a chart would be. */
    @Test fun noChartWithoutData() {
        save(CreateTask("Essay"))
        show("progress")
        seen("Nothing was planned")
        reach(hasText("No time was planned"), "progress")
        reach(hasText("Nothing was planned on these days."), "progress")
        seen("Not enough data yet")
        for (chart in listOf("Planned time each", "Planned time on", "Planned and done each", "The day in order"))
            assertEquals(0, ui.onAllNodes(hasContentDescription(chart, substring = true), true).fetchSemanticsNodes().size)
        assertEquals(0, count("%"))
    }

    @Test fun periodsAndComparisons() {
        sample()
        show("progress")
        tap("Day")
        seen("Today, 16 Dec")
        tap("Compared with yesterday", part = true)
        tap("The same weekday a week earlier")
        seen("Compared with the same weekday a week earlier")
        press("Previous day")
        seen("Tue 15 Dec")
        press("Next day")
        tap("Month")
        seen("December 2026")
        seen("Compared with last month")
        tap("Custom")
        seen("Compared with the 31 days before")
        tap("Compared with", part = true)
        tap("Dates you choose")
        seen("Compared with 31 Oct – 30 Nov")
    }

    /** What was seen while unlocked is gone at the lock, with the filter that named it. */
    @Test fun nothingPrivateIsLeftAfterALock() {
        sample()
        unlock()
        val clinic = save(CreateList("Clinic", isPrivate = true))
        val visit = save(CreateTask("Visit", clinic, tags = listOf("health"), block = WorkBlock(date = "2026-12-18", time = "10:00", durationMin = 60)))
        show("progress/" + codec.encodeToString(ProgressRequest("week", listId = clinic, tag = "health")))
        find(hasText("Clinic  ×"))
        reach(hasText("Planned time by list"), "progress")
        ui.runOnIdle { planner.lock() }
        follow()
        gone("Clinic"); gone("health")
        assertEquals("progress", pages.last().substringBefore('/'))
        reach(hasText("1 private task"), "progress")
        // A page that only lists the filtered work closes.
        unlock()
        ui.runOnIdle { pages += tasksRoute("ahead", ProgressRequest("week", listId = clinic)); planner.route = pages.last() }
        follow()
        seen("Visit")
        ui.runOnIdle { planner.lock() }
        follow()
        assertEquals("today", pages.last())
        assertTrue(visit.isNotEmpty())
    }

    @Test fun planOpensItWithItsDatesAndFilters() {
        sample()
        show("plan")
        press("Next Week")
        press("Planning options")
        tap("Filter by list or tag")
        tap("Placement"); tap("Apply")
        press("Planning options")
        tap("My progress")
        seen("21 – 27 Dec")
        find(hasText("Placement  ×"))
        press("Previous week")
        open("Remaining")
        press("Plan time for Aptitude set 3")
        ui.runOnIdle { planner.dismiss() }
        follow()
        back(); back()
        seen("Week 52")
        find(hasText("Placement  ×"))
    }

    @Test fun profileHasTheWayIn() {
        sample()
        show("profile")
        val p = shown(ProgressRequest()).current
        seen("${p.done.size} of ${p.planned.size} done today")
        tap("My progress", part = true)
        seen("14 – 20 Dec")
        reach(hasText("Finish 8 Placement tasks each week"), "progress")
        tap("Finish 8 Placement tasks each week", part = true)
        assertEquals("goal/${library.goals[0]}", pages.last())
    }

    /** One date of a repeating task is done or not by itself, and has no button that would plan all of them. */
    @Test fun aDateOfARepeatingTaskStandsForItself() {
        sample()
        show("progress")
        open("Remaining")
        find(hasText("Thu 17 Dec"))
        assertEquals(0, ui.onAllNodes(hasContentDescription("Plan time for Morning run")).fetchSemanticsNodes().size)
        back()
        open("Finished")
        val run = hasText("Morning run") and hasText("Mon 14 Dec") and hasClickAction()
        find(run and hasContentDescription("Done"))
    }

    /** Work given to a day that has begun is not in the percentage, but it is not nothing either. */
    @Test fun workAddedOnTheDayIsNotCalledNothing() {
        save(CreateTask("Call mum", block = WorkBlock(date = "2026-12-16", time = "18:00", durationMin = 20)))
        show("profile")
        seen("1 added today")
        tap("My progress", part = true)
        seen("Nothing was planned beforehand")
        assertTrue("1" in number("Added on the day"))
    }
}
