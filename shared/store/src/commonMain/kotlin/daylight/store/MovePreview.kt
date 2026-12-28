package daylight.store

import daylight.core.*
import kotlinx.datetime.*

/** Plans the affected days twice, as they are and as they would be, so the preview and the calendar can't disagree. */
internal fun State.previewMove(request: MoveRequest, env: Environment, unlocked: Boolean): MovePreview {
    val zone = env.zone()
    val task = requireNotNull(tasks[request.taskId]) { "Unknown task" }
    require(unlocked || lists[task.listId]?.isPrivate != true) { "Unlock Private first" }
    require(task.deletedAt == null) { "Task was deleted" }
    val occ = request.occurrenceId?.let { SeriesEngine(env, exceptions).find(task, it) }
    require(occ != null || task.repeatRule == null) { "Choose which date to move." }
    val blocks = occ?.blocks ?: task.blocks
    val old = request.blockId?.let { id -> requireNotNull(blocks.find { it.id == id }) { "Unknown block" } }

    // Dragging one edge must not nudge the other, so only what differs from the block snaps.
    val asked = request.start.resolved(zone)
    val start = if (old != null && asked.moment(zone) == old.start().moment(zone) && (asked.time == null) == (old.time == null)) old.start() else request.start.snapped(zone)
    val length = request.durationMin?.let { if (it == old?.durationMin) it else snappedLength(it) } ?: old?.durationMin ?: 30
    val block = (old ?: WorkBlock(date = start.date)).copy(date = start.date, time = start.time, zone = start.zone, durationMin = length,
        epochMillis = start.epochMillis)
    val moved = if (old == null) blocks + block else blocks.map { if (it.id == old.id) block else it }

    val before = planner(env)
    val after = if (occ == null) planner(env, tasks + (task.id to task.copy(blocks = moved)))
        else planner(env, exceptions = exceptions + (occ.id to occ.copy(blocks = moved)))
    fun span(b: WorkBlock): Pair<LocalDate, LocalDate> {
        val first = b.start().localDate(zone)
        val last = Instant.fromEpochMilliseconds(b.ends(zone) - 1).toLocalDateTime(zone).date
        return first to minOf(last, first.shift(91))
    }
    val spans = listOfNotNull(old?.let(::span), span(block)).distinct()
    fun days(planner: PlanningEngine) = spans.flatMap { (first, last) -> planner.plan(first, last, null, null, unlocked).days }.associateBy { it.date }
    val planned = days(before)
    val then = days(after)
    val from = block.epochMillis
    val overlaps = if (from == null) emptyList() else then.values.flatMap { it.events }.filter { e ->
        val other = e.block?.epochMillis
        other != null && !(e.taskId == task.id && e.occurrenceId == occ?.id && e.block?.id == block.id) &&
            other < block.ends(zone) && from < e.block!!.ends(zone)
    }.distinctBy { Triple(it.taskId, it.occurrenceId, it.block) }.sortedBy { it.start.moment(zone) }.map { e ->
        if (e.locked) Overlap("Busy", null, null, e.start, e.block!!.durationMin, true)
        else Overlap(tasks.getValue(e.taskId).title, e.taskId, e.occurrenceId, e.start, e.block!!.durationMin, false)
    }
    val loads = then.values.sortedBy { it.date }.map { d ->
        DayLoad(d.date, planned.getValue(d.date).minutes, d.minutes, d.capacity.takeIf { d.capacitySet }, d.closed,
            if (d.capacitySet && !d.closed) maxOf(0, d.minutes - d.capacity) else 0)
    }
    val deadline = if (occ != null) occ.deadline else task.deadline
    return MovePreview(block, overlaps, loads, deadline != null && block.endsAfter(deadline, zone))
}
