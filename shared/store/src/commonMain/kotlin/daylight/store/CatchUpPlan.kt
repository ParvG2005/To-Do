package daylight.store

import daylight.core.*
import kotlinx.datetime.*
import kotlinx.serialization.Serializable

/** How a catch-up went. [late]: work that now ends after its deadline. [left]: repeating tasks among the moved ones
 * whose older misses are still open. */
@Serializable internal data class CaughtUp(val moved: Int, val late: Int, val left: Int)

/** Works out new dates for work and deadlines that have passed. Only the chosen date of a repeating task changes. */
internal class CatchUpPlan(private val state: State, private val env: Environment, private val request: CatchUp,
                           private val at: Long, private val task: (String) -> Task) {
    private val zone = env.zone()
    private val now = env.now()
    private val series = SeriesEngine(env, state.exceptions)
    private val day = LocalDate.parse(request.date)
    private val laterToday = request.time == null && day == env.today()
    private val hours = state.preferences.workHours
    private val close = hours?.closes(day, zone) ?: day.shift(1).atStartOfDayIn(zone).toEpochMilliseconds()
    private var cursor = request.time?.let { Deadline(request.date, it).resolved(zone).epochMillis!! }
        ?: maxOf(nextQuarter(), hours?.opens(day, zone) ?: 0)
    private var late = 0

    /** Time already taken today, so work moved to later today does not land on top of it. */
    private val busy: List<LongRange> = if (!laterToday) emptyList() else {
        val moving = request.items.map { it.occurrenceId ?: it.taskId }.toSet()
        state.planner(env).plan(day, day, null, null, true).days.single().events
            .filter { !it.done && it.segmentStart != null && (it.occurrenceId ?: it.taskId) !in moving }
            .map { it.segmentStart!! until it.segmentEnd!! }.sortedBy { it.first }
    }

    init { require(day >= env.today()) { "Choose today or a later date." } }

    private fun nextQuarter(): Long {
        val quarter = 15 * 60_000L
        return (now.toEpochMilliseconds() / quarter + 1) * quarter
    }

    fun move(): CaughtUp {
        require(request.items.isNotEmpty()) { "Choose something to move." }
        val moved = request.items.distinct().filter(::move)
        val planner = state.planner(env)
        val left = moved.filter { it.occurrenceId != null }.map { it.taskId }.distinct()
            .count { planner.next(state.tasks.getValue(it)).second > 0 }
        return CaughtUp(moved.size, late, left)
    }

    private fun move(item: CatchUpItem): Boolean {
        val t = task(item.taskId)
        val occ = item.occurrenceId?.let { series.find(t, it) }
        require(occ != null || t.repeatRule == null) { "Choose which date of “${t.title.short()}” to move." }
        if (if (occ == null) t.done else !occ.active) return false
        val blocks = occ?.blocks ?: t.blocks
        val deadline = if (occ == null) t.deadline else occ.deadline
        val last = blocks.maxByOrNull { it.ends(zone) }?.takeIf { it.ends(zone) <= now.toEpochMilliseconds() }
        val overdue = deadline?.isOverdue(now, zone) == true
        if (last == null && !overdue) return false
        val block = last?.let(::place)
        val due = if (deadline != null && overdue) due(deadline, block != null) else deadline
        if (block != null && due != null && block.endsAfter(due, zone)) late++
        val updated = blocks.map { if (block != null && it.id == block.id) block else it }
        if (occ == null) state.tasks[t.id] = t.moveBlocks(updated, at).moveDeadline(due, at)
        else state.exceptions[occ.id] = occ.moved(occ.start.copy(date = block?.date ?: due!!.date)
            .validStart(occ.start.zone?.let(TimeZone::of) ?: zone), due, updated, at).withStatus("postponed", at)
        return true
    }

    private fun due(old: Deadline, hasWork: Boolean): Deadline {
        val time = when {
            laterToday || request.time != null && hasWork -> null
            else -> request.time ?: old.time
        }
        val place = if (request.time == null) old.zone?.let(TimeZone::of) ?: zone else zone
        return Deadline(request.date, time).validStart(place)
    }

    private fun place(block: WorkBlock): WorkBlock {
        if (block.time == null) return block.copy(date = request.date)
        if (!laterToday && request.time == null) {
            val start = block.start().copy(date = request.date).validStart(block.zone?.let(TimeZone::of) ?: zone)
            return block.copy(date = start.date, time = start.time, zone = start.zone, epochMillis = start.epochMillis)
        }
        val length = block.durationMin * 60_000L
        var from = cursor
        for (taken in busy) if (from <= taken.last && taken.first < from + length) from = taken.last + 1
        // What no longer fits before midnight, or the end of working hours, stays on the day without a time.
        if (laterToday && from + length > close) return block.copy(date = request.date, time = null, zone = null, epochMillis = null)
        cursor = from + length
        val local = Instant.fromEpochMilliseconds(from).toLocalDateTime(zone)
        return block.copy(date = local.date.toString(), time = local.time.toString().take(5), zone = zone.id, epochMillis = from)
    }
}
