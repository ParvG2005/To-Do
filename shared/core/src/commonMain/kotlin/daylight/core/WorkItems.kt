package daylight.core

import kotlinx.datetime.*

internal const val DAY_SECONDS = 86_400L

internal fun LocalDate.index() = toEpochDays()
internal fun dayOf(index: Int) = LocalDate.fromEpochDays(index)

/** Local wall-clock seconds, so "Tuesday 3 PM" compares with another Tuesday 3 PM wherever and whenever each was. */
internal fun wallClock(at: Long, zone: TimeZone): Long =
    Instant.fromEpochMilliseconds(at).toLocalDateTime(zone).let { it.date.index() * DAY_SECONDS + it.time.toSecondOfDay() }
internal fun dayOf(wall: Long): Int = wall.floorDiv(DAY_SECONDS).toInt()

/** Where an item stood in the calendar. [ends] are the days on which something it holds is over: only then can it be
 * left over, so work across three days is not left over on the first. */
internal class Dates(val days: Set<Int>, val ends: Set<Int>) {
    companion object { val none = Dates(emptySet(), emptySet()) }
}

/** The part of a timed block that falls on [day], in epoch milliseconds. */
internal class Segment(val day: Int, val start: Long, val end: Long) {
    val minutes get() = ((end - start) / 60_000).toInt()
}

/** One thing that counts: a top-level task, a step with its own date, or one date of a repeating task.
 * Every rule about counting reads from here, so two numbers can't follow different rules. */
internal class WorkItem(
    val id: String, val task: Task, val repeats: Boolean,
    /** Locked Private work: it has minutes and a place in the count of private tasks, and nothing else. */
    val locked: Boolean,
    /** Skipped or canceled: it leaves every total. */
    val dropped: Boolean, val droppedAt: Long?,
    /** Still to be done. */
    val open: Boolean,
    /** When it was finished, if it still is, by the clock where that happened. */
    val doneAt: Long?,
    /** By the clock: the moment its deadline closes, the day it is on, and whether it was done by then. */
    val closes: Long?, val dueDay: Int?, val onTime: Boolean?,
    /** The first day it no longer counts for: it was deleted that day, or its list is archived. */
    val gone: Int,
    /** Each time it was pushed later, by the clock. */
    val postponed: List<Long>,
    val segments: List<Segment>, private val timeline: List<Pair<Long, Dates>>
) {
    /** Its dates as they stood at [moment], in epoch milliseconds. */
    fun at(moment: Long): Dates = timeline.first { moment < it.first }.second
    val now: Dates get() = timeline.last().second
    /** Every day it was ever on. */
    val everOn: Set<Int> = if (timeline.size == 1) now.days else timeline.flatMapTo(mutableSetOf()) { it.second.days }
    val doneDay: Int? get() = doneAt?.let(::dayOf)
}

/** Everything that counts between two days, with its history. Deleted and archived work is included, up to the day it
 * went. [first] and [last] only limit which dates of repeating tasks are worked out. */
internal class WorkItems(
    private val tasks: Map<String, Task>, private val lists: Map<String, TaskList>, private val exceptions: Map<String, Occurrence>,
    private val env: Environment, private val unlocked: Boolean, private val first: LocalDate, private val last: LocalDate
) {
    private val zone = env.zone()
    private val zones = mutableMapOf<String, TimeZone>()
    private val starts = mutableMapOf<Int, Long>()
    private val today = env.today().index()
    private val series = SeriesEngine(env, exceptions)
    private val tree = Tree(tasks)
    private val from = startOf(first.index())
    private val to = startOf(last.index() + 1)
    // A day of room on both sides: the date is written for the zone it was planned in.
    private val near = first.shift(-1).toString()..last.shift(1).toString()

    fun startOf(day: Int): Long = starts.getOrPut(day) { dayOf(day).atStartOfDayIn(zone).toEpochMilliseconds() }
    /** The instant [s] is counted up to. */
    fun moment(s: Stretch): Long = if (s.live) env.now().toEpochMilliseconds() + 1 else {
        val day = dayOf(s.cut)
        val clock = (s.cut - day * DAY_SECONDS).toInt()
        if (clock == 0) startOf(day) else dayOf(day).atTime(LocalTime.fromSecondOfDay(clock)).toInstant(zone).toEpochMilliseconds()
    }
    private fun zone(id: String?) = if (id == null) zone else zones.getOrPut(id) { TimeZone.of(id) }

    val all: List<WorkItem> = buildList {
        val kept = exceptions.values.groupBy { it.taskId }
        for (task in tasks.values) {
            if (task.repeatRule == null && task.versions.isEmpty() && task.earlierRules.isEmpty() && task.id !in kept) {
                if (task.parentId == null || task.dated()) if (!inRepeat(task)) add(single(task))
                continue
            }
            if (inRepeat(task)) continue
            if (task.repeatRule == null && task.versions.isEmpty() && (task.parentId == null || task.dated())) add(single(task))
            for (occ in kept[task.id].orEmpty()) if (matters(occ)) add(changed(task, occ))
            planned(task)
        }
    }.sortedWith(compareBy({ it.task.order }, { it.id }))

    private fun Task.dated() = deadline != null || blocks.isNotEmpty() || blockMoves.isNotEmpty() || deadlineMoves.isNotEmpty()
    private fun inRepeat(task: Task) = task.parentId != null && tree.ancestors(task.id).any { tasks[it]?.repeatRule != null }

    private fun single(task: Task): WorkItem {
        val finished = if (task.done) task.history.lastOrNull()?.takeIf { it.done } else null
        val place = zone(finished?.zone)
        val deadlines = task.deadlineHistory
        // Before it stopped repeating it was a series, whose dates are items of their own.
        val began = maxOf(task.createdAt, task.earlierRules.lastOrNull()?.at ?: 0)
        val timeline = timeline(began, task.blockMoves.map { it.at } + deadlines.map { it.at }) { moment ->
            dates(blocksAt(task.blocks, task.blockMoves, moment), deadlineAt(task.deadline, deadlines, moment), null, place)
        }
        return item(task.id, task, false, null, finished?.at, place, !task.done, task.deadline, task.blocks,
            later(task.blockMoves, deadlines), timeline)
    }

    private fun changed(task: Task, occ: Occurrence): WorkItem {
        val place = zone(occ.completedZone)
        val deadlines = occ.deadlineHistory
        val timeline = timeline(task.createdAt, (occ.blockMoves.map { it.at } + occ.startMoves.map { it.at } + deadlines.map { it.at })) { moment ->
            dates(blocksAt(occ.blocks, occ.blockMoves, moment), deadlineAt(occ.deadline, deadlines, moment),
                deadlineAt(occ.start, occ.startMoves, moment), place)
        }
        return item(occ.id, task, true, occ, occ.completedAt.takeIf { occ.status == "done" }, place, occ.active, occ.deadline, occ.blocks,
            later(occ.blockMoves, occ.startMoves + deadlines), timeline)
    }

    /** The dates a series gives by itself. After a change to the whole series, a day that had begun before it keeps
     * the dates the series had then. */
    private fun MutableList<WorkItem>.planned(task: Task) {
        val changes = (task.blockMoves.map { it.at } + task.earlierRules.map { it.at } +
            task.otherDeadlineMoves.filter { it.scope != null }.map { it.at }).distinct().sorted().filter { it > from }
        if (changes.isEmpty() && task.repeatRule == null && task.versions.isEmpty()) return
        val eras = (changes + Long.MAX_VALUE).map { until -> until to if (until == Long.MAX_VALUE) task else seriesBefore(task, until) }
        val days = eras.mapIndexed { i, (until, _) ->
            (if (i == 0) first.index() else dayOf(wallClock(eras[i - 1].first, zone)))..
                (if (until == Long.MAX_VALUE) last.index() else minOf(last.index(), dayOf(wallClock(until, zone))))
        }
        val found = eras.mapIndexed { i, (_, then) -> if (days[i].isEmpty()) emptyMap() else dates(then, days[i]).associateBy { it.id } }
        for (id in found.flatMapTo(linkedSetOf()) { it.keys }) {
            val occ = found.lastOrNull { id in it }!!.getValue(id)
            val timeline = buildList {
                if (task.createdAt > 0) add(task.createdAt to Dates.none)
                eras.forEachIndexed { i, (until, _) ->
                    if (until > task.createdAt) add(until to (found[i][id]?.let { dates(it.blocks, it.deadline, it.start, zone) } ?: Dates.none))
                }
            }
            val stands = id in found.last()
            add(item(id, task, true, null, null, zone, stands, occ.deadline.takeIf { stands }, if (stands) occ.blocks else emptyList(), emptyList(), timeline))
        }
        // Moving a whole series is one thing that was put off, not one for each of its dates.
        val moves = later(task.blockMoves.filter { task.repeatRule != null }, task.otherDeadlineMoves.filter { it.scope != null })
        if (moves.isNotEmpty()) add(item(task.id, task, true, null, null, zone, false, null, emptyList(), moves, listOf(Long.MAX_VALUE to Dates.none)))
    }

    private fun dates(task: Task, days: IntRange): List<Occurrence> {
        // A block or a deadline can fall days away from the date it belongs to.
        val offsets = mutableListOf(0)
        fun reach(rule: RepeatRule, deadline: Deadline?, blocks: List<WorkBlock>) {
            val origin = LocalDate.parse(rule.startDate)
            deadline?.let { offsets += origin.daysUntil(LocalDate.parse(it.date)) }
            for (b in blocks) origin.daysUntil(LocalDate.parse(b.date)).let { offsets += it; offsets += it + if (b.time == null) b.days else 1 + b.durationMin / 1440 }
        }
        task.repeatRule?.let { reach(it, task.deadline, task.blocks) }
        task.versions.forEach { reach(it.rule, it.deadline, it.blocks) }
        return series.between(task, dayOf(days.first - offsets.max() - 1), dayOf(days.last - offsets.min() + 1)).filter { it.id !in exceptions }
    }

    private fun item(id: String, task: Task, repeats: Boolean, occ: Occurrence?, doneAt: Long?, place: TimeZone, open: Boolean,
                     deadline: Deadline?, blocks: List<WorkBlock>, postponed: List<Long>, timeline: List<Pair<Long, Dates>>): WorkItem {
        val list = lists[task.listId]
        val done = doneAt?.let { wallClock(it, place) }
        val dropped = occ?.visible == false
        val closes = deadline?.let { d -> d.epochMillis?.let { wallClock(it, place) } ?: ((LocalDate.parse(d.date).index() + 1) * DAY_SECONDS) }
        return WorkItem(id, task, repeats, !unlocked && list?.isPrivate == true, dropped,
            if (occ != null && dropped) occ.droppedAt?.let { wallClock(it, zone) } ?: (occ.start.localDate(zone).index() * DAY_SECONDS) else null,
            open, done, closes, deadline?.localDate(place)?.index(),
            if (deadline == null || doneAt == null) null else deadline.epochMillis?.let { doneAt <= it } ?: (done!! < closes!!),
            minOf(task.deletedAt?.let { dayOf(wallClock(it, zone)) } ?: Int.MAX_VALUE, if (list?.archived == true) today else Int.MAX_VALUE),
            postponed, if (dropped) emptyList() else segments(blocks), timeline)
    }

    /** When something was pushed to a later time. Dates moved together by one action are one push; dropping one is none. */
    private fun later(blocks: List<BlockMove>, deadlines: List<DeadlineMove>): List<Long> =
        if (blocks.isEmpty() && deadlines.isEmpty()) emptyList() else
            (blocks.filter { it.isLater }.map { it.at } + deadlines.filter { it.to != null && it.isSlip }.map { it.at })
                .distinct().sorted().map { wallClock(it, zone) }

    /** [changes] split the past into eras; [then] tells the dates just before a moment. */
    private fun timeline(began: Long, changes: List<Long>, then: (Long) -> Dates): List<Pair<Long, Dates>> = buildList {
        if (began > 0) add(began to Dates.none)
        for (at in changes.distinct().sorted()) if (at > began && at > from) add(at to then(at))
        add(Long.MAX_VALUE to then(Long.MAX_VALUE))
    }

    private fun dates(blocks: List<WorkBlock>, deadline: Deadline?, start: Deadline?, zone: TimeZone): Dates {
        if (blocks.isEmpty()) {
            val day = (deadline ?: start ?: return Dates.none).localDate(zone).index()
            return setOf(day).let { Dates(it, it) }
        }
        val days = mutableSetOf<Int>()
        val ends = mutableSetOf<Int>()
        for (block in blocks) {
            val begin = block.start().localDate(zone).index()
            val end = block.epochMillis?.let { dayOf(wallClock(block.ends(zone) - 1, zone)) } ?: (begin + block.days - 1)
            days += begin..end
            ends += end
        }
        deadline?.localDate(zone)?.index()?.let { days += it; ends += it }
        return Dates(days, ends)
    }

    private fun segments(blocks: List<WorkBlock>): List<Segment> = blocks.flatMap { block ->
        val begin = block.epochMillis ?: return@flatMap emptyList()
        val end = block.ends(zone)
        if (begin >= to || end <= from) return@flatMap emptyList()
        buildList {
            var day = maxOf(dayOf(wallClock(begin, zone)), first.index())
            while (day <= last.index() && startOf(day) < end) {
                add(Segment(day, maxOf(begin, startOf(day)), minOf(end, startOf(day + 1))))
                day++
            }
        }
    }

    /** A date of a series with a record of its own, unless everything about it lies outside the days asked for. */
    private fun matters(occ: Occurrence): Boolean {
        if (occ.blockMoves.isNotEmpty() || occ.startMoves.isNotEmpty() || occ.deadlineMoves.isNotEmpty() || occ.otherDeadlineMoves.isNotEmpty()) return true
        return occ.completedAt?.let { it in from - DAY_SECONDS * 1000 until to + DAY_SECONDS * 1000 } == true ||
            occ.droppedAt?.let { it in from until to } == true || occ.start.near() || occ.deadline?.near() == true ||
            occ.blocks.any { it.start().near() || it.days > 1 || it.durationMin > 1440 }
    }

    private fun Deadline.near() = date in near
}

/** The blocks as they stood before [moment]: each one as the first later change found it. */
internal fun blocksAt(blocks: List<WorkBlock>, moves: List<BlockMove>, moment: Long): List<WorkBlock> {
    val later = moves.filter { it.at >= moment }
    if (later.isEmpty()) return blocks
    val changed = later.groupBy { (it.from ?: it.to)!!.id }.mapValues { it.value.first().from }
    return blocks.filter { it.id !in changed } + changed.values.filterNotNull()
}

internal fun deadlineAt(deadline: Deadline?, moves: List<DeadlineMove>, moment: Long): Deadline? =
    moves.firstOrNull { it.at >= moment }.let { if (it == null) deadline else it.from }

private fun shiftOf(from: String, to: String) = LocalDate.parse(from).daysUntil(LocalDate.parse(to))
private fun Deadline.on(date: String) = Deadline(date, time, zone)
private fun String.plusDays(days: Int) = LocalDate.parse(this).shift(days).toString()

/** The series as it was before [moment]. Its blocks and deadline count from its start date, which can have changed since,
 * so each change is taken back by how far it went rather than by the date it names. */
internal fun seriesBefore(task: Task, moment: Long): Task {
    val replaced = task.earlierRules.firstOrNull { it.at >= moment }
    val until = replaced?.at ?: Long.MAX_VALUE
    var then = if (replaced == null) task else
        task.copy(repeatRule = replaced.rule, blocks = replaced.blocks, deadline = replaced.deadline, versions = replaced.versions)
    for (move in task.blockMoves.filter { it.at in moment until until }.asReversed()) {
        val from = move.from
        val to = move.to
        then = then.copy(blocks = when {
            from == null -> then.blocks.filterNot { it.id == to?.id }
            to == null -> then.blocks + from
            else -> then.blocks.map { if (it.id != to.id) it else from.copy(date = it.date.plusDays(shiftOf(to.date, from.date)), epochMillis = null) }
        })
    }
    for (move in task.otherDeadlineMoves.filter { it.scope != null && it.at in moment until until }.asReversed()) {
        fun back(rule: RepeatRule, now: Deadline?): Deadline? {
            val from = move.from ?: return null
            val to = move.to
            if (to != null && now != null) return from.on(now.date.plusDays(shiftOf(to.date, from.date)))
            // It was removed, so its distance is read from the last date on or before it.
            val start = LocalDate.parse(rule.startDate)
            val due = LocalDate.parse(from.date)
            val date = if (due < start) start else
                Recurrence.expand("", rule, start, due, TimeZone.UTC).lastOrNull()?.let { LocalDate.parse(it.original.date) } ?: start
            return from.on(rule.startDate.plusDays(date.daysUntil(due)))
        }
        then = then.copy(deadline = then.repeatRule?.let { back(it, then.deadline) } ?: then.deadline.takeIf { then.repeatRule == null },
            versions = if (move.scope == "all") then.versions.map { it.copy(deadline = back(it.rule, it.deadline)) } else then.versions)
    }
    return then
}
