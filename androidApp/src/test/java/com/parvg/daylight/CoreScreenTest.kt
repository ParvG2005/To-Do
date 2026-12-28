package com.parvg.daylight

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.parvg.daylight.surfaces.*
import daylight.core.*
import daylight.store.DaylightStore
import daylight.store.openTestStore
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.TimeZone
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A screen on an empty library with a fixed clock: Tuesday 15 Dec 2026, 10:05 UTC. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w411dp-h914dp-mdpi")
abstract class CoreScreenTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    protected val now: ZonedDateTime = ZonedDateTime.parse("2026-12-15T10:05:00Z")
    protected val day = "2026-12-15"
    private val zone = TimeZone.getDefault()
    /** The zone the device is in. */
    protected var place: kotlinx.datetime.TimeZone = kotlinx.datetime.TimeZone.UTC
    protected lateinit var store: DaylightStore
    protected lateinit var model: Planner
    private var opened by mutableIntStateOf(0)

    @Before fun open() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val app = RuntimeEnvironment.getApplication() as Application
        store = openTestStore(app, Environment(
            now = { kotlinx.datetime.Instant.fromEpochMilliseconds(now.toInstant().toEpochMilli()) },
            zone = { place }, systemFirstWeekday = { 2 }))
        model = started()
    }
    @After fun restore() = TimeZone.setDefault(zone)

    /** Closes the app and opens it again on the screen it was on. */
    protected fun restart() {
        ui.runOnIdle { model.dismiss(); val route = model.route; model = started(); model.route = route; opened++ }
        ui.waitForIdle()
    }
    /** What the app holds after it was closed and opened again. */
    private fun started() = Planner(RuntimeEnvironment.getApplication() as Application, store).also {
        it.secure = true
        it.clock = { now.withZoneSameInstant(java.time.ZoneId.of(place.id)) }
        it.now = it.clock()
        it.selectedDate = it.today
    }
    protected fun unlock() { model.store.setUnlocked(true); model.refresh() }
    protected fun save(command: Command): String {
        val reply = model.store.command(command)
        assertTrue(reply.toString(), reply.succeeded)
        model.refresh()
        return reply.resultId.orEmpty()
    }
    protected fun tracker(isPrivate: Boolean = false) = save(SaveTracker(
        TrackStarters.all(day).first { it.starterKind == "water" }.copy(isPrivate = isPrivate)))
    protected fun task(title: String) = model.state.tasks.single { it.title == title && it.deletedAt == null }
    protected fun block(date: String, time: String?, minutes: Int = 30) = WorkBlock(date = date, time = time, durationMin = minutes)
    protected fun show(page: String) {
        model.route = page
        ui.setContent {
            DaylightTheme("light") {
                key(opened) {
                    Box(Modifier.fillMaxSize()) { Route(model, page) }
                    Dialogs(model)
                }
            }
        }
        ui.waitForIdle()
    }
    /** The whole app, with its tabs and capture pill. */
    protected fun shell() { ui.setContent { DaylightTheme("light") { AppShell(model) } }; ui.waitForIdle() }
    /** The first match in the window on top: a dialog before its sheet, and a sheet before the screen. */
    protected fun find(what: SemanticsMatcher, unmerged: Boolean = false): SemanticsNodeInteraction {
        ui.waitUntil(what.description, 5000L) { ui.onAllNodes(what, unmerged).fetchSemanticsNodes().isNotEmpty() }
        val nodes = ui.onAllNodes(what, unmerged)
        val roots = nodes.fetchSemanticsNodes().map { it.root }
        return nodes[roots.indexOf(roots.last())]
    }
    private fun click(node: SemanticsNodeInteraction) {
        runCatching { node.performScrollTo() }
        node.performClick()
        ui.waitForIdle()
    }
    protected fun tap(text: String) = click(find(hasText(text) and hasClickAction()))
    protected fun press(description: String) = click(find(hasContentDescription(description)))
    protected fun seen(text: String) = find(hasText(text, substring = true))
    protected fun gone(text: String) = ui.onAllNodesWithText(text, substring = true).assertCountEquals(0)
    protected fun ink(text: String) = find(hasText(text, substring = true), true).ink(text)
    protected fun type(title: String) {
        ui.onNodeWithTag("capture-title").performTextInput(title)
        settle()
    }
    /** Lets the title be read and the draft be kept. */
    protected fun settle() { ui.mainClock.advanceTimeBy(600); Thread.sleep(150); ui.waitForIdle() }
    protected fun fill(label: String, text: String) {
        val field = find(hasSetTextAction() and (hasContentDescription(label) or hasText(label)))
        runCatching { field.performScrollTo() }
        field.performTextInput(text)
        ui.waitForIdle()
    }
}

/** The colour [text] is drawn in, also inside a longer line. */
internal fun SemanticsNodeInteraction.ink(text: String): Color {
    val found = mutableListOf<TextLayoutResult>()
    performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(found) }
    val drawn = found.first().layoutInput
    val at = drawn.text.indexOf(text)
    return drawn.text.spanStyles.lastOrNull { at >= it.start && at < it.end }?.item?.color ?: drawn.style.color
}
