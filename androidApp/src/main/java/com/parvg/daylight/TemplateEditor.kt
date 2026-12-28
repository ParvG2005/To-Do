package com.parvg.daylight

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatIndentDecrease
import androidx.compose.material.icons.automirrored.rounded.FormatIndentIncrease
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import daylight.core.*
import daylight.store.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.math.abs

// Changes a template: its name, its steps, and every field of a step with the rows of New task. Nothing is saved
// until "Save", which is one change with one Undo. Tasks that were added from the template stay as they are.

/** In place of an id, an empty template that has not been saved yet. */
internal const val NEW_TEMPLATE = "new"

// ---- Moving steps. The main task is the first row, on level 0, and never moves.

/** Moves the row [at] and everything under it to before the row [to], on the level [depth]. */
private fun List<NewStep>.placed(at: Int, to: Int, depth: Int): List<NewStep> {
    val end = branchEnd(at)
    val branch = subList(at, end).map { it.copy(depth = it.depth - this[at].depth + depth) }
    return if (to <= at) take(to) + branch + subList(to, at) + drop(end) else take(at) + subList(end, to) + branch + drop(to)
}
/** Drops the row [at] on the row [on]: next to it, on the side it came to, or [into] it as its last step. */
internal fun List<NewStep>.dropped(at: Int, on: Int, into: Boolean): List<NewStep> = when {
    at == 0 || on in at until branchEnd(at) -> this
    on == 0 -> placed(at, 1, 1)
    into -> placed(at, branchEnd(on), this[on].depth + 1)
    else -> placed(at, if (on > at) branchEnd(on) else on, this[on].depth)
}
/** The next step on the same level, which [at] can move past. */
private fun List<NewStep>.below(at: Int): Int? = branchEnd(at).takeIf { it < size && this[it].depth == this[at].depth }
/** The step this one sits under. */
private fun List<NewStep>.parent(at: Int): Int? = (at - 1 downTo 0).firstOrNull { this[it].depth < this[at].depth }

// ---- The draft

private val Task.days get() = listOfNotNull(deadline?.date, repeatRule?.startDate, repeatRule?.until) + blocks.map { it.date }
/** The task with all its dates [by] days later. */
private fun Task.later(by: Long, zone: ZoneId): Task {
    fun day(date: String) = LocalDate.parse(date).plusDays(by).toString()
    return copy(deadline = deadline?.let { it.copy(date = day(it.date), epochMillis = null) },
        blocks = blocks.map { it.copy(date = day(it.date), epochMillis = null) },
        repeatRule = repeatRule?.let { rule -> rule.copy(startDate = day(rule.startDate), until = rule.until?.let(::day)) },
        alerts = alerts.map { alert -> alert.copy(epochMillis = alert.epochMillis?.let {
            Instant.ofEpochMilli(it).atZone(alert.zone?.let(ZoneId::of) ?: zone).plusDays(by).toInstant().toEpochMilli()
        }) })
}

/** An open template with its unsaved changes. It is shown as if it were added today, so its first day is [dayOne]. */
internal class TemplateDraft(private val model: Planner, val source: Template, val isPrivate: Boolean) {
    private class Body(val tasks: Map<String, Task>, val links: List<Dependency>)
    private val zone = model.now.zone
    val dayOne: LocalDate = model.today
    private val ahead = ChronoUnit.DAYS.between(LocalDate.parse((source.tasks.flatMap { it.days } + source.anchor).min()), dayOne)
    private val names = source.tasks.associate { it.id to it.title }

    var name by mutableStateOf(source.name)
    var summary by mutableStateOf(source.summary.orEmpty())
    var steps by mutableStateOf(outline(source.tasks))
        private set
    private var body by mutableStateOf(Body(source.tasks.associate { it.id to it.later(ahead, zone) }, source.dependencies))
    /** The step whose fields are open, and those fields. */
    var form by mutableStateOf<Creation?>(null)
        private set
    /** The step that was just added, until its name has the cursor. */
    var newest by mutableStateOf<String?>(null)
    val open get() = form?.route

    /** The steps in reading order, each above its own. The main task comes first. */
    private fun outline(tasks: List<Task>): List<NewStep> {
        val children = tasks.drop(1).groupBy { it.parentId }
        val rows = mutableListOf<NewStep>()
        val next = ArrayDeque(tasks.take(1).map { NewStep(it.id, it.title, 0) })
        while (next.isNotEmpty()) {
            val row = next.removeLast()
            rows += row
            children[row.key].orEmpty().asReversed().forEach { next.addLast(NewStep(it.id, it.title, row.depth + 1)) }
        }
        return rows
    }

    // ---- The fields of the open step

    /** The reminder as a chip offers it: without what only this one step knows. */
    private fun plain(alert: Alert, blocks: List<WorkBlock>) =
        alert.copy(id = "", blockId = alert.blockId?.takeIf { it != blocks.firstOrNull()?.id }, isDefault = false)
    private fun fields(id: String): NewTask {
        val task = body.tasks.getValue(id)
        return NewTask(notes = task.notes, tags = task.tags.joinToString(", "), links = task.links.joinToString("\n"), priority = task.priority,
            due = task.deadline, work = task.blocks.firstOrNull(), more = task.blocks.drop(1), rule = task.repeatRule,
            alerts = task.alerts.filter { it.kind == "normal" }.map { plain(it, task.blocks) },
            waitsOn = body.links.filter { it.to == id }.map { it.from }, holdsUp = body.links.filter { it.from == id }.map { it.to })
    }
    /** The steps with what the open fields say now. Fields that were only looked at leave their step as it was. */
    private fun current(): Body {
        val form = form ?: return body
        val id = form.route
        val now = form.task.copy(open = emptyList())
        if (id !in body.tasks || now == fields(id)) return body
        val old = body.tasks.getValue(id)
        val read = form.reading
        val alerts = now.alerts.orEmpty().mapNotNull { chosen ->
            val alert = old.alerts.find { it.kind == "normal" && plain(it, old.blocks) == chosen } ?: chosen
            // One for a block of the repeating task above stays with that block.
            if (chosen.blockId != null) alert
            // Its work time can have been cleared and set again. The store then ties it to the new one.
            else read.fit(alert)?.let { if (it.anchor == "block" && it.blockId == read.work?.id) it else it.copy(blockId = null) }
        }
        val task = old.copy(notes = now.notes.trim(), tags = now.allTags, links = now.allLinks, priority = now.priority, deadline = read.due,
            blocks = listOfNotNull(read.work) + now.more, repeatRule = read.rule,
            alerts = alerts.distinct() + old.alerts.filter { it.kind != "normal" })
        val wanted = now.waitsOn.map { it to id } + now.holdsUp.map { id to it }
        val links = body.links.filter { (it.from != id && it.to != id) || (it.from to it.to) in wanted }
        return Body(body.tasks + (id to task), links + wanted.filter { pair -> links.none { (it.from to it.to) == pair } }.map { (from, to) -> Dependency(from, to) })
    }
    /** Shows the fields of one step, or of none. Only one is open at a time. */
    fun open(id: String?) {
        body = current()
        form = id?.let { Creation(model, it, null, fields(it), false, StepScene(model, dayOne, ::plan, { other, before ->
            if (before) mayLink(other, it) else mayLink(it, other)
        })) }
    }
    /** Null for a step that was just removed, which its row can still ask for once. */
    fun task(id: String): Task? = body.tasks[id]
    val links get() = body.links

    /** Every step as a task in its place, with the names as they are typed. */
    private fun plan(): List<Task> {
        val tasks = body.tasks
        return steps.mapIndexed { i, row -> tasks.getValue(row.key).copy(title = row.title, parentId = steps.parent(i)?.let { steps[it].key }) }
    }
    private fun mayLink(from: String, to: String) =
        runCatching { Tree(plan().associateBy { it.id }).checkDependency(from, to, current().links) }.isSuccess

    /** A step that was moved inside one it waits on, or around one, can't be saved. Opens the inner one, which is
     * the one to move out again, and says which two they are. */
    fun tangle(): String? {
        val plan = plan().associateBy { it.id }
        val tree = Tree(plan)
        val link = current().links.firstOrNull { tree.related(it.from, it.to) } ?: return null
        open(listOf(link.from, link.to).maxBy { id -> steps.first { it.key == id }.depth })
        return "“${plan.getValue(link.to).title}” waits for “${plan.getValue(link.from).title}”. A task can’t wait on its own steps, or a step on its own task."
    }

    // ---- The steps

    fun rename(id: String, title: String) { steps = steps.map { if (it.key == id) it.copy(title = title) else it } }
    fun arrange(next: List<NewStep>) { steps = next }
    /** Adds a step after the row [at] with everything under it, or [inside] it as its last one, and opens it. */
    fun add(at: Int, inside: Boolean) {
        val step = NewStep(UUID.randomUUID().toString(), depth = steps[at].depth + if (inside) 1 else 0)
        steps = steps.toMutableList().apply { add(steps.branchEnd(at), step) }
        body = Body(body.tasks + (step.key to Task(step.key, "")), body.links)
        open(step.key)
        newest = step.key
    }
    fun remove(at: Int) {
        val gone = steps.subList(at, steps.branchEnd(at)).map { it.key }.toSet()
        if (open in gone) open(null)
        steps = steps.filter { it.key !in gone }
        body = Body(body.tasks - gone, body.links.filter { it.from !in gone && it.to !in gone })
    }

    // ---- Saving

    /** The template as it is now, on its own dates again. A new step without a name is left out and what was under it
     * moves up; a step whose name was cleared keeps the one it had. */
    fun template(): Template {
        val now = current()
        val rows = steps.mapIndexed { i, row -> row.copy(title = row.title.trim().ifEmpty { names[row.key].orEmpty() }.ifEmpty { if (i == 0) name.trim() else "" }) }
            .let { it.take(1) + it.drop(1).named() }
        val places = mutableMapOf<String?, Int>()
        val tasks = rows.mapIndexed { i, row ->
            val parent = rows.parent(i)?.let { rows[it].key }
            val order = places[parent] ?: 0
            places[parent] = order + 1
            now.tasks.getValue(row.key).later(-ahead, zone).copy(title = row.title, parentId = parent, order = order)
        }
        val ids = tasks.mapTo(mutableSetOf()) { it.id }
        // A template that counts back from its deadline keeps counting from there when the deadline moves.
        val due = source.tasks.first().deadline?.date
        val anchor = tasks.first().deadline?.date?.takeIf { due == source.anchor } ?: source.anchor
        return source.copy(name = name.trim(), summary = summary.trim().ifEmpty { null }, tasks = tasks,
            dependencies = now.links.filter { it.from in ids && it.to in ids }, anchor = anchor)
    }
    private val before = template()
    val changed get() = template() != before
}

/** The template to edit and whether it is Private, or null when it can't be read. Call it off the main thread. */
private fun Planner.templateToEdit(id: String): Pair<Template, Boolean>? {
    if (id == NEW_TEMPLATE) return Template("", "", listOf(Task("root", "")), emptyList(), today.toString()) to false
    val reply = codec.parseToJsonElement(store.readTemplate(id)).jsonObject
    val template = reply["template"] ?: return null
    return codec.decodeFromJsonElement(Template.serializer(), template) to
        codec.decodeFromJsonElement(TemplateEntry.serializer(), reply.getValue("entry")).isPrivate
}

// ---- The page

@Composable internal fun TemplateEditorScreen(model: Planner, id: String, provided: Pair<Template, Boolean>? = null) {
    var missing by remember { mutableStateOf(false) }
    val loaded by produceState(provided, id) {
        if (provided == null) value = withContext(Dispatchers.Default) { model.templateToEdit(id) }.also { missing = it == null }
    }
    // Turning the device comes back to the same draft, unless the template was changed somewhere else since.
    val draft = remember(loaded) {
        loaded?.let { (template, isPrivate) -> model.editing?.takeIf { it.source == template } ?: TemplateDraft(model, template, isPrivate).also { model.editing = it } }
    }
    val title = if (id == NEW_TEMPLATE) "New template" else "Edit template"
    if (draft == null || draft.isPrivate && !model.state.unlocked) {
        Column {
            Header(title, model::back)
            if (missing) Text("This template is no longer available.", Modifier.padding(horizontal = 20.dp, vertical = 10.dp))
        }
        return
    }
    fun close() { model.editing = null; model.back() }
    fun leave() {
        if (draft.changed) model.ask("Discard changes?", "What you changed in this template hasn’t been saved.", "Discard", action = ::close) else close()
    }
    fun save() {
        val tangle = draft.tangle()
        if (tangle != null) model.error = tangle
        else if (id != NEW_TEMPLATE && !draft.changed || model.save("Template saved") { it.saveTemplate(codec.encodeToString(draft.template())) }) close()
    }
    val changed by remember(draft) { derivedStateOf { draft.changed } }
    BackHandler(changed && model.modal == null, ::leave)
    val steps = draft.steps
    val scroll = rememberLazyListState()
    var drag by remember { mutableStateOf<StepDrag?>(null) }
    // The page follows the open step when it is new or moved out of sight.
    val at = steps.indexOfFirst { it.key == draft.open }
    LaunchedEffect(draft.open, at) {
        withFrameNanos {}
        if (at >= 0 && scroll.layoutInfo.visibleItemsInfo.none { it.key == draft.open }) scroll.scrollToItem(ABOVE_STEPS + at)
    }
    Column(Modifier.fillMaxSize()) {
        Header(title, ::leave) { TextButton(::save) { Text("Save") } }
        LazyColumn(Modifier.fillMaxSize().testTag("template-steps"), scroll, PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
            item("about") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(draft.name, { draft.name = it }, Modifier.fillMaxWidth(), label = { Text("Name") })
                    OutlinedTextField(draft.summary, { draft.summary = it }, Modifier.fillMaxWidth(), label = { Text("What it is for") })
                    Text("Day 1 is today while you edit. The real dates are set when you add the template.", style = type.bodySmall, color = colors.secondary)
                }
            }
            item("steps") { Section("Steps", (steps.size - 1).toString()) }
            itemsIndexed(steps, { _, row -> row.key }, { _, row -> if (row.key == draft.open) "open" else "step" }) { i, row ->
                PanelRow(i, steps.size + 1) {
                    val form = draft.form
                    if (form != null && form.route == row.key) OpenStep(model, draft, form, steps, i)
                    else ClosedStep(model, draft, steps, i, drag?.takeIf { it.on == row.key }, if (i == 0) Modifier else Modifier.dragStep(draft, scroll, row.key) { drag = it })
                }
            }
            item("add") {
                PanelRow(steps.size, steps.size + 1) {
                    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { draft.add(0, true) }.heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Add, null, Modifier.iconSize(20.dp), tint = colors.primary)
                        Text("Add step", style = type.titleMedium, color = colors.primary)
                    }
                }
            }
        }
    }
}
/** The rows of the page before the first step. */
private const val ABOVE_STEPS = 2

/** Where a dragged step would land: next to the step [on], or [into] it. */
private class StepDrag(val on: String, val into: Boolean)

/** Drags the step [key] by its grip after a long press. Moving right by a level drops it inside the step it is over. */
@Composable private fun Modifier.dragStep(draft: TemplateDraft, scroll: LazyListState, key: String, show: (StepDrag?) -> Unit): Modifier {
    val level = with(LocalDensity.current) { 32.dp.toPx() }
    return pointerInput(draft, key) {
        var x = 0f
        var y = 0f
        var from = 0f
        var over: StepDrag? = null
        fun reset() { over = null; show(null) }
        detectDragGesturesAfterLongPress(onDragStart = {
            x = 0f
            y = 0f
            from = scroll.layoutInfo.visibleItemsInfo.find { it.key == key }?.let { it.offset + it.size / 2f } ?: 0f
        }, onDragCancel = ::reset, onDragEnd = {
            val steps = draft.steps
            val on = steps.indexOfFirst { it.key == over?.on }
            if (on >= 0) draft.arrange(steps.dropped(steps.indexOfFirst { it.key == key }, on, over!!.into))
            reset()
        }) { change, moved ->
            change.consume()
            x += moved.x
            y += moved.y
            val keys = draft.steps.mapTo(hashSetOf<Any>()) { it.key }
            over = scroll.layoutInfo.visibleItemsInfo.filter { it.key in keys }.minByOrNull { abs(it.offset + it.size / 2f - from - y) }
                ?.let { StepDrag(it.key as String, x > level) }?.takeIf { it.on != key }
            show(over)
        }
    }
}

private fun indent(depth: Int) = ((depth - 1).coerceIn(0, 3) * 20).dp

@Composable private fun ClosedStep(model: Planner, draft: TemplateDraft, steps: List<NewStep>, i: Int, drop: StepDrag?, grip: Modifier) {
    val row = steps[i]
    val task = draft.task(row.key) ?: return
    val named = remember(draft) { StepScene(model, draft.dayOne, { emptyList() }, { _, _ -> false }) }
    val waits = remember(draft.links, steps) { draft.links.filter { it.to == row.key }.mapNotNull { link -> steps.find { it.key == link.from }?.title } }
    Row(Modifier.fillMaxWidth().background(if (drop != null) colors.primaryContainer else colors.surface), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).semantics { stateDescription = "Collapsed, level ${row.depth + 1}" }.expander(false) { draft.open(row.key) }
            .heightIn(min = 52.dp).padding(start = 14.dp + indent(row.depth), top = 8.dp, bottom = 8.dp, end = if (i == 0) 14.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (i == 0) Text("Main task", style = type.bodySmall, color = colors.secondary)
                if (drop?.into == true) Text("Drop inside", style = type.labelMedium, color = colors.primary)
                Text(row.title.ifBlank { if (i == 0) draft.name.ifBlank { "Main task" } else "Step without a name" },
                    style = if (steps.branchEnd(i) > i + 1) type.titleMedium else type.bodyLarge, color = if (row.title.isBlank()) colors.secondary else colors.onSurface)
                val about = listOf(model.whenText(task.blocks, task.repeatRule, task.deadline, named::named),
                    if (task.priority == "none") "" else task.priority.replaceFirstChar { it.uppercase() } + " priority").filter { it.isNotEmpty() }.joinToString(" · ")
                if (about.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (task.repeatRule != null) Icon(Icons.Rounded.Repeat, null, Modifier.padding(top = 2.dp).iconSize(14.dp), tint = plum)
                    Text(about, Modifier.spoken(about), style = type.bodySmall, color = colors.secondary)
                }
                if (waits.isNotEmpty()) Fact(Icons.Rounded.Link, "Waits for " + waits.joinToString(", "), colors.secondary)
            }
        }
        // Screen readers move a step with the buttons inside it.
        if (i > 0) Box(grip.size(48.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) { Grip("Drag to reorder or nest") }
    }
}

/** One step with everything it holds, in the rows of New task. */
@Composable private fun OpenStep(model: Planner, draft: TemplateDraft, form: Creation, steps: List<NewStep>, i: Int) {
    val row = steps[i]
    val main = i == 0
    val focus = remember { FocusRequester() }
    LaunchedEffect(draft.newest) { if (draft.newest == row.key) { runCatching { focus.requestFocus() }; draft.newest = null } }
    Column(Modifier.fillMaxWidth().background(colors.primaryContainer).padding(start = 14.dp, end = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = indent(row.depth))) {
                if (main) Text("Main task", Modifier.padding(top = 8.dp), style = type.bodySmall, color = colors.onSurface)
                BasicTextField(row.title, { draft.rename(row.key, it.replace("\n", " ")) }, Modifier.fillMaxWidth().focusRequester(focus).heightIn(min = 48.dp).padding(vertical = 12.dp)
                    .semantics { contentDescription = "Step name"; stateDescription = "Level ${row.depth + 1}" },
                    textStyle = type.titleMedium.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
                    keyboardOptions = KeyboardOptions(imeAction = if (main) ImeAction.Done else ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { if (row.title.isNotBlank()) draft.add(i, false) }),
                    decorationBox = { inner -> Box { if (row.title.isEmpty()) Text(if (main) draft.name.ifBlank { "Name of the main task" } else "Step name", style = type.titleMedium, color = colors.secondary); inner() } })
            }
            Action(Icons.Rounded.ExpandLess, "Close step") { draft.open(null) }
        }
        FlowTools {
            if (!main) {
                val above = steps.above(i)
                val below = steps.below(i)
                val parent = steps.parent(i)?.takeIf { row.depth > 1 }
                Tool(Icons.Rounded.ArrowUpward, "Move up", above != null) { draft.arrange(steps.dropped(i, above!!, false)) }
                Tool(Icons.Rounded.ArrowDownward, "Move down", below != null) { draft.arrange(steps.dropped(i, below!!, false)) }
                Tool(Icons.AutoMirrored.Rounded.FormatIndentDecrease, "Move out one level", parent != null) { draft.arrange(steps.placed(i, steps.branchEnd(parent!!), row.depth - 1)) }
                Tool(Icons.AutoMirrored.Rounded.FormatIndentIncrease, if (above == null) "Move inside the step above" else "Move inside " + steps[above].title.ifBlank { "the step above" }, above != null) {
                    draft.arrange(steps.nested(i, 1))
                }
                Tool(Icons.Rounded.DeleteOutline, "Remove step", true) {
                    val under = steps.branchEnd(i) - i - 1
                    if (under == 0) draft.remove(i)
                    else model.ask("Remove “${row.title.ifBlank { "this step" }}”?", if (under == 1) "Its step goes too." else "Its $under steps go too.", "Remove") {
                        // The rows can't move while the question is open.
                        draft.remove(i)
                    }
                }
            }
            TextButton({ draft.add(i, true) }) { Text("Add step inside") }
        }
        // A reminder or a link that is being chosen belongs to this one step.
        key(row.key) { Main(model, form); More(model, form) }
    }
}
@OptIn(ExperimentalLayoutApi::class)
@Composable private fun FlowTools(content: @Composable FlowRowScope.() -> Unit) = FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically, content = content)
@Composable private fun Tool(icon: ImageVector, label: String, enabled: Boolean, run: () -> Unit) = IconButton(run, Modifier.size(48.dp), enabled) {
    Icon(icon, label, Modifier.iconSize(), tint = if (enabled) colors.onSurface else colors.secondary.copy(alpha = .4f))
}
