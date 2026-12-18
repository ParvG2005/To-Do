package com.parvg.daylight

import android.app.Application
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewModelScope
import com.parvg.daylight.local.LocalFlash
import daylight.core.Environment
import daylight.store.*
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Daylight Local's assistant window and Settings against a fake on-device backend (no model, no network). */
@RunWith(RobolectricTestRunner::class)
// A phone-sized screen, so the sheet has the room it has on a device.
@Config(sdk = [37], application = Application::class, qualifiers = "w411dp-h891dp")
class AssistantLocalUiTest {
    @get:Rule val ui = createComposeRule()

    /** A local model; when [broken] every call fails as if it could not load. Counts calls. */
    private class FakeLocal(@Volatile var broken: Boolean = false) : AssistantBackend {
        override val local get() = true
        @Volatile var calls = 0
        private fun call() {
            calls++
            if (broken) throw AssistantBackendException(AssistantBackendError.UNAVAILABLE)
        }
        override fun available(tier: AssistantTier): Boolean { call(); return tier == AssistantTier.FLASH }
        override fun count(tier: AssistantTier, prompt: String): Int { call(); return prompt.length / 4 }
        override fun generate(tier: AssistantTier, prompt: String, grammar: String, onDelta: (String) -> Unit): String {
            call(); throw AssistantBackendException(AssistantBackendError.FAILED)
        }
    }

    private lateinit var model: Planner
    private val backend = FakeLocal()

    @Before fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        model = Planner(app, openTestStore(app, Environment()))
        model.assistant.client = AssistantClient(model.store, backend)
    }

    @After fun tearDown() {
        if (::model.isInitialized) model.viewModelScope.cancel()
    }

    private fun openWindow() {
        model.sheet("assistant")
        ui.setContent { DaylightTheme("light") { AssistantWindow(model) } }
        ui.waitForIdle()
    }

    private fun send(request: String) {
        ui.onNodeWithTag("assistant-request").performTextReplacement(request)
        ui.onNodeWithContentDescription("Send request").performClick()
    }

    /** Robolectric's main looper is paused: results coming back from Dispatchers.IO need it idled to land. */
    private fun await(condition: () -> Boolean) = ui.waitUntil(10_000) { ShadowLooper.idleMainLooper(); condition() }

    private fun awaitPreview() = await { model.assistant.pending != null && !model.assistant.busy }

    @Test fun assistantIsOnForTestersWithoutTheDemo() {
        assumeTrue(BuildConfig.ASSISTANT_FOR_TESTERS)
        assertTrue(model.pro.assistantEnabled)
        assertFalse(model.pro.active)
    }

    @Test fun windowShowsFlashOnThisDeviceAndNoPicker() {
        openWindow()
        ui.onNodeWithText("Flash · on this device".keepPhrases()).assertIsDisplayed()
        ui.onNodeWithTag("assistant-tier").assertDoesNotExist()
        ui.onNodeWithContentDescription("Assistant model").assertDoesNotExist()
        ui.onNodeWithTag("assistant-tier-think").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(AssistantTier.FLASH, model.store.assistantTier)
            assertEquals(AssistantModel.SMALL.requestLimit, model.assistant.limit)
        }
        // No model file has been added: the window asks for it and offers the file picker.
        assertEquals(LocalFlash.Setup.NeedsFile, model.assistant.flash.setup.value)
        ui.onNodeWithTag("assistant-flash-status").assertIsDisplayed()
        ui.onNodeWithTag("assistant-flash-choose").assertIsDisplayed()
    }

    @Test fun requestsGoStraightToTheLocalModelWithNoPrivacyNotice() {
        openWindow()
        send("Add Pack ribbons")
        awaitPreview()
        ui.onNodeWithTag("assistant-privacy").assertDoesNotExist()
        assertTrue(backend.calls > 0)
        ui.runOnIdle { assertFalse(model.store.assistantServerConsent) }
    }

    @Test fun modelThatCannotRunFallsBackWithTheNotice() {
        openWindow()
        send("Add Pack ribbons")
        awaitPreview()
        // The fake generation fails: the rule parser answers and the window says so.
        ui.onNodeWithTag("assistant-notice").assertIsDisplayed()
        ui.onNodeWithText(AssistantClient.MODEL_UNAVAILABLE.keepPhrases()).assertIsDisplayed()
        ui.onNodeWithTag("assistant-confirm").assertExists()
        backend.broken = true
        ui.runOnIdle { model.assistant.clear() }
        send("Add Print labels")
        awaitPreview()
        ui.onNodeWithText(AssistantClient.MODEL_UNAVAILABLE.keepPhrases()).assertIsDisplayed()
    }

    @Test fun ruleParserOnlyShowsNoNotice() {
        model.assistant.client = null
        openWindow()
        send("Add Pack ribbons")
        awaitPreview()
        ui.onNodeWithTag("assistant-notice").assertDoesNotExist()
    }

    @Test fun followUpPromptCarriesTheLastExchange() {
        // The window's own ask path: a clarify, then the answer to it. The second prompt must show the first turn.
        val prompts = mutableListOf<String>()
        val clarify = """{"commands":[],"message":"Which date and time should I use for the reminder?","outcome":"clarify","requiresConfirmation":false}"""
        model.assistant.client = AssistantClient(model.store, object : AssistantBackend {
            override val local get() = true
            override fun available(tier: AssistantTier) = true
            override fun count(tier: AssistantTier, prompt: String) = prompt.length / 4
            override fun generate(tier: AssistantTier, prompt: String, grammar: String, onDelta: (String) -> Unit): String {
                prompts += prompt
                return clarify
            }
        })
        openWindow()
        send("set remainder for water after 4hr")
        awaitPreview()
        send("today 5pm")
        awaitPreview()
        assertEquals(2, prompts.size)
        assertFalse(prompts[0].contains("\"conversation\""))
        assertTrue(prompts[1].contains(
            """"conversation":[{"message":"Which date and time should I use for the reminder?","outcome":"clarify","request":"set remainder for water after 4hr"}]"""))
        assertTrue(prompts[1].contains(""""request":"today 5pm""""))
    }

    @Test fun settingsHaveNoServerSwitch() {
        ui.setContent { DaylightTheme("light") { SettingsScreen(model, "settings") } }
        ui.onNodeWithTag("assistant-local").performScrollTo().assertIsDisplayed()
        ui.onNodeWithTag("assistant-server-switch").assertDoesNotExist()
        ui.onNodeWithText("Use Daylight server").assertDoesNotExist()
        ui.onNodeWithText("Assistant server not configured").assertDoesNotExist()
        ui.onNodeWithTag("assistant-tier").assertDoesNotExist()
    }
}
