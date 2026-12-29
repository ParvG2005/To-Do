package com.parvg.daylight

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import com.parvg.daylight.surfaces.*
import daylight.core.*
import daylight.store.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.robolectric.RuntimeEnvironment
import java.time.*
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A library in memory and the real screens over it, with the pages kept as the app's navigation keeps them.
 * Weeks start on Monday. One dp is one pixel. */
abstract class ScreenTest(start: String) {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    protected var now: ZonedDateTime = ZonedDateTime.parse(start)
    private val zone = TimeZone.getDefault()
    protected val app get() = RuntimeEnvironment.getApplication() as Application
    protected lateinit var store: DaylightStore
    protected var model by mutableStateOf<Planner?>(null)
    protected val planner get() = model!!
    protected val pages = mutableStateListOf<String>()

    @Before fun open() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        store = openTestStore(app, Environment(now = { kotlinx.datetime.Instant.fromEpochMilliseconds(now.toInstant().toEpochMilli()) },
            zone = { kotlinx.datetime.TimeZone.of(now.zone.id) }, systemFirstWeekday = { 2 }))
        restart()
        save(Settings(timeFormat = "12", firstWeekday = 2))
    }
    @After fun restore() = TimeZone.setDefault(zone)

    /** The app starts again over the same library. */
    protected fun restart() {
        store.setUnlocked(false)
        model = Planner(app, store).apply { secure = true; clock = { this@ScreenTest.now }; now = this@ScreenTest.now; selectedDate = today; refresh() }
    }
    protected fun at(time: String) {
        now = ZonedDateTime.parse(time)
        model?.apply { now = this@ScreenTest.now; selectedDate = today; refresh() }
    }
    protected fun save(command: Command): String {
        val reply = store.command(command)
        assertTrue(reply.toString(), reply.succeeded)
        planner.refresh()
        return reply.resultId.orEmpty()
    }
    protected fun String.reply() = codec.parseToJsonElement(this).jsonObject.also { assertTrue(it.toString(), it.getValue("ok").jsonPrimitive.boolean) }
    protected fun String.id() = reply().getValue("id").jsonPrimitive.content
    protected fun done(vararg ids: String) = save(CompleteTasks(ids.toList(), true))
    protected fun goals(): List<GoalView> = codec.decodeFromJsonElement(store.goals(null).reply().getValue("goals"))
    protected fun profile(): ProfileView = codec.decodeFromString(store.profile())
    protected fun unlock() { store.setUnlocked(true); planner.refresh() }

    protected fun show(page: String, scale: Float = 1f, theme: String = "light") {
        pages += page
        planner.route = page
        RuntimeEnvironment.setFontScale(scale)
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                DaylightTheme(theme) {
                    val kept = rememberSaveableStateHolder()
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f)) {
                            val at = pages.lastIndex
                            key(at, pages.last()) { kept.SaveableStateProvider("$at ${pages.last()}") { Route(planner, pages.last()) } }
                        }
                        planner.message?.let { MessageBar(planner, it) }
                    }
                    Dialogs(planner)
                }
            }
        }
        follow()
    }
    /** The text size of the [shell]. */
    protected var scale by mutableFloatStateOf(1f)
    /** The whole app, opened with its own navigation. */
    protected fun shell(scale: Float = 1f) {
        this.scale = scale
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, this.scale)) {
                DaylightTheme("light") { key(planner) { AppShell(planner) } }
            }
        }
        ui.waitForIdle()
    }
    /** Goes where the screens asked to go. */
    protected fun follow() {
        ui.waitForIdle()
        while (pages.isNotEmpty()) {
            val next = planner.destinations.tryReceive().getOrNull() ?: break
            if (next == "back") pages.removeAt(pages.lastIndex) else pages += next
            planner.route = pages.last()
        }
        ui.waitForIdle()
    }
    protected fun back() { ui.runOnIdle { planner.back() }; follow() }
    protected fun find(what: SemanticsMatcher, unmerged: Boolean = false): SemanticsNodeInteraction {
        try { ui.waitUntil(8000L) { ui.onAllNodes(what, unmerged).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Not on screen: ${what.description}\nOn screen: ${texts()}") }
        return ui.onAllNodes(what, unmerged).onFirst()
    }
    protected fun texts(): String = ui.onAllNodes(SemanticsMatcher("anything") { true }, true).fetchSemanticsNodes().flatMap {
        it.config.getOrNull(SemanticsProperties.Text).orEmpty().map(CharSequence::toString) + it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    }.joinToString(" | ")
    protected fun seen(text: String) = find(hasText(text, substring = true), true)
    protected fun count(text: String) = ui.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size
    protected fun gone(text: String) = ui.waitUntil(8000L) { count(text) == 0 }
    protected fun tap(text: String, part: Boolean = false) { find(hasText(text, substring = part) and hasClickAction()).performClick(); follow() }
    protected fun press(description: String) { find(hasContentDescription(description) and hasClickAction()).performClick(); follow() }
    /** Runs [block] on a device so slow that no page finishes reading in the background meanwhile. */
    protected fun whileReading(block: () -> Unit) {
        val threads = maxOf(2, Runtime.getRuntime().availableProcessors())
        val busy = CountDownLatch(threads)
        val end = CountDownLatch(1)
        val waiting = List(threads) { CoroutineScope(Dispatchers.Default).launch { busy.countDown(); end.await() } }
        try {
            assertTrue("The background is not free", busy.await(8, TimeUnit.SECONDS))
            block()
        } finally { end.countDown(); runBlocking { waiting.joinAll() } }
        ui.waitForIdle()
    }
    /** Something further down a page. The page may still be reading, so it is looked for until it is there. */
    protected fun reach(what: SemanticsMatcher, list: String? = null): SemanticsNodeInteraction {
        val scroller = if (list == null) hasScrollToNodeAction() else hasTestTag(list)
        try { ui.waitUntil(8000L) {
            ui.waitForIdle()
            ui.onAllNodes(what, true).fetchSemanticsNodes().isNotEmpty() || runCatching { ui.onNode(scroller).performScrollToNode(what) }.isSuccess
        } } catch (e: ComposeTimeoutException) { throw AssertionError("Not on this page: ${what.description}\nOn screen: ${texts()}") }
        // A row can be in a tall item that is only partly on screen.
        return find(what, true).also { runCatching { it.performScrollTo() } }
    }
}
