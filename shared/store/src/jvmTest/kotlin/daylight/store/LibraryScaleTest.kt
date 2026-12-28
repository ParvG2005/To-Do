package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.LocalDate
import kotlin.test.*
import kotlin.time.measureTimedValue

/** A deterministic scale fixture. The wall-clock targets are checked on physical devices. */
class LibraryScaleTest {
    @Test fun largeLibraryRecovery() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            val db = DaylightDatabase(driver)
            val state = State(emptyMap())
            val day = LocalDate.parse("2026-12-15")
            val rule = RepeatRule("weekly", day.toString(), times = listOf("12:00"))
            repeat(10_000) { i ->
                val id = "task-$i"
                val recurring = i < 200
                state.tasks[id] = Task(id, "Task $i", order = i,
                    repeatRule = rule.takeIf { recurring },
                    blocks = if (i % 4 == 0) listOf(WorkBlock("b$i", day.shift(-(i % 30)).toString(), "09:00").resolved(kotlinx.datetime.TimeZone.UTC)) else emptyList(),
                    alerts = if (recurring) listOf(Alert("initial-$i","occurrence")) else emptyList())
            }
            val water = TrackStarters.all(day.toString()).single { it.starterKind == "water" }
            state.trackers["water"] = water.copy(id = "water",
                revisions = listOf(GoalRevision(day.shift(-1825).toString(),water.goal)))
            repeat(1826) { i ->
                val id = "entry-$i"
                val date = day.shift(-i)
                state.trackEntries[id] = TrackEntry(id,"water",date.toEpochDays() * DAY,
                    "UTC", date.toString(),listOf(TrackValue("amount","8")))
            }
            db.transaction { state.records().forEach { (key,value) -> db.recordsQueries.putRecord(key,value) } }
            val startup = measureTimedValue { Rig(db) }
            val rig = startup.value
            val snapshot = measureTimedValue { rig.snapshot() }
            assertEquals(10_000,snapshot.value.tasks.size)
            assertEquals(1826,requireNotNull(snapshot.value.tracking).progress.single().streak)
            val today = measureTimedValue { rig.store.plan(day.toString(),day.toString(),null,null) }
            val focus = measureTimedValue { rig.store.focus() }
            val week = measureTimedValue { rig.store.plan(day.toString(),day.shift(6).toString(),null,null) }
            val month = measureTimedValue { rig.store.plan("2026-12-01","2026-12-31",null,null) }
            val range = measureTimedValue { rig.store.plan(day.toString(),day.shift(91).toString(),null,null) }
            val move = measureTimedValue { rig.store.previewMove("""{"taskId":"task-204","blockId":"b204","start":{"date":"$day","time":"11:00"}}""") }
            assertTrue("\"ok\":true" in move.value)
            val template = measureTimedValue { rig.store.previewTemplate("""{"id":"placement-preparation","start":"$day"}""") }
            assertTrue("\"ok\":true" in template.value)
            val alerts = measureTimedValue { rig.store.alertWork() }
            assertTrue(alerts.value.candidates.size >= 200)
            val archive = measureTimedValue { requireNotNull(backupResult(rig.store.exportBackup(false,"1.0")).data) }
            val restore = measureTimedValue { backupResult(rig.store.restoreBackup(archive.value,true)) }
            assertEquals(10_000,restore.value.tasks)
            assertEquals(1826,restore.value.entries)
            val values = listOf("startup" to startup.duration,"snapshot" to snapshot.duration,"today" to today.duration, "focus" to focus.duration, "template" to template.duration,
                "week" to week.duration,"month" to month.duration,"custom" to range.duration,"move" to move.duration,"alerts" to alerts.duration,
                "export" to archive.duration,"restore" to restore.duration)
            println(values.joinToString { (key,value) -> "$key=${value.inWholeMilliseconds}ms" })
        } finally { driver.close() }
    }
}
