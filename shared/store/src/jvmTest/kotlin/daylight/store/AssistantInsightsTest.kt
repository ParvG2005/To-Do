package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.Instant
import kotlinx.serialization.json.*
import kotlin.test.*

/** Blocked tasks bring their blockers and notes; workload questions get minutes against capacity;
 * questions that reach back months get monthly counts. */
class AssistantInsightsTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test() // 10:00 on Tuesday 15 December 2026, Kolkata
        } finally { driver.close() }
    }

    private fun Rig.context(request: String) = Json.parseToJsonElement(store.assistantContext(request)).jsonObject
    private fun JsonObject.tasks() = getValue("context").jsonObject.getValue("tasks").jsonArray.map { it.jsonObject }

    @Test fun stuckTasksBringTheirBlockersAndNotes() = scenario {
        val receipts = run(CreateTask("Scan the receipts", notes = "Landlord wants PDFs, not photos"))
        val form = run(CreateTask("Get Form 16 from HR"))
        val claim = run(CreateTask("Rent claim", notes = "HR portal closes on the 20th"))
        run(AddDependency(receipts, claim)); run(AddDependency(form, receipts))
        val tasks = context("rent claim's stuck, what can I actually do on it").tasks()
        val byId = tasks.associateBy { it.getValue("id").jsonPrimitive.content }
        assertTrue(receipts in byId && form in byId, "both levels of blockers are shown")
        assertEquals("HR portal closes on the 20th", byId.getValue(claim).getValue("notes").jsonPrimitive.content)
        assertEquals("Landlord wants PDFs, not photos", byId.getValue(receipts).getValue("notes").jsonPrimitive.content)
        // An edit carries no notes.
        assertNull(context("rename Rent claim to Rent reimbursement").tasks().single().jsonObject["notes"])
    }

    @Test fun everydayBlockerWordingFindsThePrerequisite() = scenario {
        val visa = run(CreateTask("Visa appointment", deadline = Deadline("2026-12-20")))
        val photos = run(CreateTask("Passport photos", deadline = Deadline("2026-12-17")))
        run(AddDependency(photos, visa))
        for (request in listOf("what am i waiting for on the visa appointment", "can i do the visa appointment yet?",
            "visa appointment ka kya scene hai", "visa appointment kiske wajah se pending hai",
            "why hasn't visa appointment moved")) {
            val c = context(request)
            val byId = c.tasks().associateBy { it.getValue("id").jsonPrimitive.content }
            assertTrue(photos in byId, request)
            // The edge and the prerequisite's own state come together.
            assertEquals("2026-12-17", byId.getValue(photos).getValue("deadline").jsonObject.getValue("date").jsonPrimitive.content, request)
            assertFalse(byId.getValue(photos).getValue("done").jsonPrimitive.boolean, request)
            assertTrue(c.getValue("context").jsonObject.getValue("dependencies").jsonArray.any {
                it.jsonObject.getValue("from").jsonPrimitive.content == photos && it.jsonObject.getValue("to").jsonPrimitive.content == visa
            }, request)
            // No note is stated as empty, so it differs from a note left out; a one-off says it does not repeat.
            assertEquals("", byId.getValue(visa).getValue("notes").jsonPrimitive.content, request)
            assertEquals(JsonNull, byId.getValue(visa).getValue("repeatRule"), request)
            assertEquals("none", byId.getValue(visa).getValue("priority").jsonPrimitive.content, request)
        }
        // A command still carries none of these stated defaults.
        val edit = context("rename Visa appointment to Visa interview").tasks().single { it.getValue("id").jsonPrimitive.content == visa }
        assertNull(edit["notes"]); assertNull(edit["priority"]); assertFalse("repeatRule" in edit)
    }

    @Test fun capacityDetailShowsBusyAndFreeTimeWithoutPrivateNames() = scenario {
        run(CreateTask("Client deck", block = WorkBlock(date = "2026-12-15", time = "11:00", durationMin = 240)))
        run(CreateTask("Vendor call", block = WorkBlock(date = "2026-12-15", time = "14:00", durationMin = 60)))
        run(CreateTask("Gym", block = WorkBlock(date = "2026-12-15", time = "18:00", durationMin = 60)))
        unlock(true)
        val vault = run(CreateList("Health", isPrivate = true))
        val therapy = run(CreateTask("Therapy", listId = vault, block = WorkBlock(date = "2026-12-15", time = "16:00", durationMin = 60)))
        unlock(false)
        val text = store.assistantContext("am I overbooked today, when am I free?")
        assertFalse(therapy in text || "Therapy" in text, "a private task gives no details")
        val load = Json.parseToJsonElement(text).jsonObject.getValue("observations").jsonObject.getValue("workload").jsonObject
        val day = load.getValue("days").jsonArray.first().jsonObject
        val minutes = day.getValue("minutes").jsonPrimitive.int
        val capacity = day.getValue("capacity").jsonPrimitive.int
        if (minutes > capacity) assertEquals(minutes - capacity, day.getValue("overCapacity").jsonPrimitive.int)
        else assertEquals(capacity - minutes, day.getValue("remaining").jsonPrimitive.int)
        val line = load.getValue("timeline").jsonArray.single().jsonObject
        fun spans(key: String) = line.getValue(key).jsonArray.map { it.jsonObject.let { s -> s.getValue("from").jsonPrimitive.content + "-" + s.getValue("to").jsonPrimitive.content } }
        // The private hour is busy time with no name; the deck and the call overlap for an hour.
        assertEquals(listOf("11:00-15:00", "16:00-17:00", "18:00-19:00"), spans("busy"))
        assertEquals(60, line.getValue("overlapMinutes").jsonPrimitive.int)
        assertEquals(listOf("10:00-11:00", "15:00-16:00", "17:00-18:00"), spans("free"))
    }

    @Test fun workloadQuestionsGetMinutesAgainstCapacity() = scenario {
        run(CreateTask("Packing list for Goa"))
        val deck = run(CreateTask("Client deck", block = WorkBlock(date = "2026-12-15", time = "11:00", durationMin = 240)))
        run(CreateTask("Gym", block = WorkBlock(date = "2026-12-15", time = "18:00", durationMin = 60)))
        val c = context("how packed is today")
        val load = c.getValue("observations").jsonObject.getValue("workload").jsonObject
        val today = load.getValue("days").jsonArray.first().jsonObject
        assertEquals("2026-12-15", today.getValue("date").jsonPrimitive.content)
        assertEquals(300, today.getValue("minutes").jsonPrimitive.int)
        assertEquals(360, today.getValue("capacity").jsonPrimitive.int)
        assertEquals(7, load.getValue("days").jsonArray.size)
        assertEquals(deck, load.getValue("today").jsonArray.first().jsonObject.getValue("taskId").jsonPrimitive.content)
        // "Packed" no longer pulls in the packing list.
        assertTrue(c.tasks().none { it.getValue("title").jsonPrimitive.content == "Packing list for Goa" })
        assertNull(context("rename Gym to Evening gym")["observations"]?.jsonObject?.get("workload"))
    }

    @Test fun longRangeQuestionsGetMonthlyCounts() = scenario {
        now = Instant.parse("2026-06-10T04:30:00Z")
        val walk = run(SaveTracker(Tracker(name = "Lunch walk", fields = listOf(TrackField("done", "Done", "yesNo")),
            goal = TrackGoal("day", 1.0))))
        for (d in 10..20) { now = Instant.parse("2026-06-${d}T04:30:00Z"); run(LogEntry(walk, listOf(TrackValue("done", "true")))) }
        run(ExcuseDays("2026-06-21", "2026-06-25", walk, "hills"))
        now = Instant.parse("2026-12-15T04:30:00Z")
        val obs = context("did my June break in the hills kill my lunch walk streak").getValue("observations").jsonObject
        val months = obs.getValue("trackerHistory").jsonArray.single().jsonObject.getValue("months").jsonArray.map { it.jsonObject }
        val june = months.first()
        assertEquals("2026-06", june.getValue("month").jsonPrimitive.content)
        assertEquals(11, june.getValue("logged").jsonPrimitive.int)
        assertEquals(5, june.getValue("excused").jsonPrimitive.int)
        assertEquals(5, june.getValue("missed").jsonPrimitive.int) // 26th to 30th
        assertEquals("2026-12", months.last().getValue("month").jsonPrimitive.content)
        // A short-range question keeps only the two-week view.
        assertNull(context("lunch walk streak").getValue("observations").jsonObject.getValue("trackerHistory")
            .jsonArray.single().jsonObject["months"])
    }
}
