package com.parvg.daylight

import android.app.Application
import android.app.NotificationManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import com.parvg.daylight.surfaces.*
import daylight.core.*
import daylight.store.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.*

/** The Focus timer through the screens. Now is Wednesday 16 Dec 2026, 10:29. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w411dp-h914dp-mdpi")
class FocusScreenTest : ScreenTest("2026-12-16T10:29:00Z") {
    private fun session(): FocusView? = store.focusSession().reply()["session"]?.takeIf { it !is JsonNull }?.let { codec.decodeFromJsonElement(it) }
    private fun week() = store.progressAnswer(ProgressRequest("week")).view!!.current
    private fun time(text: String) = find(hasTestTag("focus-time") and hasText(text), true)
    private fun begin(id: String, minutes: Int? = 25) {
        store.startFocus(codec.encodeToString(FocusRequest(id, minutes = minutes))).reply()
        planner.refresh()
    }
    private fun task(title: String, minutes: Int? = null, list: String? = null, parent: String? = null) =
        save(CreateTask(title, list, parent)).also { if (minutes != null) { store.setEstimate(it, minutes).reply(); planner.refresh() } }

    @Test fun aPrerequisiteIsWorkedOnAndItsTaskOpensNext() {
        val plan = task("Placement plan")
        val formulas = task("Revise the formulas", 15, parent = plan)
        val practice = task("Practice set A", 30, parent = plan)
        save(AddDependency(formulas, practice))
        show("task/$formulas")
        tap("Start focus")
        // The length comes from the estimate.
        find(hasSetTextAction() and hasText("15"))
        tap("Start timer")
        assertEquals("focus", pages.last())
        seen("Revise the formulas"); seen("Placement plan"); time("15:00"); seen("of 15m · ends 10:44 AM")
        at("2026-12-16T10:34:00Z"); time("10:00")
        tap("Pause")
        at("2026-12-16T11:34:00Z"); time("10:00"); seen("Paused")
        // Closed by the system, and opened again.
        restart(); ui.runOnIdle { planner.route = "focus" }; ui.waitForIdle()
        time("10:00"); seen("Paused")
        tap("Resume")
        at("2026-12-16T11:38:00Z"); time("6:00")
        tap("Finish")
        assertEquals("task/$formulas", pages.last())
        seen("Focused for 9m")
        assertNull(session())
        assertFalse("Finishing never completes the task", planner.item(formulas)!!.done)
        press("Complete task")
        seen("“Practice set A” is ready")
        tap("Open")
        assertEquals("task/$practice", pages.last())
        assertTrue(planner.item(formulas)!!.done)
        assertEquals(9, week().focusMinutes)
        assertEquals(listOf(formulas), week().focused)
        // My progress has it as a number of its own, and it leads to the task.
        ui.runOnIdle { planner.open("progress") }; follow()
        reach(hasText("Focus time"), "progress")
        find(hasText("Focus time") and hasText("9m") and hasClickAction()).performClick(); follow()
        seen("Measured on"); seen("Revise the formulas")
        assertEquals(1, count("Revise the formulas"))
    }

    @Test fun aStopwatchCountsUpAndItsTimeCanBeTakenBack() {
        val read = task("Read the case study")
        show("task/$read")
        tap("Start focus")
        tap("Stopwatch")
        assertNull(session()!!.length)
        time("0:00")
        at("2026-12-16T11:31:05Z"); time("1:02:05")
        assertEquals("A stopwatch has no end to move", 0, count("Add 5 min"))
        tap("Finish")
        seen("Focused for 1h 2m")
        assertEquals(62, week().focusMinutes)
        tap("Undo")
        seen("Undone")
        assertEquals(0, week().focusMinutes)
        assertNull(session())
    }

    @Test fun timeIsAddedBeforeAndAfterTheEnd() {
        val read = task("Read the case study")
        begin(read, 20)
        show("today"); ui.runOnIdle { planner.open("focus") }; follow()
        tap("Add 5 min"); time("25:00")
        at("2026-12-16T11:10:00Z")
        seen("Time is up"); seen("25m measured")
        assertEquals("over", session()!!.state)
        assertEquals(0, count("Pause"))
        tap("Add time")
        tap("10m")
        time("10:00"); assertEquals("running", session()!!.state)
        at("2026-12-16T11:30:00Z")
        seen("Time is up")
        tap("Finish")
        seen("Focused for 35m")
        assertFalse(planner.item(read)!!.done)
    }

    @Test fun nothingMeasuredIsSaidSo() {
        begin(task("Read the case study"))
        show("today"); ui.runOnIdle { planner.open("focus") }; follow()
        tap("Finish")
        seen("Nothing was measured")
        assertEquals(0, count("Undo"))
    }

    @Test fun aSecondSessionAsksFirst() {
        val first = task("Read the case study"); val second = task("Fix the resume")
        begin(first)
        at("2026-12-16T10:39:00Z")
        show("task/$second")
        tap("Start focus"); tap("Start timer")
        seen("End the other session?"); seen("You’re still focusing on “Read the case study”.")
        tap("Cancel")
        assertEquals(first, session()!!.taskId)
        assertEquals("task/$second", pages.last())
        tap("Start focus"); tap("Start timer"); tap("End it and start")
        assertEquals(second, session()!!.taskId)
        assertEquals("focus", pages.last())
        assertEquals("The time of the first one is kept", 10, week().focusMinutes)
        // The page of the task that runs leads back to its session, without a new one.
        back()
        val running = session()!!.id
        tap("Focus is running")
        assertEquals("focus", pages.last()); assertEquals(running, session()!!.id)
    }

    @Test fun stepsAreTickedWhileTheTimeStaysInPlace() {
        val plan = task("Placement plan")
        val steps = (1..14).map { task("Step $it", parent = plan) }
        task("Inner", parent = steps[0])
        begin(plan)
        show("today"); ui.runOnIdle { planner.open("focus") }; follow()
        seen("0 of 14"); seen("Inner")
        press("Complete Inner")
        assertTrue(planner.state.tasks.single { it.title == "Inner" }.done)
        fun place(what: SemanticsMatcher) = find(what, true).fetchSemanticsNode().boundsInRoot
        val before = place(hasTestTag("focus-time")); val button = place(hasText("Pause"))
        find(hasTestTag("focus-steps")).performScrollToNode(hasText("Step 14"))
        ui.waitForIdle()
        find(hasText("Step 14")).assertIsDisplayed()
        assertEquals(before, place(hasTestTag("focus-time"))); assertEquals(button, place(hasText("Pause")))
        press("Complete Step 14")
        assertTrue(planner.item(steps[13])!!.done)
        assertEquals("running", session()!!.state)
    }

    @Test fun aDateOfARepeatAndABlockStartFromToday() {
        val run = save(CreateTask("Morning run", repeatRule = RepeatRule("daily", startDate = "2026-12-16")))
        val work = save(CreateTask("Aptitude set", block = WorkBlock(date = "2026-12-16", time = "11:00", durationMin = 40)))
        show("today")
        fun start(title: String) {
            val row = hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick)
            find(hasScrollToNodeAction()).performScrollToNode(hasAnyDescendant(row) or row)
            find(row).performSemanticsAction(SemanticsActions.OnLongClick); ui.waitForIdle()
            tap("Start focus")
        }
        start("Aptitude set")
        // As long as the work was planned to take.
        find(hasSetTextAction() and hasText("40")); tap("Start timer")
        assertEquals(planner.item(work)!!.blocks.single().id, session()!!.blockId)
        assertEquals(40 * 60_000L, session()!!.length)
        tap("Finish"); assertEquals("today", pages.last())
        start("Morning run"); tap("Stopwatch")
        assertEquals("$run@2026-12-16", session()!!.occurrenceId)
        // Its date is finished meanwhile, from somewhere else.
        save(CompleteTasks(listOf(run), true, occurrenceId = session()!!.occurrenceId))
        seen("This is done. Finish to keep the time.")
    }

    @Test fun aStepOfAProjectStartsFromItsMenu() {
        val plan = task("Placement plan"); val step = task("Step one", 45, parent = plan)
        show("project/$plan")
        find(hasText("Step one") and hasClickAction()).performTouchInput { longClick() }; ui.waitForIdle()
        find(hasText("Start focus") and hasClickAction()).performScrollTo().performClick(); follow()
        find(hasSetTextAction() and hasText("45")); tap("Start timer")
        assertEquals(step, session()!!.taskId)
        save(CompleteTasks(listOf(step), true)); back()
        find(hasText("Step one") and hasClickAction()).performTouchInput { longClick() }; ui.waitForIdle()
        assertEquals("Finished work has no timer to start", 0, count("Start focus"))
    }

    @Test fun mainScreensKeepAThinWayBack() {
        begin(task("Read the case study"))
        shell()
        val bar = find(hasTestTag("focus-bar")).fetchSemanticsNode().boundsInRoot
        seen("Read the case study"); seen("25:00")
        val capture = find(hasText("Capture…"), true).fetchSemanticsNode().boundsInRoot
        assertTrue("It stands above the capture bar: $bar, $capture", bar.bottom <= capture.top)
        assertTrue("It is thin: $bar", bar.height <= 60)
        find(hasTestTag("tab-lists")).performClick(); ui.waitForIdle()
        find(hasTestTag("focus-bar"))
        find(hasContentDescription("Pause") and hasClickAction()).performClick(); ui.waitForIdle()
        assertEquals("paused", session()!!.state)
        find(hasTestTag("focus-bar")).performClick(); ui.waitForIdle()
        find(hasText("Resume") and hasClickAction())
        assertEquals(0, ui.onAllNodesWithTag("focus-bar").fetchSemanticsNodes().size)
        tap("Finish"); ui.waitForIdle()
        assertEquals(0, ui.onAllNodesWithTag("focus-bar").fetchSemanticsNodes().size)
    }

    @Test fun nothingPrivateIsLeftAfterALock() {
        unlock(); val hidden = save(CreateList("Health", isPrivate = true))
        val visit = task("See the doctor", list = hidden); task("Take the reports", parent = visit)
        begin(visit)
        show("today"); ui.runOnIdle { planner.open("focus") }; follow()
        seen("See the doctor"); seen("Take the reports")
        ui.runOnIdle { planner.lock() }; follow()
        assertEquals("focus", pages.last())
        gone("See the doctor"); gone("Take the reports"); gone("Health"); seen("Private task")
        at("2026-12-16T10:34:00Z"); time("20:00")
        tap("Pause"); assertEquals("paused", session()!!.state)
        tap("Finish"); seen("Focused for 5m"); assertEquals(0, count("doctor"))
        assertNull(session())
    }

    @Test fun aDeletedTaskTakesItsSessionAlong() {
        val read = task("Read the case study")
        begin(read)
        show("today"); ui.runOnIdle { planner.open("focus") }; follow()
        save(DeleteTasks(listOf(read))); follow()
        assertEquals("today", pages.last())
        save(Undo)
        assertEquals("paused", planner.session!!.state)
    }

    @Test fun withoutNotificationsThePageSaysWhatIsMissing() {
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        begin(task("Read the case study"))
        show("focus")
        seen("Notifications are off, so nothing tells you when the time is up while Daylight is closed.")
        find(hasText("Turn on") and hasClickAction())
    }

    @Test fun theTimeIsReadInWords() {
        begin(task("Read the case study"))
        show("focus")
        at("2026-12-16T10:35:18Z")
        time("18:42")
        find(hasTestTag("focus-time") and hasContentDescription("6 minutes done, 18 left"), true)
    }

    @Test fun focusTimeIsNeverPlannedTime() {
        val work = save(CreateTask("Aptitude set", block = WorkBlock(date = "2026-12-16", time = "09:00", durationMin = 40)))
        begin(work, null); at("2026-12-16T10:54:00Z")
        store.finishFocus(session()!!.id).reply(); planner.refresh()
        show("progress")
        reach(hasText("40m planned", substring = true), "progress")
        reach(hasText("Focus time"), "progress")
        find(hasText("Focus time") and hasText("25m"))
        assertEquals(40, week().minutes)
    }
}
