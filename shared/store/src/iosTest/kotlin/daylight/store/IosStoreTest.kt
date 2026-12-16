package daylight.store

import app.cash.sqldelight.driver.native.NativeSqliteDriver
import daylight.db.DaylightDatabase
import kotlin.test.Test

class IosStoreTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = NativeSqliteDriver(DaylightDatabase.Schema, "test", onConfiguration = { it.copy(inMemory = true) })
        try { Rig(DaylightDatabase(driver)).test() } finally { driver.close() }
    }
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
}
