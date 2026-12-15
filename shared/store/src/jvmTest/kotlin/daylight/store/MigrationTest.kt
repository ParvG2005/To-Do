package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.db.DaylightDatabase
import kotlin.test.*

class MigrationTest {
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
