package daylight.store

import daylight.core.*
import kotlinx.datetime.*
import kotlinx.serialization.Serializable

@Serializable internal data class AssistantCard(
    val title: String, val meta: String = "", val glyph: String = "edit",
    val destructive: Boolean = false, val items: List<String> = emptyList()
)

/** The open tasks that completing something with [command] would skip past. */
internal fun State.waitingOn(command: Command, env: Environment): List<String> = when (command) {
    is CompleteTasks -> SeriesChanges(this, env).waitingOn(command)
    is EditOccurrence -> if (command.status != "done") emptyList() else
        SeriesChanges(this, env).waitingOn(CompleteTasks(listOf(command.id), true, occurrenceId = command.occurrenceId))
    else -> emptyList()
}
/** Names up to three of them; a private one is counted but never named. */
internal fun State.stillOpen(ids: List<String>): String {
    val names = ids.mapNotNull { tasks[it] }.filter { lists[it.listId]?.isPrivate != true }.map { it.title }.take(3)
    val rest = ids.size - names.size
    val more = if (rest == 0) null else if (names.isEmpty()) "$rest ${if (rest == 1) "task" else "tasks"}" else "$rest more"
    return "Complete anyway? Still open: " + (names + listOfNotNull(more)).joinToString(", ")
}

private fun State.saidClock(value: String): String {
    if (preferences.timeFormat == "24") return value
    val hour = value.take(2).toInt()
    val minutes = if (value.takeLast(2) == "00") "" else ":" + value.takeLast(2)
    return "${(hour + 11) % 12 + 1}$minutes ${if (hour >= 12) "PM" else "AM"}"
}
/** "Fri 18 Dec, 6 PM", in the user's clock format; the zone only when it isn't theirs. */
internal fun State.said(d: Deadline, env: Environment, beforeTime: String = ", "): String {
    val day = LocalDate.parse(d.date)
    val weekday = day.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() }
    val month = day.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }
    val zone = d.zone?.takeIf { it != env.zone().id }?.let { " $it" }.orEmpty()
    return "$weekday ${day.dayOfMonth} $month" + (d.time?.let { beforeTime + saidClock(it) + zone } ?: "")
}

internal fun State.assistantCard(command: Command, env: Environment): AssistantCard {
    fun label(id: String) = tasks[id]?.title ?: lists[id]?.name ?: trackers[id]?.name
        ?: templates[id]?.name ?: ranges[id]?.name ?: memory[id]?.value?.name ?: presets[id]?.name
        ?: trackEntries[id]?.let { trackers[it.trackerId]?.name } ?: "Item"
    fun clock(value: String) = saidClock(value)
    fun date(d: Deadline) = said(d, env)
    fun reminder(a: Alert): String {
        a.epochMillis?.let {
            val zone = a.zone?.let { name -> TimeZone.of(name) } ?: env.zone()
            val local = Instant.fromEpochMilliseconds(it).toLocalDateTime(zone)
            return date(Deadline(local.date.toString(), local.time.toString().take(5), zone.id))
        }
        if (a.daysBefore > 0) return "${a.daysBefore} days before" + (a.time?.let { " at " + clock(it) } ?: "")
        if (a.offsetMin != 0) return "${kotlin.math.abs(a.offsetMin)} min " +
            (if (a.offsetMin < 0) "before " else "after ") + a.anchor
        return a.time?.let(::clock) ?: "At ${a.anchor}"
    }
    fun batch(verb: String, ids: List<String>, meta: String, glyph: String, destructive: Boolean = false) =
        AssistantCard("$verb · " + if (ids.size == 1) label(ids.single()) else "${ids.size} tasks",
            meta, glyph, destructive, if (ids.size > 1) ids.map(::label) else emptyList())
    fun rule(r: RepeatRule) = r.frequency.replaceFirstChar { it.uppercase() } + " from " + r.startDate +
        if (r.times.isEmpty()) "" else " · " + r.times.joinToString { clock(it) }
    fun deleted(title: String, meta: String = "", items: List<String> = emptyList()) =
        AssistantCard("Delete · $title", meta, "trash", true, items)

    return when (val c = command) {
        is CreateTask -> AssistantCard("New task · ${c.title}", listOfNotNull(
            (c.parentId ?: c.listId)?.let(::label), c.deadline?.let(::date),
            c.block?.let { "${date(it.start())} · ${it.durationMin} min" },
            c.repeatRule?.let(::rule), c.priority.takeUnless { it == "none" }?.let { "$it priority" },
            c.tags.takeIf { it.isNotEmpty() }?.joinToString { "#$it" },
            c.notes.takeIf { it.isNotBlank() }, c.alerts?.joinToString { reminder(it) }
        ).joinToString(" · "), "plus", items = c.steps)
        is EditTask -> AssistantCard("Edit · ${label(c.id)}", listOfNotNull(
            c.title, c.priority?.let { "$it priority" }, c.notes?.ifBlank { "Clear notes" },
            c.tags?.joinToString { "#$it" }?.ifEmpty { "Clear tags" }, c.links?.joinToString()?.ifEmpty { "Clear links" },
            if (c.clearDeadline) "Remove deadline" else c.deadline?.let(::date)
        ).joinToString(" · "), destructive = c.clearDeadline)
        is ScheduleTasks -> {
            val before = c.ids.singleOrNull()?.let { tasks[it]?.deadline }
            val meta = listOfNotNull(before?.let(::date), c.deadline?.let(::date) ?: "No deadline").joinToString(" → ")
            batch(if (before != null) "Move" else "Schedule", c.ids, meta, "calendar", c.deadline == null)
        }
        is ScheduleBlocks -> batch("Block time", c.ids, "${date(c.block.start())} · ${c.block.durationMin} min", "clock")
        is EditBlock -> AssistantCard("Move block · ${label(c.id)}", "${date(c.block.start())} · ${c.block.durationMin} min", "clock")
        is DeleteBlock -> deleted("Work block", label(c.id))
        is MoveTasks -> batch("Move", c.ids, (c.parentId ?: c.listId)?.let(::label) ?: "Inbox", "arrow")
        is CompleteTasks -> {
            val tree = Tree(tasks)
            val children = c.ids.flatMap { tree.branch(it) }.map { it.id }.distinct()
            batch(if (c.done) "Complete" else "Reopen", children, "", "checkmark",
                c.overrideBlocked || c.done && children.any { it !in c.ids && tasks[it]?.done == false })
        }
        is DeleteTasks -> {
            val tree = Tree(tasks)
            val all = c.ids.flatMap { tree.branch(it) }.distinctBy { it.id }
            val noun = if (all.size == 1) "task" else "tasks"
            val completed = if (all.all { it.done }) "completed " else ""
            val owner = all.map { it.listId }.distinct().singleOrNull()
            deleted("${all.size} $completed$noun", owner?.let(::label).orEmpty(), all.map { it.title })
        }
        is TagTasks -> batch("Tag", c.ids, c.tags.joinToString { "#$it" }, "tag")
        is CreateList -> AssistantCard("New list · ${c.name}", glyph = "list")
        is EditList -> AssistantCard("Edit list · ${label(c.id)}", listOfNotNull(c.name, c.color, c.icon,
            c.index?.let { "Position ${it + 1}" }, c.archived?.let { if (it) "Archive" else "Unarchive" }
        ).joinToString(" · "), "list", c.archived == true)
        is DeleteList -> deleted(label(c.id), "List and tasks", tasks.values.filter { it.listId == c.id && it.deletedAt == null }.map { it.title })
        is Restore -> AssistantCard("Restore · ${label(c.id)}", "Recently Deleted", "undo", items = c.moreIds.map(::label))
        is SetRepeat -> AssistantCard("Repeat · ${label(c.id)}", c.repeatRule?.let(::rule) ?: "Stop repeating", "calendar", c.repeatRule == null)
        is PauseSeries -> AssistantCard((if (c.paused) "Pause" else "Resume") + " · " + label(c.id), "Repeating task", "calendar")
        is EditOccurrence -> AssistantCard("${c.status.replaceFirstChar { it.uppercase() }} · ${label(c.id)}",
            c.occurrenceId.substringAfter('@') + (c.start?.let { " → " + date(it) } ?: ""), "calendar",
            c.status == "canceled" || c.overrideBlocked)
        is SaveAlert -> AssistantCard("Reminder · ${label(c.id)}", reminder(c.alert), "bell")
        is DeleteAlert -> deleted("Reminder", label(c.id))
        // Turning the ready alert off is undoable and loses nothing, like pausing a series.
        is SetReady -> AssistantCard("Ready alert · ${label(c.id)}", if (c.enabled) "On" else "Off", "bell")
        is SetAlertDefaults -> AssistantCard("Change reminder defaults", "Settings", "bell")
        is SaveTemplate -> AssistantCard("Save template · ${c.name ?: label(c.id)}", label(c.id), "list")
        is ApplyTemplate -> AssistantCard("Use template · ${label(c.id)}", c.listId?.let(::label) ?: "Inbox", "plus")
        is DeleteTemplate -> deleted("Template", label(c.id))
        is RenameTemplate -> AssistantCard("Rename template · ${label(c.id)}", c.name)
        is SavePreset -> AssistantCard("Save preset · ${label(c.id)}")
        is RenameTag -> AssistantCard("Rename tag · #${c.name}", "#${c.newName}", "tag")
        is DeleteTag -> deleted("Tag", "#${c.name}")
        is AddDependency -> AssistantCard("Wait for · ${label(c.from)}", label(c.to), "arrow")
        is RemoveDependency -> AssistantCard("Remove dependency · ${label(c.from)}", label(c.to), "arrow", true)
        is SaveRange -> AssistantCard("Save range · ${c.name}", c.rollingDays?.let { "$it days" } ?: "${c.start} – ${c.end}", "calendar")
        is DeleteRange -> deleted("Range", label(c.id))
        is EditMemory -> AssistantCard("Edit suggestion · ${label(c.id)}", c.name ?: "Smart suggestions")
        is DismissSuggestion -> AssistantCard("Dismiss · ${label(c.id)}", "Smart suggestions")
        is SaveTracker -> AssistantCard("Save tracker · ${c.tracker.name}", c.tracker.fields.joinToString { it.name }, "tracker")
        is DeleteTracker -> deleted("Tracker", label(c.id))
        is LogEntry -> AssistantCard("Log · ${label(c.trackerId)}",
            if (c.quick) "Quick log" else trackers[c.trackerId].entrySummary(c.values), "tracker")
        is DeleteEntry -> deleted("Entry", label(c.id))
        is LinkTracker -> AssistantCard("Tracker · ${label(c.taskId)}", c.trackerId?.let(::label) ?: "Unlink", "tracker", c.trackerId == null)
        is ExcuseDays -> AssistantCard("Excuse days", "${c.start} – ${c.end}", "tracker")
        is RemoveExcuse -> AssistantCard("Remove excused days", excuses[c.id]?.start.orEmpty(), "tracker", true)
        is Settings -> AssistantCard("Update settings", listOfNotNull(c.appearance, c.firstWeekday?.let { "First weekday $it" },
            c.timeFormat, c.lockDelay?.let { "Lock after $it seconds" }, c.pauseLearning?.let { if (it) "Pause learning" else "Resume learning" },
            c.capacity?.let { "Daily capacity" }).joinToString(" · "))
        Undo -> AssistantCard("Undo", "Previous change", "undo")
        Redo -> AssistantCard("Redo", "Previous change", "redo")
        is DeleteAll, is DeleteNow, is ImportHealth, is ForgetAll, is ForgetMemory -> error("Unavailable command")
    }
}

/** Plain-words entry values with units, e.g. "2 glasses" or "Weight 70 kg · Mood Good". */
internal fun Tracker?.entrySummary(values: List<TrackValue>): String = values.joinToString(" · ") { v ->
    val field = this?.fields?.find { it.id == v.fieldId }
    val text = when {
        field == null -> v.value
        field.type in setOf("single", "multi") -> v.choices.mapNotNull { id -> field.options.find { it.id == id }?.name }
            .ifEmpty { listOf(v.value) }.joinToString()
        field.unit.isNotBlank() -> v.value + " " + if (field.unit == "glasses" && v.value == "1") "glass" else field.unit
        else -> v.value
    }
    if (values.size > 1 && field != null) "${field.name} $text" else text
}

/** Names what an undo or redo puts back, from the records its journal touches. */
internal fun historySummary(redo: Boolean, keys: List<String>, vararg states: State): String {
    fun name(s: State, kind: String, id: String): String? = when (kind) {
        "task" -> s.tasks[id]?.title
        "list" -> s.lists[id]?.name
        "tracker" -> s.trackers[id]?.name
        "entry" -> s.trackEntries[id]?.let { s.trackers[it.trackerId]?.name?.let { n -> "$n entry" } }
        "template" -> s.templates[id]?.name
        "preset" -> s.presets[id]?.name
        "range" -> s.ranges[id]?.name
        "memory" -> s.memory[id]?.value?.name
        "edge" -> s.edges[id]?.let { s.tasks[it.from]?.title }
        "occurrence" -> s.tasks[id.substringBefore('@')]?.title
        "trackLink" -> s.tasks[id]?.title
        "settings" -> "Settings"
        else -> null
    }
    val names = keys.mapNotNull { key ->
        val kind = key.substringBefore(':')
        val id = key.substringAfter(':', "")
        states.firstNotNullOfOrNull { name(it, kind, id) }
    }.distinct()
    val what = when (names.size) {
        0 -> return "Previous change"
        1 -> names.single()
        else -> "${names.first()} + ${names.size - 1} more"
    }
    return (if (redo) "Reapply · " else "Revert · ") + what
}
