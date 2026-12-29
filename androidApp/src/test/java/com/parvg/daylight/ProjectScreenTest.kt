package com.parvg.daylight

import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import daylight.core.*
import daylight.store.*
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*

/** A project of five levels on its own page, and what waits on what. Now is Wednesday 16 Dec 2026, 10:29. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w411dp-h1200dp-mdpi")
class ProjectScreenTest : ScreenTest("2026-12-16T10:29:00Z") {
    private lateinit var root: String
    private fun named(title: String) = planner.state.tasks.single { it.title == title && it.deletedAt == null }.id
    private fun step(title: String, parent: String) = save(CreateTask(title, parentId = if (parent == "Placement") root else named(parent)))
    private fun project(hide: Boolean = false): ProjectView = codec.decodeFromJsonElement(store.project(root, hide).reply().getValue("project"))
    private fun tree() = project().rows.map { "${it.depth} " + planner.item(it.id)!!.title }
    private fun line(title: String) = find(hasText(title) and hasClickAction() and !isDialog())
    private fun top(title: String) = line(title).fetchSemanticsNode().boundsInRoot.top
    private fun level(title: String) = line(title).fetchSemanticsNode().config[SemanticsProperties.StateDescription]
    private fun hold(title: String) { line(title).performTouchInput { longClick() }; ui.waitForIdle() }
    private fun option(title: String, name: String) { hold(title); find(hasText(name) and hasClickAction() and hasAnyAncestor(isPopup())).performScrollTo().performClick(); follow() }
    private fun choose(title: String) { find(hasText(title) and hasClickAction() and hasAnyAncestor(isDialog())).performClick(); ui.waitForIdle() }
    /** What a screen reader offers for a row, without touching it. */
    private fun reader(title: String) = line(title).fetchSemanticsNode().config[SemanticsActions.CustomActions]

    /** Placement: Aptitude (Arithmetic (Percentages (Set A, Set B), Ratios), Reasoning), Interviews (Mock one). */
    private fun placement() {
        root = save(CreateTask("Placement"))
        for ((title, parent) in listOf("Aptitude" to "Placement", "Interviews" to "Placement", "Arithmetic" to "Aptitude", "Reasoning" to "Aptitude",
            "Percentages" to "Arithmetic", "Ratios" to "Arithmetic", "Set A" to "Percentages", "Set B" to "Percentages", "Mock one" to "Interviews")) step(title, parent)
    }

    @Test fun aTaskOpensItsProjectAndAStepShowsTheWayBack() {
        placement()
        show("task/$root")
        reach(hasText("Open project")); tap("Open project")
        assertEquals("project/$root", pages.last())
        for (title in listOf("Aptitude", "Percentages", "Set B", "Mock one")) seen(title)
        assertEquals("Level 4, 0 of 1 complete", level("Set B"))
        option("Percentages", "Show only this branch")
        assertEquals("project/" + named("Percentages"), pages.last())
        seen("Set A"); gone("Mock one"); gone("Ratios")
        // Each parent on the way is a button.
        for (title in listOf("Placement", "Aptitude", "Arithmetic")) find(hasText(title) and hasClickAction() and hasAnyAncestor(hasTestTag("path")))
        find(hasText("Aptitude") and hasClickAction() and hasAnyAncestor(hasTestTag("path"))).performClick(); follow()
        assertEquals("project/" + named("Aptitude"), pages.last())
        seen("Reasoning"); seen("Ratios")
        // The page of a step has the same way back.
        ui.runOnIdle { planner.open("task/" + named("Set A")) }; follow()
        find(hasText("Percentages") and hasClickAction() and hasAnyAncestor(hasTestTag("path"))).performClick(); follow()
        assertEquals("project/" + named("Percentages"), pages.last())
    }

    @Test fun stepsAreAddedInPlaceAtEveryLevel() {
        placement()
        show("project/$root")
        option("Set A", "Add step")
        val field = find(hasSetTextAction() and hasContentDescription("New step in Set A"))
        field.performTextInput("Question 1"); field.performImeAction(); ui.waitForIdle()
        // The box stays for the next one.
        val next = find(hasSetTextAction() and hasContentDescription("New step in Set A"))
        next.performTextInput("Question 2"); next.performImeAction(); ui.waitForIdle()
        assertEquals(listOf("5 Question 1", "5 Question 2"), tree().filter { "Question" in it })
        press("Stop adding steps")
        tap("Add step")
        val last = find(hasSetTextAction() and hasContentDescription("New step in Placement"))
        last.performTextInput("Offer letter"); last.performImeAction(); ui.waitForIdle()
        assertEquals("1 Offer letter", tree().last())
    }

    @Test fun finishedStepsHideAndSayHowMany() {
        placement()
        done(named("Percentages"))
        show("project/$root")
        seen("Set A")
        tap("Hide 3 completed")
        gone("Set A"); gone("Percentages")
        seen("Ratios")
        tap("Show 3 completed")
        seen("Set A")
    }

    @Test fun branchesFoldAndTheirPlaceIsKept() {
        placement()
        show("today")
        ui.runOnIdle { planner.open("project/$root") }; follow()
        tap("Collapse all")
        seen("Aptitude"); gone("Arithmetic"); gone("Mock one")
        press("Show steps of Aptitude")
        seen("Arithmetic"); gone("Percentages")
        // Away and back, and also when the page is opened again from the start.
        line("Aptitude").performClick(); follow(); back()
        seen("Arithmetic"); gone("Percentages")
        back()
        ui.runOnIdle { planner.open("project/$root") }; follow()
        seen("Arithmetic"); gone("Percentages")
        tap("Expand all")
        seen("Set B"); seen("Mock one")
    }

    @Test fun stepsMoveFromTheMenu() {
        placement()
        show("project/$root")
        option("Reasoning", "Move up")
        assertTrue(tree().indexOf("2 Reasoning") < tree().indexOf("2 Arithmetic"))
        tap("Undo")
        assertTrue(tree().indexOf("2 Reasoning") > tree().indexOf("2 Arithmetic"))
        option("Reasoning", "Move into “Arithmetic”")
        assertTrue("3 Reasoning" in tree())
        option("Reasoning", "Move out of “Arithmetic”")
        assertTrue("2 Reasoning" in tree())
        option("Set A", "Move down")
        assertTrue(tree().indexOf("4 Set A") > tree().indexOf("4 Set B"))
        // Beside or inside any other step.
        option("Mock one", "Move to…")
        choose("Percentages")
        tap("Before “Percentages”")
        assertEquals(listOf("3 Mock one", "3 Percentages"), tree().filter { "Mock" in it || "Perc" in it })
        option("Mock one", "Move to…")
        assertEquals(0, ui.onAllNodes(hasText("Mock one") and hasClickAction() and hasAnyAncestor(isDialog())).fetchSemanticsNodes().size)
        choose("Interviews")
        tap("Inside “Interviews”")
        assertEquals("2 Mock one", tree().last())
    }

    @Test fun aScreenReaderEditsReordersAndFoldsWithoutTouch() {
        placement()
        show("project/$root")
        fun act(title: String, name: String) { ui.runOnUiThread { reader(title).single { it.label == name }.action() }; follow() }
        act("Set A", "Move down")
        assertTrue(tree().indexOf("4 Set A") > tree().indexOf("4 Set B"))
        act("Set A", "Move out of “Percentages”")
        ui.waitUntil(8000L) { level("Set A") == "Level 3, 0 of 1 complete" }
        act("Set A", "Add step")
        find(hasSetTextAction() and hasContentDescription("New step in Set A"))
        act("Interviews", "Show only this branch")
        assertEquals("project/" + named("Interviews"), pages.last())
        back()
        // Folding says what it did, and its button names the step.
        val fold = find(hasContentDescription("Hide steps of Arithmetic"))
        assertEquals("Expanded", fold.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        fold.performClick(); ui.waitForIdle()
        assertEquals("Collapsed", find(hasContentDescription("Show steps of Arithmetic")).fetchSemanticsNode().config[SemanticsProperties.StateDescription])
    }

    /** A second action can come while the page still shows the step at its old place. */
    @Test fun twoQuickMovesOfAStepBothCount() {
        placement()
        step("Set C", "Percentages")
        show("project/$root")
        seen("Set C")
        whileReading {
            repeat(2) { ui.runOnUiThread { reader("Set A").single { it.label == "Move down" }.action() }; ui.waitForIdle() }
        }
        assertEquals(listOf("4 Set B", "4 Set C", "4 Set A"), tree().filter { "Set" in it })
    }

    @Test fun draggingMovesBesideIntoAndOutButASwipeNever() {
        placement()
        show("project/$root")
        fun drag(title: String, to: String, x: Float = 0f) {
            val by = top(to) - top(title)
            find(hasTestTag("grip-" + named(title)), true).performTouchInput { down(center); advanceEventTime(800); for (i in 1..8) moveBy(Offset(x / 8, by / 8)); up() }
            ui.waitForIdle()
        }
        seen("Set B")
        drag("Set A", "Set B")
        assertTrue(tree().indexOf("4 Set A") > tree().indexOf("4 Set B"))
        drag("Ratios", "Reasoning", 60f)
        ui.waitUntil(8000) { "3 Ratios" in tree() && planner.item(named("Ratios"))!!.parentId == named("Reasoning") }
        val before = tree()
        line("Reasoning").performTouchInput { swipeRight(startX = left + 5, endX = left + 90) }; ui.waitForIdle()
        ui.runOnIdle { planner.dismiss() }
        assertEquals(before, tree())
    }

    /** The grip is at the end of the row, so a drag to the right has only the margin of the screen to do it in. */
    @Test fun aStepGoesInsideWithTheRoomBesideItsGrip() {
        placement()
        show("project/$root")
        val grip = find(hasTestTag("grip-" + named("Ratios")), true)
        val by = top("Reasoning") - top("Ratios")
        grip.performTouchInput { down(center); advanceEventTime(800); for (i in 1..8) moveBy(Offset(24.dp.toPx() / 8, by / 8)); up() }
        ui.waitForIdle()
        ui.waitUntil(8000) { planner.item(named("Ratios"))!!.parentId == named("Reasoning") }
    }

    @Test fun aProjectOfPrivateClosesWhenItLocks() {
        unlock()
        val secret = save(CreateList("Therapy", isPrivate = true))
        root = save(CreateTask("Plan", listId = secret)); step("Session", "Placement")
        assertTrue(planner.routeIsPrivate("project/$root"))
        val open = save(CreateTask("Trip"))
        assertFalse(planner.routeIsPrivate("project/$open"))
        show("project/$root")
        seen("Session")
        ui.runOnIdle { planner.lock() }; follow()
        assertEquals("today", pages.last())
        gone("Session")
    }

    // ---- Prerequisites

    @Test fun thePrerequisiteComesBeforeCompletingAnyway() {
        val flour = save(CreateTask("Buy flour"))
        val bake = save(CreateTask("Bake", prerequisites = listOf("Buy flour")))
        show("inbox")
        ui.runOnIdle { planner.toggle(listOf(bake), true) }
        ui.waitForIdle()
        fun y(text: String) = find(hasText(text) and hasClickAction() and hasAnyAncestor(isDialog())).fetchSemanticsNode().positionOnScreen.y
        assertTrue(y("View prerequisite") < y("Work on prerequisite"))
        assertTrue(y("Work on prerequisite") < y("Complete anyway"))
        tap("Work on prerequisite")
        assertFalse(planner.item(bake)!!.done)
        assertTrue(planner.modal.orEmpty(), planner.modal!!.endsWith("/$flour"))
        ui.runOnIdle { planner.dismiss(); planner.toggle(listOf(bake), true) }
        tap("View prerequisite")
        assertEquals("task/$flour", pages.last())
        ui.runOnIdle { planner.toggle(listOf(bake), true) }
        tap("Complete anyway")
        assertTrue(planner.item(bake)!!.done)
    }

    @Test fun whatBecameReadyIsOneTapAway() {
        val flour = save(CreateTask("Buy flour"))
        val bake = save(CreateTask("Bake", prerequisites = listOf("Buy flour")))
        show("inbox")
        ui.runOnIdle { planner.toggle(listOf(flour), true) }
        seen("“Bake” is ready")
        tap("Open")
        assertEquals("task/$bake", pages.last())
        val oven = save(CreateTask("Fix oven"))
        for (title in listOf("Roast", "Toast", "Grill")) save(CreateTask(title, prerequisites = listOf("Fix oven")))
        ui.runOnIdle { planner.toggle(listOf(oven), true) }
        seen("3 tasks are ready")
        tap("Show")
        assertTrue(pages.last(), pages.last().startsWith("ready/"))
        seen("Ready to start")
        for (title in listOf("Roast", "Toast", "Grill")) seen(title)
        gone("Bake")
    }
}
