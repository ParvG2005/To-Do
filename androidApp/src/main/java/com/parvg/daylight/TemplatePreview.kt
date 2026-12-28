package com.parvg.daylight

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import daylight.core.*
import daylight.store.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.time.Instant

// One template before it is added: its dates, where it goes and every step. Nothing is saved until "Add".

/** What the page shows for one [TemplateUse]. [problem] says why there is no preview. [unlocked]: read while Private was open. */
internal class TemplateView(val entry: TemplateEntry?, val preview: TemplatePreview?, val problem: String?, val unlocked: Boolean) {
    val steps = preview?.let(::nested).orEmpty()
}
/** A step and how deep it sits. [under]: how many steps are below it. */
internal class StepRow(val step: TemplateStep, val depth: Int, val under: Int)

/** The steps in reading order, each above its own. The main task comes first. */
private fun nested(preview: TemplatePreview): List<StepRow> {
    val children = preview.steps.groupBy { it.parentId }
    val rows = mutableListOf<Pair<TemplateStep, Int>>()
    val next = ArrayDeque(preview.steps.take(1).map { it to 0 })
    while (next.isNotEmpty()) {
        val (step, depth) = next.removeLast()
        rows += step to depth
        children[step.id].orEmpty().asReversed().forEach { next.addLast(it to depth + 1) }
    }
    return rows.mapIndexed { i, (step, depth) ->
        var end = i + 1
        while (end < rows.size && rows[end].second > depth) end++
        StepRow(step, depth, end - i - 1)
    }
}
/** What is left when the [skipped] steps go: one of them hides everything below it. */
private fun List<StepRow>.without(skipped: Set<String>): List<StepRow> {
    var hidden = Int.MAX_VALUE
    return filter { row ->
        if (row.depth <= hidden) hidden = Int.MAX_VALUE
        (hidden == Int.MAX_VALUE).also { if (it && row.step.id in skipped) hidden = row.depth }
    }
}

/** Reads the store, so call it off the main thread. */
internal fun Planner.templateView(use: TemplateUse): TemplateView {
    val unlocked = state.unlocked
    fun parts(reply: String) = codec.parseToJsonElement(reply).jsonObject
    fun JsonObject.problem() = this["error"]?.jsonPrimitive?.contentOrNull
    val known = parts(store.readTemplate(use.id))
    val entry = known["entry"]?.let { codec.decodeFromJsonElement(TemplateEntry.serializer(), it) }
        ?: return TemplateView(null, null, known.problem(), unlocked)
    val reply = parts(store.previewTemplate(codec.encodeToString(use)))
    val preview = if (reply["ok"]?.jsonPrimitive?.booleanOrNull != true) null
        else codec.decodeFromJsonElement(TemplatePreview.serializer(), JsonObject(reply - setOf("ok", "error")))
    return TemplateView(entry, preview, reply.problem(), unlocked)
}

/** Adds a template as one change with one Undo and opens the new task. A second copy is asked about first. */
private fun Planner.addTemplate(use: TemplateUse, name: String, done: () -> Unit) {
    var reply = JsonObject(emptyMap())
    val saved = save("“$name” added") { store -> store.addFromTemplate(codec.encodeToString(use)).also { reply = codec.parseToJsonElement(it).jsonObject } }
    if (saved) { done(); open("task/" + reply.getValue("id").jsonPrimitive.content) }
    else if (reply["addedAt"] != null) {
        val question = error.orEmpty()
        error = null
        ask(question, "The copy you have stays as it is.", "Add another copy") { addTemplate(use.copy(again = true), name, done) }
    }
}

/** One statement about a step, with its symbol. */
private class StepFact(val icon: ImageVector, val text: String, val strong: Boolean = false)

private fun Planner.moment(at: Long): String = Instant.ofEpochMilli(at).atZone(now.zone).let {
    due(Deadline(it.toLocalDate().toString(), it.toLocalTime().toString().take(5), epochMillis = at), true)
}
private fun Planner.overlapLine(overlap: TemplateOverlap) = "Overlaps " + (if (overlap.taskId == null) "private work" else overlap.title) +
    ", " + due(overlap.start, true) + if (overlap.times > 1) ", and on ${overlap.times - 1} more " + (if (overlap.times == 2) "day" else "days") else ""

/** When the step happens: "Every day from Mon 28 Dec 7 PM · 1h · until Sun 14 Feb", "Fri 9 Jan · due Mon 12 Jan". */
private fun Planner.whenText(step: TemplateStep) = whenText(step.blocks, step.repeatRule, step.deadline)
internal fun Planner.whenText(blocks: List<WorkBlock>, rule: RepeatRule?, deadline: Deadline?, named: (Deadline, Boolean) -> String = ::due): String {
    val block = blocks.firstOrNull()
    val length = block?.let { if (it.time != null) duration(it.durationMin) else if (it.days > 1) "${it.days} days" else null }
    val dates = if (rule == null) blocks.map { named(it.start(), false) } else listOf(
        captureRule(rule) + (if (rule.skipWeekends) " except weekends" else "") + " from " + named(block?.start() ?: Deadline(rule.startDate), true))
    return (dates + listOfNotNull(length, rule?.until?.let { "until " + named(Deadline(it), true) },
        deadline?.let { (if (dates.isEmpty()) "Due " else "due ") + named(it, true) })).joinToString(" · ")
}
private fun Planner.facts(step: TemplateStep, titles: Map<String, String>) = buildList {
    if (step.past) add(StepFact(Icons.Rounded.History, "In the past", true))
    step.overlaps.forEach { add(StepFact(Icons.Rounded.FilterNone, overlapLine(it), true)) }
    if (step.waitsOn.isNotEmpty()) add(StepFact(Icons.Rounded.Link, "Waits for " + step.waitsOn.mapNotNull(titles::get).joinToString(", ")))
    if (step.unlinked.isNotEmpty()) add(StepFact(Icons.Rounded.LinkOff, "No longer waits for " + step.unlinked.joinToString(", ")))
    if (step.reminders.isNotEmpty()) add(StepFact(Icons.Rounded.Notifications, "Reminds " + moment(step.reminders.first()) +
        if (step.reminders.size > 1) " and ${step.reminders.size - 1} more" else ""))
}

@Composable internal fun TemplateScreen(model: Planner, id: String, provided: TemplateView? = null) {
    var start by rememberSaveable { mutableStateOf<String?>(null) }
    var deadline by rememberSaveable { mutableStateOf<String?>(null) }
    var listId by rememberSaveable { mutableStateOf<String?>(null) }
    var skipped by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    // Whether each list of warnings is open. Until it is tapped, a short one is.
    var pastOpen by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var overlapsOpen by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var added by remember { mutableStateOf<String?>(null) }
    OnRelock(model) { renaming = false; if (listId != null && model.folder(listId)?.isPrivate != false) listId = null }
    val use = TemplateUse(id, start, deadline, listId, skipped)
    val latest by produceState(provided, use, model.state, model.today) {
        if (provided == null) value = withContext(Dispatchers.Default) { model.templateView(use) }
    }
    // What was read while Private was open is not shown once it is locked.
    val view = latest?.takeIf { !it.unlocked || model.state.unlocked }
    val entry = view?.entry
    if (view == null || entry == null) {
        Column {
            Header("Template", model::back)
            if (view != null) {
                val locked = !model.state.unlocked && model.lists.any { it.isPrivate }
                Text(if (locked) "This template is no longer available, or it is Private." else "This template is no longer available.",
                    Modifier.padding(horizontal = 20.dp, vertical = 10.dp))
                if (locked) TextButton({ model.unlock() }, Modifier.padding(horizontal = 8.dp)) { Text("Unlock") }
            }
        }
        return
    }
    val preview = view.preview
    val out = skipped.toSet()
    val rows = remember(view, out) { view.steps.without(out) }
    val kept = rows.filter { it.step.id !in out }
    val titles = remember(view) { view.steps.associate { it.step.id to it.step.title } }
    Column(Modifier.fillMaxSize()) {
        Header(entry.name, model::back) { Menu("Template options", templateOptions(model, entry, { renaming = true }, model::back)) }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
            item("about") {
                Column(Modifier.padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (entry.summary.isNotBlank()) Text(entry.summary, style = type.bodyLarge)
                    if (entry.customised) ChangedMark()
                    if (entry.updated) Text("Daylight has a newer version of this template. Reset it to get the new steps.", style = type.bodySmall, color = colors.secondary)
                    entry.addedAt?.let { Fact(Icons.Rounded.Check, "Already added on ${dayMonth(it, model)}", colors.secondary) }
                }
            }
            item("place") {
                Panel {
                    if (preview != null) TemplateDates(model, entry, preview, view.steps.first().step.deadline != null) { from, to -> start = from; deadline = to }
                    TemplateList(model, entry, listId, preview?.listName) { listId = it }
                }
            }
            if (preview == null) {
                item("problem") { Text(view.problem.orEmpty(), Modifier.padding(vertical = 14.dp), color = colors.error) }
                return@LazyColumn
            }
            val past = kept.map { it.step }.filter { it.past }
            val busy = kept.map { it.step }.filter { it.overlaps.isNotEmpty() }
            fun count(steps: List<TemplateStep>, one: String, many: String) = if (steps.size == 1) "1 step $one" else "${steps.size} steps $many"
            warning(model, Icons.Rounded.History, count(past, "is in the past", "are in the past"), past, pastOpen, { pastOpen = it }) { listOf(model.whenText(it)) }
            warning(model, Icons.Rounded.FilterNone, count(busy, "overlaps other work", "overlap other work"), busy, overlapsOpen, { overlapsOpen = it }) {
                it.overlaps.map(model::overlapLine)
            }
            val all = view.steps.size - 1
            item("steps") { Section("Steps", if (kept.size - 1 == all) "$all" else "${kept.size - 1} of $all") }
            itemsIndexed(rows, { _, row -> "step/" + row.step.id }, { _, _ -> "step" }) { i, row ->
                PanelRow(i, rows.size) {
                    val on = row.step.id !in out
                    TemplateStepLine(model, entry, row, on, titles, rows.first().step.tags) {
                        skipped = ArrayList(if (on) skipped + row.step.id else skipped - row.step.id)
                    }
                }
            }
        }
        if (preview != null) {
            HorizontalDivider(color = colors.outlineVariant)
            Box(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                Primary(if (kept.size == 1) "Add task" else "Add " + stepCount(kept.size)) {
                    // The key is used once, so the second tap of a double tap does nothing.
                    if (added != preview.key) model.addTemplate(use.copy(key = preview.key), entry.name) { added = preview.key }
                }
            }
        }
    }
    if (renaming) TemplateNamePrompt(model, entry) { renaming = false }
}

/** The first and the last day. Choosing one moves the other: a template keeps its length. */
@Composable private fun TemplateDates(model: Planner, entry: TemplateEntry, preview: TemplatePreview, ends: Boolean, choose: (String?, String?) -> Unit) {
    if (preview.steps.all { it.deadline == null && it.blocks.isEmpty() && it.repeatRule == null }) return
    val first: @Composable () -> Unit = { DateChoice(model, "Start", preview.start) { choose(it, null) } }
    val last: @Composable () -> Unit = { DateChoice(model, if (ends) "Deadline" else "Last day", preview.deadline) { choose(null, it) } }
    val rows = if (!ends && entry.days == 0) listOf(first) else if (preview.byDeadline) listOf(last, first) else listOf(first, last)
    rows.forEach { row -> row(); HorizontalDivider(color = colors.outlineVariant) }
}
@Composable private fun DateChoice(model: Planner, label: String, date: String, choose: (String) -> Unit) =
    Line(label, model.due(Deadline(date)), Icons.Rounded.CalendarToday, onClick = datePicker(model, date, choose))

/** Where the work goes. A Private template keeps to its own list unless another one is chosen. */
@Composable private fun TemplateList(model: Planner, entry: TemplateEntry, chosen: String?, name: String?, choose: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    OnRelock(model) { open = false; naming = false }
    Box {
        Line("List", name ?: "Choose a list", Icons.AutoMirrored.Rounded.List) { open = true }
        DropdownMenu(open, { open = false }, containerColor = colors.surface) {
            @Composable fun Choice(label: String, icon: ImageVector, on: Boolean, pick: () -> Unit) = DropdownMenuItem({ Text(label) }, { open = false; pick() },
                leadingIcon = { Icon(icon, null, tint = colors.secondary) }, trailingIcon = { if (on) Icon(Icons.Rounded.Check, "Chosen", tint = colors.primary) })
            if (!entry.isPrivate) Choice("Inbox", Icons.Rounded.Inbox, chosen == null) { choose(null) }
            model.lists.forEach { list ->
                val locked = list.isPrivate && !model.state.unlocked
                Choice(if (locked) "Private" else list.name, if (list.isPrivate) Icons.Rounded.Lock else Icons.AutoMirrored.Rounded.List, chosen == list.id) {
                    if (list.isPrivate) model.unlock { choose(list.id) } else choose(list.id)
                }
            }
            Choice("New list", Icons.Rounded.Add, false) { naming = true }
        }
    }
    if (naming) Prompt("New list", submit = "Create", close = { naming = false }) { if (model.send(CreateList(it, "blue"), "List created")) choose(model.lastId) }
}

/** The steps something is wrong with, under a heading that opens and closes them. */
private fun LazyListScope.warning(model: Planner, icon: ImageVector, title: String, steps: List<TemplateStep>, choice: Boolean?,
                                  change: (Boolean) -> Unit, lines: (TemplateStep) -> List<String>) {
    if (steps.isEmpty()) return
    val open = choice ?: (steps.size <= 3)
    val count = if (open) steps.size + 1 else 1
    item(icon.name, "warning") {
        Box(Modifier.padding(top = 10.dp)) {
            PanelRow(0, count) {
                Row(Modifier.fillMaxWidth().expander(open) { change(!open) }.heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, null, Modifier.iconSize(20.dp), tint = colors.onSurface)
                    Text(title, Modifier.weight(1f), style = type.titleMedium)
                    Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.iconSize(), tint = colors.secondary)
                }
            }
        }
    }
    if (open) itemsIndexed(steps, { _, step -> icon.name + "/" + step.id }, { _, _ -> "warned" }) { i, step ->
        PanelRow(i + 1, count) {
            Column(Modifier.fillMaxWidth().padding(start = 44.dp, end = 14.dp, top = 8.dp, bottom = 8.dp).semantics(mergeDescendants = true) {}) {
                Text(step.title, style = type.bodyLarge)
                lines(step).forEach { Text(it, Modifier.spoken(it), style = type.bodySmall, color = colors.secondary) }
            }
        }
    }
}

@Composable private fun TemplateStepLine(model: Planner, entry: TemplateEntry, row: StepRow, on: Boolean, titles: Map<String, String>, common: List<String>, toggle: () -> Unit) {
    val step = row.step
    val main = row.depth == 0
    Row((if (main) Modifier else Modifier.toggleable(on, role = Role.Checkbox) { toggle() }.semantics { stateDescription = (if (on) "Included" else "Left out") + ", Level ${row.depth}" })
        .fillMaxWidth().heightIn(min = 52.dp).padding(start = ((row.depth - 1).coerceIn(0, 3) * 20).dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) {
            if (main) Icon(entry.symbol, "Main task", Modifier.iconSize(22.dp), tint = colors.secondary) else Checkbox(on, null)
        }
        Column(Modifier.weight(1f).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(step.title, style = if (main || row.under > 0) type.titleMedium else type.bodyLarge, color = if (on) colors.onSurface else colors.secondary)
            if (!on) {
                if (row.under > 0) Text(stepCount(row.under + 1) + " left out", style = type.bodySmall, color = colors.secondary)
                return@Column
            }
            val about = listOf(model.whenText(step), if (step.priority == "none") "" else step.priority.replaceFirstChar { it.uppercase() } + " priority",
                (if (main) step.tags else step.tags - common.toSet()).joinToString(" ") { "#$it" }).filter { it.isNotEmpty() }.joinToString(" · ")
            if (about.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (step.repeatRule != null) Icon(Icons.Rounded.Repeat, null, Modifier.padding(top = 2.dp).iconSize(14.dp), tint = plum)
                Text(about, Modifier.spoken(about), style = type.bodySmall, color = colors.secondary)
            }
            model.facts(step, titles).forEach { Fact(it.icon, it.text, if (it.strong) colors.onSurface else colors.secondary) }
        }
    }
}
