package com.parvg.daylight.alerts

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.util.Log
import androidx.work.*
import com.parvg.daylight.surfaces.SurfaceServices
import daylight.core.*
import daylight.scheduler.AlarmEvent
import daylight.scheduler.AlarmReconciler
import daylight.store.AlarmRow
import daylight.store.SqlAlarmLedger
import daylight.store.openLockedStore
import daylight.store.reconciliationWork
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.File
import java.util.concurrent.TimeUnit

data class AlertStatus(
    val loaded: Boolean = false,
    val allowed: Boolean = false,
    val exact: Boolean = false,
    val blocked: Set<String> = emptySet(),
    val hasAlerts: Boolean = false,
    val coverage: String? = null,
    /** By owner, the alerts with no date scheduled. A repeat always has later dates that must wait, which is no fault. */
    val beyond: Map<String, List<String>> = emptyMap(),
    val failures: Map<String, String> = emptyMap(),
    val scheduled: Int = 0
) {
    /** Whether [alertId] will not ring. With the [day] of a repeat it is about that date: what [coverage] reaches has rung or will. */
    fun misses(ownerId: String, alertId: String, day: String? = null) =
        alertId in beyond[ownerId].orEmpty() && (day == null || coverage == null || day > coverage)
}

/** Of the alerts with a date [beyond] the queue, those that have none in it. */
internal fun silent(beyond: Map<String, List<String>>, pending: List<AlarmRow>): Map<String, List<String>> {
    val rings = pending.mapTo(hashSetOf()) { it.key.substringAfterLast('/') }
    return beyond.mapValues { (_, alerts) -> alerts.filter { it !in rings } }.filterValues { it.isNotEmpty() }
}

internal inline fun <reified T : Any> Context.service(): T = requireNotNull(getSystemService(T::class.java))

object DaylightAlerts {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    internal val mutableState = MutableStateFlow(AlertStatus())
    val state: StateFlow<AlertStatus> = mutableState.asStateFlow()
    /** In-app overlay only. Every alert is posted to the shade first; see [AlarmAdapter.post]. */
    internal val banners = MutableSharedFlow<Delivery>(extraBufferCapacity = 8)

    internal fun showBanner(item: Delivery): Boolean =
        banners.subscriptionCount.value > 0 && banners.tryEmit(item)

    /** Same "EEE d MMM" label as Settings; falls back to the raw ISO date. */
    internal fun coverageLabel(date: String): String = runCatching {
        java.time.LocalDate.parse(date).format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM"))
    }.getOrDefault(date)

    fun route(intent: Intent?): Delivery? = intent?.takeIf { it.action == OPEN }?.delivery()

    fun start(context: Context) {
        val app = context.applicationContext
        if (!app.service<UserManager>().isUserUnlocked) return
        registerChannels(app.service())
        WorkManager.getInstance(app).enqueueUniquePeriodicWork("daylight-alert-refill", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<AlertRefillWorker>(4, TimeUnit.HOURS).build())
        refresh(app)
    }

    fun refresh(context: Context) {
        val app = context.applicationContext
        scope.launch { update(app) }
    }

    fun reason(context: Context, ownerId: String, alertId: String, channel: String = TASK, day: String? = null): String? {
        val current = state.value
        val manager = context.service<NotificationManager>()
        return when {
            !manager.areNotificationsEnabled() -> "Notifications are off"
            manager.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE ->
                "Turned off in Android settings"
            current.misses(ownerId, alertId, day) -> current.coverage?.let { "Alerts scheduled through ${coverageLabel(it)}" }
                ?: "Outside the current alert queue"
            else -> current.failures.entries.firstOrNull { it.key.endsWith("/$alertId") }?.value
        }
    }

    internal fun receive(context: Context, intent: Intent, done: BroadcastReceiver.PendingResult) {
        val app = context.applicationContext
        scope.launch {
            try {
                val event = when (intent.action) {
                    Intent.ACTION_BOOT_COMPLETED -> AlarmEvent.BOOT
                    Intent.ACTION_MY_PACKAGE_REPLACED -> AlarmEvent.PACKAGE_REPLACED
                    Intent.ACTION_TIMEZONE_CHANGED -> AlarmEvent.TIME_ZONE
                    Intent.ACTION_TIME_CHANGED -> AlarmEvent.CLOCK
                    AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> AlarmEvent.EXACT_ACCESS
                    else -> AlarmEvent.UPDATE
                }
                update(app, event, intent)
            } finally { done.finish() }
        }
    }

    // Serialise every notification action, OS callback, edit and worker in this process.
    internal suspend fun update(
        app: Context, event: AlarmEvent = AlarmEvent.UPDATE, intent: Intent? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (!app.service<UserManager>().isUserUnlocked) return@withContext false
        // Its own notification and alarm: gone after a restart, and moved by the same events.
        runCatching { FocusNotification.update(app); FocusNotification.changes.tryEmit(null) }
            .onFailure { Log.w("DaylightAlerts", "Focus deferred (${it.javaClass.simpleName})") }
        lock.withLock {
            try {
                if (intent != null && intent.action in setOf("complete", "snooze10", "snooze60", "quickLog"))
                    processAction(app, intent)
                reconcile(app, event)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                Log.w("DaylightAlerts", "Scheduling deferred (${failure.javaClass.simpleName})")
                false
            }
        }
    }

    private fun reconcile(app: Context, event: AlarmEvent): Boolean {
        val alarms = app.service<AlarmManager>()
        val manager = app.service<NotificationManager>()
        val allowed = manager.areNotificationsEnabled()
        val blocked = manager.notificationChannels.filter { it.importance == NotificationManager.IMPORTANCE_NONE }
            .mapTo(mutableSetOf()) { it.id }
        val store = openLockedStore(app)
        val book = SqlAlarmLedger(store)
        val marker = File(app.noBackupFilesDir, "daylight-alarm-installation")
        val hasMarker = marker.exists()
        val work = store.reconciliationWork()
        val device = AlarmAdapter(app, manager, alarms, work.banner, blocked)
        val result = AlarmReconciler(book, device).apply(work, store.alertZone(), System.currentTimeMillis(),
            allowed, alarms.canScheduleExactAlarms(), hasMarker, event, store::prepareChanges)
        if (!hasMarker) marker.createNewFile()
        val changed = result.changes
        val acknowledged = store.acknowledgeChanges(changed.revision, result.failures)
        val pending = book.pending()
        mutableState.value = AlertStatus(true, allowed, alarms.canScheduleExactAlarms(), blocked,
            work.candidates.isNotEmpty() || work.reserved > 0, changed.coverage, silent(changed.beyond, pending), result.failures, pending.size)
        if (app.isDebuggable) Log.d("DaylightAlerts", "event=$event rebuilt=${result.rebuilt} pending=${pending.size} " +
            "exact=${pending.count { it.exact }} posted=${result.posted} failures=${result.failures.size}")
        if (!acknowledged) refresh(app)
        return acknowledged && result.failures.isEmpty()
    }

    private fun processAction(app: Context, intent: Intent) {
        val delivery = intent.delivery() ?: return
        val action = intent.action ?: return
        val manager = app.service<NotificationManager>()
        val store = openLockedStore(app)
        val ok = when {
            action == "quickLog" -> {
                if (delivery.isPrivate || delivery.category != "quickLog") false
                else {
                    val command = LogEntry(delivery.ownerId, occurrenceId = delivery.occurrenceId,
                        alertId = delivery.alertId, quick = true)
                    codec.parseToJsonElement(store.execute(codec.encodeToString<Command>(command)))
                        .jsonObject["ok"]?.jsonPrimitive?.booleanOrNull == true
                }
            }
            else -> {
                // Android authenticates this specific PendingIntent. A newly-private task with an
                // old public action must fail the shared store's own privacy check.
                val authenticated = delivery.isPrivate && action == "complete" &&
                    !app.service<KeyguardManager>().isDeviceLocked
                store.respondToAlert(delivery, action, authenticated)
            }
        }
        if (ok) SurfaceServices.afterCommit(app)
        // A rejected Complete on a task that is still actionable but now Private (its list became
        // Private after posting, or the device stayed locked) is replaced in place by the Private
        // version: redacted title, Complete behind device authentication, and a tap that opens the
        // app at the lock. Android 12+ blocks activity starts from a notification-action receiver
        // (trampoline), so the notification itself is the way into the app.
        val locked = if (ok || action != "complete") null else
            SqlAlarmLedger(store).deliveries(listOf(AlarmRow(delivery.key, delivery.fireAt, false, 0)))
                .firstOrNull { it.isPrivate }
        if (locked != null) postNow(app, manager, locked.redacted())
        else manager.cancel(delivery.key, REMINDER_ID) // iOS dismisses after every action, even a rejected one.
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun postNow(app: Context, manager: NotificationManager, item: Delivery) {
        if (manager.areNotificationsEnabled()) manager.notify(item.key, REMINDER_ID, notification(app, item))
        else manager.cancel(item.key, REMINDER_ID)
    }
}

internal val Context.isDebuggable get() =
    applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0

class AlertReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        DaylightAlerts.receive(context, intent, goAsync())
    }
}

class AlarmResetReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        DaylightAlerts.receive(context, intent, goAsync())
    }
}

class AlertRefillWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork() =
        if (DaylightAlerts.update(applicationContext)) Result.success() else Result.retry()
}
