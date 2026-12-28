package com.parvg.daylight.surfaces

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.os.Build
import androidx.collection.intSetOf
import androidx.datastore.preferences.core.Preferences
import androidx.glance.appwidget.state.getAppWidgetState
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.*
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.*
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.layout.*
import androidx.glance.material3.ColorProviders
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.parvg.daylight.R
import java.text.NumberFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

abstract class DaylightReceiver : GlanceAppWidgetReceiver() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        scheduleMidnight(context)
    }
}
class TodayReceiver : DaylightReceiver() { override val glanceAppWidget: GlanceAppWidget = TodayWidget() }
class CaptureReceiver : DaylightReceiver() { override val glanceAppWidget: GlanceAppWidget = CaptureWidget() }
class TrackerReceiver : DaylightReceiver() { override val glanceAppWidget: GlanceAppWidget = TrackerWidget() }

internal enum class WidgetKind { TODAY, CAPTURE, TRACKER, NOW }

internal abstract class DaylightWidget(private val kind: WidgetKind) : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val platformId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val initial = getAppWidgetState<Preferences>(context, id)
        suspend fun load(trackerId: String?) = withContext(Dispatchers.IO) {
            safely { readWidgets(context, kind == WidgetKind.TODAY, trackerId, kind == WidgetKind.NOW) } ?: WidgetData()
        }
        // Supply content on the first frame. Never persist titles, counts or progress in preferences.
        val firstFrame = load(initial[selected])
        provideContent {
            val trackerId = currentState(selected)
            val version = currentState(revision)
            key(version, trackerId) {
                val original = version == initial[revision] && trackerId == initial[selected]
                val data by produceState(if (original) firstFrame else WidgetData()) {
                    if (!original) value = load(trackerId)
                }
                WidgetContent(context, kind, data, platformId)
            }
        }
    }

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        // The launcher can keep a preview indefinitely. No user data belongs in this path.
        val preview = WidgetData(today = WidgetDay(listOf(
            WidgetTask("example-1", null, "Call with Priya", "10:30 AM"),
            WidgetTask("example-2", null, "Book train tickets", "1 PM"),
            WidgetTask("example-3", null, "Pay rent", "3 PM")
        ), done = 2, planned = 5), tracker = WidgetTracker.Public("example", "Water", "water", "moss", 5.0, 8.0, true),
            now = WidgetNow(listOf(WidgetRow("Now · until 11 AM", "Draft slides", "today"), WidgetRow("Next · 1:30 PM", "Call with Priya", "today"))))
        provideContent { WidgetContent(context, kind, preview, AppWidgetManager.INVALID_APPWIDGET_ID) }
    }
}
internal class TodayWidget : DaylightWidget(WidgetKind.TODAY)
internal class CaptureWidget : DaylightWidget(WidgetKind.CAPTURE)
internal class TrackerWidget : DaylightWidget(WidgetKind.TRACKER)

internal fun widgetDark(appearance: String, systemNight: Boolean) = when (appearance) {
    "light" -> false
    "dark" -> true
    else -> systemNight
}

internal fun widgetScheme(dark: Boolean) = if (dark) darkColorScheme(
    background = Color(0xff141518), onBackground = Color(0xffedebe6), onSurfaceVariant = Color(0xffa4a7af),
    primary = Color(0xff8c9bff), primaryContainer = Color(0xff23284a), secondary = Color(0xff6bc69b),
    surfaceVariant = Color(0xff33353b), tertiary = Color(0xff3d55f0)
) else lightColorScheme(
    background = Color(0xfff5f3ee), onBackground = Color(0xff16181d), onSurfaceVariant = Color(0xff5b606b),
    primary = Color(0xff2740e8), primaryContainer = Color(0xffe6e9fd), secondary = Color(0xff2a7353),
    surfaceVariant = Color(0xffdad6cd), tertiary = Color(0xff2740e8)
)

@Composable
internal fun WidgetContent(context: Context, kind: WidgetKind, data: WidgetData, platformId: Int) {
    val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    val dark = widgetDark(data.appearance, night)
    // Following the system: day/night providers let the launcher switch colours at once, without a widget update.
    val colors = if (data.appearance == "light" || data.appearance == "dark") ColorProviders(widgetScheme(dark))
        else ColorProviders(light = widgetScheme(false), dark = widgetScheme(true))
    GlanceTheme(colors = colors) {
        when (kind) {
            WidgetKind.TODAY -> TodayContent(context, data.today, LocalSize.current.height >= 230.dp)
            WidgetKind.CAPTURE -> CaptureContent(context)
            WidgetKind.TRACKER -> TrackerContent(context, data.tracker, platformId, dark)
            WidgetKind.NOW -> NowNextContent(context, data.now)
        }
    }
}

@Composable
internal fun base() = GlanceModifier.fillMaxSize().appWidgetBackground().background(GlanceTheme.colors.background)
    .cornerRadius(android.R.dimen.system_app_widget_background_radius)

@Composable
internal fun Glyph(icon: Int, color: ColorProvider, size: Int, label: String? = null, modifier: GlanceModifier = GlanceModifier) {
    Image(ImageProvider(icon), label, modifier.size(size.dp), colorFilter = ColorFilter.tint(color))
}

internal fun style(color: ColorProvider, size: Int, bold: Boolean = false) =
    TextStyle(color, size.sp, if (bold) FontWeight.Bold else FontWeight.Normal)

@Composable
private fun CaptureContent(context: Context) {
    Box(GlanceModifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Row(GlanceModifier.fillMaxWidth().height(52.dp).appWidgetBackground().cornerRadius(28.dp)
            .background(GlanceTheme.colors.tertiary).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(GlanceModifier.defaultWeight().fillMaxHeight().clickable(actionStartActivity(route(context, "capture"))),
                contentAlignment = Alignment.CenterStart) {
                Text(context.getString(R.string.surface_capture_hint), style = style(ColorProvider(Color.White), 14, true), maxLines = 1)
            }
            // The mic opens capture already listening (daylight://capture?mic=true).
            val dictate = route(context, "capture").apply { data = data?.buildUpon()?.appendQueryParameter("mic", "true")?.build() }
            Box(GlanceModifier.width(52.dp).fillMaxHeight().clickable(actionStartActivity(dictate)),
                contentAlignment = Alignment.Center) {
                Glyph(R.drawable.surface_mic, ColorProvider(Color.White), 19, context.getString(R.string.surface_dictate))
            }
        }
    }
}

@Composable
private fun TodayContent(context: Context, day: WidgetDay, tall: Boolean) {
    val colors = GlanceTheme.colors
    val main = actionStartActivity(route(context, "today"))
    val maxRows = if (tall) 6 else 3
    val rows = day.tasks.take(maxRows - if (day.hidden > 0) 1 else 0)
    Column(base().clickable(main).padding(horizontal = 14.dp, vertical = 8.dp)) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(context.getString(if (tall) R.string.surface_left else R.string.surface_today_left, day.remaining),
                GlanceModifier.defaultWeight(), style(colors.onBackground, 17, true), maxLines = 1)
            // Nothing planned has no share that is done.
            if (tall && day.planned > 0) Text(context.getString(R.string.surface_done, day.done, day.planned),
                style = style(colors.onSurfaceVariant, 12, true), maxLines = 1)
            else if (!tall) Glyph(R.drawable.surface_today, colors.primary, 20)
        }
        if (tall && day.planned > 0) {
            Spacer(GlanceModifier.height(6.dp))
            LinearProgressIndicator(day.done.toFloat() / day.planned,
                GlanceModifier.fillMaxWidth().height(5.dp), colors.secondary, colors.surfaceVariant)
        }
        Column(GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
            if (day.remaining == 0) Text(context.getString(R.string.surface_empty), style = style(colors.onSurfaceVariant, 14))
            for (task in rows) {
                Row(GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
                    val action = if (task.waiting) actionStartActivity(route(context, "task", task.id)) else actionRunCallback<CompleteWidgetTask>(actionParametersOf(owner to task.id,
                        occurrence to task.occurrence.orEmpty()))
                    Box(GlanceModifier.width(38.dp).fillMaxHeight().clickable(action), contentAlignment = Alignment.CenterStart) {
                        Glyph(if (task.waiting) R.drawable.surface_link else R.drawable.surface_circle, colors.onSurfaceVariant, 22,
                            context.getString(if (task.waiting) R.string.surface_waiting else R.string.surface_complete, task.title))
                    }
                    Row(GlanceModifier.defaultWeight().fillMaxHeight()
                        .clickable(actionStartActivity(route(context, "task", task.id))), verticalAlignment = Alignment.CenterVertically) {
                        if (task.due) Glyph(R.drawable.surface_flag, colors.onSurfaceVariant, 14)
                        if (task.label.isNotBlank()) Text(task.label, GlanceModifier.padding(end = 6.dp),
                            style(colors.onSurfaceVariant, 12, true), maxLines = 1)
                        Text(task.title, GlanceModifier.defaultWeight(), style(colors.onBackground, 14), maxLines = 1)
                    }
                }
            }
            if (day.hidden > 0) Row(GlanceModifier.defaultWeight().fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Glyph(R.drawable.surface_lock, colors.onSurfaceVariant, 18)
                Text(context.getString(R.string.surface_hidden, day.hidden), GlanceModifier.padding(start = 20.dp),
                    style(colors.onSurfaceVariant, 13), maxLines = 1)
            }
        }
        Row(GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            Row(GlanceModifier.background(colors.primaryContainer).cornerRadius(22.dp)
                .clickable(actionStartActivity(route(context, "capture"))).padding(horizontal = 13.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Glyph(R.drawable.surface_add, colors.primary, 15)
                Text(context.getString(R.string.surface_capture), GlanceModifier.padding(start = 4.dp),
                    style(colors.primary, 12, true), maxLines = 1)
            }
        }
    }
}

private fun ringColor(id: String, dark: Boolean) = when (id) {
    "blue" -> if (dark) Color(0xff8c9bff) else Color(0xff2740e8)
    "purple" -> if (dark) Color(0xffc3a2f2) else Color(0xff7a4fb5)
    "rose" -> if (dark) Color(0xffe7a3c2) else Color(0xffb0577f)
    "teal" -> if (dark) Color(0xff6cc7d3) else Color(0xff1f7a86)
    "slate" -> if (dark) Color(0xffa4adbd) else Color(0xff4f5868)
    "olive" -> if (dark) Color(0xffb9c66a) else Color(0xff6e7a2a)
    else -> widgetScheme(dark).secondary
}

private fun ring(progress: Float, tint: Color, dark: Boolean): Bitmap {
    val bitmap = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 18f
        color = widgetScheme(dark).surfaceVariant.toArgb()
    }
    canvas.drawCircle(96f, 96f, 85f, paint)
    paint.color = tint.toArgb()
    canvas.drawArc(11f, 11f, 181f, 181f, -90f, 360f * progress.coerceIn(0f, 1f), false, paint)
    return bitmap
}

@Composable
private fun TrackerContent(context: Context, tracker: WidgetTracker, platformId: Int, dark: Boolean) {
    val colors = GlanceTheme.colors
    val picker = Intent(context, TrackerPickerActivity::class.java)
        .setData(Uri.parse("daylight://widget/$platformId")).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, platformId)
    if (tracker !is WidgetTracker.Public) {
        val locked = tracker == WidgetTracker.Locked
        Column(base().clickable(actionStartActivity(picker)).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalAlignment = Alignment.CenterHorizontally) {
            Glyph(if (locked) R.drawable.surface_lock else R.drawable.surface_add, colors.onSurfaceVariant, 24)
            Text(context.getString(if (locked) R.string.surface_private else R.string.surface_choose),
                GlanceModifier.padding(top = 6.dp), style(colors.onBackground, 14, true))
        }
        return
    }
    val action = if (tracker.quick) actionRunCallback<LogWidgetEntry>(actionParametersOf(owner to tracker.id))
        else actionStartActivity(route(context, "log", tracker.id))
    val tint = ringColor(tracker.color, dark)
    val icon = when (tracker.icon) {
        "water" -> R.drawable.surface_water
        "fitness" -> R.drawable.surface_fitness
        "sleep" -> R.drawable.surface_sleep
        "period" -> R.drawable.surface_period
        else -> R.drawable.surface_tracker
    }
    val format = NumberFormat.getNumberInstance(context.resources.configuration.locales[0]).apply { maximumFractionDigits = 1 }
    val label = tracker.goal?.let { context.getString(R.string.surface_progress, format.format(tracker.value), format.format(it)) }
        ?: format.format(tracker.value)
    val progress = (tracker.value / (tracker.goal?.takeIf { it > 0 } ?: 1.0)).toFloat()
    val size = (minOf(LocalSize.current.width, LocalSize.current.height - 38.dp) - 4.dp).coerceIn(48.dp, 108.dp)
    Column(base().clickable(action).padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(tracker.name, GlanceModifier.defaultWeight(), style(colors.onBackground, 13, true), maxLines = 1)
            Glyph(icon, ColorProvider(tint), 18, context.getString(R.string.surface_log, tracker.name))
        }
        Box(GlanceModifier.fillMaxWidth().defaultWeight(), contentAlignment = Alignment.Center) {
            Image(ImageProvider(ring(progress, tint, dark)), null, GlanceModifier.size(size))
            Text(label, style = style(colors.onBackground, if (size < 72.dp) 11 else 13, true), maxLines = 1)
        }
    }
}

/** Android 15+ supports real Glance previews with a per-provider rate limit. */
internal suspend fun publishWidgetPreviews(context: Context) {
    if (Build.VERSION.SDK_INT < 35) return
    val categories = AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN
    val providers = AppWidgetManager.getInstance(context).installedProviders
        .filter { it.provider.packageName == context.packageName }.associateBy { it.provider.className }
    val manager = GlanceAppWidgetManager(context)
    for (type in listOf(TodayReceiver::class, CaptureReceiver::class, TrackerReceiver::class, NowNextReceiver::class)) {
        val provider = providers[type.java.name] ?: continue
        if (provider.generatedPreviewCategories and categories != 0) continue
        // If the launcher rate-limits this update, the next foreground pass will try again.
        if (manager.setWidgetPreviews(type, intSetOf(categories)) != GlanceAppWidgetManager.SET_WIDGET_PREVIEWS_RESULT_SUCCESS) break
    }
}
