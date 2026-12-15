package daylight.store

import app.cash.sqldelight.driver.native.NativeSqliteDriver
import daylight.db.DaylightDatabase
import kotlin.test.Test

class IosStoreTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = NativeSqliteDriver(DaylightDatabase.Schema, "test", onConfiguration = { it.copy(inMemory = true) })
        try { Rig(DaylightDatabase(driver)).test() } finally { driver.close() }
    }
    @Test fun capture() = scenario { checkCapture() }
    @Test fun templates() = scenario { checkTemplatesAndDependencies() }
    @Test fun bulkRecovery() = scenario { checkBulkRecovery() }
    @Test fun bridge() = scenario { checkPresetBridge() }
    @Test fun planning() = scenario { checkPlanning() }
    @Test fun recurrence() = scenario { checkRepeat() }
    @Test fun suggestions() = scenario { checkSuggestions() }
    @Test fun privacy() = scenario { checkPrivacy() }
}
