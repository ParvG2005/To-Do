package daylight.core

import kotlinx.datetime.*
import kotlin.math.roundToInt

/** What a review reads. */
class ReviewLibrary(
    val tasks: Map<String, Task>, val lists: Map<String, TaskList>, val exceptions: Map<String, Occurrence>,
    val trackers: Map<String, Tracker>, val entries: Collection<TrackEntry>, val excuses: Collection<Excuse>,
    val preferences: Preferences, val saved: (String) -> TrackWindow?
)

/** Days [first] to [last], and what had happened in them by [cut] on the clock. [live] runs to this very moment, so
 * everything done so far counts, even where the clock is ahead of the one here. */
internal class Stretch(val first: Int, val last: Int, val cut: Long, val live: Boolean) {
    /** The last day that has begun. */
    val reached = minOf(last, dayOf(cut - 1))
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

    private fun items(windows: List<TrackWindow>) = WorkItems(library.tasks, library.lists, library.exceptions, env, unlocked,
        windows.minOf { it.start }, windows.maxOf { it.end })

    private fun Task.within(listId: String?, tag: String?, priority: String?) = (listId == null || this.listId == listId) &&
        (tag == null || tags.any { it.equals(tag, true) }) && (priority == null || this.priority == priority)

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
        val tasks = terms.filter { it.tracker == null }
        val items = if (tasks.isEmpty()) null else items(tasks.flatMap { listOf(it.window, it.earlier) })
        return terms.map { view(it, items) }
    }

    private fun view(term: Term, items: WorkItems?): GoalView {
        val goal = term.goal
        val rule = term.rule
        val now = soFar(term.window)
        val measured = measure(term, now, items)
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
            result, if (term.window.start > today) null else compare(term, measured, items))
    }

    private fun compare(term: Term, current: Measured, items: WorkItems?): GoalComparison {
        val then = samePart(term.earlier, term.window)
        val before = measure(term, then, items)
        val counts = term.goal.metric != "deadlines"
        val nothing = when (term.goal.metric) {
            "deadlines" -> before.outOf == 0.0
            "tracker" -> library.entries.none { it.trackerId == term.tracker!!.id && it.deletedAt == null && it.day <= term.earlier.end.toString() }
            else -> items!!.all.none { it.counts(term.rule) && it.stood(then) }
        }
        val points = if (nothing || counts || current.percent == null || before.percent == null) null else current.percent - before.percent
        val difference = if (nothing) 0.0 else current.value - before.value
        val change = if (counts) difference else (points ?: 0).toDouble()
        return GoalComparison(term.earlier.start.toString(), term.earlier.end.toString(), then.cut < (then.last + 1) * DAY_SECONDS, nothing,
            before.value, before.percent.takeIf { !counts }, before.outOf.takeIf { !counts }, difference, points,
            if (change == 0.0) null else (change > 0) != term.rule.atMost, before.ids)
    }

    private fun WorkItem.counts(rule: GoalRule) = !locked && !dropped && task.within(rule.listId, rule.tag, rule.priority)
    /** A step counts only once it has a date of its own. */
    private val WorkItem.counted get() = task.parentId == null || repeats || everOn.isNotEmpty()
    private fun WorkItem.finishedIn(s: Stretch) = counted && doneDay in s && s.happened(doneAt!!) && doneDay!! < gone
    /** It was planned or finished in those days. */
    private fun WorkItem.stood(s: Stretch) = finishedIn(s) || everOn.any { it in s.first..s.reached && it < gone }

    private fun measure(term: Term, s: Stretch, items: WorkItems?): Measured {
        val rule = term.rule
        val tracker = term.tracker
        if (tracker != null) {
            val counted = library.entries.filter { e -> e.trackerId == tracker.id && e.deletedAt == null &&
                LocalDate.parse(e.day).index().let { it in s && (s.live || it < dayOf(s.cut) || wallClock(e.at, TimeZone.of(e.zone)) < s.cut) } }
            val value = GoalHistory(tracker, counted, emptyList(), firstWeekday, library.saved)
                .amount(TrackGoal(rule.period, rule.target, term.fieldId), TrackWindow(dayOf(s.first), dayOf(s.last)))
            return Measured(value, term.target, term.target?.let { share(value, it) }, counted.sortedBy { it.at }.map { it.id })
        }
        val within = items!!.all.filter { it.counts(rule) }
        if (term.goal.metric == "deadlines") {
            // What is still ahead can't be on time or late yet, so it is not in the total.
            val due = within.filter { it.dueDay in s && it.dueDay!! < it.gone }
            fun WorkItem.finished() = doneAt != null && s.happened(doneAt)
            val settled = due.filter { it.finished() || it.closes!! <= s.cut - 1 }
            val met = settled.filter { it.finished() && it.onTime == true }
            return Measured(met.size.toDouble(), settled.size.toDouble(), share(met.size, settled.size), met.map { it.id },
                (due - settled.toSet()).filter { it.open }.sortedBy { it.closes }.map { it.id })
        }
        val done = within.filter { it.finishedIn(s) }.sortedBy { it.doneAt }
        fun choice(item: WorkItem) = item.open && item.counted && item.gone > today.index() && if (item.repeats) item.now.days.any { it in s } else
            item.now.days.minOrNull().let { if (it == null) item.task.parentId == null else it <= s.last }
        val open = if (!s.live) emptyList() else within.filter(::choice)
            .sortedWith(compareBy({ it.now.days.minOrNull() ?: Int.MAX_VALUE }, { it.task.order }))
        return Measured(done.size.toDouble(), term.target, term.target?.let { share(done.size, it) }, done.map { it.id }, open.map { it.id })
    }
}
