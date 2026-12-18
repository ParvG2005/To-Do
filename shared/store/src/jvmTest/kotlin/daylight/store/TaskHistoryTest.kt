package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*
import kotlin.test.*

/** "Did I finish it on time", "maine kitni baar postpone kiya", "how did last week go": what happened, as app facts. */
class TaskHistoryTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test() // 10:00 on Tuesday 15 December 2026, Kolkata
        } finally { driver.close() }
    }

    private fun Rig.context(request: String) = Json.parseToJsonElement(store.assistantContext(request)).jsonObject
    private fun Rig.taskIn(request: String, id: String) = context(request).getValue("context").jsonObject["tasks"]
        ?.jsonArray?.map { it.jsonObject }?.singleOrNull { it.getValue("id").jsonPrimitive.content == id }
    private fun JsonObject.int(key: String) = getValue(key).jsonPrimitive.int

    /** A finished report that slipped twice, a finished task never moved, and one pulled earlier. */
    private fun Rig.history(): Triple<String, String, String> {
        now = Instant.parse("2026-12-07T04:30:00Z") // Monday of last week
        val report = run(CreateTask("Sprint report", deadline = Deadline("2026-12-08", "18:00")))
        val gift = run(CreateTask("Buy Diwali gift", deadline = Deadline("2026-12-10")))
        val guard = run(CreateTask("Ship cache guard", deadline = Deadline("2026-12-12")))
        now = Instant.parse("2026-12-08T13:00:00Z")
        run(ScheduleTasks(listOf(report), Deadline("2026-12-09", "18:00")))
        run(ScheduleTasks(listOf(guard), Deadline("2026-12-10")))
        now = Instant.parse("2026-12-09T13:00:00Z")
        run(ScheduleTasks(listOf(report), Deadline("2026-12-11", "18:00")))
        run(CompleteTasks(listOf(gift), true))
        now = Instant.parse("2026-12-10T10:00:00Z")
        run(CompleteTasks(listOf(guard), true))
        now = Instant.parse("2026-12-12T06:00:00Z") // a day after the report's last deadline
        run(CompleteTasks(listOf(report), true))
        now = Instant.parse("2026-12-15T04:30:00Z")
        return Triple(report, gift, guard)
    }

    @Test fun finishedTasksCarryTheirWholeRecord() = scenario {
        val (report, gift, guard) = history()
        val facts = assertNotNull(taskIn("did I finish the sprint report on time?", report))
        assertEquals("2026-12-12T11:30", facts.getValue("completedAt").jsonPrimitive.content)
        assertFalse(facts.getValue("completedOnTime").jsonPrimitive.boolean)
        assertEquals("2026-12-08", facts.getValue("firstDue").jsonObject.getValue("date").jsonPrimitive.content)
        assertEquals(2, facts.int("moveCount")); assertEquals(2, facts.int("slipped")); assertEquals(0, facts.int("earlierMoves"))
        assertEquals(7, facts.int("daysSinceOriginalDue"))
        assertEquals(listOf("later", "later"), facts.getValue("deadlineMoves").jsonArray.map { it.jsonObject.getValue("kind").jsonPrimitive.content })
        // A task never moved says so with zeros, rather than leaving the counts out.
        val never = assertNotNull(taskIn("did i get the diwali gift done on time?", gift))
        assertEquals(0, never.int("moveCount")); assertEquals(0, never.int("slipped"))
        assertTrue(never.getValue("completedOnTime").jsonPrimitive.boolean)
        // Pulling a deadline earlier is a move but not a slip.
        val early = assertNotNull(taskIn("did I manage to ship the cache guard early?", guard))
        assertEquals(1, early.int("earlierMoves")); assertEquals(0, early.int("slipped"))
    }

    @Test fun hinglishAndPlainQuestionsFindFinishedTasks() = scenario {
        val (report, _, _) = history()
        for (request in listOf("maine sprint report kitni baar postpone kiya", "how many times did i push the sprint report",
            "why did I keep moving the sprint report?")) {
            val facts = assertNotNull(taskIn(request, report), request)
            assertEquals(2, facts.int("slipped"), request)
        }
        // A plain command about the task is not a history question: no record attached.
        val plain = assertNotNull(taskIn("rename sprint report to Sprint 12 report", report))
        assertNull(plain["moveCount"])
    }

    @Test fun lastWeekReviewCountsWhatHappened() = scenario {
        val (report, gift, guard) = history()
        val review = context("how did last week go?").getValue("observations").jsonObject.getValue("review").jsonObject
        val period = review.getValue("period").jsonObject
        // Weeks start on Monday by default: last week is 7 to 13 December.
        assertEquals("2026-12-07", period.getValue("from").jsonPrimitive.content)
        assertEquals("2026-12-13", period.getValue("to").jsonPrimitive.content)
        assertEquals(3, period.int("created")); assertEquals(3, period.int("completed"))
        assertEquals(2, period.int("completedOnTime")); assertEquals(1, period.int("completedLate"))
        assertEquals(1, period.int("tasksSlipped")); assertEquals(1, period.int("deadlinesPulledEarlier"))
        assertEquals(0, period.int("deadlinesCleared")); assertEquals(0, period.int("stillOpen"))
        // Asking which ones lists them.
        val which = context("which tasks did I finish late last week?").getValue("observations").jsonObject
            .getValue("review").jsonObject.getValue("period").jsonObject
        assertEquals(listOf(report), which.getValue("lateIds").jsonArray.map { it.jsonPrimitive.content })
        assertTrue(which.getValue("completedIds").jsonArray.map { it.jsonPrimitive.content }.containsAll(listOf(gift, guard)))
        // A comparison brings the week before.
        val compare = context("was last week better than the week before?").getValue("observations").jsonObject
            .getValue("review").jsonObject.getValue("previous").jsonObject
        assertEquals("2026-11-30", compare.getValue("from").jsonPrimitive.content)
        assertEquals(0, compare.int("completed"))
    }

    @Test fun privateTasksStayOutOfCounts() = scenario {
        now = Instant.parse("2026-12-08T04:30:00Z")
        unlock(true)
        val vault = run(CreateList("Health", isPrivate = true))
        val secret = run(CreateTask("Therapy session", listId = vault, deadline = Deadline("2026-12-08")))
        run(ScheduleTasks(listOf(secret), Deadline("2026-12-10")))
        run(CompleteTasks(listOf(secret), true))
        unlock(false)
        now = Instant.parse("2026-12-15T04:30:00Z")
        val text = store.assistantContext("which tasks did I finish or push last week?")
        assertFalse(secret in text)
        val period = Json.parseToJsonElement(text).jsonObject["observations"]?.jsonObject?.get("review")
            ?.jsonObject?.getValue("period")?.jsonObject
        assertNotNull(period)
        assertEquals(0, period.int("completed")); assertEquals(0, period.int("tasksSlipped")); assertEquals(0, period.int("created"))
    }

    @Test fun lookAheadQuestionsStayLookups() = scenario {
        history()
        for (request in listOf("What's due this week?", "Anything overdue?", "what's next"))
            assertNull(context(request)["observations"]?.jsonObject?.get("review"), request)
    }

    @Test fun periodsFromWords() {
        val today = LocalDate(2026, 12, 15) // a Tuesday
        fun p(text: String, first: Int = 2) = requestedPeriod(text, today, first, past = true)?.let { "${it.from}..${it.to}" }
        assertEquals("2026-12-14..2026-12-14", p("what did i finish yesterday"))
        assertEquals("2026-12-14..2026-12-14", p("kal kya kiya"))
        assertEquals("2026-12-07..2026-12-13", p("pichle hafte kitne kaam hue"))
        assertEquals("2026-12-06..2026-12-12", p("how was last week", first = 1)) // weeks from Sunday
        assertEquals("2026-12-08..2026-12-14", p("in the last 7 days"))
        assertEquals("2026-11-01..2026-11-30", p("what did i get done last month"))
        assertEquals("2026-11-01..2026-11-30", p("november mein kitna kaam hua"))
        assertEquals("2026-12-01..2026-12-14", p("earlier this month"))
        assertEquals("2026-11-01..2026-11-07", p("first week of november"))
        assertEquals("2026-12-02..2026-12-09", p("between 2026-12-02 and 2026-12-09"))
        assertNull(p("you may move it"))
    }

    @Test fun pastOccurrencesShowMissedButNeverToday() = scenario {
        now = Instant.parse("2026-12-07T01:00:00Z")
        val gym = run(CreateTask("Gym", repeatRule = RepeatRule("daily", "2026-12-07")))
        now = Instant.parse("2026-12-15T04:30:00Z")
        val due = store.assistantContext("how many gym sessions did i miss last week?")
        val history = Json.parseToJsonElement(due).jsonObject.getValue("observations").jsonObject
            .getValue("occurrenceHistory").jsonArray.single().jsonObject
        assertEquals(gym, history.getValue("taskId").jsonPrimitive.content)
        assertEquals(7, history.getValue("missed").jsonPrimitive.int)
        // Today's open session is upcoming, not missed.
        val week = Json.parseToJsonElement(store.assistantContext("how many gym sessions did i miss this week?")).jsonObject
            .getValue("observations").jsonObject.getValue("occurrenceHistory").jsonArray.single().jsonObject
        assertEquals(1, week.getValue("missed").jsonPrimitive.int)
        assertEquals(1, week.getValue("upcoming").jsonPrimitive.int)
    }
}
