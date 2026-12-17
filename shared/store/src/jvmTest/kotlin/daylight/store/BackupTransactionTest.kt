package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlin.test.*

class BackupTransactionTest {
    private fun withDatabase(block: (JdbcSqliteDriver, Rig) -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            block(driver, Rig(DaylightDatabase(driver)))
        } finally {
            driver.close()
        }
    }

    @Test fun receiptCountsOnlyLiveItems() = withDatabase { _, source ->
        source.run(CreateTask("Keep"))
        val gone = source.run(CreateTask("In Recently Deleted"))
        val list = source.run(CreateList("Old list"))
        source.run(DeleteTasks(listOf(gone)))
        source.run(DeleteList(list))
        val data = requireNotNull(backupResult(source.store.exportBackup(false,"1.0")).data)
        val receipt = backupResult(source.store.inspectBackup(data))
        // Trashed rows still travel in the file, so a restore keeps Recently Deleted intact.
        assertEquals(1, receipt.tasks)
        assertEquals(0, receipt.lists)
        assertTrue(data.isNotEmpty())
    }

    @Test fun independentLibraryAndFailedWriteRollback() = withDatabase { _, source ->
        val folder = source.run(CreateList("Restored list"))
        val task = source.run(CreateTask("Imported", folder, tags = listOf("a","b"),
            deadline = Deadline("2026-12-16","14:00")))
        val data = requireNotNull(backupResult(source.store.exportBackup(false,"1.0")).data)
        withDatabase { driver, target ->
            // First exercise an empty install, then fail halfway through replacing live records.
            backupResult(target.store.restoreBackup(data,true))
            assertEquals(source.store.readRows(),target.store.readRows())
            assertFalse(target.snapshot().canUndo)
            assertEquals(listOf("a","b"),target.task(task).tags)
            assertEquals(source.store.alertWork().candidates,target.store.alertWork().candidates)
            target.run(EditTask(task,title = "Local work"))
            target.run(CreateTask("Local task"))
            target.db.healthQueries.record("local-token",42)
            val oldRows = target.store.readRows()
            val oldHistory = target.db.recordsQueries.allOperations().executeAsList()
            val oldAlerts = target.store.ledger()
            driver.execute(null, """
                CREATE TRIGGER simulate_io_failure BEFORE INSERT ON task_tag
                BEGIN SELECT RAISE(ABORT, 'Test write failure'); END
            """.trimIndent(),0)
            backupResult(target.store.restoreBackup(data,true),false)
            target.restart()
            assertEquals(oldRows,target.store.readRows())
            assertEquals(oldHistory,target.db.recordsQueries.allOperations().executeAsList())
            assertEquals(oldAlerts,target.store.ledger())
            assertEquals(42L,target.db.healthQueries.cursors().executeAsOne().throughMillis)
        }
    }
}
