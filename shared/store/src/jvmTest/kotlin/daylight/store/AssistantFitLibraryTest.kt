package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.Instant
import kotlinx.serialization.json.*
import kotlin.math.ceil
import kotlin.test.*

/** History, blocker, review, workload and tracker questions on a large library fit both model profiles, and
 * every id a prompt mentions belongs to a task the prompt also shows. */
class AssistantFitLibraryTest {
    /** Measured with the Qwen3 tokenizer on rich libraries: the rules (system) at most 0.180 tokens per character,
     * the JSON input at most 0.513, and 17 tokens of chat template. Rounding each up keeps a margin, so a prompt
     * that fits here fits the real tokenizer. */
    private fun tokens(messages: String) = 17 + Json.parseToJsonElement(messages).jsonArray.sumOf { m ->
        val content = m.jsonObject.getValue("content").jsonPrimitive.content
        ceil(content.length * if (m.jsonObject.getValue("role").jsonPrimitive.content == "system") 0.20 else 0.55).toInt()
    }

    private val verbs = listOf("Pay", "Fix", "Book", "Call", "Send", "Clean", "Draft", "Return")
    private val things = listOf("rent", "bike", "laptop", "landlord", "visa", "passport", "fridge", "invoice", "mess fee",
        "lab report", "assignment", "pitch deck", "bank form", "gas cylinder", "router", "kurta", "shoes", "helmet",
        "notes", "scooter", "tickets", "gift", "charger", "insurance", "library book")

    private fun scenario(test: Rig.(List<String>) -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).apply { test(library()) }
        } finally { driver.close() }
    }

    /** 200 one-off tasks made over six weeks: about half moved one to four times, a third finished, notes on
     * every fifth, prerequisite chains, timed blocks today, two daily series and a tracker with daily logs. */
    private fun Rig.library(): List<String> {
        val start = Instant.parse("2026-11-01T04:30:00Z").toEpochMilliseconds()
        val day = 86_400_000L
        fun at(d: Int, hour: Int = 0) = Instant.fromEpochMilliseconds(start + d * day + hour * 3_600_000L)
        now = at(0)
        val lists = (1..6).map { run(CreateList("Area $it")) }
        val titles = things.flatMap { t -> verbs.map { "$it $t" } }
        val ids = titles.mapIndexed { i, title ->
            now = at(i % 40)
            run(CreateTask(title, listId = lists[i % lists.size], notes = if (i % 5 == 0) "Waiting on the office for $title" else "",
                deadline = Deadline("2026-12-%02d".format(1 + i % 28))))
        }
        ids.forEachIndexed { i, id ->
            repeat(if (i % 2 == 0) 1 + i % 4 else 0) { k ->
                now = at(i % 40 + k + 1, 3)
                run(ScheduleTasks(listOf(id), Deadline("2026-12-%02d".format(1 + (i + 3 * (k + 1)) % 28))))
            }
        }
        for (i in ids.indices step 3) { now = at(30 + i % 14, 6); run(CompleteTasks(listOf(ids[i]), true)) }
        // Chains of three: a -> b -> c, the later ones still open.
        for (i in 1 until 120 step 6) { run(AddDependency(ids[i], ids[i + 1])); run(AddDependency(ids[i + 1], ids[i + 4])) }
        now = Instant.parse("2026-12-15T04:30:00Z")
        for (h in listOf(11, 13, 14, 17)) run(CreateTask("Shift block $h", block = WorkBlock(date = "2026-12-15", time = "$h:00", durationMin = 90)))
        run(CreateTask("Gym", repeatRule = RepeatRule("daily", "2026-11-20")))
        run(CreateTask("Morning walk", repeatRule = RepeatRule("daily", "2026-11-25")))
        val sleep = run(SaveTracker(Tracker(name = "Sleep", fields = listOf(TrackField("done", "Done", "yesNo")), goal = TrackGoal("day", 1.0))))
        for (d in 0 until 44 step 1) if (d % 7 != 3) { now = at(d, 1); run(LogEntry(sleep, listOf(TrackValue("done", "true")))) }
        now = Instant.parse("2026-12-15T04:30:00Z")
        return titles
    }

    private fun userInput(messages: String): JsonObject {
        val user = Json.parseToJsonElement(messages).jsonArray.last().jsonObject.getValue("content").jsonPrimitive.content
        return Json.parseToJsonElement(user.substring(user.indexOf('{'))).jsonObject
    }

    /** Every id an observation or row refers to is a task the prompt shows. */
    private fun assertConnected(input: JsonObject, request: String) {
        val context = input.getValue("context").jsonObject
        val shown = context["tasks"]?.jsonArray.orEmpty().map { it.jsonObject.getValue("id").jsonPrimitive.content }.toSet()
        fun check(id: String, where: String) = assertTrue(id in shown, "$where names $id, which the prompt does not show: $request")
        context["dependencies"]?.jsonArray.orEmpty().forEach { link ->
            check(link.jsonObject.getValue("from").jsonPrimitive.content, "a dependency")
            check(link.jsonObject.getValue("to").jsonPrimitive.content, "a dependency")
        }
        for (key in listOf("alerts", "blocks", "occurrences")) context[key]?.jsonArray.orEmpty().forEach {
            check(it.jsonObject.getValue("taskId").jsonPrimitive.content, key)
        }
        val observations = input["observations"]?.jsonObject ?: return
        observations["review"]?.jsonObject?.values?.forEach { period ->
            period.jsonObject.filterKeys { it.endsWith("Ids") }.values.forEach { list -> list.jsonArray.forEach { check(it.jsonPrimitive.content, "review") } }
        }
        observations["workload"]?.jsonObject?.get("today")?.jsonArray.orEmpty().forEach { check(it.jsonObject.getValue("taskId").jsonPrimitive.content, "workload") }
        for (key in listOf("occurrenceHistory", "recurrence")) observations[key]?.jsonArray.orEmpty().forEach {
            check(it.jsonObject.getValue("taskId").jsonPrimitive.content, key)
        }
    }

    @Test fun heavyQuestionsFitBothProfilesWithConnectedIds() = scenario { titles ->
        val blocked = titles[1 + 4] // The end of the first chain.
        val moved = titles[6]
        val requests = listOf(
            "why is ${blocked.lowercase()} stuck, what am i waiting for?",
            "maine ${moved.lowercase()} kitni baar postpone kiya aur kyu",
            "did I finish ${titles[0].lowercase()} on time?",
            "how did last week go, which tasks did i finish late, and was it better than the week before?",
            "what did i keep pushing this month and what's still open?",
            "how packed is today vs my capacity, when am i free?",
            "how many gym sessions did i miss last week?",
            "is my sleep streak better than before november, how often do i miss it?",
            "give me an honest review of the last few months, what keeps slipping and what's overdue",
        )
        for (model in AssistantModel.entries) {
            store.assistantModel = model
            // A follow-up after a batch carries the last exchange and must fit too.
            store.assistantForget()
            val job = "add packing tasks: passport, charger, tickets, adapter, shoes, sunscreen, hat, meds, towel, lock"
            val batch = """{"commands":[""" + listOf("passport", "charger", "tickets", "adapter", "shoes", "sunscreen")
                .joinToString(",") { """{"arguments":{"title":"Pack $it"},"tool":"createTask"}""" } +
                """],"message":"That's the first 6. Want me to add the rest?","outcome":"propose","requiresConfirmation":false}"""
            assertEquals("true", Json.parseToJsonElement(store.assistantApply(store.assistantModelPreview(job, batch, 5)))
                .jsonObject.getValue("ok").jsonPrimitive.content, "$model")
            val followUp = store.assistantModelMessages("yes add the rest", model.responseTokens, ::tokens)
            assertNotEquals("[]", followUp, "$model: the follow-up does not fit")
            assertEquals("applied", userInput(followUp).getValue("conversation").jsonArray.last().jsonObject
                .getValue("status").jsonPrimitive.content, "$model")
            assertConnected(userInput(followUp), "$model: follow-up")
            store.assistantForget()
            for (request in requests) {
                val messages = store.assistantModelMessages(request, model.responseTokens, ::tokens)
                assertNotEquals("[]", messages, "$model: $request does not fit")
                assertTrue(tokens(messages) <= model.window - model.responseTokens, "$model: $request")
                val input = userInput(messages)
                assertConnected(input, "$model: $request")
                if (request.startsWith("why is")) {
                    // The blocked task keeps the prerequisite it waits on, whatever else is trimmed.
                    val shownTitles = input.getValue("context").jsonObject.getValue("tasks").jsonArray
                        .map { it.jsonObject.getValue("title").jsonPrimitive.content }
                    assertTrue(blocked in shownTitles && titles[1 + 1] in shownTitles, "$model: $shownTitles")
                }
            }
        }
    }
}
