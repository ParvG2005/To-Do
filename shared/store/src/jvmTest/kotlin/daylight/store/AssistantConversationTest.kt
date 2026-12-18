package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.Instant
import kotlinx.serialization.json.*
import kotlin.test.*

/** Big jobs come in batches ("the first 6 — want me to add the rest?"), and the next request sees the
 * last exchanges, so "yes, add the rest" or "make that one high priority" can be answered. */
class AssistantConversationTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test() // 10:00 on Tuesday 15 December 2026, Kolkata
        } finally { driver.close() }
    }

    private fun create(vararg titles: String, message: String = "") = """{"commands":[""" +
        titles.joinToString(",") { """{"arguments":{"title":"$it"},"tool":"createTask"}""" } +
        """],"message":"$message","outcome":"propose","requiresConfirmation":false}"""
    private fun Rig.conversation(request: String) =
        Json.parseToJsonElement(store.assistantContext(request)).jsonObject["conversation"]?.jsonArray?.map { it.jsonObject }
    private fun Rig.titles(request: String) = Json.parseToJsonElement(store.assistantContext(request)).jsonObject
        .getValue("context").jsonObject["tasks"]?.jsonArray.orEmpty().map { it.jsonObject.getValue("title").jsonPrimitive.content }
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    private val big = "add packing tasks: passport, charger, tickets, adapter, shoes, sunscreen, hat, meds"

    @Test fun aBatchCarriesItsLineAndTheNextRequestSeesIt() = scenario {
        store.assistantModel = AssistantModel.LARGE
        val first = store.assistantModelPreview(big,
            create("Pack passport", "Pack charger", "Pack tickets", message = "That's the first 3. Want me to add the rest?"), 5)
        val preview = Json.parseToJsonElement(first).jsonObject
        assertEquals("propose", preview.text("outcome"))
        assertEquals("That's the first 3. Want me to add the rest?", preview.text("message"))
        assertEquals("true", Json.parseToJsonElement(store.assistantApply(first)).jsonObject.text("ok"))

        val turn = assertNotNull(conversation("yes add the rest")).single()
        assertEquals(big, turn.text("request"))
        assertEquals("applied", turn.text("status"))
        assertEquals(3, turn.getValue("changes").jsonArray.size)
        // What the last batch created is shown again, so "make that one high priority" has its ids.
        assertTrue(titles("make the passport one high priority").contains("Pack passport"))

        // The follow-up works end to end, and the conversation grows.
        val rest = store.assistantModelPreview("yes add the rest", create("Pack adapter", "Pack shoes"), 5)
        assertEquals("true", Json.parseToJsonElement(store.assistantApply(rest)).jsonObject.text("ok"))
        assertEquals(listOf(big, "yes add the rest"), conversation("thanks")!!.map { it.text("request") })
    }

    @Test fun theSmallModelSeesOnlyTheLastExchange() = scenario {
        store.assistantPreview("what's due today?")
        store.assistantPreview("anything overdue?")
        assertEquals(listOf("anything overdue?"), conversation("ok")!!.map { it.text("request") })
        store.assistantModel = AssistantModel.LARGE
        assertEquals(listOf("what's due today?", "anything overdue?"), conversation("ok")!!.map { it.text("request") })
    }

    @Test fun cancelledOrReplacedProposalsAreMarkedNotApplied() = scenario {
        store.assistantModelPreview(big, create("Pack passport"), 5)
        assertEquals("proposed", conversation("hmm")!!.last().text("status"))
        store.assistantCancel()
        assertEquals("notApplied", conversation("hmm")!!.last().text("status"))
        store.assistantModel = AssistantModel.LARGE
        store.assistantModelPreview(big, create("Pack passport"), 5)
        store.assistantPreview("what's due today?") // asked before applying
        assertEquals(listOf("notApplied", null), conversation("ok")!!.takeLast(2).map { it["status"]?.jsonPrimitive?.content })
        assertFalse(snapshot().tasks.any { it.title == "Pack passport" })
    }

    @Test fun aQuietGapOrForgetStartsFresh() = scenario {
        store.assistantPreview("what's due today?")
        assertNotNull(conversation("and tomorrow?"))
        now = Instant.parse("2026-12-15T04:46:00Z") // 16 minutes later
        assertNull(conversation("and tomorrow?"))
        now = Instant.parse("2026-12-15T04:30:00Z")
        store.assistantPreview("what's due today?")
        store.assistantForget()
        assertNull(conversation("and tomorrow?"))
    }

    @Test fun aTurnThatNamesSomethingNowPrivateIsLeftOut() = scenario {
        val trip = run(CreateList("Goa trip"))
        run(CreateTask("Book the hostel", listId = trip))
        store.assistantPreview("what's left on Goa trip?")
        assertNotNull(conversation("ok"))
        unlock(true); run(EditList(trip, isPrivate = true)); unlock(false)
        assertNull(conversation("ok"))
    }

    @Test fun firstRequestsLookTheSameAsBefore() = scenario {
        run(CreateTask("Buy stamps"))
        assertFalse("conversation" in store.assistantContext("mark Buy stamps done"))
    }
}
