package com.parvg.daylight.alerts

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.parvg.daylight.*
import daylight.core.*
import daylight.scheduler.AlarmEvent
import daylight.store.*
import java.time.Duration
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowSystemClock

/** The Focus timer outside the app: what stands in the shade, and the alert at its end. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class FocusNotificationTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val manager get() = context.service<NotificationManager>()
    private val shade get() = shadowOf(manager)
    private val alarms get() = shadowOf(context.service<AlarmManager>())
    private val began = 1_797_416_940_000L
    private var boot = "1"
    private var shift = 0L
    private val time get() = began + shift + SystemClock.elapsedRealtime()
    private lateinit var store: DaylightStore

    @Before fun open() {
        store = openTestStore(context, Environment(now = { kotlinx.datetime.Instant.fromEpochMilliseconds(time) },
            zone = { kotlinx.datetime.TimeZone.UTC }, uptime = { Uptime(boot, SystemClock.elapsedRealtime()) }))
        FocusNotification.library = { store }
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        registerChannels(manager)
    }
    @After fun close() { FocusNotification.library = ::openLockedStore }

    private fun save(command: Command) = codec.parseToJsonElement(store.execute(codec.encodeToString<Command>(command))).jsonObject.getValue("id").jsonPrimitive.content
    private fun ok(answer: String) = codec.parseToJsonElement(answer).jsonObject.also { assertTrue(answer, it.getValue("ok").jsonPrimitive.boolean) }
    private fun session(): FocusView? = ok(store.focusSession())["session"]?.takeIf { it !is JsonNull }?.let { codec.decodeFromJsonElement(it) }
    private fun begin(minutes: Int? = 25, id: String = save(CreateTask("Aptitude set"))): FocusView {
        ok(store.startFocus(codec.encodeToString(FocusRequest(id, minutes = minutes))))
        FocusNotification.update(context)
        return session()!!
    }
    private fun later(minutes: Long) = ShadowSystemClock.advanceBy(Duration.ofMinutes(minutes))
    private val running get() = shade.getNotification(FOCUS, FOCUS_ID)
    private val ended get() = shade.getNotification(FOCUS, FOCUS_END_ID)
    private fun Notification.title() = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    private fun Notification.text() = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
    private fun Notification.clock() = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)
    private fun Notification.press(label: String) {
        val intent = shadowOf(actions.single { it.title == label }.actionIntent).savedIntent
        assertEquals(FocusReceiver::class.java.name, intent.component!!.className)
        FocusNotification.act(context, intent)
    }
    private fun ring() {
        val alarm = alarms.scheduledAlarms.single()
        FocusNotification.act(context, shadowOf(alarm.operation).savedIntent)
    }

    @Test fun aTimerStandsInTheShadeWithTheSystemsOwnClock() {
        val view = begin()
        val note = running!!
        assertEquals("Aptitude set", note.title())
        assertTrue(note.clock()); assertTrue(note.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertEquals(view.endsAt, note.`when`)
        assertTrue(note.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(listOf("Pause", "Finish"), note.actions.map { it.title.toString() })
        assertTrue(note.contentIntent.isActivity); assertTrue(note.actions.all { it.actionIntent.isImmutable })
        assertEquals("It makes no sound", NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(note.channelId).importance)
        val alarm = alarms.scheduledAlarms.single()
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, alarm.type)
        assertEquals(SystemClock.elapsedRealtime() + 25 * 60_000L, alarm.triggerAtMs)
    }

    @Test fun aStopwatchCountsUpAndHasNoAlert() {
        val view = begin(null)
        assertTrue(running!!.clock()); assertFalse(running!!.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertEquals(view.countFrom, running!!.`when`)
        assertTrue(alarms.scheduledAlarms.isEmpty())
        ShadowSystemClock.advanceBy(Duration.ofSeconds(48)); running!!.press("Pause")
        assertEquals("Paused at 0:48", running!!.text())
    }

    @Test fun pauseResumeAndFinishWorkFromTheShade() {
        val id = save(CreateTask("Aptitude set"))
        begin(id = id); later(5)
        running!!.press("Pause")
        assertEquals("paused", session()!!.state)
        assertFalse(running!!.clock()); assertEquals("Paused · 20m left", running!!.text())
        assertEquals(listOf("Resume", "Finish"), running!!.actions.map { it.title.toString() })
        assertTrue("A paused timer has no end", alarms.scheduledAlarms.isEmpty())
        later(60)
        running!!.press("Resume")
        assertEquals(SystemClock.elapsedRealtime() + 20 * 60_000L, alarms.scheduledAlarms.single().triggerAtMs)
        later(1)
        val old = running!!
        old.press("Finish")
        assertNull(session()); assertNull(running); assertTrue(alarms.scheduledAlarms.isEmpty())
        assertFalse(store.androidSnapshot().tasks.single { it.id == id }.done)
        // A button that was still on screen can't touch the next session.
        begin(id = id); later(1)
        old.press("Finish"); old.press("Pause")
        assertEquals("running", session()!!.state)
    }

    @Test fun theEndIsToldOnceAndMoreTimeGoesOn() {
        begin(); later(25)
        ring()
        assertNull(running)
        val note = ended!!
        assertEquals("Time is up", note.title()); assertEquals("Aptitude set · 25m measured", note.text())
        assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel(note.channelId).importance)
        assertEquals(listOf("Add 5 min", "Finish"), note.actions.map { it.title.toString() })
        // Swiped away, it does not come back by itself.
        manager.cancel(FOCUS, FOCUS_END_ID)
        FocusNotification.update(context)
        assertNull(ended)
        later(10)
        note.press("Add 5 min")
        assertEquals("running", session()!!.state); assertNotNull(running); assertNull(ended)
        later(5); ring()
        assertEquals("Aptitude set · 30m measured", ended!!.text())
        ended!!.press("Finish")
        assertNull(ended); assertNull(running); assertNull(session())
    }

    @Test fun withoutExactTimesTheAlertIsStillSet() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        begin()
        assertEquals(1, alarms.scheduledAlarms.size)
        assertNotNull(running)
    }

    @Test fun nothingPrivateIsShown() {
        store.setUnlocked(true)
        val list = save(CreateList("Health", isPrivate = true)); val id = save(CreateTask("See the doctor", list))
        ok(store.startFocus(codec.encodeToString(FocusRequest(id, minutes = 25))))
        store.setUnlocked(false)
        FocusNotification.update(context)
        assertEquals("Focus timer", running!!.title()); assertFalse("doctor" in running!!.extras.toString())
        later(25); ring()
        assertEquals("25m measured", ended!!.text()); assertFalse("doctor" in ended!!.extras.toString())
        ended!!.press("Finish"); assertNull(session())
    }

    @Test fun itIsThereAgainAfterThePhoneRestarted() {
        begin(); later(5)
        // The phone was off for four minutes: no notifications, no alarms, and its own count starts again.
        manager.cancelAll(); alarms.scheduledAlarms.toList().forEach { context.service<AlarmManager>().cancel(it.operation!!) }
        boot = "2"; later(4)
        runBlocking { DaylightAlerts.update(context, AlarmEvent.BOOT) }
        assertEquals(session()!!.endsAt, running!!.`when`)
        assertEquals(16 * 60_000L, session()!!.left)
        assertEquals(SystemClock.elapsedRealtime() + 16 * 60_000L, alarms.scheduledAlarms.single { shadowOf(it.operation).savedIntent.component!!.className == FocusReceiver::class.java.name }.triggerAtMs)
    }

    @Test fun aChangedClockMovesTheEndButNotTheLength() {
        begin(); later(5)
        shift = 3 * 3_600_000L
        runBlocking { DaylightAlerts.update(context, AlarmEvent.CLOCK) }
        assertEquals(time + 20 * 60_000L, running!!.`when`)
    }

    @Test fun theOpenAppFollowsTheShade() {
        val planner = Planner(context, store)
        begin(); planner.readFocus()
        running!!.press("Pause")
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("paused", planner.session!!.state)
        later(3); running!!.press("Resume"); later(2); running!!.press("Finish")
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertNull(planner.session)
        assertEquals("Focused for 2m", planner.message!!.text); assertNotNull(planner.message!!.change)
    }

    @Test fun theOpenAppFollowsAnotherTimeZoneAtOnce() {
        val planner = Planner(context, store)
        begin(); planner.readFocus()
        planner.clock = { java.time.Instant.ofEpochMilli(time).atZone(java.time.ZoneId.of("Pacific/Auckland")) }
        runBlocking { DaylightAlerts.update(context, AlarmEvent.TIME_ZONE) }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("Pacific/Auckland", planner.now.zone.id)
    }

    @Test fun itsButtonOpensTheSession() {
        begin()
        val intent = shadowOf(running!!.contentIntent).savedIntent
        val planner = Planner(context, store)
        planner.receive(intent)
        assertEquals("focus", planner.destinations.tryReceive().getOrNull())
        ok(store.finishFocus(session()!!.id)); planner.refresh()
        planner.receive(intent)
        assertEquals("today", planner.destinations.tryReceive().getOrNull())
    }
}
