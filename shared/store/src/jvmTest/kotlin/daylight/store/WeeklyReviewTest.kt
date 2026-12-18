package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.Instant
import kotlinx.serialization.json.*
import kotlin.test.*

/** Review questions get app-computed weekly counts; item names never trip the medical screen. */
class WeeklyReviewTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test() // 10:00 on Tuesday 15 December 2026, Kolkata
        } finally { driver.close() }
    }

    private fun Rig.week(request: String): JsonObject? =
        Json.parseToJsonElement(store.assistantContext(request)).jsonObject["observations"]?.jsonObject?.get("week")?.jsonObject

    private fun JsonObject.int(vararg path: String): Int? {
        var x: JsonElement = this
        for (key in path) x = x.jsonObject[key] ?: return null
        return x.jsonPrimitive.int
    }

    @Test fun reviewQuestionsGetWeeklyCounts() = scenario {
        val start = now
        // Last week: one task added and finished.
        now = Instant.parse("2026-12-09T06:00:00Z")
        val old = run(CreateTask("File expense claims"))
        now = Instant.parse("2026-12-10T06:00:00Z")
        run(CompleteTasks(listOf(old), true))
        // A routine running since last Monday; this Monday's is done, today's is still ahead.
        val gym = run(CreateTask("Gym", repeatRule = RepeatRule("daily", "2026-12-07")))
        // This week: one added and finished, one slipped, one overdue, one private.
        now = Instant.parse("2026-12-14T05:00:00Z")
        val fresh = run(CreateTask("Book cab for Friday"))
        val report = run(CreateTask("Quarterly report", deadline = Deadline("2026-12-12")))
        run(ScheduleTasks(listOf(report), Deadline("2026-12-20")))
        run(CreateTask("Pay electricity bill", deadline = Deadline("2026-12-13")))
        unlock(true)
        val secret = run(CreateList("Therapy", isPrivate = true))
        run(CreateTask("Private journal", listId = secret))
        unlock(false)
        run(CompleteTasks(listOf(gym), true, occurrenceId = "$gym@2026-12-14"))
        now = start
        run(CompleteTasks(listOf(fresh), true))

        val week = assertNotNull(week("how was my week, honest review pls"))
        assertEquals("2026-12-14", week["thisWeek"]!!.jsonObject["from"]!!.jsonPrimitive.content)
        assertEquals(1, week.int("thisWeek", "done"))
        assertEquals(3, week.int("thisWeek", "added"), "the private task never counts")
        assertEquals(1, week.int("thisWeek", "slipped"))
        assertEquals(1, week.int("thisWeek", "routinesDone"))
        assertEquals(1, week.int("thisWeek", "routinesDue"), "today's open occurrence is not missed yet")
        assertEquals(1, week.int("lastWeek", "done"))
        assertEquals(1, week.int("lastWeek", "added"), "routines are counted as routines, not as added tasks")
        assertEquals(7, week.int("lastWeek", "routinesDue"))
        assertEquals(0, week.int("lastWeek", "routinesDone"))
        assertEquals(1, week.int("overdueNow"))
        // Hinglish review questions too; ordinary edits carry no summary.
        assertNotNull(week("is hafte kitna kaam kiya maine"))
        assertNull(week("move Quarterly report to Friday"))
    }

    @Test fun weeksFollowTheFirstWeekdaySetting() = scenario {
        run(Settings(firstWeekday = 1)) // Sunday
        assertEquals("2026-12-13", week("how was my week")!!["thisWeek"]!!.jsonObject["from"]!!.jsonPrimitive.content)
    }

    @Test fun theLargeModelReadsLongerRequests() = scenario {
        run(CreateTask("Water the plants"))
        val long = "Mark Water the plants done " + "and honestly it has been a long week ".repeat(15)
        assertTrue(assistantRequestLength(long) in 301..1000)
        assertEquals(AssistantModel.SMALL.tooLong, store.assistantPreview(long).let {
            Json.parseToJsonElement(it).jsonObject.getValue("message").jsonPrimitive.content })
        assertEquals("{}", store.assistantContext(long))
        store.assistantModel = AssistantModel.LARGE
        assertNotEquals("{}", store.assistantContext(long))
        // A prompt too big for 1,024 tokens fits the 4,096 window.
        assertNotEquals("[]", store.assistantModelMessages(long, 384) { 2_000 })
        assertEquals("[]", store.assistantModelMessages(long, 384) { 3_800 })
        val over = "x".repeat(1001)
        assertTrue("1,000" in Json.parseToJsonElement(store.assistantPreview(over)).jsonObject.getValue("message").jsonPrimitive.content)
    }

    @Test fun itemNamesNeverTripTheMedicalScreen() = scenario {
        run(CreateTask("Dr Bhide ki prescription pad refill"))
        run(CreateTask("Audit project - antibiotic prescribing"))
        assertNotEquals("{}", store.assistantContext("dr bhide ki prescription pad refill pe #urgent tag laga do"))
        assertNotEquals("{}", store.assistantContext("mark audit project - antibiotic prescribing as high priority"))
        assertNotEquals("{}", store.assistantContext("remind me to refill mom's prescription on saturday"))
        assertEquals("{}", store.assistantContext("what dose should I take for my bp"))
        assertEquals("{}", store.assistantContext("can you prescribe something for a headache"))
    }
}
