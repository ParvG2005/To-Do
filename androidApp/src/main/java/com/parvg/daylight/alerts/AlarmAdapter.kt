package com.parvg.daylight.alerts

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import com.parvg.daylight.MainActivity
import com.parvg.daylight.R
import daylight.core.Delivery
import daylight.core.codec
import daylight.scheduler.AlarmDevice
import daylight.store.AlarmRow
import kotlinx.serialization.encodeToString

internal const val FIRE = "com.parvg.daylight.ALARM"
internal const val OPEN = "com.parvg.daylight.OPEN_ALERT"
internal const val DELIVERY = "com.parvg.daylight.delivery"
internal const val REMINDER_ID = 1
internal const val TASK = "task"
internal const val URGENT = "urgent"
internal const val TRACKER = "tracker"
internal const val PRIVATE_TITLE = "Daylight reminder"
internal val channels = mapOf(TASK to "Reminders", URGENT to "Urgent deadlines", TRACKER to "Tracker reminders",
    FOCUS to "Focus timer", FOCUS_END to "End of a focus timer")

internal fun Delivery.channel() = when {
    category != "task" -> TRACKER
    urgent -> URGENT
    else -> TASK
}

internal fun registerChannels(manager: NotificationManager) {
    manager.createNotificationChannels(channels.map { (id, label) ->
        NotificationChannel(id, label, when (id) {
            URGENT, FOCUS_END -> NotificationManager.IMPORTANCE_HIGH
            FOCUS -> NotificationManager.IMPORTANCE_LOW
            else -> NotificationManager.IMPORTANCE_DEFAULT
        })
    })
}

private fun identity(key: String, fireAt: Long, action: String): Uri =
    Uri.Builder().scheme("daylight-alarm").authority(action).appendPath(key).appendPath(fireAt.toString()).build()

internal fun Intent.delivery() = getStringExtra(DELIVERY)?.takeIf { it.length < 4096 }?.let {
    runCatching { codec.decodeFromString<Delivery>(it) }.getOrNull()
}

internal fun openAlert(context: Context, delivery: Delivery): Intent =
    Intent(context, MainActivity::class.java).setAction(OPEN)
        .setData(identity(delivery.key, delivery.fireAt, OPEN))
        .putExtra(DELIVERY, codec.encodeToString(delivery.copy(title = "")))
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

internal fun noteColor(context: Context) = if ((context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
    android.content.res.Configuration.UI_MODE_NIGHT_YES) 0xff8c9bff.toInt() else 0xff2740e8.toInt()

/** [quiet]: post to the shade without sound, vibration or heads-up (quiet hours, or banners off in front). */
internal fun notification(context: Context, item: Delivery, quiet: Boolean = item.silent): Notification {
    val delivery = item.redacted()
    val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    val open = PendingIntent.getActivity(context, 0, openAlert(context, delivery), flags)
    val icon = Icon.createWithResource(context, R.drawable.ic_notification)
    val color = noteColor(context)
    val builder = Notification.Builder(context, delivery.channel())
        .setContentTitle(delivery.title)
        .setSmallIcon(icon)
        .setColor(color)
        .setCategory(Notification.CATEGORY_REMINDER)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true)
        .setWhen(delivery.fireAt).setShowWhen(true)
        .setAllowSystemGeneratedContextualActions(false)
    // iOS shows "Daylight reminder" on the lock screen for Private lists. The public version is
    // built from constants only, so nothing from the task can reach a secure lock screen.
    if (delivery.isPrivate) builder.setPublicVersion(Notification.Builder(context, delivery.channel())
        .setContentTitle(PRIVATE_TITLE).setSmallIcon(icon).setColor(color)
        .setCategory(Notification.CATEGORY_REMINDER).setWhen(delivery.fireAt).setShowWhen(true).build())
    if (quiet) builder.setGroup("daylight.quiet").setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
    fun action(label: String, name: String, authenticate: Boolean = false) {
        val intent = Intent(context, AlertReceiver::class.java).setAction(name)
            .setData(identity(delivery.key, delivery.fireAt, name))
            .putExtra(DELIVERY, codec.encodeToString(delivery.copy(title = "")))
        val pending = PendingIntent.getBroadcast(context, 0, intent, flags)
        builder.addAction(Notification.Action.Builder(icon, label, pending)
            .setAuthenticationRequired(authenticate).build())
    }
    when {
        delivery.category == TASK -> action("Complete", "complete", delivery.isPrivate)
        delivery.category == "quickLog" && !delivery.isPrivate -> action("Log", "quickLog")
        else -> builder.addAction(Notification.Action.Builder(icon, "Log", open).build())
    }
    action("Snooze 10 min", "snooze10")
    action("Snooze 1 hour", "snooze60")
    return builder.build()
}

internal class AlarmAdapter(
    private val context: Context,
    private val notifications: NotificationManager,
    private val alarms: AlarmManager,
    private val banner: Boolean,
    private val blocked: Set<String>,
    private val inFront: () -> Boolean = ::appInFront
) : AlarmDevice {
    private fun alarm(row: AlarmRow, create: Boolean): PendingIntent? {
        val intent = Intent(context, AlertReceiver::class.java).setAction(FIRE)
            .setData(identity(row.key, row.fireAt, FIRE))
        return PendingIntent.getBroadcast(context, row.requestCode, intent, PendingIntent.FLAG_IMMUTABLE or
            (if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE))
    }

    override fun exists(row: AlarmRow) = alarm(row, false) != null
    override fun cancel(row: AlarmRow) {
        alarm(row, false)?.let { alarms.cancel(it); it.cancel() }
    }

    @SuppressLint("ScheduleExactAlarm")
    override fun schedule(row: AlarmRow): Boolean {
        val operation = requireNotNull(alarm(row, true))
        if (row.exact) try {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, row.fireAt, operation)
            return true
        } catch (_: SecurityException) {
            // The special-access grant may change between permission check and the binder call.
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, row.fireAt, operation)
        return false
    }

    @SuppressLint("MissingPermission")
    override fun post(delivery: Delivery) {
        if (context.isDebuggable) android.util.Log.d("DaylightAlerts", "latenessMs=${System.currentTimeMillis() - delivery.fireAt}")
        if (delivery.channel() in blocked) return
        // Always post to the shade (04: the alarm row is deleted only once its notification is
        // posted). In front, iOS presents [.banner, .sound] with banners on and nothing with
        // them off; Android keeps the notification either way, silent when banners are off.
        val front = inFront()
        notifications.notify(delivery.key, REMINDER_ID, notification(context, delivery, delivery.silent || (front && !banner)))
        // Channels below IMPORTANCE_HIGH make no heads-up, so add the in-app banner on top.
        if (front && banner && !delivery.silent && (notifications.getNotificationChannel(delivery.channel())?.importance
                ?: NotificationManager.IMPORTANCE_DEFAULT) < NotificationManager.IMPORTANCE_HIGH)
            DaylightAlerts.showBanner(delivery.redacted())
    }
}

/** True while one of Daylight's activities is on top (including multi-resume split screen). */
internal fun appInFront(): Boolean = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
    .importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
