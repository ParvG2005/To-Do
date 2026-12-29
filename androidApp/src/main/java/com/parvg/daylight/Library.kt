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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import daylight.core.*
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.roundToInt

private fun Planner.file(id: String) {
    selection = setOf(id)
    sheet("move")
}

/** When a task is worked on next, or else when it last was to be. A repeat without work time has its next date. */
internal fun Planner.plannedStart(task: Task): Deadline? {
    if (task.done) return null
    val zone = kotlinx.datetime.TimeZone.of(now.zone.id)
    val blocks = task.blocks.sortedBy { it.ends(zone) }
    val next = blocks.firstOrNull { it.ends(zone) > now.toInstant().toEpochMilli() } ?: blocks.lastOrNull()
    return next?.start() ?: task.nextStart.takeIf { task.repeatRule != null && task.deadline == null }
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

/** [value] with every place that [query] has a word for. */
@Composable
private fun highlight(value: String, query: String): AnnotatedString {
    val tint = colors.primaryContainer
    val ink = colors.primary
    return buildAnnotatedString {
        append(value)
        for (at in marks(value, words(query))) addStyle(SpanStyle(color = ink, background = tint), at.first, at.last + 1)
    }
}

/** One task in a list. [open] replaces the page it opens; [end] stands after it. With [places] its menu can move it, and
 * screen readers do the same from their own menu; [addStep] and [branch] belong to a page that shows its steps. */
@Composable
internal fun TaskLine(
    model: Planner, row: BranchRow, folded: Boolean = false, toggle: (() -> Unit)? = null,
    readOnly: Boolean = false, query: String = "", reorder: Modifier? = null, isTarget: Boolean = false,
    inbox: Boolean = false, open: (() -> Unit)? = null, end: (@Composable () -> Unit)? = null,
    places: (() -> List<Pair<String, () -> Unit>>)? = null, addStep: (() -> Unit)? = null, branch: (() -> Unit)? = null
) {
    val task = row.task
    var menu by remember { mutableStateOf(false) }
    var newStep by rememberSaveable { mutableStateOf(false) }
    var offset by remember { mutableFloatStateOf(0f) }
    val limit = with(LocalDensity.current) { 75.dp.toPx() }
    val selecting = model.selecting
    val chosen = task.id in model.selection
    val blocked = task.blockedBy.isNotEmpty() && !task.done
    val archived = readOnly || model.folder(task.listId)?.archived == true
    fun check() {
        if (selecting) model.tick(task.id)
        else model.toggle(listOf(task.id), !task.done, task.nextOccurrenceId)
    }
    val occurrence = task.nextOccurrenceId?.takeIf { task.repeatRule != null && !task.done }
    fun skip() {
        if (occurrence != null) model.send(EditOccurrence(task.id, occurrence, "skipped"), "Occurrence skipped")
    }
    val right = model.prefs.swipeRight
    val left = model.prefs.swipeLeft
    fun act(what: String) = when (what) {
        "complete" -> check()
        "file" -> model.file(task.id)
        "schedule" -> { model.selectedDate = model.today; model.sheet("schedule/" + task.id) }
        "delete" -> { model.send(DeleteTasks(listOf(task.id)), "Moved to Recently Deleted"); Unit }
        else -> Unit
    }
    // The Inbox hint promises "Swipe right to file": there a right swipe of any length files.
    val far = right == "file" && !inbox
    val reach = if (right == "none") 0f else if (far) limit * 2.5f else limit * 1.5f
    val back = if (left == "none" && occurrence == null) 0f else limit * 2
    val swipe = if (archived || selecting) Modifier else Modifier.pointerInput(task.id, task.done, limit, occurrence, inbox, right, left) {
        detectHorizontalDragGestures(onDragCancel = { offset = 0f }, onDragEnd = {
            when {
                far && offset > limit * 2 -> check()
                offset >= limit -> act(right)
                offset <= -limit * 1.8f && occurrence != null -> skip()
                offset <= -limit -> act(left)
            }
            offset = 0f
        }) { change, dx ->
            change.consume()
            offset = (offset + dx).coerceIn(-back, reach)
        }
    }
    Box(Modifier.fillMaxWidth().clip(shape).then(swipe)) {
        if (offset != 0f) {
            val what = when {
                offset < 0 && occurrence != null && (left == "none" || offset <= -limit * 1.8f) -> "skip"
                offset < 0 -> left
                far && offset > limit * 2 -> "complete"
                else -> right
            }
            val first = offset > 0 && !(far && offset > limit * 2)
            Box(Modifier.matchParentSize().background(swipeColor(what, first))
                .padding(horizontal = 12.dp), contentAlignment = if (offset > 0) Alignment.CenterStart else Alignment.CenterEnd) {
                Text(if (what == "skip") "Skip" else if (what == "complete" && task.done) "Reopen" else swipeNames.getValue(what), color = swipeInk(what, first), style = type.labelLarge)
            }
        }
        Row(Modifier.fillMaxWidth().offset { IntOffset(offset.roundToInt(), 0) }
            .background(if (chosen || isTarget) colors.primaryContainer else colors.surface)
            .padding(start = (row.depth.coerceAtMost(4) * 14).dp)
            .heightIn(min = if (LocalCompact.current) 48.dp else 58.dp), verticalAlignment = Alignment.CenterVertically) {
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
                    onClick = { if (selecting) model.tick(task.id) else if (open != null) open() else model.open("task/" + task.id) },
                    onLongClickLabel = "Show options", onLongClick = { menu = true })
                .semantics {
                    stateDescription = "Level ${row.depth + 1}, ${task.completed} of ${task.total} complete"
                    if (places != null && !archived) customActions = (listOfNotNull(addStep?.let { "Add step" to it }, branch?.let { "Show only this branch" to it }) + places())
                        .map { (name, run) -> CustomAccessibilityAction(name) { run(); true } }
                }
                .padding(vertical = if (LocalCompact.current) 4.dp else 10.dp, horizontal = 2.dp), verticalArrangement = Arrangement.Center) {
                Text(highlight(task.title, query), style = type.bodyLarge,
                    color = if (blocked || task.done) colors.secondary else colors.onSurface,
                    textDecoration = if (task.done) TextDecoration.LineThrough else null)
                val words = words(query)
                // The part of its notes or links that was found.
                if (words.any { it !in folded(task.title) }) (listOf(task.notes) + task.links).firstNotNullOfOrNull { excerpt(it, words) }?.let {
                    Text(highlight(it, query), style = type.bodySmall, color = colors.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                val blockedBy = if (blocked) "Blocked by " + (model.item(task.blockedBy.first())?.title ?: "Private task") else null
                val due = task.deadline?.let { model.dueLabel(it, task.dueSoon) }
                // The day stands alone at the start of the line, and follows another word after it.
                val planned = model.plannedStart(task)?.let { model.shortDay(it) }?.let { if (blockedBy == null) it.replaceFirstChar(Char::uppercase) else it }
                val rest = listOfNotNull(
                    if (row.expandable || task.total > 1) "${task.completed} of ${task.total}" else null,
                    (task.tags.firstOrNull { tag -> words.any { it in folded(tag) } } ?: task.tags.firstOrNull())?.let { "#$it" },
                    if (task.priority != "none") task.priority.replaceFirstChar { it.uppercase() } else null,
                    task.estimateMin?.let(::duration)
                )
                // Only the deadline changes colour, and only a late one is red.
                val dueColor = if (model.overdue(task)) colors.error else if (task.dueSoon) colors.onSurface else colors.secondary
                if (blockedBy != null || planned != null || due != null || rest.isNotEmpty() || task.repeatRule != null || task.alerts.isNotEmpty()) {
                    // The time of the work, then the deadline with its flag.
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                        if (blocked) Icon(Icons.Rounded.Link, "Blocked", Modifier.iconSize(16.dp), tint = colors.secondary)
                        if (task.repeatRule != null) Icon(Icons.Rounded.Repeat, "Repeats", Modifier.iconSize(16.dp), tint = plum)
                        if (task.alerts.isNotEmpty()) Icon(Icons.Rounded.Notifications, "Reminder", Modifier.iconSize(16.dp), tint = colors.secondary)
                        val first = (listOfNotNull(blockedBy, planned) + if (due == null) rest else emptyList()).joinToString(" · ")
                        if (first.isNotEmpty()) Text(first, Modifier.spoken(first), style = type.bodySmall, color = colors.secondary)
                        if (due != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Icon(Icons.Rounded.Flag, null, Modifier.iconSize(16.dp), tint = dueColor)
                            val last = buildAnnotatedString {
                                withStyle(SpanStyle(color = dueColor)) { append(due) }
                                rest.forEach { append(" · $it") }
                            }
                            Text(last, Modifier.spoken(last.text), style = type.bodySmall, color = colors.secondary)
                        }
                    }
                }
                DropdownMenu(menu, { menu = false }, containerColor = colors.surface) {
                    fun run(action: () -> Unit) { menu = false; action() }
                    DropdownMenuItem({ Text(if (chosen) "Deselect" else "Select") }, { run { model.tick(task.id) } })
                    DropdownMenuItem({ Text("Add step") }, { run { if (addStep != null) addStep() else newStep = true } })
                    if (branch != null) DropdownMenuItem({ Text("Show only this branch") }, { run(branch) })
                    if (menu) places?.invoke()?.forEach { (name, move) -> DropdownMenuItem({ Text(name) }, { run(move) }) }
                    if (!task.done) DropdownMenuItem({ Text("Start focus") }, { run { model.focusOn(task) } })
                    DropdownMenuItem({ Text("File or nest") }, { run { model.file(task.id) } })
                    DropdownMenuItem({ Text("Deadline") }, { run { model.sheet("deadline/" + task.id) } })
                    DropdownMenuItem({ Text(WORK_ON_IT) }, { run { model.selectedDate = model.today; model.sheet("schedule/" + task.id) } })
                    if (occurrence != null) {
                        DropdownMenuItem({ Text("Skip this occurrence") }, { run { skip() } })
                        DropdownMenuItem({ Text("Postpone") }, { run { model.sheet("postpone/" + task.id + "/" + occurrence) } })
                    }
                    DropdownMenuItem({ Text("Save as template") }, { run { model.taskToTemplate(task.id) } })
                    DropdownMenuItem({ Text("Delete", color = colors.error) }, {
                        run { model.send(DeleteTasks(listOf(task.id)), "Moved to Recently Deleted") }
                    })
                }
            }
            if (row.expandable && toggle != null) IconButton(toggle, Modifier.semantics { stateDescription = if (folded) "Collapsed" else "Expanded" }) {
                Icon(if (folded) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                    (if (folded) "Show steps" else "Hide steps") + if (branch != null) " of ${task.title}" else "", Modifier.iconSize(), tint = colors.secondary)
            }
            end?.invoke()
            if (reorder != null && !archived)
                Box(reorder.size(48.dp).testTag("grip-" + task.id), contentAlignment = Alignment.Center) {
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
    // Siblings as they are shown, for the moves in the menu of each.
    val beside = remember(rows) { rows.map { it.task }.groupBy { it.parentId to it.done } }
    val scroll = rememberLazyListState()
    var drop by remember { mutableStateOf<String?>(null) }
    var nesting by remember { mutableStateOf(false) }
    val indent = with(LocalDensity.current) { NEST.toPx() }
    fun archive() {
        if (id != null && model.send(EditList(id, archived = !archived), if (archived) "List restored" else "List archived")) model.back()
    }
    Column(Modifier.fillMaxSize()) {
        val summary = if (id == null) "${roots.count { !it.done }} unfiled"
            else "${roots.sumOf { it.completed }} of ${roots.sumOf { it.total }} complete"
        Header(list?.name ?: "Inbox", if (id != null) model::back else null, summary, model.takeIf { id == null }) {
            if (!archived) {
                Action(Icons.Rounded.Search, "Search") { model.open("search") }
                if (rows.isNotEmpty()) TextButton({ if (model.selecting) model.selection = emptySet() else model.startSelecting() }) {
                    Text(if (model.selecting) "Done" else "Select")
                }
            }
            Menu(options = buildList {
                if (!archived) addAll(model.history())
                if (id != null) {
                    if (!archived) {
                        add("Edit list" to { model.sheet("editList/$id") })
                        add("Add task" to { model.sheet("capture") })
                        add("Save as template" to { model.listToTemplate(id); Unit })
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
        if (model.selecting) {
            SelectionHeading(model, rows.map { it.task.id })
        } else if (!archived) {
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (id != null) {
                    Chip("All", !ready) { ready = false }
                    Chip("Ready", ready) { ready = true }
                    Spacer(Modifier.weight(1f))
                    Action(Icons.Rounded.Add, "Add task") { model.sheet("capture") }
                } else if (rows.isNotEmpty()) model.prefs.swipeHint()?.let {
                    Icon(Icons.Rounded.Swipe, null, Modifier.iconSize(18.dp), tint = colors.secondary)
                    Text(it, color = colors.secondary, style = type.bodySmall)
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
                val handle = if (ready || archived || id == null || model.selecting) null else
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
                }, reorder = handle, isTarget = drop == task.id, inbox = id == null,
                    places = if (handle == null) null else ({ model.places(task, beside[task.parentId to task.done].orEmpty()) }),
                    branch = if (id != null && row.expandable && !archived) ({ model.open("project/" + task.id) }) else null)
            }
        }
    }
}

@Composable
internal fun SelectionHeading(model: Planner, visibleIds: List<String>) {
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
    // Until something is ticked the actions show what is coming.
    val ready = ids.isNotEmpty()
    val options = listOf(Icons.Rounded.DriveFileMove to "File", Icons.Rounded.Flag to "Deadline", Icons.Rounded.Schedule to WORK_ON_IT,
        Icons.Rounded.CheckCircleOutline to "Complete", Icons.Rounded.LocalOffer to "Tag", Icons.Rounded.PriorityHigh to "Priority", Icons.Rounded.DeleteOutline to "Delete")
    var priorities by remember { mutableStateOf(false) }
    Panel(Modifier.padding(horizontal = 12.dp, vertical = 6.dp).testTag("bulk-bar")) {
        // One row where every word fits, or more of them. Nothing waits out of sight.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val fit = (maxWidth / LocalDensity.current.fontScale / 54.dp).toInt()
            val across = if (fit >= options.size) options.size else fit.coerceIn(2, 4)
            FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = across) {
                options.forEachIndexed { i, (icon, name) ->
                    val ink = if (name == "Delete") colors.error else colors.onSurface
                    val tint = if (ready) ink else ink.copy(alpha = .38f)
                    Column(Modifier.weight(1f).clickable(ready) {
                        when (i) {
                            0 -> model.sheet("move")
                            1 -> model.sheet("deadline/bulk")
                            2 -> { model.selectedDate = model.today; model.sheet("schedule/bulk") }
                            3 -> model.toggle(ids, true)
                            4 -> model.sheet("tags")
                            5 -> priorities = true
                            else -> model.ask(if (ids.size == 1) "Delete 1 task?" else "Delete ${ids.size} tasks?",
                                "Tasks and their steps stay in Recently Deleted for 30 days.", "Delete") {
                                if (model.send(DeleteTasks(ids), if (ids.size == 1) "Task deleted" else "${ids.size} tasks deleted"))
                                    model.selection = emptySet()
                            }
                        }
                    }.padding(horizontal = 1.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(icon, null, tint = tint)
                        Text(name, style = type.labelSmall, color = tint, textAlign = TextAlign.Center)
                        if (name == "Priority") DropdownMenu(priorities, { priorities = false }, containerColor = colors.surface) {
                            for (value in listOf("high", "medium", "low", "none")) DropdownMenuItem({ Text(value.replaceFirstChar { it.uppercase() }) }, {
                                priorities = false
                                if (model.setPriority(ids, value)) model.selection = emptySet()
                            })
                        }
                    }
                }
                // The last row keeps the places of the first.
                repeat((across - options.size % across) % across) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
@Composable
fun ListsScreen(model: Planner, smart: List<SmartListView>? = null) {
    var filter by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    OnRelock(model) { filter = "" }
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
        Header("Lists", profile = model) {
            FilledIconButton(onClick = { model.sheet("newList") },
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = fillBlue, contentColor = Color.White)) {
                Icon(Icons.Rounded.Add, "New list")
            }
            Menu(options = listOf<Pair<String, () -> Unit>>("Tags" to { model.open("tags") },
                "Templates" to { model.open("templates") }, "Archived" to { model.open("archive") }) + model.history())
        }
        if (model.selecting) SelectionHeading(model, shownRows())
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
                if (filter.isEmpty()) SmartLists(model, smart)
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
                if (model.state.templates.isNotEmpty()) Section("Templates") else Spacer(Modifier.height(14.dp))
                Panel {
                    model.state.templates.take(3).forEach { entry ->
                        Line(entry.name, stepCount(entry.count), Icons.Rounded.ContentCopy) { model.open("template/" + entry.id) }
                    }
                    Line("All templates") { model.open("templates") }
                }
                Spacer(Modifier.height(14.dp))
                Line("Archived", model.state.lists.count { it.archived && it.deletedAt == null }.toString()) { model.open("archive") }
                HorizontalDivider(color = colors.outlineVariant)
                Line("Recently Deleted") { model.open("trash") }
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
