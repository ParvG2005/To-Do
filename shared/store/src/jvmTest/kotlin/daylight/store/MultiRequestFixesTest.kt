package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.json.*
import kotlin.test.*

/** Two gaps the multi-part training rows hit: "keep 90 min for X" read as an exception, and a task
 * linked to a tracker made earlier in the same reply. */
class MultiRequestFixesTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally { driver.close() }
    }
    private fun short(id: String) = id.filter { it != '-' }.take(10)
    private fun propose(vararg commands: String) =
        """{"commands":[${commands.joinToString(",")}],"message":"","outcome":"propose","requiresConfirmation":false}"""
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    @Test fun reservingTimeOrQuotingATitleIsNotAnException() {
        for (request in listOf(
            "add “Pack bag”, and keep 90 min this wed for “Buy gulal”",
            "schedule “Buy gulal” tomorrow, keep 2 hours for it",
            "plan my evening but keep half an hour for “Call mom”",
            "add “Read notes”. leave some time for “Buy gulal” on Friday",
            "mark “Run without music” done",
            "tag the dividers college, keep dedh ghanta free tomorrow 9 pm for Buy gulal",
            "push Buy gulal to tuesday. keep a reminder half an hour before Call mom",
            "add the step Collect fees, keep it under Make video",
            "tag Buy gulal home. without Fix bibliography i cant start Prepare paper",
            "complete “Do not disturb setup” and “Gym”",
        )) assertNull(taskException(request), request)

        // Real exceptions still count, also next to a quoted title that holds a marker word.
        for (request in listOf(
            "delete all done tasks, but keep “Buy gulal”",
            "complete everything except “Gym without phone”",
            "move all of Errands to Home, not “Buy gulal”",
            "clear the list. keep the gifts",
            "move all of Errands to Home without Buy gulal",
            "delete all of Errands, keep it in mind that Buy gulal stays",
        )) assertNotNull(taskException(request), request)
    }

    @Test fun keepingTimeForANamedTaskReachesIt() = scenario {
        val gulal = run(CreateTask("Buy gulal"))
        val request = "add “Pack bag”, and keep 90 min this wed for “Buy gulal”"
        val reply = propose("""{"arguments":{"title":"Pack bag"},"tool":"createTask"}""",
            """{"arguments":{"block":{"date":"2026-12-16","durationMin":90},"ids":["${short(gulal)}"]},"tool":"scheduleBlocks"}""")
        val preview = Json.parseToJsonElement(store.assistantModelPreview(request, reply, 5)).jsonObject
        assertEquals("propose", preview.text("outcome"), preview.toString())
        assertEquals(2, preview.getValue("cards").jsonArray.size)
    }

    @Test fun aTaskLinksToATrackerMadeInTheSameReply() = scenario {
        val request = "make a Reading tracker for pages, add Read Atomic Habits and link it with 20 pages"
        val tracker = """{"arguments":{"tracker":{"fields":[{"id":"pages","name":"Pages","type":"number"}],"name":"Reading"}},"tool":"saveTracker"}"""
        val task = """{"arguments":{"title":"Read Atomic Habits"},"tool":"createTask"}"""
        fun link(field: String) = """{"arguments":{"taskId":"$2","trackerId":"$1","values":[{"fieldId":"$field","value":"20"}]},"tool":"linkTracker"}"""
        val grammar = Regex(store.assistantModelGrammar(store.assistantModelMessages(request, 192) { 1 }, "regex"))
        assertTrue(grammar.matches(propose(tracker, task, link("pages"))))

        // A field the new tracker does not have is refused by the store, not applied.
        assertEquals("clarify", Json.parseToJsonElement(
            store.assistantModelPreview(request, propose(tracker, task, link("minutes")), 5)).jsonObject.text("outcome"))

        val preview = store.assistantModelPreview(request, propose(tracker, task, link("pages")), 5)
        assertEquals("propose", Json.parseToJsonElement(preview).jsonObject.text("outcome"), preview)
        assertEquals("true", Json.parseToJsonElement(store.assistantApply(preview)).jsonObject.text("ok"))
        val state = State(store.readRows())
        val book = state.tasks.values.single { it.title == "Read Atomic Habits" }
        val link = assertNotNull(state.trackLinks[book.id])
        assertEquals("Reading", state.trackers.getValue(link.trackerId).name)
        assertEquals(listOf("pages" to "20"), link.values.map { it.fieldId to it.value })
    }
}
