package daylight.store

import daylight.core.*
import kotlinx.datetime.*
import kotlinx.serialization.json.*

/* Logging with one tap, and the month and the days of a tracker. Saves answer like [DaylightStore.execute]. */

private const val LEARN_DAYS = 90

private fun State.logs(id: String) = trackEntries.values.filter { it.trackerId == id && it.deletedAt == null }.sortedBy { it.at }

private fun State.recent(t: Tracker, f: TrackField?, now: Long): RecentLog? =
    logs(t.id).lastOrNull { it.at in now - QuickLog.AGAIN..now }?.let { e -> RecentLog(e.id, e.at, f?.let { shown(it, e) }) }
private fun shown(f: TrackField, e: TrackEntry): Double? = e.value(f.id)?.toDoubleOrNull()?.let { QuickLog.shown(f, it) }

private fun State.quickLog(t: Tracker, env: Environment): QuickLogView {
    val now = env.now().toEpochMilliseconds()
    val f = QuickLog.field(t)
    val choices = preferences.trackerChoices[t.id] ?: TrackerChoices()
    val sheet = QuickLog.sheet(t, f)
    // A dose is never one tap, so it gets no amounts to tap.
    val (from, amounts) = if (f == null || t.starterKind == "medication") "usual" to emptyList() else
        QuickLog.amounts(t, f, logs(t.id).filter { it.at >= now - LEARN_DAYS * DAY }, choices.amounts)
    return QuickLogView(t.id, f?.id, f?.type, f?.let(QuickLog::unit).orEmpty(), amounts, from, sheet, QuickLog.confirm(t), recent(t, f, now),
        choices.favorite, choices.milestones)
}

/** {"ok","trackers"}: a [QuickLogView] for every active tracker in the person's order, without locked Private ones. */
fun DaylightStore.quickLogs(): String = answer {
    val state = projectionState()
    DaylightStore.Saved(more = mapOf("trackers" to codec.encodeToJsonElement(state.trackers.values
        .filter { !it.archived && it.deletedAt == null && (isUnlocked || !it.isPrivate) }.sortedBy { it.order }.map { state.quickLog(it, env) })))
}

/** Saves a [QuickLogRequest] as one entry and one undo step. "logged" is the [QuickAmount] that was really kept. A
 * sensitive tracker is refused with "confirm" until the person agreed; "again" is then the [RecentLog] of the same
 * amount, when there is one. */
fun DaylightStore.quickLog(request: String): String = respond {
    val wanted = codec.decodeFromString<QuickLogRequest>(request)
    val state = State(readRows())
    val t = TrackEditor(state, env, Editor(state, env, isUnlocked)::requireUnlocked).read(wanted.trackerId)
    val f = QuickLog.field(t)
    require(f != null && !QuickLog.sheet(t, f)) { "Open the log sheet to fill in the rest." }
    val value = wanted.value ?: requireNotNull(wanted.amount) { ABOVE }.also { require(it.isFinite()) { ABOVE } }.let { QuickLog.stored(f, it) }
    require(f.type == "yesNo" || (value.toDoubleOrNull() ?: 0.0) > 0) { ABOVE }
    if (QuickLog.confirm(t) && !wanted.confirmed) {
        val again = state.recent(t, f, env.now().toEpochMilliseconds())?.takeIf { log ->
            state.trackEntries.getValue(log.entryId).value(f.id).let { it == value || it?.toDoubleOrNull() == value.toDoubleOrNull() } }
        throw Refused(if (again != null) "You logged the same a few minutes ago. Log it again?" else "Log this to ${t.name.short()}?",
            mapOf("confirm" to JsonPrimitive(true), "again" to codec.encodeToJsonElement(again)))
    }
    edit("logEntry") {
        val id = it.applyCommand(LogEntry(t.id, listOf(TrackValue(f.id, value)), at = wanted.at))
        DaylightStore.Saved(id, mapOf("logged" to codec.encodeToJsonElement(QuickAmount(value, value.toDoubleOrNull()?.let { v -> QuickLog.shown(f, v) } ?: 1.0))))
    }
}
private const val ABOVE = "Enter an amount above 0."

/** Changes the amounts, the star or the milestones of one tracker: see [TrackerChoicesInput]. One undo step. */
fun DaylightStore.saveTrackerChoices(choices: String): String = respond {
    val wanted = codec.decodeFromString<TrackerChoicesInput>(choices)
    edit("trackerChoices") { editor ->
        editor.chooseTracker(wanted.trackerId) { t, old ->
            val amounts = wanted.amounts?.let { list ->
                val f = requireNotNull(QuickLog.field(t)?.takeIf { it.type != "yesNo" }) { "This tracker has no amounts to choose." }
                list.sorted().map { QuickLog.stored(f, it) }.also { stored ->
                    require(stored.size <= 4 && stored.distinct() == stored && stored.all { it.toDouble() > 0 }) { "Choose up to four different amounts above 0." } }
            }
            TrackerChoices(amounts ?: old.amounts, wanted.favorite ?: old.favorite, wanted.milestones ?: old.milestones)
        }
        DaylightStore.Saved(wanted.trackerId)
    }
}

/** Archived trackers can still be looked back on. */
private fun DaylightStore.open(state: State, id: String) = TrackEditor(state, env, Editor(state, env, isUnlocked)::requireUnlocked).read(id, archived = true)

private class DayReader(private val state: State, private val t: Tracker, private val env: Environment) {
    private val today = env.today()
    val logs = state.logs(t.id)
    private val count = logs.groupingBy { it.day }.eachCount()
    private val history = GoalHistory(t, logs, state.excuses.values.toList(), state.preferences.firstWeekday.takeIf { it > 0 } ?: env.systemFirstWeekday()) { state.trackWindow(it, today) }
    /** Every day in one unit, so a change of goal does not change what the numbers mean. Null counts the logs. */
    private val field = t.fields.find { it.id == t.goal?.fieldId } ?: if (t.goal == null) QuickLog.field(t)?.takeIf { it.type != "yesNo" } else null
    val unit = field?.let(QuickLog::unit).orEmpty()

    fun day(date: LocalDate): TrackerDay {
        val status = history.days(date, 1, today).single()
        val goal = (t.revisions.lastOrNull { it.since <= date.toString() }.let { if (it == null) t.goal else it.goal })?.takeIf { it.period == "day" }
        val window = TrackWindow(date, date)
        val value = goal?.let { history.amount(it, window) } ?: 0.0
        val state = when {
            status.excused -> "excused"
            !status.logged -> "none"
            goal == null -> "logged"
            goal.atMost && value > goal.target -> "over"
            status.met == true -> "met"
            // Today can still get there, or still go over.
            date >= today -> "logged"
            else -> "missed"
        }
        val amount = if (field == null) (count[date.toString()] ?: 0).toDouble() else QuickLog.shown(field, history.amount(TrackGoal("day", 0.0, field.id), window))
        return TrackerDay(date.toString(), state, count[date.toString()] ?: 0, amount,
            goal?.takeIf { it.target > 0 }?.let { kotlin.math.round(value * 100 / it.target).toInt() })
    }
}

/** {"ok","month"}: the [TrackerMonth] of a month like "2026-12", one [TrackerDay] for each date in it. */
fun DaylightStore.trackerMonth(trackerId: String, month: String): String = answer {
    val state = projectionState()
    val t = open(state, trackerId)
    val first = LocalDate.parse("$month-01")
    val read = DayReader(state, t, env)
    val days = generateSequence(first) { it.shift(1) }.takeWhile { it.monthNumber == first.monthNumber }.map(read::day).toList()
    val milestones = if (state.preferences.trackerChoices[t.id]?.milestones == true) QuickLog.milestones(read.logs.map { it.day }.distinct().sorted()) else null
    DaylightStore.Saved(more = mapOf("month" to codec.encodeToJsonElement(TrackerMonth(t.id, month, read.unit, days, milestones))))
}

/** {"ok","day","entries"}: one [TrackerDay] and its entries, the earliest first. */
fun DaylightStore.trackerDay(trackerId: String, date: String): String = answer {
    val state = projectionState()
    val read = DayReader(state, open(state, trackerId), env)
    val day = LocalDate.parse(date)
    DaylightStore.Saved(more = mapOf("day" to codec.encodeToJsonElement(read.day(day)), "entries" to codec.encodeToJsonElement(read.logs.filter { it.day == day.toString() })))
}

/** Drops what was chosen for trackers that are gone for good. */
internal fun State.dropLostChoices() {
    if (preferences.trackerChoices.isNotEmpty()) preferences = preferences.copy(trackerChoices = preferences.trackerChoices.filterKeys { it in trackers })
}
