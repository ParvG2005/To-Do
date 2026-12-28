@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.parvg.daylight

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import daylight.core.*
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.roundToInt

private fun Planner.select(id: String) {
    selection = if (id in selection) selection - id else selection + id
}

private fun Planner.file(id: String) {
    selection = setOf(id)
    sheet("move")
}

private fun Planner.overdue(task: Task): Boolean {
    if (task.done) return false
    val due = task.deadline ?: return false
    return due.epochMillis?.let { it <= now.toInstant().toEpochMilli() } ?: (due.date < today.toString())
}

internal data class BranchRow(val task: Task, val depth: Int, val expandable: Boolean)

/**
 * Iterative preorder traversal also handles imported trees deeper than the screen.
 * Among siblings, open tasks come first and completed ones follow; each group keeps the manual order.
 */
internal fun libraryRows(tasks: List<Task>, collapsed: Set<String>, root: String? = null): List<BranchRow> {
    val children = tasks.groupBy { it.parentId }.mapValues { (_, siblings) -> siblings.sortedBy { it.done } }
    val stack = ArrayDeque<Pair<Task, Int>>()
    val first = if (root == null) children[null].orEmpty() else tasks.filter { it.id == root }
    first.asReversed().forEach { stack.addLast(it to 0) }
    return buildList {
        while (stack.isNotEmpty()) {
            val (task, depth) = stack.removeLast()
            val steps = children[task.id].orEmpty()
            add(BranchRow(task, depth, steps.isNotEmpty()))
            if (task.id !in collapsed) steps.asReversed().forEach { stack.addLast(it to depth + 1) }
        }
    }
}

@Composable
fun TaskRow(model: Planner, task: Task, includeChildren: Boolean = true,
            folds: MutableState<ArrayList<String>> = rememberSaveable(task.id) { mutableStateOf(arrayListOf()) }) {
    if (!includeChildren) {
        TaskLine(model, BranchRow(task, 0, false))
        return
    }
    var folded by folds
    val rows = remember(model.state.tasks, task, folded) {
        libraryRows(model.visible.map { if (it.id == task.id) task else it }.sortedBy { it.order }, folded.toSet(), task.id)
            .map { row -> if (task.nextOccurrenceId == null) row else
                row.copy(task = row.task.copy(nextOccurrenceId = task.nextOccurrenceId)) }
    }
    Column {
        for (row in rows) key(row.task.id) {
            TaskLine(model, row, folded = row.task.id in folded, toggle = {
                folded = ArrayList(if (row.task.id in folded) folded - row.task.id else folded + row.task.id)
            })
        }
    }
}

@Composable
private fun highlight(value: String, query: String): AnnotatedString {
    val at = if (query.isEmpty()) -1 else value.indexOf(query, ignoreCase = true)
    val tint = colors.primaryContainer
    val ink = colors.primary
    return buildAnnotatedString {
        append(value)
        if (at >= 0) addStyle(SpanStyle(color = ink, background = tint), at, at + query.length)
    }
}

@Composable
private fun TaskLine(
    model: Planner, row: BranchRow, folded: Boolean = false, toggle: (() -> Unit)? = null,
    readOnly: Boolean = false, query: String = "", reorder: Modifier? = null, isTarget: Boolean = false,
    inbox: Boolean = false
) {
    val task = row.task
    var menu by remember { mutableStateOf(false) }
    var newStep by rememberSaveable { mutableStateOf(false) }
    var offset by remember { mutableFloatStateOf(0f) }
    val limit = with(LocalDensity.current) { 75.dp.toPx() }
    val selecting = model.selection.isNotEmpty()
    val chosen = task.id in model.selection
    val blocked = task.blockedBy.isNotEmpty() && !task.done
    val archived = readOnly || model.folder(task.listId)?.archived == true
    fun check() {
        if (selecting) model.select(task.id)
        else model.toggle(listOf(task.id), !task.done, task.nextOccurrenceId)
    }
    val occurrence = task.nextOccurrenceId?.takeIf { task.repeatRule != null && !task.done }
    fun skip() {
        if (occurrence != null) model.send(EditOccurrence(task.id, occurrence, "skipped"), "Occurrence skipped")
    }
    // The Inbox hint promises "Swipe right to file": there a right swipe of any length files.
    val reach = if (inbox) limit * 1.5f else limit * 2.5f
    val swipe = if (archived || selecting) Modifier else Modifier.pointerInput(task.id, task.done, limit, occurrence, inbox) {
        detectHorizontalDragGestures(onDragCancel = { offset = 0f }, onDragEnd = {
            when {
                !inbox && offset > limit * 2 -> check()
                offset >= limit -> model.file(task.id)
                offset <= -limit * 1.8f && occurrence != null -> skip()
                offset <= -limit -> { model.selectedDate = model.today; model.sheet("schedule/" + task.id) }
            }
            offset = 0f
        }) { change, dx ->
            change.consume()
            offset = (offset + dx).coerceIn(-limit * 2, reach)
        }
    }
    Box(Modifier.fillMaxWidth().clip(shape).then(swipe)) {
        if (offset != 0f) Box(Modifier.matchParentSize().background(if (offset > 0 && (inbox || offset <= limit * 2)) fillBlue else colors.tertiary)
            .padding(horizontal = 12.dp), contentAlignment = if (offset > 0) Alignment.CenterStart else Alignment.CenterEnd) {
            Text(when {
                offset <= -limit * 1.8f && occurrence != null -> "Skip"
                offset < 0 -> "Schedule"
                !inbox && offset > limit * 2 -> if (task.done) "Reopen" else "Complete"
                else -> "File"
            }, color = Color.White, style = type.labelLarge)
        }
        Row(Modifier.fillMaxWidth().offset { IntOffset(offset.roundToInt(), 0) }
            .background(if (chosen || isTarget) colors.primaryContainer else colors.surface)
            .padding(start = (row.depth.coerceAtMost(4) * 14).dp)
            .heightIn(min = 58.dp), verticalAlignment = Alignment.CenterVertically) {
            if (row.depth > 0) Box(Modifier.width(1.dp).height(36.dp).background(colors.outlineVariant))
            val done = if (selecting) chosen else task.done
            val partial = !selecting && task.completed in 1 until task.total
            val label = when {
                selecting -> if (chosen) "Deselect" else "Select"
                task.done -> "Reopen"
                else -> "Complete"
            }
            IconButton(onClick = ::check, enabled = !archived, modifier = Modifier.semantics {
                role = Role.Checkbox
                stateDescription = when { done -> "Checked"; partial -> "Partially complete"; else -> "Unchecked" }
            }) {
                Icon(when {
                    done -> Icons.Rounded.CheckCircle
                    partial -> Icons.Rounded.RemoveCircleOutline
                    else -> Icons.Rounded.RadioButtonUnchecked
                }, "$label ${task.title}", Modifier.iconSize(), tint = when {
                    chosen && selecting -> colors.primary
                    done || partial -> colors.tertiary
                    else -> colors.secondary
                })
            }
            Column(Modifier.weight(1f).heightIn(min = 48.dp)
                .combinedClickable(enabled = !archived,
                    onClick = { if (selecting) model.select(task.id) else model.open("task/" + task.id) },
                    onLongClick = { menu = true })
                .semantics { stateDescription = "Level ${row.depth + 1}, ${task.completed} of ${task.total} complete" }
                .padding(vertical = 10.dp, horizontal = 2.dp), verticalArrangement = Arrangement.Center) {
                Text(highlight(task.title, query), style = type.bodyLarge,
                    color = if (blocked || task.done) colors.secondary else colors.onSurface,
                    textDecoration = if (task.done) TextDecoration.LineThrough else null)
                if (query.isNotEmpty() && task.notes.contains(query, true))
                    Text(highlight(task.notes, query), style = type.bodySmall, color = colors.secondary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                val blockedBy = if (blocked) "Blocked by " + (model.item(task.blockedBy.first())?.title ?: "Private task") else null
                val due = task.deadline?.let { model.dueLabel(it, task.dueSoon) }
                val rest = listOfNotNull(
                    if (row.expandable || task.total > 1) "${task.completed} of ${task.total}" else null,
                    task.tags.firstOrNull()?.let { "#$it" },
                    if (task.priority != "none") task.priority.replaceFirstChar { it.uppercase() } else null
                )
                // Only the deadline changes colour, and only a late one is red.
                val dueColor = if (model.overdue(task)) colors.error else if (task.dueSoon) colors.onSurface else colors.secondary
                val details = buildAnnotatedString {
                    listOfNotNull(blockedBy, due).plus(rest).forEachIndexed { i, part ->
                        if (i > 0) append(" · ")
                        if (part === due) withStyle(SpanStyle(color = dueColor)) { append(part) } else append(part)
                    }
                }
                if (details.isNotBlank() || blocked || task.repeatRule != null || task.alerts.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (blocked) Icon(Icons.Rounded.Link, "Blocked", Modifier.iconSize(16.dp), tint = colors.secondary)
                        if (task.repeatRule != null) Icon(Icons.Rounded.Repeat, "Repeats", Modifier.iconSize(16.dp), tint = plum)
                        if (task.alerts.isNotEmpty()) Icon(Icons.Rounded.Notifications, "Reminder", Modifier.iconSize(16.dp), tint = colors.secondary)
                        if (due != null) Icon(Icons.Rounded.Flag, null, Modifier.iconSize(16.dp), tint = dueColor)
                        Text(details, style = type.bodySmall, color = colors.secondary)
                    }
                }
                DropdownMenu(menu, { menu = false }, containerColor = colors.surface) {
                    fun run(action: () -> Unit) { menu = false; action() }
                    DropdownMenuItem({ Text(if (chosen) "Deselect" else "Select") }, { run { model.select(task.id) } })
                    DropdownMenuItem({ Text("Add step") }, { run { newStep = true } })
                    DropdownMenuItem({ Text("File or nest") }, { run { model.file(task.id) } })
                    DropdownMenuItem({ Text("Deadline") }, { run { model.sheet("deadline/" + task.id) } })
                    DropdownMenuItem({ Text(WORK_ON_IT) }, { run { model.selectedDate = model.today; model.sheet("schedule/" + task.id) } })
                    if (occurrence != null) {
                        DropdownMenuItem({ Text("Skip this occurrence") }, { run { skip() } })
                        DropdownMenuItem({ Text("Postpone") }, { run { model.sheet("postpone/" + task.id + "/" + occurrence) } })
                    }
                    DropdownMenuItem({ Text("Save as template") }, { run { model.send(SaveTemplate(task.id), "Template saved") } })
                    DropdownMenuItem({ Text("Delete", color = colors.error) }, {
                        run { model.send(DeleteTasks(listOf(task.id)), "Moved to Recently Deleted") }
                    })
                }
            }
            if (row.expandable && toggle != null)
                Action(if (folded) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                    if (folded) "Show steps" else "Hide steps", toggle)
            if (reorder != null && !archived)
                Box(reorder.size(48.dp), contentAlignment = Alignment.Center) {
                    Grip("Drag to reorder or nest")
                }
        }
    }
    if (newStep) Prompt("Add step", submit = "Add", close = { newStep = false }) {
        model.send(CreateTask(it, parentId = task.id, listId = task.listId), "Step added")
    }
}

@Composable
fun LibraryScreen(model: Planner, id: String?) {
    val list = model.folder(id)
    if (id != null && (list == null || list.deletedAt != null)) {
        Header("List unavailable", model::back)
        return
    }
    if (list?.isPrivate == true && !model.state.unlocked) {
        PrivateScreen(model)
        return
    }
    val archived = list?.archived == true
    val tasks = remember(model.state.tasks, id) {
        model.state.tasks.filter { it.listId == id && it.deletedAt == null }.sortedBy { it.order }
    }
    val roots = tasks.filter { it.parentId == null }
    var ready by rememberSaveable(id) { mutableStateOf(false) }
    var collapsed by rememberSaveable(id) { mutableStateOf(arrayListOf<String>()) }
    val rows = remember(tasks, collapsed, ready) {
        if (!ready) libraryRows(tasks, collapsed.toSet()) else
            tasks.filter { !it.done && it.blockedBy.isEmpty() }.map { BranchRow(it, 0, false) }
    }
    val scroll = rememberLazyListState()
    var drop by remember { mutableStateOf<String?>(null) }
    var nesting by remember { mutableStateOf(false) }
    val indent = with(LocalDensity.current) { 36.dp.toPx() }
    fun archive() {
        if (id != null && model.send(EditList(id, archived = !archived), if (archived) "List restored" else "List archived")) model.back()
    }
    Column(Modifier.fillMaxSize()) {
        val summary = if (id == null) "${roots.count { !it.done }} unfiled"
            else "${roots.sumOf { it.completed }} of ${roots.sumOf { it.total }} complete"
        Header(list?.name ?: "Inbox", if (id != null) model::back else null, summary) {
            if (!archived) {
                Action(Icons.Rounded.Search, "Search") { model.open("search") }
                if (rows.isNotEmpty()) TextButton({
                    model.selection = if (model.selection.isEmpty()) setOf(rows.first().task.id) else emptySet()
                }) { Text(if (model.selection.isEmpty()) "Select" else "Done") }
            }
            Menu(options = buildList {
                if (!archived) addAll(model.history())
                if (id != null) {
                    if (!archived) {
                        add("Edit list" to { model.sheet("editList/$id") })
                        add("Add task" to { model.sheet("capture") })
                    }
                    add((if (archived) "Unarchive" else "Archive") to { archive() })
                    if (!archived) add("Delete list" to {
                        model.ask("Delete this list?", "Its tasks move to Recently Deleted for 30 days.", "Delete") {
                            if (model.send(DeleteList(id), "List deleted")) model.back()
                        }
                    })
                }
            })
        }
        if (model.selection.isNotEmpty()) {
            SelectionHeading(model, rows.map { it.task.id })
        } else if (!archived) {
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (id != null) {
                    Chip("All", !ready) { ready = false }
                    Chip("Ready", ready) { ready = true }
                    Spacer(Modifier.weight(1f))
                    Action(Icons.Rounded.Add, "Add task") { model.sheet("capture") }
                } else if (rows.isNotEmpty()) {
                    Icon(Icons.Rounded.Swipe, null, Modifier.iconSize(18.dp), tint = colors.secondary)
                    Text("Swipe right to file · left to schedule", color = colors.secondary, style = type.bodySmall)
                }
            }
        }
        if (rows.isEmpty()) {
            if (!archived) Empty(if (ready) "Nothing ready" else if (id == null) "Inbox zero" else "No tasks yet",
                if (ready) "Switch to All to see completed or blocked tasks." else "Capture a task here to get started.",
                if (ready) "Show all" else "Capture your first task") { if (ready) ready = false else model.sheet("capture") }
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize(), state = scroll, contentPadding = PaddingValues(start = 20.dp, top = 10.dp, end = 20.dp, bottom = 10.dp + orbClearance(model)),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            itemsIndexed(rows, key = { _, row -> row.task.id }) { index, row ->
                val task = row.task
                fun created(t: Task) = Instant.ofEpochMilli(t.createdAt).atZone(model.now.zone).toLocalDate()
                val prior = if (row.depth == 0) rows.subList(0, index).lastOrNull { it.depth == 0 } else null
                if (row.depth == 0 && task.done && !ready) {
                    if (prior == null || !prior.task.done) Section("Completed")
                } else if (id == null && row.depth == 0) {
                    val date = created(task)
                    if (prior == null || created(prior.task) != date) Section(when (date) {
                        model.today -> "Today"
                        model.today.minusDays(1) -> "Yesterday"
                        else -> date.format(DateTimeFormatter.ofPattern("EEE d MMM"))
                    })
                }
                val handle = if (ready || archived || id == null || model.selection.isNotEmpty()) null else
                    Modifier.pointerInput(rows, task.id, indent) {
                        var dx = 0f
                        var dy = 0f
                        var start = 0f
                        fun reset() { drop = null; nesting = false; dx = 0f; dy = 0f }
                        detectDragGesturesAfterLongPress(onDragStart = {
                            val item = scroll.layoutInfo.visibleItemsInfo.firstOrNull { it.key == task.id }
                            start = if (item == null) 0f else item.offset + item.size / 2f
                        }, onDragCancel = ::reset, onDragEnd = {
                            val target = rows.find { it.task.id == drop }?.task
                            if (target != null && target.id != task.id) {
                                val parent = when {
                                    nesting -> target.id
                                    dx < -indent -> model.item(target.parentId)?.parentId
                                    else -> target.parentId
                                }
                                val siblings = tasks.filter { it.parentId == parent && it.id != task.id }
                                val position = siblings.indexOfFirst { it.id == target.id }
                                val at = if (position < 0) siblings.size else position + (if (dy > 0) 1 else 0)
                                model.send(MoveTasks(listOf(task.id), id, parent, at), "Task moved")
                            }
                            reset()
                        }) { change, delta ->
                            change.consume()
                            dx += delta.x
                            dy += delta.y
                            nesting = dx > indent
                            drop = scroll.layoutInfo.visibleItemsInfo.minByOrNull {
                                abs(it.offset + it.size / 2f - start - dy)
                            }?.key as? String
                        }
                    }
                if (drop == task.id && nesting) Text("Nest here", color = colors.primary, style = type.labelMedium)
                TaskLine(model, row, folded = task.id in collapsed, readOnly = archived, toggle = {
                    collapsed = ArrayList(if (task.id in collapsed) collapsed - task.id else collapsed + task.id)
                }, reorder = handle, isTarget = drop == task.id, inbox = id == null)
            }
        }
    }
}

@Composable
private fun SelectionHeading(model: Planner, visibleIds: List<String>) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton({ model.selection = visibleIds.toSet() }, enabled = visibleIds.isNotEmpty()) { Text("Select all") }
        Text("${model.selection.size} selected", style = type.titleMedium)
        TextButton({ model.selection = emptySet() }) { Text("Done") }
    }
}

@Composable
fun BulkBar(model: Planner) {
    val ids = model.selection.toList()
    if (ids.isEmpty()) return
    val options = listOf(Icons.Rounded.DriveFileMove to "File", Icons.Rounded.Flag to "Deadline", Icons.Rounded.Schedule to WORK_ON_IT,
        Icons.Rounded.CheckCircleOutline to "Complete", Icons.Rounded.LocalOffer to "Tag", Icons.Rounded.DeleteOutline to "Delete")
    Panel(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            options.forEachIndexed { i, (icon, name) ->
                Column(Modifier.widthIn(min = 66.dp).clickable {
                    when (i) {
                        0 -> model.sheet("move")
                        1 -> model.sheet("deadline/bulk")
                        2 -> { model.selectedDate = model.today; model.sheet("schedule/bulk") }
                        3 -> model.toggle(ids, true)
                        4 -> model.sheet("tags")
                        else -> model.ask(if (ids.size == 1) "Delete 1 task?" else "Delete ${ids.size} tasks?",
                            "Tasks and their steps stay in Recently Deleted for 30 days.", "Delete") {
                            if (model.send(DeleteTasks(ids), if (ids.size == 1) "Task deleted" else "${ids.size} tasks deleted"))
                                model.selection = emptySet()
                        }
                    }
                }.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(icon, null, tint = if (name == "Delete") colors.error else colors.onSurface)
                    Text(name, style = type.labelSmall, color = if (name == "Delete") colors.error else colors.onSurface)
                }
            }
        }
    }
}
@Composable
fun ListsScreen(model: Planner) {
    var filter by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var using by rememberSaveable { mutableStateOf<String?>(null) }
    OnRelock(model) { filter = "" }
    model.state.templates.find { it.id == using }?.let { UseTemplate(model, it) { using = null } }
    val visible = model.visible
    val tags = visible.flatMap { it.tags }.distinct().sorted()
    val end = planWeek(model.today, model.state.settings.firstWeekday).plusDays(6)
    val matches = visible.filter {
        when (filter) {
            "" -> true
            "week" -> (it.deadline?.date ?: "") in model.today.toString()..end.toString() && !it.done
            else -> filter.removePrefix("#") in it.tags
        }
    }
    val folds = rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    fun roots(list: String) = matches.filter { it.listId == list && (filter.isNotEmpty() || it.parentId == null) }
        .sortedWith(compareBy({ it.done }, { it.order }))
    // Only the open list shows tasks, less the steps folded away inside it.
    fun shownRows(): List<String> {
        val open = model.lists.find { it.id == expanded }?.takeIf { !it.isPrivate || model.state.unlocked } ?: return emptyList()
        val folded = folds.value.toSet()
        val ordered = visible.sortedBy { it.order }
        return roots(open.id).flatMap { task -> if (filter.isNotEmpty()) listOf(task) else libraryRows(ordered, folded, task.id).map { it.task } }
            .map { it.id }
    }
    SideEffect { model.openList = expanded }
    val lists = model.lists.filter { list -> filter.isBlank() || matches.any { it.listId == list.id } }
    Column {
        Header("Lists") {
            FilledIconButton(onClick = { model.sheet("newList") },
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = fillBlue, contentColor = Color.White)) {
                Icon(Icons.Rounded.Add, "New list")
            }
            Menu(options = listOf<Pair<String, () -> Unit>>("Tags" to { model.open("tags") },
                "Templates" to { model.open("templates") }, "Archived" to { model.open("archive") }) + model.history())
        }
        if (model.selection.isNotEmpty()) SelectionHeading(model, shownRows())
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp)) {
            item {
                Row(Modifier.fillMaxWidth().clip(CircleShape).background(colors.surfaceVariant)
                    .clickable { model.open("search") }.padding(15.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.Search, null, Modifier.iconSize(20.dp), tint = colors.secondary)
                    Text("Search tasks and notes", color = colors.secondary)
                }
                Strip {
                    Chip("All", filter == "") { filter = "" }
                    for (tag in tags) Chip("#$tag", filter == "#$tag") { filter = if (filter == "#$tag") "" else "#$tag" }
                    Chip("Due this week", filter == "week") { filter = if (filter == "week") "" else "week" }
                }
                Panel(Modifier.padding(top = 8.dp)) { Line("Inbox", "${matches.count { it.listId == null && it.parentId == null && !it.done }} open",
                    Icons.Rounded.Inbox) { model.open("inbox") } }
                Section("Lists", lists.size.toString())
                if (lists.isEmpty()) {
                    if (filter.isEmpty()) Empty("Create a list", "Group tasks and steps for a project.", "New list") { model.sheet("newList") }
                    else Line("No matching lists", "Clear filter") { filter = "" }
                }
            }
            items(lists, key = { it.id }) { list ->
                val locked = list.isPrivate && !model.state.unlocked
                val tasks = matches.filter { it.listId == list.id }
                val roots = roots(list.id)
                val count = roots.sumOf { it.total }
                val done = roots.sumOf { it.completed }
                val late = tasks.count { model.overdue(it) }
                val color = when (list.color) {
                    "moss" -> colors.tertiary
                    "plum", "purple" -> plum
                    "slate" -> colors.secondary
                    else -> colors.primary
                }
                fun open() {
                    if (locked) model.unlock { model.open("list/" + list.id) } else model.open("list/" + list.id)
                }
                Panel(Modifier.padding(bottom = 3.dp)) {
                    Row(Modifier.fillMaxWidth().clickable { open() }.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(if (locked) Icons.Rounded.Lock else Icons.Rounded.Folder, null, Modifier.iconSize(), tint = color)
                        Column(Modifier.weight(1f)) {
                            Text(list.name, style = type.titleMedium)
                            if (!locked) {
                                Text(if (done > 0) "$done of $count" else "$count open", style = type.bodySmall, color = colors.secondary)
                                if (late > 0) Text("$late overdue", style = type.bodySmall, color = colors.error)
                            }
                        }
                        if (!locked && count > 0) {
                            CircularProgressIndicator(progress = { done.toFloat() / count }, modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp, color = colors.tertiary, trackColor = colors.outlineVariant)
                            Action(if (expanded == list.id) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                (if (expanded == list.id) "Hide" else "Show") + " tasks in " + list.name) { expanded = if (expanded == list.id) null else list.id }
                        } else Action(Icons.Rounded.ChevronRight, "Open " + list.name) { open() }
                    }
                    if (!locked && expanded == list.id) for (task in roots) key(task.id) {
                        HorizontalDivider(color = colors.outlineVariant)
                        if (filter.isEmpty()) TaskRow(model, task, folds = folds) else TaskLine(model, BranchRow(task, 0, false))
                    }
                }
            }
            item {
                if (model.state.templates.isNotEmpty()) {
                    Section("Templates")
                    Panel {
                        model.state.templates.take(3).forEach { entry ->
                            Line(entry.name, "${entry.count} steps", Icons.Rounded.ContentCopy) { using = entry.id }
                        }
                        Line("All templates") { model.open("templates") }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Line("Archived", model.state.lists.count { it.archived && it.deletedAt == null }.toString()) { model.open("archive") }
                HorizontalDivider(color = colors.outlineVariant)
                Line("Recently Deleted") { model.open("trash") }
            }
        }
    }
}

@Composable
private fun FilterChoice(label: String, selected: String?, options: List<Pair<String, String>>, update: (String?) -> Unit) {
    var shown by remember { mutableStateOf(false) }
    Box {
        val name = options.find { it.first == selected }?.second
        Chip(if (name != null) "$label: $name ×" else "$label ▾", name != null) {
            if (name != null) update(null) else shown = true
        }
        DropdownMenu(shown, { shown = false }, containerColor = colors.surface) {
            if (options.isEmpty()) DropdownMenuItem({ Text("None yet") }, {}, enabled = false)
            options.forEach { (id, title) ->
                DropdownMenuItem({ Text(title) }, { update(id); shown = false })
            }
        }
    }
}

@Composable
fun SearchScreen(model: Planner) {
    var text by rememberSaveable { mutableStateOf("") }
    var list by rememberSaveable { mutableStateOf<String?>(null) }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var tag by rememberSaveable { mutableStateOf<String?>(null) }
    var priority by rememberSaveable { mutableStateOf<String?>(null) }
    var from by rememberSaveable { mutableStateOf<String?>(null) }
    var through by rememberSaveable { mutableStateOf<String?>(null) }
    var dates by rememberSaveable { mutableStateOf(false) }
    OnRelock(model) { text = ""; tag = null }
    // Opening Search puts the cursor (and keyboard) in the field once; coming back from a result does not.
    val field = remember { androidx.compose.ui.focus.FocusRequester() }
    var focused by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (!focused) { focused = true; runCatching { field.requestFocus() } } }
    val tasks = model.visible
    val publicLists = model.lists.filter { !it.isPrivate || model.state.unlocked }
    val query = text.trim()
    val filtered = tasks.filter { task ->
        val test = when (status) {
            "open" -> !task.done
            "done" -> task.done
            "blocked" -> !task.done && task.blockedBy.isNotEmpty()
            "ready" -> !task.done && task.blockedBy.isEmpty()
            "overdue" -> model.overdue(task)
            "unplanned" -> !task.done && task.blocks.isEmpty() && task.deadline == null
            else -> true
        }
        fun within(deadline: Deadline): Boolean {
            val day = deadline.epochMillis?.let { Instant.ofEpochMilli(it).atZone(model.now.zone).toLocalDate().toString() } ?: deadline.date
            return day >= from.orEmpty() && day <= (through ?: "9999-12-31")
        }
        test && (query.isBlank() || task.title.contains(query, true) || task.notes.contains(query, true)) &&
            (list == null || list == (task.listId ?: "inbox")) && (tag == null || tag in task.tags) &&
            (priority == null || priority == task.priority) &&
            (from == null || task.deadline?.let(::within) == true || task.blocks.any { within(it.start()) })
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(text, { text = it }, singleLine = true, shape = CircleShape,
                modifier = Modifier.weight(1f).focusRequester(field),
                placeholder = { Text("Search tasks and notes", maxLines = 1) },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = { if (text.isNotEmpty()) Action(Icons.Rounded.Close, "Clear search") { text = "" } })
            TextButton(model::back) { Text("Cancel") }
        }
        Strip {
            FilterChoice("Status", status, listOf("open", "done", "blocked", "ready", "overdue", "unplanned").map {
                it to it.replaceFirstChar { c -> c.uppercase() }
            }) { status = it }
            FilterChoice("List", list, listOf("inbox" to "Inbox") + publicLists.map { it.id to it.name }) { list = it }
            FilterChoice("Tag", tag, tasks.flatMap { it.tags }.distinct().sorted().map { it to "#$it" }) { tag = it }
            Chip(if (from == null) "Date" else "$from – $through ×", from != null) {
                if (from == null) dates = true else { from = null; through = null }
            }
            FilterChoice("Priority", priority, listOf("high", "medium", "low", "none").map {
                it to it.replaceFirstChar { c -> c.uppercase() }
            }) { priority = it }
        }
        if (model.selection.isNotEmpty()) SelectionHeading(model, filtered.map { it.id })
        val groups = filtered.groupBy { it.listId }
        LazyColumn(Modifier.fillMaxSize()) {
            item { Text("${filtered.size} ${if (filtered.size == 1) "result" else "results"} in ${groups.size} ${if (groups.size == 1) "list" else "lists"}", Modifier.padding(vertical = 8.dp),
                style = type.bodySmall, color = colors.secondary) }
            groups.forEach { (key, matches) ->
                item { Section(model.folder(key)?.name ?: "Inbox") }
                items(matches, key = { it.id }) { TaskLine(model, BranchRow(it, 0, false), query = query) }
            }
            if (publicLists.size < model.lists.size) item {
                Line("${model.lists.size - publicLists.size} private lists hidden", "Unlock", Icons.Rounded.Lock) { model.unlock() }
            }
        }
    }
    if (dates) {
        val picker = rememberDateRangePickerState()
        Dialog(onDismissRequest = { dates = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize(), color = colors.background) {
                Column(Modifier.safeDrawingPadding()) {
                    Header("Filter dates", { dates = false }) {
                        TextButton({
                            fun date(millis: Long) = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate().toString()
                            picker.selectedStartDateMillis?.let {
                                from = date(it); through = date(picker.selectedEndDateMillis ?: it)
                            }
                            dates = false
                        }, enabled = picker.selectedStartDateMillis != null) { Text("Apply") }
                    }
                    DateRangePicker(picker, Modifier.weight(1f), title = null, headline = null)
                }
            }
        }
    }
}
/** Parses DaylightStore.suggestLists: [{"id","name"}], best first. */
internal fun suggestedLists(json: String): List<Pair<String, String>> =
    codec.parseToJsonElement(json).jsonArray.map { item ->
        val entry = item.jsonObject
        entry.getValue("id").jsonPrimitive.content to entry.getValue("name").jsonPrimitive.content
    }

@Composable
fun LibrarySheet(model: Planner, route: String) {
    val ids = model.selection.toList()
    val edit = model.folder(route.substringAfter('/', ""))
    var text by rememberSaveable(route) { mutableStateOf(edit?.name.orEmpty()) }
    var isPrivate by rememberSaveable(route) { mutableStateOf(edit?.isPrivate == true) }
    var color by rememberSaveable(route) { mutableStateOf(edit?.color ?: "blue") }
    val title = when (route.substringBefore('/')) {
        "move" -> "File or nest"
        "tags" -> "Add tags"
        "editList" -> "Edit list"
        else -> "New list"
    }
    fun finish(command: Command, message: String) {
        if (model.send(command, message)) {
            model.selection = emptySet()
            model.dismiss()
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = type.headlineSmall)
            TextButton(model::dismiss) { Text("Cancel") }
        }
        when (route.substringBefore('/')) {
            "move" -> {
                fun move(list: String?, parent: String? = null) = finish(MoveTasks(ids, list, parent), "Tasks moved")
                // One task: offer the shared store's likely lists first, one tap each.
                val single = ids.singleOrNull()
                val suggested by produceState(emptyList<Pair<String, String>>(), single, model.state) {
                    value = if (single == null) emptyList() else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        runCatching { suggestedLists(model.store.suggestLists(single)) }.getOrDefault(emptyList())
                    }
                }
                if (suggested.isNotEmpty()) {
                    Section("Suggested")
                    Panel {
                        suggested.forEach { (listId, name) ->
                            Line(name, icon = Icons.Rounded.AutoAwesome) {
                                if (model.folder(listId)?.isPrivate == true) model.unlock { move(listId) } else move(listId)
                            }
                        }
                    }
                    Section("All lists")
                }
                var naming by rememberSaveable { mutableStateOf(false) }
                Panel {
                    Line("Inbox", icon = Icons.Rounded.Inbox) { move(null) }
                    model.lists.forEach { list ->
                        Line(list.name, icon = if (list.isPrivate) Icons.Rounded.Lock else Icons.Rounded.Folder) {
                            if (list.isPrivate) model.unlock { move(list.id) } else move(list.id)
                        }
                    }
                    Line("New list", icon = Icons.Rounded.Add) { naming = true }
                }
                if (naming) Prompt("New list", submit = "Create", close = { naming = false }) {
                    if (model.send(CreateList(it, "blue"))) move(model.lastId)
                }
                Section("Make a step of")
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Find a parent task") })
                val tasks = model.visible
                val index = Tree(tasks.associateBy { it.id })
                val targets = tasks.filter { task -> task.id !in ids && index.ancestors(task.id).none { it in ids } &&
                    task.title.contains(text, true) }
                if (targets.isNotEmpty()) Panel {
                    targets.forEach { task ->
                        Line(task.title, model.folder(task.listId)?.name ?: "Inbox", Icons.Rounded.SubdirectoryArrowRight) {
                            move(task.listId, task.id)
                        }
                    }
                }
            }
            "tags" -> {
                val tags = text.split(',', ' ').map { it.trim().removePrefix("#") }.filter(String::isNotEmpty).distinct()
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Tags, separated by commas") })
                Strip {
                    model.visible.flatMap { it.tags }.distinct().sorted().forEach { tag ->
                        Chip("#$tag", tag in tags) {
                            text = (if (tag in tags) tags - tag else tags + tag).joinToString(", ")
                        }
                    }
                }
                Primary("Add tags", tags.isNotEmpty() && ids.isNotEmpty()) { finish(TagTasks(ids, tags), "Tags added") }
            }
            else -> {
                HoldDraft(model) { isPrivate || edit?.isPrivate == true }
                Section("Name")
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text("List name") }, shape = shape)
                Section("Color")
                Strip {
                    listOf("blue" to colors.primary, "moss" to colors.tertiary, "purple" to plum, "slate" to colors.secondary)
                        .forEach { (name, tint) ->
                            IconButton(onClick = { color = name }) {
                                Icon(if (name == color) Icons.Rounded.CheckCircle else Icons.Rounded.Circle,
                                    name, tint = tint, modifier = Modifier.size(30.dp))
                            }
                        }
                }
                Section("Privacy")
                Panel {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Rounded.Lock, null, Modifier.iconSize(), tint = colors.secondary)
                        Text("Private", Modifier.weight(1f))
                        Switch(checked = isPrivate, onCheckedChange = { isPrivate = it }, enabled = model.secure)
                    }
                }
                Text(if (model.secure) "Hidden until you unlock with biometrics or your screen lock."
                    else "Set a screen lock to use Private.", style = type.bodySmall, color = colors.secondary)
                Primary(if (edit == null) "Create" else "Save", text.isNotBlank() && (!isPrivate || model.secure)) {
                    fun save() {
                        if (edit == null) finish(CreateList(text.trim(), color, isPrivate = isPrivate), "List created")
                        else finish(EditList(edit.id, name = text.trim(), color = color, isPrivate = isPrivate), "List updated")
                    }
                    if (isPrivate || edit?.isPrivate == true) model.unlock { save() } else save()
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
