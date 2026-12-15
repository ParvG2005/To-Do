package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.db.DaylightDatabase
import kotlin.test.*

class MigrationTest {
    @Test fun upgradeFromFourPreservesTheLibraryAndStartsWithNoPhysicalAlarms() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            driver.execute(null, "CREATE TABLE entity (key TEXT NOT NULL PRIMARY KEY, payload TEXT NOT NULL)", 0)
            DaylightDatabase.Schema.migrate(driver, 1, 4)
            val db = DaylightDatabase(driver)
            db.notificationsQueries.store("alerts", "prior")
            db.healthQueries.record("tracker", 99L)
            DaylightDatabase.Schema.migrate(driver, 4, 5)
            assertEquals("prior", db.notificationsQueries.load("alerts").executeAsOne())
            assertEquals(99L, db.healthQueries.cursors().executeAsOne().throughMillis)
            assertTrue(db.notificationsQueries.pendingAlarms().executeAsList().isEmpty())
            db.notificationsQueries.addAlarm("key", 100L, 1L, 42L)
            assertEquals("key", db.notificationsQueries.pendingAlarms().executeAsOne().alertKey)
        } finally { driver.close() }
    }

    @Test fun upgradeFromThreeKeepsAlertsAndSupportsHealthCursors() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            driver.execute(null, "CREATE TABLE entity (key TEXT NOT NULL PRIMARY KEY, payload TEXT NOT NULL)", 0)
            DaylightDatabase.Schema.migrate(driver, 1, 3)
            val db = DaylightDatabase(driver)
            db.notificationsQueries.store("alerts", "existing")
            db.recordsQueries.putRecord("task:one", "existing")
            DaylightDatabase.Schema.migrate(driver, 3, 4)
            assertEquals("existing", db.notificationsQueries.load("alerts").executeAsOne())
            assertEquals("existing", db.recordsQueries.allRecords().executeAsOne().payload)
            db.healthQueries.record("tracker", 123L)
            assertEquals(123L, db.healthQueries.cursors().executeAsOne().throughMillis)
        } finally { driver.close() }
    }

    @Test fun originalDatabaseCanBeUpgraded() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            driver.execute(null, "CREATE TABLE entity (key TEXT NOT NULL PRIMARY KEY, payload TEXT NOT NULL)", 0)
            driver.execute(null, "INSERT INTO entity VALUES ('fixture','preserved')", 0)
            DaylightDatabase.Schema.migrate(driver, 1, DaylightDatabase.Schema.version)
            val queries = DaylightDatabase(driver).recordsQueries
            assertEquals("preserved", queries.allRecords().executeAsOne().payload)
            queries.appendOperation(123L, "sample", "[]")
            assertEquals(1, queries.allOperations().executeAsList().size)
        } finally { driver.close() }
    }
}
