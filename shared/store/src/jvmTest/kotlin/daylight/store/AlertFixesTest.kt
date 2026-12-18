package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.Instant
import kotlinx.serialization.json.*
import kotlin.test.*

/** A one-off reminder is a local date and time the model can write; turning a ready alert off needs no confirmation. */
class AlertFixesTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test() // 10:00 on Tuesday 15 December 2026, Kolkata
        } finally { driver.close() }
    }

    private fun short(id: String) = id.filter { it != '-' }.take(10)
    private fun propose(command: String) =
        """{"commands":[$command],"message":"","outcome":"propose","requiresConfirmation":false}"""

    @Test fun oneOffRemindersTakeALocalDateAndTime() = scenario {
        val stamps = run(CreateTask("Buy stamps"))
        val request = "remind me about Buy stamps on Friday at 5:30 pm"
        val grammar = Regex(store.assistantModelGrammar(store.assistantModelMessages(request, 192) { 1 }, "regex"))
        val reply = propose("""{"arguments":{"alert":{"anchor":"none","date":"2026-12-18","time":"17:30"},"id":"${short(stamps)}"},"tool":"saveAlert"}""")
        assertTrue(grammar.matches(reply))
        val preview = store.assistantModelPreview(request, reply, 5)
        assertEquals("propose", Json.parseToJsonElement(preview).jsonObject.getValue("outcome").jsonPrimitive.content)
        assertEquals("true", Json.parseToJsonElement(store.assistantApply(preview)).jsonObject.getValue("ok").jsonPrimitive.content)
        val alert = task(stamps).alerts.single { it.anchor == "none" }
        assertEquals(Instant.parse("2026-12-18T12:00:00Z").toEpochMilliseconds(), alert.epochMillis)
        assertEquals("Asia/Kolkata", alert.zone)
        assertNull(alert.time)
    }

    @Test fun turningTheReadyAlertOffNeedsNoConfirmation() = scenario {
        val draft = run(CreateTask("Draft the proposal"))
        val send = run(CreateTask("Send the proposal"))
        run(AddDependency(draft, send))
        run(SetReady(send, true))
        val reply = propose("""{"arguments":{"enabled":false,"id":"${short(send)}"},"tool":"setReady"}""")
        val preview = Json.parseToJsonElement(store.assistantModelPreview("turn off the ready alert for Send the proposal", reply, 5)).jsonObject
        assertEquals("propose", preview.getValue("outcome").jsonPrimitive.content)
        assertEquals(false, preview["requiresConfirmation"]?.jsonPrimitive?.boolean ?: false)
    }
}
