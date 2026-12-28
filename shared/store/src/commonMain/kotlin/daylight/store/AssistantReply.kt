package daylight.store

import daylight.core.*

/** What the app checks in a reply before showing it. The model can mix up which list a task is in, or read a
 * task as already moved when its time differs; the store knows both for certain. */
internal class AssistantReply(private val scope: AssistantContext) {
    private val state = scope.state
    private val env = scope.env
    private val said = scope.said.joinToString(" . ")

    /** A question or an answer, with "which one?" rewritten so every choice can be told apart. */
    fun text(outcome: String, message: String): String =
        (if (outcome == "clarify") alike(message)?.let(::which) else null) ?: named(message)

    /** The tasks a "which one?" question is about: two or more with one title that the user or the question named. */
    private fun alike(message: String): List<Task>? {
        val query = words(message)
        if (!asksWhich.containsMatchIn(query) || otherQuestion.containsMatchIn(query)) return null
        val groups = scope.tasks.values.filter { it.deletedAt == null }.groupBy { words(it.title) }.values.filter { it.size > 1 }
        val group = groups.firstOrNull { named(message, it.first().title) }
            ?: groups.filter { asksPlace.containsMatchIn(query) && named(said, it.first().title) }.maxByOrNull { it.first().title.length }
            ?: return null
        val open = group.filter { !it.done }
        return if (open.size > 1 && !reopening.containsMatchIn(words(said))) open else group
    }

    fun which(tasks: List<Task>): String {
        fun place(t: Task) = t.parentId?.let { state.tasks[it] }?.let { "under “${it.title}”" }
            ?: "in ${state.lists[t.listId]?.name ?: "Inbox"}"
        fun date(t: Task) = if (t.repeatRule != null) "that repeats" else t.deadline?.let { "due " + state.said(it, env, " at ") } ?: "with no date"
        val places = tasks.map(::place)
        val labels = when {
            places.distinct().size == tasks.size -> places
            places.distinct().size == 1 -> tasks.map(::date)
            // Only the tasks that share a place need a date as well.
            else -> tasks.map { t -> if (places.count { it == place(t) } == 1) place(t) else place(t) + " " + date(t) }
        }.distinct()
        val title = tasks.first().title
        if (labels.size == 1) return "You have ${tasks.size} tasks called “$title” that look the same. Rename one so I can tell them apart."
        val shown = labels.take(if (labels.size > 4) 3 else 4).map { "the one $it" } +
            (if (labels.size > 4) listOf("one of the other ${labels.size - 3}") else emptyList())
        return "Which “$title” do you mean: " + shown.dropLast(1).joinToString(", ") + " or " + shown.last() + "?"
    }

    /** IDs mean nothing to the user: each becomes the name of its item. */
    private fun named(message: String) = quotedId.replace(message) { m ->
        val id = m.groupValues[1].lowercase()
        (scope.tasks[id]?.title ?: scope.lists[id]?.name ?: scope.trackers[id]?.name)?.let { "“$it”" } ?: "that item"
    }

    /** What the user asked for when the reply wrongly says it is already so. [command] is null when there is more to ask. */
    class Correction(val text: String, val command: Command?)

    /** Null when the claim is true, or when the app can't tell. */
    fun correction(message: String): Correction? {
        val claim = words(message)
        if (!alreadyClaim.containsMatchIn(claim)) return null
        val asked = words(said)
        setting(claim, asked)?.let { return it }
        val named = scope.tasks.values.filter { it.deletedAt == null && named(said, it.title) }
        val task = (named.filter { "“${it.title}”" in message }.ifEmpty { named }).singleOrNull()?.takeIf { it.repeatRule == null } ?: return null
        val name = "“${task.title}”"
        val wrong = when {
            doneClaim.containsMatchIn(claim) ->
                if (task.done) return null else Correction("$name is still open.", CompleteTasks(listOf(task.id), true))
            priorityClaim.containsMatchIn(claim) -> {
                val level = priorityClaim.find(claim)!!.groupValues[1]
                if (task.priority == level) return null
                Correction(if (task.priority == "none") "$name has no priority yet." else "$name is ${task.priority} priority now.",
                    EditTask(task.id, priority = level))
            }
            dueClaim.containsMatchIn(claim) -> {
                val due = requestedDue(task)
                val now = task.deadline
                if (now == null) Correction("$name has no date yet.", due?.let { ScheduleTasks(listOf(task.id), it) })
                else if (due == null || same(due, now)) return null
                else Correction("$name is due ${state.said(now, env, " at ")}.", ScheduleTasks(listOf(task.id), due))
            }
            else -> return null
        }
        // The claim covers only one of several things asked for, so a card for it alone would drop the rest.
        val rest = " $asked ".replace(" ${words(task.title)} ", " ")
        return if (several.containsMatchIn(rest)) Correction(wrong.text, null) else wrong
    }

    private fun setting(claim: String, asked: String): Correction? {
        val settings = state.preferences
        weekClaim.find(claim)?.let { m ->
            val day = weekdays.indexOf(m.groupValues[1]) + 1
            val now = settings.firstWeekday.takeIf { it > 0 } ?: env.systemFirstWeekday()
            return if (day == now) null else Correction("The week starts on ${weekdays[now - 1].replaceFirstChar { it.uppercase() }} now.", Settings(firstWeekday = day))
        }
        if (!themeClaim.containsMatchIn(claim)) return null
        val theme = Regex("\\b(dark|light)\\b").findAll(asked).map { it.value }.distinct().singleOrNull() ?: return null
        return if (settings.appearance == theme) null else Correction("The app isn’t using the $theme theme yet.", Settings(appearance = theme))
    }

    /** The date asked for, read only from the part of the request that names the task: "move X to tomorrow 6 pm,
     * I'll be leaving by 8" asks for 6 pm. */
    private fun requestedDue(task: Task): Deadline? {
        val parser = DateParser(env)
        fun due(text: String) = runCatching { parser.parse(AssistantDates.english(text, env.today())).deadline }.getOrNull()
        val parts = scope.said.flatMap { it.split(clause) }
        val title = Regex(Regex.escape(task.title), RegexOption.IGNORE_CASE)
        return parts.filter { title.containsMatchIn(it) }.mapNotNull { due(title.replace(it, "Task")) }.lastOrNull()
            ?: if (scope.said.size > 1) due("Task ${scope.request}") else null
    }
    /** A request with no time ("move it to Friday") is met by any time that day. */
    private fun same(asked: Deadline, now: Deadline): Boolean {
        val zone = env.zone()
        return if (asked.time == null) asked.date == now.localDate(zone).toString()
        else now.time != null && asked.resolved(zone).epochMillis == now.resolved(zone).epochMillis
    }

    private companion object {
        val asksWhich = Regex("""\b(which|(do|did) you mean)\b""")
        // "Which list should I use?" asks where something goes; "I can't find…" asks about something else.
        val otherQuestion = Regex("""\b(should i|can t find|couldn t find|cannot find)\b""")
        val asksPlace = Regex("""\bwhich (list|task|one)\b""")
        val reopening = Regex("""\b(reopen|uncheck|untick|un tick|un check)\b""")
        val quotedId = Regex("[“\"]?([0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})[”\"]?")
        val alreadyClaim = Regex("""\balready\b""")
        val doneClaim = Regex("""\balready (been )?(marked )?(as )?(complete|completed|done|finished|ticked|checked)\b""")
        val priorityClaim = Regex("""\b(high|medium|low) priority\b""")
        val dueClaim = Regex("""\balready (due|scheduled)\b|\bdeadline is already\b|\balready has (this|that) (time|date)\b""")
        val weekdays = listOf("sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday")
        val weekClaim = Regex("""\bweek already starts on (${weekdays.joinToString("|")})\b""")
        val themeClaim = Regex("""\b(theme|appearance|(dark|light) mode)\b""")
        val several = Regex("""\b(and|also|then|plus|aur|phir)\b""")
        val clause = Regex("""[,;!?]\s+|\.\s+|\s[-–—]\s""")
    }
}
