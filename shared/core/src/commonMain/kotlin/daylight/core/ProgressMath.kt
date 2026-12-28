package daylight.core

import kotlinx.datetime.LocalDate

/** What narrows a review. */
internal class Scope(val listId: String?, val tag: String?, val priority: String?) {
    val all get() = listId == null && tag == null && priority == null
    operator fun contains(task: Task) = (listId == null || task.listId == listId) &&
        (tag == null || task.tags.any { it.equals(tag, true) }) && (priority == null || task.priority == priority)
}

/** Planned minutes and capacity by day, of all work whatever the filters: a day is as full as it is. */
internal class DayLoads(items: WorkItems, private val preferences: Preferences) {
    private val total = mutableMapOf<Int, Int>()
    init { for (item in items.all) item.eachSegment { total[it.day] = (total[it.day] ?: 0) + it.minutes } }

    operator fun get(day: Int) = total[day] ?: 0
    fun capacity(day: Int): Int? {
        val date = dayOf(day).toString()
        return (preferences.capacityChanges.firstOrNull { it.since > date }?.from ?: preferences.capacities)[dayOf(day).weekday() - 1]
    }
    /** How far a day goes past its capacity; nothing on a closed day or without one, as when a block is moved. */
    fun over(day: Int): Int = capacity(day).let { if (it == null || it == 0) 0 else maxOf(0, this[day] - it) }
    /** The next day the extra work of [day] fits on. */
    fun room(day: Int): RoomDay? = (day + 1..day + ROOM).firstNotNullOfOrNull { d ->
        ((capacity(d) ?: 0) - this[d]).takeIf { it > 0 && it >= over(day) }?.let { RoomDay(dayOf(d).toString(), it) }
    }

    companion object { const val ROOM = 14 }
}

/** The parts of its blocks that count. Finished work that is locked is left out, as in the plan. */
internal inline fun WorkItem.eachSegment(use: (Segment) -> Unit) {
    if (!locked || open) for (part in segments) if (part.day < gone) use(part)
}

/** A step counts only once it has a date of its own. */
internal val WorkItem.counted get() = task.parentId == null || repeats || everOn.isNotEmpty()
internal fun WorkItem.finishedIn(s: Stretch) = counted && doneDay in s && s.happened(doneAt!!) && doneDay!! < gone

/** The deadlines on the days of [s] that were met or have passed by its end, the ones met in time, and the ones ahead. */
internal class Deadlines(items: List<WorkItem>, s: Stretch) {
    private val due = items.filter { it.dueDay in s && it.dueDay!! < it.gone }
    private fun WorkItem.finished(s: Stretch) = doneAt != null && s.happened(doneAt)
    // What is still ahead can't be on time or late yet, so it is not in the total.
    val settled = due.filter { it.finished(s) || it.closes!! < s.cut || s.ended }
    val met = settled.filter { it.finished(s) && it.onTime == true }
    val ahead = (due - settled.toSet()).filter { it.open }.sortedBy { it.closes }
}

private class Lists {
    val planned = linkedSetOf<String>(); val done = linkedSetOf<String>(); val added = linkedSetOf<String>(); val finished = linkedSetOf<String>()
    val postponed = linkedSetOf<String>(); val carried = linkedSetOf<String>(); val missed = linkedSetOf<String>(); val skipped = linkedSetOf<String>()
    val hidden = mutableSetOf<String>()
    var minutes = 0
    var privateMinutes = 0
}

private class Share { val planned = linkedSetOf<String>(); val done = linkedSetOf<String>(); var minutes = 0 }

/** The definitions of My progress, for the days of [s]. [since] is the first day whose changes were all recorded. */
internal class ProgressMath(private val items: WorkItems, private val loads: DayLoads, private val scope: Scope, private val since: Int, private val today: Int) {

    fun period(s: Stretch): PeriodProgress {
        val moment = items.moment(s)
        val days = Array(s.last - s.first + 1) { Lists() }
        val ahead = linkedSetOf<String>(); val remaining = linkedSetOf<String>(); val often = linkedSetOf<String>()
        val hidden = mutableSetOf<String>()
        val lists = mutableMapOf<String?, Share>(); val priorities = mutableMapOf<String?, Share>()
        val visible = mutableListOf<WorkItem>()

        for (item in items.all) {
            if (item.locked) {
                // A filter that names a list or tag must not tell what is in Private.
                if (!scope.all || !item.open) continue
                item.eachSegment { if (it.day in s) days[it.day - s.first].privateMinutes += it.minutes }
                for (d in item.now.days) if (d in s && d < item.gone) { days[d - s.first].hidden += item.task.id; hidden += item.task.id }
                continue
            }
            if (!item.counted || item.task !in scope) continue
            visible += item
            if (item.dropped) {
                val at = item.droppedAt!!
                if (dayOf(at) in s && s.happened(at) && dayOf(at) < item.gone) days[dayOf(at) - s.first].skipped += item.id
                continue
            }
            val pushes = item.postponed.filter { dayOf(it) in s && s.happened(it) && dayOf(it) < item.gone }
            for (at in pushes) days[dayOf(at) - s.first].postponed += item.id
            if (pushes.size > 1) often += item.id
            if (item.finishedIn(s)) days[item.doneDay!! - s.first].finished += item.id
            val shares = listOf(lists.getOrPut(item.task.listId) { Share() }, priorities.getOrPut(item.task.priority) { Share() })
            item.eachSegment { part -> if (part.day in s) { days[part.day - s.first].minutes += part.minutes; for (share in shares) share.minutes += part.minutes } }

            val finished = item.doneAt != null && s.happened(item.doneAt)
            var here = false
            for (d in item.everOn) {
                if (d !in s || d >= item.gone) continue
                val day = days[d - s.first]
                val stands = d in item.at(moment - 1).days
                if (stands && !finished) remaining += item.id
                if (d > s.reached) {
                    if (stands) { ahead += item.id; day.planned += item.id; if (finished) day.done += item.id; here = true }
                    continue
                }
                val ended = (d + 1) * DAY_SECONDS <= s.cut
                val end = if (ended) item.at(items.startOf(d + 1) - 1) else item.at(moment - 1)
                val inTime = finished && (!ended || item.doneAt!! < (d + 1) * DAY_SECONDS)
                if (d in item.at(items.startOf(d)).days) {
                    day.planned += item.id
                    if (inTime) day.done += item.id
                    // Work across several days is only left over on the last.
                    else if (ended && d in end.ends) (if (item.repeats) day.missed else day.carried) += item.id
                    here = true
                } else if (d in end.days) { day.added += item.id; here = true }
            }
            if (here) for (share in shares) { share.planned += item.id; if (finished) share.done += item.id }
        }

        fun of(part: (Lists) -> Set<String>) = days.flatMapTo(linkedSetOf()) { part(it) }.toList()
        val begun = days.take(maxOf(0, s.reached - s.first + 1))
        val planned = begun.flatMapTo(linkedSetOf()) { it.planned }.toList()
        val finished = items.all.filter { !it.locked && it.doneAt != null && s.happened(it.doneAt) }.mapTo(mutableSetOf()) { it.id }
        val done = planned.filter { it in finished }
        val deadlines = Deadlines(visible.filter { !it.dropped }, s)
        val met = deadlines.met.mapTo(mutableSetOf()) { it.id }
        val end = of { it.finished }
        val open = visible.filter { it.closes == null }.mapTo(mutableSetOf()) { it.id }
        val conflicts = conflicts(s)
        val range = s.first..s.last
        return PeriodProgress(dayOf(s.first).toString(), dayOf(s.last).toString(), s.cut < (s.last + 1) * DAY_SECONDS, begun.size,
            begun.indices.any { s.first + it < since }, planned, done, share(done.size, planned.size), ahead.toList(), of { it.added }, end,
            remaining.toList(), met.toList(), deadlines.settled.map { it.id }.filter { it !in met }, share(met.size, deadlines.settled.size),
            end.filter { it in open }, of { it.postponed }, often.toList(), of { it.carried }, of { it.missed }, of { it.skipped },
            begun.sumOf { it.minutes }, days.drop(begun.size).sumOf { it.minutes }, days.sumOf { it.privateMinutes }, hidden.size,
            range.filter { loads.over(it) > 0 }.map { dayOf(it).toString() },
            range.filter { loads[it] > 0 }.sortedByDescending { loads[it] }.take(3).map { dayOf(it).toString() },
            conflicts.first, conflicts.second, lists.shares(), priorities.shares(), days.mapIndexed { i, day -> day.result(s.first + i) })
    }

    private fun Lists.result(day: Int): DayProgress {
        val capacity = loads.capacity(day)
        val over = loads.over(day)
        return DayProgress(dayOf(day).toString(), day < since, planned.toList(), done.toList(), share(done.size, planned.size), added.toList(),
            finished.toList(), postponed.toList(), carried.toList(), missed.toList(), skipped.toList(), minutes, privateMinutes, hidden.size, loads[day],
            capacity, capacity == 0, over, if (over > 0 && day >= today) loads.room(day) else null)
    }

    private fun Map<String?, Share>.shares() = entries.filter { it.value.minutes > 0 || it.value.planned.isNotEmpty() }
        .sortedByDescending { it.value.minutes }.map { (key, s) -> ProgressShare(key, s.minutes, s.planned.toList(), s.done.toList()) }

    /** Timed work of different tasks at the same time, where at least one side matches the filters. Locked work is left out. */
    private fun conflicts(s: Stretch): Pair<List<Conflict>, List<Conflict>> {
        val days = mutableMapOf<Int, MutableList<Pair<Segment, WorkItem>>>()
        for (item in items.all) if (!item.locked) item.eachSegment { if (it.day in s) days.getOrPut(it.day) { mutableListOf() } += it to item }
        val pairs = linkedMapOf<Pair<String, String>, MutableSet<String>>()
        val tasks = linkedMapOf<Pair<String, String>, MutableSet<String>>()
        for (day in days.keys.sorted()) {
            val parts = days.getValue(day).sortedWith(compareBy({ it.first.start }, { it.second.id }))
            for ((i, a) in parts.withIndex()) for (j in i + 1..parts.lastIndex) {
                val b = parts[j]
                if (b.first.start >= a.first.end) break
                if (a.second.task.id == b.second.task.id || a.second.task !in scope && b.second.task !in scope) continue
                val date = dayOf(day).toString()
                val ids = a.second.id to b.second.id
                pairs.getOrPut(if (ids.second to ids.first in pairs) ids.second to ids.first else ids) { linkedSetOf() } += date
                tasks.getOrPut(listOf(a.second.task.id, b.second.task.id).sorted().let { it[0] to it[1] }) { linkedSetOf() } += date
            }
        }
        fun Map<Pair<String, String>, Set<String>>.list() = map { (ids, dates) -> Conflict(ids.first, ids.second, dates.toList()) }
        return pairs.list() to tasks.filterValues { it.size > 1 }.list()
    }

    /** Deadlines in the next seven days that are still to be met. */
    fun coming(clock: Long): List<String> = items.all.filter { !it.locked && it.open && !it.dropped && it.counted && it.task in scope &&
        it.gone > today && it.dueDay != null && it.dueDay in today..today + 7 && it.closes!! >= clock }.sortedBy { it.closes }.map { it.id }
}

/** More focus time is neither better nor worse. */
internal fun focusChange(now: PeriodProgress, before: PeriodProgress): ProgressChange {
    val nothing = before.focusMinutes == 0 || now.length == 0
    return ProgressChange("focus", now.focusMinutes, before.focusMinutes, if (nothing) 0 else now.focusMinutes - before.focusMinutes, null, nothing,
        now.focusMinutes.toDouble() / maxOf(1, now.length), before.focusMinutes.toDouble() / maxOf(1, before.length), null)
}

private val falling = setOf("postponed", "carriedOver", "missed", "overloaded")

internal fun changes(now: PeriodProgress, before: PeriodProgress): List<ProgressChange> {
    // Days that have not begun can't be more or less than others.
    val empty = now.length == 0 || with(before) { planned.isEmpty() && finished.isEmpty() && added.isEmpty() && postponed.isEmpty() && minutes == 0 }
    fun change(what: String, a: Int, b: Int, percent: Boolean, nothing: Boolean): ProgressChange {
        val difference = if (nothing) 0 else a - b
        return ProgressChange(what, a, b, difference, difference.takeIf { percent && !nothing }, nothing, if (percent) 0.0 else a.toDouble() / maxOf(1, now.length),
            if (percent) 0.0 else b.toDouble() / maxOf(1, before.length),
            // More planned is neither better nor worse.
            if (difference == 0 || what == "planned" || what == "minutes") null else (difference > 0) != (what in falling))
    }
    fun count(what: String, size: (PeriodProgress) -> Int) = change(what, size(now), size(before), false, empty)
    fun percent(what: String, value: (PeriodProgress) -> Int?) =
        change(what, value(now) ?: 0, value(before) ?: 0, true, now.length == 0 || value(now) == null || value(before) == null)
    fun PeriodProgress.full() = days.take(length).count { it.over > 0 }
    return listOf(count("planned") { it.planned.size }, count("finished") { it.finished.size }, percent("done") { it.percent }, percent("onTime") { it.onTimePercent },
        count("postponed") { it.postponed.size }, count("carriedOver") { it.carriedOver.size }, count("missed") { it.missed.size },
        count("minutes") { it.minutes }, count("overloaded") { it.full() })
}
