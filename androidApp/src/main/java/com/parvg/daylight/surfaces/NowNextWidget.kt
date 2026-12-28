package com.parvg.daylight.surfaces

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.*
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.layout.*
import androidx.glance.text.Text
import androidx.work.*
import com.parvg.daylight.R
import com.parvg.daylight.alerts.runningFocus
import daylight.core.*
import daylight.store.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.*

class NowNextReceiver : DaylightReceiver() {
    override val glanceAppWidget: GlanceAppWidget = NowNextWidget()
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        // A new widget has to be looked at again too, and what it shows decides when.
        refreshWidgets(context)
    }
}
internal class NowNextWidget : DaylightWidget(WidgetKind.NOW) {
    // Otherwise the preview is drawn at the smallest height, which has room for one line only.
    override val previewSizeMode = SizeMode.Responsive(setOf(DpSize(180.dp, 110.dp)))
}

/** One line of the widget. [open] is what a tap opens: "today", "focus" or "task" with its [id] and [occurrence]. */
internal data class WidgetRow(val label: String, val title: String, val open: String, val id: String? = null, val occurrence: String? = null, val locked: Boolean = false) {
    fun intent(context: Context) = route(context, open, id).apply {
        if (occurrence != null) data = data?.buildUpon()?.appendQueryParameter("occurrence", occurrence)?.build()
    }
}
/** It stays true until [until]. */
internal data class WidgetNow(val rows: List<WidgetRow> = emptyList(), val until: Long = 0)

/** Read with the locked store, so nothing here names Private work. */
internal fun DaylightStore.nowRows(at: ZonedDateTime, system24: Boolean, locale: Locale): WidgetNow {
    val view = codec.decodeFromJsonElement<NowAndNext>(codec.parseToJsonElement(nowAndNext()).jsonObject.getValue("focus"))
    val session = runningFocus()
    val use24 = when (readSnapshot().settings.timeFormat) { "12" -> false; "24" -> true; else -> system24 }
    val today = at.toLocalDate()
    fun time(ms: Long): String {
        val t = Instant.ofEpochMilli(ms).atZone(at.zone)
        val clock = t.format(DateTimeFormatter.ofPattern(if (use24) "HH:mm" else if (t.minute == 0) "h a" else "h:mm a", locale))
        return when (val date = t.toLocalDate()) { today -> clock; today.plusDays(1) -> "tomorrow $clock"; else -> date.format(DateTimeFormatter.ofPattern("EEE d MMM", locale)) + " " + clock }
    }
    fun row(item: NextItem, label: String) = if (item.locked) WidgetRow(label, PRIVATE, "today", locked = true)
        else WidgetRow(label, item.title.orEmpty(), "task", item.taskId, item.occurrenceId)
    val focus = session?.let { s ->
        val state = when {
            s.state == "paused" -> "paused"
            s.state == "over" -> "time is up"
            s.endsAt != null -> "until " + time(s.endsAt!!)
            else -> "since " + time(s.startedAt)
        }
        WidgetRow("Focus · $state", if (s.locked) PRIVATE else s.title ?: "Focus timer", "focus", locked = s.locked)
    }
    // The task in the session is not said again.
    fun NextItem.shown() = takeUnless { session?.taskId != null && it.taskId == session.taskId }
    val now = view.now?.shown()?.let { row(it, listOfNotNull("Now", it.end?.let { end -> "until " + time(end) }).joinToString(" · ")) }
    val next = view.next?.shown()?.let { row(it, "Next · " + (if (it.kind == "deadline") "due " else "") + time(it.start)) }
    return WidgetNow(listOfNotNull(focus, now, next), minOf(view.until, session?.endsAt?.takeIf { session.state == "running" } ?: Long.MAX_VALUE))
}
private const val PRIVATE = "Private"

@Composable
internal fun NowNextContent(context: Context, now: WidgetNow) {
    val colors = GlanceTheme.colors
    val today = actionStartActivity(route(context, "today"))
    // The session, then what is now, then what is next: a small widget keeps the first ones.
    val rows = now.rows.take(((LocalSize.current.height - 16.dp).value / 44).toInt().coerceIn(1, 3))
    Column(base().clickable(today).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (rows.isEmpty()) Text(context.getString(R.string.surface_now_empty), style = style(colors.onSurfaceVariant, 14))
        for (row in rows) Column(GlanceModifier.fillMaxWidth().defaultWeight().clickable(actionStartActivity(row.intent(context))),
            verticalAlignment = Alignment.CenterVertically) {
            Text(row.label, style = style(if (row === rows.first()) colors.primary else colors.onSurfaceVariant, 12, true), maxLines = 1)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (row.locked) { Glyph(R.drawable.surface_lock, colors.onSurfaceVariant, 15); Spacer(GlanceModifier.width(5.dp)) }
                Text(row.title, style = style(colors.onBackground, 15), maxLines = 1)
            }
        }
    }
}

/** Looks again when the first of what is shown stops being true. */
internal fun scheduleNow(context: Context) {
    val clock = SurfaceServices.environment.clock()
    val until = safely { openLockedStore(context).nowRows(ZonedDateTime.now(clock), DateFormat.is24HourFormat(context), Locale.getDefault()).until } ?: return
    val request = OneTimeWorkRequestBuilder<WidgetMidnightWorker>().setInitialDelay(nowDelay(until, clock.millis()), TimeUnit.MILLISECONDS).build()
    WorkManager.getInstance(context).enqueueUniqueWork("Daylight.WidgetNow", ExistingWorkPolicy.REPLACE, request)
}
/** Never at once, so that a clock that runs behind can't make it look again and again. */
internal fun nowDelay(until: Long, now: Long) = maxOf(until - now, 30_000L)

internal fun nowWidgets(context: Context) = AppWidgetManager.getInstance(context)?.getAppWidgetIds(ComponentName(context, NowNextReceiver::class.java)) ?: IntArray(0)
