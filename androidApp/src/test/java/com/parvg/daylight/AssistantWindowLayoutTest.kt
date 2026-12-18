package com.parvg.daylight

import android.app.Application
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewModelScope
import android.graphics.Bitmap
import android.graphics.Canvas
import com.github.takahirom.roborazzi.InternalRoborazziApi
import com.github.takahirom.roborazzi.fetchRobolectricWindowRoots
import java.io.File
import daylight.core.Environment
import daylight.store.AssistantClient
import daylight.store.openTestStore
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The assistant window keeps its actions on screen with large text, long replies and many changes, on a phone
 * and on a narrow one. With DAYLIGHT_SNAPSHOT_DIR set and Roborazzi recording, each state is also saved.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistantWindowLayoutTest(private val device: String, private val qualifiers: String,
                                private val scale: Float, private val theme: String) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{2}-{3}")
        fun cases() = listOf("phone" to "w448dp-h997dp", "narrow" to "w360dp-h740dp").flatMap { (name, q) ->
            listOf(1f, 2f).flatMap { scale -> listOf("light", "dark").map { arrayOf<Any>(name, q, scale, it) } }
        }

        private val long = ("Here is what this week looks like. You have three deadlines: the passport photos are " +
            "overdue since yesterday, the slides are due Thursday at 4 PM and rent is due Friday. Tuesday and " +
            "Wednesday are already over capacity, so start with the passport photos this morning while the shop " +
            "is quiet, then block an hour for the slides tomorrow before lunch. Friday is light: move the train " +
            "booking there. Leave the gift idea for the weekend unless something frees up. Call mum on Sunday " +
            "evening as usual, and keep thirty minutes free each day for anything that comes up late.")
        private fun card(title: String) = """{"title":"$title","meta":"Today 4 PM · 30 min · Weekend trip","glyph":"plus"}"""
        val proposal = """{"request":"Add Pack ribbons, Print labels, Buy tape, Book the hall and Order the cake for the party on Saturday","outcome":"propose","token":"t","cards":[""" +
            listOf("New task · Pack ribbons", "New task · Print labels", "New task · Buy tape for the party",
                "New task · Book the hall", "New task · Order the cake").joinToString(",") { card(it) } + "]}"
        val answer = """{"request":"What is due this week and what should I do first?","outcome":"answer","message":"$long"}"""
    }

    @get:Rule val ui = createComposeRule()
    private lateinit var model: Planner

    @After fun tearDown() {
        if (::model.isInitialized) model.viewModelScope.cancel()
    }

    /** Draws every window (the page and the sheet) in z order, as DaylightSnapshotTest does on API 37. */
    @OptIn(InternalRoborazziApi::class)
    private fun save(path: String) {
        val roots = fetchRobolectricWindowRoots().map { it.decorView }
        val bitmap = Bitmap.createBitmap(roots.first().width, roots.first().height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        for (view in roots) {
            val at = IntArray(2)
            view.getLocationOnScreen(at)
            canvas.save(); canvas.translate(at[0].toFloat(), at[1].toFloat()); view.draw(canvas); canvas.restore()
        }
        File(path).apply { parentFile?.mkdirs() }.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun show(state: String, preview: String?, notice: String? = null) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        RuntimeEnvironment.setFontScale(scale)
        val app = RuntimeEnvironment.getApplication()
        model = Planner(app, openTestStore(app, Environment()))
        model.pro.activate(ProPlan.MONTH)
        model.assistant.client = null
        model.sheet("assistant")
        if (preview != null) model.assistant.showForTest(preview, notice)
        ui.setContent { DaylightTheme(theme) { AssistantWindow(model) } }
        ui.waitForIdle()
        System.getenv("DAYLIGHT_SNAPSHOT_DIR")?.let {
            save("$it/assistant/$state-$device-${(scale * 100).toInt()}-$theme.png")
        }
        // Whatever the state, the field and the on-device model label stay reachable. There is no model picker.
        ui.onNodeWithTag("assistant-request").assertIsDisplayed()
        ui.onNodeWithTag("assistant-model").assertIsDisplayed()
        ui.onNodeWithTag("assistant-tier").assertDoesNotExist()
    }

    @Test fun empty() {
        assumeTrue(BuildConfig.DEBUG)
        show("empty", null)
        ui.onNodeWithText("Remind me to drink water at 4 PM").performScrollTo().assertIsDisplayed()
    }

    @Test fun manyChanges() {
        assumeTrue(BuildConfig.DEBUG)
        show("proposal", proposal, AssistantClient.MODEL_UNAVAILABLE)
        // The confirm row sits outside the scrolling area: never pushed off screen.
        ui.onNodeWithTag("assistant-confirm").assertIsDisplayed()
        ui.onNodeWithText("Cancel").assertIsDisplayed()
        // A long request is cut to three lines so the first change shows without scrolling.
        ui.onNodeWithText("New task · Pack ribbons".keepPhrases()).assertIsDisplayed()
        ui.onNodeWithTag("assistant-drop-4").performScrollTo().assertIsDisplayed()
    }

    @Test fun longAnswer() {
        assumeTrue(BuildConfig.DEBUG)
        show("answer", answer, AssistantClient.MODEL_UNAVAILABLE)
        ui.onNodeWithTag("assistant-notice").assertIsDisplayed()
        ui.onNodeWithText("keep thirty minutes free", substring = true).performScrollTo().assertIsDisplayed()
    }
}
