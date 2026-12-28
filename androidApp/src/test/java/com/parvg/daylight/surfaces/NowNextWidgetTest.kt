package com.parvg.daylight.surfaces

import android.app.Application
import androidx.compose.ui.unit.*
import androidx.glance.appwidget.testing.unit.*
import androidx.glance.testing.unit.*
import com.parvg.daylight.Planner
import daylight.core.*
import daylight.store.*
import java.time.ZonedDateTime
import java.util.Locale
import java.util.TimeZone
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What the Now & Next widget says, and where it leads. Tuesday 15 December 2026, 10:29. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "en-rUS")
class NowNextWidgetTest {
    private val context get() = RuntimeEnvironment.getApplication() as Application
    private var now = ZonedDateTime.parse("2026-12-15T10:29:00Z")
    private val zone = TimeZone.getDefault()
    private lateinit var store: DaylightStore

    @Before fun open() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        store = openTestStore(context, Environment(now = { kotlinx.datetime.Instant.fromEpochMilliseconds(now.toInstant().toEpochMilli()) }, zone = { kotlinx.datetime.TimeZone.UTC }))
        save(Settings(timeFormat = "12"))
    }
    @After fun close() = TimeZone.setDefault(zone)
    private fun ok(answer: String) = codec.parseToJsonElement(answer).jsonObject.also { assertTrue(answer, it.succeeded) }
    private fun save(command: Command) = store.command(command).also { assertTrue("$it", it.succeeded) }.resultId.orEmpty()
    private fun task(title: String, time: String, minutes: Int = 60, list: String? = null, date: String = "2026-12-15") =
        save(CreateTask(title, list, block = WorkBlock(date = date, time = time, durationMin = minutes)))
    private fun read() = store.nowRows(now, false, Locale.US)
    private fun at(time: String) = ZonedDateTime.parse("2026-12-15T$time:00Z").toInstant().toEpochMilli()
    private fun widget(data: WidgetNow, size: DpSize = DpSize(250.dp, 120.dp), block: GlanceAppWidgetUnitTest.() -> Unit) = runGlanceAppWidgetUnitTest(30.seconds) {
        setContext(context); setAppWidgetSize(size)
        provideComposable { WidgetContent(context, WidgetKind.NOW, WidgetData("light", now = data), 12) }
        block()
    }

    @Test fun itSaysWhatIsNowAndNextUntilOneOfThemChanges() {
        val slides = task("Draft slides", "10:00"); val call = task("Call with Priya", "13:30")
        val data = read()
        assertEquals(listOf(WidgetRow("Now · until 11 AM", "Draft slides", "task", slides), WidgetRow("Next · 1:30 PM", "Call with Priya", "task", call)), data.rows)
        assertEquals(at("11:00"), data.until)
        now = now.plusHours(1)
        assertEquals(listOf("Next · 1:30 PM"), read().rows.map { it.label })
        assertEquals(at("13:30"), read().until)
        // A deadline is due, and another day has its name.
        save(DeleteTasks(listOf(call)))
        save(CreateTask("Essay", deadline = Deadline("2026-12-15", "17:00")))
        assertEquals("Next · due 5 PM", read().rows.single().label)
    }

    @Test fun nothingPlannedSaysSoAndOpensToday() {
        assertTrue(read().rows.isEmpty())
        widget(read()) {
            onNode(hasTextEqualTo("Nothing planned next")).assertExists()
            onNode(hasStartActivityClickAction(route(context, "today"))).assertExists()
        }
    }

    @Test fun privateWorkHasNoNameAndNoWayIn() {
        val list = save(CreateList("Secret"))
        val visit = task("Clinic visit", "10:00", list = list); task("Second visit", "12:00", list = list)
        store.setUnlocked(true); save(EditList(list, isPrivate = true)); store.setUnlocked(false)
        ok(store.startFocus(codec.encodeToString(FocusRequest(task("Plain", "18:00"), minutes = 25))))
        val rows = read().rows
        assertEquals(listOf("Private", "Private"), rows.drop(1).map { it.title })
        assertTrue(rows.drop(1).all { it.open == "today" && it.id == null && it.occurrence == null && it.locked })
        assertFalse("visit" in "$rows" || visit in "$rows")
        widget(WidgetNow(rows.drop(1), 0)) { onAllNodes(hasTextEqualTo("Private")).assertCountEquals(2) }
    }

    @Test fun aSessionStandsFirstAndOpensItself() {
        val slides = task("Draft slides", "10:00"); task("Call with Priya", "13:30")
        ok(store.startFocus(codec.encodeToString(FocusRequest(slides, minutes = 15))))
        var data = read()
        // The task in the session is not said twice.
        assertEquals(listOf(WidgetRow("Focus · until 10:44 AM", "Draft slides", "focus"), WidgetRow("Next · 1:30 PM", "Call with Priya", "task", data.rows[1].id)), data.rows)
        assertEquals("It changes when the timer ends", at("10:44"), data.until)
        ok(store.pauseFocus())
        assertEquals("Focus · paused", read().rows.first().label)
        ok(store.resumeFocus()); now = now.plusMinutes(16)
        data = read()
        assertEquals("Focus · time is up", data.rows.first().label)
        assertEquals(at("11:00"), data.until)
        widget(data) {
            onNode(hasTextEqualTo("Draft slides")).assertExists()
            onNode(hasStartActivityClickAction(route(context, "focus"))).assertExists()
            onNode(hasStartActivityClickAction(route(context, "task", data.rows[1].id))).assertExists()
        }
    }

    /** Starting on what comes next, before its time. */
    @Test fun theNextTaskInTheSessionIsNotSaidTwice() {
        val run = task("Morning run", "18:00")
        ok(store.startFocus(codec.encodeToString(FocusRequest(run, minutes = 15))))
        assertEquals(listOf("Focus · until 10:44 AM"), read().rows.map { it.label })
    }

    @Test fun aSmallWidgetKeepsWhatMattersMost() {
        task("Draft slides", "10:00"); task("Call with Priya", "13:30")
        widget(read(), DpSize(150.dp, 60.dp)) {
            onNode(hasTextEqualTo("Draft slides")).assertExists()
            onNode(hasTextEqualTo("Call with Priya")).assertDoesNotExist()
        }
    }

    @Test fun aRepeatOpensOnItsOwnDate() {
        val run = save(CreateTask("Morning run", block = WorkBlock(date = "2026-12-14", time = "10:00", durationMin = 60), repeatRule = RepeatRule("daily", "2026-12-14")))
        val row = read().rows.first()
        assertEquals("$run@2026-12-15", row.occurrence)
        val planner = Planner(context, store)
        planner.receive(row.intent(context))
        assertEquals("task/$run", planner.destinations.tryReceive().getOrNull())
        assertEquals("$run@2026-12-15", planner.nextId)
    }
}
