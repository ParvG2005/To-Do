package com.parvg.daylight

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import com.github.takahirom.roborazzi.InternalRoborazziApi
import com.github.takahirom.roborazzi.fetchRobolectricWindowRoots
import com.parvg.daylight.alerts.AlertStatus
import com.parvg.daylight.alerts.NotificationRows
import com.parvg.daylight.surfaces.*
import daylight.core.*
import daylight.store.openTestStore
import java.time.ZonedDateTime
import java.util.TimeZone
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The date and time pickers, tabular figures and long values at large text. Tuesday 15 Dec 2026, 10:05 UTC. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w411dp-h914dp-mdpi")
class PickersTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val now = ZonedDateTime.parse("2026-12-15T10:05:00Z")
    private val day = "2026-12-15"
    private val zone = TimeZone.getDefault()
    private lateinit var model: Planner

    @Before fun open() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val app = RuntimeEnvironment.getApplication() as Application
        model = Planner(app, openTestStore(app, Environment(
            now = { kotlinx.datetime.Instant.fromEpochMilliseconds(now.toInstant().toEpochMilli()) },
            zone = { kotlinx.datetime.TimeZone.UTC }, systemFirstWeekday = { 2 })))
        model.secure = true
        model.clock = { now }
        model.now = now
        model.selectedDate = now.toLocalDate()
        save(Settings(timeFormat = "12"))
    }
    @After fun restore() = TimeZone.setDefault(zone)

    private fun save(command: Command): String {
        val reply = model.store.command(command)
        assertTrue(reply.toString(), reply.succeeded)
        model.refresh()
        return reply.resultId.orEmpty()
    }
    private fun task(title: String) = model.state.tasks.single { it.title == title }
    @Composable private fun Screen(page: String, appearance: String) = DaylightTheme(appearance) {
        Box(Modifier.fillMaxSize()) { Route(model, page) }
        Dialogs(model)
    }
    private fun show(sheet: String?, page: String = "inbox", appearance: String = "light", scale: Float = 1f) {
        model.route = page
        sheet?.let(model::sheet)
        // Dialogs read the text size from the system, not from the composition around them.
        RuntimeEnvironment.setFontScale(scale)
        ui.setContent { Screen(page, appearance) }
        ui.waitForIdle()
    }
    private fun find(what: SemanticsMatcher, unmerged: Boolean = false): SemanticsNodeInteraction {
        ui.waitUntil(5000L) { ui.onAllNodes(what, unmerged).fetchSemanticsNodes().isNotEmpty() }
        return ui.onAllNodes(what, unmerged).onFirst()
    }
    private fun tap(text: String) { find(hasText(text) and hasClickAction()).performClick(); ui.waitForIdle() }
    private fun count(what: SemanticsMatcher) = ui.onAllNodes(what).fetchSemanticsNodes().size
    /** A day in the calendar says its whole date. */
    private fun date(text: String) = (hasText(text, substring = true) or hasContentDescription(text, substring = true)) and hasClickAction()
    private fun hour(value: Int) = hasContentDescription("$value o'clock") or hasContentDescription("$value hours")
    private fun color(node: SemanticsNodeInteraction): Color {
        val results = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single().layoutInput.style.color
    }
    /** The dialog's own surface, just under its top edge. */
    @OptIn(InternalRoborazziApi::class) private fun surface(): Color {
        ui.waitForIdle()
        val dialog = fetchRobolectricWindowRoots().last().decorView
        val image = Bitmap.createBitmap(dialog.width, dialog.height, Bitmap.Config.ARGB_8888)
        dialog.draw(Canvas(image))
        val x = dialog.width / 2
        val top = (0 until dialog.height).first { android.graphics.Color.alpha(image.getPixel(x, it)) == 255 }
        return Color(image.getPixel(x, top + 4))
    }
    private fun deadline(time: String? = "16:00") = save(CreateTask("Essay", deadline = Deadline(day, time)))

    // ---- Dates

    @Test fun aDateIsChosenInTheAppsCalendar() {
        show("deadline/${deadline()}")
        tap("Date")
        find(date("December 18, 2026")).performClick()
        tap("OK")
        assertEquals(0, count(date("December 18, 2026")))
        tap("Save")
        assertEquals("2026-12-18", task("Essay").deadline!!.date)
        assertEquals("16:00", task("Essay").deadline!!.time)
    }

    @Test fun cancellingTheCalendarChangesNothing() {
        show("deadline/${deadline()}")
        tap("Date")
        find(date("December 18, 2026")).performClick()
        tap("Cancel")
        assertEquals(0, count(date("December 18, 2026")))
        tap("Save")
        assertEquals(day, task("Essay").deadline!!.date)
    }

    private fun firstColumn(weekday: Int, first: String) {
        save(Settings(firstWeekday = weekday))
        show("deadline/${deadline()}")
        tap("Date")
        val left = find(date(first)).fetchSemanticsNode().boundsInRoot.left
        // 6 to 12 December holds one of every weekday or its neighbours, so nothing is further left.
        for (n in 1..28) assertTrue("$n", find(date("December $n, 2026")).fetchSemanticsNode().boundsInRoot.left >= left)
    }
    @Test fun theCalendarStartsOnMondayWhenTheSettingSaysSo() = firstColumn(2, "December 7, 2026")
    @Test fun theCalendarStartsOnSundayWhenTheSettingSaysSo() = firstColumn(1, "December 6, 2026")
    @Test fun theCalendarStartsOnSaturdayWhenTheSettingSaysSo() = firstColumn(7, "December 5, 2026")

    // ---- Times

    @Test fun aTimeIsChosenOnTheTwelveHourClock() {
        show("deadline/${deadline()}")
        tap("Time")
        find(hasText("AM"))
        find(hour(7)).performClick()
        tap("OK")
        tap("Save")
        assertEquals("19:00", task("Essay").deadline!!.time)
    }

    @Test fun theTwentyFourHourClockHasNoHalves() {
        save(Settings(timeFormat = "24"))
        show("deadline/${deadline()}")
        tap("Time")
        find(hour(21)).performClick()
        assertEquals(0, count(hasText("AM")) + count(hasText("PM")))
        tap("OK")
        tap("Save")
        assertEquals("21:00", task("Essay").deadline!!.time)
    }

    @Test fun cancellingTheClockKeepsEndOfDay() {
        show("deadline/${deadline(null)}")
        tap("Time")
        // An empty time opens at 5 PM, as before.
        find(hour(5)).assertIsSelected()
        tap("Cancel")
        assertEquals(0, count(hour(5)))
        tap("Save")
        assertNull(task("Essay").deadline!!.time)
    }

    @Test fun aTimeCanBeTyped() {
        show("deadline/${deadline()}")
        tap("Time")
        find(hasContentDescription("Switch to text input", substring = true) or hasContentDescription("keyboard", substring = true, ignoreCase = true)).performClick()
        ui.waitForIdle()
        find(hasSetTextAction() and hasContentDescription("minutes", substring = true)).performTextReplacement("45")
        tap("OK")
        tap("Save")
        assertEquals("16:45", task("Essay").deadline!!.time)
    }

    // ---- Theme, rotation, room

    @Test fun thePickersFollowAppearanceNotTheSystem() {
        show("deadline/${deadline()}", appearance = "dark")
        for (field in listOf("Date", "Time")) {
            tap(field)
            assertEquals(field, Color(0xff8c9bff), color(find(hasText("OK"), true)))
            assertEquals(field, Color(0xff1d1e22), surface())
            tap("Cancel")
        }
    }

    @Test @Config(qualifiers = "+night") fun aForcedLightAppearanceStaysLightAtNight() {
        show("deadline/${deadline()}", appearance = "light")
        for (field in listOf("Date", "Time")) {
            tap(field)
            assertEquals(field, Color(0xff2740e8), color(find(hasText("OK"), true)))
            assertEquals(field, Color.White, surface())
            tap("Cancel")
        }
    }

    @Test fun anOpenPickerSurvivesRotation() {
        model.route = "inbox"
        model.sheet("deadline/${deadline()}")
        // A dialog saves into its activity, so the activity itself has to go and come back.
        val scenario = ui.activityRule.scenario
        val content = @Composable { Screen("inbox", "light") }
        fun fill() { scenario.onActivity { it.setContent(content = content) }; ui.waitForIdle() }
        fun rotate() { scenario.recreate(); fill() }
        fill()
        tap("Date")
        find(date("December 18, 2026")).performClick()
        rotate()
        tap("OK")
        tap("Time")
        find(hour(7)).performClick()
        rotate()
        tap("OK")
        tap("Save")
        assertEquals("2026-12-18" to "19:00", task("Essay").deadline!!.let { it.date to it.time })
    }

    private fun reachable() {
        show("deadline/${deadline()}", scale = 2f)
        for (field in listOf("Date", "Time")) {
            find(hasText(field) and hasClickAction()).performScrollTo()
            tap(field)
            for (button in listOf("Cancel", "OK")) find(hasText(button) and hasClickAction()).assertIsDisplayed().also {
                val box = it.fetchSemanticsNode()
                assertTrue("$field $button ${box.boundsInWindow}", box.boundsInWindow.height >= 48f || box.touchBoundsInRoot.height >= 48f)
            }
            val last = if (field == "Time") hour(6) else date("December 31, 2026")
            // A swipe on the clock would move its hand; it must fit without one.
            if (field == "Date") find(isRoot() and hasAnyDescendant(last)).performTouchInput { swipeUp(centerY, top) }
            ui.waitForIdle()
            find(last).assertIsDisplayed()
            tap("Cancel")
        }
    }
    @Test fun largeTextKeepsEveryPartInReach() = reachable()
    @Test @Config(qualifiers = "w914dp-h411dp-land") fun landscapeKeepsEveryPartInReach() = reachable()

    // ---- The other callers

    @Test fun repeatRulesUseTheSamePickers() {
        val id = save(CreateTask("Water plants", deadline = Deadline(day, "09:00"), repeatRule = RepeatRule("daily", day, times = listOf("09:00"))))
        show("repeat/$id")
        tap("Repeat")
        tap("Starts")
        find(date("December 20, 2026")).performClick()
        tap("OK")
        tap("Time")
        find(hour(6)).performClick()
        ui.onAllNodes(hasText("OK")).onFirst().performClick()
        ui.waitForIdle()
        tap("Save")
        assertEquals("2026-12-20", task("Water plants").repeatRule!!.startDate)
        assertEquals(listOf("06:00"), task("Water plants").repeatRule!!.times)
    }

    @Test fun trackersUseTheSamePickersAndWeek() {
        save(Settings(firstWeekday = 2))
        val water = save(SaveTracker(TrackStarters.all(day).first { it.starterKind == "water" }))
        show("trackLog/$water")
        tap("Tue 15 Dec 2026")
        val monday = find(date("December 7, 2026")).fetchSemanticsNode().boundsInRoot.left
        assertTrue(find(date("December 6, 2026")).fetchSemanticsNode().boundsInRoot.left > monday)
        find(date("December 14, 2026")).performClick()
        tap("OK")
        find(hasText("Mon 14 Dec 2026"))
        tap("10:05 AM")
        find(hour(8)).performClick()
        tap("OK")
        find(hasText("8:05 AM"))
    }

    @Test fun notificationTimesKeepSaveAndOff() {
        val saved = mutableListOf<AlertDefaults>()
        ui.setContent { DaylightTheme("light") { NotificationRows(AlertStatus(loaded = true, allowed = true), model.state.settings) { saved += it } } }
        val row = hasText("Date-only deadline", substring = true) and hasClickAction()
        find(row).performScrollTo().performClick()
        find(hour(7)).performClick()
        tap("Save")
        assertEquals("07:00", saved.last().dateTime)
        find(row).performScrollTo().performClick()
        tap("Off")
        assertNull(saved.last().dateTime)
    }

    // ---- Type

    @Test fun figuresLineUpInEveryStyleThatShowsTimesOrCounts() {
        lateinit var styles: Typography
        ui.setContent { DaylightTheme("light") { styles = MaterialTheme.typography } }
        ui.waitForIdle()
        with(styles) {
            for (style in listOf(headlineSmall, titleMedium, titleSmall, bodyLarge, bodyMedium, bodySmall, labelLarge, labelMedium, labelSmall))
                assertEquals("$style", "tnum", style.fontFeatureSettings)
            // Screen and tracker names are words, not columns of numbers.
            for (style in listOf(headlineLarge, headlineMedium)) assertNull(style.fontFeatureSettings)
        }
    }

    private fun wholeWord() {
        show(null, "settings", scale = 2f)
        val node = find(hasText("Immediately"), true).performScrollTo()
        val results = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        assertEquals(1, results.single().lineCount)
        assertTrue(results.single().getLineRight(0) <= node.fetchSemanticsNode().size.width + 1)
        val title = mutableListOf<TextLayoutResult>()
        find(hasText("Private lock delay"), true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(title)
        val text = title.single()
        for (line in 0 until text.lineCount - 1) assertEquals(' ', text.layoutInput.text[text.getLineEnd(line) - 1])
    }
    @Test fun aSettingNeverBreaksInsideAWord() = wholeWord()
    @Test @Config(qualifiers = "w344dp-h882dp") fun aSettingNeverBreaksInsideAWordOnANarrowPhone() = wholeWord()
}
