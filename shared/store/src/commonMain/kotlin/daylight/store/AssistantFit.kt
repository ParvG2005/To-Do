package daylight.store

import daylight.core.*
import kotlinx.serialization.json.*

/** Shrinks a projected prompt input that exceeds the model's input allowance. Level 0 returns the
 * input unchanged, so every prompt that already fits stays byte-identical. Higher levels drop the
 * weakest retrieval candidates first: tasks that only share a word with the request, then old
 * tracker entries, then suggestions and lists the request does not name. Exactly named tasks,
 * their parent and children, and every row they rely on are always kept. A kept task also keeps its
 * prerequisites, so a blocked task never loses the reason it is blocked. */
internal object AssistantFit {
    const val MAX_LEVEL = 4
    /** The last level that keeps every kind of detail. Level 4 is for prompts that would otherwise not be sent. */
    private const val LEAN = 3
    private val keepTasks = intArrayOf(Int.MAX_VALUE, 6, 3, 0)
    private val keepEntries = intArrayOf(Int.MAX_VALUE, 3, 1, 1)
    private val keepMemory = intArrayOf(Int.MAX_VALUE, 3, 0, 0)

    private fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.contentOrNull.orEmpty()

    /** Stated defaults go first (a neutral priority, no repeat rule, an empty note), then the move list and
     * creation time; the counts, first goal and completion stay to the last level. */
    private fun slim(task: JsonObject, n: Int): JsonObject = JsonObject(task.filter { (key, value) ->
        when (key) {
            "priority" -> value.jsonPrimitive.content != "none"
            "repeatRule" -> value !is JsonNull
            "notes" -> value.jsonPrimitive.content.isNotEmpty()
            "deadlineMoves", "createdAt", "daysSinceOriginalDue" -> n < 2
            else -> true
        }
    })

    private fun shorter(due: JsonObject): JsonObject {
        val sizes = due.mapValues { (_, group) -> ((group as? JsonObject)?.get("tasks") as? JsonArray)?.size ?: 0 }
        val both = sizes.values.filter { it > 0 }
        if (both.size < 2) return due
        // A short list leaves its room to the other one.
        val each = maxOf(DUE_SHOWN / 2, DUE_SHOWN - both.min())
        return JsonObject(due.mapValues { (key, group) ->
            if (sizes.getValue(key) <= each) group
            else JsonObject(group.jsonObject + ("tasks" to JsonArray(group.jsonObject.getValue("tasks").jsonArray.take(each))))
        })
    }

    private val orders = Regex("""\b(move|top|bottom|reorder|order|rank|position|above|below|before|after|up|down|upar|neeche)\b""")
    private val editsEntries = Regex("""\b(delete|remove|edit|change|fix|undo|restore|entry|entries|instead|excuse\w*|hata\w*)\b""")

    /** The fewest words that still say everything the request can act on: what is absent is left out instead of stated,
     * and settings, ranks, reminders and past entries stay only when the request is about them. */
    private fun bare(root: JsonObject, request: String): String {
        val query = words(request)
        val history = root["observations"]?.jsonObject?.keys?.any { it.startsWith("tracker") } == true
        fun drop(row: JsonObject, vararg keys: String) = JsonObject(row.filter { (k, v) -> k !in keys && v !is JsonNull })
        val own = root.getValue("context").jsonObject["tasks"]?.jsonArray.orEmpty().map { it.jsonObject }
            .filter { named(request, it.text("title")) }.map { it.text("id") }
        val context = root.getValue("context").jsonObject.mapValues { (key, value) ->
            val rows = (value as? JsonArray)?.map { it.jsonObject } ?: return@mapValues value
            JsonArray(when (key) {
                "tasks", "lists" -> if (orders.containsMatchIn(query)) rows.map { drop(it) } else rows.map { drop(it, "rank", "siblingCount") }
                "trackers" -> if (history) rows else rows.map { drop(it, "archived", "checkIn", "color", "goal") }
                "entries", "excuses" -> if (history || editsEntries.containsMatchIn(query)) rows else emptyList()
                "alerts" -> if (AssistantWholeList.aboutAlerts(listOf(request))) rows else rows.filter { it.text("taskId") in own }
                "blocks" -> if (AssistantWholeList.aboutBlocks(listOf(request))) rows else rows.filter { it.text("taskId") in own }
                "ranges", "templates" -> rows.filter { named(request, it.text("name")) }
                else -> rows
            })
        }.filter { (key, value) -> key == "tasks" || key == "trackers" || value !is JsonArray || value.isNotEmpty() }
        val observations = root["observations"]?.jsonObject?.filter { (key, value) ->
            (key != "alertDefaults" || AssistantWholeList.aboutAlerts(listOf(request))) && (value !is JsonArray || value.isNotEmpty())
        }
        return JsonObject(root + ("context" to JsonObject(context)) - "observations" +
            (if (observations.isNullOrEmpty()) emptyMap() else mapOf("observations" to JsonObject(observations)))).toString()
    }

    fun fit(input: String, request: String, level: Int): String {
        if (level <= 0 || input == "{}") return input
        val root = codec.parseToJsonElement(input).jsonObject
        val context = root["context"]?.jsonObject ?: return input
        if ("scope" in context) return input
        fun rows(key: String) = context[key]?.jsonArray?.map { it.jsonObject }.orEmpty()
        if (level > LEAN) return bare(codec.parseToJsonElement(fit(input, request, LEAN)).jsonObject, request)
        val n = level

        // Arrays keep retrieval rank order: exact titles first, then weaker matches.
        val tasks = rows("tasks")
        // A follow-up refers to what the last exchange changed, so those titles count as named too.
        val conversation = root["conversation"]?.jsonArray?.map { it.jsonObject }.orEmpty()
        // An open question named its tasks in the request or in the question itself.
        val open = conversation.takeLastWhile { it.text("outcome") == "clarify" }
        val followed = (conversation.lastOrNull()?.get("changes")?.jsonArray.orEmpty().map { it.jsonPrimitive.content } +
            open.flatMap { listOf(it.text("request"), it.text("message")) } +
            // "Tick the first two" picks from the tasks the last answer named.
            conversation.takeLast(1).filter { it.text("outcome") == "answer" }.map { it.text("message") }).joinToString(" . ")
        val strong = tasks.filter { named(request, it.text("title")) || named(followed, it.text("title")) }
            .mapTo(mutableSetOf()) { it.text("id") }
        // Every task of a list the request covers whole stays: too many to fit means no prompt, not a partial list.
        // "Move everything in Groceries to Friday" needs the tasks, not each one's reminders and blocks, so from level 2
        // those stay only for tasks named on their own, or when the request is about them.
        val details = AssistantWholeList.ids(root).let { whole ->
            val asked = open.map { it.text("request") } + request
            val single = strong.toSet()
            strong += whole
            mapOf("alerts" to AssistantWholeList.aboutAlerts(asked), "blocks" to AssistantWholeList.aboutBlocks(asked))
                .mapValues { (_, about) -> if (about) single + whole else single }
        }
        strong += tasks.filter { it.text("id") in strong }.map { it.text("parentId") }.filter { it.isNotEmpty() }
        strong += tasks.filter { it.text("parentId") in strong }.map { it.text("id") }
        val keep = tasks.filterIndexed { i, t -> t.text("id") in strong || i < keepTasks[n] }.mapTo(mutableSetOf()) { it.text("id") }
        val links = rows("dependencies")
        do {
            val before = keep.size
            links.filter { it.text("to") in keep }.forEach { keep += it.text("from") }
        } while (keep.size != before)
        val kept = tasks.filter { it.text("id") in keep }
        val ids = kept.mapTo(mutableSetOf()) { it.text("id") }
        val listIds = kept.mapTo(mutableSetOf()) { it.text("listId") }

        val history = root["observations"]?.jsonObject?.get("trackerHistory")
        val trimmed = buildJsonObject {
            for ((key, value) in context) {
                val array = value as? JsonArray
                val out: JsonElement = when (key) {
                    "tasks" -> JsonArray(kept.map { slim(it, n) })
                    // From level 2 a parent, step or blocker shown only for reference keeps no reminders or blocks, and a
                    // series its first two occurrences: a named date or the one due comes first.
                    "alerts", "blocks" -> JsonArray(rows(key).filter { it.text("taskId") in if (n >= 2) details.getValue(key) else ids })
                    "occurrences" -> JsonArray(rows(key).filter { it.text("taskId") in ids }.groupBy { it.text("taskId") }
                        .flatMap { (_, group) -> if (n >= 2) group.take(2) else group })
                    "dependencies" -> JsonArray(rows(key).filter { it.text("from") in ids && it.text("to") in ids })
                    "entries" -> JsonArray(rows(key).take(keepEntries[n]))
                    "memory" -> JsonArray(rows(key).filterIndexed { i, m -> i < keepMemory[n] || named(request, m.text("name")) })
                    "lists" -> if (n < LEAN) value else
                        JsonArray(rows(key).filter { it.text("id") in listIds || named(request, it.text("name")) })
                    // At the last level a history question keeps each tracker's name and goal; its fields and
                    // options matter only for logging, and the counts are in trackerHistory.
                    "trackers" -> if (n < LEAN || history == null) value else JsonArray(rows(key).map { t ->
                        JsonObject(t.filterKeys { it in setOf("id", "name", "goal", "archived", "deleted") })
                    })
                    else -> array ?: value
                }
                put(key, out)
            }
        }
        val observations = root["observations"]?.jsonObject
        return buildJsonObject {
            root.forEach { (key, value) -> put(key, value) }
            // Level 2 keeps only the last exchange, or every question still open; the last level keeps their words
            // and outcome, not the details.
            if (conversation.isNotEmpty() && n >= 2) put("conversation", JsonArray(open.ifEmpty { conversation.takeLast(1) }.map { turn ->
                if (n >= LEAN) JsonObject(turn - "message" - "changes") else turn
            }))
            put("context", trimmed)
            if (observations != null) put("observations", buildJsonObject {
                for ((key, value) in observations) {
                    if (key == "recurrence") put(key, JsonArray(value.jsonArray.filter {
                        it.jsonObject.text("taskId") in ids
                    })) else if (key == "trackerHistory" && n >= 2) put(key, JsonArray(value.jsonArray.map {
                        JsonObject(it.jsonObject - "days" - "months") // Keep the counts; the day and month lists go first.
                    })) else if (key == "workload" && n >= 2) put(key, value.jsonObject.let { w ->
                        // Today and the next two days answer "how packed"; the named items go first.
                        JsonObject(w - "today" - "timeline" + ("days" to JsonArray(w.getValue("days").jsonArray.take(if (n >= LEAN) 1 else 3))))
                    }) else if (key == "review") put(key, JsonObject(value.jsonObject.mapValues { (_, period) ->
                        // Counts stay; an id list names only tasks still shown, and goes at level 2.
                        JsonObject(period.jsonObject.filterKeys { n < 2 || !it.endsWith("Ids") }.mapValues { (k, v) ->
                            if (!k.endsWith("Ids")) v else JsonArray(v.jsonArray.filter { it.jsonPrimitive.content in ids })
                        }.filterValues { it !is JsonArray || it.isNotEmpty() })
                    }))
                    else if (key == "workload") put(key, JsonObject(value.jsonObject.mapValues { (k, v) ->
                        if (k != "today") v else JsonArray(v.jsonArray.filter { it.jsonObject.text("taskId") in ids })
                    })) else if (key == "occurrenceHistory") put(key, JsonArray(value.jsonArray.filter {
                        it.jsonObject.text("taskId") in ids // Like recurrence, it follows the tasks kept.
                    }.map { if (n >= 2) JsonObject(it.jsonObject - "occurrences") else it }))
                    // What is due and what is overdue share the room of one list; both counts stay complete.
                    else if (key == "due" && n >= LEAN) put(key, shorter(value.jsonObject))
                    // A period review answers the week question too, so at the last level the weekly summary goes.
                    else if (key == "week" && n >= LEAN && "review" in observations) Unit
                    else if (key == "week" && n >= 2)
                        put(key, JsonObject(value.jsonObject - "months" - (if (n >= LEAN) "lastWeek" else "")))
                    else put(key, value)
                }
            })
        }.toString()
    }
}
