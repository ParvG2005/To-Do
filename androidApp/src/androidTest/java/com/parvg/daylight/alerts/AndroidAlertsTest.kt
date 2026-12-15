package com.parvg.daylight.alerts

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.*
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import daylight.core.*
import daylight.store.SqlAlarmLedger
import daylight.store.openLockedStore
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AndroidAlertsTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext.applicationContext
    private val example = Delivery("owner", "occ", "alert", 1L, "Hidden title")

    @Test fun notificationChannelsAndAuthentication() {
        val manager = context.service<NotificationManager>()
        registerChannels(manager)
        assertEquals("Reminders", manager.getNotificationChannel(TASK).name.toString())
        assertEquals("Urgent deadlines", manager.getNotificationChannel(URGENT).name.toString())
        assertEquals("Tracker reminders", manager.getNotificationChannel(TRACKER).name.toString())
        val sample = notification(context, example)
        assertEquals(TASK, sample.channelId)
        assertTrue(sample.actions[0].actionIntent.isBroadcast)
        assertFalse(sample.actions[0].isAuthenticationRequired)
        val locked = notification(context, example.copy(isPrivate = true, urgent = true))
        assertEquals(URGENT, locked.channelId)
        assertEquals("Daylight reminder", locked.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertTrue(locked.actions[0].isAuthenticationRequired)
        assertEquals(listOf("Complete", "Snooze 10 min", "Snooze 1 hour"), locked.actions.map { it.title.toString() })
        assertTrue(locked.actions.drop(1).none { it.isAuthenticationRequired })
        assertTrue(locked.actions.all { it.actionIntent.isImmutable && it.actionIntent.isBroadcast })
        val tracker = notification(context, example.copy(category = "log", isPrivate = true))
        assertEquals(TRACKER, tracker.channelId)
        assertTrue(tracker.actions.first().actionIntent.isActivity)
        assertTrue(notification(context, example.copy(category = "quickLog")).actions.first().actionIntent.isBroadcast)
        assertTrue(notification(context, example.copy(category = "quickLog", isPrivate = true)).actions.first().actionIntent.isActivity)
        val intent = openAlert(context, example.copy(category = "log", isPrivate = true))
        val route = requireNotNull(DaylightAlerts.route(intent))
        assertEquals(example.ownerId, route.ownerId)
        assertTrue(route.title.isBlank())
        assertTrue(route.isPrivate)
    }

    @Test fun explainerOnlyOnFirstEligibleAlert() {
        assertNull(permissionStep(false, false, false, false, false))
        assertEquals(Explain.Notifications, permissionStep(false, false, true, false, false))
        assertNull(permissionStep(false, false, true, true, false))
        assertEquals(Explain.Exact, permissionStep(true, false, true, true, false))
        assertNull(permissionStep(true, false, true, true, true))
        assertNull(permissionStep(true, true, true, true, false))
    }

    @Test fun workerRefillsFromTheLedgerAndAdvancesCoverage() = runBlocking {
        val app = context
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder()
            .setExecutor(SynchronousExecutor()).build())
        val manager = WorkManager.getInstance(app)
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(app))
        val store = openLockedStore(app)
        fun command(input: Command): String? {
            val response = codec.parseToJsonElement(store.execute(codec.encodeToString<Command>(input))).jsonObject
            assertTrue(response.toString(), response.getValue("ok").jsonPrimitive.boolean)
            return response["id"]?.jsonPrimitive?.contentOrNull
        }
        val id = requireNotNull(command(CreateTask("Refill test", repeatRule =
            RepeatRule("daily", LocalDate.now().plusDays(1).toString(), times = listOf("09:00")),
            alerts = listOf(Alert(anchor = "occurrence")))))
        try {
            val ledger = SqlAlarmLedger(store)
            assertTrue(DaylightAlerts.update(app))
            assertEquals(60, ledger.pending().size)
            val prior = requireNotNull(DaylightAlerts.state.value.coverage)
            val row = ledger.pending().first { it.key.startsWith("dl:$id@") }
            val occurrence = ledger.deliveries(listOf(row)).single()
            assertTrue(store.respondToAlert(occurrence, "complete", false))
            val adapter = AlarmAdapter(app, app.service(), app.service<AlarmManager>(), false, emptySet())
            adapter.cancel(row)
            ledger.remove(row)
            assertEquals(59, ledger.pending().size)
            val work = OneTimeWorkRequestBuilder<AlertRefillWorker>().setInitialDelay(4, TimeUnit.HOURS).build()
            manager.enqueue(work).result.get(10, TimeUnit.SECONDS)
            driver.setInitialDelayMet(work.id)
            val final = withTimeout(20_000L) { manager.getWorkInfoByIdFlow(work.id).first { it?.state?.isFinished == true } }
            assertEquals(WorkInfo.State.SUCCEEDED, final?.state)
            assertEquals(60, ledger.pending().size)
            assertTrue(requireNotNull(DaylightAlerts.state.value.coverage) > prior)
        } finally {
            command(DeleteTasks(listOf(id)))
            command(DeleteNow(id, confirmed = true))
            DaylightAlerts.update(app)
        }
    }
}
