package com.parvg.daylight

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.parvg.daylight.track.*
import daylight.core.*
import daylight.store.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs

// My progress. Every number is the size of a list, and opens it. The page never adds or compares by itself: all of it
// comes from the shared calculation, which other screens use too.

internal class ProgressAnswer(val view: ProgressView?, val error: String?)

/** Reads the whole library, so never on the main thread. */
internal fun DaylightStore.progressAnswer(ask: ProgressRequest): ProgressAnswer = codec.parseToJsonElement(progress(codec.encodeToString(ask))).jsonObject.let {
    ProgressAnswer(it["progress"]?.let { view -> codec.decodeFromJsonElement<ProgressView>(view) }, it["error"]?.jsonPrimitive?.contentOrNull)
}
@Composable internal fun Planner.progress(ask: ProgressRequest): ProgressAnswer? = kept("progress" to ask) { store.progressAnswer(ask) }

/** The page with the items behind one number. The items themselves are never in the route: they are read again there. */
internal fun tasksRoute(what: String, ask: ProgressRequest) = "progressTasks/$what/" + codec.encodeToString(ask)
internal fun asked(id: String): Pair<String, ProgressRequest> = id.substringBefore('/') to codec.decodeFromString(id.substringAfter('/'))

// ---- Words

private fun String.day() = LocalDate.parse(this)

/** The days [ask] is about. */
private fun Planner.days(ask: ProgressRequest): Pair<LocalDate, LocalDate> {
    val date = ask.date?.day() ?: today
    return when (ask.period) {
        "day" -> date to date
        "week" -> planWeek(date, state.settings.firstWeekday).let { it to it.plusDays(6) }
        "month" -> date.withDayOfMonth(1).let { it to it.plusMonths(1).minusDays(1) }
        else -> (ask.start?.day() ?: today) to (ask.end?.day() ?: today)
    }
}
private fun Planner.title(ask: ProgressRequest): String = days(ask).let { (start, end) -> when (ask.period) {
    "day" -> if (start == today) "Today, ${start.label("d MMM")}" else start.label("EEE d MMM") + if (start.year == today.year) "" else " ${start.year}"
    "month" -> start.label("MMMM yyyy")
    else -> spanLabel(start, end)
} }

private fun ProgressView.change(what: String) = if (what == "focus") focus else changes.find { it.what == what }
private fun Planner.before(view: ProgressView) = view.earlier.let { called(view.period, it.start, it.end) }

/** "2 more than this time last week". Null while there is too little to compare, or nothing on the other side. */
private fun Planner.changeText(view: ProgressView, what: String): String? {
    val c = view.change(what)?.takeIf { view.enoughData && view.current.length > 0 } ?: return null
    val percent = what == "done" || what == "onTime"
    // Either side can be the empty one. The page already says so about its own days.
    if (c.nothing) return if (what == "done" && view.earlier.percent == null) "Nothing was planned ${before(view)}"
        else if (what == "onTime" && view.earlier.onTimePercent == null) "No deadlines ${before(view)}" else null
    val point = view.earlier.let { sofar(view.period, it.start, it.end, it.partial) }
    if (c.difference == 0) return "Same as $point"
    val n = abs(c.difference)
    if (percent) return "${if (c.difference > 0) "Up" else "Down"} ${counted(n, "point")} on $point"
    val length = what == "minutes" || what == "focus"
    val text = if (length) "${duration(n)} ${if (c.difference > 0) "more" else "less"} than $point" else "$n ${if (c.difference > 0) "more" else "fewer"} than $point"
    // Two periods of another length are only fair by the day.
    fun rate(value: Double) = if (length) duration(Math.round(value).toInt()) else value.short(1)
    return if (view.sameLength) text else "$text. ${rate(c.nowPerDay)} a day, ${rate(c.beforePerDay)} before"
}

private const val TOO_LITTLE = "Not enough data yet. Comparisons start with 5 finished items and 7 days."

// ---- The page

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ProgressScreen(model: Planner, json: String = "", provided: ProgressView? = null) {
    var ask by draft("ask") { if (json.isEmpty()) ProgressRequest("week") else codec.decodeFromString<ProgressRequest>(json) }
    var filtering by rememberSaveable { mutableStateOf(false) }
    var moving by rememberSaveable { mutableStateOf<String?>(null) }
    // A tag may come from Private work, and a Private list must not be named.
    OnRelock(model) { moving = null; ask = ask.copy(tag = null, listId = ask.listId?.takeIf { model.folder(it)?.isPrivate == false }) }
    val answer = provided?.let { ProgressAnswer(it, null) } ?: model.progress(ask)
    val scroll = rememberLazyListState()
    val narrowed = ask.listId != null || ask.tag != null || ask.priority != null
    fun open(what: String) = model.open(tasksRoute(what, ask))
    Column(Modifier.fillMaxSize()) {
        Header("My progress", model::back) {
            TextButton({ filtering = true }) {
                Icon(Icons.Rounded.Tune, null, Modifier.iconSize(20.dp))
                Text("Filter", Modifier.padding(start = 6.dp))
            }
        }
        LazyColumn(Modifier.fillMaxSize().testTag("progress"), scroll, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 30.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item("period") { Period(model, ask) { ask = it } }
            if (narrowed) item("filters") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    @Composable fun Narrow(name: String, clear: () -> Unit) = Box(Modifier.semantics(mergeDescendants = true) { onClick("Remove filter", null) }) { Chip("$name  ×", true, clear) }
                    ask.listId?.let { Narrow(model.folder(it)?.name ?: "List") { ask = ask.copy(listId = null) } }
                    ask.tag?.let { Narrow("#$it") { ask = ask.copy(tag = null) } }
                    ask.priority?.let { Narrow(priorityName(it)) { ask = ask.copy(priority = null) } }
                }
            }
            val view = answer?.view
            if (answer == null) item("wait") { Box(Modifier.fillMaxWidth().padding(top = 60.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
            else if (view == null) item("error") { Text(answer.error ?: "This can’t be shown.", color = colors.secondary) }
            else page(model, view, narrowed, ::open) { moving = it }
        }
    }
    if (filtering) PlanSheet({ filtering = false }) {
        Text("Filter", Modifier.semantics { heading() }, style = type.headlineMedium)
        Panel { ScopeRows(model, ask.listId, ask.tag, ask.priority) { list, tag, priority -> ask = ask.copy(listId = list, tag = tag, priority = priority) } }
        if (narrowed) TextButton({ ask = ask.copy(listId = null, tag = null, priority = null) }) { Text("Clear") }
        Primary("Done") { filtering = false }
    }
    moving?.let { MoveWork(model, it) { moving = null } }
}

private fun priorityName(key: String?) = when (key) { null, "none" -> "No priority"; else -> key.replaceFirstChar(Char::uppercase) + " priority" }

/** The move sheet of Plan for an overloaded day. It suggests a day with room, and moves nothing by itself. */
@Composable private fun MoveWork(model: Planner, date: String, close: () -> Unit) {
    val day by produceState<DayPlan?>(null, date, model.state) { value = withContext(Dispatchers.Default) { model.schedule(date.day()).days.single() } }
    day?.let { if (it.over > 0) OverSheet(model, it, close) else LaunchedEffect(Unit) { close() } }
}

/** Which days, and what they are held against. */
@Composable private fun Period(model: Planner, ask: ProgressRequest, change: (ProgressRequest) -> Unit) {
    val (start, end) = model.days(ask)
    val periods = modes.map { it.lowercase() }
    /** Only a date away from today is kept, so that "this week" is still this week tomorrow. */
    fun at(date: LocalDate, period: String = ask.period) = ask.copy(period = period, date = date.toString()).let { if (model.days(it).let { (a, b) -> model.today in a..b }) it.copy(date = null) else it }
    fun choose(period: String) = change(
        if (period == "custom") ask.copy(period = period, date = null, start = start.toString(), end = end.toString(), against = "previous")
        // From another period the day that is in sight is kept: today when it is one of them.
        else at(if (model.today in start..end) model.today else start, period).copy(start = null, end = null, against = "previous", againstStart = null, againstEnd = null))
    fun days(from: String, to: String) = change(ask.copy(start = from, end = minOf(to.day(), from.day().plusDays(365)).toString()))
    val jump = datePicker(model, start.toString()) { change(at(it.day())) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PeriodChoice(periods.indexOf(ask.period), Modifier.fillMaxWidth()) { choose(periods[it]) }
        if (ask.period == "custom") Box(Modifier.padding(top = 6.dp)) { Dates(model, start.toString(), end.toString(), ::days) }
        else {
            val name = ask.period
            fun step(by: Long) = change(at(when (name) { "day" -> start.plusDays(by); "week" -> start.plusWeeks(by); else -> start.plusMonths(by) }))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Action(Icons.Rounded.ChevronLeft, "Previous $name") { step(-1) }
                TextButton(jump, Modifier.weight(1f).semantics { onClick("Choose a date", null) }) { Text(model.title(ask), style = type.titleMedium, color = colors.onSurface) }
                Action(Icons.Rounded.ChevronRight, "Next $name") { step(1) }
            }
        }
        // Days to come have nothing to hold against others yet.
        if (start <= model.today) Against(model, ask, start, end, change)
    }
}

@Composable private fun Against(model: Planner, ask: ProgressRequest, start: LocalDate, end: LocalDate, change: (ProgressRequest) -> Unit) {
    val length = ChronoUnit.DAYS.between(start, end) + 1
    val previous = when (ask.period) {
        "day" -> model.called("day", start.minusDays(1).toString(), start.minusDays(1).toString())
        "week" -> model.called("week", start.minusDays(7).toString(), start.minusDays(1).toString())
        "month" -> start.minusMonths(1).let { model.called("month", it.toString(), start.minusDays(1).toString()) }
        else -> if (length == 1L) "the day before" else "the $length days before"
    }
    val same = "the same weekday a week earlier"
    val own = ask.againstStart to ask.againstEnd
    val options = when (ask.period) { "day" -> listOf("previous" to previous, "lastWeek" to same); "custom" -> listOf("previous" to previous, "custom" to "dates you choose"); else -> emptyList() }
    val now = if (ask.against == "custom" && own.first != null) spanLabel(own.first!!.day(), own.second!!.day()) else options.find { it.first == ask.against }?.second ?: previous
    if (options.isEmpty()) Text("Compared with $now", Modifier.fillMaxWidth(), style = type.bodySmall, color = colors.secondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    else {
        var open by remember { mutableStateOf(false) }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            TextButton({ open = true }) {
                Text("Compared with $now", Modifier.weight(1f, fill = false), style = type.bodySmall)
                Icon(Icons.Rounded.UnfoldMore, "Change", Modifier.padding(start = 4.dp).iconSize(16.dp))
            }
            DropdownMenu(open, { open = false }, containerColor = colors.surface) {
                for ((id, name) in options) DropdownMenuItem({ Text(name.replaceFirstChar(Char::uppercase)) }, {
                    open = false
                    change(ask.copy(against = id, againstStart = if (id == "custom") start.minusDays(length).toString() else null, againstEnd = if (id == "custom") start.minusDays(1).toString() else null))
                }, trailingIcon = if (id == ask.against) {{ Icon(Icons.Rounded.Check, "Selected", tint = colors.primary) }} else null)
            }
        }
        if (ask.against == "custom") Dates(model, own.first!!, own.second!!) { a, b -> change(ask.copy(againstStart = a, againstEnd = minOf(b.day(), a.day().plusDays(365)).toString())) }
    }
}

/** A number that opens its items. With none there is nothing to open. */
@Composable internal fun NumberRow(label: String, count: String, note: String? = null, alert: ImageVector? = null, open: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().then(if (open == null) Modifier.semantics(mergeDescendants = true) {} else Modifier.clickable(role = Role.Button, onClick = open))
        .heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f, fill = false), style = type.bodyLarge)
                if (alert != null) Icon(alert, null, Modifier.iconSize(18.dp), tint = colors.error)
            }
            if (note != null) Hint(note)
        }
        Text(count, Modifier.spoken(count), style = type.titleMedium, color = if (open == null) colors.secondary else colors.onSurface)
        if (open == null) Spacer(Modifier.width(18.dp)) else Icon(Icons.Rounded.ChevronRight, null, Modifier.iconSize(18.dp), tint = colors.secondary)
    }
}

/** Rows of one panel with a line between them. */
@Composable private fun Rows(rows: List<@Composable () -> Unit>) = Panel { rows.forEachIndexed { i, row -> if (i > 0) HorizontalDivider(color = colors.outlineVariant); row() } }

private fun LazyListScope.page(model: Planner, view: ProgressView, narrowed: Boolean, open: (String) -> Unit, move: (String) -> Unit) {
    val p = view.current
    val today = model.today.toString()
    val running = today in p.start..p.end
    fun row(label: String, what: String, count: Int, note: String? = null, alert: ImageVector? = null): @Composable () -> Unit =
        { NumberRow(label, count.toString(), note, alert.takeIf { count > 0 }, if (count > 0) {{ open(what) }} else null) }

    item("done") { Panel {
        val ahead = p.ahead.size
        val said = when {
            p.planned.isNotEmpty() -> "${p.percent}% of what was planned" + if (p.partial) " so far" else ""
            ahead > 0 -> "Nothing planned has come up yet"
            p.added.isNotEmpty() -> "Nothing was planned beforehand"
            else -> "Nothing was planned"
        }
        Row(Modifier.fillMaxWidth().then(if (p.planned.isEmpty()) Modifier.semantics(mergeDescendants = true) {} else Modifier.clickable(role = Role.Button) { open("planned") }).padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
            p.percent?.let { CompletionRing(it) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (p.planned.isNotEmpty()) Text("${p.done.size} of ${p.planned.size} done", style = type.headlineMedium)
                Text(said, style = if (p.planned.isEmpty()) type.titleMedium else type.bodyMedium)
                model.changeText(view, "done")?.let { Text(it, style = type.bodyMedium, color = colors.secondary) }
            }
        }
    } }
    val notes = listOfNotNull(
        "Some of these days are based on current dates, from before changes were recorded.".takeIf { p.approximate || view.earlier.approximate },
        TOO_LITTLE.takeIf { !view.enoughData })
    if (notes.isNotEmpty()) item("notes") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { notes.forEach { Hint(it) } } }

    // What still needs something.
    item("open") { Rows(listOfNotNull(
        row("Planned ahead", "ahead", p.ahead.size).takeIf { p.ahead.isNotEmpty() },
        row("Remaining", "remaining", p.remaining.size),
        view.now?.let { row("Overdue", "overdue", it.overdue.size, alert = Icons.Rounded.Flag) },
        view.now?.let { row("Coming deadlines", "coming", it.coming.size, "Next 7 days") },
        view.now?.carriedOver?.takeIf { it.isNotEmpty() }?.let { row("Left from yesterday", "yesterday", it.size) },
        row("Conflicts", "conflicts", p.conflicts.size, "Planned at the same time".takeIf { p.conflicts.isNotEmpty() }))) }

    // Days to come have not gone well or badly yet, and a new library has no zeros to compare.
    val still = listOf(p.finished, p.onTime, p.late, p.postponed, p.carriedOver, p.missed, p.skipped, p.added).all { it.isEmpty() }
    val coming = p.start > today
    if (!still || !coming) item("so far label") { SectionLabel(if (running || coming) "So far" else "How it went", Modifier.padding(top = 10.dp)) }
    if (still && !coming && !view.enoughData) item("so far") { Hint("Nothing finished or moved" + if (running) " yet." else ".") }
    else if (!still || !coming) item("so far") {
        val settled = p.onTime.size + p.late.size
        fun kept(what: String, vararg more: String?) = (listOf(*more) + model.changeText(view, what)).filterNotNull().joinToString(" · ").ifEmpty { null }
        val unplanned = p.finished.size - p.finished.count { it in p.planned.toSet() }
        Rows(listOfNotNull(
            row("Finished", "finished", p.finished.size, kept("finished", "$unplanned not planned".takeIf { unplanned > 0 })),
            row("On time", "onTime", p.onTime.size, if (settled == 0) "No deadlines ${model.called(view.period, p.start, p.end)}" else kept("onTime", "${p.onTimePercent}% of ${counted(settled, "deadline")}")),
            row("Late", "late", p.late.size, alert = Icons.Rounded.Flag),
            row("Postponed", "postponed", p.postponed.size, kept("postponed", "${p.postponedOften.size} moved twice or more".takeIf { p.postponedOften.isNotEmpty() })),
            row("Carried over", "carriedOver", p.carriedOver.size, kept("carriedOver")),
            row("Missed repeats", "missed", p.missed.size, kept("missed")).takeIf { p.missed.isNotEmpty() },
            row("Skipped", "skipped", p.skipped.size).takeIf { p.skipped.isNotEmpty() },
            row("Added on the day", "added", p.added.size, "Not in the percentage").takeIf { p.added.isNotEmpty() }))
    }

    item("time label") { SectionLabel("Planned time", Modifier.padding(top = 10.dp)) }
    item("time") { TimePanel(model, view, narrowed, open, move) }
    // Measured, so it stands apart from the plan.
    if (p.focusMinutes > 0 || p.focused.isNotEmpty()) item("focus") { Rows(listOf { NumberRow("Focus time", duration(p.focusMinutes), model.changeText(view, "focus")) { open("focus") } }) }

    if (view.period != "day") {
        item("trend label") { SectionLabel("Planned and done", Modifier.padding(top = 10.dp)) }
        item("trend") {
            val days = p.days
            when {
                days.all { it.planned.isEmpty() } -> Hint("Nothing was planned on these days.")
                !view.enoughData -> Hint("Not enough data yet.")
                else -> Panel { Column(Modifier.padding(14.dp)) {
                    if (days.size <= 31) DoneBars(days.map { d -> d.date.day().let { DonePart(it.label("EEEE d"), if (days.size > 7) it.label(if (days.size > 14) "d MMM" else "d") else it.label("EEEEE"), d.date == today, d.planned.size, d.done.size) } }, "day")
                    // An item that was planned on two days of a week is one item of that week.
                    else DoneBars(days.chunked(7).map { week -> DonePart("the week from " + week.first().date.day().label("d MMMM"), week.first().date.day().label("d MMM"), false,
                        week.flatMapTo(hashSetOf()) { it.planned }.size, week.flatMapTo(hashSetOf()) { it.done }.size) }, "week")
                } }
            }
        }
    }

    if (p.byList.isNotEmpty() || p.byPriority.isNotEmpty()) item("shares") { Shares(model, p, open) }

    if (view.goals.isNotEmpty()) {
        item("goals label") { SectionLabel("Goals", Modifier.padding(top = 10.dp)) }
        item("goals") { Rows(view.goals.map { goal -> { GoalSummary(model, goal, Modifier.clickable { model.open("goal/${goal.id}") }.padding(14.dp)) } }) }
    }
    item("about") { Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (view.deleted.isNotEmpty()) Hint("${counted(view.deleted.size, "item")} here ${if (view.deleted.size == 1) "is" else "are"} in Recently Deleted.")
        Hint("Archived lists stay in past days. Tasks deleted for good are not counted.")
    } }
}

@Composable private fun TimePanel(model: Planner, view: ProgressView, narrowed: Boolean, open: (String) -> Unit, move: (String) -> Unit) {
    val p = view.current
    val today = model.today.toString()
    val total = p.minutes + p.minutesAhead + p.privateMinutes
    val single = p.days.singleOrNull()
    fun day(date: String) = open("day:$date")
    Panel {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val headline = when {
                total == 0 -> "No time was planned"
                single == null || narrowed -> "${duration(total)} planned"
                single.closed -> "${duration(total)} planned on a day off"
                single.capacity == null -> "${duration(total)} planned. Capacity not set"
                else -> "${duration(total)} planned of ${duration(single.capacity!!)}"
            }
            Text(headline, Modifier.spoken(headline), style = type.titleMedium)
            // The comparison only reaches as far as the period does.
            model.changeText(view, "minutes")?.let { Hint(if (p.partial && single == null) "${duration(p.minutes)} so far, ${it.replaceFirstChar(Char::lowercase)}" else it) }
            if (single != null) Timeline(model, single.date, view, narrowed)
            else if (p.days.any { it.load > 0 }) Box(Modifier.padding(top = 10.dp)) { when {
                p.days.size <= 14 -> LoadBars(p.days, today, narrowed, ::day)
                p.days.size <= 62 -> LoadMap(p.days, today, model.state.settings.firstWeekday, narrowed, ::day)
                else -> WeekBars(p.days.chunked(7), narrowed)
            } }
        }
        // The work of these days can still move.
        val ahead = p.days.filter { it.over > 0 && it.date >= today }
        ahead.take(3).forEach { d ->
            HorizontalDivider(color = colors.outlineVariant)
            Row(Modifier.padding(start = 14.dp, end = 6.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical = 8.dp).semantics(mergeDescendants = true) {}) {
                    val over = "${if (d.date == today) "Today" else d.date.day().label("EEE d MMM")} is over by ${duration(d.over)}"
                    Text(over, Modifier.spoken(over), style = type.bodyLarge)
                    val room = d.room?.let { "${it.date.day().label("EEE d MMM")} has ${duration(it.free)} free" } ?: "No day in the next two weeks has room for it"
                    Hint(room)
                }
                TextButton({ move(d.date) }) { Text("Move work") }
            }
        }
        val rows = listOfNotNull<@Composable () -> Unit>(
            if (p.overloaded.size > ahead.take(3).size) {{ NumberRow("Overloaded days", p.overloaded.size.toString(), model.changeText(view, "overloaded")) { open("overloaded") } }} else null,
            if (single == null && p.busiest.isNotEmpty()) {{ NumberRow("Busiest days", p.busiest.size.toString(), p.busiest.joinToString { it.day().label("EEE d MMM") }) { open("busiest") } }} else null,
            if (p.repeatedConflicts.isNotEmpty()) {{ NumberRow("Repeated conflicts", p.repeatedConflicts.size.toString(), "The same two tasks on two days or more") { open("repeated") } }} else null,
            if (single == null && total > 0) {{ NumberRow("Each day", "") { open("days") } }} else null,
            if (p.privateCount > 0) {{ NumberRow(counted(p.privateCount, "private task"), duration(p.privateMinutes)) { model.unlock() } }} else null)
        rows.forEach { HorizontalDivider(color = colors.outlineVariant); it() }
    }
}

/** The day from morning to evening, as it stands now. */
@Composable private fun Timeline(model: Planner, date: String, view: ProgressView, narrowed: Boolean) {
    val plan = model.kept("day $date") { model.store.androidPlan(date, date, null, null).days.single() } ?: return
    // The same work as the numbers: the filters, and nothing that only the plan of now has.
    val mine = view.current.let { (it.planned + it.ahead + it.added + it.finished).toHashSet() }
    val events = plan.events.filter { it.kind == "block" && it.minutes > 0 && if (it.locked) !narrowed else (it.occurrenceId ?: it.taskId) in mine }
    val timed = events.filter { it.segmentStart != null }
    if (timed.isNotEmpty()) Box(Modifier.padding(top = 10.dp)) { DayTimeline(model, timed, model.now.zone) }
    val loose = events.size - timed.size
    if (loose > 0) Hint("${counted(loose, "item")} without a time")
}

@Composable private fun Shares(model: Planner, p: PeriodProgress, open: (String) -> Unit) {
    var priorities by rememberSaveable { mutableStateOf(false) }
    val shares = if (priorities) p.byPriority else p.byList
    val most = shares.maxOfOrNull { it.minutes } ?: 0
    Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel(if (priorities) "Planned time by priority" else "Planned time by list")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((name, on) in listOf("Lists" to false, "Priorities" to true)) Box(Modifier.semantics(mergeDescendants = true) { selected = priorities == on }) { Chip(name, priorities == on) { priorities = on } }
        }
        Rows(shares.map { share -> {
            val name = if (priorities) priorityName(share.key) else if (share.key == null) "Inbox" else model.folder(share.key)?.name ?: "Deleted list"
            Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { open((if (priorities) "priority:" else "list:") + share.key.orEmpty()) }.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(name, style = type.bodyLarge)
                        Hint("${share.done.size} of ${share.planned.size} done" + if (!priorities && model.folder(share.key)?.archived == true) " · Archived" else "")
                    }
                    Text(duration(share.minutes), Modifier.spoken(duration(share.minutes)), style = type.titleMedium)
                    Icon(Icons.Rounded.ChevronRight, null, Modifier.iconSize(18.dp), tint = colors.secondary)
                }
                if (most > 0) Meter(share.minutes.toFloat() / most, colors.primary)
            }
        } })
    }
}

// ---- What is behind a number

@Composable internal fun ProgressTasksScreen(model: Planner, id: String, provided: ProgressView? = null) {
    val (what, asked) = remember(id) { asked(id) }
    val key = what.substringAfter(':', "")
    // A single day is a page of its own, whatever period it was opened from.
    val ask = if (what.startsWith("day:")) ProgressRequest("day", key, listId = asked.listId, tag = asked.tag, priority = asked.priority) else asked
    val answer = provided?.let { ProgressAnswer(it, null) } ?: model.progress(ask)
    var moving by rememberSaveable { mutableStateOf<String?>(null) }
    OnRelock(model) { moving = null }
    val title = when (what.substringBefore(':')) {
        "planned" -> "Planned"; "ahead" -> "Planned ahead"; "remaining" -> "Remaining"; "overdue" -> "Overdue"; "coming" -> "Coming deadlines"
        "yesterday" -> "Left from yesterday"; "conflicts" -> "Conflicts"; "repeated" -> "Repeated conflicts"; "finished" -> "Finished"; "onTime" -> "On time"; "late" -> "Late"
        "postponed" -> "Postponed"; "carriedOver" -> "Carried over"; "missed" -> "Missed repeats"; "skipped" -> "Skipped"; "added" -> "Added on the day"; "focus" -> "Focus time"
        "overloaded" -> "Overloaded days"; "busiest" -> "Busiest days"; "days" -> "Each day"; "day" -> key.day().label("EEEE d MMM")
        "list" -> if (key.isEmpty()) "Inbox" else model.folder(key)?.name ?: "Deleted list"
        else -> priorityName(key)
    }
    val filter = listOfNotNull(model.folder(ask.listId)?.name, ask.tag?.let { "#$it" }, ask.priority?.let(::priorityName))
    val subtitle = (listOf(model.title(ask)).filter { !what.startsWith("day:") } + filter).joinToString(" · ").ifEmpty { null }
    Column(Modifier.fillMaxSize()) {
        Header(title, model::back, subtitle)
        val view = answer?.view
        if (view == null) return Text(answer?.error.orEmpty(), Modifier.padding(20.dp), color = colors.secondary)
        val p = view.current
        val today = model.today.toString()
        val finished = remember(p) { (p.finished + p.done + p.onTime).toHashSet() }
        LazyColumn(Modifier.fillMaxSize().testTag("progressTasks"), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 30.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            fun list(name: String, ids: List<String>, open: Boolean = false, none: String? = null) = items(name, ids, model, none, open, finished)
            fun halves(planned: List<String>, done: List<String>) {
                val there = done.toHashSet()
                list("Not done", planned.filter { it !in there }, true)
                list("Done", done)
            }
            fun dates(dates: List<DayProgress>) = item { Rows(dates.map { d -> {
                val note = listOfNotNull(if (d.closed) "Day off" else d.capacity?.let { "Capacity ${duration(it)}" } ?: "Capacity not set", if (d.over > 0) overText(d.over) else null,
                    if (d.planned.isEmpty()) null else "${d.done.size} of ${d.planned.size} done").joinToString(" · ")
                NumberRow(d.date.day().label("EEE d MMM"), duration(d.load), note, if (d.over > 0) Icons.Rounded.ErrorOutline else null) { model.open(tasksRoute("day:${d.date}", ask)) }
            } }) }
            fun pairs(pairs: List<Conflict>) = pairs.forEachIndexed { i, pair ->
                item("pair $i") { Column(Modifier.padding(top = 8.dp)) {
                    Hint(pair.dates.take(5).joinToString { it.day().label("EEE d MMM") } + if (pair.dates.size > 5) " and ${pair.dates.size - 5} more" else "", Modifier.padding(bottom = 6.dp))
                    Panel { ItemRow(model, pair.first, true); HorizontalDivider(color = colors.outlineVariant); ItemRow(model, pair.second, true) }
                } }
            }
            when (what.substringBefore(':')) {
                "planned" -> halves(p.planned, p.done)
                "ahead" -> list("On the days to come", p.ahead, true, "Nothing left here.")
                "remaining" -> list("Still to do", p.remaining, true, "Nothing left here.")
                "overdue" -> list("Past their deadline or date", view.now?.overdue.orEmpty(), true, "Nothing is overdue.")
                "coming" -> list("Next 7 days", view.now?.coming.orEmpty(), true, "No deadlines in the next 7 days.")
                "yesterday" -> list("Not done yesterday", view.now?.carriedOver.orEmpty(), true, "Nothing left here.")
                "conflicts" -> if (p.conflicts.isEmpty()) item { Hint("No conflicts.") } else pairs(p.conflicts)
                "repeated" -> if (p.repeatedConflicts.isEmpty()) item { Hint("No conflicts.") } else pairs(p.repeatedConflicts)
                "finished" -> { val planned = p.planned.toHashSet(); list("Planned", p.finished.filter { it in planned }); list("Not planned", p.finished.filter { it !in planned }) }
                "onTime" -> list("Done by the deadline", p.onTime, none = "Nothing here.")
                "late" -> list("After the deadline", p.late, true, "Nothing here.")
                "postponed" -> { val often = p.postponedOften.toHashSet(); list("Moved twice or more", p.postponed.filter { it in often }, true); list("Moved once", p.postponed.filter { it !in often }, true) }
                "carriedOver" -> list("Not done on their day", p.carriedOver, true, "Nothing here.")
                "missed" -> list("Not done on their date", p.missed, none = "Nothing here.")
                "skipped" -> list("Skipped", p.skipped, none = "Nothing here.")
                "focus" -> list("Measured on", p.focused, true, "Nothing here.")
                "added" -> list("Given a day after it began", p.added, true, "Nothing here.")
                "overloaded" -> dates(p.days.filter { it.date in p.overloaded })
                "busiest" -> dates(p.busiest.mapNotNull { date -> p.days.find { it.date == date } })
                "days" -> dates(p.days)
                "day" -> p.days.single().let { d ->
                    dayTop(model, d, today) { moving = d.date }
                    halves(d.planned, d.done)
                    list("Added on the day", d.added.filter { it !in d.finished }, true)
                    list("Finished without a plan", d.finished.filter { it !in d.planned })
                    if (d.focusMinutes > 0) list("Focus time · ${duration(d.focusMinutes)}", p.focused)
                    if (d.privateCount > 0) item { Panel { NumberRow(counted(d.privateCount, "private task"), duration(d.privateMinutes)) { model.unlock() } } }
                    item { Panel { PageLink("Open in Plan", icon = Icons.Rounded.CalendarMonth) { model.selectedDate = d.date.day(); model.planMode = 0; model.open("plan") } } }
                }
                "list" -> p.byList.find { it.key.orEmpty() == key }.let { if (it == null) item { Hint("Nothing here.") } else halves(it.planned, it.done) }
                else -> p.byPriority.find { it.key.orEmpty() == key }.let { if (it == null) item { Hint("Nothing here.") } else halves(it.planned, it.done) }
            }
        }
    }
    moving?.let { MoveWork(model, it) { moving = null } }
}

private fun LazyListScope.dayTop(model: Planner, day: DayProgress, today: String, move: () -> Unit) = item("day") {
    Panel { Row(Modifier.padding(start = 14.dp, end = 6.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val load = duration(day.load) + " planned" + if (day.closed) " on a day off" else day.capacity?.let { " of ${duration(it)}" } ?: ". Capacity not set"
            Text(load, Modifier.spoken(load), style = type.titleMedium)
            if (day.over > 0) Fact(Icons.Rounded.ErrorOutline, overText(day.over), colors.error)
            if (day.over > 0) day.room?.let { r -> "${r.date.day().label("EEE d MMM")} has ${duration(r.free)} free".let { Hint(it) } }
            if (day.approximate) Hint("Based on current dates")
        }
        if (day.over > 0 && day.date >= today) TextButton(move) { Text("Move work") }
    } }
}
