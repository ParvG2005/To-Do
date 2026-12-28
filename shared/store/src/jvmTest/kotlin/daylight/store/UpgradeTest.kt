package daylight.store

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.encodeToString
import kotlin.io.encoding.Base64
import kotlin.test.*

/** Opening a library made by an older build. Version 5 is Daylight 1.2; version 6 is the hosted assistant's build. */
class UpgradeTest {
    private fun <T> driver(use: (JdbcSqliteDriver) -> T): T {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        return try { use(driver) } finally { driver.close() }
    }

    private fun JdbcSqliteDriver.at(version: Long) {
        execute(null, "CREATE TABLE entity (key TEXT NOT NULL PRIMARY KEY, payload TEXT NOT NULL)", 0)
        DaylightDatabase.Schema.migrate(this, 1, version)
    }

    private fun JdbcSqliteDriver.schema(): List<String> = executeQuery(null,
        "SELECT type || ' ' || name || ' ' || sql FROM sqlite_master WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%' ORDER BY name", { cursor ->
            val found = mutableListOf<String>()
            while (cursor.next().value) found += cursor.getString(0)!!.replace(Regex("\\s+"), " ").replace("( ", "(").replace(" )", ")")
            QueryResult.Value(found)
        }, 0).value

    /** Rows exactly as 1.2 wrote them, with every default spelled out and none of the new fields. */
    private val old = mapOf(
        "list:l" to """{"id":"l","name":"Work","color":"moss","icon":"tray","isPrivate":false,"archived":false,"deletedAt":null,"order":0}""",
        "task:a" to """{"id":"a","title":"Essay","notes":"","links":[],"tags":["uni"],"priority":"none","listId":"l","parentId":null,"order":0,"deadline":{"date":"2026-12-18","time":null,"zone":null,"epochMillis":null},"done":true,"completed":1,"total":1,"history":[{"at":5,"done":true,"overrideBlocked":false}],"deletedAt":null,"trashRoot":false,"deletedBy":null,"blocks":[{"id":"b","date":"2026-12-16","time":null,"zone":null,"durationMin":30,"days":1,"epochMillis":null}],"repeatRule":null,"versions":[],"blockedBy":[],"reopenedPrerequisite":false,"warning":false,"nextOccurrenceId":null,"missed":0,"createdAt":1,"alerts":[],"readyToStart":false,"deadlineMoves":[]}""",
        "task:r" to """{"id":"r","title":"Gym","notes":"","links":[],"tags":[],"priority":"none","listId":null,"parentId":null,"order":0,"deadline":null,"done":false,"completed":0,"total":1,"history":[],"deletedAt":null,"trashRoot":false,"deletedBy":null,"blocks":[],"repeatRule":{"frequency":"daily","startDate":"2026-12-14","interval":1,"weekdays":[],"monthDay":null,"nth":null,"times":[],"until":null,"count":null,"zone":null,"pauses":[],"skipWeekends":false},"versions":[],"blockedBy":[],"reopenedPrerequisite":false,"warning":false,"nextOccurrenceId":null,"missed":0,"createdAt":1,"alerts":[],"readyToStart":false,"deadlineMoves":[]}""",
        "occurrence:r@2026-12-14" to """{"id":"r@2026-12-14","taskId":"r","original":{"date":"2026-12-14","time":null,"zone":null,"epochMillis":null},"start":{"date":"2026-12-14","time":null,"zone":null,"epochMillis":null},"deadline":null,"blocks":[],"status":"skipped","completedSteps":[],"completedAt":null,"overrideBlocked":false}""",
        "settings" to """{"appearance":"dark","firstWeekday":0,"timeFormat":"system","lockDelay":0,"capacity":[120,360,360,360,360,360,0],"pauseLearning":false,"alertDefaults":{"timedMin":0,"dateTime":"09:00","blockMin":0,"allDayTime":"09:00","urgent":true,"quiet":false,"quietFrom":"22:00","quietTo":"07:00","banner":true,"recurringMin":0}}"""
    )

    @Test fun versionsFiveAndSixOpenWithNothingLost() {
        for (version in 5L..6L) driver { driver ->
            driver.at(version)
            for ((key, value) in old) driver.execute(null, "INSERT INTO entity VALUES (?, ?)", 2) { bindString(0, key); bindString(1, value) }
            driver.execute(null, "INSERT INTO health_import VALUES ('water', 42)", 0)
            driver.execute(null, "INSERT INTO android_alarm VALUES ('k', 1, 1, 7)", 0)
            driver.execute(null, "INSERT INTO operation(created, label, changes) VALUES (1797300000000, 'editTask', ?)", 1) {
                bindString(0, codec.encodeToString(Journal(listOf(Change("task:a", old.getValue("task:a").replace("Essay", "Draft"), old["task:a"])), false))) }
            if (version == 6L) driver.execute(null, "INSERT INTO assistant_setting VALUES ('tier', 'think')", 0)
            DaylightDatabase.Schema.migrate(driver, version, DaylightDatabase.Schema.version)

            val rig = Rig(DaylightDatabase(driver))
            assertEquals(old, rig.store.readRows(), "version $version")
            assertEquals(42L, rig.db.healthQueries.cursors().executeAsOne().throughMillis)
            assertEquals(7L, rig.db.notificationsQueries.pendingAlarms().executeAsOne().requestCode)
            assertEquals(if (version == 6L) "think" else null, rig.db.assistantServerQueries.setting("tier").executeAsOneOrNull())
            assertTrue(rig.task("a").done)
            // One edit saves one record. The others are not written again just because the app is newer.
            rig.run(EditTask("r", notes = "Leg day"))
            val journal = codec.decodeFromString<Journal>(rig.db.recordsQueries.allOperations().executeAsList().last().changes)
            assertEquals(listOf("task:r"), journal.changes.map { it.key }.filterNot { it.startsWith("memory:") })
            rig.run(Undo); rig.run(Undo)
            assertEquals("Draft", rig.task("a").title, "an undo step saved by the older build still works")
        }
    }

    @Test fun aNewLibraryHasTheSameTablesAsAnUpgradedOne() {
        val fresh = driver { DaylightDatabase.Schema.create(it); it.schema() }
        for (version in 1L..6L) assertEquals(fresh, driver { d ->
            d.at(version)
            DaylightDatabase.Schema.migrate(d, version, DaylightDatabase.Schema.version)
            d.schema()
        }, "from version $version")
        assertEquals(7L, DaylightDatabase.Schema.version)
    }

    @Test fun olderBackupsRestoreAndNewerOnesAskForAnUpdate() = driver { driver ->
        DaylightDatabase.Schema.create(driver)
        val rig = Rig(DaylightDatabase(driver))
        rig.run(CreateTask("Replaced"))
        val now = DaylightZip.read(Base64.decode(backupResult(rig.store.exportBackup(false, "1.3")).data!!))
        fun pack(version: Int, extra: Map<String, ByteArray> = emptyMap(), task: String = old.getValue("task:a")) = Base64.encode(DaylightZip.write(now + extra + mapOf(
            "manifest.json" to codec.encodeToString(BackupManifest("1.2", version, "2026-12-01T00:00:00Z")).encodeToByteArray(),
            "lists.json" to "[${old["list:l"]}]".encodeToByteArray(), "tasks.json" to "[$task,${old["task:r"]}]".encodeToByteArray(),
            "occurrences.json" to "[${old["occurrence:r@2026-12-14"]}]".encodeToByteArray(), "settings.json" to old.getValue("settings").encodeToByteArray(), "memory.json" to "[]".encodeToByteArray())))
        // What a build one version behind sees: a new file and a new field it has never heard of.
        val future = backupResult(rig.store.restoreBackup(pack(8, mapOf("goals.json" to "[]".encodeToByteArray()),
            old.getValue("task:a").replace("\"id\":\"a\"", "\"id\":\"a\",\"later\":1")), true), false)
        assertEquals("This backup was made with a newer version of Daylight. Update Daylight to restore it.", future.error)
        assertEquals(listOf("Replaced"), rig.snapshot().tasks.map { it.title })
        for (version in 5..6) {
            backupResult(rig.store.restoreBackup(pack(version), true))
            assertEquals(old, rig.store.readRows(), "version $version")
        }
    }
}
