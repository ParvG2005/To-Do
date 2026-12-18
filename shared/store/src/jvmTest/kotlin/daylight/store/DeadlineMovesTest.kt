package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.Instant
import kotlinx.serialization.json.*
import kotlin.test.*

/** A one-off task remembers each time its deadline slips, so "what should I do first" can put it first. */
class DeadlineMovesTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test() // 10:00 on Tuesday 15 December 2026, Kolkata
        } finally { driver.close() }
    }

    @Test fun reschedulingLogsEachMove() = scenario {
        now = Instant.parse("2026-12-08T04:30:00Z")
        val report = run(CreateTask("Sprint report", deadline = Deadline("2026-12-08", "18:00")))
        now = Instant.parse("2026-12-08T17:00:00Z")
        run(ScheduleTasks(listOf(report), Deadline("2026-12-09", "18:00")))
        now = Instant.parse("2026-12-10T03:00:00Z")
        run(EditTask(report, deadline = Deadline("2026-12-12")))
        // Changing something else, or setting the same deadline again, is not a move.
        run(EditTask(report, priority = "high"))
        run(ScheduleTasks(listOf(report), Deadline("2026-12-12")))
        val moves = task(report).deadlineMoves
        assertEquals(listOf("2026-12-08", "2026-12-09"), moves.map { it.from!!.date })
        assertEquals(listOf("2026-12-09", "2026-12-12"), moves.map { it.to!!.date })
        assertEquals(Instant.parse("2026-12-08T17:00:00Z").toEpochMilliseconds(), moves.first().at)
        // Clearing the deadline is a move too: the goal was dropped.
        run(EditTask(report, clearDeadline = true))
        assertNull(task(report).deadlineMoves.last().to)
        // Undo takes the move back with the change.
        run(Undo)
        assertEquals(2, task(report).deadlineMoves.size)
    }

    @Test fun firstDeadlinesRepeatsAndTemplatesStartClean() = scenario {
        val later = run(CreateTask("Renew bus pass"))
        run(ScheduleTasks(listOf(later), Deadline("2026-12-20")))
        assertTrue(task(later).deadlineMoves.isEmpty(), "giving a task its first deadline is not a delay")
        val gym = run(CreateTask("Gym", deadline = Deadline("2026-12-15", "07:00"),
            repeatRule = RepeatRule("daily", "2026-12-15")))
        run(ScheduleTasks(listOf(gym), Deadline("2026-12-16", "07:00")))
        assertTrue(task(gym).deadlineMoves.isEmpty(), "repeating tasks keep per-occurrence history instead")
        val trip = run(CreateTask("Trip prep", deadline = Deadline("2026-12-18")))
        run(ScheduleTasks(listOf(trip), Deadline("2026-12-19")))
        val template = run(SaveTemplate(trip))
        val copy = run(ApplyTemplate(template, anchor = "2027-01-05"))
        assertTrue(task(copy).deadlineMoves.isEmpty())
        // The log keeps only the latest 20 moves.
        repeat(25) { run(ScheduleTasks(listOf(trip), Deadline("2026-12-${20 + it % 9}"))) }
        assertEquals(20, task(trip).deadlineMoves.size)
        assertEquals("2026-12-18", task(trip).deadlineMoves.first().from!!.date, "the original goal survives trimming")
    }

    @Test fun slipsCompareInstantsAcrossZones() {
        val ist = Deadline("2026-12-20", "10:00", "Asia/Kolkata").resolved(kotlinx.datetime.TimeZone.UTC)
        // 07:00 in London is 12:30 in Kolkata: later, though the clock reading is earlier.
        val london = Deadline("2026-12-20", "07:00", "Europe/London").resolved(kotlinx.datetime.TimeZone.UTC)
        assertTrue(DeadlineMove(0, ist, london).isSlip)
        assertFalse(DeadlineMove(0, london, ist).isSlip)
        assertTrue(DeadlineMove(0, ist, null).isSlip, "dropping a goal is a slip")
        assertFalse(DeadlineMove(0, Deadline("2026-12-20"), Deadline("2026-12-19")).isSlip)
    }

    @Test fun priorityEdgeCases() = scenario {
        now = Instant.parse("2026-12-07T04:30:00Z")
        val dropped = run(CreateTask("Renew passport", deadline = Deadline("2026-12-08")))
        run(ScheduleTasks(listOf(dropped), Deadline("2026-12-10")))
        run(EditTask(dropped, clearDeadline = true))
        now = Instant.parse("2026-12-15T04:30:00Z") // 10:00 Kolkata
        val standup = run(CreateTask("Standup", deadline = Deadline("2026-12-15", "07:00")))
        val late = run(CreateTask("Send invoice", deadline = Deadline("2026-12-15", "08:00")))
        val second = run(CreateTask("Dentist", deadline = Deadline("2026-12-15", "12:30")))
        val first = run(CreateTask("HR interview", deadline = Deadline("2026-12-15", "11:00")))
        val urgent = run(CreateTask("Mock test", priority = "high", deadline = Deadline("2026-12-16")))
        val shift = run(CreateTask("Night shift", deadline = Deadline("2026-12-15", "20:00"),
            repeatRule = RepeatRule("daily", "2026-12-01")))
        val logo = run(CreateTask("Final logo", deadline = Deadline("2026-12-12"), notes = "Waiting for client approval on colours"))
        val approval = run(CreateTask("Client approves colours"))
        run(AddDependency(approval, logo))
        run(CompleteTasks(listOf(standup), true))

        val context = Json.parseToJsonElement(store.assistantContext("what should I do first?")).jsonObject.getValue("context").jsonObject
        val shown = context["tasks"]!!.jsonArray.map { it.jsonObject }
        val ids = shown.map { it.getValue("id").jsonPrimitive.content }
        // Soonest imminent first; then slipped, overdue by hours today included, oldest goal first;
        // then high priority due soon; then today's repeating obligations.
        val order = listOf(first, second, dropped, logo, late, urgent, shift)
        assertEquals(order, ids.filter { it in order })
        assertTrue(standup !in ids, "done tasks stay out")
        // The prerequisite follows the task it blocks, the link is shown, and the note says why it waits.
        assertEquals(ids.indexOf(logo) + 1, ids.indexOf(approval))
        assertTrue(context["dependencies"]!!.jsonArray.any { it.jsonObject["from"]!!.jsonPrimitive.content == approval })
        assertEquals("Waiting for client approval on colours",
            shown.single { it.getValue("id").jsonPrimitive.content == logo }.getValue("notes").jsonPrimitive.content)
        // Notes stay out of ordinary requests.
        val plain = Json.parseToJsonElement(store.assistantContext("rename Final logo to Final logo v2")).jsonObject
            .getValue("context").jsonObject["tasks"]!!.jsonArray.map { it.jsonObject }
        assertTrue(plain.none { "notes" in it })
    }

    @Test fun priorityQuestionsPutSlippedTasksFirst() = scenario {
        now = Instant.parse("2026-12-07T04:30:00Z")
        val slipped = run(CreateTask("Write sprint report", deadline = Deadline("2026-12-07", "18:00")))
        val overdue = run(CreateTask("Pay hostel fee", deadline = Deadline("2026-12-11")))
        val urgent = run(CreateTask("Mock interview prep", priority = "high", deadline = Deadline("2026-12-16")))
        val today = run(CreateTask("Laundry", deadline = Deadline("2026-12-15")))
        val later = run(CreateTask("Book flights", deadline = Deadline("2026-12-28")))
        val once = run(CreateTask("Call landlord", deadline = Deadline("2026-12-14")))
        val pulled = run(CreateTask("Submit visa form", deadline = Deadline("2026-12-30")))
        val interview = run(CreateTask("HR interview", deadline = Deadline("2026-12-15", "12:00")))
        now = Instant.parse("2026-12-08T16:00:00Z")
        run(ScheduleTasks(listOf(slipped), Deadline("2026-12-10")))
        run(ScheduleTasks(listOf(once), Deadline("2026-12-24")))
        run(ScheduleTasks(listOf(pulled), Deadline("2026-12-26")))
        run(ScheduleTasks(listOf(pulled), Deadline("2026-12-22")))
        now = Instant.parse("2026-12-11T16:00:00Z")
        run(ScheduleTasks(listOf(slipped), Deadline("2026-12-17")))
        now = Instant.parse("2026-12-15T04:30:00Z")

        fun tasks(request: String) = Json.parseToJsonElement(store.assistantContext(request)).jsonObject
            .getValue("context").jsonObject["tasks"]?.jsonArray.orEmpty().map { it.jsonObject }
        for (request in listOf("What should I do first today?", "kya priority hai aaj", "what have I been avoiding")) {
            val ids = tasks(request).map { it.getValue("id").jsonPrimitive.content }
            // Due in the next 3 hours, then slipped (oldest original goal first), then high priority due soon,
            // then the rest of today.
            val order = listOf(interview, slipped, overdue, urgent, today)
            assertEquals(order, ids.filter { it in order }, request)
            assertFalse(later in ids, request)
            assertFalse(once in ids, "moved once to a later date is not slipping: $request")
            assertFalse(pulled in ids, "pulling a deadline earlier is not slipping: $request")
        }
        val report = tasks("what should I do first").single { it.getValue("id").jsonPrimitive.content == slipped }
        assertEquals(2, report.getValue("slipped").jsonPrimitive.int)
        assertEquals("2026-12-07", report.getValue("firstDue").jsonObject.getValue("date").jsonPrimitive.content)
        // An edit is not a priority question.
        assertTrue(tasks("Make Laundry top priority").none { it.getValue("id").jsonPrimitive.content == slipped })
        // A finished task drops its history from the context.
        run(CompleteTasks(listOf(slipped), true))
        assertTrue(tasks("Write sprint report").single().let { "slipped" !in it })
    }

    @Test fun shiftsSoonAndMixedQuestionsLeadWithPriority() = scenario {
        // 10:00 Kolkata. Laundry is three days overdue; the shift starts at 10:15.
        val laundry = run(CreateTask("Laundry", deadline = Deadline("2026-12-12")))
        val shift = run(CreateTask("Ward shift", repeatRule = RepeatRule("daily", "2026-12-01", times = listOf("10:15"))))
        val interview = run(CreateTask("HR interview", deadline = Deadline("2026-12-15", "11:30")))
        fun ids(request: String) = Json.parseToJsonElement(store.assistantContext(request)).jsonObject
            .getValue("context").jsonObject["tasks"]!!.jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }
        assertEquals(listOf(shift, interview, laundry), ids("what should I do first").filter { it in setOf(shift, interview, laundry) })
        // A mixed date-and-priority question keeps the priority order.
        assertEquals(listOf(shift, interview, laundry),
            ids("What's overdue and what should I do first today?").filter { it in setOf(shift, interview, laundry) })
    }

    @Test fun trimmingKeepsPrerequisitesWithTheTaskTheyBlock() {
        val tasks = (1..8).map { i -> buildJsonObject { put("id", "t$i"); put("title", "Filler $i"); put("listId", JsonNull) } } +
            buildJsonObject { put("id", "logo"); put("title", "Final logo"); put("listId", JsonNull) } +
            buildJsonObject { put("id", "ok"); put("title", "Client sign-off"); put("listId", JsonNull) }
        val input = buildJsonObject {
            put("request", "move Final logo to Friday")
            putJsonObject("context") {
                put("tasks", JsonArray(tasks))
                putJsonArray("dependencies") { addJsonObject { put("from", "ok"); put("to", "logo") } }
            }
        }.toString()
        val out = Json.parseToJsonElement(AssistantFit.fit(input, "move Final logo to Friday", AssistantFit.MAX_LEVEL)).jsonObject
            .getValue("context").jsonObject
        val kept = out.getValue("tasks").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }
        assertEquals(listOf("logo", "ok"), kept)
        assertEquals(1, out.getValue("dependencies").jsonArray.size)
    }
}
