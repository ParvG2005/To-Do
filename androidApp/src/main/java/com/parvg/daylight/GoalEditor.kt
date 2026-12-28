package com.parvg.daylight

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.parvg.daylight.track.*
import daylight.core.*
import daylight.store.saveGoal
import kotlinx.serialization.encodeToString

// The goal builder. The goal always stands in one plain sentence above "Save goal", and nothing is saved before it.

private class Metric(val id: String, val title: String, val note: String, val start: GoalInput)
private val metrics = listOf(
    Metric("finish", "Finish tasks", "How many you complete", GoalInput(metric = "finish", target = 5.0, period = "week")),
    Metric("deadlines", "Meet deadlines", "The share done by its deadline", GoalInput(metric = "deadlines", target = 90.0, period = "week")),
    Metric("tracker", "Use a tracker", "What you log there", GoalInput(metric = "tracker")),
    Metric("planned", "Plan time", "The hours you set aside", GoalInput(metric = "planned", target = 300.0, period = "week")),
    Metric("overload", "Avoid full days", "Days with more planned than their capacity", GoalInput(metric = "overload", target = 1.0, period = "week", atMost = true)))

@Composable internal fun GoalEditorScreen(model: Planner, id: String, provided: List<GoalView>? = null) {
    val goals = provided ?: model.goals()
    val old = goals?.find { it.id == id }
    Column(Modifier.fillMaxSize()) {
        Header(if (id == NEW_GOAL) "New goal" else "Edit goal", model::back)
        when {
            goals == null -> Unit
            id != NEW_GOAL && old == null -> Text("This goal isn’t available.", Modifier.padding(20.dp), color = colors.secondary)
            else -> GoalForm(model, old, goals)
        }
    }
}

@Composable private fun GoalForm(model: Planner, old: GoalView?, goals: List<GoalView>) {
    var goal by draft("goal") { old?.input() ?: metrics.first().start }
    fun save() {
        if (model.save(if (old == null) "Goal added" else "Goal changed") { it.saveGoal(codec.encodeToString(goal)) }) model.back()
    }
    @Composable fun Ready() = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (goal.metric != "tracker" || goal.trackerId != null)
            model.sentence(goal).let { Text(it, Modifier.spoken(it).semantics { liveRegion = LiveRegionMode.Polite }, style = type.titleLarge) }
        if (old != null) Hint("A new target counts from today. Earlier results keep theirs.")
        Primary("Save goal", goal.metric != "tracker" || goal.trackerId != null, ::save)
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The sentence stays in sight while there is room for it.
        val pinned = maxHeight > 560.dp
        Column {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (old == null) {
                    SectionLabel("What to follow")
                    Panel { metrics.forEachIndexed { i, metric ->
                        if (i > 0) HorizontalDivider(color = colors.outlineVariant)
                        Pick(metric.title, metric.note, goal.metric == metric.id) { if (goal.metric != metric.id) goal = metric.start }
                    } }
                } else Hint("${metrics.first { it.id == goal.metric }.title}. To follow something else, add a new goal.")
                if (goal.metric == "tracker") TrackerPart(model, goal, old, goals) { goal = it }
                else {
                    Target(goal) { goal = it }
                    if (goal.metric != "overload") Scope(model, goal) { goal = it }
                    // One day can't hold several overloaded days.
                    Often(model, goal, if (goal.metric == "overload") listOf("week", "month", "custom") else listOf("day", "week", "month", "custom")) { goal = it }
                }
                if (!pinned) Ready()
            }
            if (pinned) {
                HorizontalDivider(color = colors.outlineVariant)
                Box(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) { Ready() }
            }
        }
    }
}

/** One of several choices, read with its state. */
@Composable internal fun Pick(title: String, note: String?, on: Boolean, enabled: Boolean = true, choose: () -> Unit) =
    TrackLine(title, note, Modifier.selectable(on, enabled, Role.RadioButton, onClick = choose)) { RadioButton(on, null, enabled = enabled) }

/** A whole number that can be typed or stepped. */
@Composable internal fun Count(label: String, value: Int, step: Int = 1, least: Int = 0, most: Int = 999, change: (Int) -> Unit) {
    var text by rememberSaveable(label) { mutableStateOf(value.toString()) }
    if ((text.toIntOrNull() ?: 0) != value) text = value.toString()
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(text, { if (it.length <= 4 && it.all(Char::isDigit)) { text = it; change((it.toIntOrNull() ?: 0).coerceAtMost(most)) } }, Modifier.weight(1f),
            label = { Text(label) }, singleLine = true, shape = shape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        IconButton({ change((value - step).coerceAtLeast(least)) }, enabled = value > least) { Icon(Icons.Rounded.Remove, "Less, $label", Modifier.iconSize()) }
        IconButton({ change((value + step).coerceAtMost(most)) }, enabled = value < most) { Icon(Icons.Rounded.Add, "More, $label", Modifier.iconSize()) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun Direction(atMost: Boolean, change: (Boolean) -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Chip("At least", !atMost) { change(false) }
    Chip("At most", atMost) { change(true) }
}

@Composable private fun Target(goal: GoalInput, change: (GoalInput) -> Unit) {
    SectionLabel("Target", Modifier.padding(top = 10.dp))
    Panel { Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val target = (goal.target ?: 0.0).toInt()
        fun to(value: Int) = change(goal.copy(target = value.toDouble()))
        when (goal.metric) {
            "finish" -> { Direction(goal.atMost) { change(goal.copy(atMost = it)) }; Count("Tasks", target, least = if (goal.atMost) 0 else 1, change = ::to) }
            "deadlines" -> { Count("Percent met", target, 5, 1, 100, ::to); Hint("Out of the deadlines that were met or have passed.") }
            "planned" -> {
                Direction(goal.atMost) { change(goal.copy(atMost = it)) }
                Count("Hours", target / 60, most = 744) { to(it * 60 + target % 60) }
                Count("Minutes", target % 60, 15, 0, 59) { to(target / 60 * 60 + it) }
            }
            else -> { Count("Overloaded days at most", target, change = ::to); Hint("A day is overloaded when more is planned than its capacity. All your work counts.") }
        }
    } }
}

@Composable private fun Scope(model: Planner, goal: GoalInput, change: (GoalInput) -> Unit) {
    SectionLabel("Which tasks", Modifier.padding(top = 10.dp))
    Panel { ScopeRows(model, goal.listId, goal.tag, goal.priority) { list, tag, priority -> change(goal.copy(listId = list, tag = tag, priority = priority)) } }
}

/** List, tag and priority, each "All" until something is chosen. */
@Composable internal fun ScopeRows(model: Planner, list: String?, tag: String?, priority: String?, change: (String?, String?, String?) -> Unit) {
    val lists = model.lists.filter { !it.isPrivate || model.state.unlocked }.map { it.id to it.name }
    ChooseSetting<String?>("List", list, listOf(null to "All") + lists) { change(it, tag, priority) }
    HorizontalDivider(color = colors.outlineVariant)
    ChooseSetting<String?>("Tag", tag, listOf(null to "All") + (model.visible.flatMap { it.tags } + listOfNotNull(tag)).distinct().sorted().map { it to "#$it" }) { change(list, it, priority) }
    HorizontalDivider(color = colors.outlineVariant)
    ChooseSetting<String?>("Priority", priority, listOf(null to "All", "high" to "High", "medium" to "Medium", "low" to "Low", "none" to "None")) { change(list, tag, it) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun Often(model: Planner, goal: GoalInput, periods: List<String>, change: (GoalInput) -> Unit) {
    SectionLabel("How often", Modifier.padding(top = 10.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (period in periods) Chip(when (period) { "day" -> "Each day"; "week" -> "Each week"; "month" -> "Each month"; else -> "Your dates" }, goal.period == period) {
            change(goal.copy(period = period, start = if (period == "custom") goal.start ?: model.today.toString() else null,
                end = if (period == "custom") goal.end ?: model.today.plusDays(29).toString() else null))
        }
    }
    if (goal.period == "custom") Dates(model, goal.start ?: model.today.toString(), goal.end ?: model.today.toString()) { start, end -> change(goal.copy(start = start, end = end)) }
}

/** A first and a last day. Moving one past the other takes it along. */
@Composable internal fun Dates(model: Planner, start: String, end: String, change: (String, String) -> Unit) {
    val first = datePicker(model, start) { change(it, maxOf(it, end)) }
    val last = datePicker(model, end) { change(minOf(it, start), it) }
    fun day(date: String) = java.time.LocalDate.parse(date).label("EEE d MMM")
    DatePair({ DateBox("From", day(start), it, first) }, { DateBox("Through", day(end), it, last) })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun TrackerPart(model: Planner, goal: GoalInput, old: GoalView?, goals: List<GoalView>, change: (GoalInput) -> Unit) {
    val trackers = model.state.tracking?.activeItems.orEmpty().filter { !it.locked }
    if (old == null) {
        SectionLabel("Which tracker", Modifier.padding(top = 10.dp))
        if (trackers.isEmpty()) {
            Hint("You have no trackers yet.")
            OutlinedButton({ model.sheet("trackNew") }, shape = shape) { Text("Start a tracker") }
        } else Panel { trackers.forEachIndexed { i, t ->
            val here = goals.any { it.trackerId == t.id }
            if (i > 0) HorizontalDivider(color = colors.outlineVariant)
            Pick(t.name, if (here) "Its goal is already here" else t.goal?.let { "Has a goal: ${t.amount(it.target)}" } ?: "No goal yet", goal.trackerId == t.id, !here) {
                // Without a target the goal the tracker has is used as it is.
                change(GoalInput(metric = "tracker", trackerId = t.id).let { if (t.goal == null) it.copy(target = 1.0, period = "day") else it })
            }
        } }
    }
    val tracker = trackers.find { it.id == goal.trackerId } ?: return
    val own = tracker.goal
    if (own != null) {
        val same = goal.target == null
        Panel {
            Column(Modifier.padding(14.dp)) {
                Text("${tracker.name} already has a goal, and this uses it", style = type.titleMedium)
                val now = model.sentence(GoalInput(metric = "tracker", target = own.target, period = own.period, atMost = own.atMost, start = own.start, end = own.end, trackerId = tracker.id, fieldId = own.fieldId))
                Hint("$now. It is never copied, so a change here also changes the tracker.", Modifier.padding(top = 4.dp))
            }
            if (old == null) {
                HorizontalDivider(color = colors.outlineVariant)
                Toggle("Change its target", null, !same) { on ->
                    change(if (on) goal.copy(target = own.target, period = own.period, atMost = own.atMost, start = own.start, end = own.end, fieldId = own.fieldId)
                        else GoalInput(metric = "tracker", trackerId = tracker.id))
                }
            }
        }
        if (same) return
    }
    SectionLabel("Target", Modifier.padding(top = 10.dp))
    Panel { Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val field = tracker.field(goal.fieldId)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // A goal keeps the field it had, so entries can only be chosen while there is none.
            if (own?.fieldId == null) Chip("Entries", goal.fieldId == null) { change(goal.copy(fieldId = null)) }
            tracker.fields.filter { !it.hidden && it.type in setOf("count", "duration", "number", "derived") }.forEach { f ->
                Chip("${f.name} total", goal.fieldId == f.id) { change(goal.copy(fieldId = f.id)) }
            }
        }
        Direction(goal.atMost) { change(goal.copy(atMost = it)) }
        var text by rememberSaveable(goal.trackerId, field?.id) { mutableStateOf((goal.target ?: 1.0).let { field?.shown(it) ?: it }.short(3)) }
        TrackInput(field?.displayUnit?.takeIf(String::isNotBlank)?.let { "Amount in $it" } ?: "Amount", text, number = true) {
            text = it
            val n = it.replace(',', '.').toDoubleOrNull() ?: 0.0
            change(goal.copy(target = if (field == null) n else TrackMath.convert(n, field.displayUnit, field.unit)))
        }
    } }
    Often(model, goal, listOf("day", "week", "month", "custom"), change)
}
