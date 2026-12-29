package com.parvg.daylight

import android.app.Application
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
import org.robolectric.annotation.*

/** Logging with one tap, and looking back at a tracker. Tuesday 15 December 2026, 10:29; weeks start on Monday. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w411dp-h1600dp-mdpi")
class TrackerScreenTest : ScreenTest("2026-12-15T10:29:00Z") {
    private fun add(kind: String, change: Tracker.() -> Tracker = { this }) = save(SaveTracker(TrackStarters.all("2026-12-01").first { it.starterKind == kind }.change()))
    private fun log(id: String, day: Int, value: String, field: String = "amount") = save(LogEntry(id, listOf(TrackValue(field, value)),
        at = java.time.ZonedDateTime.parse("2026-12-${"$day".padStart(2, '0')}T09:00:00Z").toInstant().toEpochMilli()))
    private fun entries() = planner.state.tracking!!.entries.filter { it.deletedAt == null }
    private fun ring(id: String) = planner.state.tracking!!.progress.single { it.trackerId == id }.total
    private fun quick(id: String) = codec.decodeFromJsonElement<List<QuickLogView>>(store.quickLogs().reply().getValue("trackers")).single { it.trackerId == id }
    private fun type(text: String) { find(hasSetTextAction()).performTextReplacement(text); ui.waitForIdle() }
    /** A date of the month on the page, once that month was read. */
    private fun day(words: String) = row(hasContentDescription(words, substring = true) and hasRole)
    private fun row(cell: SemanticsMatcher): SemanticsNodeInteraction {
        try { ui.waitUntil(8000L) { ui.waitForIdle(); runCatching { ui.onNode(hasScrollToNodeAction()).performScrollToNode(cell) }.isSuccess } }
        catch (e: ComposeTimeoutException) { throw AssertionError("No ${cell.description} in ${texts()}") }
        return find(cell).also { runCatching { it.performScrollTo() } }
    }
    private val hasRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private fun onSheet(text: String) = find(hasText(text, substring = true) and hasClickAction() and hasAnyAncestor(hasTestTag("plan-sheet"))).also { it.performClick(); follow() }
    private fun dialog(text: String) = find(hasText(text) and hasAnyAncestor(isDialog()), true)

    /** "Done when" of Phase G. */
    @Test fun aGlassChangesTheRingTheEntryAndTheGoalTogether() {
        val water = add("water") { copy(repeatRule = RepeatRule("daily", "2026-12-01", times = listOf("18:00")), alerts = listOf(Alert(id = "drink", anchor = "occurrence"))) }
        store.saveGoal(codec.encodeToString(GoalInput(metric = "tracker", trackerId = water))).id()
        planner.refresh()
        show("track")
        press("Log 250 ml to Water")
        seen("Water · 250 ml added"); seen("1 of 8 glasses")
        assertEquals(1.0, ring(water), 0.0)
        assertEquals(1.0, goals().single().result.value, 0.0)
        val entry = entries().single()

        press("View Water details")
        day("Tuesday 15 December").performClick(); follow()
        onSheet("1 glass")
        assertEquals("trackEntry/$water/${entry.id}", planner.modal)
        ui.runOnIdle { planner.dismiss() }

        // Undo takes back all three.
        press("Log 500 ml to Water")
        assertEquals(3.0, ring(water), 0.0); assertEquals(3.0, goals().single().result.value, 0.0)
        tap("Undo")
        assertEquals(1.0, ring(water), 0.0); assertEquals(1.0, goals().single().result.value, 0.0)
        assertEquals(entry.id, entries().single().id)

        // Private and locked, nothing says what it is or how much was logged.
        ui.runOnIdle { store.setUnlocked(true); planner.refresh() }
        save(SaveTracker(planner.state.tracking!!.trackers.single().copy(isPrivate = true)))
        ui.runOnIdle { planner.lock() }
        ui.waitForIdle()
        gone("250 ml"); gone("glass"); gone("Water")
        assertEquals(WidgetTracker.Locked, store.readSnapshot().tracking!!.widgetTracker(water))
        assertEquals(emptyList<String>(), store.found(SearchFilter("water")).trackers)
        assertTrue("Unlock Private first" in store.trackerMonth(water, "2026-12"))
        val told = store.alertWork().candidates
        assertTrue("$told", told.isNotEmpty() && told.none { "Water" in it.redacted().title })
    }

    @Test fun loggingAndDetailsAreSeparateControlsOfFullSize() {
        val water = add("water")
        show("track")
        for (what in listOf("Log 250 ml to Water", "Log 500 ml to Water", "Log 1 L to Water", "Log another amount to Water", "View Water details")) {
            val size = find(hasContentDescription(what) and hasClickAction()).fetchSemanticsNode().touchBoundsInRoot
            assertTrue("$what $size", size.width >= 48 && size.height >= 48)
        }
        press("View Water details")
        assertEquals("tracker/$water", planner.route)
        assertEquals(0, entries().size)
        press("Log 1 L to Water")
        assertEquals(4.0, ring(water), 0.0)
    }

    @Test fun anAmountOfOnesOwn() {
        val water = add("water")
        show("track")
        press("Log another amount to Water")
        find(hasText("Log") and hasClickAction() and hasAnyAncestor(isDialog())).assertIsNotEnabled()
        type("0")
        find(hasText("Log") and hasClickAction() and hasAnyAncestor(isDialog())).assertIsNotEnabled()
        type("330")
        find(hasText("Log") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        seen("Water · 330 ml added")
        assertEquals(1.32, ring(water), .001)
        tap("Undo")
        assertEquals(0, entries().size)
    }

    @Test fun aPrivateTrackerAsksFirstAndAsksAgainForARepeat() {
        unlock()
        val weight = add("weight")
        show("tracker/$weight")
        press("Log another amount to Weight")
        type("62")
        find(hasText("Log") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        dialog("Log this to Weight?")
        assertEquals(0, entries().size)
        find(hasText("Cancel") and hasClickAction()).performClick(); ui.waitForIdle()
        assertEquals(0, entries().size)
        press("Log another amount to Weight")
        type("62")
        find(hasText("Log") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        dialog("Log this to Weight?")
        find(hasText("Log") and hasClickAction() and hasAnyAncestor(isDialog())).performClick(); ui.waitForIdle()
        assertEquals(1, entries().size)
        // What was logged is on the page, never in the message.
        seen("Entry logged")
        press("Log 62 kg to Weight")
        dialog("You logged the same a few minutes ago. Log it again?")
        assertEquals(1, entries().size)
        find(hasText("Log again") and hasClickAction()).performClick(); ui.waitForIdle()
        assertEquals(2, entries().size)
    }

    @Test fun aDoseIsConfirmedAndASecondOneAsksAboutTheFirst() {
        val meds = add("medication") { copy(name = "Vitamin D", isPrivate = false, fields = fields.map { if (it.id == "dose") it.copy(defaultValue = "10") else it },
            repeatRule = RepeatRule("daily", "2026-12-15", times = listOf("09:00", "10:00"))) }
        assertTrue(quick(meds).sheet && quick(meds).confirm)
        show("tracker/$meds")
        assertEquals(0, ui.onAllNodesWithContentDescription("Log another amount", substring = true).fetchSemanticsNodes().size)
        find(hasText("Taken") and hasClickAction()).performClick(); ui.waitForIdle()
        assertEquals(0, entries().size)
        dialog("Log the 9 AM dose as taken?")
        find(hasText("Log dose") and hasClickAction()).performClick(); ui.waitForIdle()
        assertEquals(1, entries().size)
        ui.onAllNodes(hasText("Taken") and hasClickAction())[1].performClick(); ui.waitForIdle()
        dialog("You logged a dose a few minutes ago. Log the 10 AM dose as taken too?")
        assertEquals(1, entries().size)
        // The log sheet asks the same before a second dose.
        find(hasText("Cancel") and hasClickAction()).performClick()
        ui.runOnIdle { planner.sheet("trackLog/$meds") }
        find(hasText("Save entry") and hasClickAction())
        ui.onAllNodes(hasText("Taken") and hasClickAction()).onLast().performClick(); ui.waitForIdle()
        find(hasText("Save entry") and hasClickAction()).performClick(); ui.waitForIdle()
        assertEquals(1, entries().size)
        find(hasText("Log again") and hasClickAction()).performClick(); ui.waitForIdle()
        assertEquals(2, entries().size)
        assertNull(planner.modal)
    }

    /** It used to open an empty form, or ask to log the same dose again. */
    @Test fun aDoseThatIsLoggedOpensWhatWasSaved() {
        val meds = add("medication") { copy(name = "Vitamin D", isPrivate = false, fields = fields.map { if (it.id == "dose") it.copy(defaultValue = "10") else it },
            repeatRule = RepeatRule("daily", "2026-12-15", times = listOf("09:00"))) }
        show("tracker/$meds")
        find(hasText("Taken") and hasClickAction()).performClick(); ui.waitForIdle()
        find(hasText("Log dose") and hasClickAction()).performClick(); ui.waitForIdle()
        for (answer in listOf("Taken", "Skipped")) {
            find(hasText(answer) and hasClickAction()).performClick(); ui.waitForIdle()
            assertNull(planner.confirmation)
            assertEquals("trackEntry/$meds/${entries().single().id}", planner.modal)
            ui.runOnIdle { planner.modal = null }; ui.waitForIdle()
        }
    }

    @Test fun favouritesComeFirstAndAmountsAreChosenOnThePage() {
        add("water"); val calm = add("meditation")
        fun names() = ui.onAllNodes(hasContentDescription("View ", substring = true)).fetchSemanticsNodes().map { it.config[SemanticsProperties.ContentDescription].single() }
        show("track")
        ui.waitUntil(8000L) { ui.waitForIdle(); names() == listOf("View Water details", "View Meditation details") }
        press("View Meditation details")
        row(hasText("Favourite") and isToggleable()).assertIsOff().performClick(); follow()
        assertTrue(quick(calm).favorite)
        row(hasText("Quick amounts") and hasClickAction()).performClick(); follow()
        for (old in listOf("5m", "10m", "20m")) press("Remove $old")
        type("12"); tap("Add")
        type("12"); find(hasText("Add") and hasClickAction()).assertIsNotEnabled()
        type("40"); tap("Add")
        find(hasText("Save") and hasClickAction()).performClick(); follow()
        assertEquals(listOf(12.0, 40.0), quick(calm).amounts.map { it.shown })
        find(hasContentDescription("Log 12m to Meditation"))
        // Back to what suits the tracker.
        row(hasText("Quick amounts") and hasClickAction()).performClick(); follow()
        tap("Use the usual amounts")
        assertEquals("usual", quick(calm).from)
        back()
        ui.waitUntil(8000L) { ui.waitForIdle(); names() == listOf("View Meditation details", "View Water details") }
    }

    @Test fun eachStateOfADayHasItsOwnWords() {
        val water = add("water")
        log(water, 10, "5"); log(water, 11, "8")
        save(ExcuseDays("2026-12-12", "2026-12-12", water))
        log(water, 15, "1")
        show("tracker/$water")
        day("Thursday 10 December, Goal missed, 1.25 L")
        day("Friday 11 December, Goal met, 2 L")
        day("Saturday 12 December, Excused")
        day("Sunday 13 December, Nothing logged")
        day("Tuesday 15 December, Today, Logged, 250 ml")
        find(hasContentDescription("Wednesday 16 December", substring = true)).assertIsNotEnabled()
        val coffee = add("water") { copy(name = "Coffee", goal = goal!!.copy(target = 2.0, atMost = true)) }
        log(coffee, 9, "3")
        ui.runOnIdle { planner.open("tracker/$coffee") }; follow()
        day("Wednesday 9 December, Over the goal, 750 ml")
        // Looking for a day scrolls the page, so the button may be above it.
        row(hasContentDescription("Previous month")).performClick()
        day("Monday 30 November, Nothing logged")
        row(hasContentDescription("Next month")).performClick()
        day("Wednesday 9 December, Over the goal")
    }

    @Test fun aDateOpensItsEntriesToChangeOrDelete() {
        val water = add("water")
        val first = log(water, 10, "5"); log(water, 10, "2")
        show("tracker/$water")
        day("Thursday 10 December").performClick(); follow()
        ui.waitUntil(8000L) { ui.onAllNodes(hasText("glasses", substring = true) and hasClickAction() and hasAnyAncestor(hasTestTag("plan-sheet"))).fetchSemanticsNodes().size == 2 }
        onSheet("5 glasses")
        assertEquals("trackEntry/$water/$first", planner.modal)
        find(hasSetTextAction()).performTextReplacement("6")
        find(hasText("Save entry") and hasClickAction()).performClick(); follow()
        // The message with its Undo is not behind a sheet.
        seen("Entry updated"); assertEquals(0, ui.onAllNodesWithTag("plan-sheet").fetchSemanticsNodes().size)
        day("Thursday 10 December").performClick(); follow()
        find(hasText("6 glasses", substring = true) and hasAnyAncestor(hasTestTag("plan-sheet")), true)
        onSheet("2 glasses")
        find(hasText("Delete entry")).performScrollTo().performClick(); ui.waitForIdle()
        ui.onAllNodes(hasText("Delete") and hasClickAction() and hasAnyAncestor(isDialog())).onLast().performClick(); follow()
        assertEquals(6.0, entries().single().value("amount")!!.toDouble(), 0.0)
        day("Thursday 10 December").performClick(); follow()
        tap("Log for this day")
        assertEquals("trackDay/$water/2026-12-10", planner.modal)
    }

    @Test fun theChartOpensTheDateOrTheMonth() {
        val water = add("water")
        log(water, 14, "5"); save(LogEntry(water, listOf(TrackValue("amount", "3")), at = java.time.ZonedDateTime.parse("2026-11-20T09:00:00Z").toInstant().toEpochMilli()))
        show("tracker/$water")
        reach(hasContentDescription("14 Dec · 5 glasses")).performClick(); follow()
        find(hasText("Monday 14 December") and hasAnyAncestor(hasTestTag("plan-sheet")), true)
        press("Close")
        tap("Year")
        reach(hasContentDescription("November 2026", substring = true)).performClick(); follow()
        day("Friday 20 November, Goal missed, 750 ml")
    }

    @Test fun milestonesAreOffUntilChosenAndNeverARow() {
        val water = add("water")
        for (day in listOf(1, 2, 4, 6, 8, 10, 13)) log(water, day, "1")
        show("tracker/$water")
        day("Tuesday 15 December")
        assertEquals(0, count("days with a log"))
        row(hasText("Milestones") and isToggleable()).assertIsOff().performClick(); follow()
        reach(hasText("7 days with a log", substring = true))
        seen("Next at 30")
        assertEquals(0, count("in a row"))
    }

    @Test fun lockedTrackersOfferNothingToLog() {
        unlock(); add("weight")
        ui.runOnUiThread { planner.lock() }
        show("track")
        seen("Private")
        assertEquals(0, ui.onAllNodesWithContentDescription("Log ", substring = true).fetchSemanticsNodes().size)
    }
}
