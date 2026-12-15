package com.parvg.daylight.alerts

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.parvg.daylight.MainActivity
import daylight.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.format.DateTimeFormatter

@RunWith(AndroidJUnit4::class)
class PlanningAndDetailTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun loaded(label: String) {
        ui.waitUntil(15_000L) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun planSwitchesPeriodsAndSavesARollingRange() {
        val model = ui.activity.model
        val name = "Week ${System.nanoTime()}"
        val date = model.today
        ui.runOnIdle { model.selectedDate = date; model.open("plan") }
        try {
            loaded("Week")
            ui.onNodeWithText("Week").assertIsSelected()
            ui.onNodeWithContentDescription("Next Week").performClick()
            ui.runOnIdle { assertEquals(date.plusWeeks(1), model.selectedDate) }
            ui.onNodeWithText("Day").performClick().assertIsSelected()
            ui.onNodeWithText(date.plusWeeks(1).format(DateTimeFormatter.ofPattern("EEE d MMM"))).assertExists()
            ui.onNodeWithText("Month").performClick().assertIsSelected()
            loaded("Open day")
            ui.onNodeWithText("Open day").performScrollTo().performClick()
            ui.onNodeWithText("Day").assertIsSelected()
            ui.onNodeWithText("Custom").performClick().assertIsSelected()
            loaded("Next 7 days")
            ui.onNodeWithText("Next 7 days").performScrollTo().performClick()
            loaded("Save range")
            ui.onNodeWithText("Save range").performScrollTo().performClick()
            ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(name)
            ui.onNode(hasText("Save") and hasAnyAncestor(isDialog())).performClick()
            ui.runOnIdle {
                val range = model.state.ranges.single { it.name == name }
                assertEquals(7, range.rollingDays)
                assertNull(range.start)
                assertNull(range.end)
            }
        } finally {
            ui.runOnIdle {
                model.state.ranges.firstOrNull { it.name == name }?.let { model.send(DeleteRange(it.id)) }
                model.selectedDate = date
                model.open("today")
            }
        }
    }

    @Test fun detailEditsTheChosenOccurrenceInsteadOfTheNextOne() {
        val model = ui.activity.model
        val start = model.today.plusDays(1)
        val chosen = start.plusDays(2)
        val id = ui.runOnIdle {
            assertTrue(model.send(CreateTask("Recurring ${System.nanoTime()}",
                repeatRule = RepeatRule("daily", start.toString(), count = 6))))
            val id = requireNotNull(model.lastId)
            model.nextId = "$id@$chosen"
            model.open("task/$id")
            id
        }
        try {
            loaded("Skip this one")
            ui.onNodeWithText("Skip this one").performScrollTo().performClick()
            ui.runOnIdle {
                assertEquals("skipped", model.store.occurrence(id, "$id@$chosen")?.status)
                assertEquals("open", model.store.occurrence(id, "$id@$start")?.status)
                assertEquals("$id@$start", model.item(id)?.nextOccurrenceId)
            }
            ui.onNodeWithText("Pause series").performScrollTo().performClick()
            ui.onNodeWithText("Resume series").performScrollTo().performClick()
            // The horizontal priority strip is nested inside the vertical detail page.
            // Scroll the section just after it into view, then reveal the rightmost chip.
            ui.onNodeWithText("STEPS").performScrollTo()
            ui.onNodeWithText("High").performScrollTo().assertIsDisplayed().performClick()
            ui.waitUntil(5_000) { model.item(id)?.priority == "high" }
            ui.runOnIdle {
                val persisted = codec.decodeFromString<Snapshot>(model.store.snapshot()).tasks.single { it.id == id }
                assertEquals("high", persisted.priority)
            }
            ui.onNodeWithContentDescription("Task title").performScrollTo().performTextReplacement("Changed series title")
            ui.onNodeWithText("Done").performClick()
            ui.runOnIdle {
                val persisted = codec.decodeFromString<Snapshot>(model.store.snapshot()).tasks.single { it.id == id }
                assertEquals("Changed series title", persisted.title)
                assertEquals("high", persisted.priority)
                assertEquals(persisted.title, model.item(id)?.title)
                assertEquals(persisted.priority, model.item(id)?.priority)
                assertFalse(model.item(id)!!.repeatRule!!.pauses.any { it.end == null })
            }
        } finally {
            ui.runOnIdle {
                model.dismiss()
                model.send(DeleteTasks(listOf(id)))
                model.send(DeleteNow(id, true))
                model.open("today")
            }
        }
    }
}
