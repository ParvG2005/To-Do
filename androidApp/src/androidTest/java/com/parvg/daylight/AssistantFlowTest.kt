package com.parvg.daylight

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.app.UiModeManager
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.test.platform.app.InstrumentationRegistry
import daylight.core.*
import daylight.store.openTestStore
import java.io.File
import kotlinx.coroutines.cancel
import androidx.lifecycle.viewModelScope
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AssistantFlowTest {
    val ui = createAndroidComposeRule<ComponentActivity>()

    // AppShell's SyncAppearance applies the store's appearance as the app-wide night mode. The fresh
    // test store says "system", but an earlier test (PlannerFlowTest's theme pass) or real use can leave
    // Light or Dark applied. Switching it then recreates this bare host activity, which drops the content
    // ui.setContent installed, so apply the same mode before the activity launches.
    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(UiModeManager::class.java)
                .setApplicationNightMode(UiModeManager.MODE_NIGHT_AUTO)
        }
    }).around(ui)

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("screenshots") != "true") return
        ui.waitForIdle()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.waitForIdle(300, 4000)
        val image = automation.takeScreenshot()
        File(ui.activity.cacheDir, "assistant-$name.png").outputStream().use {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        image.recycle()
    }

    @Test fun previewDoesNotWriteUntilConfirmAndUndoRevertsTheBatch() {
        val app = ui.activity.application
        val m = ui.runOnUiThread { Planner(app, openTestStore(app, Environment())) }
        assertEquals("system", m.state.settings.appearance) // matches MODE_NIGHT_AUTO applied above
        val appearance = InstrumentationRegistry.getArguments().getString("appearance", "light")
        ui.setContent { DaylightTheme(appearance) { AppShell(m) } }
        val first = "Pack ribbons"
        val second = "Print labels"
        val preferences = app.getSharedPreferences("assistant", 0)
        val prior = preferences.all
        try {
            ui.runOnIdle {
                // This flow checks the window itself, so keep every request on the device parser: no privacy
                // notice and no server, whatever this build is configured with (AssistantServerUiTest covers those).
                m.assistant.setServer(false)
                if (m.pro.active) m.pro.deactivate(lapsed = false)
                m.pro.setHidden(false)
                m.open("pro")
            }
            ui.waitUntil(10_000) { m.route == "pro" }
            capture("pro")
            ui.onNodeWithText("Terms").performScrollTo().performClick()
            ui.onNodeWithText("Done").performClick()
            ui.onNodeWithText("Privacy").performScrollTo().performClick()
            ui.onNodeWithText("Done").performClick()
            ui.onNodeWithText("Monthly").performScrollTo().performClick()
            ui.onNodeWithText("Start Pro · $1.99 / month").performScrollTo().performClick()
            ui.onNodeWithText("Start demo").performClick()
            ui.onNodeWithText("Clear demo access").performScrollTo().performClick()
            ui.onNodeWithText("Restore Purchases").performScrollTo().performClick()
            ui.onNodeWithText("Pro demo restored.").assertExists()
            ui.onNodeWithContentDescription("Back").performClick()
            ui.waitUntil(10_000) { m.route == "today" }
            capture("orb")
            val orb = ui.onNodeWithTag("assistant-orb").fetchSemanticsNode().boundsInRoot
            for (action in listOf("Capture your first task", "Capture…")) {
                assertFalse(orb.overlaps(ui.onNodeWithText(action).fetchSemanticsNode().boundsInRoot))
            }
            ui.onNodeWithTag("assistant-orb").performClick()
            fun submit(request: String) {
                ui.onNodeWithTag("assistant-request").performTextReplacement(request)
                ui.awaitKeyboardSettled("assistant-window") // the keyboard rises for the focused field
                ui.onNodeWithContentDescription("Send request").performClick()
                ui.waitUntil(10_000) { m.assistant.pending != null && !m.assistant.busy }
                ui.awaitKeyboardSettled("assistant-window") // and falls again once the request is sent
            }
            submit("Add $first and add $second")
            ui.onNodeWithText("Confirm 2 changes").assertExists()
            capture("changes")
            ui.runOnIdle { assertTrue(m.visible.none { it.title == first || it.title == second }) }
            ui.onNodeWithTag("assistant-drop-1").performScrollTo().performClick()
            ui.waitUntil(10_000) { m.assistant.pending?.cards?.size == 1 }
            ui.onNodeWithText("Confirm 1 change").assertExists()
            ui.onNodeWithText("Cancel").performClick()
            ui.runOnIdle { assertTrue(m.visible.none { it.title == first || it.title == second }) }
            ui.onNodeWithTag("assistant-orb").performClick()
            submit("Add $first and add $second")
            ui.onNodeWithTag("assistant-confirm").performClick()
            ui.runOnIdle {
                assertEquals(2, m.visible.count { it.title == first || it.title == second })
            }
            ui.onNodeWithTag("assistant-orb").performClick()
            submit("Delete $first and $second")
            ui.onNodeWithText("Delete 2 tasks").assertExists()
            capture("delete")
            ui.onNodeWithText("Cancel").performClick()
            ui.runOnIdle {
                assertEquals(2, m.visible.count { it.title == first || it.title == second })
            }
            ui.onNodeWithTag("assistant-orb").performClick()
            submit("Delete \"$first\", not \"$second\".")
            ui.onNodeWithText("Delete 1 task").assertExists()
            ui.onNodeWithTag("assistant-confirm").performClick()
            ui.runOnIdle {
                assertTrue(m.visible.none { it.title == first })
                assertEquals(1, m.visible.count { it.title == second })
                assertTrue(m.send(Undo))
                assertEquals(2, m.visible.count { it.title == first || it.title == second })
                assertTrue(m.send(Undo))
                assertTrue(m.visible.none { it.title == first || it.title == second })
            }
            ui.onNodeWithTag("assistant-orb").performClick()
            submit("What should I take for this headache?")
            ui.onNodeWithText("I can't give medical advice", substring = true).assertExists()
            ui.onNodeWithTag("assistant-confirm").assertDoesNotExist()
            capture("refusal")
            ui.onNodeWithContentDescription("Close Assistant").performClick()
            ui.runOnIdle { m.pro.deactivate(lapsed = true); m.pro.restore() }
            ui.onNodeWithTag("assistant-orb").assertDoesNotExist()
        } finally {
            ui.runOnIdle {
                m.dismiss()
                preferences.edit().apply {
                    for (key in listOf("hidden", "demo-active", "demo-plan")) {
                        when (val value = prior[key]) {
                            is Boolean -> putBoolean(key, value)
                            is String -> putString(key, value)
                            else -> remove(key)
                        }
                    }
                }.apply()
                m.viewModelScope.cancel()
            }
        }
    }
}
