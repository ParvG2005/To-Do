package com.parvg.daylight

import android.app.Application
import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import com.parvg.daylight.alerts.openAlert
import daylight.core.*
import daylight.store.*
import kotlinx.serialization.encodeToString
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*

/** Building, following and managing goals. Monday 7 Dec 2026 to Thursday 17 Dec 2026; weeks start on Monday. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w411dp-h1600dp-mdpi")
class GoalsScreenTest : ScreenTest("2026-12-07T09:00:00Z") {
    private fun goal(input: GoalInput) = store.saveGoal(codec.encodeToString(input)).id().also { planner.refresh() }
    private fun type(label: String, text: String) { find(hasSetTextAction() and hasText(label)).performTextReplacement(text); follow() }
    /** Picks [choice] from the menu of a row such as "List". */
    private fun pick(row: String, choice: String) { find(hasText(row) and hasText("All") and hasClickAction()).performClick(); follow(); tap(choice) }
    private fun sentence(text: String) = find(hasText(text), true)

    /** "Done when" of Release 2: a nickname alone, a restart, a reminder first, and 6 of 8 against 4. */
    @Test fun thePlacementWeek() {
        // Setting up takes a nickname and nothing else.
        ui.runOnUiThread { planner.receive(Intent(Intent.ACTION_MAIN)) }
        shell()
        find(hasSetTextAction()).performTextReplacement("Ash")
        tap("Continue")
        seen("Good morning, Ash")
        val list = save(CreateList("Placement"))
        val before = List(6) { save(CreateTask("Earlier $it", list, deadline = Deadline("2026-12-11"))) }
        for (i in 0..3) { at("2026-12-0${8 + i / 2}T11:00:00Z"); done(before[i]) }
        at("2026-12-10T16:00:00Z"); done(before[4])
        at("2026-12-11T09:00:00Z"); done(before[5])
        at("2026-12-14T08:00:00Z")
        // The goal is built on the screens.
        ui.runOnUiThread { planner.open("profile") }
        tap("Goals")
        press("New goal")
        type("Tasks", "8")
        pick("List", "Placement")
        sentence("Finish 8 Placement tasks each week")
        tap("Save goal")
        val tasks = List(8) { save(CreateTask("Placement $it", list, deadline = Deadline("2026-12-18"))) }
        for (i in 0..5) { at("2026-12-${14 + i / 2}T12:00:00Z"); done(tasks[i]) }
        at("2026-12-17T15:00:00Z")

        // After a restart a reminder opens its task, with no question in the way, and Back returns.
        restart()
        ui.runOnUiThread { planner.receive(openAlert(app, Delivery(tasks[6], tasks[6], "a", 0, "Placement 6"))) }
        ui.waitForIdle()
        find(hasText("Placement 6"))
        assertEquals(0, count("What should we call you?"))
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        seen("Good afternoon, Ash")

        ui.runOnUiThread { planner.open("goals") }
        seen("6 of 8 · 75%")
        seen("2 more than this time last week")
        assertEquals(4.0, goals().single().compared!!.value, 0.0)
        tap("Finish 8 Placement tasks each week", part = true)
        seen("Left to choose from")
        press("Plan time for Placement 6")
        fun minutes() = planner.schedule(java.time.LocalDate.parse("2026-12-14"), java.time.LocalDate.parse("2026-12-20")).minutes
        assertEquals(0, minutes())
        tap("Save")
        assertTrue(minutes() > 0)
        seen("6 of 8 · 75%")
        // Undo puts the planned time back and leaves the count alone.
        tap("Undo")
        assertEquals(0, minutes())
        seen("6 of 8 · 75%")
        // The task itself opens from here too.
        tap("Placement 7", part = true)
        assertEquals("task/${tasks[7]}", planner.route)
    }

    @Test fun everyMetricIsBuiltWithItsSentence() {
        save(CreateList("Placement"))
        save(CreateTask("Essay", tags = listOf("uni")))
        show("goals")
        fun build(metric: String, sentence: String, steps: () -> Unit) {
            press("New goal")
            tap(metric)
            steps()
            sentence(sentence)
            tap("Save goal")
            assertEquals("goals", pages.last())
            reach(hasText(sentence, substring = true), "goals")
            planner.notice = null
        }
        build("Finish tasks", "Finish at most 3 high-priority tasks tagged #uni each day") {
            tap("At most"); type("Tasks", "3"); pick("Tag", "#uni"); pick("Priority", "High"); tap("Each day")
        }
        build("Meet deadlines", "Meet 95% of Placement deadlines each month") { press("More, Percent met"); pick("List", "Placement"); tap("Each month") }
        build("Plan time", "Plan at least 6h 15m of work each week") { type("Hours", "6"); press("More, Minutes") }
        build("Avoid full days", "At most 1 overloaded day each week") { assertEquals(0, count("Each day")) }
        build("Finish tasks", "Finish 1 task from 7 Dec to 5 Jan") { type("Tasks", "1"); tap("Your dates") }
        assertEquals(listOf("finish day 3.0 true", "deadlines month 95.0 false", "planned week 375.0 false", "overload week 1.0 true", "finish custom 1.0 false"),
            goals().map { "${it.metric} ${it.period} ${it.target} ${it.atMost}" })
        assertEquals("2026-12-07" to "2027-01-05", goals().last().let { it.start to it.end })
    }

    @Test fun aTrackerKeepsItsOneGoal() {
        val water = save(SaveTracker(planner.state.tracking!!.starters.single { it.starterKind == "water" }))
        val walks = save(SaveTracker(Tracker(name = "Walks", fields = listOf(TrackField("walk", "Walk", "count")))))
        save(LogEntry(water, listOf(TrackValue("amount", "6"))))
        show("goals")
        press("New goal")
        tap("Use a tracker")
        tap("Water", part = true)
        seen("Water already has a goal, and this uses it")
        seen("a change here also changes the tracker")
        assertEquals("nothing to fill in", 0, count("Each week"))
        tap("Save goal")
        seen("6 of 8")
        press("New goal")
        tap("Use a tracker")
        find(hasText("Its goal is already here")).assertIsNotEnabled()
        tap("Walks", part = true)
        tap("Entries")
        type("Amount", "3")
        tap("Each week")
        sentence("Walks: at least 3 entries each week")
        tap("Save goal")
        assertEquals(3.0, planner.state.tracking!!.trackers.single { it.id == walks }.goal!!.target, 0.0)
        // A new target here is the tracker's own.
        press("Options for Water: at least 8 glasses each day")
        tap("Edit")
        type("Amount in glasses", "6")
        tap("Save goal")
        assertEquals(6.0, planner.state.tracking!!.trackers.single { it.id == water }.goal!!.target, 0.0)
        seen("Target met")
    }

    /** Whether a target is met and how it compares stand apart, in words. */
    @Test fun twoSeparateAnswers() {
        val id = goal(GoalInput(metric = "finish", target = 2.0, period = "week"))
        val most = goal(GoalInput(metric = "overload", target = 1.0, period = "week", atMost = true))
        goal(GoalInput(metric = "deadlines", target = 90.0, period = "week"))
        val tasks = List(5) { save(CreateTask("Task $it")) }
        at("2026-12-08T09:00:00Z"); done(tasks[0], tasks[1], tasks[2])
        at("2026-12-17T09:00:00Z"); done(tasks[3], tasks[4])
        show("goal/$id")
        seen("2 of 2 · 100%")
        seen("Target met")
        seen("1 fewer than this time last week")
        ui.runOnIdle { pages += "goals"; planner.refresh() }
        follow()
        seen("Within target")
        seen("No deadlines have passed yet this week")
        seen("No deadlines last week")
        assertEquals(true, goals().single { it.id == most }.result.onTarget)
    }

    @Test fun goalsPinPauseArchiveAndMove() {
        val ids = (1..4).map { goal(GoalInput(metric = "finish", target = it.toDouble(), period = "week")) }
        fun name(n: Int) = "Finish $n ${if (n == 1) "task" else "tasks"} each week"
        fun choose(n: Int, option: String) { press("Options for ${name(n)}"); tap(option) }
        fun order() = goals().filter { !it.archived }.map { it.target!!.toInt() }
        show("goals")
        for (n in 1..3) choose(n, "Pin to Profile")
        choose(4, "Pin to Profile")
        assertEquals("Up to three goals can be pinned. Unpin one first.", planner.error)
        tap("OK")
        choose(1, "Move down")
        assertEquals(listOf(2, 1, 3, 4), order())
        tap("Undo")
        assertEquals(listOf(1, 2, 3, 4), order())
        // The same by holding the grip and pulling it over two rows.
        val rows = (0..3).map { find(hasTestTag("grip-$it"), true).fetchSemanticsNode().boundsInRoot.center.y }
        find(hasTestTag("grip-0"), true).performTouchInput {
            down(center); advanceEventTime(700)
            repeat(10) { moveBy(Offset(0f, (rows[2] - rows[0]) / 10), 30) }
            up()
        }
        follow()
        assertEquals(listOf(2, 3, 1, 4), order())
        choose(2, "Pause")
        seen("Paused")
        choose(2, "Resume")
        gone("Paused")
        choose(3, "Archive")
        assertEquals(listOf(2, 1, 4), order())
        tap("Archived", part = true)
        tap("Unarchive")
        assertEquals(listOf(2, 3, 1, 4), order())
        // Profile shows what is pinned, and says so when nothing is there to show.
        ui.runOnIdle { pages += "profile" }
        follow()
        seen("2 pinned of 4")
        seen("Pinned goals")
        assertEquals(0, count(name(4)))
        assertEquals(4, ids.size)
    }

    @Test fun lockedGoalsLeaveTheScreenAtOnce() {
        unlock()
        val hidden = save(CreateList("Clinic", isPrivate = true))
        val id = goal(GoalInput(metric = "finish", target = 2.0, period = "week", listId = hidden))
        show("goals")
        seen("Finish 2 Clinic tasks each week")
        ui.runOnIdle { planner.lock() }
        follow()
        gone("Clinic")
        assertEquals("goals", pages.last())
        ui.runOnIdle { pages += "goal/$id" }
        follow()
        seen("This goal isn’t available")
    }
}
