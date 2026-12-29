package com.parvg.daylight

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.parvg.daylight.track.*
import daylight.core.*
import daylight.store.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToInt

// A goal says two separate things: how it stands, and how that compares with the period before. They are never
// one number or one colour.

/** In place of an id, a goal that has not been saved yet. */
internal const val NEW_GOAL = "new"

internal fun DaylightStore.goalList(date: String? = null): List<GoalView> =
    codec.decodeFromJsonElement(codec.parseToJsonElement(goals(date)).jsonObject.getValue("goals"))
@Composable internal fun Planner.goals(): List<GoalView>? = kept("goals") { store.goalList() }

// ---- Words

internal fun counted(n: Int, one: String, many: String = one + "s") = "$n " + if (n == 1) one else many
private fun Double.plain() = if (this % 1.0 == 0.0) toInt().toString() else short()
private fun String.shortDate() = LocalDate.parse(this).label("d MMM")
internal fun span(start: String, end: String) = if (start == end) start.shortDate() else "${start.shortDate()} – ${end.shortDate()}"

/** The settings of a saved goal, as the builder holds them. */
internal fun GoalView.input() = GoalInput(id, metric, target, period, atMost, listId, tag, priority, start, end, trackerId, fieldId)

private fun Planner.tracker(id: String?) = state.tracking?.trackers?.find { it.id == id }
private fun Planner.amount(trackerId: String?, fieldId: String?, value: Double): String {
    val field = tracker(trackerId)?.field(fieldId)
    return field?.pretty(value)?.let { if (field.unit.isEmpty() && field.displayUnit.isEmpty()) "$it ${field.name.lowercase()}" else it }
        ?: (value.plain() + if (value == 1.0) " entry" else " entries")
}

/** "Finish 8 Placement tasks each week": the whole goal in one plain sentence. */
internal fun Planner.sentence(goal: GoalInput): String {
    val target = goal.target ?: 0.0
    val often = when (goal.period) {
        "day" -> "each day"
        "month" -> "each month"
        "custom" -> if (goal.start == null || goal.end == null) "on your dates" else "from ${goal.start!!.shortDate()} to ${goal.end!!.shortDate()}"
        else -> "each week"
    }
    fun about(what: String) = listOfNotNull(goal.priority?.takeIf { it != "none" }?.let { "$it-priority" }, folder(goal.listId)?.name, what,
        goal.tag?.let { "tagged #$it" }, "without a priority".takeIf { goal.priority == "none" }).joinToString(" ")
    val limit = if (goal.atMost) "at most " else ""
    return when (goal.metric) {
        "deadlines" -> if (target >= 100) "Meet every ${about("deadline")} $often" else "Meet ${target.plain()}% of ${about("deadlines")} $often"
        "planned" -> "Plan ${if (goal.atMost) "at most" else "at least"} ${duration(target.roundToInt())} of ${about("work")} $often"
        "overload" -> if (target == 0.0) "No overloaded days $often" else "At most ${counted(target.toInt(), "overloaded day")} $often"
        "tracker" -> tracker(goal.trackerId).let { t ->
            (t?.name ?: "Tracker") + if (goal.target == null) "" else ": ${if (goal.atMost) "at most" else "at least"} ${amount(goal.trackerId, goal.fieldId, target)} $often" }
        else -> "Finish $limit${target.plain()} ${about(if (target == 1.0) "task" else "tasks")} $often"
    }
}

/** The period of [start] to [end] as it is called today: "this week", "last week", or its dates. */
internal fun Planner.called(period: String, start: String, end: String): String {
    val now = today.toString()
    val running = now in start..end
    val just = LocalDate.parse(end).plusDays(1).let { next -> when (period) {
        "day" -> next == today
        "week" -> !running && end < now && ChronoUnit.DAYS.between(next, today) in 0..6
        "month" -> next.withDayOfMonth(1) == today.withDayOfMonth(1)
        else -> false
    } }
    return when {
        period == "day" && running -> "today"
        period == "day" && just -> "yesterday"
        period != "custom" && running -> "this $period"
        period != "custom" && just -> "last $period"
        else -> span(start, end)
    }
}
/** The same period up to the point of this one that has been reached. */
internal fun Planner.sofar(period: String, start: String, end: String, partial: Boolean) = called(period, start, end).let {
    if (!partial) it else if (period == "month" || '–' in it || it[0].isDigit()) "the same point of $it" else "this time $it"
}

/** Nothing was met or has passed. Until the period is over there can be deadlines to come. */
internal fun Planner.noDeadlines(period: String, start: String, end: String) =
    (if (end >= today.toString()) "No deadlines have passed yet " else "No deadlines ") + called(period, start, end)

/** What a goal leaves out, for metrics where that is a surprise. */
internal fun whatCounts(metric: String): String? = when (metric) {
    "finish" -> "A step counts only when it has a date of its own."
    "deadlines" -> "Only tasks with a deadline count, once it is met or has passed."
    "planned" -> "Only work with a time counts."
    else -> null
}

/** "6 of 8 · 75%". A percentage always stands beside what it is out of. */
internal fun Planner.progressText(goal: GoalView): String {
    val r = goal.result
    val percent = r.percent?.let { " · $it%" }.orEmpty()
    val outOf = r.outOf
    val of = if (r.atMost) "of at most" else "of"
    return when (goal.metric) {
        "deadlines" -> if (outOf == null || outOf == 0.0) noDeadlines(goal.period, r.start, r.end) else "${r.value.toInt()} of ${outOf.toInt()} met$percent"
        "planned" -> duration(r.value.roundToInt()) + outOf?.let { " $of ${duration(it.roundToInt())}" }.orEmpty() + percent + " planned".takeIf { outOf == null }.orEmpty()
        "overload" -> counted(r.value.toInt(), "day") + outOf?.let { " $of ${it.toInt()}" }.orEmpty()
        "tracker" -> if (outOf == null) amount(goal.trackerId, goal.fieldId, r.value) else {
            val f = tracker(goal.trackerId)?.field(goal.fieldId)
            val value = if (f?.unit == "min") duration(r.value.roundToInt()) else (f?.shown(r.value) ?: r.value).plain()
            "$value $of ${amount(goal.trackerId, goal.fieldId, outOf)}$percent"
        }
        else -> r.value.toInt().toString() + (outOf?.let { " $of ${it.toInt()}" } ?: " finished") + percent
    }
}

internal enum class Standing(val text: String) { Paused("Paused"), Met("Target met"), Within("Within target"), Over("Over the target"), Missed("Target not met") }

/** Where a goal stands, or null while it is simply under way or there is nothing to judge. */
internal fun standing(goal: GoalView): Standing? = goal.result.let { r -> when {
    goal.paused -> Standing.Paused
    r.met == true -> Standing.Met
    r.onTarget == null -> null
    r.atMost -> if (r.onTarget == true) Standing.Within else Standing.Over
    r.running -> null
    else -> Standing.Missed
} }

/** "2 more than this time last week", apart from whether the target is met. */
internal fun Planner.comparedText(goal: GoalView): String? {
    val then = goal.compared ?: return null
    val before = called(goal.period, then.start, then.end)
    if (then.nothing) return when (goal.metric) {
        "deadlines" -> "No deadlines $before"
        "planned" -> "No planned time $before"
        else -> "Nothing to compare with $before"
    }
    val point = sofar(goal.period, then.start, then.end, then.partial)
    if (goal.metric == "deadlines") return then.points.let { p -> if (p == null || p == 0) "Same as $point" else "${if (p > 0) "Up" else "Down"} ${counted(abs(p), "point")} on $point" }
    val n = abs(then.difference)
    if (n == 0.0) return "Same as $point"
    val more = then.difference > 0
    return when (goal.metric) {
        "planned" -> "${duration(n.roundToInt())} ${if (more) "more" else "less"}"
        "tracker" -> tracker(goal.trackerId)?.field(goal.fieldId).let { f ->
            if (f == null) "${n.plain()} ${if (more) "more" else "fewer"}" else "${f.pretty(n)} ${if (more) "more" else "less"}" }
        else -> "${n.toInt()} ${if (more) "more" else "fewer"}"
    } + " than $point"
}

/** What the Goals row of Profile says. With no goals it says what to do. */
internal fun goalsNote(goals: List<GoalView>): String {
    val active = goals.filter { !it.archived }
    val pinned = active.count { it.pinned }
    return when {
        active.isEmpty() -> "Choose something to follow"
        pinned == 0 -> counted(active.size, "goal") + " · Pin one to see it here"
        else -> "$pinned pinned" + if (active.size > pinned) " of ${active.size}" else ""
    }
}

// ---- A goal in a row

/** A thin bar for the eye only: the numbers always stand beside it. */
@Composable internal fun Meter(share: Float, color: Color, modifier: Modifier = Modifier) =
    Box(modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(colors.surfaceVariant)) {
        Box(Modifier.fillMaxWidth(share.coerceIn(0f, 1f)).fillMaxHeight().background(color, CircleShape))
    }

/** The sentence, the result, how it stands and how it compares, read as one. */
@Composable internal fun GoalSummary(model: Planner, goal: GoalView, modifier: Modifier = Modifier, title: Boolean = true) {
    val standing = standing(goal)
    Column(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (title) Text(model.sentence(goal.input()), style = type.titleMedium)
        val result = model.progressText(goal)
        Text(result, Modifier.spoken(result), style = type.bodyMedium)
        when (standing) {
            Standing.Met, Standing.Within -> Fact(Icons.Rounded.CheckCircle, standing.text, colors.tertiary)
            Standing.Over -> Fact(Icons.Rounded.Flag, standing.text, colors.error)
            Standing.Paused -> Fact(Icons.Rounded.Pause, standing.text, colors.secondary)
            Standing.Missed -> Fact(Icons.Rounded.RemoveCircleOutline, standing.text, colors.secondary)
            null -> Unit
        }
        model.comparedText(goal)?.let {
            val difference = goal.compared!!.points?.toDouble() ?: goal.compared!!.difference
            Fact(when {
                goal.compared!!.nothing || difference == 0.0 -> Icons.AutoMirrored.Rounded.TrendingFlat
                difference > 0 -> Icons.AutoMirrored.Rounded.TrendingUp
                else -> Icons.AutoMirrored.Rounded.TrendingDown
            }, it, colors.secondary)
        }
        val outOf = goal.result.outOf
        if (outOf != null && outOf > 0) Meter((goal.result.value / outOf).toFloat(), if (standing == Standing.Over) colors.error else colors.tertiary, Modifier.padding(top = 4.dp))
    }
}

// ---- Goals

private fun Planner.goalOptions(goal: GoalView, move: List<Pair<String, () -> Unit>>, archived: () -> Unit = {}): List<Pair<String, () -> Unit>> = listOf<Pair<String, () -> Unit>>(
    "Edit" to { open("editGoal/${goal.id}") },
    (if (goal.pinned) "Unpin" else "Pin to Profile") to { save(if (goal.pinned) "Goal unpinned" else "Goal pinned") { it.pinGoal(goal.id, !goal.pinned) }; Unit },
    (if (goal.paused) "Resume" else "Pause") to { save(if (goal.paused) "Goal resumed" else "Goal paused") { it.pauseGoal(goal.id, !goal.paused) }; Unit }) + move +
    ("Archive" to { if (save("Goal archived") { it.archiveGoal(goal.id, true) }) archived() })

@Composable internal fun GoalsScreen(model: Planner, provided: List<GoalView>? = null) {
    val goals = provided ?: model.goals()
    val scroll = rememberLazyListState()
    // The dragged goal, and the one whose place it takes.
    var held by remember { mutableStateOf<String?>(null) }
    var over by remember { mutableStateOf<String?>(null) }
    var past by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Header("Goals", model::back) {
            FilledIconButton({ model.open("editGoal/$NEW_GOAL") }, colors = IconButtonDefaults.filledIconButtonColors(containerColor = fillBlue, contentColor = Color.White)) {
                Icon(Icons.Rounded.Add, "New goal")
            }
        }
        if (goals == null) return
        val active = goals.filter { !it.archived }
        val archived = goals.filter { it.archived }
        fun move(id: String, to: Int) {
            val ids = active.map { it.id }.toMutableList()
            if (ids.indexOf(id) == to || to !in ids.indices) return
            ids.remove(id)
            ids.add(to, id)
            model.save("Goals reordered") { it.orderGoals(codec.encodeToString(ids)) }
        }
        if (active.isEmpty()) Empty("No goals yet", "Choose something to follow, like finishing 8 tasks each week.", "New goal") { model.open("editGoal/$NEW_GOAL") }
        LazyColumn(Modifier.fillMaxSize().testTag("goals"), scroll, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 30.dp)) {
            itemsIndexed(active, key = { _, goal -> goal.id }) { i, goal ->
                PanelRow(i, active.size) {
                    Column(Modifier.background(if (over == goal.id && held != goal.id) colors.primaryContainer else if (held == goal.id) colors.surfaceVariant else colors.surface)) {
                        if (goal.pinned) Fact(Icons.Rounded.PushPin, "Pinned to Profile", colors.secondary, Modifier.padding(start = 14.dp, top = 12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            GoalSummary(model, goal, Modifier.weight(1f).clickable { model.open("goal/${goal.id}") }.padding(14.dp))
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Menu("Options for ${model.sentence(goal.input())}", model.goalOptions(goal, listOfNotNull<Pair<String, () -> Unit>>(
                                    if (i > 0) "Move up" to { move(goal.id, i - 1) } else null, if (i < active.lastIndex) "Move down" to { move(goal.id, i + 1) } else null)))
                                // Screen readers move a goal from its menu.
                                if (active.size > 1) Box(Modifier.size(48.dp).testTag("grip-$i").clearAndSetSemantics { testTag = "grip-$i" }.pointerInput(active) {
                                    var y = 0f
                                    var from = 0f
                                    fun drop() { held = null; over = null }
                                    detectDragGesturesAfterLongPress(onDragStart = {
                                        y = 0f
                                        from = scroll.layoutInfo.visibleItemsInfo.find { it.key == goal.id }?.let { it.offset + it.size / 2f } ?: 0f
                                        held = goal.id
                                    }, onDragCancel = ::drop, onDragEnd = {
                                        val to = active.indexOfFirst { it.id == over }
                                        drop()
                                        if (to >= 0) move(goal.id, to)
                                    }) { change, by ->
                                        change.consume()
                                        y += by.y
                                        over = scroll.layoutInfo.visibleItemsInfo.filter { row -> active.any { it.id == row.key } }
                                            .minByOrNull { abs(it.offset + it.size / 2f - from - y) }?.key as String?
                                    }
                                }, contentAlignment = Alignment.Center) { Grip("Drag to reorder") }
                            }
                        }
                    }
                }
            }
            if (archived.isNotEmpty()) {
                item {
                    Row(Modifier.fillMaxWidth().expander(past) { past = !past }.heightIn(min = 48.dp).padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        SectionLabel("Archived", Modifier.weight(1f))
                        Text(archived.size.toString(), style = type.labelLarge, color = colors.secondary)
                        Icon(if (past) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.iconSize(), tint = colors.secondary)
                    }
                }
                if (past) itemsIndexed(archived, key = { _, goal -> goal.id }) { i, goal ->
                    PanelRow(i, archived.size) {
                        TrackLine(model.sentence(goal.input())) { TextButton({ model.save("Goal restored") { it.archiveGoal(goal.id, false) } }) { Text("Unarchive") } }
                    }
                }
            }
        }
    }
}

/** One goal with the tasks behind its numbers, and what is left to choose from. */
@Composable internal fun GoalScreen(model: Planner, id: String, provided: GoalView? = null) {
    val goals = if (provided != null) listOf(provided) else model.goals()
    val goal = goals?.find { it.id == id }
    Column(Modifier.fillMaxSize()) {
        Header("Goal", model::back) {
            if (goal != null) {
                TextButton({ model.open("editGoal/$id") }) { Text("Edit") }
                Menu(options = model.goalOptions(goal, emptyList(), model::back).drop(1))
            }
        }
        if (goal == null) {
            if (goals != null) Text("This goal isn’t available.", Modifier.padding(20.dp), color = colors.secondary)
            return
        }
        val r = goal.result
        LazyColumn(Modifier.fillMaxSize().testTag("goal"), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 30.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text(model.sentence(goal.input()), Modifier.padding(vertical = 8.dp).semantics { heading() }, style = type.headlineSmall)
                Panel { GoalSummary(model, goal, Modifier.padding(14.dp), title = false) }
                whatCounts(goal.metric)?.let { Hint(it, Modifier.padding(top = 8.dp)) }
            }
            if (goal.trackerId != null) item { Panel { PageLink("Open ${model.state.tracking?.trackers?.find { it.id == goal.trackerId }?.name}", counted(r.ids.size, "entry", "entries")) { model.open("tracker/${goal.trackerId}") } } }
            else {
                items("Left to choose from", r.open, model, "Nothing is waiting. Add a task or plan one for these dates.".takeIf { goal.metric == "finish" && r.running && r.met != true }, schedule = true)
                items(when (goal.metric) { "deadlines" -> "Met"; "planned" -> "Planned"; "overload" -> "Overloaded days"; else -> "Finished" }, r.ids, model, null, done = if (goal.metric == "planned" || goal.metric == "overload") emptySet() else r.ids.toSet())
            }
        }
    }
}

/** The items behind a number. Each opens where it can be moved. */
internal fun LazyListScope.items(title: String, ids: List<String>, model: Planner, none: String?, schedule: Boolean = false, done: Set<String> = emptySet()) {
    if (ids.isEmpty() && none == null) return
    item(title) { Row(Modifier.padding(top = 8.dp).semantics(mergeDescendants = true) {}) {
        SectionLabel(title, Modifier.weight(1f))
        if (ids.isNotEmpty()) Text(ids.size.toString(), style = type.labelLarge, color = colors.secondary)
    } }
    if (ids.isEmpty()) item("$title none") { Hint(none!!) }
    // The rows of one panel touch, whatever the space between the parts of the page.
    else item("$title rows") { Panel { ids.forEachIndexed { i, id ->
        if (i > 0) HorizontalDivider(color = colors.outlineVariant)
        ItemRow(model, id, schedule, id in done)
    } } }
}

/** A task, one date of a repeating task ("task@date"), or a day. Whether a date is [done] is not in the task itself. */
@Composable internal fun ItemRow(model: Planner, id: String, schedule: Boolean = false, done: Boolean = false) {
    if (id.length == 10 && id[4] == '-') return PageLink(LocalDate.parse(id).label("EEEE d MMM"), icon = Icons.Rounded.CalendarToday) {
        model.open(tasksRoute("day:$id", ProgressRequest()))
    }
    val taskId = id.substringBefore('@')
    val task = model.state.tasks.find { it.id == taskId }
    if (task == null || task.deletedAt != null) return PageLink(task?.title ?: "Deleted task", "In Recently Deleted", Icons.Rounded.DeleteOutline) { model.open("trash") }
    val date = id.substringAfter('@', "").take(10)
    val note = listOfNotNull(model.folder(task.listId)?.name, if (date.isNotEmpty()) LocalDate.parse(date).label("EEE d MMM") else null,
        task.deadline?.takeIf { date.isEmpty() }?.let { model.dueLabel(it, false) }).joinToString(" · ")
    // The sheet starts on today. Plan, which may be the page before, gets its own date back.
    var was by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(model.modal) { was?.takeIf { model.modal == null }?.let { model.selectedDate = LocalDate.parse(it); was = null } }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            PageLink(task.title, note.ifEmpty { null }, if (task.done || done) Icons.Rounded.CheckCircle else null, "Done") {
                model.nextId = id.takeIf { '@' in it }
                model.open("task/$taskId")
            }
        }
        // Planning from here would be for every date. The row opens this one, where only it can be changed.
        if (schedule && !task.done && date.isEmpty()) Action(Icons.Rounded.EditCalendar, "Plan time for ${task.title}") {
            was = model.selectedDate.toString()
            model.selectedDate = model.today
            model.sheet("schedule/$taskId")
        }
    }
}
