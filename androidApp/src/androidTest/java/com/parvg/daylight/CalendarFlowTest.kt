package com.parvg.daylight

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import daylight.core.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.time.LocalDate

/** Moving work on a real device, inside the whole app with its tabs. All of it is on a quiet day next month. */
@RunWith(AndroidJUnit4::class)
class CalendarFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val model get() = ui.activity.model
    private val made = mutableListOf<String>()
    private lateinit var day: LocalDate
    private val name = "Essay " + System.nanoTime()

    @Before fun plan() {
        day = model.today.plusDays(35)
        ui.runOnIdle {
            assertTrue(model.send(CreateTask(name, block = WorkBlock(date = day.toString(), time = "10:00", durationMin = 60),
                deadline = Deadline(day.plusDays(2).toString(), "17:00"))))
            made += model.lastId!!
            model.selectedDate = day
            model.planMode = 0
        }
        ui.onNodeWithTag("tab-plan").performClick()
        ui.waitUntil(10000) { ui.onAllNodes(card).fetchSemanticsNodes().isNotEmpty() }
    }
    @After fun clear() = ui.runOnIdle {
        model.dismiss()
        model.send(DeleteTasks(made)); made.forEach { model.send(DeleteNow(it, true)) }
        model.selectedDate = model.today
        model.planMode = 1
        model.open("today")
    }

    private val card get() = hasText(name) and hasClickAction() and hasAnyAncestor(hasTestTag("timeline"))
    private val block get() = model.item(made.single())!!.blocks.single()
    private fun top(hour: Int) = ui.onNodeWithTag("hour-$hour").fetchSemanticsNode().positionInRoot.y
    private fun lifted(from: TouchInjectionScope.() -> Offset, by: Offset) = ui.onNode(card).performTouchInput {
        down(from()); advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100); move()
        repeat(12) { moveBy(by / 12f, 20) }
    }

    @Test fun dragMovesResizesAndUndoes() {
        lifted({ center }, Offset(0f, top(12) - top(10)))
        ui.waitUntil(5000) { ui.onAllNodes(hasText("planned", substring = true) and hasAnyAncestor(hasTestTag("move-preview")), true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("10:00", block.time)
        ui.onNode(card).performTouchInput { up() }
        ui.waitUntil(5000) { block.time == "12:00" }
        assertEquals("plan", model.route)
        assertEquals(day.plusDays(2).toString(), model.item(made.single())!!.deadline!!.date)
        lifted({ Offset(centerX, height - 6f) }, Offset(0f, (top(15) - top(14)) / 2))
        ui.onNode(card).performTouchInput { up() }
        ui.waitUntil(5000) { block.durationMin == 90 }
        ui.onNodeWithText("Undo").performClick()
        ui.waitUntil(5000) { block.durationMin == 60 }
    }

    @Test fun scrollingAndSidewaysSwipesLeaveTheBlockAlone() {
        ui.onNode(card).performTouchInput { swipeLeft() }
        ui.onNode(card).performTouchInput { swipe(center, center - Offset(0f, height * 1f), 200) }
        ui.waitForIdle()
        assertEquals("10:00" to 60, block.time to block.durationMin)
        assertEquals("plan", model.route)
        assertNull(model.modal)
    }

    @Test fun menuAndScreenReaderActionsDoTheSame() {
        ui.onNode(card).performTouchInput { longClick() }
        ui.onNodeWithText("Move or change length").performClick()
        ui.onNodeWithContentDescription("15 minutes later").performClick()
        ui.onNodeWithContentDescription("Next day").performClick()
        ui.onNodeWithText("Save").performClick()
        ui.waitUntil(5000) { block.time == "10:15" && block.date == day.plusDays(1).toString() }
        ui.runOnIdle { model.selectedDate = day.plusDays(1) }
        ui.waitUntil(10000) { ui.onAllNodes(card).fetchSemanticsNodes().isNotEmpty() }
        val actions = ui.onNode(card).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        ui.runOnIdle { assertTrue(actions.single { it.label == "Move to the previous day" }.action()) }
        assertEquals(day.toString(), block.date)
    }

    @Test fun dragBetweenDaysOfTheWeek() {
        ui.runOnIdle { model.planMode = 1 }
        val pill = hasContentDescription(name, substring = true) and hasClickAction()
        ui.waitUntil(10000) { ui.onAllNodes(pill).fetchSemanticsNodes().isNotEmpty() }
        val first = planWeek(day, model.state.settings.firstWeekday)
        val other = if (day == first) day.plusDays(1) else day.minusDays(1)
        val label = other.format(java.time.format.DateTimeFormatter.ofPattern("EEE d"))
        val target = ui.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center
        val from = ui.onNode(pill).fetchSemanticsNode().boundsInRoot.center
        ui.onNode(pill).performTouchInput {
            down(center); advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100); move()
            repeat(12) { moveBy((target - from) / 12f, 20) }
        }
        ui.waitUntil(5000) { ui.onAllNodes(hasText("planned", substring = true) and hasAnyAncestor(hasTestTag("move-preview")), true).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(pill).performTouchInput { up() }
        ui.waitUntil(5000) { block.date == other.toString() }
        assertEquals("10:00", block.time)
    }
}
