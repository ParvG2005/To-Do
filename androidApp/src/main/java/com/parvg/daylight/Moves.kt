package com.parvg.daylight

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import daylight.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.time.*
import java.time.format.DateTimeFormatter

// Moving planned work: by dragging it, and by the sheet that does the same with buttons. Neither changes a deadline.

/** What would happen if this move were made. Nothing is saved. Null when it can't be made. */
internal fun Planner.previewMove(request: MoveRequest): MovePreview? {
    val reply = codec.parseToJsonElement(store.previewMove(codec.encodeToString(request))).jsonObject
    if (reply["ok"]?.jsonPrimitive?.booleanOrNull != true) return null
    return codec.decodeFromJsonElement(MovePreview.serializer(), JsonObject(reply - setOf("ok", "id", "error")))
}

/** The block of [e] at another [start] (the time on this device) or [minutes] long. The block keeps its own time zone. */
internal fun Planner.moveOf(e: PlanEvent, start: LocalDateTime? = null, minutes: Int? = null): MoveRequest {
    val block = requireNotNull(e.block)
    val place = block.zone?.let(ZoneId::of) ?: now.zone
    val at = start?.atZone(now.zone)?.withZoneSameInstant(place)
    return MoveRequest(e.taskId, when {
        at == null -> block.start()
        block.time == null -> Deadline(start.toLocalDate().toString())
        else -> Deadline(at.toLocalDate().toString(), at.toLocalTime().toString().take(5), place.id)
    }, minutes, block.id, e.occurrenceId)
}

/** When the whole block of [e] starts on this device's clock. */
internal fun Planner.startOf(e: PlanEvent): LocalDateTime =
    e.start.epochMillis?.let { Instant.ofEpochMilli(it).atZone(now.zone).toLocalDateTime() } ?: LocalDate.parse(e.start.date).atStartOfDay()

/** The deadline of the task, or of this one date of a repeating task. */
internal fun Planner.deadlineOf(e: PlanEvent): Deadline? {
    val task = item(e.taskId) ?: return null
    return if (e.occurrenceId == null || e.occurrenceId == task.nextOccurrenceId) task.deadline
        else store.occurrence(e.taskId, e.occurrenceId.orEmpty())?.deadline
}

private val Planner.zone get() = kotlinx.datetime.TimeZone.of(now.zone.id)
private val Planner.instant get() = kotlinx.datetime.Instant.fromEpochMilliseconds(now.toInstant().toEpochMilli())

/** The day of a moment on this device. */
internal fun Planner.dayOf(value: Deadline): LocalDate =
    value.epochMillis?.let { Instant.ofEpochMilli(it).atZone(now.zone).toLocalDate() } ?: LocalDate.parse(value.date)

/** "Fri 5 PM", "today 5 PM". The date is added once the weekday alone would not say which week. */
internal fun Planner.shortDay(value: Deadline): String {
    val at = value.epochMillis?.let { Instant.ofEpochMilli(it).atZone(now.zone) }
    val date = at?.toLocalDate() ?: LocalDate.parse(value.date)
    if (date <= today.plusDays(1) || date > today.plusDays(6)) return due(value, true)
    return date.format(DateTimeFormatter.ofPattern("EEE")) + value.time?.let { " " + time(at?.toLocalTime()?.toString() ?: it) }.orEmpty()
}
internal fun Planner.endsLateText(deadline: Deadline) = "$ENDS_LATE, ${shortDay(deadline)}"

/** The flag of a deadline: quiet while it is far, ink with "Due soon" when it is near, red only once it has passed. */
@Composable internal fun DueMark(model: Planner, deadline: Deadline, modifier: Modifier = Modifier) {
    val late = deadline.isOverdue(model.instant, model.zone)
    val soon = deadline.isDueSoon(model.instant, model.zone)
    val tint = if (late) colors.error else if (soon) colors.onSurface else colors.secondary
    Fact(Icons.Rounded.Flag, (if (soon) "Due soon · " else "Due ") + model.shortDay(deadline), tint, modifier)
}

/** One short statement with its symbol. */
@Composable internal fun Fact(icon: ImageVector, text: String, tint: Color, modifier: Modifier = Modifier, style: TextStyle = type.bodySmall) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        // The symbol stays on the first line when the words wrap.
        Icon(icon, null, Modifier.padding(top = 2.dp).iconSize(14.dp), tint = tint)
        Text(text, Modifier.spoken(text), style = style, color = tint)
    }
}

/** "Overlaps Call with Priya". Locked Private work has no name. */
internal fun overlapText(overlaps: List<Overlap>): String? {
    val first = overlaps.firstOrNull() ?: return null
    return "Overlaps " + (if (first.locked) "private work" else first.title) + if (overlaps.size > 1) " and ${overlaps.size - 1} more" else ""
}
/** How full a day is. Without a capacity there is nothing to compare with, so it never says that time is free. */
internal fun loadText(minutes: Int, capacity: Int?, closed: Boolean) = when {
    closed -> "Day off · ${duration(minutes)} planned"
    capacity == null -> "${duration(minutes)} planned · Capacity not set"
    else -> "${duration(minutes)} planned of ${duration(capacity)}"
}
internal val DayPlan.over get() = if (closed || !capacitySet) 0 else (minutes - capacity).coerceAtLeast(0)
internal fun overText(minutes: Int) = "Over by ${duration(minutes)}"

/** The new time, the load of each day it touches, and what would be wrong with it. */
@Composable internal fun MoveFacts(model: Planner, move: MovePreview, deadline: Deadline?) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        move.days.forEach { day ->
            val name = LocalDate.parse(day.date).format(DateTimeFormatter.ofPattern("EEE d MMM"))
            val load = "$name · " + loadText(day.after, day.capacity, day.closed)
            Text(load, Modifier.spoken(load), style = type.bodyMedium)
            if (day.over > 0) Fact(Icons.Rounded.ErrorOutline, overText(day.over), colors.error)
        }
        overlapText(move.overlaps)?.let { Fact(Icons.Rounded.FilterNone, it, colors.onSurface) }
        if (move.endsLate && deadline != null) Fact(Icons.Rounded.Flag, model.endsLateText(deadline), colors.onSurface)
    }
}

private fun Planner.movedText(e: PlanEvent, move: MovePreview): String {
    val from = requireNotNull(e.block).start()
    val to = move.block.start()
    val target = move.days.firstOrNull { it.date == startOf(e.copy(start = to)).toLocalDate().toString() }
    return listOfNotNull(
        if (to.copy(zone = null) == from.copy(zone = null)) "Now ${duration(move.block.durationMin)}" else "Moved to ${due(to, true)}",
        overlapText(move.overlaps), target?.over?.takeIf { it > 0 }?.let(::overText),
        deadlineOf(e)?.takeIf { move.endsLate }?.let(::endsLateText)
    ).joinToString(" · ")
}

/** Saves a move that was previewed, as one change with its own Undo. */
internal fun Planner.saveMove(e: PlanEvent, move: MovePreview, scope: String): Boolean {
    val text = movedText(e, move)
    if (!send(EditBlock(e.taskId, move.block, e.occurrenceId, scope), text)) return false
    if (item(e.taskId)?.warning == true) toast("$text · Scheduled before a prerequisite finishes", message?.change)
    return true
}

/** The sheet of the calendar: same surface as every other sheet. [foot] stays in view, unless a small window or large
 * text needs that room for the rest. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun PlanSheet(close: () -> Unit, foot: (@Composable ColumnScope.() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = 600.dp, containerColor = colors.surface, contentColor = colors.onSurface,
        shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)) {
        val pinned = LocalConfiguration.current.screenHeightDp >= 600 && LocalDensity.current.fontScale <= 1.3f
        Column(Modifier.fillMaxWidth().testTag("plan-sheet").padding(start = 20.dp, end = 20.dp, bottom = 22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                content()
                if (!pinned) foot?.invoke(this)
            }
            if (pinned) foot?.invoke(this)
        }
    }
}

internal val scopes = listOf("one" to "This occurrence", "future" to "This and future occurrences", "all" to "All occurrences")
/** Asked after a repeating block was dropped somewhere else. */
@Composable internal fun ScopeSheet(close: () -> Unit, choose: (String) -> Unit) = PlanSheet(close) {
    Text("Move recurring block", style = type.headlineMedium)
    scopes.forEach { (key, label) -> Line(label) { close(); choose(key) } }
}

/** A value with a button on each side, for everything a drag can do. */
@Composable internal fun Stepper(label: String, value: String, less: String, more: String, canLess: Boolean = true, canMore: Boolean = true,
                                 step: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.padding(end = 10.dp), style = type.bodyLarge)
            Text(value, Modifier.spoken(value).semantics { liveRegion = LiveRegionMode.Polite }, style = type.titleMedium, textAlign = TextAlign.End)
        }
        IconButton({ step(-1) }, enabled = canLess) { Icon(Icons.Rounded.Remove, less, Modifier.iconSize()) }
        IconButton({ step(1) }, enabled = canMore) { Icon(Icons.Rounded.Add, more, Modifier.iconSize()) }
    }
}

/** The next quarter hour before or after [minutes]. */
internal fun quarterStep(minutes: Int, direction: Int) =
    if (direction > 0) (minutes / 15 + 1) * 15 else (minutes + 14) / 15 * 15 - 15

internal const val MOVE = "Move or change length"
/** The full editor of the block of [e]. */
internal fun workSheet(e: PlanEvent) = "schedule/${e.taskId}/${e.block?.id}/${e.occurrenceId.orEmpty()}"

/** Every drag as buttons: day, start and length, with the same preview. Used from the block's menu and by screen readers. */
@Composable internal fun MoveSheet(model: Planner, e: PlanEvent, close: () -> Unit) {
    val block = e.block ?: return
    var start by rememberSaveable { mutableStateOf(model.startOf(e)) }
    var minutes by rememberSaveable { mutableIntStateOf(block.durationMin) }
    var scope by rememberSaveable { mutableStateOf("one") }
    val timed = block.time != null
    val request = model.moveOf(e, start.takeIf { it != model.startOf(e) }, minutes)
    val move by produceState<MovePreview?>(null, request, model.state) { value = withContext(Dispatchers.Default) { model.previewMove(request) } }
    // Read here, not in the sheet: an answer that comes while the sheet opens is then never missed.
    val shown = move
    val deadline = remember(e, model.state) { model.deadlineOf(e) }
    PlanSheet(close) {
        Text(MOVE, style = type.headlineMedium)
        Text(model.item(e.taskId)?.title.orEmpty(), style = type.bodyLarge, color = colors.secondary)
        Panel {
            Stepper("Day", start.format(DateTimeFormatter.ofPattern("EEE d MMM")), "Previous day", "Next day") { start = start.plusDays(it.toLong()) }
            if (timed) {
                HorizontalDivider(color = colors.outlineVariant)
                Stepper("Starts", model.time(start.toLocalTime().toString()), "15 minutes earlier", "15 minutes later") {
                    start = start.toLocalDate().atStartOfDay().plusMinutes(quarterStep(start.hour * 60 + start.minute, it).toLong())
                }
                HorizontalDivider(color = colors.outlineVariant)
                Stepper("Length", duration(minutes), "15 minutes shorter", "15 minutes longer", minutes > 15) { minutes = quarterStep(minutes, it).coerceAtLeast(15) }
            }
        }
        TextButton({ close(); model.sheet(workSheet(e)) }) { Text(if (timed) "Set an exact time" else "Set a time") }
        shown?.let { MoveFacts(model, it, deadline) }
        if (deadline != null && shown?.endsLate == false) Text("The deadline stays ${model.shortDay(deadline)}.", style = type.bodySmall, color = colors.secondary)
        if (e.occurrenceId != null) Strip {
            listOf("one" to "This one", "future" to "This and future", "all" to "All").forEach { (key, label) -> Chip(label, key == scope) { scope = key } }
        }
        Primary("Save", start != model.startOf(e) || minutes != block.durationMin) {
            // Read again: the last tap may be newer than the preview on screen.
            val latest = model.previewMove(request)
            if (latest == null) model.error = "This work can’t be moved. Open the task to change it."
            else if (model.saveMove(e, latest, if (e.occurrenceId == null) "all" else scope)) close()
        }
    }
}
