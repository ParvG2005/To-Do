package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.*
import kotlin.test.*

class AssistantGrammarTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally { driver.close() }
    }

    private fun short(id: String) = id.filter { it != '-' }.take(10)

    @Test fun repliesMatchOnlyTheTrainedShapeAndTheShownIds() = scenario {
        val folder = run(CreateList("Errands"))
        val stamps = run(CreateTask("Buy stamps", listId = folder))
        val request = "mark Buy stamps done"
        val messages = store.assistantModelMessages(request, 192) { 1 }
        val regex = Regex(store.assistantModelGrammar(messages, "regex"))
        val s = short(stamps)
        fun propose(commands: String, confirm: Boolean = false) =
            """{"commands":[$commands],"message":"","outcome":"propose","requiresConfirmation":$confirm}"""
        val complete = """{"arguments":{"done":true,"ids":["$s"]},"tool":"completeTasks"}"""

        assertTrue(regex.matches(propose(complete)))
        assertTrue(regex.matches(propose("""{"arguments":{"title":"Post the parcel"},"tool":"createTask"},""" +
            """{"arguments":{"from":"$s","to":"$1"},"tool":"addDependency"}""")))
        assertTrue(regex.matches(propose("""{"arguments":{"id":"$s","tags":[]},"tool":"editTask"}""")))
        assertTrue(regex.matches("""{"commands":[],"message":"Which list?","outcome":"clarify","requiresConfirmation":false}"""))
        // A batch of a larger job carries one short line.
        assertTrue(regex.matches(propose(complete).replace("\"message\":\"\"", "\"message\":\"That's the first one. Want me to add the rest?\"")))
        // The reply a store accepts is one the grammar allows.
        assertEquals("propose", codec.decodeFromString<AssistantPreview>(
            store.assistantModelPreview(request, propose(complete), 5)).outcome)

        val refused = listOf(
            propose(complete.replace(s, "0123456789")),                       // an ID the prompt never showed
            propose(complete.replace("\"done\":true,\"ids\"", "\"ids\":[\"$s\"],\"done\"")), // keys out of order
            propose("""{"arguments":{"ids":["$s"]},"tool":"completeTasks"}"""),  // a required argument missing
            propose("""{"arguments":{"id":"$s"},"tool":"deleteNow"}"""),        // a tool the model never gets
            propose("""{"arguments":{"isPrivate":true,"name":"Secret"},"tool":"createList"}"""),
            propose(complete).replace("\"message\":\"\"", "\"message\":\"${"x".repeat(301)}\""), // longer than a batch line
            """{"commands":[$complete],"message":"Done","outcome":"unchanged","requiresConfirmation":false}""",
            """{"commands":[],"message":"","outcome":"clarify","requiresConfirmation":false}""",
            propose(complete).replace(":true,", ": true,"),
            propose(""),
            propose(List(17) { complete }.joinToString(",")),
        )
        for (reply in refused) assertFalse(regex.matches(reply), reply)
    }

    @Test fun answersAndNavigationHaveTheirOwnShapes() = scenario {
        val folder = run(CreateList("Errands"))
        val stamps = run(CreateTask("Buy stamps", listId = folder))
        val regex = Regex(store.assistantModelGrammar(store.assistantModelMessages("open Errands", 192) { 1 }, "regex"))
        val f = short(folder)
        fun propose(commands: String) =
            """{"commands":[$commands],"message":"","outcome":"propose","requiresConfirmation":false}"""
        val go = """{"arguments":{"id":"$f","screen":"list"},"tool":"navigate"}"""
        val plan = """{"arguments":{"date":"2026-12-15","period":"day","screen":"plan"},"tool":"navigate"}"""
        val create = """{"arguments":{"listId":"$f","title":"Milk"},"tool":"createTask"}"""

        assertTrue(regex.matches("""{"commands":[],"message":"Buy stamps is due today.","outcome":"answer","requiresConfirmation":false}"""))
        assertTrue(regex.matches(propose(go)))
        assertTrue(regex.matches(propose(plan)))
        assertTrue(regex.matches(propose("$create,$go")))
        assertTrue(regex.matches(propose(List(16) { create }.joinToString(",") + ",$go")))
        val refused = listOf(
            """{"commands":[$go],"message":"","outcome":"answer","requiresConfirmation":false}""", // an answer changes nothing
            """{"commands":[],"message":"","outcome":"answer","requiresConfirmation":false}""",    // and always says something
            propose("$go,$create"),                                                               // navigate only last
            propose("$go,$go"),                                                                   // and once
            propose(go.replace("\"list\"", "\"lock\"")),                                         // a screen the app doesn't offer
            propose(plan.replace("\"day\"", "\"year\"")),
            propose(go.replace(f, "0123456789")),                                                  // an ID the prompt never showed
        )
        for (reply in refused) assertFalse(regex.matches(reply), reply)
        assertTrue(stamps.isNotEmpty())
    }

    @Test fun gbnfDefinesEveryRuleItUsesExactlyOnce() = scenario {
        run(CreateTask("Buy stamps"))
        val gbnf = store.assistantModelGrammar(store.assistantModelMessages("mark Buy stamps done", 192) { 1 }, "gbnf")
        val defined = gbnf.lines().filter { it.isNotBlank() }.map { it.substringBefore(" ::= ") }
        assertEquals(defined.size, defined.toSet().size)
        assertEquals("root", defined.first())
        // Rule references are the bare names outside quotes and character classes.
        val used = gbnf.lines().flatMap { line ->
            line.substringAfter(" ::= ").replace(Regex(""""(?:[^"\\]|\\.)*"|\[(?:[^\]\\]|\\.)*]"""), " ")
                .split(Regex("[^a-zA-Z0-9-]+")).filter { it.isNotEmpty() && it[0].isLetter() }
        }.toSet()
        assertEquals(emptySet(), used - defined.toSet())
        assertFailsWith<IllegalArgumentException> { store.assistantModelGrammar("[]", "lark") }
    }

    @OptIn(ExperimentalSerializationApi::class)
    @Test fun grammarToolsUseTheCommandCodecsNames() {
        val commands = Command.serializer().descriptor.getElementDescriptor(1)
        val codecFields = (0 until commands.elementsCount).associate { i ->
            val d = commands.getElementDescriptor(i)
            commands.getElementName(i) to (0 until d.elementsCount).map(d::getElementName).toSet()
        }
        for ((tool, fields) in AssistantGrammar.toolFields) {
            val known = assertNotNull(codecFields[tool], tool)
            assertEquals(emptySet(), fields - known, tool)
            assertFalse("confirmed" in fields || "isPrivate" in fields, tool)
        }
        assertEquals(emptySet(), AssistantGrammar.toolFields.keys intersect
            setOf("deleteNow", "deleteAll", "forgetAll", "forgetMemory", "importHealth"))
    }
}
