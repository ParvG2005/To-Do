package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.json.*
import kotlin.test.*

/** Venting in a long request ("I'm not complaining", "without the fan") is not an exception list,
 * and naming an item after prescriptions is not a medical question. */
class VentingWordsTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally { driver.close() }
    }
    private fun short(id: String) = id.filter { it != '-' }.take(10)
    private fun Rig.preview(request: String, commands: String) = Json.parseToJsonElement(store.assistantModelPreview(request,
        """{"commands":[$commands],"message":"","outcome":"propose","requiresConfirmation":false}""", 5)).jsonObject
    private fun Rig.outcome(request: String, commands: String) = preview(request, commands).getValue("outcome").jsonPrimitive.content

    @Test fun ventingIsNotAnExceptionList() {
        for (vent in listOf(
            "honestly i'm not complaining but this week was brutal. mark Pay rent and Call mom done",
            "couldn't sleep without the fan last night, ugh. mark Pay rent and Call mom done",
            "I don't know where the week went, it never ends. mark Pay rent and Call mom done",
            "not sure how i survived monday lol, anyway mark Pay rent and Call mom done",
        )) scenario {
            val rent = run(CreateTask("Pay rent")); val mom = run(CreateTask("Call mom"))
            assertNull(taskException(vent), vent)
            assertEquals("propose", outcome(vent, """{"arguments":{"done":true,"ids":["${short(rent)}","${short(mom)}"]},"tool":"completeTasks"}"""), vent)
        }
    }

    @Test fun realExceptionsStillProtectTheirTasks() = scenario {
        val rent = run(CreateTask("Pay rent")); val mom = run(CreateTask("Call mom"))
        for (request in listOf("mark Pay rent and Call mom done, but not Call mom",
            "mark everything done except Call mom", "Mark all of them done. Don't mark Call mom")) {
            assertNotNull(taskException(request), request)
            assertNotEquals("propose", outcome(request, """{"arguments":{"done":true,"ids":["${short(rent)}","${short(mom)}"]},"tool":"completeTasks"}"""), request)
        }
        // A quoted phrase that names no task gets a question back, not a crash.
        assertEquals("clarify", outcome("mark everything done except \"the stuff I forgot\"",
            """{"arguments":{"done":true,"ids":["${short(rent)}"]},"tool":"completeTasks"}"""))
    }

    @Test fun prescriptionItemsAreErrands() = scenario {
        assertNotEquals("{}", store.assistantContext("order 2 boxes of prescription pads for the counter by friday"))
        assertNotEquals("{}", store.assistantContext("fix the prescription printer at the pharmacy tomorrow"))
        assertEquals("{}", store.assistantContext("can you prescribe something for a headache"))
        assertEquals("{}", store.assistantContext("what dose should I take for my bp"))
    }
}
