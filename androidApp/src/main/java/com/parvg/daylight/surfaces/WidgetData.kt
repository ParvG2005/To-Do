package com.parvg.daylight.surfaces

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.text.format.DateFormat
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.work.*
import com.parvg.daylight.alerts.DaylightAlerts
import com.parvg.daylight.progressAnswer
import com.parvg.daylight.track.quickIncrement
import daylight.core.*
import daylight.store.openLockedStore
import daylight.store.androidPlan
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun route(context: Context, destination: String, id: String? = null): Intent {
    val uri = Uri.Builder().scheme("daylight").authority(destination)
    if (id != null) uri.appendPath(id)
    return Intent(Intent.ACTION_VIEW, uri.build()).setClassName(context, "com.parvg.daylight.MainActivity")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
}

internal fun captureTileIntent(context: Context): PendingIntent = PendingIntent.getActivity(
    context, 0, route(context, "capture"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
)

internal fun launchCaptureTile(locked: Boolean, unlock: (() -> Unit) -> Unit, open: () -> Unit) {
    if (locked) unlock(open) else open()
}

class CaptureTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply { state = Tile.STATE_INACTIVE; updateTile() }
    }
    override fun onClick() {
        super.onClick()
        launchCaptureTile(isLocked, { action -> unlockAndRun { action() } }) {
            startActivityAndCollapse(captureTileIntent(this))
        }
    }
}

/** [due]: [label] says when it is due, not when to work on it. [waiting]: other tasks must finish first. Ticking it opens it in the app, where that question is asked. */
internal data class WidgetTask(val id: String, val occurrence: String?, val title: String, val time: String, val waiting: Boolean = false,
    val due: Boolean = false) {
    val label get() = if (due) "Due " + time.ifEmpty { "today" } else time
    fun complete() = CompleteTasks(listOf(id), true, occurrenceId = occurrence)
}
/** [done] of [planned] is what My progress says about today, so what was never planned for today is in neither. */
internal data class WidgetDay(val tasks: List<WidgetTask> = emptyList(), val done: Int = 0, val hidden: Int = 0, val planned: Int = 0) {
    val remaining get() = tasks.size + hidden
}
internal sealed interface WidgetTracker {
    data object Missing : WidgetTracker
    data object Locked : WidgetTracker
    data class Public(val id: String, val name: String, val icon: String, val color: String,
        val value: Double, val goal: Double?, val quick: Boolean) : WidgetTracker
}
internal data class WidgetData(
    val appearance: String = "system",
    val today: WidgetDay = WidgetDay(),
    val tracker: WidgetTracker = WidgetTracker.Missing,
    val now: WidgetNow = WidgetNow()
)
internal fun TrackData.choices() = trackers.filter { it.deletedAt == null && !it.archived && !it.isPrivate }

internal fun TrackData.widgetTracker(id: String?): WidgetTracker {
    val t = trackers.find { it.id == id && !it.archived && it.deletedAt == null } ?: return WidgetTracker.Missing
    if (t.isPrivate) return WidgetTracker.Locked
    val stats = progress.find { it.trackerId == id }
    return WidgetTracker.Public(t.id, t.name, t.starterKind.orEmpty(), t.color,
        if (t.goal == null) stats?.todayCount?.toDouble() ?: 0.0 else stats?.total ?: 0.0,
        t.goal?.target, t.quickIncrement)
}

internal fun projectDay(snapshot: Snapshot, plan: Plan, zone: ZoneId, system24: Boolean, locale: Locale, progress: PeriodProgress? = null): WidgetDay {
    val day = plan.days.firstOrNull() ?: return WidgetDay()
    val excluded = snapshot.lists.filter { it.isPrivate || it.archived || it.deletedAt != null }.mapTo(hashSetOf()) { it.id }
    val tasks = snapshot.tasks.filter { it.deletedAt == null && it.listId !in excluded }.associateBy { it.id }
    val use24 = when (snapshot.settings.timeFormat) { "12" -> false; "24" -> true; else -> system24 }
    val seen = mutableSetOf<String>()
    val items = (plan.overdue + day.events).mapNotNull { event ->
        val task = tasks[event.taskId] ?: return@mapNotNull null
        if (event.locked || !seen.add(event.occurrenceId ?: event.taskId)) return@mapNotNull null
        if (event.done) return@mapNotNull null
        val time = event.start.epochMillis?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalTime() }
            ?: event.start.time?.let(LocalTime::parse)
        val formatted = time?.let {
            val format = if (use24) "HH:mm" else if (it.minute == 0) "h a" else "h:mm a"
            it.format(DateTimeFormatter.ofPattern(format, locale))
        }.orEmpty()
        val due = event.kind == "deadline"
        // A late one names its day instead of a time that has passed.
        val label = if (!due || event.start.date == day.date) formatted
            else LocalDate.parse(event.start.date).format(DateTimeFormatter.ofPattern("EEE d MMM", locale))
        WidgetTask(task.id, event.occurrenceId, task.title, label, event.blockedBy.isNotEmpty(), due)
    }
    return WidgetDay(items, progress?.done?.size ?: 0, day.privateCount, progress?.planned?.size ?: 0)
}

internal fun readWidgets(context: Context, today: Boolean = false, trackerId: String? = null, now: Boolean = false): WidgetData {
    val store = openLockedStore(context)
    val snapshot = store.readSnapshot()
    val clock = SurfaceServices.environment.clock()
    val date = LocalDate.now(clock).toString()
    return WidgetData(snapshot.settings.appearance,
        if (today) projectDay(snapshot, store.androidPlan(date, date, null, null),
            clock.zone, DateFormat.is24HourFormat(context), context.resources.configuration.locales[0],
            store.progressAnswer(ProgressRequest("day", date)).view?.current) else WidgetDay(),
        snapshot.tracking?.widgetTracker(trackerId) ?: WidgetTracker.Missing,
        if (now) store.nowRows(ZonedDateTime.now(clock), DateFormat.is24HourFormat(context), context.resources.configuration.locales[0]) else WidgetNow())
}

internal val selected = stringPreferencesKey("tracker")
internal val revision = longPreferencesKey("revision")
internal val owner = ActionParameters.Key<String>("owner")
internal val occurrence = ActionParameters.Key<String>("occurrence")

class CompleteWidgetTask : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) =
        withContext(Dispatchers.IO) {
            // Revalidate against a locked projection. A stale callback must never complete a new occurrence.
            val task = readWidgets(context, today = true).today.tasks.find {
                it.id == parameters[owner] && it.occurrence.orEmpty() == parameters[occurrence].orEmpty()
            }
            if (task != null && !task.waiting && openLockedStore(context).command(task.complete()).succeeded) DaylightAlerts.refresh(context)
            updateWidgets(context)
        }
}

class LogWidgetEntry : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) =
        withContext(Dispatchers.IO) {
            val id = TrackerWidget().getAppWidgetState<Preferences>(context, glanceId)[selected]
            val tracker = readWidgets(context, trackerId = id).tracker as? WidgetTracker.Public
            if (tracker?.quick == true && tracker.id == parameters[owner]) {
                val result = openLockedStore(context).command(LogEntry(tracker.id, quick = true))
                if (result.succeeded) {
                    DaylightAlerts.refresh(context)
                    result.resultId?.let { safely { SurfaceServices.writeManual(context, it, locked = true) } }
                }
            }
            updateWidgets(context)
        }
}

internal fun midnightDelay(clock: java.time.Clock): Duration {
    val now = ZonedDateTime.now(clock)
    return Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay(now.zone))
}

internal fun scheduleMidnight(context: Context) {
    val request = OneTimeWorkRequestBuilder<WidgetMidnightWorker>()
        .setInitialDelay(midnightDelay(SurfaceServices.environment.clock()).toMillis(), TimeUnit.MILLISECONDS).build()
    WorkManager.getInstance(context).enqueueUniqueWork("Daylight.WidgetMidnight", ExistingWorkPolicy.REPLACE, request)
}

internal suspend fun updateWidgets(context: Context) {
    val manager = AppWidgetManager.getInstance(context) ?: return
    val glance = GlanceAppWidgetManager(context)
    var active = false
    suspend fun update(receiver: Class<*>, widget: GlanceAppWidget) {
        for (id in manager.getAppWidgetIds(ComponentName(context, receiver))) {
            active = true
            safely {
                val key = glance.getGlanceIdBy(id)
                // Invalidate even a currently running Glance composition. Do not cache titles in preferences.
                updateAppWidgetState(context, key) { it[revision] = (it[revision] ?: 0) + 1 }
                widget.update(context, key)
            }
        }
    }
    update(TodayReceiver::class.java, TodayWidget())
    update(TrackerReceiver::class.java, TrackerWidget())
    update(CaptureReceiver::class.java, CaptureWidget())
    update(NowNextReceiver::class.java, NowNextWidget())
    if (nowWidgets(context).isNotEmpty()) scheduleNow(context)
    if (active) scheduleMidnight(context)
}

class WidgetMidnightWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        updateWidgets(applicationContext)
        return Result.success()
    }
}

class WidgetClockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action in setOf(Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED)) {
            refreshWidgets(context)
        }
    }
}

/** Makes every widget again, from a place that can't wait for it. */
internal fun refreshWidgets(context: Context) {
    WorkManager.getInstance(context).enqueueUniqueWork("Daylight.WidgetClock", ExistingWorkPolicy.REPLACE,
        OneTimeWorkRequestBuilder<WidgetMidnightWorker>().build())
}
