@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.parvg.daylight

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import daylight.core.*
import daylight.store.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.math.abs

/** What the person did to the view of one project. */
internal class ProjectPlace(folded: Set<String> = emptySet(), hide: Boolean = false, var row: Int = 0, var offset: Int = 0) {
    var folded by mutableStateOf(folded)
    var hide by mutableStateOf(hide)
    fun text() = "$hide $row $offset " + folded.joinToString(" ")
    companion object {
        fun of(text: String): ProjectPlace {
            val parts = text.split(' ').filter { it.isNotEmpty() }
            return if (parts.size < 3) ProjectPlace() else ProjectPlace(parts.drop(3).toSet(), parts[0].toBoolean(), parts[1].toInt(), parts[2].toInt())
        }
    }
}

/** The tasks it is in, outermost first. */
internal fun Planner.parents(task: Task): List<Task> = generateSequence(item(task.parentId)) { item(it.parentId) }.toList().asReversed()

/** The tasks a step is in, as a way back. Each opens its own branch. */
@Composable internal fun WayBack(model: Planner, parents: List<Task>, modifier: Modifier = Modifier) {
    if (parents.isEmpty()) return
    FlowRow(modifier.testTag("path"), verticalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically) {
        for (parent in parents) Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.clickable(onClickLabel = "Open its project", role = Role.Button) { model.open("project/" + parent.id) }.heightIn(min = 48.dp).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                Text(parent.title, Modifier.widthIn(max = 300.dp), style = type.bodyMedium, color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text("›", Modifier.clearAndSetSemantics {}, color = colors.secondary)
        }
    }
}

// ---- Moving a step

private fun Planner.moveStep(id: String, where: String, target: String? = null) =
    save("Step moved") { it.moveSteps(codec.encodeToString(StepMove(listOf(id), where, target))) }

/** Where [task] can go from its menu, and from a screen reader. [beside] are its siblings as they are shown. */
internal fun Planner.places(task: Task, beside: List<Task>): List<Pair<String, () -> Unit>> {
    val at = beside.indexOfFirst { it.id == task.id }
    val before = beside.getOrNull(at - 1)
    val after = beside.getOrNull(at + 1).takeIf { at >= 0 }
    fun move(name: String, where: String, target: String?): Pair<String, () -> Unit> = name to { moveStep(task.id, where, target); Unit }
    return listOfNotNull(before?.let { move("Move up", "before", it.id) }, after?.let { move("Move down", "after", it.id) },
        before?.let { move("Move into “${it.title}”", "into", it.id) }, item(task.parentId)?.let { move("Move out of “${it.title}”", "out", null) })
}

/** Beside or inside any other step of the project: first which one, then where. */
@Composable private fun MoveTo(model: Planner, root: Task, task: Task, steps: List<Task>, close: () -> Unit) {
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    fun go(where: String, to: String) { close(); model.moveStep(task.id, where, to) }
    val to = model.item(target)
    if (to == null) TaskPicker(model, "Move “${task.title}”", { it.id != task.id && model.parents(it).none { parent -> parent.id == task.id } }, close, listOf(root) + steps) {
        if (it == root.id) go("into", it) else target = it
    }
    else AlertDialog(onDismissRequest = close, title = { Text("Move “${task.title}”") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            for ((name, where) in listOf("Before" to "before", "After" to "after", "Inside" to "into")) Line("$name “${to.title}”") { go(where, to.id) }
        }
    }, confirmButton = { TextButton(close) { Text("Cancel") } })
}

/** Where a dragged step would land: beside the step [on], [into] it, or [out] beside the task that one is in. */
private class StepDrop(val on: String, val into: Boolean, val out: Boolean, val below: Boolean)

/** Drags the step [id] by its grip after a long press. A level to the right goes inside, a level to the left goes out. */
@Composable private fun Modifier.dragRow(id: String, rows: List<ProjectRow>, scroll: LazyListState, show: (StepDrop?) -> Unit, drop: (StepDrop) -> Unit): Modifier {
    val level = with(LocalDensity.current) { NEST.toPx() }
    return pointerInput(id, rows) {
        var x = 0f
        var y = 0f
        var from = 0f
        var over: StepDrop? = null
        fun reset() { over = null; show(null) }
        // Never beside or inside a step of its own.
        val at = rows.indexOfFirst { it.id == id }
        val own = rows.drop(at + 1).takeWhile { it.depth > rows[at].depth }.mapTo(hashSetOf(id)) { it.id }
        val open = rows.mapTo(hashSetOf<Any>()) { it.id } - own
        detectDragGesturesAfterLongPress(onDragStart = {
            x = 0f
            y = 0f
            from = scroll.layoutInfo.visibleItemsInfo.find { it.key == id }?.let { it.offset + it.size / 2f } ?: 0f
        }, onDragCancel = ::reset, onDragEnd = { over?.let(drop); reset() }) { change, moved ->
            change.consume()
            x += moved.x
            y += moved.y
            val near = scroll.layoutInfo.visibleItemsInfo.filter { it.key in open || it.key == id }.minByOrNull { abs(it.offset + it.size / 2f - from - y) }
            over = near?.takeIf { it.key != id }?.let { StepDrop(it.key as String, x > level, x < -level, y > 0) }
            show(over)
        }
    }
}

// ---- The project

private class ProjectAnswer(val project: ProjectView?)

/** One project, or one branch of it, with its steps in place at every level. */
@Composable internal fun ProjectScreen(model: Planner, id: String, provided: ProjectView? = null) {
    val root = model.item(id)
    if (root == null) {
        Column { Header("Project", model::back); Text("This task is no longer available.", Modifier.padding(20.dp)) }
        return
    }
    // The planner keeps it while the app is open, the phone after that.
    val place = remember(id) { model.projects.getOrPut(id) { ProjectPlace.of(model.leftAt.getString("project/$id", null).orEmpty()) } }
    fun keep() = model.leftAt.edit().putString("project/$id", place.text()).apply()
    val readOnly = model.folder(root.listId)?.archived == true
    var adding by rememberSaveable { mutableStateOf<String?>(null) }
    var moving by rememberSaveable { mutableStateOf<String?>(null) }
    var drop by remember { mutableStateOf<StepDrop?>(null) }
    val project = provided ?: model.kept("project" to (id to place.hide)) {
        ProjectAnswer(runCatching { codec.decodeFromJsonElement<ProjectView>(codec.parseToJsonElement(model.store.project(id, place.hide)).jsonObject.getValue("project")) }.getOrNull())
    }?.project
    Column(Modifier.fillMaxSize()) {
        Header(root.title, model::back, "${root.completed} of ${root.total} complete") {
            TextButton({ model.open("task/$id") }) { Text("Details") }
            Menu(options = model.history())
        }
        WayBack(model, model.parents(root), Modifier.padding(horizontal = 16.dp))
        if (project == null) return
        val rows = remember(project, model.state) { project.rows.filter { model.item(it.id) != null } }
        val folds = remember(rows) { rows.filterIndexed { i, row -> rows.getOrNull(i + 1)?.parentId == row.id }.mapTo(hashSetOf()) { it.id } }
        val folded = place.folded
        val shown = remember(rows, folded) {
            var under = Int.MAX_VALUE
            rows.filter { row -> (row.depth <= under).also { if (it) under = if (row.id in folded) row.depth else Int.MAX_VALUE } }
        }
        // Where each step is now. The rows are read in the background, so a second quick move can come before they show the first.
        val beside = remember(rows, model.state) { rows.map { model.item(it.id)!! }.sortedBy { it.order }.groupBy { it.parentId } }
        val done = if (place.hide) project.hidden else rows.count { it.done }
        val scroll = rememberLazyListState(place.row, place.offset)
        DisposableEffect(place) { onDispose { place.row = scroll.firstVisibleItemIndex; place.offset = scroll.firstVisibleItemScrollOffset; keep() } }
        LaunchedEffect(place.folded, place.hide) { keep() }
        if (model.selecting) SelectionHeading(model, shown.map { it.id })
        else if (folds.isNotEmpty() || done > 0) FlowRow(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (done > 0) Chip(if (place.hide) "Show $done completed" else "Hide $done completed", place.hide) { place.hide = !place.hide }
            if (folds.any { it !in folded }) Chip("Collapse all") { place.folded = folded + folds }
            if (folds.any { it in folded }) Chip("Expand all") { place.folded = folded - folds }
        }
        fun add(parent: String) { adding = parent; place.folded = place.folded - parent }
        LazyColumn(Modifier.fillMaxSize().testTag("project"), scroll, PaddingValues(start = 20.dp, top = 6.dp, end = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            // The box for a new step stands where the step will be: after the last one in its task.
            val into = if (adding == id) shown.size else shown.indexOfFirst { it.id == adding }.let { at ->
                if (at < 0) -1 else at + 1 + shown.drop(at + 1).takeWhile { it.depth > shown[at].depth }.size }
            fun steps(from: Int, to: Int) = items(shown.subList(from, to), { it.id }) { row ->
                val task = model.item(row.id) ?: return@items
                if (drop?.on == row.id && !drop!!.below.and(!drop!!.into)) DropNote(drop!!)
                TaskLine(model, BranchRow(task, row.depth - 1, row.id in folds), row.id in folded, { place.folded = if (row.id in folded) folded - row.id else folded + row.id },
                    readOnly, reorder = if (readOnly || model.selecting) null else Modifier.dragRow(row.id, shown, scroll, { drop = it }) { to ->
                        val on = shown.find { it.id == to.on } ?: return@dragRow
                        if (to.into) model.moveStep(row.id, "into", on.id)
                        else if (to.out && on.parentId != id && on.parentId != row.id) model.moveStep(row.id, "after", on.parentId)
                        else model.moveStep(row.id, if (to.below) "after" else "before", on.id)
                    }, isTarget = drop?.on == row.id,
                    places = { (model.item(row.id) ?: task).let { model.places(it, beside[it.parentId].orEmpty()) } + ("Move to…" to { moving = row.id }) },
                    addStep = { add(row.id) }, branch = { model.open("project/" + row.id) })
                if (drop?.on == row.id && drop!!.below && !drop!!.into) DropNote(drop!!)
            }
            steps(0, if (into < 0) shown.size else into)
            if (into >= 0) {
                item("new") { NewStepField(model, model.item(adding), if (adding == id) 0 else shown.first { it.id == adding }.depth) { adding = null } }
                steps(into, shown.size)
            }
            if (!readOnly && adding != id) item("add") {
                if (rows.isEmpty()) Text(if (done > 0) "Every step is completed." else "No steps yet", Modifier.padding(vertical = 8.dp), color = colors.secondary)
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { add(id) }.heightIn(min = 52.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Add, null, Modifier.iconSize(20.dp), tint = colors.primary)
                    Text("Add step", style = type.titleMedium, color = colors.primary)
                }
            }
        }
        model.item(moving)?.let { task -> MoveTo(model, root, task, rows.mapNotNull { model.item(it.id) }) { moving = null } }
    }
}

@Composable private fun DropNote(drop: StepDrop) = Text(if (drop.into) "Move inside" else if (drop.out) "Move out" else "Move here", color = colors.primary, style = type.labelMedium)

/** A box for the next step. It stays open, so several can be typed one after another. */
@Composable private fun NewStepField(model: Planner, parent: Task?, depth: Int, close: () -> Unit) {
    if (parent == null) return
    var text by rememberSaveable(parent.id) { mutableStateOf("") }
    val field = remember { FocusRequester() }
    LaunchedEffect(parent.id) { runCatching { field.requestFocus() } }
    fun add() { if (text.isNotBlank() && model.send(CreateTask(text.trim(), parentId = parent.id, listId = parent.listId), "Step added")) text = "" }
    val label = "New step in ${parent.title}"
    Row(Modifier.fillMaxWidth().background(colors.surface, shape).padding(start = (14 + depth.coerceAtMost(4) * 14).dp), verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(text, { text = it }, Modifier.weight(1f).heightIn(min = 52.dp).padding(vertical = 14.dp).focusRequester(field).semantics { contentDescription = label },
            textStyle = type.bodyLarge.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary), singleLine = true,
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Next), keyboardActions = KeyboardActions(onAny = { add() }),
            decorationBox = { input -> Box { if (text.isEmpty()) Text(label, Modifier.clearAndSetSemantics {}, style = type.bodyLarge, color = colors.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis); input() } })
        TextButton(::add, enabled = text.isNotBlank()) { Text("Add") }
        Action(Icons.Rounded.Close, "Stop adding steps", close)
    }
}

// ---- Tasks that became ready

/** The tasks that one change made ready, when there is more than one. */
@Composable internal fun ReadyScreen(model: Planner, ids: List<String>) {
    val tasks = ids.mapNotNull(model::item)
    Column(Modifier.fillMaxSize()) {
        Header("Ready to start", model::back, counted(tasks.size, "task"))
        if (model.selecting) SelectionHeading(model, tasks.map { it.id })
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(tasks, { it.id }) { TaskLine(model, BranchRow(it, 0, false)) }
        }
    }
}
