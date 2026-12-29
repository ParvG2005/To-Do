package daylight.core

import kotlinx.datetime.*

/** One projection for Today, Day, Week, Month, and saved custom ranges. */
class PlanningEngine(
    private val tasks: Map<String, Task>, private val lists: Map<String, TaskList>,
    private val dependencies: Collection<Dependency>, private val exceptions: Map<String, Occurrence>,
    private val env: Environment, private val settings: Preferences
) {
    private val zone = env.zone()
    private val series = SeriesEngine(env, exceptions)
    private val edges = dependencies.groupBy { it.to }
    private val tree = Tree(tasks)
    private val due = mutableMapOf<String, Pair<Occurrence?, Int>>()
    fun next(task: Task) = due.getOrPut(task.id) { series.due(task) }
    private fun active(task: Task) = task.deletedAt == null && lists[task.listId]?.archived != true

    fun blocking(task: Task, occurrence: Occurrence? = null): List<String> =
        edges[task.id].orEmpty().mapNotNull { link ->
            val prereq = tasks[link.from]?.takeIf(::active) ?: return@mapNotNull null
            val rule = prereq.repeatRule
            val blocked = if (rule == null) !prereq.done else {
                val matching = task.repeatRule?.let(rule::sameSchedule) == true && occurrence != null
                if (matching) {
                    val key = prereq.id + "@" + occurrence.id.substringAfter('@')
                    runCatching { series.find(prereq, key) }.getOrNull()?.active == true
                } else {
                    val limit = occurrence?.start?.moment(zone) ?: env.now().toEpochMilliseconds()
                    val date = Instant.fromEpochMilliseconds(limit).toLocalDateTime(zone).date
                    series.between(prereq, series.firstDay(prereq).shift(-1), date)
                        .lastOrNull { it.start.moment(zone) <= limit }?.active == true
                }
            }
            if (blocked) prereq.id else null
        }

    fun project(task: Task): Task {
        if (task.deletedAt != null) return task
        val owner = if (task.repeatRule != null) task else tree.ancestors(task.id).mapNotNull { tasks[it] }.firstOrNull { it.repeatRule != null }
        val (occ, missed) = owner?.let(::next) ?: (null to 0)
        val blocked = blocking(task, occ)
        val blocks = if (owner == task && occ != null) occ.blocks else task.blocks
        val warning = blocks.any { b ->
            val begin = b.start().moment(zone)
            blocked.any { id ->
                val prior = tasks.getValue(id)
                val source = if (prior.repeatRule != null) next(prior).first else null
                val end = (source?.blocks ?: prior.blocks).maxOfOrNull { block ->
                    block.epochMillis?.plus(block.durationMin * 60000L) ?:
                        LocalDate.parse(block.date).shift(block.days).atStartOfDayIn(zone).toEpochMilliseconds()
                }
                (end != null && begin < end) || (source?.deadline ?: prior.deadline)?.let { begin < it.moment(zone) } == true
            }
        }
        val completed = if (owner == null) task.completed else if (occ == null) {
            // A finished series counts as done; a paused one is only resting.
            if (ended(owner) && exceptions.values.any { it.taskId == owner.id && it.status == "done" }) task.total else 0
        } else tree.branch(task.id).count { it.id in occ.completedSteps && tree.childrenOf(it.id).isEmpty() }
        val done = if (owner == null) task.done else completed == task.total
        val deadline = if (task == owner && occ != null) occ.deadline else task.deadline
        return task.copy(blockedBy = if (done) emptyList() else blocked, warning = warning,
            reopenedPrerequisite = done && blocked.isNotEmpty(), nextOccurrenceId = occ?.id, nextStart = occ?.start?.takeIf { owner == task },
            done = done, completed = completed, missed = missed, blocks = blocks,
            deadline = deadline, dueSoon = !done && deadline?.isDueSoon(env.now(), zone) == true,
            endsLate = !done && deadline != null && blocks.any { it.endsAfter(deadline, zone) })
    }

    /** A repeating task with no date left to do. Every date may have been done or skipped; a paused one is only resting. */
    fun ended(task: Task) = next(task).first == null && task.repeatRule?.pausedOn(env.today()) != true

    /** What is on now, what comes next today or tomorrow, and the work that was missed. Locked Private work keeps its
     * place in time without a title and is never listed as missed. */
    fun focus(unlocked: Boolean): TodayFocus {
        val now = env.now().toEpochMilliseconds()
        val (current, next) = nowAndNext(unlocked)
        return TodayFocus(current, next, if (unlocked) missedWork(now) else
            missedWork(now).filter { lists[tasks.getValue(it.taskId).listId]?.isPrivate != true })
    }

    fun nowAndNext(unlocked: Boolean): Pair<PlanEvent?, PlanEvent?> {
        val now = env.now().toEpochMilliseconds()
        val today = env.today()
        val events = plan(today, today.shift(1), null, null, unlocked).days.flatMap { it.events }.filter { !it.done && it.start.time != null }
        val current = events.filter { e -> e.block?.let { it.epochMillis!! <= now && now < it.ends(zone) } == true }
            .maxByOrNull { it.start.moment(zone) }
        return current to events.filter { it.start.moment(zone) > now }.minByOrNull { it.start.moment(zone) }
    }

    /** Work with every block in the past, unless its deadline has passed too: that one is Overdue already. A repeating
     * task counts only by its latest date, so a newer session replaces an older miss. */
    private fun missedWork(now: Long): List<PlanEvent> {
        val today = env.today()
        fun event(task: Task, occ: Occurrence?): PlanEvent? {
            val blocks = occ?.blocks ?: task.blocks
            val deadline = if (occ == null) task.deadline else occ.deadline
            val last = blocks.maxByOrNull { it.ends(zone) }?.takeIf { it.ends(zone) <= now } ?: return null
            if (deadline?.isOverdue(env.now(), zone) == true) return null
            return PlanEvent(task.id, occ?.id, "block", last, last.start(), if (last.time == null) 0 else last.durationMin,
                false, false, blocking(task, occ), 0, occ?.status ?: "open")
        }
        return tasks.values.filter { active(it) && (it.blocks.isNotEmpty() || it.versions.isNotEmpty()) }.mapNotNull { task ->
            val rule = task.repeatRule
            if (rule == null) return@mapNotNull if (task.done || task.blocks.isEmpty()) null else event(task, null)
            if (rule.pausedOn(today)) return@mapNotNull null
            series.between(task, today.shift(-31), today).filter { it.visible && it.blocks.isNotEmpty() }
                .filter { o -> o.blocks.minOf { it.start().moment(zone) } <= now }
                .maxByOrNull { o -> o.blocks.minOf { it.start().moment(zone) } }
                ?.takeIf { it.active }?.let { event(task, it) }
        }.sortedBy { it.start.moment(zone) }
    }

    fun plan(start: LocalDate, end: LocalDate, listId: String?, tag: String?, unlocked: Boolean): Plan {
        require(start.daysUntil(end) in 0..91)
        val dates = (0..start.daysUntil(end)).map { start.shift(it) }
        val slots = dates.associateWith { mutableListOf<PlanEvent>() }
        val hidden = dates.associateWith { mutableSetOf<String>() }
        val completed = dates.associateWith { mutableSetOf<String>() }
        val commitments = mutableSetOf<String>()
        val unscheduled = mutableListOf<String>()
        val privateUnscheduled = mutableSetOf<String>()
        val included = mutableSetOf<String>()
        val overdue = mutableListOf<PlanEvent>()
        val today = env.today()
        val firstMs = start.atStartOfDayIn(zone).toEpochMilliseconds()
        val lastMs = end.shift(1).atStartOfDayIn(zone).toEpochMilliseconds()

        for (task in tasks.values) {
            if (!active(task)) continue
            val locked = !unlocked && lists[task.listId]?.isPrivate == true
            // A guessed tag or a previously selected private list must not reveal membership.
            if (locked && (listId != null || tag != null)) continue
            if (listId != null && task.listId != listId || tag != null && tag !in task.tags) continue
            if (tree.ancestors(task.id).any { tasks[it]?.repeatRule != null }) continue
            var hasBlock = false
            var inRange = false
            val recurring = task.repeatRule != null || task.versions.isNotEmpty()
            fun completion(key: String, at: Long) {
                if (!locked) completed[Instant.fromEpochMilliseconds(at).toLocalDateTime(zone).date]?.add(key)
            }
            fun add(occ: Occurrence?, missed: Int = 0, onlyOverdue: Boolean = false) {
                if (occ != null && !occ.visible) return
                val id = occ?.id ?: task.id
                val blocks = occ?.blocks ?: task.blocks
                val deadline = if (occ == null) task.deadline else occ.deadline
                val done = if (occ == null) task.done else occ.status == "done"
                val status = occ?.status ?: if (done) "done" else "open"
                val blockers by lazy { if (done || locked) emptyList() else blocking(task, occ) }
                fun enter(date: LocalDate, event: PlanEvent, key: String?) {
                    if (date !in slots) return
                    if (locked) {
                        // Locked Private work still counts toward load, capacity and density, without its identity.
                        if (done) return
                        hidden.getValue(date).add(task.id)
                        slots.getValue(date).add(event.copy(taskId = "private", occurrenceId = null, blockedBy = emptyList(),
                            block = event.block?.copy(id = ""), locked = true))
                        if (key != null) commitments.add(id + "/" + key)
                        return
                    }
                    slots.getValue(date).add(event)
                    included.add(task.id)
                    if (key != null) commitments.add(id + "/" + key)
                }
                if (deadline != null) {
                    val day = deadline.localDate(zone)
                    val event = PlanEvent(task.id, occ?.id, "deadline", null, deadline, 0, false, done, blockers, missed, status,
                        dueSoon = !done && !locked && deadline.isDueSoon(env.now(), zone))
                    if (!done && !locked && today in slots && deadline.isOverdue(env.now(), zone) && (!recurring || onlyOverdue)) {
                        overdue.add(event)
                    }
                    if (!done && locked && today in slots && deadline.isOverdue(env.now(), zone)) hidden.getValue(today).add(task.id)
                    if (!onlyOverdue) {
                        if (day in slots && !done) inRange = true
                        enter(day, event, if (deadline.time != null) "deadline" else null)
                    }
                }
                if (onlyOverdue) return
                if (occ != null) occ.completedAt?.let { completion(id, it) }
                for (block in blocks) {
                    val anchor = block.start()
                    val from = anchor.moment(zone)
                    val to = if (block.time == null) LocalDate.parse(block.date).shift(block.days).atStartOfDayIn(zone).toEpochMilliseconds()
                        else from + block.durationMin * 60000L
                    if (from >= lastMs || to <= firstMs) continue
                    hasBlock = true
                    // Days are half-open [midnight, next midnight): a block ending exactly at midnight stays on
                    // its own day, and a block crossing midnight contributes one segment to each day it touches.
                    var d = maxOf(anchor.localDate(zone), start)
                    while (d <= end && d.atStartOfDayIn(zone).toEpochMilliseconds() < to) {
                        val left = maxOf(from, d.atStartOfDayIn(zone).toEpochMilliseconds())
                        val right = minOf(to, d.shift(1).atStartOfDayIn(zone).toEpochMilliseconds())
                        val timed = block.time != null
                        val minutes = if (!timed) 0 else ((right - left) / 60000).toInt()
                        enter(d, PlanEvent(task.id, occ?.id, "block", block, anchor, minutes, false, done, blockers, 0, status,
                            segmentStart = if (timed) left else null, segmentEnd = if (timed) right else null,
                            endsLate = !done && !locked && deadline != null && block.endsAfter(deadline, zone)), block.id)
                        d = d.shift(1)
                    }
                }
                if (occ != null && blocks.isEmpty() && deadline == null) {
                    enter(occ.start.localDate(zone), PlanEvent(task.id, id, "occurrence", null, occ.start, 0,
                        false, done, blockers, 0, status), "occurrence")
                }
            }

            if (recurring) {
                // Include starts outside the requested range when an offset or multi-day block reaches into it.
                val offsets = mutableListOf(0)
                fun offsetsFor(rule: RepeatRule, deadline: Deadline?, blocks: List<WorkBlock>) {
                    val origin = LocalDate.parse(rule.startDate)
                    deadline?.let { offsets.add(origin.daysUntil(LocalDate.parse(it.date))) }
                    blocks.forEach {
                        val offset = origin.daysUntil(LocalDate.parse(it.date))
                        offsets.add(offset)
                        offsets.add(offset + if (it.time == null) it.days else 1 + it.durationMin / 1440)
                    }
                }
                task.repeatRule?.let { offsetsFor(it, task.deadline, task.blocks) }
                task.versions.forEach { offsetsFor(it.rule, it.deadline, it.blocks) }
                val candidates = series.between(task, start.shift(-offsets.max() - 1), end.shift(-offsets.min() + 1))
                (candidates + exceptions.values.filter { it.taskId == task.id }).distinctBy { it.id }.forEach { add(it) }
                if (today in slots) {
                    // The Overdue row for a series stands for its most recent miss, so its date and sort order
                    // reflect the latest missed occurrence; the count still covers every miss. Task projections
                    // (and their nextOccurrenceId) keep the oldest miss from SeriesEngine.due.
                    val (occ, missed) = next(task)
                    if (missed > 0 && occ != null) add(series.missed(task).lastOrNull() ?: occ, missed, true)
                }
            } else {
                add(null)
                task.history.lastOrNull()?.takeIf { it.done }?.let { completion(task.id, it.at) }
            }
            if (!hasBlock && !task.done && (inRange || task.deadline == null && !recurring)) {
                if (locked) privateUnscheduled.add(task.id) else unscheduled.add(task.id)
            }
        }
        val days = dates.map { date ->
            val events = slots.getValue(date).sortedBy { it.start.moment(zone) }.map { e ->
                val b = e.block
                if (b?.epochMillis == null) e else e.copy(overlap = slots.getValue(date).any { other ->
                    val o = other.block
                    other !== e && o?.epochMillis != null &&
                        o.epochMillis < b.epochMillis + b.durationMin * 60000L &&
                        b.epochMillis < o.epochMillis + o.durationMin * 60000L
                })
            }
            DayPlan(date.toString(), events.sumOf { it.minutes }, settings.capacity[date.weekday() - 1],
                events.filter { it.occurrenceId != null }.sumOf { it.minutes },
                events.count { it.kind != "deadline" || it.start.time != null }, completed.getValue(date).size,
                events.count { it.kind == "deadline" }, hidden.getValue(date).size, events,
                due = events.count { it.kind == "deadline" || it.kind == "occurrence" && it.start.time == null },
                closed = settings.capacities[date.weekday() - 1] == 0, capacitySet = settings.capacities[date.weekday() - 1] != null)
        }
        return Plan(days, days.sumOf { it.minutes }, days.sumOf { if (it.capacitySet) it.capacity else 0 }, days.sumOf { it.recurringMinutes },
            commitments.size, days.sumOf { it.completed }, days.sumOf { it.deadlines }, included.size, unscheduled,
            overdue.sortedBy { it.start.moment(zone) }, hidden.values.flatMapTo(privateUnscheduled) { it }.size,
            due = days.sumOf { it.due })
    }
}
