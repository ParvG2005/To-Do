package com.parvg.daylight.alerts

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import daylight.core.Delivery
import daylight.store.AlarmRow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AlertAdapterTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val delivery = Delivery("t", "t@2030-12-10T10:00", "a1", 1_923_000_000_000L, "Private title")

    @Test fun pendingIntentSurvivesSchedulingAndCancelRemovesItsIdentity() {
        val adapter = AlarmAdapter(context, context.service(), context.service(), false, emptySet())
        val row = AlarmRow(delivery.key, delivery.fireAt, false, 99)
        assertFalse(adapter.exists(row))
        assertFalse(adapter.schedule(row))
        assertTrue(adapter.exists(row))
        assertFalse(adapter.exists(row.copy(fireAt = row.fireAt + 500)))
        assertFalse(adapter.exists(row.copy(key = "different")))
        adapter.cancel(row)
        assertFalse(adapter.exists(row))
    }

    @Test fun privateTitleIsRedactedAndOnlyCompleteRequiresDeviceAuthentication() {
        val request = delivery.copy(isPrivate = true, urgent = true)
        val note = notification(context, request)
        assertEquals(Notification.VISIBILITY_PRIVATE, note.visibility)
        assertEquals("Daylight reminder", note.extras.getCharSequence(Notification.EXTRA_TITLE))
        val lockScreen = requireNotNull(note.publicVersion)
        assertEquals("Daylight reminder", lockScreen.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertTrue(lockScreen.actions.isNullOrEmpty())
        assertNull(lockScreen.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertFalse(lockScreen.toString().contains("Private title"))
        assertNull(notification(context, delivery).publicVersion)
        assertEquals(URGENT, note.channelId)
        assertTrue(note.actions[0].isAuthenticationRequired)
        assertTrue(note.actions.drop(1).none { it.isAuthenticationRequired })
        assertEquals("", DaylightAlerts.route(openAlert(context, request))?.title)
        assertTrue(note.actions.all { it.actionIntent.isImmutable })
    }

    @Test fun trackerLogOpensAnActivityUnlessPublicQuickLogIsAvailable() {
        val manager = context.service<NotificationManager>()
        registerChannels(manager)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel(URGENT).importance)
        val tracker = delivery.copy(category = "log")
        assertEquals(TRACKER, notification(context, tracker).channelId)
        assertTrue(notification(context, tracker).actions[0].actionIntent.isActivity)
        val quick = delivery.copy(category = "quickLog")
        assertTrue(notification(context, quick).actions[0].actionIntent.isBroadcast)
        assertTrue(notification(context, quick.copy(isPrivate = true)).actions[0].actionIntent.isActivity)
    }

    @Test fun foregroundAlertsAlwaysReachTheShadeAndAreSilentOnlyWithBannersOff() {
        val manager = context.service<NotificationManager>()
        registerChannels(manager)
        val shade = org.robolectric.Shadows.shadowOf(manager)
        fun posted(banner: Boolean, front: Boolean, item: Delivery = delivery): Notification {
            manager.cancelAll()
            AlarmAdapter(context, manager, context.service(), banner, emptySet()) { front }.post(item)
            return requireNotNull(shade.getNotification(item.key, REMINDER_ID)) { "banner=$banner front=$front" }
        }
        for (front in listOf(true, false)) {
            val note = posted(banner = true, front = front)
            assertNull(note.group)
            assertEquals(TASK, note.channelId)
            assertEquals(3, note.actions.size)
        }
        val silent = posted(banner = false, front = true)
        assertEquals("daylight.quiet", silent.group)
        assertEquals(Notification.GROUP_ALERT_SUMMARY, silent.groupAlertBehavior)
        assertNull(posted(banner = false, front = false).group)
        assertNull(posted(banner = true, front = true, item = delivery.copy(urgent = true)).group)
        manager.cancelAll()
        AlarmAdapter(context, manager, context.service(), true, setOf(TASK)) { true }.post(delivery)
        assertNull(shade.getNotification(delivery.key, REMINDER_ID))
    }

    @Test fun coverageUsesTheSettingsDateLabel() {
        assertEquals(java.time.LocalDate.parse("2027-01-08")
            .format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM")), DaylightAlerts.coverageLabel("2027-01-08"))
        assertEquals("soon", DaylightAlerts.coverageLabel("soon"))
    }

    @Test fun deferPromptsUntilThereIsARealRequest() {
        assertNull(permissionStep(false, false, false, false, false))
        assertEquals(Explain.Notifications, permissionStep(false, false, true, false, false))
        assertNull(permissionStep(false, false, true, true, false))
        assertEquals(Explain.Exact, permissionStep(true, false, true, true, false))
        assertNull(permissionStep(true, false, true, true, true))
    }
}
