package com.parvg.daylight

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import daylight.core.*
import kotlinx.serialization.encodeToString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.parvg.daylight.track.weekStart
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.WeekFields
import java.util.Calendar
import kotlin.math.roundToInt

internal fun planWeek(date: LocalDate, firstWeekday: Int): LocalDate {
    val first = firstWeekday.takeIf { it in 1..7 } ?: Calendar.getInstance().firstDayOfWeek
    return date.minusDays(Math.floorMod(date.dayOfWeek.value % 7 + 1 - first, 7).toLong())
}

internal fun boundedEnd(start: LocalDate, end: LocalDate) = end.coerceIn(start.plusDays(1), start.plusDays(91))
internal fun quarterEnd(start: LocalDate) = boundedEnd(start, start.withDayOfMonth(1)
    .plusMonths((3 - (start.monthValue - 1) % 3).toLong()).minusDays(1))
internal fun movedBlock(block: WorkBlock, from: LocalDate, target: LocalDate): WorkBlock =
    block.copy(date = LocalDate.parse(block.date).plusDays(target.toEpochDay() - from.toEpochDay()).toString(),
        epochMillis = null)

private fun LocalDate.print(pattern: String) = format(DateTimeFormatter.ofPattern(pattern))
/** Week row total. A capacity-0 day is closed: it is labelled, never reported as "Over by". */
internal fun loadLabel(minutes: Int, closed: Boolean): String = when {
    closed && minutes == 0 -> "Day off"
    closed -> "Closed · " + duration(minutes)
    else -> duration(minutes)
}

/**
 * Month cell density. "All" counts one-off work only, so a daily repeating task does not fill
 * every cell; repeating work is still shown by the Recurring filter. One-off includes every
 * deadline of a non-repeating task, all-day (untimed) ones too, as on iOS.
 */
internal fun monthDots(day: DayPlan, filter: Int): Int = when (filter) {
    1 -> day.deadlines
    2 -> day.events.count { it.occurrenceId != null }
    3 -> day.completed
    else -> day.events.filter { it.occurrenceId == null }.distinctBy { if (it.locked) it else it.taskId }.size
}

/** Under "All", a day with only recurring items shows one hollow dot instead of looking empty. */
internal fun monthRecurringOnly(day: DayPlan, filter: Int): Boolean =
    filter == 0 && monthDots(day, 0) == 0 && day.events.any { it.occurrenceId != null }

/** A plan with what was finished on each of its days, when that was read. */
private class Shown(val plan: Plan, val finished: Map<String, List<String>> = emptyMap())

/** This plan with the numbers of My progress: a day counts what was finished on it, once each and as its own time zone
 * had it, and a day that is over keeps the work and the capacity it had. */
internal fun Plan.recorded(progress: PeriodProgress, today: LocalDate): Plan {
    val past = progress.days.associateBy { it.date }
    val days = days.map { day ->
        val was = past[day.date] ?: return@map day
        val counted = day.copy(completed = was.finished.size)
        if (day.date >= today.toString()) counted
        else counted.copy(minutes = was.minutes + was.privateMinutes, capacity = was.capacity ?: 0, capacitySet = was.capacity != null, closed = was.closed)
    }
    return copy(days = days, completed = progress.finished.size, minutes = days.sumOf { it.minutes }, capacity = days.sumOf { it.capacity })
}

internal fun spanLabel(from: LocalDate, to: LocalDate): String {
    val year = from.year != to.year
    val first = from.print(if (year) "d MMM yyyy" else if (from.month == to.month) "d" else "d MMM")
    return "$first – ${to.print(if (year) "d MMM yyyy" else "d MMM")}"
}

internal val modes = listOf("Day", "Week", "Month", "Custom")

/** Day, Week, Month or Custom, for Plan and My progress. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PeriodChoice(mode: Int, modifier: Modifier = Modifier, choose: (Int) -> Unit) {
    SingleChoiceSegmentedButtonRow(modifier.background(colors.surfaceVariant, shape).padding(3.dp), space = 0.dp) {
        modes.forEachIndexed { index, text ->
            val isSelected = index == mode
            SegmentedButton(isSelected, { choose(index) }, shape = androidx.compose.foundation.shape.RoundedCornerShape(9.dp),
                modifier = Modifier.heightIn(min = 48.dp), icon = {},
                border = BorderStroke(1.dp, if (isSelected) colors.outlineVariant else Color.Transparent),
                contentPadding = PaddingValues(horizontal = 2.dp),
                colors = SegmentedButtonDefaults.colors(activeContainerColor = colors.surface, activeContentColor = colors.onSurface,
                    inactiveContainerColor = Color.Transparent, inactiveContentColor = colors.secondary)) {
                // Large text shrinks a little before a word would break in two.
                Text(text, style = type.labelLarge, maxLines = 1, autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(10.sp, type.labelLarge.fontSize, .5.sp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlanScreen(model: Planner, initialMode: Int = 1, provided: Plan? = null) {
    var mode by rememberSaveable { mutableIntStateOf(initialMode) }
    var from by rememberSaveable { mutableStateOf(model.today.toString()) }
    var through by rememberSaveable { mutableStateOf(model.today.plusDays(13).toString()) }
    var rolling by rememberSaveable { mutableIntStateOf(14) }
    var savedId by rememberSaveable { mutableStateOf<String?>(null) }
    var list by rememberSaveable { mutableStateOf<String?>(null) }
    var tag by rememberSaveable { mutableStateOf<String?>(null) }
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    OnRelock(model) { dialog = null; if (tag != null) { tag = null; savedId = null } }
    LaunchedEffect(model.planMode) { model.planMode?.let { mode = it; model.planMode = null } }
    val selected = model.selectedDate
    val first = model.state.settings.firstWeekday
    val active = model.state.ranges.find { it.id == savedId }
    val customStart = if (rolling > 0) model.today else LocalDate.parse(from)
    val customEnd = if (rolling > 0) model.today.plusDays(rolling - 1L) else LocalDate.parse(through)
    val start = when (mode) {
        0 -> selected
        1 -> provided?.days?.firstOrNull()?.date?.let(LocalDate::parse) ?: planWeek(selected, first)
        2 -> selected.withDayOfMonth(1)
        else -> customStart
    }
    val end = when (mode) {
        0 -> start
        1 -> start.plusDays(6)
        2 -> start.plusMonths(1).minusDays(1)
        else -> customEnd
    }
    fun range(begin: LocalDate, finish: LocalDate, days: Int = 0) {
        from = begin.toString()
        through = boundedEnd(begin, finish).toString()
        rolling = days
        savedId = null
    }
    fun load(saved: SavedRange) {
        savedId = saved.id
        rolling = saved.rollingDays ?: 0
        from = saved.start ?: model.today.toString()
        through = saved.end ?: model.today.plusDays(rolling - 1L).toString()
        list = saved.listId
        tag = saved.tag
    }
    fun day(value: LocalDate) { model.selectedDate = value; mode = 0 }
    fun shift(direction: Long) {
        model.selectedDate = when (mode) {
            0 -> selected.plusDays(direction)
            1 -> selected.plusWeeks(direction)
            else -> selected.plusMonths(direction)
        }
    }
    // Day is the only mode that lists tasks, so only there can a new task already be in sight.
    SideEffect { model.openDay = if (mode == 0) {{ model.schedule(start, end, list, tag) }} else null }
    // Remember the result only for its exact inputs. In particular an unlocked
    // projection must never flash while the replacement locked query runs.
    val projection = key(start, end, list, tag, model.state, model.today, model.now.zone) {
        produceState<Shown?>(null) {
            if (provided == null) value = withContext(Dispatchers.Default) {
                val plan = model.schedule(start, end, list, tag)
                // Month counts what was finished, and a past day keeps what it held. Other days need no history.
                if (mode != 2 && start >= model.today) Shown(plan)
                else model.store.progressAnswer(ProgressRequest("custom", start = start.toString(), end = end.toString(), listId = list, tag = tag)).view
                    ?.let { Shown(plan.recorded(it.current, model.today), it.current.days.associate { day -> day.date to day.finished }) } ?: Shown(plan)
            }
        }
    }
    val shown = provided?.let(::Shown) ?: projection.value
    val plan = shown?.plan
    val title = when (mode) {
        0 -> selected.print("EEE d MMM")
        1 -> {
            val firstDay = start.dayOfWeek
            "Week ${start.get(WeekFields.of(firstDay, 4).weekOfWeekBasedYear())}"
        }
        2 -> start.print("MMMM")
        else -> active?.name ?: "Custom range"
    }
    val detail = when (mode) {
        0 -> if (plan == null) "" else "${duration(plan.minutes)} planned · ${plan.due} due" +
            if (plan.days.all { it.capacitySet }) "" else " · Capacity not set"
        2 -> start.year.toString()
        else -> spanLabel(start, end) + (if (mode == 3) " · ${1 + end.toEpochDay() - start.toEpochDay()} days" else "") +
            (plan?.let { " · ${duration(it.minutes)} planned" } ?: "")
    }
    Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
        // With large text the four periods need the whole width, so the avatar moves down to the title.
        val beside = LocalDensity.current.fontScale <= 1.3f
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = if (beside) 8.dp else 20.dp), verticalAlignment = Alignment.CenterVertically) {
            PeriodChoice(mode, Modifier.weight(1f)) { mode = it }
            if (beside) Avatar(model, Modifier.padding(start = 8.dp))
        }
        TitleBar(model, Modifier.padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 10.dp), avatar = !beside, title = {
            Column(Modifier.fillMaxWidth().clickable { dialog = if (mode == 3) "range" else "jump" }.heightIn(min = 48.dp)) {
                Text(title, style = type.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(detail, style = type.bodySmall, color = colors.secondary)
            }
        }, actions = {
            if (mode != 3) {
                Action(Icons.Rounded.ChevronLeft, "Previous ${modes[mode]}") { shift(-1) }
                Action(Icons.Rounded.ChevronRight, "Next ${modes[mode]}") { shift(1) }
            }
            Box {
                Action(Icons.Rounded.MoreVert, "Planning options") { dialog = "options" }
                DropdownMenu(dialog == "options", { dialog = null }, containerColor = colors.surface) {
                    fun choose(value: String) { dialog = value }
                    if (mode == 3) {
                        DropdownMenuItem({ Text("Choose dates") }, { choose("range") })
                        DropdownMenuItem({ Text(if (active == null) "Save range" else "Rename range") }, { choose("name") })
                        if (active != null) DropdownMenuItem({ Text("Delete range", color = colors.error) }, {
                            dialog = null
                            model.ask("Delete ${active.name}?", "Tasks and work blocks will stay in place.", "Delete") {
                                if (model.send(DeleteRange(active.id), "Range deleted")) savedId = null
                            }
                        })
                    } else {
                        DropdownMenuItem({ Text("Today") }, { dialog = null; day(model.today) })
                        DropdownMenuItem({ Text("Go to date") }, { choose("jump") })
                    }
                    DropdownMenuItem({ Text("Filter by list or tag") }, { choose("filters") })
                    DropdownMenuItem({ Text("My progress") }, {
                        dialog = null
                        val ask = if (mode == 3) ProgressRequest("custom", start = start.toString(), end = end.toString(), listId = list, tag = tag)
                            else ProgressRequest(modes[mode].lowercase(), selected.toString(), listId = list, tag = tag)
                        model.open("progress/" + codec.encodeToString(ask))
                    })
                    DropdownMenuItem({ Text("New task") }, {
                        dialog = null
                        model.selectedDate = if (mode == 3) start else selected
                        model.sheet("captureDate")
                    })
                    model.history().forEach { (label, invoke) ->
                        DropdownMenuItem({ Text(label) }, { dialog = null; invoke() })
                    }
                }
            }
        })
        if (list != null || tag != null) Row(Modifier.padding(horizontal = 20.dp)) {
            Chip(listOfNotNull(model.folder(list)?.name, tag?.let { "#$it" }).joinToString(" · ") + "  ×", true) {
                list = null; tag = null; savedId = null
            }
        }
        if (plan == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else when (mode) {
            0 -> DayAgenda(model, selected, plan)
            1 -> CapacityDays(model, plan, false, ::day)
            2 -> MonthGrid(model, plan, shown.finished, selected, first, ::day)
            else -> CapacityDays(model, plan, true, ::day) {
                RangeTools(model, start, end, rolling, savedId, ::load, ::range, { dialog = it })
            }
        }
    }
    val close = { dialog = null }
    when (dialog) {
        "jump" -> DateDialog(selected, model.weekStart(), close, "Go") { model.selectedDate = it }
        "range" -> RangePicker(start, end, model.weekStart(), close) { a, b -> range(a, b) }
        "name" -> Prompt("Range name", active?.name.orEmpty(), close = close) { text ->
            if (model.send(SaveRange(text, active?.id, start.toString().takeIf { rolling == 0 },
                    end.toString().takeIf { rolling == 0 }, rolling.takeIf { it > 0 }, list, tag),
                    if (active == null) "Range saved" else "Range renamed")) savedId = model.lastId
        }
        "filters" -> FilterDialog(model, list, tag, close) { newList, newTag ->
            list = newList; tag = newTag; savedId = null; close()
        }
        "deadline" -> DeadlineDialog(model, close) { range(model.today, it); close() }
    }
}

@Composable
private fun RangeTools(model: Planner, start: LocalDate, end: LocalDate, rolling: Int, savedId: String?,
                       load: (SavedRange) -> Unit, set: (LocalDate, LocalDate, Int) -> Unit, edit: (String) -> Unit) {
    val today = model.today
    Strip {
        model.state.ranges.sortedBy { it.order }.forEach { saved ->
            Chip(saved.name, saved.id == savedId) { load(saved) }
        }
        listOf(7, 14, 30).forEach { length ->
            Chip("Next $length days", savedId == null && rolling == length) {
                set(today, today.plusDays(length - 1L), length)
            }
        }
        Chip("This quarter") { set(today, quarterEnd(today), 0) }
        Chip("Until a deadline") { edit("deadline") }
    }
    Panel {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ edit("range") }, Modifier.weight(1f)) {
                Icon(Icons.Rounded.DateRange, null, Modifier.iconSize(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(spanLabel(start, end))
            }
            TextButton({ edit("name") }) { Text(if (savedId == null) "Save range" else "Rename") }
        }
        val length = (end.toEpochDay() - start.toEpochDay()).toInt() + 1
        if (start == today || rolling != 0) {
            Row(Modifier.fillMaxWidth().clickable { set(start, end, if (rolling == 0) length else 0) }
                .padding(horizontal = 12.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Roll forward each day", style = type.bodyMedium, modifier = Modifier.weight(1f))
                Switch(checked = rolling > 0, onCheckedChange = null)
            }
        }
    }
    Section("Daily capacity", "↻  Recurring")
}

@Composable
private fun FilterDialog(model: Planner, currentList: String?, currentTag: String?, close: () -> Unit,
                         apply: (String?, String?) -> Unit) {
    var list by rememberSaveable { mutableStateOf(currentList) }
    var tag by rememberSaveable { mutableStateOf(currentTag) }
    AlertDialog(onDismissRequest = close, title = { Text("Filter plan") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Section("Lists")
            model.lists.filter { !it.isPrivate || model.state.unlocked }.forEach { item ->
                FilterLine(item.name, list == item.id) { list = if (list == item.id) null else item.id }
            }
            Section("Tags")
            model.visible.flatMap { it.tags }.distinct().sorted().forEach { entry ->
                FilterLine("#$entry", tag == entry) { tag = if (tag == entry) null else entry }
            }
        }
    }, confirmButton = { TextButton({ apply(list, tag) }) { Text("Apply") } },
        dismissButton = { TextButton({ apply(null, null) }) { Text("Clear") } })
}

@Composable
private fun FilterLine(name: String, selected: Boolean, select: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = select).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f), style = type.bodyLarge)
        if (selected) Icon(Icons.Rounded.Check, "Selected", tint = colors.primary)
    }
}

@Composable
private fun DeadlineDialog(model: Planner, close: () -> Unit, choose: (LocalDate) -> Unit) {
    val dates = remember(model.state, model.today, model.now.zone) {
        model.visible.mapNotNull { task ->
            task.deadline?.takeUnless { task.done }?.let { due ->
                val date = due.epochMillis?.let { Instant.ofEpochMilli(it).atZone(model.now.zone).toLocalDate() }
                    ?: LocalDate.parse(due.date)
                if (date >= model.today) task to date else null
            }
        }.sortedBy { it.second }
    }
    AlertDialog(onDismissRequest = close, title = { Text("Until a deadline") }, text = {
        LazyColumn {
            item { Text("Choose a task. Ranges cover 2 to 92 days.", color = colors.secondary, style = type.bodyMedium) }
            if (dates.isEmpty()) item { Text("No upcoming deadlines.", Modifier.padding(vertical = 14.dp)) }
            items(dates, key = { it.first.id }) { (task, date) ->
                Line(task.title, date.print("d MMM")) { choose(date) }
            }
        }
    }, confirmButton = { TextButton(close) { Text("Cancel") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RangePicker(start: LocalDate, end: LocalDate, first: DayOfWeek, close: () -> Unit, select: (LocalDate, LocalDate) -> Unit) {
    fun parse(value: Long) = LocalDate.ofEpochDay(value / 86400000L)
    val state = rangeState(start, end, start, first)
    val a = state.selectedStartDateMillis?.let(::parse)
    val b = state.selectedEndDateMillis?.let(::parse)
    val valid = a != null && b != null && b.toEpochDay() - a.toEpochDay() in 1L..91L
    ModalBottomSheet(onDismissRequest = close, sheetMaxWidth = 600.dp, containerColor = colors.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.9f)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Choose 2–92 days", Modifier.weight(1f), style = type.titleMedium)
                TextButton(close) { Text("Cancel") }
                TextButton({ if (a != null && b != null) { select(a, b); close() } }, enabled = valid) { Text("Apply") }
            }
            DateRangePicker(state, Modifier.weight(1f), title = null)
        }
    }
}

@Composable
private fun MonthGrid(model: Planner, plan: Plan, finished: Map<String, List<String>>, selected: LocalDate, first: Int, open: (LocalDate) -> Unit) {
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val start = selected.withDayOfMonth(1)
    val anchor = planWeek(start, first)
    val pad = (start.toEpochDay() - anchor.toEpochDay()).toInt()
    val rows = (pad + plan.days.size + 6) / 7
    Column(Modifier.padding(horizontal = 20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Strip {
            listOf("All", "Deadlines", "Recurring", "Done").forEachIndexed { index, name ->
                Chip(name, filter == index) { filter = index }
            }
        }
        Panel {
            Row {
                repeat(7) { i ->
                    Box(Modifier.weight(1f).heightIn(min = 36.dp), contentAlignment = Alignment.Center) {
                        Text(anchor.plusDays(i.toLong()).print("EEE"), style = type.labelMedium, color = colors.secondary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            repeat(rows) { week ->
                HorizontalDivider(color = colors.outlineVariant)
                Row(Modifier.height(IntrinsicSize.Min)) {
                    repeat(7) { column ->
                        val day = plan.days.getOrNull(week * 7 + column - pad)
                        Box(Modifier.weight(1f).fillMaxHeight()) {
                            if (day != null) MonthCell(model, day, selected, filter, open)
                        }
                    }
                }
            }
        }
        val chosen = plan.days.firstOrNull { it.date == selected.toString() }
        if (chosen != null) {
            Panel {
                Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(selected.print("EEE d MMM"), Modifier.weight(1f), style = type.titleMedium)
                    TextButton({ open(selected) }) { Text("Open day") }
                }
                val events = chosen.events.filter { !it.locked && when (filter) {
                    1 -> it.kind == "deadline"
                    2 -> it.occurrenceId != null
                    3 -> it.done
                    else -> true
                } }.distinctBy { it.taskId to it.occurrenceId }
                val done = if (filter == 3) finished[chosen.date] else null
                if (done != null && done.isNotEmpty()) done.forEach { id ->
                    HorizontalDivider(color = colors.outlineVariant)
                    ItemRow(model, id, done = true)
                } else if ((done != null || events.isEmpty()) && chosen.privateCount == 0) {
                    Text("No matching commitments", Modifier.padding(16.dp), color = colors.secondary, style = type.bodyMedium)
                }
                if (done == null) events.forEach { event ->
                    val task = model.item(event.taskId) ?: return@forEach
                    HorizontalDivider(color = colors.outlineVariant)
                    Row(Modifier.fillMaxWidth().clickable { model.nextId = event.occurrenceId; model.open("task/" + task.id) }
                        .heightIn(min = 50.dp).padding(end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Action(if (event.done) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                            if (event.done) "Reopen" else "Complete") { model.toggle(listOf(task.id), !event.done, event.occurrenceId) }
                        Text(task.title, Modifier.weight(1f), style = type.bodyMedium)
                        if (event.kind == "deadline") Icon(Icons.Rounded.Flag, "Deadline", Modifier.iconSize(16.dp), tint = colors.secondary)
                        else if (event.occurrenceId != null) Icon(Icons.Rounded.Repeat, "Recurring", Modifier.iconSize(16.dp), tint = plum)
                        else if (event.minutes > 0) Text(duration(event.minutes), Modifier.spoken(duration(event.minutes)), style = type.bodySmall)
                    }
                }
                PrivatePlanRow(model, chosen.privateCount)
            }
        }
        PlanTotals(plan, month = true)
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun MonthCell(model: Planner, day: DayPlan, selected: LocalDate, filter: Int, open: (LocalDate) -> Unit) {
    val date = LocalDate.parse(day.date)
    val overdue = day.events.count { !it.done && it.kind == "deadline" &&
        (it.start.epochMillis?.let { due -> due <= model.now.toInstant().toEpochMilli() } ?: (date < model.today)) }
    val dots = monthDots(day, filter)
    val modifier = if (selected == date) Modifier.background(colors.primaryContainer).border(1.dp, colors.primary) else Modifier
    Column(modifier.fillMaxWidth().heightIn(min = 66.dp).clickable { open(date) }.semantics(mergeDescendants = true) {
        contentDescription = "${date.print("EEEE d MMMM")}, ${counted(day.commitments, "commitment")}, ${counted(day.deadlines, "deadline")}, ${day.completed} done"
    }.padding(vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.sizeIn(minWidth = 26.dp, minHeight = 26.dp)
            .then(if (date == model.today) Modifier.border(2.dp, colors.primary, CircleShape) else Modifier),
            contentAlignment = Alignment.Center) {
            Text(date.dayOfMonth.toString(), style = type.labelLarge,
                color = if (date == model.today) colors.primary else colors.onSurface)
        }
        Row(Modifier.height(10.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
            repeat(dots.coerceAtMost(3)) {
                Spacer(Modifier.size(4.dp).background(if (filter == 2) plum else colors.onSurface, CircleShape))
            }
            if (monthRecurringOnly(day, filter))
                Spacer(Modifier.size(5.dp).border(1.dp, colors.secondary, CircleShape))
        }
        if (overdue > 0 && filter <= 1) Text("• $overdue", style = type.labelSmall, color = colors.error)
        else if (day.completed > 0 && (filter == 0 || filter == 3)) Text("✓ ${day.completed}", style = type.labelSmall, color = colors.tertiary)
        else if (day.deadlines > 0 && filter <= 1) Icon(Icons.Rounded.Flag, "Deadline", Modifier.size(14.dp), tint = colors.secondary)
    }
}

@Composable
private fun PlanTotals(plan: Plan, month: Boolean) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val totals = if (month) listOf("Commitments" to plan.commitments.toString(), "Deadlines" to plan.deadlines.toString(),
            "Done" to plan.completed.toString()) else listOf("Planned" to duration(plan.minutes),
            "Deadlines" to plan.deadlines.toString(), "Recurring" to duration(plan.recurringMinutes))
        totals.forEachIndexed { index, (label, number) ->
            Panel(Modifier.weight(1f)) {
                Column(Modifier.padding(10.dp)) {
                    Text(number, Modifier.spoken(number), style = type.headlineSmall, color = if (index != 2) colors.onSurface else if (month) colors.tertiary else plum)
                    Text(label, style = type.bodySmall, color = colors.secondary)
                }
            }
        }
    }
}

private data class DragItem(val id: String, val origin: LocalDate?, val event: PlanEvent? = null)

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun CapacityDays(model: Planner, plan: Plan, custom: Boolean, open: (LocalDate) -> Unit,
                         tools: @Composable () -> Unit = {}) {
    val scroll = rememberLazyListState()
    val tasks = remember(model.state.tasks) {
        model.state.tasks.asSequence().filter { it.deletedAt == null }.associateBy { it.id }
    }
    val deadlines = remember(plan, custom) {
        plan.days.associate { day -> day.date to if (custom) day.events.filter {
            it.kind == "deadline" && !it.locked && !it.done
        } else emptyList() }
    }
    var drag by remember(plan) { mutableStateOf<DragItem?>(null) }
    var cursor by remember { mutableStateOf(Offset.Zero) }
    var container by remember { mutableStateOf(Offset.Zero) }
    // A repeating block that was dropped, until the user says which dates move with it.
    var move by remember { mutableStateOf<Pair<PlanEvent, MovePreview>?>(null) }
    var change by remember { mutableStateOf<PlanEvent?>(null) }
    var full by remember { mutableStateOf<String?>(null) }
    var clash by remember { mutableStateOf<PlanEvent?>(null) }
    var choose by remember { mutableStateOf<DragItem?>(null) }
    OnRelock(model) { move = null; choose = null; change = null; full = null; clash = null }
    var viewport by remember { mutableStateOf(Rect.Zero) }
    // Resolve the current visible item in list coordinates, including any auto-scroll
    // since the last pointer event. Offscreen rows never remain as drop targets.
    fun targetDate(): LocalDate? {
        if (drag == null || !viewport.contains(cursor)) return null
        val y = cursor.y - container.y
        val key = scroll.layoutInfo.visibleItemsInfo.firstOrNull {
            y >= it.offset && y < it.offset + it.size
        }?.key as? String ?: return null
        return key.substringBefore('/').takeIf { it in deadlines }?.let(LocalDate::parse)
    }
    // Every pass over the list reports a new layout, so only a new day may redraw the page.
    val hit by remember(plan, custom) { derivedStateOf(::targetDate) }
    fun request(event: PlanEvent, origin: LocalDate, target: LocalDate) =
        model.moveOf(event, model.startOf(event).plusDays(target.toEpochDay() - origin.toEpochDay()))
    fun drop(item: DragItem, target: LocalDate) {
        val origin = item.origin
        if (item.event == null || origin == null) {
            model.selectedDate = target
            model.sheet("schedule/" + item.id)
        } else if (origin != target) {
            val event = item.event
            val preview = model.previewMove(request(event, origin, target))
            if (preview == null) model.error = "This work can’t be moved. Open the task to change it."
            else if (event.occurrenceId != null) move = event to preview else model.saveMove(event, preview, "all")
        }
    }
    val wire = DragWire(
        start = { value, position -> drag = value; cursor = position },
        update = { point -> cursor = point },
        finish = { accepted ->
            val item = drag
            val date = targetDate()
            drag = null
            if (item != null && accepted && date != null) drop(item, date)
        },
        click = { item ->
            if (item.event == null) drop(item, model.selectedDate.takeIf { d -> plan.days.any { it.date == d.toString() } }
                ?: LocalDate.parse(plan.days.first().date))
            else choose = item
        }
    )
    LaunchedEffect(drag, cursor.y < viewport.top + 80, cursor.y > viewport.bottom - 80) {
        if (drag == null) return@LaunchedEffect
        while (true) {
            val delta = when {
                cursor.y < viewport.top + 80 -> -14f
                cursor.y > viewport.bottom - 80 -> 14f
                else -> break
            }
            if (scroll.dispatchRawDelta(delta) == 0f) break
            kotlinx.coroutines.delay(16)
        }
    }
    Box(Modifier.fillMaxSize().padding(horizontal = 20.dp).onGloballyPositioned {
        container = it.positionInRoot()
        viewport = it.boundsInRoot()
    }) {
        LazyColumn(Modifier.fillMaxWidth(), state = scroll) {
            if (custom) item(key = "tools") { Column { tools() } }
            plan.days.forEachIndexed { i, day ->
                val due = deadlines.getValue(day.date)
                val lastDay = i == plan.days.lastIndex
                item(key = day.date, contentType = "capacity") {
                    val date = LocalDate.parse(day.date)
                    val closed = day.closed
                    val over = day.over > 0
                    val today = date == model.today
                    val target = hit == date
                    CapacitySlice(first = i == 0, last = lastDay && due.isEmpty()) {
                        if (i > 0) HorizontalDivider(color = colors.outlineVariant)
                        Column(Modifier.fillMaxWidth().background(if (target) colors.primaryContainer else colors.surface)
                            .padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = if (due.isEmpty()) 2.dp else 0.dp)) {
                            Row(Modifier.fillMaxWidth().clickable { open(date) }.heightIn(min = 48.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1.1f)) {
                                    Text(date.print("EEE d"), style = type.titleSmall, color = when {
                                        today || target -> colors.primary
                                        day.closed -> colors.secondary
                                        else -> colors.onSurface
                                    })
                                    if (today) Text("Today", style = type.labelSmall, color = colors.primary)
                                    // Repeats with neither work nor a deadline are in no other place here.
                                    val repeats = day.events.count { it.kind == "occurrence" }
                                    if (day.deadlines + repeats != 0) Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (day.deadlines != 0) {
                                            Icon(Icons.Rounded.Flag, "Deadlines", Modifier.iconSize(14.dp), tint = colors.secondary)
                                            Text(day.deadlines.toString(), Modifier.padding(end = 6.dp), style = type.labelSmall, color = colors.secondary)
                                        }
                                        if (repeats != 0) {
                                            Icon(Icons.Rounded.Repeat, "Repeats", Modifier.iconSize(14.dp), tint = plum)
                                            Text(repeats.toString(), style = type.labelSmall, color = plum)
                                        }
                                    }
                                }
                                CapacityMeter(day, Modifier.weight(2f))
                                Column(Modifier.weight(1.2f).then(if (!over) Modifier else Modifier.heightIn(min = 48.dp)
                                    .clickable(onClickLabel = "See choices") { full = day.date }),
                                    horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.Center) {
                                    val load = loadLabel(day.minutes, closed)
                                    Text(load, Modifier.spoken(load), style = type.titleSmall, textAlign = TextAlign.End,
                                        color = when { over -> colors.error; closed -> colors.secondary; else -> colors.onSurface })
                                    if (over) {
                                        val extra = overText(day.over)
                                        Text(extra, Modifier.spoken(extra), style = type.labelSmall, color = colors.error, textAlign = TextAlign.End)
                                    }
                                    if (!day.capacitySet) Text("Capacity not set", style = type.labelSmall, color = colors.secondary, textAlign = TextAlign.End)
                                    if (day.recurringMinutes > 0) {
                                        val recurring = "↻ " + duration(day.recurringMinutes)
                                        Text(recurring, Modifier.spoken(recurring), style = type.labelSmall, color = plum)
                                    }
                                }
                            }
                            val blocks = day.events.filter { it.block != null && !it.locked && !it.done }
                            if (blocks.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                blocks.forEach { item ->
                                    val task = tasks[item.taskId] ?: return@forEach
                                    val timed = item.block?.time != null
                                    DragPill(DragItem(item.taskId, date, item), wire, task.title, item.blockedBy.isNotEmpty(), item.overlap,
                                        drag?.event == item, if (timed) model.time(localStart(item, model, date).toString()) else "All day",
                                        if (timed) duration(item.minutes) else null, moveActions(model, item))
                                }
                            }
                        }
                    }
                }
                itemsIndexed(due, key = { index, _ -> "${day.date}/$index" }, contentType = { _, _ -> "deadline" }) { index, event ->
                    val last = index == due.lastIndex
                    CapacitySlice(first = false, last = lastDay && last) {
                        Column(Modifier.fillMaxWidth().background(if (hit?.toString() == day.date) colors.primaryContainer else colors.surface)
                            .padding(start = 12.dp, end = 12.dp, bottom = if (last) 2.dp else 0.dp)) {
                            tasks[event.taskId]?.let { task ->
                                Column(Modifier.fillMaxWidth().clickable {
                                    model.nextId = event.occurrenceId
                                    model.open("task/" + task.id)
                                }.heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.Center) {
                                    Text(task.title, style = type.bodyLarge)
                                    DueMark(model, event.start)
                                }
                            }
                        }
                    }
                }
            }
            item(key = "legend") {
                FlowRow(Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(9.dp).background(colors.primary, androidx.compose.foundation.shape.RoundedCornerShape(2.dp)))
                        Text("  Work blocks", style = type.bodySmall, color = colors.secondary)
                    }
                    Text("┊ Capacity", style = type.bodySmall, color = colors.secondary)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Flag, null, Modifier.iconSize(14.dp), tint = colors.secondary)
                        Text(" Deadlines", style = type.bodySmall, color = colors.secondary)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Repeat, null, Modifier.iconSize(14.dp), tint = plum)
                        Text(" Repeats", style = type.bodySmall, color = colors.secondary)
                    }
                }
            }
            val count = plan.unscheduled.size
            item(key = "unscheduledTitle") {
                Section(if (custom) "Unscheduled in range" else "Unscheduled this week", count.toString())
            }
            item(key = "unscheduled") {
                Panel(recessed = true) {
                    if (count == 0 && plan.privateCount == 0) {
                        Text("No unscheduled work", Modifier.padding(16.dp), style = type.bodyMedium, color = colors.secondary)
                    }
                    // Thousands of tasks can be without a day, so they come in parts.
                    var shown by rememberSaveable { mutableIntStateOf(AT_ONCE) }
                    if (count > 0) FlowRow(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        plan.unscheduled.take(shown).forEach { id ->
                            val task = tasks[id] ?: return@forEach
                            DragPill(DragItem(id, null), wire, task.title, task.blockedBy.isNotEmpty(), false, drag?.id == id)
                        }
                    }
                    if (count > shown) TextButton({ shown += AT_ONCE }, Modifier.padding(start = 10.dp, bottom = 6.dp)) { Text("Show ${minOf(AT_ONCE, count - shown)} more") }
                    PrivatePlanRow(model, plan.privateCount)
                }
            }
            item(key = "totals") {
                Column {
                    Spacer(Modifier.height(14.dp))
                    PlanTotals(plan, month = false)
                    val summary = "${counted(plan.taskCount, "task")} · ${counted(plan.commitments, "commitment")} · " +
                        if (plan.days.any { it.capacitySet }) "${duration(plan.capacity)} capacity" else "Capacity not set"
                    Text(summary, Modifier.spoken(summary).padding(vertical = 12.dp), style = type.bodySmall, color = colors.secondary)
                }
            }
        }
        drag?.let { current ->
            val event = current.event
            val origin = current.origin
            val day = hit
            val preview = rememberPreview(model, if (event != null && origin != null && day != null) request(event, origin, day) else null)
            Surface(Modifier.testTag("move-preview").layout { item, limits ->
                // Above the finger and inside the page, whatever its size.
                val card = item.measure(limits.copy(minWidth = 0, minHeight = 0))
                layout(0, 0) {
                    card.place(((cursor.x - container.x).roundToInt() - card.width / 2).coerceIn(0, (limits.maxWidth - card.width).coerceAtLeast(0)),
                        ((cursor.y - container.y).roundToInt() - card.height - 28.dp.roundToPx()).coerceAtLeast(0))
                }
            }.widthIn(max = 280.dp), shape = shape, color = colors.surface, shadowElevation = 6.dp,
                border = BorderStroke(1.dp, colors.primary)) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(tasks[current.id]?.title.orEmpty(), style = type.titleSmall, color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (event != null && preview != null && hit != origin) {
                        val start = model.startOf(event.copy(start = preview.block.start()))
                        Text(start.toLocalDate().print("EEE d MMM") + if (event.block?.time == null) "" else " " + model.time(start.toLocalTime().toString()), style = type.bodyMedium)
                        MoveFacts(model, preview, remember(event) { model.deadlineOf(event) })
                    }
                }
            }
        }
    }
    choose?.let { item ->
        AlertDialog(onDismissRequest = { choose = null }, title = { Text(tasks[item.id]?.title.orEmpty()) }, text = {
            LazyColumn {
                item {
                    Line("Open task", icon = Icons.Rounded.OpenInNew) { choose = null; model.nextId = item.event?.occurrenceId; model.open("task/" + item.id) }
                    item.event?.let { event ->
                        Line(MOVE, icon = Icons.Rounded.Schedule) { choose = null; change = event }
                        if (event.overlap) Line("See what it overlaps", icon = Icons.Rounded.FilterNone) { choose = null; clash = event }
                    }
                    Section("Move block to")
                }
                items(plan.days, key = { it.date }) { day ->
                    val date = LocalDate.parse(day.date)
                    if (date != item.origin) Line(date.print("EEE d MMM"), loadLabel(day.minutes, day.closed)) {
                        choose = null; drop(item, date)
                    }
                }
            }
        }, confirmButton = { TextButton({ choose = null }) { Text("Cancel") } })
    }
    move?.let { (event, preview) -> ScopeSheet({ move = null }) { scope -> model.saveMove(event, preview, scope) } }
    change?.let { MoveSheet(model, it) { change = null } }
    full?.let { date -> plan.days.firstOrNull { it.date == date && it.over > 0 }?.let { OverSheet(model, it) { full = null } } }
    clash?.let { event ->
        plan.days.firstNotNullOfOrNull { day -> clashes(day).firstOrNull { event == it.first || event == it.second }?.let { day to it } }
            ?.let { (day, found) -> ClashSheet(model, day, found) { clash = null } }
    }
}

// Extend the standard panel's rounded ends outside the visible slice. The lazy
// rows meet with a single continuous border, including when scrolling mid-day.
@Composable
private fun CapacitySlice(first: Boolean, last: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val before = if (first) 0.dp else 14.dp
    val after = if (last) 0.dp else 14.dp
    Panel(Modifier.clipToBounds().layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        val top = before.roundToPx()
        layout(child.width, child.height - top - after.roundToPx()) { child.placeRelative(0, -top) }
    }) {
        Column(Modifier.padding(top = before, bottom = after), content = content)
    }
}

private class DragWire(val start: (DragItem, Offset) -> Unit, val update: (Offset) -> Unit,
                       val finish: (Boolean) -> Unit, val click: (DragItem) -> Unit)

/** How many tasks a page that can't draw them as they come into view shows at a time. */
internal const val AT_ONCE = 60

@Composable
private fun DragPill(item: DragItem, actions: DragWire, title: String, blocked: Boolean, overlap: Boolean, active: Boolean,
                     start: String? = null, length: String? = null, moves: List<CustomAccessibilityAction> = emptyList()) {
    val state = listOfNotNull("Blocked".takeIf { blocked }, "Overlap".takeIf { overlap })
    val quiet = colors.secondary
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val latest by rememberUpdatedState(actions)
    val pinnable = LocalPinnableContainer.current
    Row(Modifier.heightIn(min = 48.dp).widthIn(max = 328.dp)
        .onGloballyPositioned { coordinates = it }
        .pointerInput(item, pinnable) {
            // Keep the source's gesture handler alive when the list scrolls it out of view.
            var pin: PinnableContainer.PinnedHandle? = null
            fun release() { pin?.release(); pin = null }
            try {
                detectDragGesturesAfterLongPress(
                    onDragStart = { point -> coordinates?.takeIf { it.isAttached }?.let {
                        pin = pinnable?.pin()
                        latest.start(item, it.localToRoot(point))
                    } },
                    onDragEnd = { release(); latest.finish(true) }, onDragCancel = { release(); latest.finish(false) },
                    onDrag = { change, _ ->
                        change.consume()
                        coordinates?.takeIf { it.isAttached }?.let { latest.update(it.localToRoot(change.position)) }
                    }
                )
            } finally { release() }
        }.clickable { actions.click(item) }.semantics { if (moves.isNotEmpty()) customActions = moves }.padding(vertical = 4.dp).clip(shape)
        .background(if (active) colors.primaryContainer else colors.surface)
        .border(1.dp, if (active) colors.primary else colors.outlineVariant, shape)
        .padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (blocked) Icon(Icons.Rounded.Link, null, Modifier.iconSize(16.dp), tint = colors.secondary)
        // Planned work starts with its time. Unscheduled work has none, so it keeps the handle.
        else if (start == null) Grip("Drag to a day", 16.dp)
        Text(buildAnnotatedString {
            if (start != null) withStyle(SpanStyle(quiet)) { append("$start  ") }
            append((listOfNotNull(title, length) + state).joinToString("\u00a0· "))
        }, Modifier.semantics { contentDescription = (listOfNotNull(start, title, length?.let(::inWords)) + state).joinToString() },
            style = type.bodyMedium, maxLines = if (LocalDensity.current.fontScale > 1.3f) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CapacityMeter(day: DayPlan, modifier: Modifier) {
    val tray = colors.surfaceVariant
    val blue = colors.primary
    val red = colors.error
    val marker = colors.secondary
    val ink = colors.onSurface
    Canvas(modifier.height(28.dp).semantics {
        contentDescription = inWords("${duration(day.minutes)} planned" + if (day.capacitySet) " against ${duration(day.capacity)} capacity" else ". Capacity not set")
    }) {
        val max = maxOf(if (day.capacitySet) 60f else 480f, day.minutes.toFloat(), day.capacity * 1.33f)
        val y = size.height / 2f
        val scale = size.width / max
        val target = day.capacity * scale
        val stroke = 7.dp.toPx()
        drawRoundRect(tray, Offset(0f, y - stroke / 2), Size(size.width, stroke), CornerRadius(stroke / 2))
        var used = 0f
        for (event in day.events.filter { it.minutes > 0 }) {
            val end = used + event.minutes * scale
            val gap = minOf(1.dp.toPx(), (end - used) / 6)
            val color = if (event.locked) ink else blue
            fun segment(start: Float, to: Float, tint: Color) {
                if (to > start) drawRoundRect(tint, Offset(start + gap, y - stroke / 2),
                    Size((to - start - 2 * gap).coerceAtLeast(1f), stroke), CornerRadius(2.dp.toPx()))
            }
            // A closed day (capacity 0) has nothing to exceed: draw its work neutrally, not as overload.
            if (!day.capacitySet) segment(used, end, color)
            else if (day.closed) segment(used, end, if (event.locked) ink else marker)
            else {
                segment(used, minOf(end, target), color)
                segment(maxOf(used, target), end, red)
            }
            used = end
        }
        // Work a past day had that has left the plan since, such as that of an archived list.
        val total = day.minutes * scale
        if (total > used + 1) {
            val limit = if (day.capacitySet && !day.closed) target.coerceIn(used, total) else total
            for ((from, to, tint) in listOf(Triple(used, limit, marker), Triple(limit, total, red))) if (to > from + 1)
                drawRoundRect(tint, Offset(from + 1.dp.toPx(), y - stroke / 2), Size(to - from - 1.dp.toPx(), stroke), CornerRadius(2.dp.toPx()))
        }
        if (day.capacitySet) drawLine(marker, Offset(target, 1f), Offset(target, size.height - 1), 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())))
    }
}

@Composable
private fun PrivatePlanRow(model: Planner, count: Int) {
    if (count > 0) Line(if (count == 1) "1 private task" else "$count private tasks", icon = Icons.Rounded.Lock) {
        model.unlock()
    }
}
