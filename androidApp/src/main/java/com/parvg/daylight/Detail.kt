package com.parvg.daylight

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.parvg.daylight.alerts.DaylightAlerts
import com.parvg.daylight.track.TrackLinkEditor
import daylight.core.*
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailScreen(model: Planner, id: String) {
    val task = model.item(id)
    if (task == null) {
        Column {
            Header("Task", model::back)
            Text("This task is no longer available.", Modifier.padding(20.dp))
        }
        return
    }
    val folder = model.folder(task.listId)
    val readOnly = folder?.archived == true
    val rootId = task.nextOccurrenceId?.substringBefore('@') ?: id
    var chosen by rememberSaveable(id) {
        mutableStateOf(model.nextId?.takeIf { it.startsWith(rootId + "@") })
    }
    LaunchedEffect(id) { model.nextId = null }
    // The page that is open already goes to the date it is asked for, as by a reminder.
    LaunchedEffect(model.nextId) {
        val next = model.nextId?.takeIf { model.route == "task/$id" && it.startsWith("$rootId@") } ?: return@LaunchedEffect
        chosen = next
        model.nextId = null
    }
    val occurrenceId = chosen ?: task.nextOccurrenceId
    val occurrence = remember(occurrenceId, model.state) {
        occurrenceId?.let { model.store.occurrence(rootId, it) }
    }
    val parentSeries = rootId != id
    val completed = when {
        occurrence == null -> task.done
        parentSeries -> id in occurrence.completedSteps
        else -> occurrence.status == "done"
    }
    val rule = task.repeatRule
    val children = model.children(id)
    var dialog by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var title by rememberSaveable(id, task.title) { mutableStateOf(task.title) }
    var notes by rememberSaveable(id, task.notes) { mutableStateOf(task.notes) }
    var tags by rememberSaveable(id, task.tags) { mutableStateOf(task.tags.joinToString(", ")) }
    var links by rememberSaveable(id, task.links) { mutableStateOf(task.links.joinToString("\n")) }
    fun changed() = title != task.title || notes != task.notes || tags != task.tags.joinToString(", ") ||
        links != task.links.joinToString("\n")
    fun save(): Boolean {
        if (!changed() || readOnly) return true
        if (title.isBlank()) { model.error = "Enter a task title."; return false }
        val destinations = links.lines().map(String::trim).filter(String::isNotBlank).distinct()
        val labels = tags.split(',', '\n').map { it.trim().removePrefix("#").trim() }.filter(String::isNotBlank).distinct()
        val ok = model.send(EditTask(id, title = title.trim(), notes = notes, tags = labels, links = destinations),
            "Task updated")
        if (ok) {
            title = title.trim()
            tags = labels.joinToString(", ")
            links = destinations.joinToString("\n")
        }
        return ok
    }
    fun close() {
        // Leaving with the title cleared keeps the old title and saves the rest.
        if (title.isBlank()) title = task.title
        if (save()) model.back()
    }
    fun sheet(route: String) { if (save()) model.sheet(route) }
    fun delete() {
        model.ask("Delete task?", "The task and its steps will stay in Recently Deleted for 30 days.", "Delete") {
            if (model.send(DeleteTasks(listOf(id)), "Task deleted")) model.back()
        }
    }
    fun move() {
        if (!save()) return
        model.selection = setOf(id)
        model.sheet("move")
    }
    BackHandler(changed() && model.modal == null) { close() }
    Column(Modifier.fillMaxSize()) {
        Header(folder?.name ?: "Inbox", ::close) {
            if (!readOnly) {
                TextButton(::close) { Text("Done") }
                Menu(options = buildList {
                    add("Move" to { move() })
                    add("Save as template" to { if (save()) dialog = "template" })
                    add("Save as preset" to { if (save()) model.send(SavePreset(id), "Preset saved"); Unit })
                    add("Delete task" to { if (rule != null && occurrence != null) dialog = "remove" else delete() })
                    addAll(model.history())
                })
            }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            if (!readOnly) WayBack(model, model.parents(task))
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = {
                    if (save()) model.toggle(listOf(id), !completed, occurrence?.id)
                }, enabled = !readOnly) {
                    Icon(when {
                        completed -> Icons.Rounded.CheckCircle
                        task.blockedBy.isNotEmpty() -> Icons.Rounded.Link
                        task.completed > 0 -> Icons.Rounded.RemoveCircleOutline
                        else -> Icons.Rounded.RadioButtonUnchecked
                    }, if (completed) "Reopen task" else "Complete task", Modifier.iconSize(30.dp),
                        tint = if (completed) colors.tertiary else colors.primary)
                }
                BasicTextField(title, { title = it }, Modifier.weight(1f).heightIn(min = 48.dp)
                    .padding(vertical = 8.dp).semantics { contentDescription = "Task title" }, readOnly = readOnly,
                    textStyle = type.headlineMedium.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary))
            }
            Strip {
                if (!readOnly) Chip(folder?.name ?: "Inbox", onClick = ::move)
                task.tags.forEach { tag -> Text("#$tag", style = type.bodyMedium, color = colors.secondary) }
                if (rule != null) Text("↻ Repeats", style = type.labelLarge, color = plum)
                if (task.blockedBy.isNotEmpty()) Text("Waits on ${task.blockedBy.size}", style = type.labelLarge)
            }
            if (readOnly) {
                Panel {
                    Text("Archived list · Read only", Modifier.padding(16.dp))
                    if (notes.isNotEmpty()) Text(notes, Modifier.padding(16.dp))
                    links.lines().filter { it.isNotBlank() }.forEach { Text(it, Modifier.padding(16.dp)) }
                    children.forEach { child -> Line(child.title) { model.open("task/" + child.id) } }
                }
                return@Column
            }
            if (task.reopenedPrerequisite) Text("A prerequisite was reopened.", color = colors.secondary)
            if (task.warning) Text("Scheduled before a prerequisite finishes.", color = colors.secondary)
            if (!completed) {
                val running = model.session?.takeIf { it.taskId == id }
                Panel { Line(if (running == null) "Start focus" else "Focus is running", icon = Icons.Rounded.Timer) {
                    // A step of a repeating task has no date of its own.
                    if (save()) model.focusOn(FocusStart(id, occurrence?.id?.takeIf { !parentSeries && rule != null }, minutes = task.estimateMin))
                } }
            }
            if (!parentSeries) {
                Section("Schedule")
                Panel {
                    val repeatRoute = "repeat/$id" + (occurrence?.id?.let { "/$it" } ?: "")
                    Line("Repeat", rule?.let(::describeRule) ?: "Never", Icons.Rounded.Repeat) { sheet(repeatRoute) }
                    if (rule != null) {
                        if (rule.times.isNotEmpty()) Line("Time", rule.times.joinToString { model.time(it) }) { sheet(repeatRoute) }
                        Line("Ends", rule.until ?: rule.count?.let { "After $it" } ?: "Never") { sheet(repeatRoute) }
                        Line("Time zone", rule.zone ?: "Device local") { sheet(repeatRoute) }
                        if (occurrence != null) Text("Occurrence · " + model.due(occurrence.start),
                            Modifier.padding(horizontal = 14.dp, vertical = 10.dp), style = type.bodySmall, color = colors.secondary)
                    }
                    HorizontalDivider(color = colors.outlineVariant)
                    // The date on screen of a repeat has its own deadline.
                    val date = occurrence?.id?.takeIf { rule != null }
                    val state = remember(id, date, model.state, model.now) { model.deadline(id, date) }
                    val due = state?.deadline
                    Line("Deadline", due?.let(model::deadlineLabel) ?: "None", Icons.Rounded.Flag) {
                        sheet("deadline/$id" + date?.let { "/$it" }.orEmpty())
                    }
                    if (state?.overdue == true || state?.dueSoon == true) Text(if (state.overdue) "Overdue" else "Due soon",
                        Modifier.padding(start = 44.dp, end = 14.dp, bottom = 8.dp), style = type.labelLarge,
                        color = if (state.overdue) colors.error else colors.onSurface)
                    fun addWork() { model.selectedDate = occurrence?.start?.date?.let(LocalDate::parse) ?: model.today; sheet("schedule/$id") }
                    val blocks = occurrence?.blocks ?: task.blocks
                    if (blocks.isEmpty()) Line(WORK_ON_IT, "None", Icons.Rounded.Schedule, onClick = ::addWork)
                    blocks.forEach { block ->
                        Line(WORK_ON_IT, model.workLabel(block), Icons.Rounded.Schedule) {
                            sheet("schedule/$id/${block.id}/${occurrence?.id.orEmpty()}")
                        }
                    }
                    if (blocks.isNotEmpty()) {
                        if (blocks.any { model.endsLate(it, due) }) Text(model.lateNote(due), Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                            style = type.bodySmall, color = colors.secondary)
                        TextButton(::addWork) { Text("+ Add more work time") }
                    }
                    val planned = blocks.filter { it.time != null }.sumOf { it.durationMin }
                    Line("Length", task.estimateMin?.let(::duration) ?: if (planned > 0) "${duration(planned)} planned" else "Not set", Icons.Rounded.HourglassEmpty) { if (save()) dialog = "length" }
                }
            }
            DetailAlerts(model, task, occurrence?.start?.date?.takeIf { rule != null }) { sheet("alerts/$id") }
            if (rule != null) {
                Section("This occurrence")
                Panel {
                    val paused = rule.pauses.any { it.end == null }
                    if (occurrence?.active == true && !paused) {
                        Line("Skip this one", icon = Icons.Rounded.SkipNext) {
                            if (save() && model.send(EditOccurrence(id, occurrence.id, "skipped"), "Occurrence skipped")) chosen = null
                        }
                        Line("Postpone to…", icon = Icons.Rounded.Event) { sheet("postpone/$id/${occurrence.id}") }
                    }
                    Line(if (paused) "Resume series" else "Pause series", icon = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause) {
                        if (save() && model.send(PauseSeries(id, !paused), if (paused) "Series resumed" else "Series paused"))
                            chosen = null
                    }
                }
            }
            Section("Priority")
            Strip {
                listOf("none", "low", "medium", "high").forEach { value ->
                    Chip(value.replaceFirstChar(Char::uppercase), value == task.priority) {
                        if (value != task.priority) model.send(EditTask(id, priority = value), "Priority changed")
                    }
                }
            }
            Section("Steps", if (children.isNotEmpty()) "${task.completed} of ${task.total}" else null)
            Panel {
                // A project can have hundreds of steps, so they come in parts.
                var shown by rememberSaveable(id) { mutableIntStateOf(AT_ONCE) }
                children.take(shown).forEach { step ->
                    key(step.id) {
                        TaskRow(model, if (occurrence == null) step else step.copy(
                            done = step.id in occurrence.completedSteps, nextOccurrenceId = occurrence.id))
                    }
                }
                if (children.size > shown) TextButton({ shown += AT_ONCE }) { Text("Show ${minOf(AT_ONCE, children.size - shown)} more") }
                FlowRow {
                    TextButton({ sheet("addStep/$id") }) { Text("+ Add step") }
                    if (children.isNotEmpty()) TextButton({ if (save()) model.open("project/$id") }) { Text("Open project") }
                }
            }
            Dependencies(model, task, onAdd = { if (save()) dialog = it })
            TrackLinkEditor(model, id)
            Section("Notes")
            Panel {
                DetailInput("Add notes", notes, 3) { notes = it }
                HorizontalDivider(color = colors.outlineVariant)
                DetailInput("Tags, separated by commas", tags) { tags = it }
                HorizontalDivider(color = colors.outlineVariant)
                DetailInput("Links, one per line", links) { links = it }
                val uriHandler = LocalUriHandler.current
                links.lines().map { it.trim() }.filter { it.startsWith("https://") || it.startsWith("http://") }
                    .distinct().forEach { url ->
                        Line(url, icon = Icons.Rounded.OpenInNew) {
                            runCatching { uriHandler.openUri(url) }.onFailure { model.error = "Unable to open this link." }
                        }
                    }
            }
            val events = task.history.map { entry ->
                entry.at to when { !entry.done -> "Reopened"; entry.overrideBlocked -> "Completed with open prerequisites"
                    else -> "Completed" }
            } + (task.deadlineHistory + occurrence?.deadlineHistory?.takeIf { rule != null }.orEmpty()).distinct().map { it.at to model.movedDeadline(it) }
            if (events.isNotEmpty()) {
                Section("History")
                Panel {
                    events.sortedByDescending { it.first }.forEach { (at, label) ->
                        val date = Instant.ofEpochMilli(at).atZone(model.now.zone)
                        val dateLabel = date.format(DateTimeFormatter.ofPattern("d MMM yyyy")) + " · " +
                            model.time(date.toLocalTime().withSecond(0).withNano(0).toString())
                        Column(Modifier.padding(14.dp)) {
                            Text(label, style = type.bodyMedium)
                            Text(dateLabel, color = colors.secondary, style = type.bodySmall)
                        }
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
    val dismiss = { dialog = null }
    when (dialog) {
        "template" -> Prompt("Save as template", title.trim(), close = dismiss) {
            model.taskToTemplate(id, it)
        }
        "length" -> LengthDialog(model, task, dismiss)
        "from", "to" -> DependencyPicker(model, task, dialog == "from", dismiss)
        "remove" -> if (occurrence != null && rule != null) {
            AlertDialog(onDismissRequest = dismiss, title = { Text("Delete recurring task?") },
                text = {
                    Column {
                        Line("This occurrence") {
                            dismiss()
                            if (model.send(EditOccurrence(id, occurrence.id, "canceled"), "Occurrence deleted")) chosen = null
                        }
                        Line("This and future occurrences") {
                            dismiss()
                            val boundary = LocalDate.parse(occurrence.original.date).minusDays(1)
                            if (boundary < LocalDate.parse(rule.startDate)) delete()
                            else if (model.send(SetRepeat(id, rule.copy(count = null, until = boundary.toString()), occurrence.id, "future"),
                                "Series ended")) chosen = null
                        }
                        Line("Entire series", alert = true) { dismiss(); delete() }
                    }
                }, confirmButton = { TextButton(dismiss) { Text("Cancel") } })
        }
    }
}

private fun Planner.movedDeadline(move: DeadlineMove): String {
    val from = move.from?.let { due(it, near = false) }
    val to = move.to?.let { due(it, near = false) }
    val dates = when (move.scope) { "future" -> " for this and future dates"; "all" -> " for all dates"; else -> "" }
    return when {
        to == null -> "Deadline removed$dates, was $from"
        from == null -> "Deadline set to $to$dates"
        else -> "Deadline changed from $from to $to$dates"
    }
}

private fun describeRule(rule: RepeatRule): String {
    val unit = when (rule.frequency) { "daily" -> "day"; "weekly" -> "week"; "monthly" -> "month"; else -> "year" }
    val days = rule.weekdays.joinToString(", ") {
        DayOfWeek.of(if (it == 1) 7 else it - 1).getDisplayName(TextStyle.SHORT, Locale.getDefault())
    }
    return when {
        rule.pauses.any { it.end == null } -> "Paused"
        unit == "week" && rule.interval == 1 && days.isNotBlank() -> "Every $days"
        rule.interval == 1 -> "Every $unit"
        else -> "Every ${rule.interval} ${unit}s"
    }
}

@Composable
private fun DetailInput(label: String, value: String, lines: Int = 1, update: (String) -> Unit) {
    BasicTextField(value, update, Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(14.dp)
        .semantics { contentDescription = label }, minLines = lines, textStyle = type.bodyLarge.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary), decorationBox = { input ->
            Box {
                if (value.isEmpty()) Text(label, style = type.bodyLarge, color = colors.secondary)
                input()
            }
        })
}

/** [day] is the date of a repeat that is on screen. */
@Composable
private fun DetailAlerts(model: Planner, task: Task, day: String?, edit: () -> Unit) {
    val delivery by DaylightAlerts.state.collectAsStateWithLifecycle()
    Section("Alerts")
    Panel {
        task.alerts.filterNot { it.kind == "ready-to-start" }.forEach { alert ->
            val label = when {
                alert.epochMillis != null -> {
                    val value = Instant.ofEpochMilli(requireNotNull(alert.epochMillis)).atZone(model.now.zone)
                    value.format(DateTimeFormatter.ofPattern("EEE d MMM")) + " · " + model.time(value.toLocalTime().toString())
                }
                alert.daysBefore > 0 -> "${alert.daysBefore} d before" + (alert.time?.let { " · " + model.time(it) } ?: "")
                alert.time != null -> model.time(requireNotNull(alert.time)) + " on the day"
                alert.offsetMin < 0 -> "${-alert.offsetMin} min before " + if (alert.anchor == "deadline") "deadline" else "start"
                alert.offsetMin > 0 -> "${alert.offsetMin} min after " + if (alert.anchor == "deadline") "deadline" else "start"
                alert.anchor == "deadline" -> "At deadline"
                else -> "At start"
            }
            val channel = if (alert.anchor == "deadline" && model.state.settings.alertDefaults.urgent) "urgent" else "task"
            val reason = remember(delivery, alert.id, task.id, channel, day) {
                DaylightAlerts.reason(model.app, task.id, alert.id, channel, day)
            }
            Line(label, reason, if (reason == null) Icons.Rounded.Notifications else Icons.Rounded.NotificationsOff, onClick = edit)
            HorizontalDivider(color = colors.outlineVariant)
        }
        TextButton(edit) { Text("+ Add alert") }
    }
}

/** Said as in the new task sheet. */
private fun linkTitle(incoming: Boolean) = if (incoming) "Add a task to wait on" else "Add a task this blocks"

@Composable
private fun Dependencies(model: Planner, task: Task, onAdd: (String) -> Unit) {
    val before = model.state.dependencies.filter { it.to == task.id }
    val after = model.state.dependencies.filter { it.from == task.id }
    for ((key, links) in listOf("from" to before, "to" to after)) {
        val incoming = key == "from"
        Section(if (incoming) "Waits on" else "Blocks", links.size.toString())
        Panel {
            links.forEach { edge ->
                val other = if (incoming) edge.from else edge.to
                val linked = model.item(other)
                Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (linked == null) Icons.Rounded.Lock else if (linked.done) Icons.Rounded.CheckCircle else Icons.Rounded.Link,
                        null, Modifier.iconSize(18.dp), tint = colors.secondary)
                    Text(linked?.title ?: "Private task", Modifier.weight(1f).clickable {
                        if (linked == null) model.unlock { model.open("task/$other") } else model.open("task/$other")
                    }.heightIn(min = 48.dp).padding(12.dp), style = type.bodyMedium)
                    Action(Icons.Rounded.Close, "Remove dependency") {
                        fun remove() { model.send(RemoveDependency(edge.from, edge.to), "Dependency removed") }
                        if (linked == null) model.unlock { remove() } else remove()
                    }
                }
            }
            TextButton({ onAdd(key) }) { Text("+ " + linkTitle(incoming)) }
            if (incoming && (before.isNotEmpty() || task.readyToStart)) {
                HorizontalDivider(color = colors.outlineVariant)
                Row(Modifier.fillMaxWidth().clickable { model.send(SetReady(task.id, !task.readyToStart), "Alert updated") }
                    .padding(horizontal = 14.dp, vertical = 8.dp).heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Ready to start alert", Modifier.weight(1f), style = type.bodyMedium)
                    Switch(task.readyToStart, null)
                }
            }
        }
    }
}

@Composable
private fun DependencyPicker(model: Planner, task: Task, incoming: Boolean, close: () -> Unit) {
    val open = remember(model.state, task.id) {
        val tree = Tree(model.state.tasks.associateBy { it.id })
        val edges = model.state.dependencies
        model.visible.filter { item ->
            item.id != task.id && !tree.related(item.id, task.id) &&
                edges.none { (it.from == item.id && it.to == task.id) || (it.to == item.id && it.from == task.id) }
        }.mapTo(hashSetOf()) { it.id }
    }
    TaskPicker(model, linkTitle(incoming), { it.id in open }, close) { other ->
        if (model.send(if (incoming) AddDependency(other, task.id) else AddDependency(task.id, other), "Dependency added")) close()
    }
}

/** Finds one task by its title among those that [fits], or one of the [steps] of a template. */
@Composable
internal fun TaskPicker(model: Planner, title: String, fits: (Task) -> Boolean, close: () -> Unit, steps: List<Task>? = null, pick: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val available = remember(model.state, query, title, steps) {
        (steps ?: model.visible).filter { it.title.contains(query.trim(), true) && fits(it) }.sortedBy { it.title.lowercase() }
    }
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(query, { query = it }, label = { Text(if (steps == null) "Search tasks" else "Search steps") }, singleLine = true)
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (available.isEmpty()) Text(if (steps == null) "No matching tasks" else "No matching steps", Modifier.padding(vertical = 12.dp),
                        color = colors.secondary)
                    available.forEach { item ->
                        Line(item.title, if (steps == null) model.folder(item.listId)?.name ?: "Inbox" else null) { pick(item.id) }
                    }
                }
            }
        }, confirmButton = { TextButton(close) { Text("Cancel") } })
}
