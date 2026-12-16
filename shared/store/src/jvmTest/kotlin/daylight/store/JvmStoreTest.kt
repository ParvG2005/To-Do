package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import java.nio.file.Files
import kotlin.test.*
import kotlin.time.Duration.Companion.days

class JvmStoreTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally { driver.close() }
    }

    @Test fun androidLedger() = scenario { checkAndroidLedger() }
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
    @Test fun readyPostedOnce() = scenario { checkReadyPostedOnce() }
    @Test fun snoozeCatchUp() = scenario { checkSnoozeCatchUp() }
    @Test fun occurrenceAlerts() = scenario { checkOccurrenceAlerts() }
    @Test fun templates() = scenario { checkTemplatesAndDependencies() }
    @Test fun bulkRecovery() = scenario { checkBulkRecovery() }
    @Test fun bridge() = scenario { checkPresetBridge() }
    @Test fun planning() = scenario { checkPlanning() }
    @Test fun recurrence() = scenario { checkRepeat() }
    @Test fun suggestions() = scenario { checkSuggestions() }
    @Test fun privacy() = scenario { checkPrivacy() }

    @Test fun operationLimitsAndExpiry() = scenario {
        val id = run(CreateTask("0"))
        repeat(102) { run(EditTask(id, title = (it + 1).toString())) }
        repeat(100) { run(Undo) }
        assertFalse(snapshot().canUndo)
        assertEquals("2", task(id).title)
        repeat(100) { run(Redo) }
        assertFalse(snapshot().canRedo)
        run(DeleteTasks(listOf(id)))
        now += 30.days
        restart()
        assertTrue(snapshot().tasks.isEmpty())
        assertFalse(snapshot().canUndo)
        now += 61.days
        restart()
        assertTrue(db.recordsQueries.allOperations().executeAsList().isEmpty())
    }

    @Test fun migrateV1FileAndReopen() {
        val file = Files.createTempFile("daylight", ".db")
        val url = "jdbc:sqlite:" + file.toAbsolutePath()
        val driver = JdbcSqliteDriver(url)
        try {
            driver.execute(null, "CREATE TABLE entity (key TEXT NOT NULL PRIMARY KEY, payload TEXT NOT NULL)", 0)
            driver.execute(null, """INSERT INTO entity VALUES ('task:one', '{"id":"one","title":"From v1"}')""", 0)
            DaylightDatabase.Schema.migrate(driver, 1, DaylightDatabase.Schema.version)
            val rig = Rig(DaylightDatabase(driver))
            assertEquals("From v1", rig.task("one").title)
            rig.run(EditTask("one", title = "Updated"))
        } finally { driver.close() }
        val second = JdbcSqliteDriver(url)
        try {
            val rig = Rig(DaylightDatabase(second))
            assertEquals("Updated", rig.task("one").title)
            rig.run(Undo)
            assertEquals("From v1", rig.task("one").title)
        } finally {
            second.close()
            Files.deleteIfExists(file)
        }
    }
}
