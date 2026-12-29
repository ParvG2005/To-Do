package com.parvg.daylight

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import com.parvg.daylight.surfaces.*
import daylight.core.*
import daylight.store.openTestStore
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*
import java.time.ZonedDateTime
import java.util.TimeZone

/** Moving work in Today and Plan, the two warnings, working hours, capacity and the two daily routines.
 * Tuesday 15 Dec 2026, 10:05 UTC. One dp is one pixel. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w411dp-h1600dp-mdpi")
class CalendarTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private var now = ZonedDateTime.parse("2026-12-15T10:05:00Z")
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
        at("2026-12-15T10:05:00Z")
    }
    @After fun restore() = TimeZone.setDefault(zone)

    private fun at(time: String) {
        now = ZonedDateTime.parse(time)
        model.clock = { now }
        model.now = now
        model.selectedDate = now.toLocalDate()
        model.refresh()
    }
    private fun save(command: Command): String {
        val reply = model.store.command(command)
        assertTrue(reply.toString(), reply.succeeded)
        model.refresh()
        return reply.resultId.orEmpty()
    }
    private fun capacity(vararg minutes: Int?) {
        val reply = model.store.saveCapacity(minutes.joinToString(",", "[", "]"))
        assertTrue(reply, "\"ok\":true" in reply)
        model.refresh()
    }
    private fun task(title: String) = model.state.tasks.single { it.title == title && it.deletedAt == null }
    private fun block(time: String?, minutes: Int = 60, date: String = day) = WorkBlock(date = date, time = time, durationMin = minutes)
    private fun planned(title: String) = task(title).blocks.single().let { Triple(it.date, it.time, it.durationMin) }
    private fun minutes(date: String) = model.schedule(java.time.LocalDate.parse(date)).minutes

    private fun show(page: String, mode: Int? = null, scale: Float = 1f) {
        model.route = page
        model.planMode = mode
        ui.setContent {
            androidx.compose.runtime.CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                DaylightTheme("light") {
                    Box(Modifier.fillMaxSize()) { Route(model, page) }
                    model.message?.let { MessageBar(model, it) }
                    Dialogs(model)
                }
            }
        }
        ui.waitForIdle()
    }
    private fun find(what: SemanticsMatcher, unmerged: Boolean = false): SemanticsNodeInteraction {
        ui.waitUntil(5000L) { ui.onAllNodes(what, unmerged).fetchSemanticsNodes().isNotEmpty() }
        return ui.onAllNodes(what, unmerged).onFirst()
    }
    private fun seen(text: String) = find(hasText(text, substring = true), true)
    private fun gone(text: String) {
        ui.waitUntil(5000L) { ui.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
    }
    private fun tap(text: String) { find(hasText(text) and hasClickAction()).performClick(); ui.waitForIdle() }
    private fun press(description: String) { find(hasContentDescription(description) and hasClickAction()).performClick(); ui.waitForIdle() }
    private fun onSheet(text: String) = find(hasText(text, substring = true) and hasAnyAncestor(hasTestTag("plan-sheet")), true)
    /** The card on the timeline, not the one in Now & Next. */
    private fun card(title: String) = find(hasText(title) and hasClickAction() and hasAnyAncestor(hasTestTag("timeline")))
    private fun ink(text: String) = seen(text).ink(text)
    /** From one time of the timeline to another, read from its hours. */
    private fun down(from: String, to: String): Offset {
        fun y(time: String): Float {
            val (hour, minute) = time.split(":").map(String::toInt)
            fun top(h: Int) = find(hasTestTag("hour-$h")).fetchSemanticsNode().positionInRoot.y
            return top(hour) + (top(hour + 1) - top(hour)) * minute / 60
        }
        return Offset(0f, y(to) - y(from))
    }
    private fun choose(text: String) { find(hasText(text) and hasClickAction() and hasAnyAncestor(hasTestTag("plan-sheet"))).performClick(); ui.waitForIdle() }
    private fun TouchInjectionScope.lift(from: Offset = center) { down(from); advanceEventTime(700); move() }
    private fun TouchInjectionScope.pull(by: Offset) { repeat(6) { moveBy(by / 6f, 30) } }
    private fun act(title: String, label: String) {
        val actions = card(title).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        ui.runOnIdle { assertTrue(actions.single { it.label == label }.action()) }
        ui.waitForIdle()
    }

    // ---- 1. Drag on the timeline

    @Test fun anEmptyHourCapturesThere() {
        save(CreateTask("Essay", block = block("13:00")))
        show("today")
        find(hasTestTag("hour-15")).performClick()
        assertEquals("captureDate", model.modal)
        assertEquals("15:00", model.selectedTime)
        assertEquals(day, model.selectedDate.toString())
    }

    @Test fun draggingABlockShowsTheNewTimeAndLoadThenSavesWithUndo() {
        capacity(240, 240, 240, 240, 240, 240, 240)
        save(CreateTask("Essay", block = block("13:00")))
        show("today")
        // A little past 2:15 PM still means 2:15 PM.
        val way = down("13:00", "14:18")
        card("Essay").performTouchInput { lift(); pull(way) }
        ui.waitForIdle()
        // Nothing is saved while the finger is down.
        find(hasText("2:15 PM–3:15 PM", substring = true) and hasAnyAncestor(hasTestTag("move-preview")), true).assertIsDisplayed()
        find(hasText("1h planned of 4h", substring = true) and hasAnyAncestor(hasTestTag("move-preview")), true).assertIsDisplayed()
        assertEquals(Triple(day, "13:00", 60), planned("Essay"))
        card("Essay").performTouchInput { up() }
        ui.waitUntil(5000L) { planned("Essay") == Triple(day, "14:15", 60) }
        ui.onNodeWithTag("move-preview").assertDoesNotExist()
        assertEquals("Moved to today 2:15 PM", model.message?.text)
        tap("Undo")
        assertEquals(Triple(day, "13:00", 60), planned("Essay"))
    }

    @Test fun draggingTheEdgeChangesTheLength() {
        save(CreateTask("Essay", block = block("13:00")))
        show("today")
        val way = down("14:00", "14:45")
        card("Essay").performTouchInput { lift(Offset(centerX, height - 4f)); pull(way) }
        seen("1 PM–2:45 PM")
        card("Essay").performTouchInput { up() }
        ui.waitUntil(5000L) { planned("Essay") == Triple(day, "13:00", 105) }
        assertEquals("Now 1h 45m", model.message?.text)
        // It never gets shorter than a quarter of an hour.
        card("Essay").performTouchInput { lift(Offset(centerX, height - 4f)); pull(Offset(0f, -300f)); up() }
        ui.waitUntil(5000L) { planned("Essay") == Triple(day, "13:00", 15) }
    }

    @Test fun theDragSaysWhatItWouldOverlapAndThatTheDayIsTooFull() {
        capacity(240, 240, 90, 240, 240, 240, 240)
        save(CreateTask("Call with Priya", block = block("16:00")))
        save(CreateTask("Essay", block = block("13:00")))
        show("today")
        val way = down("13:00", "15:45")
        card("Essay").performTouchInput { lift(); pull(way) }
        find(hasText("Overlaps Call with Priya") and hasAnyAncestor(hasTestTag("move-preview")), true).assertIsDisplayed()
        find(hasText("Over by 30m") and hasAnyAncestor(hasTestTag("move-preview")), true).assertIsDisplayed()
        // A drag that something else interrupts changes nothing.
        card("Essay").performTouchInput { cancel() }
        ui.waitForIdle()
        ui.onNodeWithTag("move-preview").assertDoesNotExist()
        assertEquals(Triple(day, "13:00", 60), planned("Essay"))
        assertNull(model.message)
    }

    @Test fun scrollingFromABlockAndPuttingItBackSaveNothing() {
        save(CreateTask("Essay", block = block("13:00")))
        show("today")
        card("Essay").performTouchInput { swipe(center, center - Offset(0f, 200f)) }
        ui.waitForIdle()
        card("Essay").performTouchInput { lift(); pull(Offset(0f, 80f)); pull(Offset(0f, -80f)); up() }
        ui.waitForIdle()
        assertEquals(Triple(day, "13:00", 60), planned("Essay"))
        assertNull(model.message)
    }

    @Test fun holdingStillStillOpensTheMenu() {
        save(CreateTask("Essay", block = block("13:00")))
        show("today")
        card("Essay").performTouchInput { longClick() }
        ui.waitForIdle()
        seen("Complete")
        seen("Move or change length")
        gone("Change work time")
        assertFalse(task("Essay").done)
    }

    @Test fun doneAndLockedBlocksStayWhereTheyAre() {
        val id = save(CreateTask("Essay", block = block("13:00")))
        save(CompleteTasks(listOf(id), true))
        show("today")
        card("Essay").performTouchInput { lift(); pull(Offset(0f, 80f)); up() }
        ui.waitForIdle()
        assertEquals("13:00", task("Essay").blocks.single().time)
        assertNull(model.message)
    }

    @Test fun droppingARepeatingBlockAsksWhichDatesMove() {
        val id = save(CreateTask("Yoga", block = block("13:00"), repeatRule = RepeatRule("daily", day)))
        show("today")
        val way = down("13:00", "15:00")
        card("Yoga").performTouchInput { lift(); pull(way); up() }
        ui.waitForIdle()
        onSheet("This and future occurrences")
        tap("This occurrence")
        fun time(date: String) = model.schedule(java.time.LocalDate.parse(date)).days.single().events.single { it.taskId == id }.start.time
        assertEquals("15:00", time(day))
        assertEquals("13:00", time("2026-12-16"))
    }

    @Test fun aBlockIsAsTallAsItIsLongWhereTheHoursBelowAreEmpty() {
        save(CreateTask("Study", block = block("13:00", 180)))
        save(CreateTask("Gym", block = block("17:00", 30)))
        show("today")
        val height = card("Study").fetchSemanticsNode().size.height
        assertTrue("$height", height in 185..195)
        val top = { tag: String -> find(hasTestTag(tag)).fetchSemanticsNode().positionInRoot.y }
        assertEquals(64f, top("hour-15") - top("hour-14"), 1f)
    }

    // ---- 2. The same without dragging

    @Test fun notesOnALongBlockDoNotStretchItsHours() {
        save(CreateTask("Essay", block = block("15:00", 90), deadline = Deadline("2026-12-18", "17:00")))
        save(CreateTask("Reading", block = block("18:00")))
        show("today")
        seen("Due Fri 5 PM")
        assertEquals(down("16:00", "17:00").y, down("15:00", "16:00").y, 1f)
    }

    @Test fun theSheetDoesEverythingADragDoes() {
        capacity(240, 240, 240, 240, 240, 240, 240)
        save(CreateTask("Essay", block = block("13:00"), deadline = Deadline("2026-12-18", "17:00")))
        show("today")
        card("Essay").performTouchInput { longClick() }
        tap("Move or change length")
        press("15 minutes later")
        press("15 minutes longer")
        press("Next day")
        onSheet("Wed 16 Dec · 1h 15m planned of 4h")
        onSheet("The deadline stays Fri 5 PM.")
        assertEquals(Triple(day, "13:00", 60), planned("Essay"))
        tap("Save")
        assertEquals(Triple("2026-12-16", "13:15", 75), planned("Essay"))
        assertEquals("17:00", task("Essay").deadline?.time)
        assertEquals("2026-12-18", task("Essay").deadline?.date)
        ui.runOnIdle { model.send(Undo) }
        assertEquals(Triple(day, "13:00", 60), planned("Essay"))
    }

    @Test fun theSheetLeadsToAnExactTime() {
        val id = save(CreateTask("Essay", block = block("13:00")))
        show("today")
        card("Essay").performTouchInput { longClick() }
        tap("Move or change length")
        tap("Set an exact time")
        assertEquals("schedule/$id/${task("Essay").blocks.single().id}/", model.modal)
        gone("15 minutes later")
    }

    @Test fun talkBackHasAnActionForEveryDrag() {
        save(CreateTask("Essay", block = block("13:00")))
        show("today")
        act("Essay", "Move 15 minutes later")
        assertEquals(Triple(day, "13:15", 60), planned("Essay"))
        act("Essay", "Move 15 minutes earlier")
        assertEquals(Triple(day, "13:00", 60), planned("Essay"))
        act("Essay", "Make 15 minutes longer")
        assertEquals(Triple(day, "13:00", 75), planned("Essay"))
        act("Essay", "Make 15 minutes shorter")
        assertEquals(Triple(day, "13:00", 60), planned("Essay"))
        // The menu opens by its own action too, because a screen reader has no long press of its own.
        card("Essay").performSemanticsAction(SemanticsActions.OnLongClick)
        seen("Move or change length")
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        act("Essay", "Move to the next day")
        assertEquals(Triple("2026-12-16", "13:00", 60), planned("Essay"))
    }

    /** A second action can come while the timeline still shows the block at its old time. */
    @Test fun twoQuickActionsOfAScreenReaderBothCount() {
        save(CreateTask("Essay", block = block("13:00")))
        val gym = save(CreateTask("Gym", block = block("16:00"), repeatRule = RepeatRule("daily", day)))
        show("today")
        fun twice(title: String, label: String) {
            val action = card(title).fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == label }
            ui.runOnIdle { assertTrue(action.action()); assertTrue(action.action()) }
        }
        twice("Essay", "Move 15 minutes later")
        assertEquals(Triple(day, "13:30", 60), planned("Essay"))
        twice("Essay", "Make 15 minutes longer")
        assertEquals(Triple(day, "13:30", 90), planned("Essay"))
        twice("Gym", "Move 15 minutes later")
        assertEquals("16:30", model.store.occurrence(gym, "$gym@$day")!!.blocks.single().time)
    }

    // ---- 3. Between days

    @Test fun draggingToAnotherDayShowsThatDaysLoad() {
        capacity(240, 240, 240, 240, 30, 240, 240)
        save(CreateTask("Essay", block = block("13:00")))
        show("plan", 1)
        val target = find(hasText("Thu 17"), true).fetchSemanticsNode().boundsInRoot.center
        val pill = find(hasContentDescription("Essay", substring = true) and hasClickAction())
        val from = pill.fetchSemanticsNode().boundsInRoot
        pill.performTouchInput { lift(); pull(target - from.center) }
        find(hasText("Thu 17 Dec 1 PM") and hasAnyAncestor(hasTestTag("move-preview")), true).assertIsDisplayed()
        find(hasText("1h planned of 30m", substring = true) and hasAnyAncestor(hasTestTag("move-preview")), true).assertIsDisplayed()
        find(hasText("Over by 30m") and hasAnyAncestor(hasTestTag("move-preview")), true).assertIsDisplayed()
        assertEquals(day, planned("Essay").first)
        find(hasContentDescription("Essay", substring = true) and hasClickAction()).performTouchInput { up() }
        ui.waitUntil(5000L) { planned("Essay") == Triple("2026-12-17", "13:00", 60) }
    }

    @Test fun aSecondDragInTheWeekStillShowsThatDaysLoad() {
        capacity(240, 240, 240, 240, 240, 240, 240)
        save(CreateTask("Essay", block = block("13:00")))
        show("plan", 1)
        fun pill() = find(hasContentDescription("Essay", substring = true) and hasClickAction())
        fun dragTo(day: String) {
            val target = find(hasText(day), true).fetchSemanticsNode().boundsInRoot.center
            val from = pill().fetchSemanticsNode().boundsInRoot.center
            pill().performTouchInput { lift(); pull(target - from) }
        }
        dragTo("Thu 17")
        pill().performTouchInput { up() }
        ui.waitUntil(5000L) { planned("Essay").first == "2026-12-17" }
        ui.waitForIdle()
        dragTo("Fri 18")
        find(hasText("Fri 18 Dec 1 PM") and hasAnyAncestor(hasTestTag("move-preview")), true).assertIsDisplayed()
        pill().performTouchInput { up() }
        ui.waitUntil(5000L) { planned("Essay").first == "2026-12-18" }
    }

    @Test fun theWeekMenuMovesABlockToo() {
        save(CreateTask("Essay", block = block("13:00")))
        show("plan", 1)
        find(hasContentDescription("Essay", substring = true) and hasClickAction()).performClick()
        seen("Move block to")
        tap("Move or change length")
        press("Next day")
        tap("Save")
        assertEquals(Triple("2026-12-16", "13:00", 60), planned("Essay"))
        val actions = find(hasContentDescription("Essay", substring = true) and hasClickAction()).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        ui.runOnIdle { assertTrue(actions.single { it.label == "Move to the next day" }.action()) }
        assertEquals("2026-12-17", planned("Essay").first)
    }

    // ---- 4. Two warnings

    @Test fun anOverlapNamesTheOtherWorkAndOffersChoices() {
        capacity(240, 240, 240, 240, 240, 240, 240)
        save(CreateTask("DSA practice", block = block("16:45")))
        save(CreateTask("Call with Priya", block = block("17:00", 30)))
        show("today")
        gone("Over by")
        tap("Overlaps Call with Priya")
        onSheet("DSA practice")
        onSheet("Shorten to 15m")
        onSheet("Leave it")
        onSheet("Move to 5:30 PM").performClick()
        ui.waitUntil(5000L) { planned("DSA practice") == Triple(day, "17:30", 60) }
        assertEquals(Triple(day, "17:00", 30), planned("Call with Priya"))
        gone("Overlaps")
    }

    @Test fun aFullDayNamesItsWorkAndOffersChoices() {
        capacity(240, 240, 120, 180, 240, 240, 240)
        save(CreateTask("Revise operating systems", block = block("11:00", 120), deadline = Deadline("2026-12-19")))
        save(CreateTask("Resume fixes", block = block("15:00", 90)))
        show("today")
        gone("Overlaps")
        tap("Over by 1h 30m")
        onSheet("3h 30m planned. You set 2h for Tuesdays.")
        onSheet("The deadline stays Sat.")
        onSheet("Shorten to 30m")
        onSheet("Tuesday becomes 2h of 2h")
        onSheet("Leave it")
        onSheet("Tuesday stays over by 1h 30m")
        onSheet("Wednesday becomes 2h of 3h")
        onSheet("Move to Wed 16 Dec").performClick()
        ui.waitUntil(5000L) { planned("Revise operating systems") == Triple("2026-12-16", "11:00", 120) }
        assertEquals("2026-12-19", task("Revise operating systems").deadline?.date)
        gone("Over by")
        assertEquals(90 to 120, minutes(day) to minutes("2026-12-16"))
        tap("Undo")
        assertEquals(210 to 0, minutes(day) to minutes("2026-12-16"))
    }

    @Test fun aFullDayStartsOnWorkThatCanWait() {
        capacity(240, 240, 60, 240, 240, 240, 240)
        save(CreateTask("DBMS exam", block = block("12:00", 60), deadline = Deadline(day, "14:00")))
        save(CreateTask("DSA practice", block = block("15:00", 60)))
        show("today")
        tap("Over by 1h")
        find(hasText("DSA practice") and hasAnyAncestor(hasTestTag("plan-sheet")) and isSelected())
        onSheet("Move to")
    }

    @Test fun leavingItChangesNothing() {
        capacity(240, 240, 30, 240, 240, 240, 240)
        save(CreateTask("Essay", block = block("13:00")))
        show("today")
        tap("Over by 30m")
        onSheet("Leave it").performClick()
        ui.waitForIdle()
        ui.onNodeWithTag("plan-sheet").assertDoesNotExist()
        assertEquals(Triple(day, "13:00", 60), planned("Essay"))
        assertNull(model.message)
    }

    @Test fun suggestedDaysSkipClosedAndFullOnesAndKeepTheDeadline() {
        // Wednesday is closed and Thursday is full, so Friday is next. The work is due on Friday at 12.
        capacity(240, 240, 30, 0, 60, 240, 240)
        save(CreateTask("Lab", block = block("09:00", 60, "2026-12-17")))
        save(CreateTask("Essay", block = block("11:00"), deadline = Deadline("2026-12-18", "12:00")))
        show("today")
        tap("Over by 30m")
        onSheet("Move to Fri 18 Dec")
        ui.runOnIdle { save(SetDeadlineFor("Essay", "2026-12-17")) }
        ui.waitUntil(5000L) { ui.onAllNodesWithText("Move to Fri 18 Dec", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
        onSheet("Choose another time")
    }
    private fun SetDeadlineFor(title: String, date: String) = EditTask(task(title).id, deadline = Deadline(date))

    @Test fun lockedPrivateWorkIsOnlyBusyTime() {
        model.store.setUnlocked(true); model.refresh()
        val secret = save(CreateList("Secret", isPrivate = true))
        save(CreateTask("Therapy", listId = secret, block = block("16:00")))
        save(CreateTask("Essay", block = block("13:00")))
        model.lock()
        show("today")
        val way = down("13:00", "16:00")
        card("Essay").performTouchInput { lift(); pull(way) }
        find(hasText("Overlaps private work") and hasAnyAncestor(hasTestTag("move-preview")), true).assertIsDisplayed()
        card("Essay").performTouchInput { up() }
        ui.waitUntil(5000L) { planned("Essay") == Triple(day, "16:00", 60) }
        tap("Overlaps private work")
        onSheet("Essay")
        gone("Therapy")
    }

    // ---- 5. Capacity and working hours

    @Test fun aDayWithoutACapacitySaysSo() {
        capacity(240, 240, null, 0, 240, 240, 240)
        save(CreateTask("Essay", block = block("13:00", 600)))
        show("plan", 1)
        seen("Capacity not set").assertIsDisplayed()
        find(hasContentDescription("10 hours planned. Capacity not set", substring = true), true)
        seen("Day off")
        gone("Over by")
        gone("free")
        ui.runOnIdle { model.planMode = 0 }
        ui.waitForIdle()
        seen("Capacity not set")
        gone("Over by")
    }

    @Test fun capacityCanBeLeftEmpty() {
        capacity(240, 240, 240, 240, 240, 240, 240)
        show("capacity")
        find(hasText("240") and hasSetTextAction()).performTextClearance()
        seen("Not set")
        tap("Save capacity")
        // Sunday comes first here.
        assertEquals(listOf(null, 240, 240, 240, 240, 240, 240), model.state.settings.capacities)
    }

    @Test fun workingHoursTurnOnAndOff() {
        show("capacity")
        assertNull(model.state.settings.workHours)
        find(isToggleable()).performClick()
        ui.waitForIdle()
        assertEquals(WorkHours("09:00", "18:00"), model.state.settings.workHours)
        seen("9 AM")
        find(isToggleable()).performClick()
        ui.waitForIdle()
        assertNull(model.state.settings.workHours)
    }

    @Test fun suggestionsStayInsideWorkingHours() {
        model.store.saveWorkHours("09:00", "18:00"); model.refresh()
        save(CreateTask("DSA practice", block = block("16:45", 75)))
        save(CreateTask("Call with Priya", block = block("17:00", 60)))
        show("today")
        tap("Overlaps Call with Priya")
        // After the call there is no room left today before 6 PM, so the first free time is earlier.
        onSheet("Move to 10:15 AM")
    }

    // ---- 6. Dates on rows

    @Test fun rowsSayWhenWorkIsDueAndWarnWhenItEndsLate() {
        save(CreateTask("Report", block = block("13:00"), deadline = Deadline("2026-12-18", "17:00")))
        save(CreateTask("Quiz", block = block("15:00"), deadline = Deadline("2026-12-16", "09:00")))
        save(CreateTask("Pay fees", deadline = Deadline(day)))
        show("today")
        assertEquals(ink("Report"), ink("Due soon, today"))
        assertEquals(Color(0xff5b606b), ink("Due Fri 5 PM"))
        // Near is ink with a word. Red is only for what is overdue.
        assertEquals(ink("Report"), ink("Due soon, tomorrow 9 AM"))
    }

    @Test fun workThatEndsAfterItsDeadlineSaysSoWithoutBlocking() {
        save(CreateTask("Poster", block = block("13:00"), deadline = Deadline("2026-12-18", "17:00")))
        model.selectedDate = java.time.LocalDate.parse("2026-12-18")
        show("plan", 0)
        ui.runOnIdle { save(EditBlock(task("Poster").id, task("Poster").blocks.single().copy(date = "2026-12-18", time = "16:30", epochMillis = null))) }
        seen("Ends after the deadline, Fri 5 PM").assertIsDisplayed()
    }

    @Test fun theWeekCountsRepeatsWithNoWorkOrDeadline() {
        save(CreateTask("Lab record", repeatRule = RepeatRule("weekly", "2026-12-18", weekdays = listOf(6), times = listOf("17:00"))))
        save(CreateTask("Report", deadline = Deadline("2026-12-17"), repeatRule = RepeatRule("weekly", "2026-12-17", weekdays = listOf(5))))
        show("plan", 1)
        ui.waitUntil(5000L) { ui.onAllNodesWithContentDescription("Repeats", useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        ui.onAllNodesWithContentDescription("Deadlines", useUnmergedTree = true).assertCountEquals(1)
        ui.onNodeWithText("Repeats", substring = true).assertExists()
    }

    // ---- 7. Morning and evening, both optional

    @Test fun morningAndEveningAreOffByDefault() {
        save(CreateTask("Essay", block = block("13:00")))
        show("today")
        gone("priorities")
        ui.runOnIdle { at("2026-12-15T19:00:00Z") }
        gone("left today")
    }

    @Test fun theTwoRoutinesAreTurnedOnInSettings() {
        show("settings")
        for (name in listOf("Morning priorities", "Evening wrap-up")) {
            val row = find(hasContentDescription(name) and isToggleable())
            row.assertIsOff().performScrollTo().performClick()
            ui.waitForIdle()
            find(hasContentDescription(name) and isToggleable()).assertIsOn()
        }
        assertTrue(model.routine(MORNING) && model.routine(EVENING))
    }

    @Test fun morningPicksUpToThreeTasks() {
        model.setRoutine(MORNING, true)
        for (i in 1..4) save(CreateTask("Task $i", block = block("1${i}:00", 30)))
        show("today")
        tap("Choose today’s priorities")
        for (i in 1..3) choose("Task $i")
        find(hasText("Task 4") and isToggleable()).assertIsNotEnabled()
        tap("Save 3 priorities")
        ui.waitForIdle()
        ui.onNodeWithTag("priorities").assertIsDisplayed()
        find(hasText("Task 1") and hasAnyAncestor(hasTestTag("priorities")))
        assertTrue(ui.onAllNodes(hasText("Task 4") and hasAnyAncestor(hasTestTag("priorities"))).fetchSemanticsNodes().isEmpty())
        // The next day starts empty.
        assertEquals(3, model.priorities(model.today).size)
        assertEquals(0, model.priorities(model.today.plusDays(1)).size)
    }

    @Test fun eveningMovesOnlyWhatWasChosenWithOneUndo() {
        model.setRoutine(EVENING, true)
        save(CreateTask("Essay", block = block("13:00"), deadline = Deadline("2026-12-18", "17:00")))
        save(CreateTask("Reading", block = block("20:00")))
        val yoga = save(CreateTask("Yoga", block = block("07:00", 30), repeatRule = RepeatRule("daily", day)))
        save(CreateTask("Pay fees", deadline = Deadline(day)))
        at("2026-12-15T19:00:00Z")
        show("today")
        tap("See what is left today")
        onSheet("Still open")
        onSheet("Pay fees")
        onSheet("Nothing selected")
        choose("Essay")
        choose("Reading")
        tap("Move 2 to tomorrow")
        assertEquals("2026-12-16", planned("Essay").first)
        assertEquals("2026-12-16", planned("Reading").first)
        assertEquals("13:00", planned("Essay").second)
        assertEquals("2026-12-18", task("Essay").deadline?.date)
        assertEquals(day, task("Pay fees").deadline?.date)
        assertEquals(1, model.schedule(model.today).days.single().events.count { it.taskId == yoga })
        seen("2 moved to tomorrow")
        tap("Undo")
        assertEquals(day, planned("Essay").first)
        assertEquals(day, planned("Reading").first)
    }

    // ---- 8. The student's exam week

    @Test @Config(qualifiers = "en-rUS-w411dp-h914dp-mdpi")
    fun examWeek() {
        for (i in 1..8) save(CreateTask("Late assignment $i", deadline = Deadline("2026-12-1${i % 4}")))
        capacity(180, 180, 180, 240, 240, 240, 240)
        val exam = save(CreateTask("DBMS exam", block = block("12:00", 120), deadline = Deadline(day, "14:00")))
        save(CreateTask("Study for algorithms", block = block("15:00", 120), deadline = Deadline("2026-12-18", "09:00")))
        show("today")
        assertEquals(8, model.schedule(model.today).overdue.size)
        find(hasText("DBMS exam") and hasAnyAncestor(hasTestTag("now-next"))).assertIsDisplayed()
        ui.onNodeWithTag("day-agenda").performScrollToNode(hasText("Over by 1h"))
        tap("Over by 1h")
        choose("Study for algorithms")
        onSheet("Move to Wed 16 Dec").performClick()
        ui.waitUntil(5000L) { planned("Study for algorithms").first == "2026-12-16" }
        assertEquals(120 to 120, minutes(day) to minutes("2026-12-16"))
        assertEquals(Triple(day, "12:00", 120), planned("DBMS exam"))
        assertEquals("14:00", model.item(exam)?.deadline?.time)
        assertEquals("09:00", task("Study for algorithms").deadline?.time)
        tap("Undo")
        assertEquals(240 to 0, minutes(day) to minutes("2026-12-16"))
        assertEquals(Triple(day, "15:00", 120), planned("Study for algorithms"))
    }
}
