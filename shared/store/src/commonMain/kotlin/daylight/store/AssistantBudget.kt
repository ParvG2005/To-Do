package daylight.store

import kotlinx.serialization.json.*

/** First pass over the public retrieval result, before adding request-specific observations.
 * The character threshold controls candidate selection, not the model's token limit. */
internal object AssistantBudget {
    private const val SMALL_CONTEXT = 1150
    private val quotedTitle = Regex("[“\"]([^”\"]+)[”\"]")
    private val date = Regex("""\b\d{4}-\d{2}-\d{2}\b""")
    private val global = Regex("""\b(all|every|entire|everything|whole)\b""")
    private val broad = Regex("""\b(daily capacity|shared calendar|notify everyone|all dependencies)\b""")
    private val branchAction = Regex("complete|done|finish|check off|delete|trash|remove|reopen|uncheck")
    private val timeAction = Regex("alert|remind|notif|block|reserve|slot|session|ping|heads up")

    private fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.contentOrNull.orEmpty()
    private fun JsonObject.rows(key: String) = get(key)?.jsonArray?.map { it.jsonObject }.orEmpty()

    /** [alongside] are ids the request is about without naming them exactly; they are kept too. */
    fun compact(raw: String, alongside: Set<String> = emptySet()): String {
        if (raw.length <= SMALL_CONTEXT) return raw
        val root = Json.parseToJsonElement(raw).jsonObject
        val context = root["context"]?.jsonObject ?: return raw
        val request = root.text("request")
        val query = " ${words(request)} "
        fun replaceContext(value: JsonObject) = JsonObject(root + ("context" to value)).toString()
        if (global.containsMatchIn(query) && broad.containsMatchIn(query)) {
            // A page of candidates cannot answer a request about the entire library.
            return replaceContext(buildJsonObject {
                putJsonObject("scope") {
                    put("availability", "unavailable")
                    put("reason", "wholeLibrary")
                }
                if ("capacity" in query) putJsonObject("capacity") { put("availability", "unavailable") }
            })
        }

        val tasks = context.rows("tasks")
        val titles = tasks.associateWith { words(it.text("title")) }
        val exact = titles.values.filter { it.isNotBlank() && " $it " in query }.toSet()
        val unresolved = quotedTitle.findAll(request).map { words(it.groupValues[1]) }.toSet() - exact
        // A quoted fragment can have several valid completions. Keep every competing match.
        val matches = tasks.filter { task ->
            val name = titles.getValue(task)
            name in exact || unresolved.any { " $it " in " $name " || " $name " in " $it " }
        }
        if (matches.isEmpty() || unresolved.any { q -> matches.none { q in titles.getValue(it) } }) return raw
        val ids = matches.mapTo(mutableSetOf()) { it.text("id") }
        // "Everything in Groceries except Milk" names only the task to leave alone; the rest of the list is the target.
        ids += AssistantWholeList.ids(root)
        tasks.mapTo(mutableSetOf()) { it.text("id") }.filterTo(ids) { it in alongside }
        if (Regex("""\b(blockers?|prerequisites?|dependenc(?:y|ies)|depends on)\b""").containsMatchIn(query)) {
            val targets = ids.toSet()
            for (link in context.rows("dependencies")) {
                if (link.text("from") in targets || link.text("to") in targets) {
                    ids.add(link.text("from"))
                    ids.add(link.text("to"))
                }
            }
        }
        // Like the fitter, a kept open task keeps its prerequisites, so a blocked task never loses why it is
        // blocked. A finished task's prerequisites explain nothing.
        val open = tasks.filter { it["done"]?.jsonPrimitive?.booleanOrNull != true }.mapTo(hashSetOf()) { it.text("id") }
        do {
            val size = ids.size
            for (link in context.rows("dependencies")) if (link.text("to") in ids && link.text("to") in open) ids.add(link.text("from"))
        } while (ids.size > size)
        if (branchAction.containsMatchIn(query)) {
            // Descendants can be in any order in the ranked retrieval result.
            do {
                val size = ids.size
                for (task in tasks) if (task.text("parentId") in ids) ids.add(task.text("id"))
            } while (ids.size > size)
        }
        val branch = tasks.filter { it.text("id") in ids }
        val listIds = branch.map { it.text("listId") }.toSet()
        val dates = date.findAll(request).map { it.value }.toSet()
        fun mentioned(row: JsonObject) = " ${words(row.text("name"))} " in query
        return replaceContext(buildJsonObject {
            fun emit(key: String, rows: List<JsonObject>) {
                if (rows.isNotEmpty()) put(key, JsonArray(rows))
            }
            put("tasks", JsonArray(branch.map {
                if (it.text("parentId") in ids) it else JsonObject(it - "parentId")
            }))
            emit("lists", context.rows("lists").filter { it.text("id") in listIds || mentioned(it) })
            emit("dependencies", context.rows("dependencies").filter { it.text("from") in ids && it.text("to") in ids })
            emit("occurrences", context.rows("occurrences").filter {
                it.text("taskId") in ids && (dates.isEmpty() || it["start"]?.jsonObject?.text("date") in dates)
            })
            if (timeAction.containsMatchIn(query)) {
                for (key in listOf("alerts", "blocks")) {
                    emit(key, context.rows(key).filter { it.text("taskId") in ids })
                }
            }
            for (key in listOf("memory", "templates", "ranges")) {
                emit(key, context.rows(key).filter(::mentioned))
            }
            val trackers = context.rows("trackers").filter { mentioned(it) || it.text("id") in alongside }
            emit("trackers", trackers)
            if (trackers.isNotEmpty()) {
                val trackerIds = trackers.map { it.text("id") }.toSet()
                for (key in listOf("entries", "excuses")) {
                    emit(key, context.rows(key).filter { it.text("trackerId") in trackerIds })
                }
            }
            context["history"]?.let { put("history", it) }
        })
    }
}
