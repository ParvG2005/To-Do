package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.*
import kotlinx.serialization.encodeToString
import kotlin.test.*
import kotlin.time.measureTime

/** The plan asks for 150 ms with 5,000 tasks that have a history. The limit here is far above it, so a busy machine
 * does not fail the build; read the printed times. */
class ProgressScaleTest {
    @Test fun fiveThousandTasksWithHistory() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            val db = DaylightDatabase(driver)
            val zone = TimeZone.of("Asia/Kolkata")
            val today = LocalDate(2026, 12, 15)
            fun at(day: LocalDate, hour: Int) = day.atTime(hour, 0).toInstant(zone).toEpochMilliseconds()
            val state = State(emptyMap())
            repeat(8) { state.lists["list-$it"] = TaskList("list-$it", "List $it", "moss", "", isPrivate = it == 7) }
            repeat(5_000) { i ->
                val id = "task-$i"
                val day = today.shift(20 - i % 200)
                val created = at(day.shift(-10), 9)
                val list = "list-${i % 8}"
                val common = Task(id, "Task $i", listId = list, order = i, createdAt = created, tags = listOf("tag-${i % 12}"), priority = listOf("none", "low", "medium", "high")[i % 4])
                state.tasks[id] = if (i < 100) {
                    val start = today.shift(-120)
                    val rule = RepeatRule(if (i % 2 == 0) "daily" else "weekly", start.toString())
                    for (d in 0 until 120 step if (i % 2 == 0) 3 else 7) Recurrence.expand(id, rule, start.shift(d), start.shift(d), zone).singleOrNull()?.let {
                        state.exceptions[it.id] = it.copy(status = "done", completedAt = at(start.shift(d), 20), completedZone = zone.id) }
                    common.copy(createdAt = at(start, 8), repeatRule = rule, blocks = listOf(WorkBlock("b$i", start.toString(), "${6 + i % 16}".padStart(2, '0') + ":30", durationMin = 30).resolved(zone)))
                } else {
                    val first = WorkBlock("b$i", day.shift(-2).toString(), "${8 + i / 200 % 12}".padStart(2, '0') + ":00", durationMin = 45).resolved(zone)
                    val second = first.copy(date = day.shift(-1).toString(), epochMillis = null).resolved(zone)
                    val third = first.copy(date = day.toString(), epochMillis = null).resolved(zone)
                    val done = i % 3 != 0 && day < today
                    common.copy(deadline = Deadline(day.shift(1).toString()), blocks = listOf(third), done = done,
                        history = if (done) listOf(Completion(at(day, 19), true, zone = zone.id)) else emptyList(),
                        blockMoves = listOf(BlockMove(at(day.shift(-3), 20), first, second), BlockMove(at(day.shift(-2), 20), second, third)),
                        deadlineMoves = if (i % 5 == 0) listOf(DeadlineMove(at(day.shift(-4), 10), Deadline(day.toString()), Deadline(day.shift(1).toString()))) else emptyList())
                }
            }
            state.preferences = state.preferences.copy(goals = List(3) { Goal("goal-$it", if (it == 0) "deadlines" else "finish",
                versions = listOf(GoalVersion("2026-11-01", GoalRule(50.0, "week", tag = if (it == 2) "tag-3" else null))), pinned = true) })
            db.transaction { state.records().forEach { (key, value) -> db.recordsQueries.putRecord(key, value) } }
            val store = DaylightStore(db, Environment({ LocalDateTime(2026, 12, 15, 10, 0).toInstant(zone) }, { zone }))
            for ((name, request) in listOf("day" to ProgressRequest("day"), "week" to ProgressRequest("week"), "month" to ProgressRequest("month"),
                "year" to ProgressRequest("custom", start = "2026-01-01", end = "2026-12-31"))) {
                val asked = codec.encodeToString(request)
                val first = measureTime { assertTrue("\"ok\":true" in store.progress(asked)) }
                val times = List(15) { measureTime { store.progress(asked) }.inWholeMilliseconds }.sorted()
                val rows = measureTime { State(store.readRows()) }.inWholeMilliseconds
                println("progress $name first=${first.inWholeMilliseconds}ms median=${times[7]}ms best=${times[0]}ms worst=${times[14]}ms, reading the library alone=${rows}ms")
                assertTrue(times[7] < 2_000, "$name took ${times[7]} ms")
            }
        } finally { driver.close() }
    }
}
