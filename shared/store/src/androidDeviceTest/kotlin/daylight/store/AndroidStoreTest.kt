package daylight.store

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import daylight.core.CreateTask
import daylight.core.Deadline
import daylight.core.EditTask
import daylight.core.Undo
import daylight.db.DaylightDatabase
import kotlin.test.*

class AndroidStoreTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun scenario(test: Rig.() -> Unit) {
        val driver = AndroidSqliteDriver(DaylightDatabase.Schema, context, null)
        try { Rig(DaylightDatabase(driver)).test() } finally { driver.close() }
    }

    @Test fun calendarReadsFollowOtherWritersAndUndo() = scenario {
        val read = DaylightStore(db, store.env, projectionSource = AndroidProjection(db))
        val day = "2026-12-16"
        fun due() = read.androidPlan(day, day, null, null).days.single().deadlines
        assertEquals(0, due())
        val id = run(CreateTask("Train", deadline = Deadline(day)))
        assertEquals(1, due())
        assertEquals("Train", read.androidSnapshot().tasks.single().title)
        run(EditTask(id, title = "Tickets"))
        assertEquals("Tickets", read.androidSnapshot().tasks.single().title)
        run(Undo)
        assertEquals("Train", read.androidSnapshot().tasks.single().title)
        run(Undo)
        assertEquals(0, due())
    }

    @Test fun ledger() = scenario { checkAndroidLedger() }
    @Test fun trackerLifecycle() = scenario { checkTrackerLifecycle() }
    @Test fun trackerLinks() = scenario { checkTrackerLinks() }
    @Test fun backupRoundTrip() = scenario { checkBackupRoundTrip() }
    @Test fun backupPrivacy() = scenario { checkBackupPrivacy() }
    @Test fun backupValidation() = scenario { checkBackupRejection() }
    @Test fun capture() = scenario { checkCapture() }
    @Test fun reminders() = scenario { checkReminders() }
    @Test fun defaultAlertReplacement() = scenario { checkDefaultReplacement() }
    @Test fun anchorsAndPrivatePlan() = scenario { checkAnchorsAndPrivatePlan() }
    @Test fun captureBlockJson() = scenario { checkCaptureBlockJson() }
    @Test fun notificationActions() = scenario { checkAlertActions() }
    @Test fun readyAlerts() = scenario { checkReadyAlerts() }
    @Test fun occurrenceAlerts() = scenario { checkOccurrenceAlerts() }
    @Test fun templates() = scenario { checkTemplatesAndDependencies() }
    @Test fun bulkRecovery() = scenario { checkBulkRecovery() }
    @Test fun bridge() = scenario { checkPresetBridge() }
    @Test fun planning() = scenario { checkPlanning() }
    @Test fun recurrence() = scenario { checkRepeat() }
    @Test fun suggestions() = scenario { checkSuggestions() }
    @Test fun privacy() = scenario { checkPrivacy() }

    @Test fun migrateV1FileOnFrameworkSQLiteThenReopen() {
        val name = "migration-${System.nanoTime()}.db"
        try {
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
                db.execSQL("CREATE TABLE entity (key TEXT NOT NULL PRIMARY KEY, payload TEXT NOT NULL)")
                db.execSQL("""INSERT INTO entity VALUES ('task:one', '{"id":"one","title":"From v1"}')""")
                db.version = 1
            }
            val first = AndroidSqliteDriver(DaylightDatabase.Schema, context, name)
            try {
                val rig = Rig(DaylightDatabase(first))
                assertEquals("From v1", rig.task("one").title)
                rig.run(EditTask("one", title = "Updated"))
                SqlAlarmLedger(rig.store).record(AlarmRow("key", 101, true, 31))
            } finally { first.close() }
            val second = AndroidSqliteDriver(DaylightDatabase.Schema, context, name)
            try {
                val rig = Rig(DaylightDatabase(second))
                assertEquals("Updated", rig.task("one").title)
                assertEquals(31, SqlAlarmLedger(rig.store).pending().single().requestCode)
                rig.run(Undo)
                assertEquals("From v1", rig.task("one").title)
            } finally { second.close() }
        } finally { context.deleteDatabase(name) }
    }
}
