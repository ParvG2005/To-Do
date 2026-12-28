package com.parvg.daylight

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextRange
import androidx.test.ext.junit.runners.AndroidJUnit4
import daylight.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlannerFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val model get() = ui.activity.model
    private fun route(expected: String) {
        val m = model
        ui.waitUntil(10000) { m.route == expected }
        ui.waitForIdle()
    }

    @Test fun navigationAndSystemBack() {
        val m = model
        for (tab in listOf("inbox", "lists", "plan", "track", "today")) {
            ui.onNodeWithTag("tab-$tab").performClick()
            route(tab)
            ui.onNodeWithTag("tab-$tab").assertIsSelected()
        }
        ui.onNodeWithTag("tab-lists").performClick()
        route("lists")
        ui.onNodeWithText("Search tasks and notes").performClick()
        route("search")
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        route("lists")
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        route("today")
        ui.onNodeWithContentDescription("Settings").performClick()
        route("settings")
        ui.runOnIdle { m.open("notifications") }
        route("notifications")
        ui.runOnIdle { m.back() }
        route("settings")
    }

    @Test fun captureRetainsDraftAcrossRecreationAndDismissal() {
        val name = "Plan picnic " + System.nanoTime()
        ui.onNodeWithText("Capture…").performClick()
        val field = ui.onNodeWithTag("capture-title")
        field.performTextInput(name)
        ui.activityRule.scenario.recreate()
        field.assertTextEquals(name)
        field.performTextInput(" soon")
        field.assertTextEquals("$name soon")
        field.performTextInputSelection(TextRange(5,11))
        ui.activityRule.scenario.recreate()
        field.performTextInput("dinner")
        val edited = name.replace("picnic", "dinner") + " soon"
        field.assertTextEquals(edited)
        ui.awaitKeyboardSettled("sheet-content")
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Discard draft?").assertIsDisplayed()
        ui.onNodeWithText("Keep editing").performClick()
        field.assertTextEquals(edited)
        ui.awaitKeyboardSettled("sheet-content")
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Discard").performClick()
        ui.onNodeWithTag("capture-title").assertDoesNotExist()
        assertTrue(model.state.tasks.none { it.title == name || it.title == edited })
    }

    @Test fun captureShowsItsMainFieldsAboveTheKeyboard() {
        ui.onNodeWithText("Capture…").performClick()
        ui.waitUntil(5000) { ui.onAllNodes(hasTestTag("capture-title") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        ui.awaitKeyboardSettled("sheet-content")
        for (name in listOf("List", "Deadline", "Work on it", "Priority", "Add")) ui.onNodeWithText(name).assertIsDisplayed()
        ui.onNodeWithText("Cancel").performClick()
    }

    @Test fun captureNestedStepAndUndoCompletion() {
        val m = model
        val title = "Make soup " + System.nanoTime()
        ui.onNodeWithText("Capture…").performClick()
        ui.onNodeWithTag("capture-title").performTextInput(title)
        ui.awaitKeyboardSettled("sheet-content")
        ui.onNodeWithText("Add").performClick()
        val id = ui.runOnIdle { m.visible.single { it.title == title }.id }
        try {
            ui.onNodeWithTag("tab-inbox").performClick()
            route("inbox")
            ui.onNodeWithText(title).performClick()
            route("task/$id")
            ui.onNodeWithText("+ Add step").performScrollTo().performClick()
            ui.onNodeWithTag("capture-title").performTextInput("Cut carrots")
            ui.awaitKeyboardSettled("sheet-content")
            ui.onNodeWithText("Add").performClick()
            ui.runOnIdle {
                val child = m.children(id).single()
                assertEquals("Cut carrots", child.title)
                assertTrue(m.send(CreateTask("Wash carrots", parentId = child.id)))
                val leaf = m.children(child.id).single()
                m.toggle(listOf(leaf.id), true)
                assertTrue(m.item(id)!!.done)
                assertTrue(m.send(Undo))
                assertFalse(m.item(id)!!.done)
            }
        } finally {
            ui.runOnIdle { m.dismiss(); m.send(DeleteTasks(listOf(id))); m.send(DeleteNow(id, true)) }
        }
    }

    @Test fun shareAndLauncherDestinations() {
        val m = model
        ui.runOnIdle { m.receive(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "Read this https://example.org/notes")) }
        ui.onNodeWithTag("capture-title").assertTextEquals("Read this")
        ui.onNodeWithText("https://example.org/notes").assertExists()
        ui.awaitKeyboardSettled("sheet-content")
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Discard").performClick()
        for (destination in listOf("search", "today", "capture")) {
            ui.runOnIdle { m.receive(Intent(Intent.ACTION_VIEW, Uri.parse("daylight://$destination"))) }
            if (destination == "capture") ui.onNodeWithTag("capture-title").assertExists() else route(destination)
        }
    }

    @Test fun everyMainRouteRendersInBothThemes() {
        val m = model
        val previous = m.state.settings.appearance
        try {
            for (appearance in listOf("light", "dark")) {
                ui.runOnIdle { m.send(Settings(appearance = appearance)) }
                ui.waitForIdle()
                for (page in listOf("inbox", "lists", "plan", "track", "today", "settings", "capacity",
                    "templates", "tags", "archive", "trash", "memory", "backup", "search", "lock",
                    "health", "notifications", "today")) {
                    ui.runOnIdle { m.open(page) }
                    route(page)
                    ui.onAllNodes(isRoot()).onFirst().assertIsDisplayed()
                }
            }
        } finally { ui.runOnIdle { m.send(Settings(appearance = previous)) } }
    }
}
