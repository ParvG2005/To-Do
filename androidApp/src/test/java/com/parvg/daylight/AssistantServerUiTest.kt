package com.parvg.daylight

import android.app.Application
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewModelScope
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

/** The hosted-assistant parts of the window and Settings, against a fake backend (no network). */
@RunWith(RobolectricTestRunner::class)
// A phone-sized screen, so the sheet has the room it has on a device.
@Config(sdk = [37], application = Application::class, qualifiers = "w411dp-h891dp")
class AssistantServerUiTest {
    @get:Rule val ui = createComposeRule()

    /** Serves [served]; when [offline] every call fails as if the server were unreachable. Counts calls. */
    private class FakeBackend(@Volatile var served: Set<AssistantTier> = setOf(AssistantTier.FLASH),
                              @Volatile var offline: Boolean = false) : AssistantBackend {
        @Volatile var calls = 0
        private fun call() {
            calls++
            if (offline) throw AssistantBackendException(AssistantBackendError.OFFLINE)
        }
        override fun available(tier: AssistantTier): Boolean { call(); return tier in served }
        override fun count(tier: AssistantTier, prompt: String): Int { call(); return prompt.length / 4 }
        override fun generate(tier: AssistantTier, prompt: String, grammar: String, onDelta: (String) -> Unit): String {
            call(); throw AssistantBackendException(AssistantBackendError.FAILED)
        }
    }

    private lateinit var model: Planner
    private val backend = FakeBackend()

    @Before fun setUp() {
        // The Pro demo, and with it the assistant, only exists in debug builds.
        assumeTrue(BuildConfig.DEBUG)
        val app = RuntimeEnvironment.getApplication()
        model = Planner(app, openTestStore(app, Environment()))
        model.pro.activate(ProPlan.MONTH)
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

    @Test fun pickerDisablesThinkUntilTheServerServesIt() {
        openWindow()
        ui.onNodeWithContentDescription("Assistant model").assertIsDisplayed()
        // No consent yet: nothing is asked, so Think is coming soon.
        ui.onNodeWithTag("assistant-tier-think").assertIsNotEnabled()
        ui.onNodeWithTag("assistant-think-soon", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithTag("assistant-tier-flash").assertIsSelected()
        assertEquals(0, backend.calls)
        // The server answers but serves only Flash.
        ui.runOnIdle { model.assistant.setServer(true) }
        await { model.assistant.availability?.reachable == true }
        ui.onNodeWithTag("assistant-tier-think").assertIsNotEnabled()
        ui.onNodeWithTag("assistant-tier-think").performClick()
        ui.runOnIdle { assertEquals(AssistantTier.FLASH, model.store.assistantTier) }
        // Unreachable server: still coming soon.
        backend.offline = true
        ui.runOnIdle { model.assistant.refreshModels() }
        await { model.assistant.availability?.reachable == false }
        ui.onNodeWithTag("assistant-tier-think").assertIsNotEnabled()
        // Once Think is served it can be picked, and the request limit follows it.
        backend.offline = false
        backend.served = AssistantTier.entries.toSet()
        ui.runOnIdle { model.assistant.refreshModels() }
        await { model.assistant.availability?.isAvailable(AssistantTier.THINK) == true }
        ui.onNodeWithTag("assistant-think-soon", useUnmergedTree = true).assertDoesNotExist()
        ui.onNodeWithTag("assistant-tier-think").assertIsEnabled().performClick()
        ui.runOnIdle {
            assertEquals(AssistantTier.THINK, model.store.assistantTier)
            assertEquals(AssistantModel.LARGE.requestLimit, model.assistant.limit)
            assertEquals(AssistantModel.LARGE, model.store.assistantModel)
        }
        ui.onNodeWithTag("assistant-tier-flash").performClick()
        ui.runOnIdle { assertEquals(AssistantModel.SMALL.requestLimit, model.assistant.limit) }
    }

    @Test fun privacyNoticeShowsOnceAndUseServerGivesConsent() {
        backend.offline = true
        openWindow()
        assertFalse(model.store.assistantServerNoticeShown)
        send("Add Pack ribbons")
        ui.onNodeWithTag("assistant-privacy").assertIsDisplayed()
        ui.onNodeWithText("Private lists, trackers and their contents are never sent.").assertIsDisplayed()
        // Nothing has left the device yet.
        assertEquals(0, backend.calls)
        assertNull(model.assistant.pending)
        ui.onNodeWithTag("assistant-privacy-server").performClick()
        awaitPreview()
        ui.onNodeWithTag("assistant-privacy").assertDoesNotExist()
        ui.runOnIdle {
            assertTrue(model.store.assistantServerConsent)
            assertTrue(model.store.assistantServerNoticeShown)
            assertTrue(model.assistant.consent)
        }
        assertTrue(backend.calls > 0)
        // The server was unreachable: the device answered and says so.
        ui.onNodeWithTag("assistant-notice").assertIsDisplayed()
        ui.onNodeWithText(AssistantClient.OFFLINE.keepPhrases()).assertIsDisplayed()
        ui.onNodeWithTag("assistant-confirm").assertExists()
        // The second request goes straight through.
        send("Add Print labels")
        awaitPreview()
        ui.onNodeWithTag("assistant-privacy").assertDoesNotExist()
        ui.onNodeWithTag("assistant-notice").assertIsDisplayed()
    }

    @Test fun keepOnDeviceSendsNothingAndShowsNoOfflineNotice() {
        openWindow()
        send("Add Pack ribbons")
        ui.onNodeWithTag("assistant-privacy-device").performClick()
        awaitPreview()
        ui.runOnIdle {
            assertFalse(model.store.assistantServerConsent)
            assertTrue(model.store.assistantServerNoticeShown)
        }
        assertEquals(0, backend.calls)
        ui.onNodeWithTag("assistant-notice").assertDoesNotExist()
        ui.onNodeWithTag("assistant-confirm").assertExists()
        send("Add Print labels")
        awaitPreview()
        ui.onNodeWithTag("assistant-privacy").assertDoesNotExist()
        assertEquals(0, backend.calls)
    }

    @Test fun deviceFallbackNoticeClearsWhenTheServerAnswersAgain() {
        model.assistant.setServer(true)
        backend.offline = true
        openWindow()
        send("Add Pack ribbons")
        awaitPreview()
        ui.onNodeWithTag("assistant-notice").assertIsDisplayed()
        ui.onNodeWithTag("assistant-privacy").assertDoesNotExist()
        // Too-many-requests is told as a reply, not hidden behind the device parser.
        backend.offline = false
        ui.runOnIdle { model.assistant.clear() }
        val limited = object : AssistantBackend {
            override fun available(tier: AssistantTier) = throw AssistantBackendException(AssistantBackendError.RATE_LIMITED)
            override fun count(tier: AssistantTier, prompt: String) = 0
            override fun generate(tier: AssistantTier, prompt: String, grammar: String, onDelta: (String) -> Unit) = ""
        }
        model.assistant.client = AssistantClient(model.store, limited)
        send("Add Print labels")
        awaitPreview()
        ui.onNodeWithTag("assistant-notice").assertDoesNotExist()
        ui.onNodeWithText(AssistantClient.TOO_MANY).assertIsDisplayed()
    }

    @Test fun unconfiguredBuildStaysOnDeviceWithoutANotice() {
        model.assistant.client = null
        openWindow()
        send("Add Pack ribbons")
        awaitPreview()
        ui.onNodeWithTag("assistant-privacy").assertDoesNotExist()
        ui.onNodeWithTag("assistant-notice").assertDoesNotExist()
        ui.onNodeWithTag("assistant-tier-think").assertIsNotEnabled()
        assertFalse(model.store.assistantServerNoticeShown)
    }

    @Test fun settingsShowOnlyTheServerSwitch() {
        ui.setContent { DaylightTheme("light") { SettingsScreen(model, "settings") } }
        // The model is picked in the assistant window, never in Settings.
        ui.onNodeWithTag("assistant-tier").assertDoesNotExist()
        ui.onNodeWithContentDescription("Assistant model").assertDoesNotExist()
        ui.onNodeWithTag("assistant-server-switch").performScrollTo().assertIsOff().performClick()
        await { model.assistant.availability?.reachable == true }
        ui.runOnIdle {
            assertTrue(model.store.assistantServerConsent)
            // Turning it on in Settings counts as having seen what is sent.
            assertTrue(model.store.assistantServerNoticeShown)
        }
        ui.onNodeWithTag("assistant-server-switch").assertIsOn().performClick()
        ui.runOnIdle { assertFalse(model.store.assistantServerConsent) }
    }

    @Test fun settingsSayWhenNoServerIsConfigured() {
        model.assistant.client = null
        ui.setContent { DaylightTheme("light") { SettingsScreen(model, "settings") } }
        ui.onNodeWithText("Assistant server not configured").performScrollTo().assertIsDisplayed()
        ui.onNodeWithTag("assistant-server-switch").assertDoesNotExist()
    }
}
