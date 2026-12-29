package daylight.core

import kotlinx.datetime.*
import kotlin.math.roundToInt

/** What a review reads. */
class ReviewLibrary(
    val tasks: Map<String, Task>, val lists: Map<String, TaskList>, val exceptions: Map<String, Occurrence>,
    val trackers: Map<String, Tracker>, val entries: Collection<TrackEntry>, val excuses: Collection<Excuse>,
    val preferences: Preferences, val saved: (String) -> TrackWindow?,
    /** The first day from which every change was recorded. Null: from the start. */
    val historySince: LocalDate? = null,
    /** Time measured by finished focus sessions. */
    val focus: Collection<FocusTime> = emptyList()
)

/** Days [first] to [last], and what had happened in them by [cut] on the clock. [live] runs to this very moment, so
 * everything done so far counts, even where the clock is ahead of the one here. */
internal class Stretch(val first: Int, val last: Int, val cut: Long, val live: Boolean) {
    /** The last day that has begun. */
    val reached = minOf(last, dayOf(cut - 1))
    /** All of it is over, so a deadline on its last day has passed too. */
    val ended = !live && cut == (last + 1) * DAY_SECONDS
    fun happened(at: Long) = live || at < cut
    operator fun contains(day: Int?) = day != null && day in first..last
}

internal fun share(part: Number, whole: Number): Int? {
    if (whole.toDouble() <= 0) return null
    val percent = (part.toDouble() * 100 / whole.toDouble()).roundToInt()
    // Never say all or none when that is not so.
    return if (percent == 100 && part.toDouble() < whole.toDouble()) 99 else if (percent == 0 && part.toDouble() > 0) 1 else percent
}

/** Goals and My progress, worked out from one reading of the library. */
class Review(private val library: ReviewLibrary, private val env: Environment, private val unlocked: Boolean) {
    private val today = env.today()
    private val clock = wallClock(env.now().toEpochMilliseconds(), env.zone()) + 1
    private val firstWeekday = library.preferences.firstWeekday.takeIf { it > 0 } ?: env.systemFirstWeekday()

    private fun soFar(window: TrackWindow): Stretch {
        val end = (window.end.index() + 1) * DAY_SECONDS
        return Stretch(window.start.index(), window.end.index(), minOf(end, clock), end > clock)
    }

    /** [earlier] up to the same day and time as [current] has reached. */
    private fun samePart(earlier: TrackWindow, current: TrackWindow): Stretch {
        val end = (earlier.end.index() + 1) * DAY_SECONDS
        val now = soFar(current)
        val cut = if (!now.live) end else minOf(end, clock - (current.start.index() - earlier.start.index()) * DAY_SECONDS)
        return Stretch(earlier.start.index(), earlier.end.index(), minOf(cut, clock), false)
    }

    private fun before(period: String, window: TrackWindow): TrackWindow = when (period) {
        "week" -> TrackWindow(window.start.shift(-7), window.end.shift(-7))
        "month" -> TrackWindow(window.start.minus(1, DateTimeUnit.MONTH), window.start.shift(-1))
        else -> TrackWindow(window.start.shift(-window.start.daysUntil(window.end) - 1), window.start.shift(-1))
    }

    private inner class Reading(val start: LocalDate, val end: LocalDate) {
        val items by lazy { WorkItems(library.tasks, library.lists, library.exceptions, env, unlocked, start, end) }
        val loads by lazy { DayLoads(items, library.preferences) }
    }

    /** The library around some periods. Those close together share one reading; ones far apart have their own, not every
     * repeat in between. */
    private inner class Readings(windows: List<TrackWindow>) {
        private val all = mutableListOf<Reading>()
        init { for (w in windows.sortedBy { it.start }) {
            val last = all.lastOrNull()
            if (last == null || w.start > last.end.shift(31)) all += Reading(w.start, w.end)
            else if (w.end > last.end) all[all.lastIndex] = Reading(last.start, w.end)
        } }
        fun of(window: TrackWindow) = all.first { window.start >= it.start && window.end <= it.end }
    }

    /** What is planned for all of [window]: a plan is not cut off at this moment. */
    private fun whole(window: TrackWindow) = Stretch(window.start.index(), window.end.index(), (window.end.index() + 1) * DAY_SECONDS, false)

    // My progress

    private fun window(period: String, date: LocalDate, start: String?, end: String?): TrackWindow {
        require(period in setOf("day", "week", "month", "custom")) { "Choose a day, a week, a month or your own dates." }
        if (period == "custom") {
            require(start != null && end != null) { "Choose a start and an end date." }
            require(LocalDate.parse(start).daysUntil(LocalDate.parse(end)) in 0..365) { "Choose dates up to a year apart, with the end after the start." }
        }
        return TrackGoal(period, 0.0, start = start, end = end).window(date, firstWeekday) { null }
    }

    /** One period, the one it is compared with, and today. [pinned] goals are given for the same day. */
    fun progress(request: ProgressRequest, pinned: List<Goal>): ProgressView {
        val date = request.date?.let(LocalDate::parse) ?: today
        val window = window(request.period, date, request.start, request.end)
        val other = when (request.against) {
            "previous" -> before(request.period, window)
            "lastWeek" -> TrackWindow(window.start.shift(-7), window.end.shift(-7))
            "custom" -> window("custom", date, request.againstStart, request.againstEnd)
            else -> throw IllegalArgumentException("Choose what to compare with.")
        }
        val scope = Scope(request.listId, request.tag, request.priority)
        val since = library.historySince?.index() ?: Int.MIN_VALUE
        val day = today.index()
        val goals = pinned.map { term(it, if (request.period != "custom") date else maxOf(window.start, minOf(window.end, today))) }
        val holdsToday = today in window.start..window.end
        val reach = TrackWindow(if (holdsToday) minOf(window.start, today.shift(-1)) else window.start,
            if (window.end >= today) window.end.shift(DayLoads.ROOM) else window.end)
        val readings = Readings(listOf(reach, other) + goals.windows())
        fun math(window: TrackWindow) = readings.of(window).let { ProgressMath(it.items, it.loads, scope, since, day) }
        val math = math(reach)
        val current = soFar(window).let { math.period(it).withFocus(it, scope) }
        val earlier = samePart(other, window).let { math(other).period(it).withFocus(it, scope) }
        val now = if (!holdsToday) null else ProgressNow(overdue(scope), math.coming(clock), math.period(whole(today.shift(-1).let { TrackWindow(it, it) })).carriedOver)
        val named = listOf(current, earlier).flatMap { it.planned + it.ahead + it.added + it.finished + it.postponed + it.skipped + it.onTime + it.late + it.focused }
        return ProgressView(request.period, current, earlier, changes(current, earlier), current.length == earlier.length, enough(scope), now,
            goals.map { view(it, readings) },
            named.map { it.substringBefore('@') }.distinct().filter { library.tasks[it]?.deletedAt != null }, focusChange(current, earlier))
    }

    /** Adds the time measured on the days of [s]. A session across midnight counts for both days, by the clock where it was. */
    private fun PeriodProgress.withFocus(s: Stretch, scope: Scope): PeriodProgress {
        val measured = LongArray(s.last - s.first + 1)
        // In milliseconds, because a pause falls anywhere in a second and whole seconds would lose some at each one.
        fun wall(at: Long, zone: TimeZone) = wallClock(at, zone) * 1000 + at.mod(1000L)
        val length = DAY_SECONDS * 1000
        val on = linkedSetOf<String>()
        for (time in library.focus) {
            val task = library.tasks[time.taskId] ?: continue
            val list = library.lists[task.listId]
            if (task !in scope || !unlocked && list?.isPrivate == true) continue
            // As for everything else here: nothing counts from the day it was deleted, or once its list is archived.
            val gone = task.deletedAt?.let { dayOf(wallClock(it, env.zone())) } ?: if (list?.archived == true) today.index() else Int.MAX_VALUE
            val zone = TimeZone.of(time.zone)
            for (run in time.runs) {
                val start = wall(run.at, zone)
                val end = if (s.live) wall(run.at + run.ms, zone) else minOf(wall(run.at + run.ms, zone), s.cut * 1000)
                for (day in maxOf(s.first, start.floorDiv(length).toInt())..minOf(s.last, (end - 1).floorDiv(length).toInt(), gone - 1)) {
                    val part = minOf(end, (day + 1) * length) - maxOf(start, day * length)
                    if (part > 0) { measured[day - s.first] += part; on += time.occurrenceId ?: time.taskId }
                }
            }
        }
        // Whole minutes, as in the message after a session.
        return copy(focusMinutes = (measured.sum() / 60_000).toInt(), focused = on.toList(), days = days.mapIndexed { i, day -> day.copy(focusMinutes = (measured[i] / 60_000).toInt()) })
    }

    private fun Task.shown() = deletedAt == null && library.lists[listId]?.let { it.archived || it.isPrivate && !unlocked } != true

    /** The same rows as Overdue on Today: a repeating task has one, for the latest date it missed. */
    private fun overdue(scope: Scope): List<String> {
        val zone = env.zone()
        val series = SeriesEngine(env, library.exceptions)
        val tree = Tree(library.tasks)
        // Dates that were given a deadline of their own.
        val own = library.exceptions.values.filter { it.deadline != null }.mapTo(mutableSetOf()) { it.taskId }
        return library.tasks.values.filter { it.shown() && it in scope }.mapNotNull { task ->
            val deadline = task.deadline
            if (task.repeatRule == null && task.versions.isEmpty()) {
                if (task.done || deadline?.isOverdue(env.now(), zone) != true) null else Triple(task, task.id, deadline)
            } else if (task.deadline == null && task.versions.all { it.deadline == null } && task.id !in own) null else {
                series.missed(task).lastOrNull()?.let { Triple(task, it.id, it.deadline!!) }
            }
        }.filter { (task) -> tree.ancestors(task.id).none { library.tasks[it]?.repeatRule != null } }
            .sortedBy { it.third.moment(zone) }.map { it.second }
    }

    /** Five finished items, and a week since the first thing that was added or finished. */
    private fun enough(scope: Scope): Boolean {
        val within = library.tasks.values.filter { it in scope && (unlocked || library.lists[it.listId]?.isPrivate != true) }.associateBy { it.id }
        val finished = within.values.mapNotNull { task -> task.history.lastOrNull()?.takeIf { task.done && it.done && (task.parentId == null || task.deadline != null || task.blocks.isNotEmpty()) }?.at } +
            library.exceptions.values.mapNotNull { occ -> occ.completedAt?.takeIf { occ.status == "done" && occ.taskId in within } }
        val first = (finished + within.values.map { it.createdAt }.filter { it > 0 }).minOrNull() ?: return false
        return finished.size >= 5 && dayOf(wallClock(first, env.zone())) <= today.index() - 6
    }

    // Goals

    private class Measured(val value: Double, val outOf: Double?, val percent: Int?, val ids: List<String>, val open: List<String> = emptyList())

    /** One goal in one period: the rule that applied then, and its [target] unless there was none to judge by. */
    private class Term(val goal: Goal, val tracker: Tracker?, val rule: GoalRule, val fieldId: String?, val target: Double?,
                       val window: TrackWindow, val earlier: TrackWindow)

    private fun rule(goal: TrackGoal) = GoalRule(goal.target, goal.period, goal.atMost, start = goal.start, end = goal.end)

    private fun term(goal: Goal, day: LocalDate): Term {
        val tracker = goal.trackerId?.let(library.trackers::getValue)
        val none = GoalRule(0.0, "day")
        fun trackGoal(on: LocalDate) = tracker?.revisions?.lastOrNull { it.since <= on.toString() }.let { if (it == null) tracker?.goal else it.goal }
        fun at(on: LocalDate) = if (tracker != null) trackGoal(on)?.let(::rule) else goal.versions.lastOrNull { it.since <= on.toString() }?.rule
        fun window(rule: GoalRule) = TrackGoal(rule.period, rule.target, start = rule.start, end = rule.end,
            rangeId = trackGoal(day)?.takeIf { it.period == rule.period }?.rangeId).window(day, firstWeekday, library.saved)
        // A period is judged by the rule in force when it ends, or now while it runs.
        fun judged(window: TrackWindow) = if (today < window.start) today else minOf(window.end, today)
        val begun = at(day) ?: goal.versions.firstOrNull()?.rule ?: none
        val rule = at(judged(window(begun))) ?: begun
        val window = window(rule)
        val point = judged(window)
        val excused = tracker != null && generateSequence(window.start) { it.shift(1) }.takeWhile { it <= window.end }.all { d ->
            library.excuses.any { (it.trackerId == null || it.trackerId == tracker.id) && d.toString() in it.start..it.end } }
        val paused = goal.pauses.any { it.start <= point.toString() && (it.end == null || it.end >= point.toString()) }
        // Dates someone chose have a target from the start, even when they chose them afterwards.
        val judge = at(point) ?: rule.takeIf { it.period == "custom" }
        return Term(goal, tracker, rule, trackGoal(point)?.fieldId, judge?.takeIf { it.period == rule.period && !excused && !paused }?.target,
            window, before(rule.period, window))
    }

    /** Each goal in the period that holds [day], in the order given. */
    fun goals(goals: List<Goal>, day: LocalDate): List<GoalView> {
        val terms = goals.map { term(it, day) }
        val readings = Readings(terms.windows())
        return terms.map { view(it, readings) }
    }

    /** What the goals about tasks need to read. */
    private fun List<Term>.windows() = filter { it.tracker == null }.flatMap { listOf(it.window, it.earlier) }

    private fun view(term: Term, readings: Readings): GoalView {
        val goal = term.goal
        val rule = term.rule
        val now = soFar(term.window)
        val reading = if (term.tracker == null) readings.of(TrackWindow(term.earlier.start, term.window.end)) else null
        val measured = measure(term, now, reading)
        val counts = goal.metric != "deadlines"
        val onTarget = when {
            term.target == null || !counts && measured.outOf == 0.0 -> null
            rule.atMost -> measured.value <= term.target
            counts -> measured.value >= term.target
            else -> measured.value * 100 >= term.target * measured.outOf!!
        }
        val result = GoalResult(term.window.start.toString(), term.window.end.toString(), now.live, measured.value, term.target, rule.atMost,
            if (counts && (rule.atMost || term.target == null)) null else measured.percent, if (counts) term.target else measured.outOf,
            // Reaching a number settles it. Staying under one, or a share, can still change until the period is over.
            onTarget?.let { it && (!now.live || counts && !rule.atMost) }, onTarget, measured.ids, measured.open)
        val current = if (goal.trackerId != null) term.tracker?.goal?.let(::rule) else goal.versions.last().rule
        return GoalView(goal.id, goal.metric, current?.target, current?.period ?: "day", current?.atMost ?: false, current?.listId, current?.tag,
            current?.priority, current?.start, current?.end, goal.trackerId, term.tracker?.goal?.fieldId, goal.pinned, goal.paused, goal.archived,
            result, if (term.window.start > today) null else compare(term, measured, reading))
    }

    private fun compare(term: Term, current: Measured, reading: Reading?): GoalComparison {
        val then = if (term.goal.metric in setOf("overload", "planned")) whole(term.earlier) else samePart(term.earlier, term.window)
        val before = measure(term, then, reading)
        val counts = term.goal.metric != "deadlines"
        val nothing = when (term.goal.metric) {
            "deadlines" -> before.outOf == 0.0
            "planned" -> before.value == 0.0
            "overload" -> (then.first..then.last).none { reading!!.loads[it] > 0 }
            "tracker" -> library.entries.none { it.trackerId == term.tracker!!.id && it.deletedAt == null && it.day <= term.earlier.end.toString() }
            else -> reading!!.items.all.none { it.counts(term.rule) && it.stood(then) }
        }
        val points = if (nothing || counts || current.percent == null || before.percent == null) null else current.percent - before.percent
        val difference = if (nothing) 0.0 else current.value - before.value
        val change = if (counts) difference else (points ?: 0).toDouble()
        return GoalComparison(term.earlier.start.toString(), term.earlier.end.toString(), then.cut < (then.last + 1) * DAY_SECONDS, nothing,
            before.value, before.percent.takeIf { !counts }, before.outOf.takeIf { !counts }, difference, points,
            if (change == 0.0) null else (change > 0) != term.rule.atMost, before.ids)
    }

    private fun WorkItem.counts(rule: GoalRule) = !locked && !dropped && task in Scope(rule.listId, rule.tag, rule.priority)
    /** It was planned or finished in those days. */
    private fun WorkItem.stood(s: Stretch) = finishedIn(s) || everOn.any { it in s.first..s.reached && it < gone }

    private fun measure(term: Term, s: Stretch, reading: Reading?): Measured {
        val rule = term.rule
        val tracker = term.tracker
        if (tracker != null) {
            val counted = library.entries.filter { e -> e.trackerId == tracker.id && e.deletedAt == null &&
                LocalDate.parse(e.day).index().let { it in s && (s.live || it < dayOf(s.cut) || wallClock(e.at, TimeZone.of(e.zone)) < s.cut) } }
            val value = GoalHistory(tracker, counted, emptyList(), firstWeekday, library.saved)
                .amount(TrackGoal(rule.period, rule.target, term.fieldId), TrackWindow(dayOf(s.first), dayOf(s.last)))
            return Measured(value, term.target, term.target?.let { share(value, it) }, counted.sortedBy { it.at }.map { it.id })
        }
        if (term.goal.metric == "overload") {
            val full = (s.first..s.last).filter { reading!!.loads.over(it) > 0 }.map { dayOf(it).toString() }
            return Measured(full.size.toDouble(), term.target, term.target?.let { share(full.size, it) }, full)
        }
        val within = reading!!.items.all.filter { it.counts(rule) }
        if (term.goal.metric == "planned") {
            var minutes = 0
            val ids = linkedSetOf<String>()
            for (item in within) item.eachSegment { if (it.day in s) { minutes += it.minutes; ids += item.id } }
            return Measured(minutes.toDouble(), term.target, term.target?.let { share(minutes, it) }, ids.toList())
        }
        if (term.goal.metric == "deadlines") return Deadlines(within, s).run {
            Measured(met.size.toDouble(), settled.size.toDouble(), share(met.size, settled.size), met.map { it.id }, ahead.map { it.id })
        }
        val done = within.filter { it.finishedIn(s) }.sortedBy { it.doneAt }
        fun choice(item: WorkItem) = item.open && item.counted && item.gone > today.index() && if (item.repeats) item.now.days.any { it in s } else
            item.now.days.minOrNull().let { if (it == null) item.task.parentId == null else it <= s.last }
        val open = if (!s.live) emptyList() else within.filter(::choice)
            .sortedWith(compareBy({ it.now.days.minOrNull() ?: Int.MAX_VALUE }, { it.task.order }))
        return Measured(done.size.toDouble(), term.target, term.target?.let { share(done.size, it) }, done.map { it.id }, open.map { it.id })
    }
}
