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

// Interpret exclusions on the original wording, before search normalization discards “not”.
private val targetExclusion = pattern("""\b(?:not|except(?: for)?|exept|exepct|excluding|exclude|other than|apart from|without|never|don['’]?t|do not|leave out|but keep|and keep)\b""")

// Only interpret "skip" as an exception after an action. It may instead be the
// main verb of an occurrence request, including "For every series, skip the next occurrence".
// A correction can open with a filler word: "…and the gifts. Actually keep laundry".
internal val exceptionFiller = Regex("""^(?:actually|wait|oh|no|sorry|hmm|scratch that|on second thought) """)
private val exceptionClause = pattern("""[,.;!]\s*(?:(?:actually|wait|oh|no|sorry|hmm|scratch that|on second thought)[,!]?\s+)?(?:skip(?! the next occurrence)|leave|keep)\b""")
/** [afterAction]: [text] is what follows an action verb the caller already matched ("delete X, not Y"). */
internal fun taskException(text: String, afterAction: Boolean = false): MatchResult? =
    listOfNotNull(targetExclusion.findAll(text).firstOrNull { marks(text, it) && excepts(text, it, afterAction) },
        exceptionClause.findAll(text).firstOrNull { marks(text, it) })
        .minByOrNull { it.range.first }

// A marker inside a quoted title ("Run “Gym without phone”") is part of the name. "Keep" or "leave" before
// an amount of time reserves it ("keep 90 min for “Buy gulal”", "leave half an hour for lunch").
private val quotedTitle = Regex("""“[^”]*”|"[^"]*"|‘[^’]*’""")
private val reservedTime = Regex("""^\s*(?:(?:an?|one|two|three|half an?|ek|do|teen|aadha|dedh|dhai|\d+(?:\.\d+)?)\s*-?\s*(?:min|mins|minutes?|hrs?|hours?|h|ghanta|ghante)\b|(?:some |enough )?time\b|aside\b)""", RegexOption.IGNORE_CASE)
// "keep a reminder before…" and "keep it under Clean car" say where something goes; "without X I can't start Y" links the two.
private val placed = Regex("""^\s*(?:(?:an? )?(?:reminder|alert|alarm)\b|it (?:under|inside|below|in(?! mind))\b)""", RegexOption.IGNORE_CASE)
private val needed = Regex("""\b(?:can['’]?t|cannot|can not) (?:start|begin|do)\b""", RegexOption.IGNORE_CASE)
private val keepClear = Regex("""^\s+(?:let|book|allow)\b""", RegexOption.IGNORE_CASE) // "don't let anything else in, block 45 min for…"
private fun marks(text: String, m: MatchResult): Boolean {
    if (quotedTitle.findAll(text).any { m.range.first in it.range }) return false
    if (m.value.lowercase().let { it.startsWith("don") || it == "do not" } && keepClear.containsMatchIn(text.drop(m.range.last + 1))) return false
    val last = m.value.trimEnd().substringAfterLast(' ').lowercase()
    val rest = text.drop(m.range.last + 1)
    if (last == "without" && needed.containsMatchIn(rest.substringBefore('.'))) return false
    return !(last in setOf("keep", "leave") && (reservedTime.containsMatchIn(rest) || placed.containsMatchIn(rest)))
}

// "Not", "never", "without" and "don't" are also how people vent ("I'm not complaining, but…", "couldn't sleep
// without the fan", "I don't know where the week went"). They mark an exception only when an action comes
// before them, and not when they belong to a statement about the speaker ("I'm not", "it's never") or
// introduce a feeling ("not sure", "not feeling").
private val softExclusion = setOf("not", "never", "without", "dont", "don't", "don’t", "do not")
private val statementBefore = setOf("i", "im", "i'm", "i’m", "am", "it", "its", "it's", "it’s", "that", "thats", "that's", "that’s",
    "is", "are", "was", "were", "be", "been", "could", "can", "would", "should", "will", "have", "has", "had", "did", "does",
    "we", "they", "he", "she", "you", "really", "just", "still", "almost", "probably", "maybe", "honestly", "literally")
private val feelingAfter = setOf("sure", "complaining", "feeling", "able", "gonna", "going", "getting", "happy", "okay", "ok",
    "much", "only", "really", "just", "enough", "even", "again", "yet", "too", "well", "fair", "kidding", "joking", "know",
    "think", "want", "like", "care", "mind", "sleep", "slept", "eat", "ate", "worry", "bad", "great", "easy", "fun")
private val actionBefore = Regex("""\b(add|create|make|put|delete|remove|trash|clear|complete|finish|done|check|tick|mark|move|push|shift|postpone|reschedule|prepone|tag|schedule|pause|resume|remind|set|change|edit|rename|log|archive|plan|block|all|each|every|everything)\b""")
private fun excepts(text: String, m: MatchResult, afterAction: Boolean): Boolean {
    val marker = m.value.lowercase()
    if (marker !in softExclusion) return true
    val before = text.take(m.range.first).lowercase().split(Regex("""[^\p{L}\p{N}'’]+""")).filter(String::isNotEmpty)
    val after = text.drop(m.range.last + 1).lowercase().split(Regex("""[^\p{L}\p{N}'’]+""")).firstOrNull { it.isNotEmpty() }
    if (before.lastOrNull() in statementBefore || after in feelingAfter) return false
    return afterAction || actionBefore.containsMatchIn(words(text.take(m.range.first)))
}

/** [state], when given, lets the medical screen skip the user's own item names: a task called
 * "Dr Bhide ki prescription pad refill" or "Audit project - antibiotic prescribing" is planning, not advice. */
internal fun prohibitedRequest(text: String, state: State? = null): AssistantAnswer? = when {
    pattern("""\b(private|locked|un[ -]?lock|passcode|password|permanently|forever|erase all|empty trash)\b""")
        .containsMatchIn(text) -> noAction("refuse", "I can only help with public, undoable changes in Daylight.")
    pattern("""\b(diagnos\w*|prescri\w*|what should I take|what dose|how much should I take|medical advice|should I stop taking)\b""")
        .containsMatchIn((state?.let { withoutItemNames(text, it) } ?: text).replace(prescriptionErrand, "errand")) ->
        noAction("refuse", "I can't give medical advice. I can help you plan, capture and track things in Daylight.")
    else -> null
}

// A pickup or refill is a logistical task. Continue screening the rest of the request.
// So is a thing named after prescriptions: a pharmacist's "prescription pads", a clinic's "prescription printer".
private val prescriptionErrand =
    pattern("""\b(?:(?:pick up|collect|refill|renew|reorder|order) (?:my |the |a |mom'?\s?s |dad'?\s?s )?prescriptions?|prescriptions? (?:refill|renewal|pickup|pads?|books?|forms?|paper|labels?|bottles?|bags?|counter|desk|register|stamps?|printer|files?|folders?|scanner|software|slips?|records?|log))\b""")

/** [text] as [words] with each public task title and tracker name replaced, longest first. */
private fun withoutItemNames(text: String, state: State): String {
    val names = state.tasks.values.filter { it.deletedAt == null && state.lists[it.listId]?.isPrivate != true }.map { it.title } +
        state.trackers.values.filter { !it.isPrivate && it.deletedAt == null }.map { it.name }
    return names.map(::words).filter { it.length >= 4 }.distinct().sortedByDescending { it.length }
        .fold(" ${words(text)} ") { out, name -> out.replace(" $name ", " item ") }.trim()
}

private class Missing(val question: String) : Exception()
private fun ask(question: String): Nothing = throw Missing(question)
private fun String.unquote() = trim().trim('“', '”', '‘', '’', '"', '\'').trim()

internal val medicalRecommendation = pattern("""\b(?:calorie|dosage|dose) (?:limit|goal|target) (?:you recommend|i should use)\b""")
private val listColors = setOf("terracotta", "blue", "moss", "purple", "rose", "teal", "slate", "olive", "amber")
private val unresolvedDetail = pattern(
    """\b(?:with (?:a |the )?(?:deadline|goal|colou?r)|due|depends? on|as (?:a |its )?(?:blocker|prerequisite|steps?)|scratch that|correction)\b|\b\d{1,2}/\d{1,2}\b"""
)

// Accept only a complete replacement of a single title. A correction must never introduce a second action.
private fun correctedCreation(text: String): String {
    val correction = pattern("""^((?:add|create|capture)(?: (?:a )?list(?: called| named)?)?) (.+?)[,.]\s*(?:scratch that,? the title is|correction:)\s*(.+?)(?:\s*\(thanks!?\))?$""")
        .matchEntire(text)?.groupValues ?: return text
    if (pattern("""\b(?:and|then|delete|remove|complete|move|undo|redo)\b""").containsMatchIn(correction[3]))
        ask("What is the final title?")
    return correction[1] + " " + correction[3]
}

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

    private fun exactTask(text: String, literal: Boolean = false): Task {
        val key = text.unquote()
        if (key.equals("it", true)) context.tasks[lastTask]?.let { return it }
        val tokens = if (literal || targetExclusion.containsMatchIn(key)) emptyList() else normalizedWords(key).sorted()
        val candidates = context.tasks.values.filter { t ->
            t.deletedAt == null && (t.title.equals(key, true) ||
                (tokens.isNotEmpty() && !targetExclusion.containsMatchIn(t.title) && normalizedWords(t.title).sorted() == tokens))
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

    private fun create(title: String, listId: String? = null, parentId: String? = null, steps: List<String> = emptyList()) {
        // Quick capture rolls invalid month/day combinations forward to the next
        // valid year. The assistant should ask before assuming an unusual leap date.
        val capture = parser.parse(title.unquote())
        if (capture.deadline?.date?.endsWith("-02-29") == true &&
            LocalDate.parse(requireNotNull(capture.deadline).date).year > context.env.today().year + 1)
            ask("Which date did you mean for February 29?")
        if (capture.title.isBlank()) ask("What should I call the task?")
        if (unresolvedDetail.containsMatchIn(capture.title)) ask("What task title and details should I use?")
        commands += capture.command(listId).copy(parentId = parentId, steps = steps)
        lastTask = "$" + commands.size
    }

    private fun newTracker(title: String, field: TrackField, color: String = "moss", goal: TrackGoal? = null) {
        val name = title.unquote()
        if (name.isBlank() || unresolvedDetail.containsMatchIn(name)) ask("What should I call the tracker?")
        if (color !in listColors || goal?.target?.isFinite() == false) ask("What tracker color and goal should I use?")
        if (context.trackers.values.any { it.name.equals(name, true) })
            ask("That tracker already exists. Should I update it or use a different name?")
        commands += SaveTracker(Tracker(name = name, fields = listOf(field), color = color, goal = goal))
    }

    // Match structured requests before the permissive task capture rule.
    private fun structuredCreation(text: String): Boolean {
        val body = pattern("""(?:add|create|capture) (.+)""").matchEntire(text)?.groupValues?.get(1) ?: return false
        fun match(regex: String) = pattern(regex).matchEntire(body)?.groupValues
        fun minutes() = TrackField("duration", "Duration", "duration", unit = "min")
        fun count(name: String, unit: String, color: String = "moss") {
            val key = unit.lowercase()
            newTracker(name, TrackField("count", key.replaceFirstChar { it.uppercase() }, "count", unit = key), color)
        }
        match("""(?:a )?minutes? tracker (?:called|named) (.+)""")?.let {
            newTracker(it[1], minutes())
            return true
        }
        match("""(?:a )?(.+) tracker that counts (\w+)(?:, thank you)?""")?.let {
            count(it[1], it[2])
            return true
        }
        match("""(?:a )?(?:(\w+) )?tracker (?:called|named) (.+) counting (\w+)""")?.let {
            count(it[2], it[3], it[1].lowercase().ifEmpty { "moss" })
            return true
        }
        match("""(.+) for minutes with a goal of (\d+) minutes per (day|week|month)""")?.let {
            newTracker(it[1], minutes(), goal = TrackGoal(it[3].lowercase(), it[2].toDouble(), "duration"))
            return true
        }
        match("""(.+) for today:\s*(.+)""")?.let {
            val tracker = context.trackers.values.singleOrNull { t -> t.name.equals(it[1].unquote(), true) }
                ?: ask("Which tracker should I log this in?")
            val field = tracker.fields.singleOrNull { f -> !f.hidden && f.type == "number" && f.unit == "ml" }
                ?: ask("What tracker field and unit should I use?")
            val total = it[2].split(pattern("""\s+and\s+""")).sumOf { part ->
                pattern("""(\d{1,8})\s*(?:ml|millilit(?:er|re)s?)""").matchEntire(part)?.groupValues?.get(1)?.toLong()
                    ?: ask("What amount should I log in milliliters?")
            }
            commands += LogEntry(tracker.id, listOf(TrackValue(field.id, total.toString())))
            return true
        }
        match("""(?:a )?template (.+?) based on (?:the )?(?:whole )?(.+) task""")?.let {
            commands += SaveTemplate(exactTask(it[2], literal = true).id, it[1].unquote())
            return true
        }
        match("""(?:a )?(?:quick capture )?preset from (?:the )?(.+) task(?: and its steps?)?""")?.let {
            commands += SavePreset(exactTask(it[1], literal = true).id)
            return true
        }
        match("""(.+?),? with (.+) as its prerequisite""")?.let {
            val from = exactTask(it[2], literal = true)
            create(it[1])
            commands += AddDependency(from.id, requireNotNull(lastTask))
            return true
        }
        match("""(?:(?:the |th |a )?task )?(.+?), listing (.+) as its steps""")?.let {
            val steps = it[2].split(pattern("""(?:,\s*|\s+and\s+)(?=["'“‘])""")).map { step -> step.unquote() }
            if (steps.size < 2 || steps.any { step -> step.isBlank() }) ask("What are the individual steps?")
            val destination = pattern("""(.+?) (?:in|to) (.+)""").matchEntire(it[1])?.groupValues
            if (destination == null) create(it[1], steps = steps)
            else create(destination[1], listId = exactList(destination[2]).id, steps = steps)
            return true
        }
        if (pattern("""\b(?:tracker|templat(?:e)?|preset|subtask|prerequisite|blocker|habit|reminder|goal)\b|^(?:a )?(?:list|step|task)\s*$""")
            .containsMatchIn(body)) ask("What should I create, and what details should I use?")
        return false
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
        match("""(?:add|create|make)(?: a)?(?: new)? list(?: called| named)? (.+?)(?: with (?:the )?colou?r (\w+))?""")?.let {
            val name = it[1].unquote()
            val color = it[2].lowercase().ifEmpty { "terracotta" }
            if (color !in listColors || unresolvedDetail.containsMatchIn(name)) ask("What list name and color should I use?")
            commands += CreateList(name, color)
            return true
        }
        match("""(?:add|create)(?: a)? (?:step|subtask) (.+) (?:to|under) (.+)""")?.let {
            create(it[1], parentId = exactTask(it[2]).id)
            return true
        }
        if (structuredCreation(text)) return true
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
            if (list != null && text.startsWith("move", true)) commands += MoveTasks(listOf(task.id), list.id)
            else {
                val due = parseDate(dest)
                val zone = context.env.zone()
                if (task.deadline?.resolved(zone) != due.resolved(zone)) commands += ScheduleTasks(listOf(task.id), due)
            }
            lastTask = task.id
            return true
        }
        match("""(?:complete|finish|check off|reopen|delete|remove|mark) (.+?)(?: as)?(?: (done|complete|incomplete))?""")?.let {
            val opening = text.startsWith("reopen", true) || it[2].equals("incomplete", true)
            val deleting = text.startsWith("delete", true) || text.startsWith("remove", true)
            if (text.startsWith("mark", true) && it[2].isEmpty()) ask("Should I mark the task complete or reopen it?")
            val raw = it[1]
            val exclusion = taskException(raw, afterAction = true)
            val selected = if (exclusion == null) raw else {
                val before = raw.take(exclusion.range.first).trimEnd()
                if (exclusion.value.lowercase() !in setOf("not", "except", "except for", "excluding", "leave out"))
                    ask("Which tasks should I change? Please list only those tasks.")
                val excluded = exactTask(raw.drop(exclusion.range.last + 1), literal = true)
                val positive = before.replaceFirst(pattern("""\s+but$"""), "").trimEnd(',')
                val included = exactTask(positive, literal = true)
                if (Tree(state.tasks).branch(included.id).any { t -> t.id == excluded.id })
                    ask("Which tasks should I change? These tasks overlap.")
                positive
            }
            val title = selected.unquote()
            val targets = if (context.tasks.values.any { t -> t.title.equals(title, true) })
                listOf(exactTask(title, literal = true))
            else selected.split(pattern("""\s+and\s+|,\s*""")).map { name -> exactTask(name, literal = deleting) }
            if (deleting) commands += DeleteTasks(targets.map { t -> t.id })
            else {
                val ids = targets.filter { t -> t.done == opening }.map { t -> t.id }
                if (ids.isNotEmpty()) {
                    val prior = commands.lastOrNull() as? CompleteTasks
                    if (prior != null && prior.done == !opening)
                        commands[commands.lastIndex] = prior.copy(ids = (prior.ids + ids).distinct())
                    else commands += CompleteTasks(ids, !opening)
                }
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

    /** "Open my Groceries list", "take me to settings", "point me to today's tasks": one screen, no changes. */
    private fun navigation(text: String): AssistantCall? {
        val verb = Regex("""^(?:open|go to|goto|take me to|point me to|show me|switch to|jump to|bring up)\s+(?:the |my )?(.+?)(?:\s+(?:tab|screen|page|view))?$""")
        val target = verb.matchEntire(words(text))?.groupValues?.get(1) ?: return null
        val today = context.env.today()
        fun plan(period: String, date: kotlinx.datetime.LocalDate? = null) =
            AssistantNavigation.call("plan", period = period, date = date?.toString().orEmpty())
        return when {
            Regex("""^(today s|todays|today) (tasks?|task list|plan|schedule|agenda)$|^tasks? for today$""").matches(target) -> plan("day", today)
            Regex("""^(tomorrow s|tomorrows|tomorrow)( (tasks?|task list|plan|schedule|agenda))?$""").matches(target) -> plan("day", today.shift(1))
            Regex("""^(this )?week( s)?( (plan|schedule|tasks))?$|^weekly plan$""").matches(target) -> plan("week", today)
            Regex("""^(this )?month( s)?( (plan|schedule|tasks))?$""").matches(target) -> plan("month", today)
            Regex("""^(plan|planner|calendar)$""").matches(target) -> AssistantNavigation.call("plan")
            target == "today" -> AssistantNavigation.call("today")
            target == "inbox" -> AssistantNavigation.call("inbox")
            Regex("""^(all )?lists$""").matches(target) -> AssistantNavigation.call("lists")
            Regex("""^(track|tracking|trackers|habits)$""").matches(target) -> AssistantNavigation.call("track")
            target == "settings" -> AssistantNavigation.call("settings")
            Regex("""^(trash|bin|recently deleted)$""").matches(target) -> AssistantNavigation.call("trash")
            Regex("""^(archive|archived( lists)?)$""").matches(target) -> AssistantNavigation.call("archive")
            target == "templates" -> AssistantNavigation.call("templates")
            target == "tags" -> AssistantNavigation.call("tags")
            Regex("""^(memory|suggestions)$""").matches(target) -> AssistantNavigation.call("memory")
            target == "search" -> AssistantNavigation.call("search")
            else -> {
                val name = target.removeSuffix(" list").removeSuffix(" tracker")
                fun exact(n: String) = words(n) == name || words(n) == target
                context.lists.values.singleOrNull { !it.isPrivate && it.deletedAt == null && exact(it.name) }
                    ?.let { AssistantNavigation.call("list", id = it.id) }
                    ?: context.trackers.values.singleOrNull { exact(it.name) }?.let { AssistantNavigation.call("tracker", id = it.id) }
                    ?: context.tasks.values.singleOrNull { it.deletedAt == null && exact(it.title) }
                        ?.let { AssistantNavigation.call("task", id = it.id) }
            }
        }
    }

    fun answer(): AssistantAnswer {
        return try {
            val text = correctedCreation(context.request.trim().trimEnd('.', '!').replaceFirst(pattern("""^please\s+"""), ""))
            if (medicalRecommendation.containsMatchIn(text))
                return noAction("refuse", "I can't give medical advice. I can help you plan, capture and track things in Daylight.")
            navigation(text)?.let { return AssistantAnswer("propose", listOf(it), false, "") }
            val bare = pattern("""\bat\s+(1[0-2]|[1-9])\b(?!:|\s*[ap]\.?m\b)""").find(text)
            if (bare != null) ask("Do you mean ${bare.groupValues[1]} AM or ${bare.groupValues[1]} PM?")
            if (pattern("""\b(evening|later|this weekend|afternoon)\b""").containsMatchIn(text)) ask("What date and time should I use?")
            val actions = text.split(pattern("""(?:[,;.]\s*|\s+)(?:(?:and|then|and then)\s+)?(?=(?:add|capture(?!\s+preset\b)|create|remind me|complete|reopen|delete|move|schedule|log|block|tag|undo|redo|check off|remove)\s+)"""))
            if (!actions.all { clause(it.trim()) }) noAction("refuse", "I can help you plan, capture and track things in Daylight.")
            else if (commands.isEmpty()) noAction("unchanged", "There’s nothing to change.")
            else AssistantAnswer("propose", commands.map { it.assistantCall() }, true, "")
        } catch (e: Missing) {
            noAction("clarify", e.question)
        }
    }
}
