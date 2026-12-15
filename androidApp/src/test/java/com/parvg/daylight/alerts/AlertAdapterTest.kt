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
        assertEquals(Notification.VISIBILITY_SECRET, note.visibility)
        assertEquals("Daylight reminder", note.extras.getCharSequence(Notification.EXTRA_TITLE))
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

    @Test fun deferPromptsUntilThereIsARealRequest() {
        assertNull(permissionStep(false, false, false, false, false))
        assertEquals(Explain.Notifications, permissionStep(false, false, true, false, false))
        assertNull(permissionStep(false, false, true, true, false))
        assertEquals(Explain.Exact, permissionStep(true, false, true, true, false))
        assertNull(permissionStep(true, false, true, true, true))
    }
}
