package daylight.store

import daylight.core.*
import kotlinx.datetime.*
import kotlinx.serialization.json.*

/** Check both sides of an operation, including links, learned samples and secondary writes.
 * The assistant never acquires the user's interactive Private unlock. */
internal class AssistantPrivacy(state: State) {
    private val lists = state.lists.values.filter { it.isPrivate }.mapTo(mutableSetOf()) { it.id }
    private val tasks = state.tasks.values.filter { it.listId in lists }.mapTo(mutableSetOf()) { it.id }
    private val trackers = state.trackers.values.filter { it.isPrivate }.mapTo(mutableSetOf()) { it.id }
    private val protected = buildSet {
        lists.forEach { add("list:$it") }
        tasks.forEach { add("task:$it") }
        trackers.forEach { add("tracker:$it") }
        for ((id, t) in state.templates) if (t.privateListId != null || t.tasks.any { it.id in tasks || it.listId in lists }) add("template:$id")
        for ((id, e) in state.edges) if (e.from in tasks || e.to in tasks) add("edge:$id")
        for ((id, o) in state.exceptions) if (o.taskId in tasks) add("occurrence:$id")
        for ((id, l) in state.trackLinks) if (l.taskId in tasks || l.trackerId in trackers) add("trackLink:$id")
        for ((id, e) in state.trackEntries) if (e.trackerId in trackers) add("entry:$id")
        for ((id, e) in state.excuses) if (e.trackerId in trackers) add("excuse:$id")
        for ((id, r) in state.ranges) if (r.listId in lists) add("range:$id")
        for ((id, m) in state.memory) if (m.value.listId in lists || m.value.trackerLink?.trackerId in trackers ||
            m.samples.any { it.taskId in tasks }) add("memory:$id")
        for ((id, p) in state.presets) if (p.listId in lists || p.trackerLink?.trackerId in trackers) add("preset:$id")
    }
    private val literals = buildList {
        for (id in lists) add(state.lists.getValue(id).name)
        for (id in tasks) add(state.tasks.getValue(id).title)
        for (id in trackers) add(state.trackers.getValue(id).name)
        for ((id, t) in state.templates) if ("template:$id" in protected) add(t.name)
    }.map(::words).filter(String::isNotBlank)
    fun mentions(text: String): Boolean {
        val value = " ${words(text)} "
        return literals.any { " $it " in value } ||
            protected.any { text.contains(it.substringAfter(':'), ignoreCase = true) }
    }
    fun permits(keys: Collection<String>) = keys.none { it in protected }
    fun permits(journal: Journal) = !journal.privateAccess && permits(journal.changes.map { it.key })
}

internal fun AssistantCall.bind(results: Map<Int, String>, version: Int, zone: TimeZone): Command {
    val refs = setOf("id", "ids", "listId", "parentId", "taskId", "trackerId", "from", "to", "prerequisiteIds",
        "prerequisites", "suggestionId", "moreIds", "rangeId")
    // A one-off reminder arrives as a local date and time (models can't do epoch arithmetic); the stored alert
    // needs the instant and its zone, defaulting to the user's.
    fun oneOff(alert: JsonObject): JsonObject {
        if (alert["anchor"] != JsonPrimitive("none") || "date" !in alert) return alert
        require("epochMillis" !in alert)
        val where = alert["zone"]?.jsonPrimitive?.content ?: zone.id
        val at = LocalDateTime(LocalDate.parse(alert.getValue("date").jsonPrimitive.content),
            LocalTime.parse(alert.getValue("time").jsonPrimitive.content)).toInstant(TimeZone.of(where))
        return JsonObject(alert - "date" - "time" + mapOf("epochMillis" to JsonPrimitive(at.toEpochMilliseconds()),
            "zone" to JsonPrimitive(where)))
    }
    fun resolve(field: String, item: JsonElement): JsonElement = when (item) {
        is JsonArray -> JsonArray(item.map { resolve(field, it) })
        is JsonObject -> JsonObject((if (field == "alert" || field == "alerts") oneOff(item) else item)
            .mapValues { (name, value) -> resolve(name, value) })
        is JsonPrimitive -> if (field in refs && item.isString && item.content.startsWith('$')) {
            val index = item.content.drop(1)
            require(index.matches(Regex("[1-9][0-9]*")))
            JsonPrimitive(results.getValue(index.toInt()))
        } else item
    }
    require("op" !in arguments && (arguments["confirmed"] ?: JsonPrimitive(false)) == JsonPrimitive(false))
    val translated = arguments.toMutableMap()
    if (tool == "createTask") {
        if (version == 4) require("prerequisiteIds" !in arguments)
        arguments["prerequisites"]?.let {
            require(version == 4 || it.jsonArray.isEmpty())
            translated.remove("prerequisites")
            if (it.jsonArray.isNotEmpty()) translated["prerequisiteIds"] = it
        }
    }
    val obj = buildJsonObject {
        put("op", tool)
        for ((key, value) in translated) put(key, resolve(key, value))
    }
    val typed = codec.decodeFromJsonElement(Command.serializer(), obj)
    typed.validate()
    // Kotlin's decoder accepts some quoted primitives. Reject coercion by checking
    // supplied values against the actual decoded command, omitting defaulted fields.
    fun sameTypes(input: JsonElement, output: JsonElement): Boolean = when (input) {
        is JsonArray -> output is JsonArray && input.size == output.size &&
            input.indices.all { sameTypes(input[it], output[it]) }
        is JsonObject -> output is JsonObject && input.all { (k, v) ->
            output[k]?.let { sameTypes(v, it) } == true
        }
        is JsonPrimitive -> output is JsonPrimitive && input.isString == output.isString
    }
    require(sameTypes(obj, codec.encodeToJsonElement(Command.serializer(), typed)))
    return typed
}

/** Model output is untrusted. The typed decoder rejects unknown and missing properties.
 * Match the number of JSON key separators too, because a map decoder overwrites duplicates. */
internal fun modelAnswer(response: String): AssistantAnswer {
    var quoted = false
    var escaped = false
    var separators = 0
    var depth = 0
    for (ch in response) {
        when {
            escaped -> escaped = false
            quoted && ch == '\\' -> escaped = true
            ch == '"' -> quoted = !quoted
            !quoted && ch == ':' -> separators++
            !quoted && (ch == '{' || ch == '[') -> require(++depth <= 24)
            !quoted && (ch == '}' || ch == ']') -> require(--depth >= 0)
        }
    }
    val root = codec.parseToJsonElement(response).jsonObject
    fun count(v: JsonElement): Int = when (v) {
        is JsonObject -> v.size + v.values.sumOf { count(it) }
        is JsonArray -> v.sumOf { count(it) }
        is JsonPrimitive -> 0
    }
    require(count(root) == separators && !root.getValue("requiresConfirmation").jsonPrimitive.isString)
    return codec.decodeFromJsonElement(AssistantAnswer.serializer(), root)
}

// Use the original snapshot for every command, including commands bound to
// earlier results. Never allow an earlier rename to bypass an explicit exception.
internal fun AssistantContext.excludedTaskIds(): Set<String> = said.flatMapTo(mutableSetOf()) { excludedTaskIds(it) }

private fun AssistantContext.excludedTaskIds(request: String): Set<String> {
    val clause = taskException(request) ?: return emptySet()
    val head = request.take(clause.range.first)
    val suffix = request.drop(clause.range.last + 1).let { all ->
        // "…, keep the receipt; renew the metro card": a step called "keep the receipt", not a wish to leave the metro card
        // alone. Only when the words right after the marker name no task, and nothing is being deleted.
        val own = all.substringBefore(all.firstOrNull { it in ",;." } ?: return@let all)
        val wide = Regex("""\b(delet\w*|remov\w*|clear|trash|hata\w*|mita\w*|all|each|every|everything|sab|saare|sabhi)\b""")
        val pointing = Regex("""\b(it|that|this|them|those|these|one|ones|rest|others?|same)\b""")
        val namesOne = tasks.values.any { t -> named(all, t.title) && !named(all.drop(own.length), t.title) }
        if (own.isBlank() || namesOne || wide.containsMatchIn(words(request)) || pointing.containsMatchIn(words(own))) all else own
    }
    // "Skip" and "leave out" can request an occurrence change. Only treat
    // them as exceptions when a separate action or bulk scope precedes them.
    val marker = words(clause.value).replace(exceptionFiller, "")
    if (marker == "skip" || marker == "leave out") {
        val action = Regex("""\b(delete|remove|trash|clear|complete|check off|move|tag|schedule|pause|all|each|every|everything)\b""")
        if (!action.containsMatchIn(words(head))) return emptySet()
    }
    if (marker == "and keep" && suffix.trimStart().startsWith("it as", true)) return emptySet()
    val tail = if (marker == "not" && suffix.trimStart().startsWith("that one,", true)) head else suffix
    val quotedName = Regex("""“([^”]+)”|"([^"]+)"|‘([^’]+)’|'([^']+)'""")
    val quoted = quotedName.findAll(tail)
        .map { it.groupValues.drop(1).first(String::isNotEmpty) }.toList()
    val candidates = state.tasks.values.filter { t ->
        t.deletedAt == null && (t.listId == null || state.lists[t.listId]?.isPrivate == false)
    }
    // A quoted phrase that names no task is just quoted text. One that names several tasks is ambiguous,
    // so nothing may proceed until the user says which.
    val protected = quoted.mapNotNullTo(mutableSetOf()) { title ->
        candidates.filter { it.title.equals(title, true) }.also { require(it.size <= 1) { "Ambiguous exception" } }
            .singleOrNull()?.id
    }
    // Also protect unquoted names, even when the other exceptions were quoted.
    val unquoted = quotedName.replace(tail, " ")
    if (unquoted.isNotBlank()) for (t in candidates) if (named(unquoted, t.title)) protected += t.id
    return protected
}

private val notDone = Regex("""\b(?:not|don['’]?t|do not)\b.*\b(?:as )?(?:done|complete|completed|finished|over|ticked)\b""", RegexOption.IGNORE_CASE)

/** The tasks this command may not touch, directly or through a cascade. */
internal fun AssistantContext.guarded(c: Command, excluded: Set<String>): Set<String> = when {
    c is DeleteTasks -> AssistantKeep(this).let { if (it.allows(c.ids)) it.kept else excluded + it.kept }
    // "Don't count X as done" is about X, and is what unticking it does.
    c is CompleteTasks && !c.done -> excluded - c.ids.filter { id ->
        said.any { notDone.containsMatchIn(it) && named(it, tasks[id]?.title.orEmpty()) }
    }.toSet()
    else -> excluded
}

internal fun AssistantContext.checkTarget(
    c: Command, created: Collection<String>, working: State, excluded: Set<String>
) {
    val keepsTheRest = c is DeleteTasks && AssistantKeep(this).allows(c.ids)
    fun task(id: String) {
        require(id !in excluded)
        // A suggestion such as “Gym” has a name but no task behind it.
        if (id in suggestions) throw AssistantReason("I can’t find a task called “${suggestions.getValue(id).name}”. Which task did you mean?")
        require((id in tasks || id in created) && id in working.tasks)
        val t = tasks[id] ?: return
        val same = tasks.values.filter { it.title.equals(t.title, true) }
        // Ticking one off means one that is still open; a finished task of the same name is no reason to ask.
        val matches = if (c is CompleteTasks && c.done && !t.done) same.filter { !it.done } else same
        if (matches.size > 1) {
            // The latest words win: "no, the Travel one" overrides a list named earlier.
            fun names(text: String, t: Task) = lists[t.listId]?.let { named(text, it.name) } ?: named(text, "Inbox")
            val latest = said.lastOrNull { text -> matches.any { names(text, it) } }
            val alone = matches.count { it.listId == t.listId } == 1
            // Asked "which one?", people also say "both", "the overdue one" or "the second": the list is only one way to
            // tell them apart. The card shows which task was picked. A bare "yes" picks nothing.
            val picked = said.size > 1 && !Regex("""^(yes|yeah|yep|ok|okay|sure|haan|ha|ji|theek hai)$""").matches(words(said.last()))
            // "Tick call mum, the one due 28 Dec": its date can pick it out in one go too.
            if (!(if (latest == null) picked || byDate(matches)?.id == id else names(latest, t) && (alone || picked || byDate(matches)?.id == id)))
                throw AssistantReason(AssistantReply(this).which(matches))
        }
    }
    fun list(id: String?) { if (id != null) require(id in lists || id in created && id in working.lists) }
    fun tracker(id: String?) { if (id != null) require(id in trackers || id in created && id in working.trackers) }
    fun series(id: String, occurrence: String?) {
        task(id)
        if (occurrence != null) require(occurrences[occurrence]?.taskId == id)
    }
    // Scope synonyms to their object: cancelling a reminder cannot authorize
    // deleting the task. A negative instruction always needs clarification.
    val wording = words(said.joinToString(" . "))
    val negative = Regex("""\b(do not|don t|dont|never|without|avoid|not to) (?:\w+ ){0,2}(delet\w*|remov\w*|trash\w*|clear\w*|discard\w*|eras\w*|cancel\w*|drop\w*|unsav\w*|free\w*|turn\w* off|get\w* rid)\b""")
    val explicit = Regex("""\b(delete|remove|trash|clear|discard|erase|get rid of|(?:into|to) recently deleted)\b""")
    // "X hata do" deletes X; "X ka tick hata do" only takes off its tick.
    val hinglish = Regex("""(?<!\b(tick|done|time|date|deadline|priority|tag|note|reminder|alert|alarm|pause|repeat) )\b(hata (do|dena|de|dijiye|dijiyega)|hatao|mita (do|dena|de)|mitao)\b""")
    val keep = Regex("""\bmat (hata\w*|mita\w*|delete)\b|\bnahi (hatana|mitana|delete karna)\b|\b(hata\w*|mita\w*|delete) (mat|nahi)\b""")
    val scoped = when (c) {
        is DeleteBlock -> Regex("""\b(free up|cancel|off the calendar)\b""")
        is DeleteAlert -> Regex("""\b(drop|turn off|cancel)\b""")
        is DeleteRange -> Regex("""\b(unsave|drop|out of my saved)\b""")
        else -> null
    }
    val delete = !negative.containsMatchIn(wording) && !keep.containsMatchIn(wording) && (explicit.containsMatchIn(wording) ||
        c is DeleteTasks && hinglish.containsMatchIn(wording) || scoped?.containsMatchIn(wording) == true)
    when (c) {
        is DeleteNow, is DeleteAll, is ForgetAll, is ForgetMemory, is ImportHealth -> error("Unavailable")
        is CreateList -> require(!c.isPrivate)
        is EditList -> { list(c.id); require(c.isPrivate != true) }
        is DeleteList -> { list(c.id); require(delete) }
        is CreateTask -> {
            list(c.listId); c.parentId?.let(::task)
            require(c.prerequisites.isEmpty() && (c.suggestionId == null || c.suggestionId in suggestions))
            c.prerequisiteIds.forEach(::task)
        }
        is EditTask -> task(c.id)
        is MoveTasks -> { c.ids.forEach(::task); list(c.listId); c.parentId?.let(::task) }
        is CompleteTasks -> c.ids.forEach {
            series(it, c.occurrenceId)
            if (working.seriesFor(working.tasks.getValue(it)) != null) require(c.occurrenceId != null)
        }
        is DeleteTasks -> {
            require(delete || keepsTheRest)
            c.ids.forEach(::task)
            if (!keepsTheRest) for (text in said) taskException(text)?.let { clause ->
                val positive = text.take(clause.range.first)
                require(excluded.isNotEmpty())
                val bulk = Regex("""\b(?:all|each|every|everything)\b""", RegexOption.IGNORE_CASE).containsMatchIn(positive)
                for (id in c.ids) {
                    val t = working.tasks.getValue(id)
                    val inNamedList = lists[t.listId]?.let { named(positive, it.name) } == true
                    // "Delete all the subtasks under X except Y" scopes the delete by a named parent.
                    val underNamedTask = generateSequence(t.parentId) { working.tasks[it]?.parentId }.take(16)
                        .any { parent -> tasks[parent]?.let { named(positive, it.title) } == true }
                    require(named(positive, t.title) || bulk && (inNamedList || underNamedTask))
                }
            }
        }
        is ScheduleTasks -> c.ids.forEach(::task)
        is ScheduleBlocks -> c.ids.forEach(::task)
        is TagTasks -> c.ids.forEach(::task)
        is SaveAlert -> { task(c.id); require(!c.alert.isDefault) }
        is SetReady -> task(c.id)
        is DeleteAlert -> { task(c.id); require(delete) }
        is SetRepeat -> series(c.id, c.occurrenceId)
        is PauseSeries -> task(c.id)
        is EditOccurrence -> series(c.id, c.occurrenceId)
        is EditBlock -> series(c.id, c.occurrenceId)
        is DeleteBlock -> { series(c.id, c.occurrenceId); require(delete) }
        is SaveTemplate -> task(c.id)
        is ApplyTemplate -> { list(c.listId); require(c.id in templates || c.id in created) }
        is DeleteTemplate -> require(delete && (c.id in templates || c.id in created))
        is RenameTemplate -> require(c.id in templates || c.id in created)
        is SavePreset -> { task(c.id); require(!c.confirmed) }
        is RenameTag -> require(named(request, c.name))
        is DeleteTag -> require(delete && named(request, c.name))
        is AddDependency -> { task(c.from); task(c.to) }
        is RemoveDependency -> { task(c.from); task(c.to) }
        is SaveRange -> { list(c.listId); require(c.id == null || c.id in ranges || c.id in created) }
        is DeleteRange -> require(delete && (c.id in ranges || c.id in created))
        is EditMemory -> { list(c.listId); require(c.id in suggestions) }
        is DismissSuggestion -> require(c.id in suggestions)
        is SaveTracker -> {
            val t = c.tracker
            if (t.id.isNotBlank()) tracker(t.id)
            require(!t.isPrivate && !t.healthRead && !t.healthWrite && t.goal?.rangeId?.let { it in ranges } != false)
            require(trackers[t.id]?.let { !it.healthRead && !it.healthWrite } != false)
        }
        is DeleteTracker -> { tracker(c.id); require(delete) }
        is LogEntry -> { tracker(c.trackerId); require(c.id == null || c.id in entries || c.id in created) }
        is DeleteEntry -> require(delete && (c.id in entries || c.id in created))
        is LinkTracker -> { task(c.taskId); tracker(c.trackerId) }
        is ExcuseDays -> { require(c.trackerId != null || working.trackers.values.none { it.isPrivate }); tracker(c.trackerId) }
        is RemoveExcuse -> require(c.id in excuses || c.id in created)
        is Restore -> (listOf(c.id) + c.moreIds).forEach { require(it in tasks || it in lists || it in entries || it in trackers) }
        is Settings -> require(c.lockDelay == null)
        is SetAlertDefaults -> Unit
        Undo -> require(named(request, "undo") || named(request, "revert"))
        Redo -> require(named(request, "redo"))
    }
}
