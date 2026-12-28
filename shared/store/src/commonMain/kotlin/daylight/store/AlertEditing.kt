package daylight.store

import daylight.core.*
import kotlinx.datetime.*
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalUuidApi::class)
private fun alertId() = Uuid.random().toString()

private fun Task.withAlerts(values: List<Alert>) = copy(alerts = values,
    readyToStart = values.any { it.kind == "ready-to-start" })

internal fun State.seriesFor(task: Task): Task? =
    generateSequence(task) { tasks[it.parentId] }.firstOrNull { it.repeatRule != null }

private fun State.resolveAlert(task: Task, input: Alert): Alert {
    input.validateDefinition()
    val owner = seriesFor(task)
    val block = if (input.anchor == "block") {
        val blocks = (owner ?: task).blocks
        requireNotNull(if (input.blockId == null) blocks.firstOrNull() else blocks.find { it.id == input.blockId }) {
            "Choose a work block"
        }
    } else null
    if (input.anchor == "deadline") require((owner ?: task).deadline != null) { "Choose a deadline" }
    if (input.anchor == "occurrence") require(owner != null) { "Choose a repeat rule" }
    if (input.anchor == "none") require(owner == null || task.id == owner.id) { "A step repeats with its task. Set the repeat on the task instead." }
    return input.copy(id = input.id.ifEmpty { alertId() }, blockId = block?.id)
}

internal fun State.setAlert(task: Task, input: Alert) {
    val value = resolveAlert(task, input).copy(isDefault = false)
    val values = task.alerts.toMutableList()
    if (input.id.isEmpty()) values.add(value) else {
        val index = values.indexOfFirst { it.id == input.id && it.kind == "normal" }
        require(index >= 0) { "Unknown alert" }
        values[index] = value
    }
    // An explicit alert replaces the default on the same anchor; defaults never stack (04).
    if (value.anchor != "none") values.removeAll { it.isDefault && it.id != value.id && it.anchor == value.anchor && it.blockId == value.blockId }
    require(values.map { it.copy(id = "", isDefault = false) }.distinct().size == values.size) { "That reminder is already set." }
    tasks[task.id] = task.withAlerts(values)
}

internal fun State.deleteAlert(task: Task, id: String) {
    require(task.alerts.any { it.id == id }) { "Unknown alert" }
    tasks[task.id] = task.withAlerts(task.alerts.filterNot { it.id == id })
}

internal fun State.setReady(task: Task, enabled: Boolean) {
    if (task.readyToStart == enabled) return
    val regular = task.alerts.filterNot { it.kind == "ready-to-start" }
    tasks[task.id] = task.withAlerts(if (enabled) regular + Alert(id = alertId(), kind = "ready-to-start") else regular)
}

internal fun Task.presetAlerts() = alerts.filter { it.anchor != "none" }.map {
    it.copy(id = "", blockId = null, anchor = if (blocks.isNotEmpty()) "block" else "deadline")
}.distinct()

internal fun Task.copyAlertIds(original: Task, days: Int, zone: TimeZone): Task {
    val ids = original.blocks.zip(blocks).associate { (old, new) -> old.id to new.id }
    return withAlerts(original.alerts.map { alert ->
        val at = alert.epochMillis?.let {
            val local = Instant.fromEpochMilliseconds(it).toLocalDateTime(alert.zone?.let(TimeZone::of) ?: zone)
            local.date.plus(days, DateTimeUnit.DAY).atTime(local.time).toInstant(zone).toEpochMilliseconds()
        }
        alert.copy(id = alertId(), blockId = ids[alert.blockId], epochMillis = at,
            zone = if (at != null) zone.id else alert.zone)
    })
}

/** Only newly added anchors receive defaults. Removing an alert sticks through later edits. [chosen] holds the
 * reminders picked for each new task. */
internal fun State.updateAlertAnchors(before: Map<String, Task>, command: Command?, chosen: Map<String, List<Alert>>) {
    val defaults = preferences.alertDefaults
    for ((id, task) in tasks.toMap()) {
        val old = before[id]
        if (task == old || task.deletedAt != null || (old == null && command is ApplyTemplate)) continue
        val owner = seriesFor(task) ?: task
        val values = task.alerts.filter {
            when (it.anchor) {
                "block" -> owner.blocks.any { b -> b.id == it.blockId }
                "deadline" -> owner.deadline != null
                "occurrence" -> owner.repeatRule != null
                else -> true
            }
        }.toMutableList()
        val custom = chosen[task.id]
        if (custom != null) for (input in custom) values += resolveAlert(task, input.copy(id = ""))
        // Adding a repeat rule converts standalone reminders to occurrence-start alerts by the 01 rule (04).
        val rule = task.repeatRule
        if (rule != null && old != null && old.repeatRule == null) {
            val zone = TimeZone.currentSystemDefault()
            for (i in values.indices) {
                val a = values[i]
                val at = a.epochMillis
                if (a.anchor != "none" || a.kind != "normal" || at == null) continue
                val clock = Instant.fromEpochMilliseconds(at).toLocalDateTime(a.zone?.let(TimeZone::of) ?: zone).time
                val first = rule.times.firstOrNull()?.let(LocalTime::parse)
                values[i] = if (first != null) Alert(a.id, "occurrence", offsetMin = (clock.toSecondOfDay() - first.toSecondOfDay()) / 60)
                    else Alert(a.id, "occurrence", time = clock.toString().take(5))
            }
        }
        // An empty list is a choice of no reminder, not a missing one.
        if (custom == null || custom.isNotEmpty()) {
            val due = task.deadline
            if (due != null && old?.deadline == null && values.none { it.anchor == "deadline" }) {
                if (due.time == null) defaults.dateTime?.let { values += Alert(alertId(), "deadline", time = it, isDefault = true) }
                else defaults.timedMin?.let { values += Alert(alertId(), "deadline", offsetMin = it, isDefault = true) }
            }
            for (block in task.blocks) {
                if (old?.blocks?.any { it.id == block.id } == true || values.any { it.blockId == block.id }) continue
                if (block.time == null) defaults.allDayTime?.let { values += Alert(alertId(), "block", block.id, time = it, isDefault = true) }
                else defaults.blockMin?.let { values += Alert(alertId(), "block", block.id, offsetMin = it, isDefault = true) }
            }
            // A recurring time of day with no deadline or block alerts at each occurrence start (04).
            if (rule != null && rule.times.isNotEmpty() && old?.repeatRule?.times.isNullOrEmpty() &&
                task.deadline == null && task.blocks.isEmpty() && values.none { it.anchor == "occurrence" }) {
                defaults.recurringMin?.let { values += Alert(alertId(), "occurrence", offsetMin = it, isDefault = true) }
            }
        }
        if (values != task.alerts) tasks[id] = task.withAlerts(values)
    }
}
