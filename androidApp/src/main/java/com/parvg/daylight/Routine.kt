package com.parvg.daylight

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import daylight.core.*
import kotlinx.serialization.json.encodeToJsonElement
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

// Two optional routines on Today, both off until the user turns them on: up to three priorities in the morning, and a
// look at what is left in the evening. The choice and the day's priorities stay on this phone, as ids only.

internal const val MORNING = "morning"
internal const val EVENING = "evening"
private const val PRIORITIES = 3
private val Planner.kept get() = app.getSharedPreferences("today", 0)

/** Whether [name] is on today. Weekdays and weekends are set apart in Preferences. */
internal fun Planner.routine(name: String) = prefs.today.has(name)
internal fun Routine.has(name: String) = if (name == MORNING) morning else evening
/** Turns it on or off for every day. */
internal fun Planner.setRoutine(name: String, on: Boolean) {
    fun Routine.with() = codec.encodeToJsonElement(if (name == MORNING) copy(morning = on) else copy(evening = on))
    prefer((if (name == MORNING) "Morning priorities " else "Evening wrap-up ") + if (on) "on" else "off", "weekday" to prefs.weekday.with(), "weekend" to prefs.weekend.with())
}

/** The tasks chosen for [date]. Any other day has none. */
internal fun Planner.priorities(date: LocalDate): List<String> =
    kept.getString("priorities", null)?.split(' ')?.takeIf { it.first() == date.toString() }?.drop(1).orEmpty()
private fun Planner.setPriorities(date: LocalDate, ids: List<String>) =
    kept.edit().putString("priorities", (listOf(date.toString()) + ids).joinToString(" ")).apply()

/** Evening starts when working hours end, or at 6 PM. */
internal fun Planner.isEvening() = now.toLocalTime() >= LocalTime.parse(state.settings.workHours?.end ?: "18:00")

/** The morning and evening parts of Today, for whoever turned them on. */
@Composable internal fun Routines(model: Planner, day: DayPlan, overdue: List<PlanEvent>, unscheduled: List<Task>) {
    val evening = model.isEvening()
    var chosen by remember(model.today) { mutableStateOf(model.priorities(model.today)) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    OnRelock(model) { open = null }
    val tasks = chosen.mapNotNull(model::item)
    if (model.routine(MORNING)) {
        if (tasks.isNotEmpty()) Panel(Modifier.padding(bottom = 6.dp).testTag("priorities")) {
            Row(Modifier.fillMaxWidth().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("Priorities", Modifier.weight(1f))
                TextButton({ open = MORNING }) { Text("Change") }
            }
            tasks.forEach { task ->
                HorizontalDivider(color = colors.outlineVariant)
                // A repeating task is done for today when today's date of it is.
                val event = day.events.firstOrNull { it.taskId == task.id && it.occurrenceId != null }
                val done = event?.done ?: task.done
                Row(Modifier.fillMaxWidth().clickable { model.nextId = event?.occurrenceId; model.open("task/" + task.id) }.heightIn(min = 52.dp).padding(end = 14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ model.toggle(listOf(task.id), !done, event?.occurrenceId ?: task.nextOccurrenceId) }) {
                        Icon(if (done) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                            (if (done) "Reopen " else "Complete ") + task.title, Modifier.iconSize(), tint = if (done) colors.tertiary else colors.secondary)
                    }
                    Text(task.title, Modifier.weight(1f).padding(vertical = 8.dp), style = type.bodyLarge, textDecoration = if (done) TextDecoration.LineThrough else null)
                }
            }
        } else if (!evening) RoutineLine("Choose today’s priorities", Icons.Rounded.WbTwilight) { open = MORNING }
    }
    if (model.routine(EVENING) && evening) RoutineLine("See what is left today", Icons.Rounded.NightsStay) { open = EVENING }
    when (open) {
        MORNING -> PrioritySheet(model, day, overdue, unscheduled, chosen, { open = null }) { model.setPriorities(model.today, it); chosen = it; open = null }
        EVENING -> EveningSheet(model, day) { open = null }
    }
}
@Composable private fun RoutineLine(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, open: () -> Unit) =
    Panel(Modifier.padding(bottom = 6.dp)) { Line(title, icon = icon, onClick = open) }

@Composable private fun CheckRow(title: String, note: String, on: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(on, enabled = enabled, role = Role.Checkbox, onValueChange = change).heightIn(min = 52.dp).padding(end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(on, null, Modifier.padding(horizontal = 12.dp), enabled = enabled)
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(title, style = type.bodyLarge, color = if (enabled) colors.onSurface else colors.secondary)
            if (note.isNotEmpty()) Text(note, style = type.bodySmall, color = colors.secondary)
        }
    }
}

@Composable private fun PrioritySheet(model: Planner, day: DayPlan, overdue: List<PlanEvent>, unscheduled: List<Task>, before: List<String>,
                                      close: () -> Unit, save: (List<String>) -> Unit) {
    var picked by rememberSaveable { mutableStateOf(ArrayList(before)) }
    val events = (day.events.filter { !it.done } + overdue).filter { !it.locked }.distinctBy { it.taskId }
    val offered = events.mapNotNull { e -> model.item(e.taskId)?.let { it to model.plannedNote(e) } } +
        unscheduled.filter { task -> events.none { it.taskId == task.id } }.map { it to "" }
    val rest = before.filter { id -> offered.none { it.first.id == id } }.mapNotNull(model::item).map { it to "" }
    val chosen = picked.filter { id -> (rest + offered).any { it.first.id == id } }
    val none = offered.isEmpty() && rest.isEmpty()
    PlanSheet(close, foot = {
        Primary(when { none -> "Done"; chosen.isEmpty() -> if (before.isEmpty()) "Nothing selected" else "Clear priorities"
            chosen.size == 1 -> "Save 1 priority"; else -> "Save ${chosen.size} priorities" }, none || chosen != before) { if (none) close() else save(chosen) }
    }) {
        Text("Today’s priorities", style = type.headlineMedium)
        Text("Choose up to three. The rest of the day stays as planned.", style = type.bodyMedium, color = colors.secondary)
        if (none) Text("Nothing is open today.", style = type.bodyLarge)
        else Panel {
            (rest + offered).forEachIndexed { i, (task, note) ->
                if (i > 0) HorizontalDivider(color = colors.outlineVariant)
                val on = task.id in chosen
                CheckRow(task.title, note, on, on || chosen.size < PRIORITIES) { picked = ArrayList(if (it) chosen + task.id else chosen - task.id) }
            }
        }
    }
}
private fun Planner.plannedNote(e: PlanEvent) = when {
    e.kind == "deadline" -> "Due ${shortDay(e.start)}"
    e.block?.time != null -> time(startOf(e).toLocalTime().toString())
    else -> "Any time today"
}

/** What is still open today. Only ticked work moves, all of it with one Undo, and no deadline changes. */
@Composable private fun EveningSheet(model: Planner, day: DayPlan, close: () -> Unit) {
    val open = day.events.filter { !it.done && !it.locked && model.item(it.taskId) != null }
    val work = open.filter { it.kind == "block" && it.block != null }
    val rest = open.filter { e -> e !in work && work.none { it.taskId == e.taskId && it.occurrenceId == e.occurrenceId } }.distinctBy { it.taskId to it.occurrenceId }
    fun key(e: PlanEvent) = e.taskId + "/" + e.occurrenceId.orEmpty() + "/" + e.block?.id
    var ticked by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var date by rememberSaveable { mutableStateOf(model.today.plusDays(1).toString()) }
    val chosen = work.filter { key(it) in ticked }
    val target = LocalDate.parse(date)
    val name = if (target == model.today.plusDays(1)) "tomorrow" else target.format(DateTimeFormatter.ofPattern("EEE d MMM"))
    PlanSheet(close, foot = {
        if (work.isEmpty()) return@PlanSheet Primary("Done", action = close)
        Primary(if (chosen.isEmpty()) "Nothing selected" else "Move ${chosen.size} to $name", chosen.isNotEmpty()) {
            val moves = chosen.mapNotNull { e ->
                val start = model.startOf(e)
                model.previewMove(model.moveOf(e, target.atTime(start.toLocalTime())))?.let {
                    EditBlock(e.taskId, it.block, e.occurrenceId, if (e.occurrenceId == null) "all" else "one") }
            }
            if (moves.size < chosen.size) model.error = "Some of this work can’t be moved. Open its task to change it."
            else if (model.sendAll(moves, "${moves.size} moved to $name")) {
                val over = model.schedule(target).days.single().over
                if (over > 0) model.toast("${moves.size} moved to $name · That day is over by ${duration(over)}", model.message?.change)
                close()
            }
        }
    }) {
        Text("What is left today", style = type.headlineMedium)
        if (open.isEmpty()) Text("Everything planned for today is done.", style = type.bodyLarge)
        if (work.isNotEmpty()) {
            Section("Still open", work.size.toString())
            Panel {
                work.forEachIndexed { i, e ->
                    if (i > 0) HorizontalDivider(color = colors.outlineVariant)
                    CheckRow(model.item(e.taskId)?.title.orEmpty(), listOfNotNull(model.plannedNote(e), duration(e.minutes).takeIf { e.minutes > 0 }).joinToString(" · "),
                        key(e) in ticked) { on -> ticked = ArrayList(if (on) ticked + key(e) else ticked - key(e)) }
                }
            }
            Text("Choose what to move. It keeps its time of day, and deadlines do not change.", style = type.bodySmall, color = colors.secondary)
            Panel { PickDate("Move to", date, model) { if (it > model.today.toString()) date = it } }
        }
        if (rest.isNotEmpty()) {
            Section("Also open today", rest.size.toString())
            Panel {
                rest.forEachIndexed { i, e ->
                    if (i > 0) HorizontalDivider(color = colors.outlineVariant)
                    Line(model.item(e.taskId)?.title.orEmpty(), model.plannedNote(e)) { close(); model.nextId = e.occurrenceId; model.open("task/" + e.taskId) }
                }
            }
        }
    }
}
