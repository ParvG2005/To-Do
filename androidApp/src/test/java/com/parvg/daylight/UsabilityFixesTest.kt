package com.parvg.daylight

import android.app.Application
import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.parvg.daylight.alerts.appDetails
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Dec 2026 usability audit, driven through the real screens and an in-memory store. Tuesday 15 Dec 2026, 10:29 UTC. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w600dp-h1600dp-mdpi")
class UsabilityFixesTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val now = ZonedDateTime.parse("2026-12-15T10:29:00Z")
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
    private fun task(title: String) = model.state.tasks.single { it.title == title }
    /** One page plus the app's dialogs, as AppShell shows them. */
    private fun show(page: String) {
        model.route = page
        ui.setContent {
            DaylightTheme("light") {
                Box(Modifier.fillMaxSize()) { Route(model, page) }
                model.modal?.let { key(it) { SheetContent(model, it) } }
                model.confirmation?.let { Ask(it.title, it.message, it.positive, close = { model.confirmation = null }, other = it.other, action = it.action) }
            }
        }
        ui.waitForIdle()
    }
    /** Lists load in the background, so wait for the item before touching it. */
    private fun find(what: SemanticsMatcher, unmerged: Boolean = false): SemanticsNodeInteraction {
        ui.waitUntil(5000L) { ui.onAllNodes(what, unmerged).fetchSemanticsNodes().isNotEmpty() }
        return ui.onAllNodes(what, unmerged).onFirst()
    }
    private fun press(description: String) { find(hasContentDescription(description)).performClick(); ui.waitForIdle() }
    private fun tap(text: String) { find(hasText(text)).performClick(); ui.waitForIdle() }
    private fun waitFor(text: String) = ui.waitUntil(5000L) { ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun capture(title: String) {
        model.sheet("capture")
        show("today")
        ui.onNodeWithTag("capture-title").performTextInput(title)
    }

    @Test fun allDayItemsAndDeadlineFlagsCompleteInOneTap() {
        save(CreateTask("Send invoice", deadline = Deadline(day)))
        save(CreateTask("Hand in essay", deadline = Deadline(day, "14:00")))
        show("today")
        press("Complete Send invoice")
        press("Complete Hand in essay")
        assertTrue(task("Send invoice").done)
        assertTrue(task("Hand in essay").done)
        press("Reopen Send invoice")
        assertFalse(task("Send invoice").done)
    }

    @Test fun allDayMenusOfferTheActionsThatFitTheItem() {
        val essay = save(CreateTask("Essay", deadline = Deadline(day)))
        save(CreateTask("Yoga", repeatRule = RepeatRule("daily", day)))
        show("today")
        find(hasText("Essay due"), true).performTouchInput { longClick() }
        ui.onNodeWithText("Skip this occurrence").assertDoesNotExist()
        tap("Change deadline")
        assertEquals("deadline/$essay", model.modal)
        model.dismiss()
        find(hasText("Yoga"), true).performTouchInput { longClick() }
        ui.onNodeWithText("Change deadline").assertDoesNotExist()
        ui.onNodeWithText("Postpone").assertExists()
        tap("Skip this occurrence")
        assertEquals("Occurrence skipped", model.notice)
        ui.waitUntil(5000L) { ui.onAllNodesWithContentDescription("Complete Yoga").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun aClearDayOnlyAsksForTheFirstTaskOnce() {
        show("today")
        find(hasText("Capture your first task"))
        save(CreateTask("Lab record", deadline = Deadline("2026-12-18")))
        ui.waitForIdle()
        find(hasText("Nothing is planned for this day."))
        ui.onNodeWithText("Capture your first task").assertDoesNotExist()
        ui.onNodeWithText("New task").assertExists()
    }

    @Test fun overdueOneOffOffersChangeDeadline() {
        val rent = save(CreateTask("Pay rent", deadline = Deadline("2026-12-14")))
        show("today")
        find(hasText("Pay rent")).performTouchInput { longClick() }
        tap("Change deadline")
        assertEquals("deadline/$rent", model.modal)
    }

    @Test fun aRepeatOffersTheDeadlineOfItsDate() {
        val rent = save(CreateTask("Pay rent", deadline = Deadline(day), repeatRule = RepeatRule("monthly", day)))
        show("today")
        find(hasText("Pay rent", substring = true)).performTouchInput { longClick() }
        tap("Change deadline")
        assertEquals("deadline/$rent/$rent@$day", model.modal)
    }

    @Test fun openingTheDeadlineKeepsTheTypedDay() {
        capture("dentist friday 3pm")
        waitFor("Fri 18 Dec")
        tap("Deadline")
        tap("End of day instead")
        // The row follows: the typed day stays, the typed time is gone.
        waitFor("Fri 18 Dec · End of day")
        ui.onAllNodes(hasText("Dec 3 PM", substring = true)).assertCountEquals(0)
        tap("Add")
        val saved = model.state.tasks.single().deadline
        assertEquals("2026-12-18" to null, saved?.date to saved?.time)
    }

    @Test fun aRemovedTypedDateNoLongerSeedsTheDeadline() {
        capture("dentist friday")
        waitFor("Fri 18 Dec")
        press("Remove deadline")
        tap("Deadline")
        tap("Add")
        assertEquals(day, model.state.tasks.single().deadline?.date)
    }

    @Test fun dictationAppendsToATypedTitle() {
        assertEquals("Buy milk", withDictation("  ", "Buy milk"))
        assertEquals("Buy milk and eggs", withDictation("Buy milk ", "and eggs"))
        capture("Buy milk")
        model.dictated = "and eggs"
        ui.waitForIdle()
        ui.onNodeWithTag("capture-title").assert(hasText("Buy milk and eggs"))
        assertNull(model.dictated)
    }

    @Test fun microphoneSettingsOpenTheAppsOwnPage() {
        val intent = model.app.appDetails()
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
        assertEquals("package:" + model.app.packageName, intent.dataString)
    }

    @Test fun newListsCanBeMadeWhileCapturingAndFiling() {
        capture("Buy paint")
        ui.onNodeWithText("Inbox").performClick()
        tap("New list")
        ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()) and !hasTestTag("capture-title")).performTextInput("Flat")
        tap("Create")
        val flat = model.lists.single { it.name == "Flat" }.id
        tap("Add")
        assertEquals(flat, task("Buy paint").listId)

        model.selection = setOf(task("Buy paint").id)
        model.sheet("move")
        ui.waitForIdle()
        tap("New list")
        ui.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog())).onLast().performTextInput("Balcony")
        tap("Create")
        assertEquals(model.lists.single { it.name == "Balcony" }.id, task("Buy paint").listId)
        assertNull(model.modal)
    }

    @Test fun repeatOpensTheRuleDirectlyAndCancelLeavesNothingBehind() {
        val run = save(CreateTask("Run"))
        model.sheet("repeat/$run")
        show("today")
        ui.onNodeWithText("Starts", substring = true).assertExists()
        ui.onAllNodesWithText("Cancel").onLast().performClick()
        ui.waitForIdle()
        assertNull(model.modal)
        model.sheet("repeat/$run")
        ui.waitForIdle()
        tap("+ Add time")
        tap("+ Add time")
        tap("Save")
        assertEquals(listOf("09:00", "10:00"), task("Run").repeatRule?.times)
        assertNull(model.modal)
    }

    @Test fun ruleDefaultsAndProblemsNameTheField() {
        assertEquals("09:00", nextTime(emptyList()))
        assertEquals("10:00", nextTime(listOf("09:00")))
        assertEquals("11:00", nextTime(listOf("09:00", "10:00")))
        val hours = generateSequence(emptyList<String>()) { it + nextTime(it) }.elementAt(30)
        assertEquals(30, hours.distinct().size)
        val rule = RepeatRule("daily", day, times = listOf("09:00"))
        assertNull(ruleProblem(rule))
        assertTrue(ruleProblem(rule.copy(interval = 0))!!.contains("Every"))
        assertTrue(ruleProblem(rule.copy(count = 0))!!.contains("Occurrences"))
        assertTrue(ruleProblem(rule.copy(until = "2026-12-01"))!!.contains("Ends"))
        assertTrue(ruleProblem(rule.copy(times = listOf("09:00", "09:00")))!!.contains("Time"))
    }

    @Test fun untilNeverDefaultsToAPastDate() {
        var saved: RepeatRule? = null
        ui.setContent { DaylightTheme("light") {
            RuleDialog(RepeatRule("daily", "2026-11-01"), {}, model) { saved = it }
        } }
        tap("Until")
        tap("Save")
        assertEquals(day, saved?.until)
    }

    @Test fun trackerRemindersStartWithATime() {
        var saved: RepeatRule? = null
        ui.setContent { DaylightTheme("light") { RuleEditor(null, model, listOf("09:00")) { saved = it } } }
        tap("Repeat")
        tap("Save")
        assertEquals(listOf("09:00"), saved?.times)
    }

    @Test fun backWithABlankTitleKeepsTheOldTitleAndTheOtherEdits() {
        val id = save(CreateTask("Call mum"))
        show("task/$id")
        ui.onNode(hasSetTextAction() and hasText("Call mum")).performTextClearance()
        ui.onNode(hasSetTextAction() and hasText("Add notes", substring = true)).performScrollTo().performTextInput("Ask about Sunday")
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
        assertNull(model.error)
        assertEquals("Call mum", task("Call mum").title)
        assertEquals("Ask about Sunday", task("Call mum").notes)
        assertEquals("back", model.destinations.tryReceive().getOrNull())
    }

    @Test fun templateShortcutAsksForTheListAndDate() {
        val id = save(CreateTask("Weekly review", steps = listOf("Inbox"), block = WorkBlock(date = day, time = "18:00")))
        val home = save(CreateList("Home"))
        val review = save(SaveTemplate(id, "Review"))
        var page by mutableStateOf("lists")
        ui.setContent { DaylightTheme("light") { Box(Modifier.fillMaxSize()) { Route(model, page) }; Dialogs(model) } }
        ui.waitForIdle()
        ui.onNodeWithText("Review").performScrollTo().performClick()
        ui.waitForIdle()
        assertEquals(1, model.state.tasks.count { it.parentId == null })
        page = model.destinations.tryReceive().getOrNull().orEmpty()
        assertEquals("template/$review", page)
        find(hasText("Start") and hasText("Today") and hasClickAction()).assertExists()
        find(hasText("List") and hasText("Inbox") and hasClickAction()).performClick()
        ui.waitForIdle()
        ui.onAllNodesWithText("Home").onLast().performClick()
        ui.waitForIdle()
        assertEquals(1, model.state.tasks.count { it.parentId == null })
        tap("Add 1 step")
        assertEquals(1, model.state.tasks.count { it.parentId == null && it.listId == home })
    }

    private fun tracker(isPrivate: Boolean = false) = save(SaveTracker(
        TrackStarters.all(day).first { it.starterKind == "water" }.copy(isPrivate = isPrivate)))

    @Test fun editedTrackersAskBeforeClosingAndUntouchedOnesDoNot() {
        val id = tracker()
        model.sheet("trackEdit/$id")
        show("track")
        ui.onAllNodesWithText("Cancel").onFirst().performClick()
        ui.waitForIdle()
        assertNull(model.modal)

        model.sheet("trackEdit/$id")
        ui.waitForIdle()
        ui.onNode(hasSetTextAction() and hasText("Water")).performTextReplacement("Tea")
        ui.onAllNodesWithText("Cancel").onFirst().performClick()
        ui.waitForIdle()
        ui.onNodeWithText("Discard draft?").assertExists()
        tap("Keep editing")
        assertEquals("trackEdit/$id", model.modal)
        ui.onNodeWithText("Archive tracker").performScrollTo().performClick()
        ui.waitForIdle()
        assertEquals("Tea" to true, model.state.tracking!!.trackers.single { it.id == id }.let { it.name to it.archived })
        assertNull(model.modal)
    }

    @Test fun logSheetAsksOnlyAfterAChange() {
        val id = tracker()
        model.sheet("trackLog/$id")
        show("track")
        ui.onAllNodesWithText("Cancel").onFirst().performClick()
        ui.waitForIdle()
        assertNull(model.modal)
        model.sheet("trackLog/$id")
        ui.waitForIdle()
        ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("7")
        ui.onAllNodesWithText("Cancel").onFirst().performClick()
        ui.waitForIdle()
        tap("Discard")
        assertNull(model.modal)
        assertTrue(model.state.tracking!!.entries.isEmpty())
    }

    @Test fun relockKeepsOnlyWhatIsCertainlyNotPrivate() {
        unlock()
        val secret = save(CreateList("Secret", isPrivate = true))
        val home = save(CreateList("Home"))
        val hidden = save(CreateTask("Hidden", listId = secret))
        val open = save(CreateTask("Open", listId = home))
        val water = tracker()
        val meds = tracker(isPrivate = true)
        val public = listOf("today", "inbox", "plan", "search", "list/$home", "task/$open", "tracker/$water")
        val closed = listOf("list/$secret", "task/$hidden", "tracker/$meds", "lock", "task/gone", "list/gone", "tracker/gone", "unknown")
        public.forEach { assertFalse(it, model.routeIsPrivate(it)) }
        closed.forEach { assertTrue(it, model.routeIsPrivate(it)) }
        listOf("deadline/$open", "schedule/$open//", "alerts/$open", "trackLog/$water", "trackLink/$water/$open")
            .forEach { assertFalse(it, model.sheetIsPrivate(it)) }
        listOf("deadline/$hidden", "trackLog/$meds", "trackLink/$water/$hidden", "trackExcuse", "assistant", "deadline/gone",
            "capture", "newList", "move", "something").forEach { assertTrue(it, model.sheetIsPrivate(it)) }
        model.route = "inbox"
        model.selection = setOf(open)
        assertFalse(model.sheetIsPrivate("move"))
        model.selection = setOf(open, hidden)
        assertTrue(model.sheetIsPrivate("move"))
        assertTrue(model.sheetIsPrivate("schedule/bulk"))

        // A public screen and sheet survive; a Private screen goes to Today.
        model.selection = emptySet()
        model.route = "task/$open"
        model.sheet("deadline/$open")
        model.lock()
        assertFalse(model.state.unlocked)
        assertEquals("deadline/$open", model.modal)
        assertNull(model.destinations.tryReceive().getOrNull())
        unlock()
        model.route = "task/$hidden"
        model.sheet("deadline/$hidden")
        model.lock()
        assertNull(model.modal)
        assertEquals("today", model.destinations.tryReceive().getOrNull())
    }

    /** Enter can reach the field as both a line break and the Done key. */
    @Test fun enterSavesATaskOnce() {
        capture("Buy stamps every Tue 7:30am")
        val field = ui.onNodeWithTag("capture-title").fetchSemanticsNode().config
        ui.runOnUiThread {
            field[androidx.compose.ui.semantics.SemanticsActions.OnImeAction].action?.invoke()
            field[androidx.compose.ui.semantics.SemanticsActions.OnImeAction].action?.invoke()
        }
        ui.waitForIdle()
        assertEquals(1, model.state.tasks.count { it.title == "Buy stamps" })
        assertEquals(listOf("07:30"), task("Buy stamps").repeatRule?.times)
    }

    @Test fun relockKeepsATypedDraftUnlessItsListIsPrivate() {
        unlock()
        save(CreateList("Secret", isPrivate = true))
        capture("Buy stamps")
        ui.runOnIdle { model.lock() }
        ui.waitForIdle()
        assertEquals("capture", model.modal)
        ui.onNodeWithTag("capture-title").assert(hasText("Buy stamps"))

        unlock()
        ui.waitForIdle()
        ui.onNodeWithText("Inbox").performClick()
        tap("Secret")
        ui.runOnIdle { model.lock() }
        ui.waitForIdle()
        assertNull(model.modal)
    }

    @Test fun relockClearsWhatWasTypedInSearch() {
        unlock()
        save(CreateList("Secret", isPrivate = true))
        show("search")
        ui.onAllNodes(hasSetTextAction()).onFirst().performTextInput("diagnosis")
        ui.runOnIdle { model.lock() }
        ui.waitForIdle()
        ui.onAllNodesWithText("diagnosis", substring = true).assertCountEquals(0)
    }

    @Test fun cancelledUnlockNeverReachesTheFilePicker() {
        unlock()
        save(CreateList("Secret", isPrivate = true))
        model.lock()
        show("backup")
        ui.onNode(isToggleable()).performClick()
        var asked = 0
        model.authenticate = { asked++ }
        tap("Export all data")
        assertEquals(1, asked)
        assertNull(shadowOf(ui.activity).nextStartedActivityForResult)
        // Unlocking builds the export first and only then opens the picker.
        ui.runOnIdle { model.unlockSucceeded() }
        ui.waitUntil(10000L) { ui.waitForIdle(); shadowOf(ui.activity).peekNextStartedActivityForResult() != null }
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, shadowOf(ui.activity).nextStartedActivityForResult.intent.action)
        assertNull(model.error)
    }

    @Test fun completeAnywayNamesWhatTheStoreReports() {
        fun reply(json: String) = codec.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject
        assertEquals(listOf("Buy flour", "Private task"), waitingOn(reply("""{"ok":false,"waitingOn":["Buy flour","Private task"]}""")))
        for (odd in listOf("""{"ok":false}""", """{"waitingOn":null}""", """{"waitingOn":"x"}""", """{"waitingOn":[]}""", """{"waitingOn":["",3,{"a":1}]}"""))
            assertEquals(odd, emptyList<String>(), waitingOn(reply(odd)))
        save(CreateTask("Buy flour"))
        val bake = save(CreateTask("Bake", prerequisites = listOf("Buy flour")))
        model.toggle(listOf(bake), true)
        assertEquals("Still open · Buy flour", model.confirmation?.message)
    }
}
