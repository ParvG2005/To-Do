package com.parvg.daylight.surfaces

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.MenstruationFlowRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import daylight.core.*
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SurfaceDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext

    @Test fun verifyInstalledModuleAndDeclaredHealthPermissions() = runBlocking {
        val gateway = requireNotNull(platformHealth(context))
        val access = gateway.access()
        val declared = context.packageManager.getPackageInfo(context.packageName,
            PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())).requestedPermissions.orEmpty().toSet()
        for (type in HealthType.entries) {
            assertTrue(setOf(type.read, type.write).all { it in declared })
        }
        assertTrue(setOf(HISTORY, BACKGROUND).all { it in declared })
        if (Build.VERSION.SDK_INT >= 37) assertTrue(access.optional.containsAll(setOf(HISTORY, BACKGROUND)))
        val links = listOf(Intent("androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE"),
            Intent("android.intent.action.VIEW_PERMISSION_USAGE").addCategory("android.intent.category.HEALTH_PERMISSIONS"))
        for (link in links) {
            val matches = context.packageManager.queryIntentActivities(link.setPackage(context.packageName),
                PackageManager.ResolveInfoFlags.of(0))
            assertEquals(1, matches.size)
        }
    }

    @Test fun fourWriteMappingsAndReadOriginFiltering() {
        val at = Instant.parse("2026-10-05T07:00:00Z").toEpochMilli()
        val day = "2026-10-05"
        fun map(kind: String, vararg fields: TrackValue, source: String = "manual"): androidx.health.connect.client.records.Record? {
            val t = TrackStarters.all(day).first { it.starterKind == kind }.copy(id = "sample", healthWrite = true)
            return TrackEntry("record", t.id, at, "UTC", day, fields.toList(), source = source).toHealthRecord(t)
        }
        val water = map("water", TrackValue("amount", "1")) as HydrationRecord
        assertEquals(250.0, water.volume.inMilliliters, 0.001)
        assertEquals("daylight.record", water.metadata.clientRecordId)
        assertNull(water.sample(water.metadata.dataOrigin.packageName))
        assertNull(map("water", TrackValue("amount", "1"), source = "health"))
        val sleep = map("sleep", TrackValue("bed", "23:00"), TrackValue("wake", "07:00")) as SleepSessionRecord
        assertEquals(Instant.parse("2026-10-04T23:00:00Z"), sleep.startTime)
        fun flow(value: String) = map("period", TrackValue("flow", choices = listOf(value)))
        assertNull(flow("none"))
        assertNull(flow("spotting"))
        assertEquals(MenstruationFlowRecord.FLOW_HEAVY, (flow("heavy") as MenstruationFlowRecord).flow)
        val exercise = map("fitness", TrackValue("duration", "30"),
            TrackValue("workout", choices = listOf("cycle"))) as ExerciseSessionRecord
        assertEquals(ExerciseSessionRecord.EXERCISE_TYPE_BIKING, exercise.exerciseType)
    }

    @OptIn(ExperimentalGlanceRemoteViewsApi::class)
    @Test fun widgetProvidersAndHostColorsFollowTheExplicitOverride() = runBlocking {
        val providers = AppWidgetManager.getInstance(context).installedProviders.map { it.provider }
        for (receiver in listOf(TodayReceiver::class.java, TrackerReceiver::class.java, CaptureReceiver::class.java))
            assertTrue(ComponentName(context, receiver) in providers)
        fun texts(view: View): List<TextView> = when (view) {
            is TextView -> listOf(view)
            is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
            else -> emptyList()
        }
        for (dark in listOf(false, true)) {
            val data = WidgetData(if (dark) "dark" else "light",
                WidgetDay(listOf(WidgetTask("test", null, "Buy milk", "3 PM"))))
            val layout = GlanceRemoteViews().compose(context, DpSize(300.dp, 168.dp)) {
                WidgetContent(context, WidgetKind.TODAY, data, 1)
            }.remoteViews
            instrumentation.runOnMainSync {
                val view = layout.apply(context, FrameLayout(context))
                val title = texts(view).single { it.text.toString() == "Buy milk" }
                assertEquals(widgetScheme(dark).onBackground.toArgb(), title.currentTextColor)
            }
        }
    }
}
