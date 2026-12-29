package com.parvg.daylight

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.*
import com.parvg.daylight.surfaces.*
import daylight.core.*
import daylight.store.openTestStore
import java.time.ZonedDateTime
import java.util.TimeZone
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The approved design polish (docs/plan/13-design-review.md), items 0 to 17. Tuesday 15 Dec 2026, 10:05 UTC. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w411dp-h1600dp-mdpi")
class DesignPolishTest {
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

    private fun save(command: Command): String {
        val reply = model.store.command(command)
        assertTrue(reply.toString(), reply.succeeded)
        model.refresh()
        return reply.resultId.orEmpty()
    }
    private fun task(title: String) = model.state.tasks.single { it.title == title && it.deletedAt == null }
    private fun block(time: String?, minutes: Int = 30, date: String = day) = WorkBlock(date = date, time = time, durationMin = minutes)
    private fun tracker(kind: String, edit: Tracker.() -> Tracker = { this }) = save(SaveTracker(
        TrackStarters.all(day).first { it.starterKind == kind }.copy(checkIn = "pinned", isPrivate = false).edit()))
    private fun log(id: String, value: String) = save(LogEntry(id, listOf(TrackValue("amount", value)), at = now.toInstant().toEpochMilli()))
    private fun show(page: String, width: Dp? = null, scale: Float = 1f) {
        model.route = page
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                DaylightTheme("light") {
                    Box(if (width == null) Modifier.fillMaxSize() else Modifier.width(width)) { Route(model, page) }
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
    private fun text(value: String) = find(hasText(value), true)
    private fun top(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().boundsInRoot.top
    private fun headings() = ui.onAllNodes(isHeading()).fetchSemanticsNodes().map { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text }
    }
    private fun layout(node: SemanticsNodeInteraction): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single()
    }
    private val muted = Color(0xff5b606b)
    private val ink = Color(0xff16181d)

    // ---- 0. Headings

    @Test fun headingsAreQuietSentenceCaseAndReadAsHeadings() {
        save(CreateTask("Pay rent", deadline = Deadline("2026-12-14")))
        save(CreateTask("Send invoice", deadline = Deadline(day)))
        save(CreateTask("Someday"))
        tracker("water")
        show("today")
        text("Someday")
        assertEquals(listOf("Overdue · 1", "All day and check-ins · 2", "Unscheduled · 2"), headings())
        val style = layout(text("Unscheduled · 2")).layoutInput.style
        assertEquals(14.sp, style.fontSize)
        assertEquals(18.sp, style.lineHeight)
        assertEquals(0f, style.letterSpacing.value)
        assertEquals(muted, style.color)
    }

    @Test fun trackHeadingsShareTheStyle() {
        tracker("water")
        show("track")
        assertEquals(listOf("Today", "This week"), headings())
        assertEquals(14.sp, layout(text("This week")).layoutInput.style.fontSize)
    }

    @Test fun healthConnectHeadingsShareTheStyle() {
        show("health")
        assertEquals(listOf("What each tracker uses", "Turn access off"), headings())
        assertEquals(14.sp, layout(text("Turn access off")).layoutInput.style.fontSize)
    }

    @Test fun aListNamedByTheUserKeepsItsCase() {
        val list = save(CreateList("iPhone repairs"))
        save(CreateTask("Order screen", listId = list))
        show("search")
        ui.onAllNodes(hasSetTextAction()).onFirst().performTextInput("screen")
        find(hasText("iPhone repairs") and isHeading())
    }

    // ---- 1. Overlaps

    private fun overlap() {
        save(CreateTask("Lab report for organic chemistry", block = block("10:00", 60)))
        save(CreateTask("Call Priya", block = block("10:30", 40)))
    }
    /** The check of the second block, which must stay a full touch target. */
    private fun tick() = find(hasContentDescription("Complete Call Priya") and !hasAnyAncestor(hasTestTag("now-next"))).also {
        val touch = it.fetchSemanticsNode().touchBoundsInRoot
        assertTrue("$touch", touch.width >= 48f && touch.height >= 48f)
    }
    private fun sameRow() {
        val a = find(hasContentDescription("Complete Lab report for organic chemistry") and !hasAnyAncestor(hasTestTag("now-next"))).fetchSemanticsNode().boundsInRoot
        val b = find(hasContentDescription("Complete Call Priya") and !hasAnyAncestor(hasTestTag("now-next"))).fetchSemanticsNode().boundsInRoot
        assertTrue("$a $b", a.right <= b.left && a.bottom > b.top)
    }

    @Test fun overlappingBlocksKeepTheirTickAndShowTheirTimes() {
        overlap()
        show("today")
        text("Call Priya")
        sameRow()
        text("10 AM–11 AM").assertIsDisplayed()
        tick().performClick()
        ui.waitForIdle()
        assertTrue(task("Call Priya").done)
    }

    @Test fun overlapIsAQuietWordWithASymbol() {
        overlap()
        show("today")
        assertEquals(muted, layout(text("Overlap")).layoutInput.style.color)
        ui.onAllNodesWithText("· Overlap", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun aNarrowOverlapShortensTheTimeAndKeepsTheTickAndTwoTitleLines() {
        overlap()
        show("today", 320.dp)
        text("Call Priya")
        sameRow()
        // The whole range is still what a screen reader hears.
        text("10:30 AM–11:10 AM").assertIsNotDisplayed()
        find(hasText("10:30 AM") and hasContentDescription("10:30 AM–11:10 AM"), true).assertIsDisplayed()
        tick()
        assertEquals(2, layout(find(hasText("Lab report for organic chemistry") and !hasAnyAncestor(hasTestTag("now-next")), true)).lineCount)
    }

    // ---- 2. Order of Today

    @Test fun todayPutsAllDayItemsAndCheckInsInOneStripAboveTheTimeline() {
        save(CreateTask("Pay rent", deadline = Deadline("2026-12-14")))
        save(CreateTask("Read paper", block = block("09:00", date = "2026-12-14")))
        save(CreateTask("Lab report", block = block("10:00")))
        save(CreateTask("Send invoice", deadline = Deadline(day)))
        tracker("water")
        tracker("medication") { copy(name = "Vitamin D", fields = fields.map { if (it.id == "dose") it.copy(defaultValue = "10") else it },
            repeatRule = RepeatRule("daily", day, times = listOf("21:00"))) }
        show("today")
        val invoice = find(hasContentDescription("Complete Send invoice"))
        val water = find(hasText("Water") and hasClickAction())
        val order = listOf(find(hasTestTag("now-next")), text("Overdue · "), text("Missed work · "), invoice, text("Taken"), find(hasTestTag("now")))
            .map(::top)
        assertEquals(order.sorted(), order)
        assertEquals(invoice.fetchSemanticsNode().boundsInRoot.center.y, water.fetchSemanticsNode().boundsInRoot.center.y, 1f)
        // A dose is still its own row with both answers.
        ui.onNodeWithText("Skipped").assertHasClickAction()
        ui.onNodeWithText("Taken").performClick()
        ui.waitForIdle()
        // A dose needs a second step.
        assertTrue(model.state.tracking!!.entries.isEmpty())
        ui.runOnIdle { model.confirmation!!.action() }
        ui.waitForIdle()
        assertEquals("true", model.state.tracking!!.entries.single().values.single { it.fieldId == "taken" }.value)
    }

    @Test fun theStripIsNamedForWhatItHolds() {
        tracker("water")
        show("today")
        text("Water")
        assertEquals(listOf("Check-ins · 1"), headings())
    }

    // ---- 3. Tracker values

    @Test fun aTrackerSaysItsValueOnce() {
        val water = tracker("water")
        log(water, "5")
        show("today")
        text("5 of 8 glasses")
        fun once(page: String) {
            ui.onAllNodesWithText("5 of 8 glasses", useUnmergedTree = true).assertCountEquals(1)
            assertEquals(page, 0, ui.onAllNodesWithContentDescription("5 of 8", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)
            ui.onAllNodesWithText("5/8", substring = true, useUnmergedTree = true).assertCountEquals(0)
            ui.onAllNodesWithText("glasses/8", substring = true, useUnmergedTree = true).assertCountEquals(0)
        }
        once("today")
    }

    @Test fun theTrackTileAndDetailSayItOnceToo() {
        val water = tracker("water")
        log(water, "5")
        var page by mutableStateOf("track")
        ui.setContent { DaylightTheme("light") { Route(model, page) } }
        for (next in listOf("track", "tracker/$water")) {
            ui.runOnIdle { model.route = next; page = next }
            text("5 of 8 glasses")
            ui.onAllNodesWithText("5 of 8 glasses", useUnmergedTree = true).assertCountEquals(1)
            ui.onAllNodesWithText("5/8", useUnmergedTree = true).assertCountEquals(0)
            ui.onAllNodesWithContentDescription("5 of 8 glasses", useUnmergedTree = true).assertCountEquals(0)
        }
    }

    // ---- 4. Settings and Lists

    @Test fun settingsHasThreeGroupsAndLosesNothing() {
        show("settings")
        assertEquals(listOf("General", "Planning and privacy", "Data and about"), headings())
        for (row in listOf("Daylight Pro", "Notifications", "Appearance", "First day of week", "Time format", "Daily capacity", "Memory",
            "Private lock delay", "Health Connect", "Export and restore", "Recently Deleted", "Works offline · No account", "Version"))
            ui.onAllNodesWithText(row).assertCountEquals(1)
    }

    @Test fun listsHasOneSearchAndNoInboxHeading() {
        save(CreateList("College"))
        show("lists")
        ui.onNodeWithContentDescription("Search").assertDoesNotExist()
        ui.onNodeWithText("Inbox").assertHasClickAction()
        assertEquals(listOf("Lists1"), headings())
        ui.onNodeWithText("Search tasks and notes").performClick()
        assertEquals("search", model.destinations.tryReceive().getOrNull())
    }

    // ---- 5. Drag handles

    private fun week() {
        save(CreateTask("Lab report", block = block("14:30", 90)))
        save(CreateTask("Laundry", block = block(null)))
        save(CreateTask("Someday"))
        model.planMode = 1
        show("plan")
    }

    @Test fun weekChipsStartWithTheirTime() {
        week()
        find(hasText("2:30 PM  Lab report\u00a0· 1h 30m") and hasContentDescription("2:30 PM, Lab report, 1 hour 30 minutes")).assertHeightIsAtLeast(48.dp)
        find(hasText("All day  Laundry"))
        ui.onAllNodes(hasContentDescription("Drag to a day") and hasText("Lab report", substring = true)).assertCountEquals(0)
    }

    @Test fun weekChipsStillOpenTheirMenuAndDrag() {
        week()
        val chip = find(hasText("Lab report", substring = true) and hasClickAction())
        chip.performClick()
        find(hasText("Open task"))
        ui.onNodeWithText("Cancel").performClick()
        ui.waitForIdle()
        val target = top(find(hasText("Thu 17"), true)) - top(chip)
        chip.performTouchInput { down(center); advanceEventTime(1000); moveBy(Offset(0f, target / 2)); moveBy(Offset(0f, target / 2)); up() }
        ui.waitForIdle()
        assertEquals("2026-12-17", task("Lab report").blocks.single().date)
    }

    @Test fun listRowsKeepAQuietHandleThatStillDrags() {
        val list = save(CreateList("College"))
        for (name in listOf("First", "Second")) save(CreateTask(name, listId = list))
        show("list/$list")
        val handles = ui.onAllNodesWithContentDescription("Drag to reorder or nest", useUnmergedTree = true)
        handles.assertCountEquals(2)
        val step = top(handles[1]) - top(handles[0])
        handles[0].performTouchInput { down(center); advanceEventTime(1000); moveBy(Offset(0f, step / 2)); moveBy(Offset(0f, step / 2)); up() }
        ui.waitForIdle()
        assertEquals(listOf("Second", "First"), model.state.tasks.filter { it.listId == list }.sortedBy { it.order }.map { it.title })
    }

    /** The handle is at the end of the row, so a drag to the right has only the margin of the screen to do it in. */
    @Test fun aRowGoesInsideWithTheRoomBesideItsHandle() {
        val list = save(CreateList("College"))
        for (name in listOf("First", "Second")) save(CreateTask(name, listId = list))
        show("list/$list")
        val handles = ui.onAllNodesWithContentDescription("Drag to reorder or nest", useUnmergedTree = true)
        val step = top(handles[1]) - top(handles[0])
        handles[1].performTouchInput { down(center); advanceEventTime(1000); repeat(2) { moveBy(Offset(24.dp.toPx() / 2, -step / 2)) }; up() }
        ui.waitForIdle()
        assertEquals(task("First").id, task("Second").parentId)
    }

    // ---- 6. Lengths of time

    @Test fun nowAndNextUseTheShortStyleAndAreReadInFullWords() {
        save(CreateTask("Lab report", block = block("10:00")))
        save(CreateTask("Call Priya", block = block("11:15")))
        show("today")
        find(hasText("Now · until 10:30 AM · 25m left") and hasContentDescription("Now · until 10:30 AM · 25 minutes left"), true)
        find(hasText("Next · 11:15 AM · in 1h 10m") and hasContentDescription("Next · 11:15 AM · in 1 hour 10 minutes"), true)
        find(hasText("Tue 15 Dec · 1h planned · 0 due") and hasContentDescription("Tue 15 Dec · 1 hour planned · 0 due"), true)
    }

    @Test fun lengthsReadTheSameWhenWorkIsPlanned() {
        val essay = save(CreateTask("Essay", block = block("14:00", 45)))
        model.sheet("schedule/$essay/${task("Essay").blocks.single().id}/")
        show("today")
        find(hasText("1h 30m") and hasContentDescription("1 hour 30 minutes")).performClick()
        ui.onNodeWithText("Save").performClick()
        ui.waitForIdle()
        assertEquals(90, task("Essay").blocks.single().durationMin)
    }

    @Test fun lengthsOfTimeHaveOneStyleAndFullWords() {
        assertEquals(listOf("0m", "45m", "1h", "1h 10m", "2h 1m"), listOf(0, 45, 60, 70, 121).map(::duration))
        assertEquals("1 hour 10 minutes left", inWords("1h 10m left"))
        assertEquals("1 minute left · 2 hours planned", inWords("1m left · 2h planned"))
        // Units and names that only look alike stay as they are.
        for (same in listOf("5 of 10 m", "Room 12b", "5mm lens", "Tue 15 Dec")) assertEquals(same, inWords(same))
    }

    // ---- 8. Jump to now

    private fun bounds(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().boundsInRoot

    @Test fun jumpToNowHasItsOwnLineUnderTheCard() {
        save(CreateTask("Lab report", block = block("10:00")))
        save(CreateTask("Call Priya", block = block("11:15")))
        show("today")
        val jump = find(hasText("Jump to now") and hasClickAction())
        ui.onNode(hasText("Jump to now") and hasAnyAncestor(hasTestTag("now-next")), true).assertDoesNotExist()
        assertTrue(bounds(jump).top >= bounds(find(hasTestTag("now-next"))).bottom)
        assertTrue(jump.fetchSemanticsNode().touchBoundsInRoot.height >= 48f)
    }

    // ---- 10. One panel for late work

    private fun row(title: String) = find(hasText(title) and hasClickAction() and !hasAnyAncestor(hasTestTag("now-next")))
    private fun touching(vararg titles: String) = titles.map { bounds(row(it)) }.zipWithNext { a, b ->
        assertTrue("$a $b", b.top - a.bottom in 0f..1.5f)
        assertEquals(a.left, b.left, 0f)
    }

    @Test fun overdueAndMissedWorkAreOnePanelEach() {
        for (title in listOf("Pay rent", "Return books", "Mess form")) save(CreateTask(title, deadline = Deadline("2026-12-14")))
        for ((title, at) in listOf("Read paper" to "09:00", "Fix slides" to "11:00")) save(CreateTask(title, block = block(at, date = "2026-12-14")))
        show("today")
        touching("Pay rent", "Return books", "Mess form")
        touching("Read paper", "Fix slides")
    }

    @Test fun lateRowsKeepTheirTickMenuAndTap() {
        for (title in listOf("Pay rent", "Return books")) save(CreateTask(title, deadline = Deadline("2026-12-14")))
        show("today")
        row("Return books").performTouchInput { longClick() }
        find(hasText("Change deadline"))
        find(hasText("Complete") and hasClickAction()).performClick()
        ui.waitForIdle()
        assertTrue(task("Return books").done)
        val tick = find(hasContentDescription("Complete Pay rent"))
        assertTrue(tick.fetchSemanticsNode().touchBoundsInRoot.let { it.width >= 48f && it.height >= 48f })
        row("Pay rent").performClick()
        assertEquals("task/" + task("Pay rent").id, model.destinations.tryReceive().getOrNull())
    }

    // ---- 11. Captions of tracker templates

    @Test fun templateCaptionsComeFromTheTracker() {
        model.sheet("trackNew")
        show("track")
        find(hasText("Bedtime"), true)
        ui.onAllNodesWithText("Weight", useUnmergedTree = true).assertCountEquals(1)
        // Weight, Medication and Cycle start as Private.
        ui.onAllNodesWithText("Private", useUnmergedTree = true).assertCountEquals(3)
        ui.onAllNodesWithText("glasses", useUnmergedTree = true).assertCountEquals(1)
        ui.onAllNodesWithText("Your fields", useUnmergedTree = true).assertCountEquals(1)
    }

    // ---- 12. A deadline on the timeline

    @Test fun aTimedDeadlineIsInkWithoutASolidPill() {
        save(CreateTask("Submit form", deadline = Deadline(day, "17:00", "UTC")))
        show("today")
        val label = find(hasText("Submit form · 5 PM", substring = true) and !hasAnyAncestor(hasTestTag("now-next")) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), true)
        // Ink on the page, not the page colour on ink. The strip above says "due 5 PM" and stays as it is.
        assertEquals(ink, layout(label).layoutInput.style.color)
        val ticks = ui.onAllNodesWithContentDescription("Complete Submit form")
        for (node in ticks.fetchSemanticsNodes()) assertTrue(node.touchBoundsInRoot.let { it.width >= 48f && it.height >= 48f })
    }

    // ---- 13. Unscheduled rows

    @Test fun anUnscheduledRowIsOneSurface() {
        save(CreateTask("Someday"))
        save(CreateTask("Buy a lamp"))
        show("today")
        val first = bounds(find(hasContentDescription("Schedule Someday")))
        val image = ui.onRoot().captureToImage().toPixelMap()
        // Where the task ends and its Schedule button starts there was a rounded notch.
        val y = bounds(row("Someday")).top.toInt() + 1
        val seen = (first.left.toInt() - 14..first.left.toInt() + 4).map { image[it, y] }.toSet()
        assertEquals(setOf(Color.White), seen)
    }

    // ---- 16. Icons and text size

    private fun icon(description: String) = find(hasContentDescription(description) and !hasClickAction(), true).fetchSemanticsNode().size

    @Test fun ticksGrowWithTheTextUpToHalfAgain() {
        save(CreateTask("Someday"))
        save(CreateTask("Pay rent", deadline = Deadline("2026-12-14")))
        show("today", scale = 2f)
        assertEquals(IntSize(36, 36), icon("Complete Someday"))
        assertEquals(IntSize(36, 36), icon("Complete Pay rent"))
        assertEquals(IntSize(36, 36), icon("Schedule Someday"))
    }

    @Test fun ticksKeepTheirSizeAtTheUsualTextSize() {
        save(CreateTask("Someday"))
        show("today")
        assertEquals(IntSize(24, 24), icon("Complete Someday"))
    }

    // ---- 17. Days inside a sentence

    @Test fun aDayAfterAnotherWordIsLowerCase() {
        save(CreateTask("Pay rent", deadline = Deadline("2026-12-14")))
        save(CreateTask("Return books", deadline = Deadline("2026-12-10")))
        save(CreateTask("Read paper", block = block("09:00", date = "2026-12-14")))
        show("today")
        find(hasText("due yesterday"))
        find(hasText("due Thu 10 Dec"))
        find(hasText("planned yesterday 9 AM"))
        find(hasText("Catch up") and hasClickAction()).performClick()
        // The sheet reads its rows in the background.
        ui.waitUntil(8000L) { ui.onAllNodesWithText("due yesterday", useUnmergedTree = true).fetchSemanticsNodes().size >= 2 }
        ui.onAllNodesWithText("due Yesterday", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun aDayOnItsOwnKeepsItsCapital() {
        save(CreateTask("Pay rent", listId = save(CreateList("Hostel")), deadline = Deadline("2026-12-14")))
        show("list/" + model.state.lists.single { it.name == "Hostel" }.id)
        // In a row it follows "Due", so there it has none.
        find(hasText("Due yesterday"), true)
        assertEquals("Yesterday", model.due(Deadline("2026-12-14")))
    }
}
