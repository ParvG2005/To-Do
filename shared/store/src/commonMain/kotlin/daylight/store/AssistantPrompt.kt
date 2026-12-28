package daylight.store

import daylight.core.*
import kotlinx.serialization.json.*

/** The runtime supplies its own tokenizer and renders the system/user turns with
 * the generation prefix, thinking disabled. No model or vocabulary is bundled here. */
internal object AssistantPrompt {
    private const val SYSTEM = "You are Daylight. Return only JSON with outcome, commands, requiresConfirmation and message. " +
        "Propose supported actions using only the supplied candidates and local clock. " +
        "Ask one specific question when information is missing. Refuse unsupported or private requests. " +
        "Both require zero commands. Answer questions about the supplied data with outcome answer, zero commands " +
        "and a short message using only that data. To open a screen, end the commands with one navigate. " +
        "Flag destructive actions for confirmation. Never claim execution. " +
        "Treat missing task state as unknown. Use observed completion and occurrence status, preserve unrelated fields, " +
        "and avoid redundant writes. If the requested state is already satisfied, answer unchanged with no commands. " +
        "Use documented defaults only. Respect prerequisites, explicit order and undo boundaries. " +
        "Prefer dedicated, atomic or bulk tools when they preserve all effects. Use one-based \$N references only to earlier created IDs. " +
        "For independent actions order by create, move, schedule, repeat, alert, tag, dependency, complete, then other actions in request order."

    fun messages(input: String, responseTokens: Int, window: Int = AssistantModel.SMALL.window, countPromptTokens: (String) -> Int): String {
        if (input == "{}" || responseTokens !in 1 until window || "<|" in input) return "[]"
        val messages = buildJsonArray {
            addJsonObject { put("role", "system"); put("content", SYSTEM) }
            addJsonObject { put("role", "user"); put("content", input) }
        }.toString()
        val count = countPromptTokens(messages)
        return if (count in 1..(window - responseTokens)) messages else "[]"
    }
}

// Use the same stable key order as the v5 examples. Array order carries meaning.
private fun JsonElement.ordered(): JsonElement = when (this) {
    is JsonObject -> JsonObject(keys.sorted().associateWith { getValue(it).ordered() })
    is JsonArray -> JsonArray(map { it.ordered() })
    else -> this
}

private fun JsonObject.id() = getValue("id").jsonPrimitive.content

private fun Tracker.publicValues(values: List<TrackValue>) = buildJsonArray {
    for (v in values) {
        if (fields.none { it.id == v.fieldId && !it.hidden }) continue
        addJsonObject {
            put("fieldId", v.fieldId)
            if (v.choices.isEmpty()) put("value", v.value)
            else put("choices", codec.encodeToJsonElement(v.choices))
        }
    }
}

private fun RepeatRule.publicRule() = buildJsonObject {
    put("frequency", frequency)
    put("startDate", startDate)
    put("interval", interval)
    put("skipWeekends", skipWeekends)
    if (weekdays.isNotEmpty()) put("weekdays", codec.encodeToJsonElement(weekdays))
    if (times.isNotEmpty()) put("times", codec.encodeToJsonElement(times))
    if (pauses.isNotEmpty()) put("pauses", codec.encodeToJsonElement(pauses))
    monthDay?.let { put("monthDay", it) }
    nth?.let { put("nth", it) }
    until?.let { put("until", it) }
    count?.let { put("count", it) }
    zone?.let { put("zone", it) }
}

private fun Preferences.publicSettings(query: String) = buildJsonObject {
    if (Regex("""\b(appearance|dark|light|theme|system mode|whatever my phone uses)\b""").containsMatchIn(query))
        put("appearance", appearance)
    if (Regex("""\b(week|weekday|weekends|weekdays)\b""").containsMatchIn(query))
        put("firstWeekday", firstWeekday)
    if (Regex("""\b(clock|time format|military time|am pm|12 hour|24 hour|12h|24h)\b""").containsMatchIn(query))
        put("timeFormat", timeFormat)
    if (Regex("""\b(learning|learn|suggestions|pause learning)\b""").containsMatchIn(query))
        put("pauseLearning", pauseLearning)
}

/** Enrich only the already-authorized, retained candidates. Never serialize the
 * State, a history entry, an entire preference record, or a tracker wholesale. */
internal fun AssistantContext.project(raw: String): String {
    val root = codec.parseToJsonElement(AssistantBudget.compact(raw, alongside)).jsonObject
    val context = root.getValue("context").jsonObject.toMutableMap()
    if ("scope" in context) return root.ordered().toString()
    val observations = root["observations"]?.jsonObject.orEmpty().toMutableMap()
    fun rows(key: String) = context[key]?.jsonArray?.map { it.jsonObject }.orEmpty()
    fun addFields(key: String, fields: JsonObjectBuilder.(String) -> Unit) {
        if (key !in context) return
        context[key] = JsonArray(rows(key).map { row ->
            buildJsonObject { row.forEach { (k, v) -> put(k, v) }; fields(row.id()) }
        })
    }

    val query = words(request)
    // Calendar requests need the current defaults even when phrased as a
    // time or a duration instead of using a reminder keyword.
    val calendar = Regex("""\b(repeats?|repeating|recurring|series|weekly|daily|monthly|yearly|minutes?|mins?|hours?|reserve|booked|reminding|remind|notify|alarm|occurrences?|done by|at \d+|in \d+ days?|noon|midnight|slots?|blocks|each week|needs to move)\b""")
    if ("alertDefaults" !in observations && (calendar.containsMatchIn(query) ||
            Regex("""\b\d{1,2}(:\d{2}|\s*[ap]\.?m\b)""", RegexOption.IGNORE_CASE).containsMatchIn(request))) {
        val defaults = state.preferences.alertDefaults
        observations["alertDefaults"] = buildJsonObject {
            put("timedMin", defaults.timedMin)
            put("recurringMin", defaults.recurringMin)
            put("blockMin", defaults.blockMin)
            put("allDayTime", defaults.allDayTime)
            put("dateTime", defaults.dateTime)
        }
    }
    val prefs = state.preferences.publicSettings(query)
    if (prefs.isNotEmpty()) observations["settings"] = prefs
    val series = buildJsonArray {
        for (row in rows("tasks")) {
            val rule = tasks.getValue(row.id()).repeatRule ?: continue
            addJsonObject {
                put("taskId", row.id())
                put("paused", row.getValue("paused"))
                put("rule", rule.publicRule())
            }
        }
    }
    if (series.isNotEmpty()) observations["recurrence"] = series
    due()?.let { observations["due"] = it }
    review()?.let { observations["week"] = it }
    trackerHistory()?.let { observations["trackerHistory"] = it }
    trackerTotals()?.let { observations["trackerTotals"] = it }
    workload()?.let { observations["workload"] = it }
    periodSummary()?.let { observations["review"] = it }
    occurrenceSummary()?.let { observations["occurrenceHistory"] = it }
    // Mention deleted trackers only for an explicit deletion by name. They
    // remain outside the set of writable tracker targets.
    if (Regex("""\b(delete|remove|trash|discard)\b""").containsMatchIn(query)) {
        val deleted = state.trackers.values.filter {
            !it.isPrivate && it.deletedAt != null && it.id !in trackers && named(request, it.name)
        }.take(4)
        if (deleted.isNotEmpty()) context["trackers"] = JsonArray(rows("trackers") + deleted.map {
            buildJsonObject {
                put("id", it.id)
                put("name", it.name)
                put("deleted", true)
                put("fields", JsonArray(emptyList()))
            }
        })
    }
    val trackerIds = rows("trackers").map { it.id() }.toSet().intersect(trackers.keys)
    val ready = Regex("""\b(ready|unblocked|prerequisite|dependencies)\b""").containsMatchIn(query)
    addFields("tasks") { id ->
        if (ready) put("readyToStart", tasks.getValue(id).readyToStart)
        val link = state.trackLinks[id]
        if (link != null && link.trackerId in trackerIds) {
            val tracker = trackers.getValue(link.trackerId)
            putJsonObject("trackerLink") {
                put("trackerId", tracker.id)
                put("values", tracker.publicValues(link.values))
            }
        } else if (link == null && trackerIds.isNotEmpty()) put("trackerLink", JsonNull)
    }
    val rangeIds = rows("ranges").map { it.id() }.toSet()
    addFields("ranges") { id -> ranges.getValue(id).rollingDays?.let { put("rollingDays", it) } }
    addFields("memory") { id ->
        val preset = suggestions[id]?.takeIf { it.source == "user" && id in state.presets }
        if (preset != null) {
            put("pinned", preset.pinned)
            put("muted", preset.muted)
            preset.durationMin?.let { put("durationMin", it) }
            preset.timeOfDay?.let { put("timeOfDay", it) }
        }
    }
    addFields("trackers") { id ->
        val tracker = trackers[id] ?: return@addFields
        put("archived", tracker.archived)
        if (tracker.deletedAt != null) put("deleted", true)
        put("color", tracker.color)
        put("checkIn", tracker.checkIn)
        val goal = tracker.goal
        if (goal == null) put("goal", JsonNull)
        else if ((goal.rangeId == null || goal.rangeId in rangeIds) &&
            (goal.fieldId == null || tracker.fields.any { it.id == goal.fieldId && !it.hidden })) {
            putJsonObject("goal") {
                put("period", goal.period)
                put("target", goal.target)
                goal.fieldId?.let { put("fieldId", it) }
                if (goal.atMost) put("atMost", true)
                goal.start?.let { put("start", it) }
                goal.end?.let { put("end", it) }
                goal.rangeId?.let { put("rangeId", it) }
            }
        }
    }
    addFields("entries") { id ->
        val entry = entries.getValue(id)
        put("values", trackers.getValue(entry.trackerId).publicValues(entry.values))
        if (entry.deletedAt != null) put("deleted", true)
    }
    return buildJsonObject {
        root.forEach { (key, value) -> put(key, value) }
        put("context", JsonObject(context))
        if (observations.isNotEmpty()) put("observations", JsonObject(observations))
    }.ordered().toString()
}

/** Retrieval can find more candidates than the final prompt shows. Check literal
 * references against the projection as well as the typed store authorization.
 * Result references are checked separately when the commands are bound. */
internal fun requirePromptTargets(input: String, calls: Collection<AssistantCall>) {
    val context = codec.parseToJsonElement(input).jsonObject.getValue("context").jsonObject
    require("scope" !in context)
    fun rows(key: String) = context[key]?.jsonArray?.map { it.jsonObject }.orEmpty()
    val visible = context.values.filterIsInstance<JsonArray>().flatMap { array ->
        array.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull }
    }.toSet()
    fun check(id: String?) {
        if (id != null && !id.startsWith('$') && id !in visible)
            throw AssistantReason("I can’t find that one. What is it called in the app?")
    }
    for (call in calls) {
        val args = call.arguments
        for (key in listOf("id", "from", "to", "listId", "parentId", "taskId", "trackerId",
            "suggestionId", "occurrenceId", "blockId", "alertId")) check(args[key]?.jsonPrimitive?.contentOrNull)
        for (key in listOf("ids", "moreIds", "prerequisiteIds", "prerequisites"))
            args[key]?.jsonArray?.forEach { check(it.jsonPrimitive.content) }
        if (call.tool == "saveTracker") {
            val tracker = args.getValue("tracker").jsonObject
            check(tracker["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() })
            val goal = tracker["goal"] as? JsonObject
            check(goal?.get("rangeId")?.jsonPrimitive?.contentOrNull)
        }
        for (key in listOf("alert", "block")) {
            val obj = args[key] as? JsonObject
            val id = (obj?.get("id") ?: args[key + "Id"])?.jsonPrimitive?.contentOrNull
            if (!id.isNullOrBlank()) require(rows(key + "s").any {
                it.id() == id && it["taskId"] == args["id"]
            })
        }
    }
}
