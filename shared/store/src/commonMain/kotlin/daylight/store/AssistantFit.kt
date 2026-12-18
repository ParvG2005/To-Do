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
    const val MAX_LEVEL = 3
    private val keepTasks = intArrayOf(Int.MAX_VALUE, 6, 3, 0)
    private val keepEntries = intArrayOf(Int.MAX_VALUE, 3, 1, 1)
    private val keepMemory = intArrayOf(Int.MAX_VALUE, 3, 0, 0)

    private fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.contentOrNull.orEmpty()

    fun fit(input: String, request: String, level: Int): String {
        if (level <= 0 || input == "{}") return input
        val root = codec.parseToJsonElement(input).jsonObject
        val context = root["context"]?.jsonObject ?: return input
        if ("scope" in context) return input
        fun rows(key: String) = context[key]?.jsonArray?.map { it.jsonObject }.orEmpty()
        val n = level.coerceAtMost(MAX_LEVEL)

        // Arrays keep retrieval rank order: exact titles first, then weaker matches.
        val tasks = rows("tasks")
        val strong = tasks.filter { named(request, it.text("title")) }.mapTo(mutableSetOf()) { it.text("id") }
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

        val trimmed = buildJsonObject {
            for ((key, value) in context) {
                val array = value as? JsonArray
                val out: JsonElement = when (key) {
                    "tasks" -> JsonArray(kept)
                    "alerts", "blocks", "occurrences" -> JsonArray(rows(key).filter { it.text("taskId") in ids })
                    "dependencies" -> JsonArray(rows(key).filter { it.text("from") in ids && it.text("to") in ids })
                    "entries" -> JsonArray(rows(key).take(keepEntries[n]))
                    "memory" -> JsonArray(rows(key).filterIndexed { i, m -> i < keepMemory[n] || named(request, m.text("name")) })
                    "lists" -> if (n < MAX_LEVEL) value else
                        JsonArray(rows(key).filter { it.text("id") in listIds || named(request, it.text("name")) })
                    else -> array ?: value
                }
                put(key, out)
            }
        }
        val observations = root["observations"]?.jsonObject
        return buildJsonObject {
            root.forEach { (key, value) -> put(key, value) }
            put("context", trimmed)
            if (observations != null) put("observations", buildJsonObject {
                for ((key, value) in observations) {
                    if (key == "recurrence") put(key, JsonArray(value.jsonArray.filter {
                        it.jsonObject.text("taskId") in ids
                    })) else if (key == "trackerHistory" && n >= 2) put(key, JsonArray(value.jsonArray.map {
                        JsonObject(it.jsonObject - "days") // Keep the counts; the day lists go first.
                    })) else put(key, value)
                }
            })
        }.toString()
    }
}
