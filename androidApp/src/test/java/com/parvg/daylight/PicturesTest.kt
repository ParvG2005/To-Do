package com.parvg.daylight

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.*
import com.github.takahirom.roborazzi.*
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*
import java.io.File
import daylight.store.saveAppPreferences

/** Pictures for a look by eye: DAYLIGHT_PICTURES is the folder, DAYLIGHT_PICTURE_ROUTES the pages. Does nothing otherwise. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w411dp-h914dp-mdpi")
class PicturesTest(private val shape: String, private val size: String, private val scale: Float, private val theme: String) {
    @get:Rule val ui = androidx.compose.ui.test.junit4.v2.createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test @OptIn(ExperimentalRoborazziApi::class) fun pages() {
        val folder = System.getenv("DAYLIGHT_PICTURES")
        Assume.assumeTrue(folder != null)
        val only = System.getenv("DAYLIGHT_PICTURE_SHAPES")?.split(',')
        Assume.assumeTrue(only == null || shape in only)
        RuntimeEnvironment.setQualifiers("+$size")
        ui.activityRule.scenario.recreate()
        RuntimeEnvironment.setFontScale(scale)
        val app = RuntimeEnvironment.getApplication() as Application
        val library = SampleLibrary(app)
        library.deep(); library.habits()
        // {"density":"compact"}: the pages as someone sees them who chose that.
        System.getenv("DAYLIGHT_PICTURE_PREFERENCES")?.let { library.store.apply { saveAppPreferences(it) } }
        val model = library.planner(app)
        var route by mutableStateOf("")
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                DaylightTheme(theme) {
                    androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = colors.background) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                            Column(Modifier.widthIn(max = 600.dp).fillMaxSize()) { key(route) { if (route == "welcome") WelcomeScreen(model) else if (route == "shell") AppShell(model) else if (route.isNotEmpty()) Route(model, route) } }
                        }
                    }
                    if (route != "shell") Dialogs(model)
                }
            }
        }
        // "name=route", or a route that is its own name. "day~Tuesday 15 December=route" taps what says that first.
        for (page in System.getenv("DAYLIGHT_PICTURE_ROUTES").split(';')) {
            val name = page.substringBefore('=').substringBefore('/').substringBefore('~')
            model.route = page.substringAfter('=')
            // "TASK:Aptitude" stands for the id of that task, "SMART" for the first Smart List.
            model.route = Regex("TASK:([^/;,]+)").replace(model.route) { library.tasks.getValue(it.groupValues[1]) }
                .replace("SMART", model.store.smartListViews().first().id).replace("GOAL", library.goals.first())
                .replace("WATER", model.state.tracking!!.trackers.first { it.starterKind == "water" }.id)
            route = model.route
            if (name.startsWith("search-")) {
                repeat(3) { ui.waitForIdle(); Thread.sleep(100) }
                ui.onAllNodes(hasSetTextAction()).onFirst().performTextInput(name.substringAfter('-'))
            }
            // "focus-paused=focus": a session on the task of [SampleLibrary.focusing], as it stands then.
            if (name.startsWith("focus-")) ui.runOnIdle { library.session(name.substringAfter('-')); model.refresh() }
            model.starting = if (name == "focus-start") FocusStart(library.tasks.getValue("Practice set A"), minutes = 30) else null
            repeat(4) { ui.waitForIdle(); Thread.sleep(250) }
            for (tap in page.substringBefore('=').split('~').drop(1)) {
                val what = (hasText(tap) or hasContentDescription(tap, substring = true)) and hasClickAction()
                if (ui.onAllNodes(what).fetchSemanticsNodes().isEmpty()) ui.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(what)
                runCatching { ui.onAllNodes(what).onLast().performScrollTo() }
                ui.onAllNodes(what).onLast().performClick()
                repeat(3) { ui.waitForIdle(); Thread.sleep(150) }
            }
            if (model.starting != null || '~' in page) { captureScreenRoboImage(File("$folder/$name-$shape.png"), RoborazziOptions(taskType = RoborazziTaskType.Record)); ui.runOnIdle { model.dismiss(); model.confirmation = null }; continue }
            for (at in 0..2) {
                val list = ui.onAllNodes(hasScrollAction() and SemanticsMatcher("tall") { it.size.height > 200 })
                if (at > 0) {
                    if (list.fetchSemanticsNodes().isEmpty()) break
                    val before = list.onFirst().fetchSemanticsNode().config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) ?: break
                    if (before.value() >= before.maxValue()) break
                    list.onFirst().performTouchInput { swipeUp(startY = bottom * .95f, endY = bottom * .15f, durationMillis = 1000) }
                    ui.waitForIdle()
                }
                ui.onRoot().captureRoboImage(File("$folder/$name-$shape${if (at > 0) "-$at" else ""}.png"), RoborazziOptions(taskType = RoborazziTaskType.Record))
            }
        }
    }

    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}") fun shapes() = listOf(
            arrayOf<Any>("light", "w411dp-h914dp", 1f, "light"), arrayOf<Any>("dark", "w411dp-h914dp", 1f, "dark"), arrayOf<Any>("large", "w411dp-h914dp", 2f, "light"),
            arrayOf<Any>("fold", "w852dp-h883dp", 1f, "light"), arrayOf<Any>("landscape", "w914dp-h411dp-land", 1f, "light"))
    }
}
