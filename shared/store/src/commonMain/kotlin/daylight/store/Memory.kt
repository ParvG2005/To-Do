package daylight.store

import daylight.core.*
import kotlinx.datetime.*

internal fun State.setup(task: Task): Preset {
    val block = task.blocks.firstOrNull { it.time != null }
    val steps = Tree(tasks).childrenOf(task.id).map { it.title }
    val dependencies = edges.values.filter { it.to == task.id }.mapNotNull { link ->
        tasks[link.from]?.takeIf { it.deletedAt == null && lists[it.listId]?.isPrivate != true }?.title
    }
    return Preset(
        trackerLink = safeLink(trackLinks[task.id]),
        id = "pattern/" + keyFor(task.title), name = task.title, listId = task.listId,
        tags = task.tags, priority = task.priority, steps = steps, source = "pattern",
        durationMin = block?.durationMin, timeOfDay = block?.time ?: task.deadline?.time,
        weekdays = task.repeatRule?.weekdays ?: block?.let { listOf(LocalDate.parse(it.date).weekday()) }.orEmpty(),
        repeatRule = task.repeatRule, prerequisites = dependencies, alerts = task.presetAlerts()
    )
}

internal fun State.memoryItems(env: Environment): List<MemoryRecord> {
    fun validList(id: String?) = id == null || lists[id]?.let { it.deletedAt == null && !it.archived && !it.isPrivate } == true
    val fixed = (builtInPresets + presets.values).associateBy { keyFor(it.name) }.values
    val values = fixed.filter { validList(it.listId) }.map { memory[it.id] ?: MemoryRecord(it) } +
        memory.values.filter { it.value.source == "pattern" }
    return values.mapNotNull { record ->
        val v = record.value
        if (v.id in forgotten) return@mapNotNull null
        if (v.listId?.let { lists[it]?.isPrivate } == true) return@mapNotNull null
        val fallback = if (validList(v.listId)) v.listId else record.samples.map { it.setup.listId }.filter(::validList).mode()
        record.copy(value = v.copy(listId = fallback, trackerLink = safeLink(v.trackerLink)).prepared(env))
    }.sortedBy { it.value.name.lowercase() }
}

internal fun State.suggestions(text: String, listId: String?, env: Environment): List<Preset> {
    if (lists[listId]?.isPrivate == true) return emptyList()
    val query = normalizedWords(text)
    if (query.isEmpty()) return emptyList()
    val now = env.now()
    val local = now.toLocalDateTime(env.zone())
    return memoryItems(env).filter { it.value.source != "pattern" || it.value.seen >= 2 }
        .groupBy { keyFor(it.value.name) }.map { (_, group) ->
            group.maxBy { when (it.value.source) { "user" -> 3; "pattern" -> 2; else -> 1 } }
        }.map { it.value to it.score(query, local, listId, now.toEpochMilliseconds()) }
        .filter { it.second > 0 }.sortedWith(compareByDescending<Pair<Preset, Double>> { it.second }
            .thenBy { keyFor(it.first.name) }).take(3).map { it.first }
}

private fun MemoryRecord.updated(contributions: List<Contribution>): MemoryRecord {
    val latest = contributions.last()
    return copy(value = latest.setup.copy(seen = contributions.size, accepted = contributions.count { it.accepted },
        dismissed = value.dismissed, muted = value.muted, pinned = value.pinned, lastUsedAt = latest.at),
        samples = contributions)
}

internal fun State.learn(task: Task, acceptedId: String?, env: Environment, editing: Boolean = false) {
    if (preferences.pauseLearning || task.parentId != null || task.deletedAt != null) return
    val instant = env.now()
    val now = instant.toEpochMilliseconds()
    val local = instant.toLocalDateTime(env.zone())
    val setup = setup(task)
    val allowed = keyFor(task.title).isNotEmpty() && lists[task.listId]?.isPrivate != true
    var accepted = acceptedId != null
    val prior = memory.values.firstOrNull { r -> r.samples.any { it.taskId == task.id } }
    if (prior != null) {
        val sample = prior.samples.first { it.taskId == task.id }
        if (allowed && now - sample.at > 600000) return
        accepted = accepted || sample.accepted
        val rest = prior.samples.filterNot { it.taskId == task.id }
        if (rest.isEmpty() && (!allowed || setup.id != prior.value.id)) memory.remove(prior.value.id)
        else if (rest.isNotEmpty()) memory[prior.value.id] = prior.updated(rest)
    } else if (editing && task.createdAt < now - 600000) return
    if (!allowed) return
    forgotten.remove(setup.id)
    val patterns = memory.values.filter { it.value.source == "pattern" }
    if (patterns.size >= 500 && setup.id !in memory) {
        val victim = patterns.filterNot { it.value.pinned }.minByOrNull { it.weight(now) } ?: return
        memory.remove(victim.value.id)
    }
    val record = memory[setup.id] ?: MemoryRecord(setup)
    val sample = Contribution(task.id, task.createdAt.takeIf { it > 0 } ?: now, local.date.weekday(), local.hour, setup, accepted)
    val retained = record.samples.filterNot { it.taskId == task.id } + sample
    val updated = record.updated(retained)
    memory[setup.id] = if (accepted || editing) updated.copy(feedback = record.feedback +
        Feedback(if (editing) "edit" else "accept", now)) else updated
    if (acceptedId != null && acceptedId != setup.id) {
        val selected = memory[acceptedId] ?: (builtInPresets + presets.values).firstOrNull { it.id == acceptedId }?.let { MemoryRecord(it) }
        if (selected != null) memory[acceptedId] = selected.copy(
            value = selected.value.copy(accepted = selected.value.accepted + 1, lastUsedAt = now),
            feedback = selected.feedback + Feedback("accept", now))
    }
}

internal fun State.editMemory(command: Command, env: Environment) {
    val id = when (command) {
        is EditMemory -> command.id
        is DismissSuggestion -> command.id
        is ForgetMemory -> command.id
        else -> error("Unknown operation")
    }
    val record = memory[id] ?: MemoryRecord(requireNotNull((builtInPresets + presets.values).find { it.id == id }))
    val v = record.value
    when (command) {
        is EditMemory -> {
            command.timeOfDay?.let { LocalTime.parse(it) }
            command.listId?.let { require(lists[it]?.isPrivate == false) }
            val updated = v.copy(pinned = command.pinned ?: v.pinned,
                muted = if (command.pinned == true) false else command.muted ?: v.muted,
                dismissed = if (command.pinned == true) 0 else v.dismissed,
                name = command.name ?: v.name, listId = if ("listId" in command.clear) null else command.listId ?: v.listId,
                tags = command.tags ?: v.tags, priority = command.priority ?: v.priority,
                steps = command.steps ?: v.steps, durationMin = if ("durationMin" in command.clear) null else command.durationMin ?: v.durationMin,
                timeOfDay = if ("timeOfDay" in command.clear) null else command.timeOfDay ?: v.timeOfDay, weekdays = command.weekdays ?: v.weekdays,
                repeatRule = if ("repeatRule" in command.clear) null else command.repeatRule ?: v.repeatRule, alerts = command.alerts ?: v.alerts)
            memory[id] = record.copy(value = updated)
        }
        is DismissSuggestion -> if (!preferences.pauseLearning) memory[id] = record.copy(
            value = v.copy(dismissed = v.dismissed + 1, muted = v.dismissed >= 2),
            feedback = record.feedback + Feedback("dismiss", env.now().toEpochMilliseconds()))
        is ForgetMemory -> {
            memory.remove(id)
            presets.remove(id)
            if (v.source == "built-in") forgotten.add(id)
        }
        else -> Unit
    }
}
