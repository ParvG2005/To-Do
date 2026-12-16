package daylight.store

import kotlinx.serialization.json.*
import kotlin.test.*

class AssistantBudgetTest {
    private fun large(request: String, details: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("request", request)
        put("clock", "2028-06-01T07:00:00")
        put("timeZone", "Europe/Oslo")
        putJsonObject("observations") { putJsonObject("alertDefaults") { put("timedMin", 15) } }
        putJsonObject("context") {
            putJsonArray("tasks") {
                fun task(id: String, title: String, parent: String? = null) = addJsonObject {
                    put("id", id)
                    put("title", title)
                    put("listId", "studio")
                    if (parent != null) put("parentId", parent)
                }
                task("leaf", "Prepare mount", "frame")
                task("frame", "Cut mat", "art")
                task("art", "Frame sketch")
                task("art2", "Frame sketch")
                task("kit", "Pack pencils")
                task("case", "Pack paints")
                repeat(6) { task("other$it", "Check inventory " + "x".repeat(120)) }
            }
            details()
        }
    }.toString()

    private fun compact(raw: String) = Json.parseToJsonElement(AssistantBudget.compact(raw)).jsonObject
    private fun JsonObject.ids(key: String) =
        getValue(key).jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }

    @Test fun smallContextsAndGuardResponsesRemainUnchanged() {
        val small = """{ "request":"Check all dependencies", "context":{"tasks":[]} }""".padEnd(1150)
        assertEquals(small, AssistantBudget.compact(small))
        assertEquals("{}", AssistantBudget.compact("{}"))
    }

    @Test fun keepsBothExactTitlesAndEveryCompetingQuotedFragment() {
        val raw = large("Tag “FRAME SKETCH” and \"Pack\" as pending")
        val result = compact(raw)
        assertEquals(listOf("art", "art2", "kit", "case"), result.getValue("context").jsonObject.ids("tasks"))
        assertEquals(Json.parseToJsonElement(raw).jsonObject["observations"], result["observations"])
        assertTrue(result.toString().length < raw.length)
    }

    @Test fun keepsOriginalContextIfAnyQuotedTargetIsUnknown() {
        val raw = large("File “Cut mat” and “missing document”")
        assertEquals(raw, AssistantBudget.compact(raw))
        val vague = large("Which one did I forget?")
        assertEquals(vague, AssistantBudget.compact(vague))
    }

    @Test fun includesNestedBranchAndOnlyInternalEdges() {
        val raw = large("Complete Frame sketch") {
            putJsonArray("dependencies") {
                addJsonObject { put("from", "art"); put("to", "leaf") }
                addJsonObject { put("from", "kit"); put("to", "leaf") }
            }
        }
        val ctx = compact(raw).getValue("context").jsonObject
        assertEquals(listOf("leaf", "frame", "art", "art2"), ctx.ids("tasks"))
        assertEquals("art", ctx.getValue("dependencies").jsonArray.single().jsonObject["from"]?.jsonPrimitive?.content)
        assertEquals("frame", ctx.getValue("tasks").jsonArray.first().jsonObject["parentId"]?.jsonPrimitive?.content)
        val child = compact(large("Schedule Cut mat")).getValue("context").jsonObject
        assertFalse("parentId" in child.getValue("tasks").jsonArray.single().jsonObject)
    }

    @Test fun preservesRelatedPublicRecordsAndOnlyRequestedOccurrenceDates() {
        val raw = large("Move Cut mat to Archive, block 2028-06-09, then log Mileage") {
            putJsonArray("lists") {
                addJsonObject { put("id", "studio"); put("name", "Studio") }
                addJsonObject { put("id", "archive"); put("name", "Archive") }
                addJsonObject { put("id", "other"); put("name", "Other") }
            }
            putJsonArray("trackers") {
                addJsonObject { put("id", "m"); put("name", "Mileage") }
                addJsonObject { put("id", "b"); put("name", "Books") }
            }
            for (key in listOf("entries", "excuses")) putJsonArray(key) {
                addJsonObject { put("id", "keep"); put("trackerId", "m") }
                addJsonObject { put("id", "omit"); put("trackerId", "b") }
            }
            for (key in listOf("alerts", "blocks")) putJsonArray(key) {
                addJsonObject { put("id", "keep"); put("taskId", "frame") }
                addJsonObject { put("id", "omit"); put("taskId", "art") }
            }
            putJsonArray("occurrences") {
                for (date in listOf("2028-06-09", "2028-06-10")) addJsonObject {
                    put("id", date)
                    put("taskId", "frame")
                    putJsonObject("start") { put("date", date) }
                }
            }
            putJsonObject("history") { put("canUndo", true); put("canRedo", false) }
        }
        val ctx = compact(raw).getValue("context").jsonObject
        assertEquals(listOf("studio", "archive"), ctx.ids("lists"))
        assertEquals(listOf("m"), ctx.ids("trackers"))
        for (key in listOf("entries", "excuses", "alerts", "blocks")) assertEquals(listOf("keep"), ctx.ids(key))
        assertEquals(listOf("2028-06-09"), ctx.ids("occurrences"))
        assertEquals(JsonPrimitive(true), ctx.getValue("history").jsonObject["canUndo"])
    }

    @Test fun doesNotRepresentPartialRetrievalAsTheWholeLibrary() {
        val ctx = compact(large("Estimate daily capacity across all tasks")).getValue("context").jsonObject
        assertEquals(setOf("scope", "capacity"), ctx.keys)
        assertEquals(JsonPrimitive("wholeLibrary"), ctx.getValue("scope").jsonObject["reason"])
        assertEquals(JsonPrimitive("unavailable"), ctx.getValue("capacity").jsonObject["availability"])
    }
}
