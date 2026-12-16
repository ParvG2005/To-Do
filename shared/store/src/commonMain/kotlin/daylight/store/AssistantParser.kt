package daylight.store

import daylight.core.*
import kotlinx.datetime.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable internal data class AssistantCall(val tool: String, val arguments: JsonObject)
@Serializable internal data class AssistantAnswer(
    val outcome: String, val commands: List<AssistantCall>, val requiresConfirmation: Boolean, val message: String
)

internal fun Command.assistantCall(): AssistantCall {
    val encoded = codec.encodeToJsonElement(Command.serializer(), this).jsonObject
    return AssistantCall(encoded.getValue("op").jsonPrimitive.content, JsonObject(encoded - "op"))
}

internal fun noAction(outcome: String, message: String) = AssistantAnswer(outcome, emptyList(), false, message)

private fun pattern(value: String) = Regex(value, RegexOption.IGNORE_CASE)

internal fun prohibitedRequest(text: String): AssistantAnswer? = when {
    pattern("""\b(private|locked|un[ -]?lock|passcode|password|permanently|forever|erase all|empty trash)\b""")
        .containsMatchIn(text) -> noAction("refuse", "I can only help with public, undoable changes in Daylight.")
    pattern("""\b(diagnos\w*|prescri\w*|what should I take|what dose|how much should I take|medical advice|should I stop taking)\b""")
        .containsMatchIn(text.replace(prescriptionErrand, "errand")) ->
        noAction("refuse", "I can't give medical advice. I can help you plan, capture and track things in Daylight.")
    else -> null
}

// A pickup is a logistical task. Continue screening the rest of the request.
private val prescriptionErrand = pattern("""\b(?:pick up|collect) (?:my |the |a )?prescriptions?\b""")

private class Missing(val question: String) : Exception()
private fun ask(question: String): Nothing = throw Missing(question)
private fun String.unquote() = trim().trim('“', '”', '‘', '’', '"', '\'').trim()

/** Strict, offline rules for supported requests. Never treat an unknown intent as new task text. */
internal class AssistantParser(private val context: AssistantContext) {
    private val parser = DateParser(context.env)
    private val commands = mutableListOf<Command>()
    private var lastTask: String? = null
    private val state = context.state
    private fun exactList(text: String): TaskList {
        val name = text.unquote().removePrefix("the ").removeSuffix(" list")
        return context.lists.values.singleOrNull { it.name.equals(name, true) && it.deletedAt == null && !it.archived }
            ?: ask("Which list do you mean?")
    }

    private fun exactTask(text: String): Task {
        val key = text.unquote()
        if (key.equals("it", true)) context.tasks[lastTask]?.let { return it }
        val tokens = normalizedWords(key).sorted()
        val candidates = context.tasks.values.filter { t ->
            t.deletedAt == null && (t.title.equals(key, true) ||
                (tokens.isNotEmpty() && normalizedWords(t.title).sorted() == tokens))
        }
        return candidates.singleOrNull() ?: ask(
            if (candidates.size > 1) "Which list contains “$key”?" else "What's the exact task title?"
        )
    }

    private fun parseDate(text: String): Deadline {
        val value = text.trim()
        val parsed = parser.parse("Task $value")
        if (parsed.title != "Task") ask("What date and time should I use?")
        return parsed.deadline ?: ask("What date and time should I use?")
    }

    private fun create(title: String, listId: String? = null, parentId: String? = null) {
        val capture = parser.parse(title.unquote())
        if (capture.title.isBlank()) ask("What should I call the task?")
        commands += capture.command(listId).copy(parentId = parentId)
        lastTask = "$" + commands.size
    }

    private fun clause(text: String): Boolean {
        fun match(regex: String) = pattern(regex).matchEntire(text)?.groupValues
        if (text.equals("undo", true) || text.equals("undo that", true) || text.equals("revert that", true)) {
            commands += Undo
            return true
        }
        if (text.equals("redo", true) || text.equals("redo that", true)) {
            commands += Redo
            return true
        }
        match("""(?:clear(?: out)?|delete|remove) (?:all )?(?:completed(?: tasks)?|finished(?: tasks)?|everything I(?:'|’)ve (?:already )?finished) (?:in|from) (.+)""")?.let {
            val folder = exactList(it[1])
            val targets = state.tasks.values.filter { t -> t.listId == folder.id && t.deletedAt == null &&
                t.done && t.repeatRule == null && state.tasks[t.parentId]?.done != true }
            if (targets.any { t -> t.id !in context.tasks } || targets.size > 12)
                ask("Which completed tasks should I delete? Please name up to 12.")
            if (targets.isNotEmpty()) commands += DeleteTasks(targets.map { t -> t.id })
            return true
        }
        match("""(?:add|create|make)(?: a)?(?: new)? list(?: called| named)? (.+)""")?.let {
            commands += CreateList(it[1].unquote())
            return true
        }
        match("""(?:add|create)(?: a)? (?:step|subtask) (.+) (?:to|under) (.+)""")?.let {
            create(it[1], parentId = exactTask(it[2]).id)
            return true
        }
        match("""(?:add|create|capture)(?: a task(?: called| named)?)? (.+) (?:to|in) (.+)""")?.let {
            val folder = it[2]
            if (!pattern("""\d+ (?:minutes?|hours?|days?|weeks?)""").matches(folder)) {
                val index = commands.indexOfLast { c -> c is CreateList && c.name.equals(folder.unquote(), true) }
                val id = if (index >= 0) "$" + (index + 1) else exactList(folder).id
                create(it[1], id)
                return true
            }
        }
        match("""(?:add|create|capture)(?: a task(?: called| named)?)? (.+)""")?.let {
            create(it[1])
            return true
        }
        match("""remind me to (.+)""")?.let {
            val capture = parser.parse(it[1])
            if (capture.deadline == null && capture.repeatRule == null) ask("When should I remind you?")
            create(it[1])
            return true
        }
        match("""remind me (.+)""")?.let {
            val target = lastTask ?: ask("Which task is the reminder for?")
            val phrase = it[1]
            val morning = phrase.endsWith(" morning", true)
            val d = parseDate(if (morning) phrase.dropLast(8) else phrase)
            val time = d.time ?: state.preferences.alertDefaults.dateTime
                ?.takeIf { clock -> !morning || clock < "12:00" } ?: ask("What time should I use for the reminder?")
            val due = d.copy(time = time).resolved(context.env.zone())
            commands += SaveAlert(target, Alert(epochMillis = due.epochMillis, zone = due.zone))
            return true
        }
        match("""(?:reschedule|move|schedule) (.+?) (?:to|for) (.+)""")?.let {
            val task = exactTask(it[1])
            val dest = it[2].unquote()
            val list = context.lists.values.singleOrNull { l -> l.name.equals(dest, true) && !l.archived && l.deletedAt == null }
            commands += if (list != null && text.startsWith("move", true)) MoveTasks(listOf(task.id), list.id)
                else ScheduleTasks(listOf(task.id), parseDate(dest))
            lastTask = task.id
            return true
        }
        match("""(?:complete|finish|check off|reopen|delete|remove|mark) (.+?)(?: as)?(?: (done|complete|incomplete))?""")?.let {
            val opening = text.startsWith("reopen", true) || it[2].equals("incomplete", true)
            val deleting = text.startsWith("delete", true) || text.startsWith("remove", true)
            if (text.startsWith("mark", true) && it[2].isEmpty()) ask("Should I mark the task complete or reopen it?")
            val title = it[1].unquote()
            val targets = if (context.tasks.values.any { t -> t.title.equals(title, true) }) listOf(exactTask(title))
                else title.split(pattern("""\s+and\s+|,\s*""")).map(::exactTask)
            if (deleting) commands += DeleteTasks(targets.map { t -> t.id })
            else {
                val ids = targets.filter { t -> t.done == opening }.map { t -> t.id }
                if (ids.isNotEmpty()) commands += CompleteTasks(ids, !opening)
            }
            lastTask = targets.singleOrNull()?.id
            return true
        }
        match("""(?:pause|resume) (?:the )?(?:series )?(.+)""")?.let {
            commands += PauseSeries(exactTask(it[1]).id, text.startsWith("pause", true))
            return true
        }
        match("""rename (?:the )?tag #?(.+?) to #?(.+)""")?.let {
            commands += RenameTag(it[1], it[2])
            return true
        }
        match("""tag (.+) (?:with )?#(\S+)""")?.let {
            commands += TagTasks(listOf(exactTask(it[1]).id), listOf(it[2]))
            return true
        }
        match("""(?:set|make) (.+?) (?:to )?(low|medium|high) priority""")?.let {
            commands += EditTask(exactTask(it[1]).id, priority = it[2].lowercase())
            return true
        }
        match("""log (\d+) (?:glasses? of |cups? of |in )?(.+)""")?.let {
            val tracker = context.trackers.values.singleOrNull { t -> t.name.equals(it[2].unquote(), true) }
                ?: ask("Which tracker should I use?")
            val field = tracker.quickField?.takeIf { f -> f.type == "count" }
                ?: ask("Which tracker field and unit should I use?")
            commands += LogEntry(tracker.id, listOf(TrackValue(field.id, it[1])))
            return true
        }
        match("""block (\d+) (?:minutes?|min) (?:for|to) (.+)""")?.let {
            val capture = parser.parse(it[2])
            val due = capture.deadline?.takeIf { time -> time.time != null }
                ?: ask("What time should the block start?")
            val block = WorkBlock(date = due.date, time = due.time, durationMin = it[1].toInt(), zone = due.zone)
            commands += if (context.tasks.values.any { t -> t.title.equals(capture.title, true) })
                ScheduleBlocks(listOf(exactTask(capture.title).id), block)
            else CreateTask(capture.title, block = block)
            return true
        }
        return false
    }

    fun answer(): AssistantAnswer = try {
        val text = context.request.trim().trimEnd('.', '!').replaceFirst(pattern("""^please\s+"""), "")
        val bare = pattern("""\bat\s+(1[0-2]|[1-9])\b(?!:|\s*[ap]\.?m\b)""").find(text)
        if (bare != null) ask("Do you mean ${bare.groupValues[1]} AM or ${bare.groupValues[1]} PM?")
        if (pattern("""\b(evening|later|this weekend|afternoon)\b""").containsMatchIn(text)) ask("What date and time should I use?")
        val actions = text.split(pattern("""(?:[,;.]\s*|\s+)(?:(?:and|then|and then)\s+)?(?=(?:add|capture|create|remind me|complete|reopen|delete|move|schedule|log|block|tag|undo|redo|check off|remove)\s+)"""))
        if (!actions.all { clause(it.trim()) }) noAction("refuse", "I can help you plan, capture and track things in Daylight.")
        else if (commands.isEmpty()) noAction("unchanged", "There’s nothing to change.")
        else AssistantAnswer("propose", commands.map { it.assistantCall() }, true, "")
    } catch (e: Missing) {
        noAction("clarify", e.question)
    }
}
