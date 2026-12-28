package com.parvg.daylight

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import daylight.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

// Two different warnings: work at the same time, and a day with more work than its capacity.

/** Two things at one time, the earlier one first. */
internal data class Clash(val first: PlanEvent, val second: PlanEvent) {
    /** The one that can move, and the one that is in its way. */
    val mine get() = if (first.locked || first.done) second else first
    val other get() = if (mine == first) second else first
}
private val PlanEvent.busy get() = (segmentStart ?: 0) until (segmentEnd ?: 0)
internal fun clashes(day: DayPlan): List<Clash> {
    val timed = day.events.filter { it.kind == "block" && !it.done && it.segmentStart != null && it.segmentEnd != null }.sortedBy { it.segmentStart }
    return timed.flatMapIndexed { i, a -> timed.drop(i + 1).filter { it.busy.first < a.busy.last + 1 && a.busy.first < it.busy.last + 1 }.map { Clash(a, it) } }
        .filter { !it.mine.locked }
}
internal fun Planner.label(e: PlanEvent) = if (e.locked) "private work" else item(e.taskId)?.title ?: "Task"
private fun Planner.span(e: PlanEvent): String {
    val from = e.segmentStart ?: return "Any time"
    fun at(millis: Long) = time(Instant.ofEpochMilli(millis).atZone(now.zone).toLocalTime().toString())
    return at(from) + "–" + at(e.segmentEnd ?: from)
}

/** One row for each warning of the day. Each opens its cause and the ways out. */
@Composable internal fun DayWarnings(model: Planner, day: DayPlan, modifier: Modifier = Modifier) {
    val found = remember(day) { clashes(day) }
    var all by rememberSaveable { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf<Int?>(null) }
    OnRelock(model) { open = null }
    Panel(modifier) {
        val shown = if (all || found.size <= 3) found else found.take(2)
        shown.forEachIndexed { i, clash ->
            if (i > 0) HorizontalDivider(color = colors.outlineVariant)
            WarningRow(Icons.Rounded.FilterNone, "Overlaps ${model.label(clash.other)}", "${model.label(clash.mine)} · ${model.span(clash.mine)}") { open = i }
        }
        if (shown.size < found.size) {
            HorizontalDivider(color = colors.outlineVariant)
            Line("${found.size - shown.size} more overlaps") { all = true }
        }
        if (day.over > 0) {
            if (found.isNotEmpty()) HorizontalDivider(color = colors.outlineVariant)
            WarningRow(Icons.Rounded.ErrorOutline, overText(day.over), loadText(day.minutes, day.capacity, false), true) { open = OVER }
        }
    }
    open?.let { which ->
        if (which == OVER) { if (day.over > 0) OverSheet(model, day) { open = null } }
        else found.getOrNull(which)?.let { ClashSheet(model, day, it) { open = null } }
    }
}
private const val OVER = -1

@Composable private fun WarningRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, note: String, alert: Boolean = false, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClickLabel = "See choices", onClick = open).heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.iconSize(20.dp), tint = if (alert) colors.error else colors.onSurface)
        Column(Modifier.weight(1f)) {
            Text(title, Modifier.spoken(title), style = type.titleSmall, color = if (alert) colors.error else colors.onSurface)
            Text(note, Modifier.spoken(note), style = type.bodySmall, color = colors.secondary)
        }
        Icon(Icons.Rounded.ChevronRight, null, Modifier.iconSize(18.dp), tint = colors.secondary)
    }
}

@Composable internal fun ClashSheet(model: Planner, day: DayPlan, clash: Clash, close: () -> Unit) =
    WarningSheet(model, day, listOf(clash.mine, clash.other), clash, close) {
        Text("Overlaps ${model.label(clash.other)}", style = type.headlineMedium)
        Text("Both are planned at the same time.", style = type.bodyMedium, color = colors.secondary)
    }

@Composable internal fun OverSheet(model: Planner, day: DayPlan, close: () -> Unit) =
    WarningSheet(model, day, day.events.filter { it.kind == "block" && it.minutes > 0 }, null, close) {
        Text(overText(day.over), Modifier.spoken(overText(day.over)), style = type.headlineMedium, color = colors.error)
        val cause = "${duration(day.minutes)} planned. You set ${duration(day.capacity)} for ${LocalDate.parse(day.date).weekday}s."
        Text(cause, Modifier.spoken(cause), style = type.bodyMedium)
    }
private val LocalDate.weekday get() = dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())

/** A way out: the move, ready to save, and the sentence that says what it does to the day. */
private class Way(val title: String, val note: String, val move: MovePreview)
private class Ways(val move: Way?, val shorten: Way?)

@Composable private fun WarningSheet(model: Planner, day: DayPlan, events: List<PlanEvent>, clash: Clash?, close: () -> Unit,
                                     heading: @Composable () -> Unit) {
    val open = events.filter { !it.done && !it.locked }
    // An overloaded day starts on work that can wait: still ahead, not due that day and not a routine.
    var picked by rememberSaveable { mutableIntStateOf(if (clash != null) 0 else open.indexOfFirst { e ->
        e.occurrenceId == null && !model.startOf(e).isBefore(model.now.toLocalDateTime()) && model.deadlineOf(e)?.let { model.dayOf(it).toString() != day.date } != false
    }.coerceAtLeast(0)) }
    var changing by rememberSaveable { mutableStateOf(false) }
    val e = open.getOrNull(picked) ?: open.firstOrNull()
    if (changing && e != null) return MoveSheet(model, e, close)
    val ways by produceState<Ways?>(null, e, day, model.state) {
        value = null
        if (e != null) value = withContext(Dispatchers.Default) { ways(model, day, e, clash) }
    }
    val deadline = remember(e, model.state) { e?.let(model::deadlineOf) }
    // Read here, not in the sheet: an answer that comes while the sheet opens is then never missed.
    val move = ways?.move
    val shorten = ways?.shorten
    PlanSheet(close) {
        heading()
        Panel {
            events.forEachIndexed { i, event ->
                if (i > 0) HorizontalDivider(color = colors.outlineVariant)
                val index = open.indexOf(event)
                val choice = if (index < 0) Modifier else Modifier.selectable(event == e, role = Role.RadioButton) { picked = index }
                Row(Modifier.fillMaxWidth().then(choice).heightIn(min = 56.dp).padding(end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        if (index >= 0) RadioButton(event == e, null)
                        else Icon(if (event.locked) Icons.Rounded.Lock else Icons.Rounded.CheckCircle, if (event.locked) null else "Done",
                            Modifier.iconSize(20.dp), tint = colors.secondary)
                    }
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(model.label(event).replaceFirstChar { it.uppercase() }, style = type.bodyLarge)
                        Text(model.span(event), style = type.bodySmall, color = colors.secondary)
                    }
                    Text(duration(event.minutes), Modifier.spoken(duration(event.minutes)), style = type.labelLarge, color = colors.secondary)
                }
            }
        }
        if (e != null) {
            if (deadline != null) Fact(Icons.Rounded.Flag, "The deadline stays ${model.shortDay(deadline)}.", colors.secondary)
            fun save(way: Way) { if (model.saveMove(e, way.move, if (e.occurrenceId == null) "all" else "one")) close() }
            if (e.occurrenceId != null) Text("Only this date of the repeating task changes.", style = type.bodySmall, color = colors.secondary)
            Panel {
                move?.let { ChoiceRow(it.title, it.note) { save(it) }; HorizontalDivider(color = colors.outlineVariant) }
                shorten?.let { ChoiceRow(it.title, it.note) { save(it) }; HorizontalDivider(color = colors.outlineVariant) }
                ChoiceRow("Choose another time", null) { changing = true }
                HorizontalDivider(color = colors.outlineVariant)
                ChoiceRow("Leave it", if (clash != null) "Both stay as planned" else "${LocalDate.parse(day.date).weekday} stays over by ${duration(day.over)}", close)
            }
        } else Primary("Done", action = close)
    }
}
@Composable private fun ChoiceRow(title: String, note: String?, choose: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = choose).heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.Center) {
        Text(title, Modifier.spoken(title), style = type.titleMedium, color = colors.primary)
        if (note != null) Text(note, Modifier.spoken(note), style = type.bodySmall, color = colors.secondary)
    }
}

private fun becomes(load: DayLoad) = LocalDate.parse(load.date).weekday + when {
    load.capacity == null -> " becomes ${duration(load.after)}. Capacity not set"
    load.over > 0 -> " is still over by ${duration(load.over)}"
    else -> " becomes ${duration(load.after)} of ${duration(load.capacity!!)}"
}

/** The first move and the shorter length that would clear the warning. Either can be missing. */
private fun ways(model: Planner, day: DayPlan, e: PlanEvent, clash: Clash?): Ways {
    val date = LocalDate.parse(day.date)
    val block = e.block ?: return Ways(null, null)
    val length = block.durationMin
    val shorter = when {
        block.time == null -> null
        clash == null -> (length - day.over).takeIf { it >= 15 }?.let { it / 15 * 15 }
        // Only the one that starts first can end before the other starts.
        clash.first == e -> ((clash.second.busy.first - (e.start.epochMillis ?: 0)) / 60_000L).toInt().takeIf { it in 15 until length }?.let { it / 15 * 15 }
        else -> null
    }
    val shorten = shorter?.let { model.previewMove(model.moveOf(e, null, it)) }?.let { move ->
        Way("Shorten to ${duration(move.block.durationMin)}", move.days.firstOrNull { it.date == day.date }?.let(::becomes).orEmpty(), move)
    }
    val from = maxOf(date.minusDays(7), model.today)
    val days = model.schedule(from, date.plusDays(14)).days.associateBy { LocalDate.parse(it.date) }
    val same = listOf(date).filter { clash != null }
    val others = days.keys.filter { it > date }.sorted() + days.keys.filter { it < date }.sortedDescending()
    for (target in same + others) {
        val plan = days[target] ?: continue
        if (plan.closed && target != date) continue
        if (target != date && plan.capacitySet && plan.minutes + e.minutes > plan.capacity) continue
        val start = if (block.time == null) target.atStartOfDay() else model.opening(plan, e, target, length, target == date) ?: continue
        val move = model.previewMove(model.moveOf(e, start)) ?: continue
        if (move.endsLate || move.overlaps.isNotEmpty()) continue
        val at = LocalTime.of(start.hour, start.minute).toString()
        val name = target.format(DateTimeFormatter.ofPattern("EEE d MMM"))
        val title = when {
            target == date -> "Move to ${model.time(at)}"
            start.toLocalTime() == model.startOf(e).toLocalTime() || block.time == null -> "Move to $name"
            else -> "Move to $name, ${model.time(at)}"
        }
        return Ways(Way(title, move.days.firstOrNull { it.date == target.toString() }?.let(::becomes).orEmpty(), move), shorten)
    }
    return Ways(null, shorten)
}

/** A free start on [date] inside working hours: the usual time if it is free, then the next one after it, then an earlier one. */
private fun Planner.opening(plan: DayPlan, e: PlanEvent, date: LocalDate, length: Int, sameDay: Boolean): LocalDateTime? {
    val hours = state.settings.workHours
    val opens = LocalTime.parse(hours?.start ?: "08:00").let { it.hour * 60 + it.minute }
    val closes = LocalTime.parse(hours?.end ?: "22:00").let { it.hour * 60 + it.minute }
    val taken = plan.events.filter { it.kind == "block" && !it.done && it.segmentStart != null && !(it.taskId == e.taskId && it.block?.id == e.block?.id && it.occurrenceId == e.occurrenceId) }.map { it.busy }
    val usual = startOf(e).let { it.hour * 60 + it.minute }
    fun free(minute: Int): Boolean {
        val at = date.atStartOfDay().plusMinutes(minute.toLong()).atZone(now.zone).toInstant()
        val end = at.toEpochMilli() + length * 60_000L
        return at >= now.toInstant() && taken.none { it.first < end && at.toEpochMilli() <= it.last }
    }
    if (!sameDay && usual >= opens && usual + length <= closes && free(usual)) return date.atStartOfDay().plusMinutes(usual.toLong())
    val quarters = (opens..(closes - length)).filter { it % 15 == 0 }
    return (quarters.filter { it > usual } + quarters.filter { it < usual }).firstOrNull(::free)?.let { date.atStartOfDay().plusMinutes(it.toLong()) }
}
