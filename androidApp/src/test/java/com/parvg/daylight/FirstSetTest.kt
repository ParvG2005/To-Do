package com.parvg.daylight

import android.app.Application
import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.parvg.daylight.surfaces.*
import com.parvg.daylight.track.quickLogged
import daylight.core.*
import daylight.store.openTestStore
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.TimeZone
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Safe undo, Now & Next, catch up, the two dates and the tracker template groups. Tuesday 15 Dec 2026, 10:05 UTC. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w411dp-h914dp-mdpi")
class FirstSetTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val now = ZonedDateTime.parse("2026-12-15T10:05:00Z")
    private val day = "2026-12-15"
    private val zone = TimeZone.getDefault()
    private lateinit var model: Planner

    @Before fun open() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val app = RuntimeEnvironment.getApplication() as Application
        model = Planner(app, openTestStore(app, Environment(
            now = { kotlinx.datetime.Instant.fromEpochMilliseconds(now.toInstant().toEpochMilli()) },
            zone = { kotlinx.datetime.TimeZone.UTC }, systemFirstWeekday = { 2 })))
        model.secure = true
        model.clock = { now }
        model.now = now
        model.selectedDate = now.toLocalDate()
    }
    @After fun restore() = TimeZone.setDefault(zone)

    private fun unlock() { model.store.setUnlocked(true); model.refresh() }
    private fun save(command: Command): String {
        val reply = model.store.command(command)
        assertTrue(reply.toString(), reply.succeeded)
        model.refresh()
        return reply.resultId.orEmpty()
    }
    private fun task(title: String) = model.state.tasks.single { it.title == title && it.deletedAt == null }
    private fun block(date: String, time: String?, minutes: Int = 30) = WorkBlock(date = date, time = time, durationMin = minutes)
    private fun show(page: String) {
        model.route = page
        ui.setContent {
            DaylightTheme("light") {
                Box(Modifier.fillMaxSize()) { Route(model, page) }
                model.message?.let { MessageBar(model, it) }
                Dialogs(model)
            }
        }
        ui.waitForIdle()
    }
    private fun find(what: SemanticsMatcher, unmerged: Boolean = false): SemanticsNodeInteraction {
        ui.waitUntil(5000L) { ui.onAllNodes(what, unmerged).fetchSemanticsNodes().isNotEmpty() }
        return ui.onAllNodes(what, unmerged).onFirst()
    }
    private fun tap(text: String) { find(hasText(text) and hasClickAction()).performClick(); ui.waitForIdle() }
    private fun press(description: String) { find(hasContentDescription(description)).performClick(); ui.waitForIdle() }
    private fun seen(text: String) = find(hasText(text, substring = true))
    private fun gone(text: String) = ui.onAllNodesWithText(text, substring = true).assertCountEquals(0)
    private fun type(title: String) {
        ui.onNodeWithTag("capture-title").performTextInput(title)
        ui.waitForIdle()
    }
    private fun capture(title: String) { model.sheet("capture"); show("today"); type(title) }

    // ---- 1. Undo

    @Test fun undoReversesTheChangeInTheMessageAndNothingLater() {
        assertTrue(model.send(CreateTask("First"), "Task added"))
        val first = model.message!!
        assertNotNull(first.change)
        assertTrue(model.send(CreateTask("Second"), "Task added"))
        assertNotEquals(first.change, model.message!!.change)
        // The old message can no longer be undone safely: say so and leave everything as it is.
        model.undo(first.change!!)
        assertEquals("Something changed after that. Use Undo in the menu.", model.notice)
        assertNull(model.message!!.change)
        assertEquals(2, model.state.tasks.count { it.deletedAt == null })
    }

    @Test fun theMessageOffersUndoOnlyWhenSomethingWasSaved() {
        assertTrue(model.send(CreateTask("Essay"), "Task added"))
        show("inbox")
        tap("Undo")
        assertTrue(model.state.tasks.isEmpty())
        seen("Undone")
        ui.onAllNodes(hasText("Undo") and hasClickAction()).assertCountEquals(0)
        ui.runOnIdle { model.toast("Copied") }
        seen("Copied")
        ui.onAllNodes(hasText("Undo") and hasClickAction()).assertCountEquals(0)
    }

    @Test fun theMessageIsAnnouncedAndStaysLongEnough() {
        model.toast("Task added", 1)
        show("inbox")
        ui.onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)).assertExists()
        assertEquals(8000L, noticeMillis(model.app))
        val manager = shadowOf(model.app.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager)
        manager.setTouchExplorationEnabled(true)
        assertTrue(noticeMillis(model.app) >= 30000L)
    }

    @Test fun aWarningAfterDraggingKeepsTheUndoOfThatDrag() {
        model.send(CreateTask("Essay"), "Task added")
        val change = model.message!!.change
        model.toast("Scheduled before a prerequisite finishes", model.message?.change)
        assertEquals(change, model.message!!.change)
    }

    @Test fun deletingSeveralTasksAsksWithTheCount() {
        val ids = (1..12).map { save(CreateTask("Task $it")) }
        model.selection = ids.toSet()
        ui.setContent { DaylightTheme("light") { Column { BulkBar(model); Dialogs(model) } } }
        ui.onNodeWithText("Delete").performScrollTo().performClick()
        seen("Delete 12 tasks?")
        ui.onAllNodesWithText("Delete").onLast().performClick()
        ui.waitForIdle()
        assertEquals("12 tasks deleted", model.notice)
        assertTrue(model.selection.isEmpty())
        model.undo(model.message!!.change!!)
        assertEquals(12, model.state.tasks.count { it.deletedAt == null })
        model.selection = setOf(ids[0])
        ui.waitForIdle()
        ui.onNodeWithText("Delete").performScrollTo().performClick()
        seen("Delete 1 task?")
        ui.onAllNodesWithText("Delete").onLast().performClick()
        assertEquals("Task deleted", model.notice)
    }

    @Test fun selectAllInListsPicksOnlyTheRowsShown() {
        val open = save(CreateList("College"))
        val closed = save(CreateList("Home"))
        val essay = save(CreateTask("Essay", listId = open, steps = listOf("Outline", "Draft")))
        save(CreateTask("Dishes", listId = closed))
        show("lists")
        press("Show tasks in College")
        ui.runOnIdle { model.selection = setOf(essay) }
        tap("Select all")
        assertEquals(setOf("Essay", "Outline", "Draft"), model.state.tasks.filter { it.id in model.selection }.map { it.title }.toSet())
        press("Hide steps")
        tap("Select all")
        assertEquals(setOf(essay), model.selection)
        press("Hide tasks in College")
        find(hasText("Select all")).assertIsNotEnabled()
    }

    // ---- 2. Now & Next

    @Test fun nowAndNextNameTheTimeLeftAndTheTimeUntil() {
        save(CreateTask("Lab report", block = block(day, "10:00")))
        save(CreateTask("Call Priya", block = block(day, "12:05")))
        show("today")
        seen("Now · until 10:30 AM · 25m left")
        seen("Next · 12:05 PM · in 2h")
        ui.onNode(hasContentDescription("Complete Lab report") and hasAnyAncestor(hasTestTag("now-next"))).performClick()
        ui.waitForIdle()
        assertTrue(task("Lab report").done)
        ui.waitUntil(5000L) { ui.onAllNodesWithText("Now ·", substring = true).fetchSemanticsNodes().isEmpty() }
        ui.onNode(hasText("Call Priya") and hasAnyAncestor(hasTestTag("now-next"))).performClick()
        assertEquals("task/" + task("Call Priya").id, model.destinations.tryReceive().getOrNull())
    }

    @Test fun nextSaysDueForADeadlineAndTomorrowAcrossMidnight() {
        val report = save(CreateTask("Report", deadline = Deadline(day, "18:00")))
        save(CreateTask("Gym", block = block("2026-12-16", "07:00")))
        show("today")
        seen("Next · Due 6 PM")
        ui.runOnIdle { model.send(CompleteTasks(listOf(report), true)) }
        seen("Next · Tomorrow 7 AM")
    }

    @Test fun noCardWithoutAnythingNowOrNext() {
        save(CreateTask("Someday"))
        show("today")
        seen("Unscheduled")
        ui.onNodeWithTag("now-next").assertDoesNotExist()
    }

    @Test fun lockedPrivateWorkHasNoNameAndUnlocks() {
        unlock()
        val secret = save(CreateList("Secret", isPrivate = true))
        save(CreateTask("Therapy", listId = secret, block = block(day, "10:00")))
        model.lock()
        var asked = 0
        model.authenticate = { asked++ }
        show("today")
        seen("Now · until")
        gone("Therapy")
        ui.onNode(hasText("Private") and hasAnyAncestor(hasTestTag("now-next"))).performClick()
        assertEquals(1, asked)
    }

    @Test fun waitingWorkKeepsTheLinkMark() {
        save(CreateTask("Buy flour"))
        save(CreateTask("Bake", prerequisites = listOf("Buy flour"), block = block(day, "12:00")))
        show("today")
        find(hasContentDescription("Waiting on another task") and hasAnyAncestor(hasTestTag("now-next")), true).assertExists()
    }

    @Test fun jumpToNowReachesTheLineAndTheCardFitsAboveAPileOfOverdueWork() {
        for (i in 1..30) save(CreateTask("Late $i", deadline = Deadline("2026-12-10")))
        save(CreateTask("Lab report", block = block(day, "10:00")))
        show("today")
        seen("Lab report").assertIsDisplayed()
        seen("Overdue").assertIsDisplayed()
        gone("Late 1")
        find(hasText("Overdue", substring = true)).performClick()
        seen("Late 1")
        ui.onNodeWithTag("now").assertDoesNotExist()
        tap("Jump to now")
        ui.onNodeWithTag("now").assertIsDisplayed()
    }

    @Test fun tabsKeepTheirPlaceAndBackStillGoesHome() {
        for (i in 1..40) save(CreateTask("Late $i", deadline = Deadline("2026-12-10")))
        model.app.getSharedPreferences("today", 0).edit().putBoolean("overdueExpanded", true).commit()
        for (i in 1..40) save(CreateList("List $i"))
        ui.setContent { DaylightTheme("light") { AppShell(model) } }
        seen("Late 1")
        ui.onNodeWithTag("day-agenda").performScrollToNode(hasText("Late 30"))
        ui.onNodeWithTag("tab-lists").performClick()
        seen("List 1")
        assertEquals("lists", model.route)
        ui.runOnIdle { model.open("search") }
        ui.waitForIdle()
        assertEquals("search", model.route)
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
        assertEquals("lists", model.route)
        ui.onNodeWithTag("tab-today").performClick()
        seen("Late 30").assertIsDisplayed()
        ui.onNodeWithTag("tab-lists").performClick()
        ui.waitForIdle()
        // A screen opened from a tab is not brought back with it, and Back from any tab reaches Today.
        assertEquals("lists", model.route)
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
        assertEquals("today", model.route)
        seen("Late 30").assertIsDisplayed()
    }

    @Test fun aLeftSwipeSkipsARepeatOnTheTimelineAndAmongOverdue() {
        save(CreateTask("Yoga", block = block(day, "10:00"), repeatRule = RepeatRule("daily", day)))
        save(CreateTask("Laundry", deadline = Deadline("2026-12-14"), repeatRule = RepeatRule("weekly", "2026-12-14")))
        save(CreateTask("Essay", block = block(day, "11:00")))
        show("today")
        val card = hasText("Yoga") and hasAnyAncestor(hasTestTag("day-agenda")) and hasAnyAncestor(hasTestTag("now-next")).not()
        // A right swipe, a short one and a scroll that starts on the row all leave it alone.
        find(card).performTouchInput { swipeRight() }
        find(card).performTouchInput { swipe(center, center - androidx.compose.ui.geometry.Offset(40f, 0f)) }
        find(card).performTouchInput { swipe(center, center - androidx.compose.ui.geometry.Offset(0f, 60f)) }
        find(hasText("Essay") and hasClickAction() and hasAnyAncestor(hasTestTag("now-next")).not()).performTouchInput { swipeLeft() }
        ui.waitForIdle()
        assertNull(model.notice)
        assertEquals("today", model.route)
        find(card).performTouchInput { swipeLeft() }
        ui.waitForIdle()
        assertEquals("Occurrence skipped", model.notice)
        assertEquals("today", model.route)
        tap("Undo")
        assertEquals("Undone", model.notice)
        find(hasText("Laundry") and hasClickAction()).performTouchInput { swipeLeft() }
        ui.waitForIdle()
        assertEquals("Occurrence skipped", model.notice)
        ui.waitUntil(5000L) { ui.onAllNodesWithText("Laundry").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun aSwipeSaysSkipBeforeItSkips() {
        save(CreateTask("Yoga", block = block(day, "10:00"), repeatRule = RepeatRule("daily", day)))
        show("today")
        val card = hasText("Yoga") and hasAnyAncestor(hasTestTag("day-agenda")) and hasAnyAncestor(hasTestTag("now-next")).not()
        find(card).performTouchInput { down(center); moveBy(androidx.compose.ui.geometry.Offset(-40f, 0f)); moveBy(androidx.compose.ui.geometry.Offset(-40f, 0f)) }
        ui.onNodeWithText("Skip").assertIsDisplayed()
        // Letting go too early puts the row back.
        find(card).performTouchInput { up() }
        ui.onNodeWithText("Skip").assertDoesNotExist()
        assertNull(model.notice)
        // So does a drag that something else interrupts.
        find(card).performTouchInput { down(center); moveBy(androidx.compose.ui.geometry.Offset(-80f, 0f)); moveBy(androidx.compose.ui.geometry.Offset(-200f, 0f)); cancel() }
        ui.onNodeWithText("Skip").assertDoesNotExist()
        assertNull(model.notice)
    }

    // ---- 3. Catch up

    @Test fun missedWorkHasItsOwnGroupAndOneButton() {
        save(CreateTask("Read paper", block = block("2026-12-14", "09:00")))
        show("today")
        seen("Missed work")
        seen("planned yesterday 9 AM")
        ui.onAllNodesWithText("Catch up").assertCountEquals(1)
        save(CreateTask("Pay rent", deadline = Deadline("2026-12-14")))
        seen("Overdue")
        ui.onAllNodesWithText("Catch up").assertCountEquals(1)
        tap("Catch up")
        assertEquals("catchUp", model.modal)
    }

    /** Thousands of tasks without a day would hold up the whole page if every one was drawn at once. */
    @Test fun aLongUnscheduledListInPlanComesInParts() {
        repeat(130) { save(CreateTask("Loose %03d".format(it))) }
        model.route = "plan"
        ui.setContent { DaylightTheme("light") { PlanScreen(model, 1) } }
        val more = hasText("Show 60 more") and hasClickAction()
        val page = hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        ui.waitUntil(5_000) { ui.onAllNodes(page).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(page).performScrollToNode(more)
        val drawn = hasText("Loose ", substring = true)
        ui.onAllNodes(drawn, useUnmergedTree = true).assertCountEquals(60)
        ui.onNode(more).performClick()
        ui.onAllNodes(drawn, useUnmergedTree = true).assertCountEquals(120)
        ui.onNode(hasText("Show 10 more") and hasClickAction()).performScrollTo().performClick()
        ui.onAllNodes(drawn, useUnmergedTree = true).assertCountEquals(130)
        ui.onAllNodes(hasText("Show ", substring = true) and hasClickAction()).assertCountEquals(0)
    }

    @Test fun aLongListOfStepsOnATaskComesInParts() {
        val exam = save(CreateTask("Exam season"))
        repeat(70) { save(CreateTask("Chapter %03d".format(it), parentId = exam)) }
        show("task/$exam")
        val more = hasText("Show 10 more") and hasClickAction()
        val drawn = hasText("Chapter ", substring = true)
        ui.waitUntil(5_000) { ui.onAllNodes(drawn, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodes(drawn, useUnmergedTree = true).assertCountEquals(60)
        ui.onNode(more).performScrollTo().performClick()
        ui.onAllNodes(drawn, useUnmergedTree = true).assertCountEquals(70)
        ui.onAllNodes(hasText("Show ", substring = true) and hasClickAction()).assertCountEquals(0)
    }

    @Test fun aMissedTaskIsNotAlsoUnscheduledOnToday() {
        val missed = save(CreateTask("Read paper", block = block("2026-12-14", "09:00")))
        val loose = save(CreateTask("Buy milk"))
        show("today")
        seen("planned yesterday 9 AM")
        ui.onNodeWithTag("day-agenda").performScrollToNode(hasText("Unscheduled", substring = true))
        seen("Unscheduled · 1")
        // Only Today leaves it out: the shared plan, which the Plan tab shows, still counts both.
        assertEquals(setOf(missed, loose), model.schedule(now.toLocalDate()).unscheduled.toSet())
    }

    @Test fun catchUpMovesTheTickedWorkInOneChange() {
        save(CreateTask("Pay rent", deadline = Deadline("2026-12-14")))
        save(CreateTask("Read paper", block = block("2026-12-14", "09:00")))
        save(CreateTask("Skip me", block = block("2026-12-13", "09:00")))
        save(CreateTask("Water plants", deadline = Deadline("2026-12-10"), repeatRule = RepeatRule("daily", "2026-12-10")))
        model.sheet("catchUp")
        show("today")
        seen("Work moves to the new date. A deadline changes only if it has passed.")
        seen("4 selected")
        seen("Latest of 5 missed")
        ui.onNode(hasText("Skip me") and isToggleable()).assertIsOn().performClick()
        seen("3 selected")
        tap("Tomorrow")
        assertNull(model.error)
        assertNull(model.modal)
        assertEquals("3 moved · older misses remain", model.notice)
        assertEquals("2026-12-16", task("Pay rent").deadline?.date)
        assertEquals("2026-12-16", task("Read paper").blocks.single().date)
        assertEquals("2026-12-13", task("Skip me").blocks.single().date)
        model.undo(model.message!!.change!!)
        assertEquals("2026-12-14", task("Pay rent").deadline?.date)
        assertEquals("2026-12-14", task("Read paper").blocks.single().date)
    }

    @Test fun catchUpMessageCountsLateWork() {
        assertEquals("12 moved", caughtUp(12, 0, 0))
        assertEquals("12 moved · 1 now ends after its deadline", caughtUp(12, 1, 0))
        assertEquals("2 moved · 2 now end after their deadlines · older misses remain", caughtUp(2, 2, 1))
    }

    @Test fun catchUpNeverListsOrMovesWhatPrivateLocked() {
        unlock()
        val secret = save(CreateList("Secret", isPrivate = true))
        save(CreateTask("Therapy notes", listId = secret, deadline = Deadline("2026-12-14")))
        save(CreateTask("Pay rent", deadline = Deadline("2026-12-14")))
        model.sheet("catchUp")
        show("today")
        seen("Therapy notes")
        seen("2 selected")
        assertFalse(model.sheetIsPrivate("catchUp"))
        ui.runOnIdle { model.lock() }
        // The sheet holds no Private text of its own, so it stays open with the public rows only.
        assertEquals("catchUp", model.modal)
        seen("1 selected")
        gone("Therapy notes")
        tap("Tomorrow")
        assertEquals("1 moved", model.notice)
        unlock()
        assertEquals("2026-12-14", task("Therapy notes").deadline?.date)
        assertEquals("2026-12-16", task("Pay rent").deadline?.date)
    }

    // ---- 4. Deadline and Work on it

    private val rows get() = task(model.state.tasks.single { it.parentId == null }.title)

    @Test fun workTimeNeverRemovesTheDeadline() {
        capture("essay friday")
        seen("Fri 18 Dec · End of day")
        tap("Work on it")
        ui.onNodeWithText("Starts").assertExists()
        gone(ENDS_LATE)
        tap("Add")
        assertEquals(Deadline("2026-12-18"), rows.deadline?.copy(epochMillis = null))
        assertNull(rows.deadline?.zone)
        assertEquals(1, rows.blocks.size)
        assertTrue(rows.blocks.single().ends(kotlinx.datetime.TimeZone.UTC) <= rows.deadline!!.closes(kotlinx.datetime.TimeZone.UTC))
    }

    @Test fun aNewDeadlineIsTheEndOfTheDayAndNeverTheCurrentTime() {
        capture("essay")
        tap("Deadline")
        ui.onAllNodesWithText(END_OF_DAY).onFirst().assertExists()
        tap("Tomorrow")
        tap("Add")
        assertEquals(Deadline("2026-12-16"), rows.deadline?.copy(epochMillis = null))
        assertTrue(rows.blocks.isEmpty())
    }

    @Test fun aTypedTimeGoesBackToTheEndOfTheDay() {
        capture("dentist friday 3pm")
        seen("Fri 18 Dec 3 PM")
        tap("Deadline")
        tap("End of day instead")
        tap("Add")
        assertEquals("2026-12-18" to null, rows.deadline?.let { it.date to it.time })
    }

    @Test fun workThatEndsTooLateSaysSoAndStillSaves() {
        model.selectedDate = LocalDate.parse("2026-12-17")
        model.selectedTime = "09:00"
        model.sheet("captureDate")
        show("today")
        type("essay wednesday")
        seen("Tomorrow · End of day")
        seen(ENDS_LATE)
        tap("Add")
        assertEquals("2026-12-16", rows.deadline?.date)
        assertEquals("2026-12-17" to "09:00", rows.blocks.single().let { it.date to it.time })
    }

    @Test fun removingARowClearsOnlyThatDate() {
        capture("essay friday")
        seen("Fri 18 Dec")
        tap("Work on it")
        press("Remove deadline")
        tap("Add")
        assertNull(rows.deadline)
        assertEquals(1, rows.blocks.size)
    }

    @Test fun editingOneDateLeavesTheOther() {
        val essay = save(CreateTask("Essay", deadline = Deadline("2026-12-18"), block = block("2026-12-16", "09:00", 60)))
        model.sheet("deadline/$essay")
        show("today")
        ui.onAllNodesWithText(END_OF_DAY).onFirst().assertExists()
        tap("Tomorrow")
        tap("Save")
        assertEquals("2026-12-16", task("Essay").deadline?.date)
        assertNull(task("Essay").deadline?.time)
        assertEquals("2026-12-16" to "09:00", task("Essay").blocks.single().let { it.date to it.time })
        model.sheet("schedule/$essay/${task("Essay").blocks.single().id}/")
        ui.waitForIdle()
        tap("1h 30m")
        tap("Save")
        assertEquals(90, task("Essay").blocks.single().durationMin)
        assertEquals("2026-12-16", task("Essay").deadline?.date)
    }

    @Test fun newWorkIsSuggestedBeforeTheDeadline() {
        val essay = save(CreateTask("Essay", deadline = Deadline("2026-12-16", "09:00")))
        model.sheet("schedule/$essay")
        show("today")
        gone(ENDS_LATE)
        tap("Save")
        val end = task("Essay").blocks.single().ends(kotlinx.datetime.TimeZone.UTC)
        assertTrue(end <= task("Essay").deadline!!.closes(kotlinx.datetime.TimeZone.UTC))
    }

    @Test fun bulkOffersBothDatesSeparately() {
        val ids = listOf(save(CreateTask("A")), save(CreateTask("B")))
        model.selection = ids.toSet()
        ui.setContent { DaylightTheme("light") { Column { BulkBar(model); Dialogs(model) } } }
        ui.onNodeWithText("Deadline").performClick()
        assertEquals("deadline/bulk", model.modal)
        tap("Tomorrow")
        tap("Save")
        assertEquals(setOf("2026-12-16"), model.state.tasks.map { it.deadline?.date }.toSet())
        model.selection = ids.toSet()
        ui.waitForIdle()
        ui.onNodeWithText("Work on it").performClick()
        assertEquals("schedule/bulk", model.modal)
        tap("Save")
        assertTrue(model.state.tasks.all { it.blocks.size == 1 && it.deadline?.date == "2026-12-16" })
    }

    @Test fun postponeSaysWhatHappensToTheDeadline() {
        val yoga = save(CreateTask("Yoga", deadline = Deadline("2026-12-15", "20:00"), repeatRule = RepeatRule("daily", day),
            block = block(day, "18:00")))
        model.sheet("postpone/$yoga/$yoga@$day")
        show("today")
        seen("The deadline stays")
        tap("Tomorrow")
        tap("Save")
        val moved = model.store.occurrence(yoga, "$yoga@$day")!!
        assertEquals("2026-12-15", moved.deadline?.date)
        assertEquals("2026-12-16", moved.blocks.single().date)
    }

    // ---- 5. Fixes

    @Test fun finishingAProjectAsksAboutItsRepeatingStep() {
        val band = save(CreateTask("Band"))
        val practice = save(CreateTask("Practice", parentId = band, repeatRule = RepeatRule("daily", day)))
        model.toggle(listOf(band), true)
        assertEquals("Finish this project?", model.confirmation?.title)
        assertEquals("“Practice” repeats. Finishing ends it. You can undo this.", model.confirmation?.message)
        assertEquals("Finish", model.confirmation?.positive)
        model.confirmation!!.action()
        assertNull(model.error)
        assertTrue(task("Band").done)
        model.undo(model.message!!.change!!)
        assertFalse(task("Band").done)
        // Ticking the repeating task itself completes one date and asks nothing.
        model.confirmation = null
        model.toggle(listOf(practice), true, task("Practice").nextOccurrenceId)
        assertNull(model.confirmation)
    }

    @Test fun aWaitingProjectStillAsksBeforeItFinishes() {
        save(CreateTask("Book hall"))
        val band = save(CreateTask("Band", prerequisites = listOf("Book hall")))
        save(CreateTask("Practice", parentId = band, repeatRule = RepeatRule("daily", day)))
        model.toggle(listOf(band), true)
        model.confirmation!!.action()
        assertEquals("Complete anyway?", model.confirmation?.title)
        model.confirmation!!.action()
        assertTrue(task("Band").done)
    }

    @Test fun completeAnywayCanOpenTheWaitingTask() {
        val flour = save(CreateTask("Buy flour"))
        val bake = save(CreateTask("Bake", prerequisites = listOf("Buy flour")))
        show("inbox")
        ui.runOnIdle { model.toggle(listOf(bake), true) }
        tap("View prerequisite")
        assertEquals("task/$flour", model.destinations.tryReceive().getOrNull())
        assertNull(model.confirmation)
        assertFalse(task("Bake").done)
    }

    @Test fun aHiddenWaitingTaskCannotBeOpened() {
        unlock()
        val secret = save(CreateList("Secret", isPrivate = true))
        val therapy = save(CreateTask("Therapy", listId = secret))
        val bake = save(CreateTask("Bake"))
        save(AddDependency(therapy, bake))
        model.lock()
        model.toggle(listOf(bake), true)
        assertEquals("Complete anyway?", model.confirmation?.title)
        assertNull(model.confirmation?.other)
        assertFalse(model.confirmation!!.message.contains("Therapy"))
    }

    @Test fun aNewTaskOutOfSightOffersView() {
        val home = save(CreateList("Home"))
        model.route = "today"
        model.send(CreateTask("Dishes", listId = home, deadline = Deadline("2026-12-18")), "Task added")
        assertEquals(model.lastId, model.message?.view)
        model.send(CreateTask("Lunch", block = block(day, "13:00")), "Task added")
        assertNull(model.message?.view)
        model.route = "list/$home"
        model.send(CreateTask("Sweep", listId = home), "Task added")
        assertNull(model.message?.view)
        model.route = "inbox"
        model.send(CreateTask("Mop", listId = home), "Task added")
        show("inbox")
        seen("Undo")
        tap("View")
        assertEquals("task/" + task("Mop").id, model.destinations.tryReceive().getOrNull())
    }

    @Test fun quickLogSaysWhatWasLoggedButNeverForPrivate() {
        val water = TrackStarters.all(day).first { it.starterKind == "water" }
        assertEquals("Water · 1 glass added", water.quickLogged())
        assertEquals("Entry logged", water.copy(isPrivate = true).quickLogged())
        assertEquals("Walk · logged", Tracker("w", "Walk", listOf(TrackField("y", "Done", "yesNo"))).quickLogged())
        assertEquals("Push-ups · 1 added", Tracker("p", "Push-ups", listOf(TrackField("n", "Count", "count"))).quickLogged())
    }

    // ---- 6. Template groups

    @Test fun templatesOpenOneGroupAtATime() {
        model.sheet("trackNew")
        show("track")
        ui.onNode(hasText("Water") and isSelected()).assertExists()
        ui.onNode(hasText("Templates") and isHeading()).assertDoesNotExist()
        ui.onNodeWithText("Reading").assertDoesNotExist()
        val group = { name: String -> find(hasText(name) and SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription)) }
        group("Health & body").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        group("Learning & hobbies").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .performScrollTo().performClick()
        ui.waitForIdle()
        group("Health & body").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        ui.onNode(hasText("Reading") and hasText("Book")).performClick().assertIsSelected()
        tap("Continue")
        find(hasSetTextAction() and hasText("Reading")).assertExists()
    }

    @Test fun buildYourOwnIsAlwaysThere() {
        model.sheet("trackNew")
        show("track")
        find(hasText("Your fields")).performScrollTo().performClick().assertIsSelected()
        tap("Continue")
        find(hasText("Tracker name")).assertExists()
    }
}
