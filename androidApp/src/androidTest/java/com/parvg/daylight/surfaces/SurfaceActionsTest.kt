package com.parvg.daylight.surfaces

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ShortcutManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.parvg.daylight.MainActivity
import daylight.core.*
import daylight.store.openLockedStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class SurfaceActionsTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.applicationContext
    private val store get() = openLockedStore(app)
    // Use an isolated configuration ID; never write the selection of a user's widget.
    private val widget get() = requireNotNull(GlanceAppWidgetManager(app).getGlanceIdBy(
        Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, Int.MAX_VALUE - 3)))

    private fun send(command: Command): String {
        val reply = store.command(command)
        assertTrue(reply.toString(), reply.succeeded)
        return reply.resultId.orEmpty()
    }

    private fun waitCapture() {
        ui.waitUntil(10_000) { ui.onAllNodesWithTag("capture-title").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("capture-title").assertIsDisplayed()
    }

    @Test fun publishedShortcutsReachTheRegisteredActivity() {
        val shortcuts = requireNotNull(app.getSystemService(ShortcutManager::class.java)).manifestShortcuts.associateBy { it.id }
        val activity = ui.activity
        for (name in listOf("search", "today", "capture")) {
            val real = requireNotNull(shortcuts[name]?.intent) { "No published $name shortcut" }
            assertEquals(ComponentName(app, MainActivity::class.java), real.component)
            assertEquals("daylight://$name", real.dataString)
            // Use the launcher's real published data without clearing the test's activity task.
            ui.runOnIdle { activity.model.receive(real) }
            if (name == "capture") waitCapture()
            else ui.waitUntil(10_000) { activity.model.route == name }
        }
    }

    @Test fun quickSettingsWaitsForUnlockAndUsesAnImmutableActivityIntent() {
        val pending = captureTileIntent(app)
        assertTrue(pending.isActivity && pending.isImmutable)
        var deferred: (() -> Unit)? = null
        var starts = 0
        launchCaptureTile(true, { deferred = it }) { starts++ }
        assertEquals(0, starts)
        requireNotNull(deferred).invoke()
        assertEquals(1, starts)
        val activity = ui.activity
        val intent = route(app, "capture")
        ui.runOnIdle {
            launchCaptureTile(false, { fail("Unexpected unlock request") }) {
                activity.model.receive(intent)
            }
        }
        waitCapture()
    }

    @Test fun captureWidgetRoutesToQuickCapture() {
        val intent = route(app, "capture")
        val activity = ui.activity
        ui.runOnIdle { activity.model.receive(intent) }
        waitCapture()
    }

    @Test fun completeWidgetUsesTheSelectedOccurrenceOnlyOnce() = runBlocking {
        val today = LocalDate.now(SurfaceServices.environment.clock())
        val prerequisite = send(CreateTask("Widget prerequisite"))
        val id = send(CreateTask("Widget integration", prerequisiteIds = listOf(prerequisite),
            repeatRule = RepeatRule("daily", today.toString(), count = 3)))
        try {
            val row = readWidgets(app, today = true).today.tasks.single { it.id == id }
            val args = actionParametersOf(owner to id, occurrence to requireNotNull(row.occurrence))
            // While it waits on another task, ticking it completes nothing.
            assertTrue(row.waiting)
            CompleteWidgetTask().onAction(app, widget, args)
            assertEquals("open", store.occurrence(id, "$id@$today")?.status)
            send(CompleteTasks(listOf(prerequisite), true))
            repeat(2) { CompleteWidgetTask().onAction(app, widget, args) }
            val done = requireNotNull(store.occurrence(id, "$id@$today"))
            assertEquals("done", done.status)
            assertFalse(done.overrideBlocked)
            assertEquals("open", store.occurrence(id, "$id@${today.plusDays(1)}")?.status)
            val tasks = store.readSnapshot().tasks
            assertEquals(1, tasks.single { it.id == id }.history.size)
        } finally {
            send(DeleteTasks(listOf(id, prerequisite)))
            send(DeleteNow(id, true, listOf(prerequisite)))
        }
        Unit
    }

    @Test fun trackerWidgetChecksCurrentSelectionAndArchiveBeforeQuickLog() = runBlocking {
        val trackerId = send(SaveTracker(Tracker(name = "Quick count", fields = listOf(TrackField("count", "Count", "count")))))
        val glanceId = widget
        val input = actionParametersOf(owner to trackerId)
        val action = LogWidgetEntry()
        fun entries() = requireNotNull(store.readSnapshot().tracking).entries.filter { it.trackerId == trackerId }
        try {
            updateAppWidgetState(app, glanceId) { it[selected] = "different" }
            action.onAction(app, glanceId, input)
            assertTrue(entries().isEmpty())
            updateAppWidgetState(app, glanceId) { it[selected] = trackerId }
            action.onAction(app, glanceId, input)
            assertEquals("1", entries().single().value("count"))
            val tracker = requireNotNull(store.readSnapshot().tracking).trackers.single { it.id == trackerId }
            send(SaveTracker(tracker.copy(archived = true)))
            action.onAction(app, glanceId, input)
            assertEquals(1, entries().size)
            send(SaveTracker(tracker))
        } finally {
            updateAppWidgetState(app, glanceId) { it.remove(selected) }
            send(DeleteTracker(trackerId))
            send(DeleteNow(trackerId, true))
        }
        Unit
    }
}
