package com.parvg.daylight

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import daylight.core.*
import daylight.store.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings › Preferences and what each choice does. Tuesday 15 December 2026, 10:29. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class, qualifiers = "w411dp-h1600dp")
class PreferencesScreenTest : ScreenTest("2026-12-15T10:29:00Z") {
    private val prefs get() = store.preferences()
    private val today = "2026-12-15"
    private fun option(text: String) = tap(text)
    private fun choose(title: String, value: String) {
        find(hasText(title) and hasClickAction()).performScrollTo().performClick(); ui.waitForIdle()
        ui.onAllNodes(hasText(value) and hasClickAction()).onLast().performClick(); follow()
    }
    private fun switch(title: String) = find(hasText(title, substring = true) and isToggleable()).performScrollTo()
    private fun top(what: SemanticsMatcher) = find(what).fetchSemanticsNode().positionInRoot.y
    private fun fill() {
        save(CreateTask("Late essay", deadline = Deadline("2026-12-10")))
        save(CreateTask("Pay rent", deadline = Deadline(today)))
        save(CreateTask("Call home", block = WorkBlock(date = today, time = "15:00", durationMin = 30)))
        save(CreateTask("Someday", block = null, deadline = null, listId = null))
    }

    @Test fun thePageIsInSettingsWithNamedGroups() {
        show("settings")
        tap("Preferences", part = true)
        assertEquals("preferences", planner.route)
        for (group in listOf("Opening and rows", "Today", "Hours", "Daily routines", "Swipes")) find(hasText(group) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).performScrollTo()
        tap("List icons and colours", part = true)
        assertEquals("lists", planner.route)
        assertFalse(planner.routeIsPrivate("preferences"))
    }

    @Test fun theOpeningTabIsForAnOrdinaryStartOnly() {
        show("preferences")
        choose("Open Daylight on", "Plan")
        assertEquals("plan", prefs.openingTab)
        fun start(intent: Intent?): String? { planner.start(intent); return planner.destinations.tryReceive().getOrNull() }
        assertEquals("plan", start(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)))
        val task = save(CreateTask("Essay"))
        assertEquals("task/$task", start(Intent(Intent.ACTION_VIEW, Uri.parse("daylight://task/$task"))))
        assertEquals("today", start(Intent(Intent.ACTION_VIEW, Uri.parse("daylight://today"))))
        assertEquals("search", start(Intent(Intent.ACTION_VIEW, Uri.parse("daylight://search"))))
        assertNull(start(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "Read this")))
        assertEquals("capture", planner.modal)
        ui.runOnIdle { planner.dismiss() }
        choose("Open Daylight on", "Track")
        tap("Undo")
        assertEquals("plan", prefs.openingTab)
        choose("Open Daylight on", "Today")
        assertNull(start(Intent(Intent.ACTION_MAIN)))
    }

    @Test fun sectionsMoveWithButtonsAndWithAFinger() {
        fill()
        show("preferences")
        press("Move Unscheduled up")
        assertEquals(listOf("next", "routine", "overdue", "missed", "allDay", "unscheduled", "timeline"), prefs.sections.map { it.id })
        find(hasContentDescription("Move Now and next up")).assertIsNotEnabled()
        // The grip, from the second-last place to the one of All day.
        val from = find(hasTestTag("section-grip-unscheduled")).performScrollTo().fetchSemanticsNode().boundsInRoot
        val to = find(hasTestTag("section-grip-allDay")).fetchSemanticsNode().boundsInRoot
        find(hasTestTag("section-grip-unscheduled")).performTouchInput {
            down(center); advanceEventTime(700); moveBy(Offset(0f, -10f)); moveBy(Offset(0f, to.center.y - from.center.y + 10f)); up()
        }
        ui.waitForIdle()
        assertEquals(listOf("next", "routine", "overdue", "missed", "unscheduled", "allDay", "timeline"), prefs.sections.map { it.id })
        planner.open("today"); follow()
        assertTrue(top(hasText("Unscheduled · ", substring = true)) < top(hasText("All day · ", substring = true)))
        assertTrue(top(hasText("Overdue", substring = true) and hasClickAction()) < top(hasText("Unscheduled · ", substring = true)))
        back()
        tap("Usual order")
        assertEquals(AppPreferences.sections, prefs.sections.map { it.id })
    }

    @Test fun aSectionFoldsOnTodayAndStaysSo() {
        fill()
        show("today")
        seen("Someday")
        // Nothing was chosen, so nothing shows that it could be.
        assertEquals(0, count("Timeline"))
        find(hasText("Unscheduled · ", substring = true) and hasClickAction()).assert(hasStateDescription("Expanded")).performClick()
        gone("Someday")
        find(hasText("Unscheduled · ", substring = true) and hasStateDescription("Collapsed"))
        assertEquals(true, prefs.sections.first { it.id == "unscheduled" }.collapsed)
        find(hasText("Overdue", substring = true) and hasStateDescription("Expanded")).performClick()
        gone("Late essay")
        // Again on a new screen, and in Preferences.
        planner.open("preferences"); follow()
        find(hasText("Unscheduled") and hasText("Collapsed"))
        find(hasText("Overdue") and hasText("Collapsed"))
        choose("Timeline", "Collapsed")
        planner.open("today"); follow()
        seen("Pay rent due")
        assertEquals(0, count("Someday")); assertEquals(0, count("Late essay")); assertEquals(0, count("Jump to now"))
        find(hasText("Timeline") and hasStateDescription("Collapsed")).performClick()
        seen("Jump to now")
        find(hasText("Timeline") and hasStateDescription("Expanded"))
        // The Plan page shows the whole day, whatever was folded on Today.
        planner.selectedDate = planner.today
        planner.open("plan"); follow()
        seen("Someday")
    }

    @Test fun anOldFoldIsKeptAndFollowsTheNewSetting() {
        planner.app.getSharedPreferences("today", 0).edit().putBoolean("overdueExpanded", false).commit()
        fill()
        show("today")
        find(hasText("Overdue", substring = true) and hasStateDescription("Collapsed")).performClick()
        seen("Late essay")
        assertEquals(false, prefs.sections.first { it.id == "overdue" }.collapsed)
        assertFalse(planner.app.getSharedPreferences("today", 0).contains("overdueExpanded"))
    }

    @Test fun hoursAreSetAndUndone() {
        fill()
        show("preferences")
        switch("Working hours").assertIsOff().performClick(); follow()
        assertEquals(WorkHours("09:00", "18:00"), prefs.workHours)
        switch("Sleeping hours").assertIsOff().performClick(); follow()
        assertEquals(SleepHours("23:00", "07:00"), prefs.sleepHours)
        // The timeline covers the hours awake.
        planner.open("today"); follow()
        find(hasScrollToNodeAction()).performScrollToNode(hasTestTag("hour-7")); find(hasTestTag("hour-22"), true)
        assertEquals(0, ui.onAllNodesWithTag("hour-23").fetchSemanticsNodes().size)
        back()
        tap("Undo")
        assertNull(prefs.sleepHours)
        switch("Sleeping hours").assertIsOff()
    }

    @Test fun routinesAreForWeekdaysAndWeekendsApart() {
        show("preferences")
        switch("Weekend mornings").performClick(); follow()
        assertEquals(Routine(morning = true), prefs.weekend); assertEquals(Routine(), prefs.weekday)
        assertFalse(planner.routine(MORNING))
        switch("Weekday mornings").performClick(); follow()
        assertTrue(planner.routine(MORNING))
        switch("Weekend mornings").performClick(); follow()
        assertEquals(Routine(), prefs.weekend); assertTrue(planner.routine(MORNING))
        planner.open("settings"); follow()
        seen("Weekdays only")
    }

    @Test fun theOldRoutineSettingMovesOnce() {
        val old = planner.app.getSharedPreferences("today", 0)
        old.edit().putBoolean(MORNING, true).putBoolean(EVENING, false).commit()
        val next = Planner(planner.app, store)
        assertEquals(Routine(morning = true), prefs.weekday); assertEquals(Routine(morning = true), prefs.weekend)
        assertTrue(next.routine(MORNING)); assertFalse(next.routine(EVENING))
        assertFalse(old.contains(MORNING) || old.contains(EVENING))
        // Turned off later, it stays off.
        next.setRoutine(MORNING, false)
        assertFalse(Planner(planner.app, store).routine(MORNING))
    }

    @Test fun bothSwipesCanBeChosenAndTheirPreviewSaysWhatHappens() {
        val essay = save(CreateTask("Essay"))
        show("preferences")
        seen("A longer swipe right completes it")
        choose("Swipe right", "Delete"); choose("Swipe left", "Complete")
        assertEquals("delete" to "complete", prefs.swipeRight to prefs.swipeLeft)
        find(hasTestTag("swipe-preview"), true)
        seen("Moves the task to Recently Deleted. You can undo it.")
        assertEquals(0, count("A longer swipe right completes it"))
        planner.open("inbox"); follow()
        seen("Swipe right to delete · left to complete")
        val row = hasText("Essay") and hasClickAction()
        find(row).performTouchInput { swipe(centerLeft, centerLeft + Offset(100f, 0f)) }; follow()
        assertNull(planner.item(essay))
        tap("Undo")
        assertNotNull(planner.item(essay))
        find(row).performTouchInput { swipe(centerRight, centerRight - Offset(100f, 0f)) }; follow()
        assertTrue(planner.item(essay)!!.done)
    }

    @Test fun noSwipeDoesNothingAndARepeatIsStillSkipped() {
        val essay = save(CreateTask("Essay"))
        save(CreateTask("Yoga", block = WorkBlock(date = today, time = "18:00", durationMin = 30), repeatRule = RepeatRule("daily", today)))
        store.saveAppPreferences("""{"swipeRight":"none","swipeLeft":"none"}"""); planner.refresh()
        show("inbox")
        assertEquals(0, count("Swipe right"))
        for (way in listOf(150f, -150f)) find(hasText("Essay") and hasClickAction()).performTouchInput { swipe(center, center + Offset(way, 0f)) }
        ui.waitForIdle()
        assertNull(planner.notice); assertNull(planner.modal); assertFalse(planner.item(essay)!!.done)
        find(hasText("Yoga") and hasClickAction()).performTouchInput { swipe(centerRight, centerRight - Offset(170f, 0f)) }; follow()
        assertEquals("Occurrence skipped", planner.notice)
        // Without a swipe, every action is in the menu of the row.
        find(hasText("Essay") and hasClickAction()).performTouchInput { longClick() }
        for (action in listOf("File or nest", WORK_ON_IT, "Delete")) find(hasText(action) and hasClickAction())
    }

    @Test fun compactRowsAreTighterAndStillFullTargets() {
        for (i in 1..4) save(CreateTask("Task $i"))
        show("preferences")
        planner.open("inbox"); follow()
        fun pitch() = kotlin.math.abs(top(hasText("Task 2") and hasClickAction()) - top(hasText("Task 1") and hasClickAction()))
        val roomy = pitch()
        back()
        choose("Rows", "Compact")
        assertEquals("compact", prefs.density)
        planner.open("inbox"); follow()
        val tight = pitch()
        assertTrue("$tight against $roomy", tight < roomy && tight >= 48f)
        find(hasContentDescription("Complete Task 1")).assertTouchHeightIsEqualTo(androidx.compose.ui.unit.Dp(48f))
        find(hasText("Task 1") and hasClickAction()).assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f))
    }

    @Test fun nothingIsCutOffInCompactLargeText() {
        save(CreateTask("Prepare the long presentation about renewable energy for the seminar", deadline = Deadline(today, "18:00"), priority = "high"))
        store.saveAppPreferences("""{"density":"compact"}"""); planner.refresh()
        show("inbox", 2f)
        val title = find(hasText("Prepare the long", substring = true), true).fetchSemanticsNode()
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        title.config.getOrNull(SemanticsActions.GetTextLayoutResult)!!.action!!(layouts)
        assertFalse(layouts.single().hasVisualOverflow)
    }
}
