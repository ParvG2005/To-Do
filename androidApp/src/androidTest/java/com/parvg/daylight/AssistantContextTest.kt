package com.parvg.daylight

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import daylight.core.*
import daylight.store.openTestStore
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AssistantContextTest {
    private val store = openTestStore(
        InstrumentationRegistry.getInstrumentation().targetContext,
        Environment(now = { Instant.parse("2027-01-04T06:00:00Z") }, zone = { TimeZone.UTC })
    )

    private fun create(command: Command): String {
        val response = codec.parseToJsonElement(store.execute(codec.encodeToString(command))).jsonObject
        assertTrue(response.toString(), response.getValue("ok").jsonPrimitive.boolean)
        return requireNotNull(response.getValue("id").jsonPrimitive.contentOrNull)
    }

    @Test fun compactPromptRetainsTheRequestedOccurrenceAndItsRule() {
        val id = create(CreateTask("Inspect irrigation valves", repeatRule = RepeatRule(
            "weekly", "2027-01-04", interval = 2, times = listOf("08:30", "16:00")
        )))
        repeat(12) { create(CreateTask("Inspect irrigation equipment in section $it")) }
        val request = "Skip “Inspect irrigation valves” on 2027-01-18 at 08:30."
        val before = store.snapshot()
        val input = codec.parseToJsonElement(store.assistantContext(request)).jsonObject
        val recurrence = input.getValue("observations").jsonObject.getValue("recurrence").jsonArray
            .single { it.jsonObject.getValue("taskId").jsonPrimitive.content == id }.jsonObject
        val rule = recurrence.getValue("rule").jsonObject
        assertEquals("2027-01-04", rule.getValue("startDate").jsonPrimitive.content)
        assertEquals(2, rule.getValue("interval").jsonPrimitive.int)
        assertEquals(listOf("08:30", "16:00"), rule.getValue("times").jsonArray.map { it.jsonPrimitive.content })
        val context = input.getValue("context").jsonObject
        assertEquals(id, context.getValue("tasks").jsonArray.single().jsonObject.getValue("id").jsonPrimitive.content)
        val occurrence = "$id@2027-01-18T08:30"
        assertTrue(context.getValue("occurrences").jsonArray.any {
            it.jsonObject.getValue("id").jsonPrimitive.content == occurrence
        })
        val answer = """{"outcome":"propose","commands":[{"tool":"editOccurrence","arguments":{"id":"$id","occurrenceId":"$occurrence","status":"skipped"}}],"requiresConfirmation":false,"message":""}"""
        // Today's occurrence was retrieved by the store but omitted from the dated prompt.
        val offScope = answer.replace(occurrence, "$id@2027-01-04T08:30")
        val rejected = codec.parseToJsonElement(store.assistantModelPreview(request, offScope, 5)).jsonObject
        assertTrue(rejected.getValue("cards").jsonArray.isEmpty())
        val preview = store.assistantModelPreview(request, answer, 5)
        assertEquals("propose", codec.parseToJsonElement(preview).jsonObject.getValue("outcome").jsonPrimitive.content)
        assertEquals(before, store.snapshot())
        assertTrue(codec.parseToJsonElement(store.assistantApply(preview)).jsonObject.getValue("ok").jsonPrimitive.boolean)
        val updated = codec.parseToJsonElement(store.assistantContext(request)).jsonObject
        val skipped = updated.getValue("context").jsonObject.getValue("occurrences").jsonArray
            .single { it.jsonObject.getValue("id").jsonPrimitive.content == occurrence }
        assertEquals("skipped", skipped.jsonObject.getValue("status").jsonPrimitive.content)
    }

    @Test fun modelBudgetReservesTheResponseAndNeverSendsAnUnlockedSecretToTheCounter() {
        store.setUnlocked(true)
        val list = create(CreateList("Personal draft", isPrivate = true))
        val secret = create(CreateTask("Collect ferry passes", listId = list))
        val target = create(CreateTask("Collect parcels"))
        val request = "Complete Collect parcels"
        val measured = mutableListOf<String>()
        val prompt = store.assistantModelMessages(request, 256) { measured.add(it); 768 }
        assertTrue(prompt in measured)
        assertTrue(measured.none { it.contains(secret) || it.contains(list) || it.contains("ferry passes") })
        val messages = codec.parseToJsonElement(prompt).jsonArray
        assertEquals(listOf("system", "user"), messages.map { it.jsonObject.getValue("role").jsonPrimitive.content })
        val user = codec.parseToJsonElement(messages.last().jsonObject.getValue("content").jsonPrimitive.content)
        assertEquals(codec.parseToJsonElement(store.assistantContext(request)), user)
        assertTrue(user.toString().contains(target))
        assertEquals("[]", store.assistantModelMessages(request, 256) { 769 })
        assertEquals("[]", store.assistantModelMessages("Complete Collect ferry passes", 256) {
            throw AssertionError("Protected requests must be rejected before token counting")
        })
    }
}
