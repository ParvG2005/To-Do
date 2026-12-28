package com.parvg.daylight.alerts

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.parvg.daylight.R
import com.parvg.daylight.clockText
import com.parvg.daylight.duration
import com.parvg.daylight.surfaces.SurfaceServices
import com.parvg.daylight.surfaces.route
import daylight.core.FocusView
import daylight.core.codec
import daylight.store.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.serialization.json.*

internal const val FOCUS = "focus"
internal const val FOCUS_END = "focusEnd"
internal const val FOCUS_ID = 2
internal const val FOCUS_END_ID = 3
/** What the button after a timer adds, in minutes. */
internal const val MORE = 5
private const val TIME_UP = "timeUp"

/** The session of this phone, or null. */
internal fun DaylightStore.runningFocus(): FocusView? =
    codec.parseToJsonElement(focusSession()).jsonObject["session"]?.takeIf { it !is JsonNull }?.let { codec.decodeFromJsonElement(it) }

/** The Focus session outside the app: one ongoing notification while there is a session, and one alert when a timer
 * reaches its end. Both are drawn from the session as it is saved, so they can be made again at any time. */
object FocusNotification {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Always the locked library: a notification can be read on the lock screen, so it never names Private work. */
    internal var library: (Context) -> DaylightStore = ::openLockedStore
    /** The session may have changed outside the screens. With an answer: it was finished, and this is what was saved. */
    internal val changes = MutableSharedFlow<String?>(extraBufferCapacity = 8)

    fun refresh(context: Context) {
        val app = context.applicationContext
        scope.launch { update(app) }
        SurfaceServices.afterCommit(app)
    }

    /** Makes the notification and the alarm match the session. */
    @SuppressLint("MissingPermission")
    @Synchronized internal fun update(context: Context) {
        val view = library(context).runningFocus()
        val manager = context.service<NotificationManager>()
        setAlarm(context, view?.left?.takeIf { view.state == "running" })
        if (view?.state != "over") manager.cancel(FOCUS, FOCUS_END_ID)
        if (view == null || view.state == "over") manager.cancel(FOCUS, FOCUS_ID)
        if (view == null || !manager.areNotificationsEnabled()) return
        if (view.state != "over") return manager.notify(FOCUS, FOCUS_ID, note(context, view))
        // Told once. When it was swiped away it stays away, also after the app was opened.
        val told = context.getSharedPreferences("focus-notification", Context.MODE_PRIVATE)
        val end = "${view.id}/${view.length}"
        if (told.getString("ended", null) == end) return
        manager.notify(FOCUS, FOCUS_END_ID, note(context, view))
        told.edit().putString("ended", end).apply()
    }

    /** By the time since the phone started, as the session counts: a changed clock moves nothing. */
    @SuppressLint("ScheduleExactAlarm")
    private fun setAlarm(context: Context, left: Long?) {
        val alarms = context.service<AlarmManager>()
        val ring = button(context, TIME_UP, "")
        if (left == null) return alarms.cancel(ring)
        val at = SystemClock.elapsedRealtime() + left
        if (alarms.canScheduleExactAlarms()) try {
            return alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, ring)
        } catch (_: SecurityException) {
            // The permission can go between the question and the call.
        }
        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, ring)
    }

    private fun button(context: Context, action: String, id: String): PendingIntent = PendingIntent.getBroadcast(context, 0,
        Intent(context, FocusReceiver::class.java).setAction(action).setData(Uri.Builder().scheme("daylight-focus").authority("session").appendPath(id).build()),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun note(context: Context, view: FocusView): Notification {
        val icon = Icon.createWithResource(context, R.drawable.ic_notification)
        val over = view.state == "over"
        val measured = duration((view.elapsed / 60_000).toInt())
        val builder = Notification.Builder(context, if (over) FOCUS_END else FOCUS)
            .setSmallIcon(icon).setColor(noteColor(context))
            .setContentTitle(if (over) "Time is up" else view.title ?: "Focus timer")
            .setContentIntent(PendingIntent.getActivity(context, 0, route(context, "focus"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setCategory(if (over) Notification.CATEGORY_ALARM else Notification.CATEGORY_STOPWATCH)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(!over).setOnlyAlertOnce(true).setAllowSystemGeneratedContextualActions(false)
        val left = view.left
        val start = view.endsAt ?: view.countFrom
        when {
            over -> builder.setContentText(listOfNotNull(view.title, "$measured measured").joinToString(" · ")).setWhen(view.endsAt ?: 0).setShowWhen(true)
            view.state == "paused" -> builder.setShowWhen(false)
                .setContentText(if (left == null) "Paused at ${clockText(view.elapsed)}" else "Paused · ${duration(((left + 59_999) / 60_000).toInt())} left")
            start != null -> builder.setContentText(if (left == null) "Stopwatch" else "Timer of ${duration((view.length!! / 60_000).toInt())}")
                .setUsesChronometer(true).setChronometerCountDown(left != null).setWhen(start).setShowWhen(true)
        }
        fun action(label: String, name: String) = builder.addAction(Notification.Action.Builder(icon, label, button(context, name, view.id)).build())
        when (view.state) { "over" -> action("Add $MORE min", "more"); "paused" -> action("Resume", "resume"); else -> action("Pause", "pause") }
        action("Finish", "finish")
        return builder.build()
    }

    /** One button, or the end of a timer. A button that belongs to an older session does nothing. */
    internal fun act(context: Context, intent: Intent) {
        val store = library(context)
        val id = intent.data?.lastPathSegment
        val mine = store.runningFocus()?.id == id
        var finished: String? = null
        when (intent.action.takeIf { mine }) {
            "pause" -> store.pauseFocus()
            "resume" -> store.resumeFocus()
            "more" -> store.extendFocus(MORE)
            "finish" -> finished = store.finishFocus(id!!)
        }
        update(context)
        changes.tryEmit(finished)
        // The Now & Next widget shows the session, also at the end of its timer.
        SurfaceServices.afterCommit(context)
    }

    internal fun receive(context: Context, intent: Intent, done: BroadcastReceiver.PendingResult) {
        val app = context.applicationContext
        scope.launch {
            try { act(app, intent) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { Log.w("DaylightFocus", "Not done (${failure.javaClass.simpleName})") }
            finally { done.finish() }
        }
    }
}

class FocusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = FocusNotification.receive(context, intent, goAsync())
}
