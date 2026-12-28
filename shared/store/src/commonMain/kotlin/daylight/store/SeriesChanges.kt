package daylight.store

import daylight.core.*
import kotlinx.datetime.*

/** Completing was refused because of these open tasks. The apps ask "Complete anyway?" and name them. */
internal class WaitingTasks(val ids: List<String>) : IllegalArgumentException("Complete anyway?")

/** A title short enough to fit in an error message. */
internal fun String.short() = if (length <= 40) this else take(39).trimEnd() + "…"

internal class SeriesChanges(private val state: State, private val env: Environment) {
    private val tasks = state.tasks
    private val now = env.now().toEpochMilliseconds()
    private val series get() = SeriesEngine(env, state.exceptions)
    private val tree get() = Tree(tasks)

    private fun owner(t: Task): Task? = if (t.repeatRule != null) t else tree.ancestors(t.id)
        .mapNotNull { tasks[it] }.firstOrNull { it.repeatRule != null }

    private fun occurrence(command: CompleteTasks, parent: Task?): Occurrence? = if (parent == null) null else
        command.occurrenceId?.let { series.find(parent, it) } ?: series.due(parent).first

    /** The open tasks outside [command] that what it completes still waits on: what "Complete anyway?" names. */
    fun waitingOn(command: CompleteTasks): List<String> {
        if (!command.done) return emptyList()
        val branches = tree
        val items = command.ids.flatMap { branches.branch(it) }.associateBy { it.id }
        val planner = state.planner(env)
        return items.values.filter { !it.done }
            .flatMap { planner.blocking(it, occurrence(command, owner(it))) }.filter { it !in items }.distinct()
    }

    private fun resting(t: Task) = "“${t.title.short()}” " +
        if (t.repeatRule?.pausedOn(env.today()) == true) "is paused. Resume it first." else "has no open date left. Change when it repeats."

    fun complete(command: CompleteTasks, selected: List<Task>) {
        val branches = tree
        val items = selected.flatMap { branches.branch(it.id) }.associateBy { it.id }
        val pending = items.keys.toMutableSet()
        val affected = mutableMapOf<String, MutableList<String>>()
        var resting = 0
        while (pending.isNotEmpty()) {
            val id = pending.firstOrNull { id -> state.edges.values.none { it.to == id && it.from in pending } }
            requireNotNull(id) { "Dependency cycle" }
            val current = tasks.getValue(id)
            val parent = owner(current)
            val occurrence = occurrence(command, parent)
            val blocked = command.done && !current.done && state.planner(env).blocking(current, occurrence).any { it !in items }
            if (blocked && !command.overrideBlocked) throw WaitingTasks(waitingOn(command))
            if (parent != null && occurrence == null) {
                // One paused or finished repeat must not stop the rest of a bulk change.
                if (++resting == items.size) throw IllegalArgumentException(resting(parent))
            } else if (parent == null) {
                tasks[id] = current.mark(command.done, now, blocked, env.zone().id)
            } else {
                affected.getOrPut(occurrence!!.id) { mutableListOf() }.add(id)
            }
            pending.remove(id)
        }
        for ((key, ids) in affected) {
            val root = tasks.getValue(key.substringBefore('@'))
            val occ = series.find(root, key)
            val doneIds = if (command.done) (occ.completedSteps + ids).distinct() else occ.completedSteps - ids.toSet()
            val leaves = branches.branch(root.id).filter { branches.childrenOf(it.id).isEmpty() }
            val complete = leaves.all { it.id in doneIds }
            val status = if (complete) "done" else if (occ.original.date != occ.start.date) "postponed" else "open"
            state.exceptions[key] = occ.copy(completedSteps = doneIds, completedAt = if (complete) now else null,
                completedZone = if (complete) env.zone().id else null, overrideBlocked = command.overrideBlocked).withStatus(status, now)
            if (complete != (occ.status == "done")) tasks[root.id] = root.copy(
                history = root.history + Completion(now, complete, command.overrideBlocked, env.zone().id))
        }
    }

    fun edit(t: Task, c: EditOccurrence) {
        val occ = series.find(t, c.occurrenceId)
        if (c.status == "done" || c.status == "open" && occ.status == "done") {
            complete(CompleteTasks(listOf(t.id), c.status == "done", c.overrideBlocked, occ.id), listOf(t))
            return
        }
        val zone = t.repeatRule?.zone?.let { TimeZone.of(it) } ?: env.zone()
        val start = if (c.status == "postponed") requireNotNull(c.start).validStart(zone) else occ.start
        val shift = LocalDate.parse(occ.start.date).daysUntil(LocalDate.parse(start.date))
        // Separate work time moves on its own; a date with only a deadline moves that deadline.
        val due = c.deadline?.resolved(zone) ?: if (occ.blocks.isNotEmpty()) occ.deadline else occ.deadline?.let {
            it.copy(date = LocalDate.parse(it.date).shift(shift).toString()).validStart(zone)
        }
        state.exceptions[occ.id] = occ.moved(start, due, occ.blocks.map { it.shifted(shift, zone) }, now).withStatus(c.status, now)
    }

    /** Completes [roots] and ends every series inside them, so nothing in a finished project comes back. */
    fun finish(roots: List<Task>, overrideBlocked: Boolean) {
        val repeating = roots.flatMap { root -> tree.branch(root.id).filter { it.repeatRule != null && it.id != root.id } }
        complete(CompleteTasks(roots.map { it.id }, true, overrideBlocked), roots)
        for (step in repeating) end(tasks.getValue(step.id))
    }

    private fun end(t: Task) {
        val rule = requireNotNull(t.repeatRule)
        val zone = t.zone()
        val start = LocalDate.parse(rule.startDate)
        val today = env.today()
        val last = Recurrence.expand(t.id, rule, start, maxOf(start, today), zone).maxOfOrNull { it.original.date } ?: rule.startDate
        val ended = t.copy(repeatRule = rule.copy(until = last, count = null, pauses = rule.pauses.filter { it.end != null }))
        tasks[t.id] = ended
        // Whatever would still show as overdue, due today or postponed to later is skipped with it.
        val open = series.between(ended, series.firstDay(ended).shift(-1), maxOf(start, today).shift(1)) +
            state.exceptions.values.filter { it.taskId == t.id }
        for (occ in open.distinctBy { it.id }.filter { it.active }) {
            val late = occ.deadline?.isOverdue(env.now(), env.zone()) == true
            if (late || occ.start.localDate(env.zone()) >= today || occ.deadline?.let { it.localDate(env.zone()) >= today } == true)
                state.exceptions[occ.id] = occ.withStatus("skipped", now)
        }
    }

    private fun Task.split(occ: Occurrence): Task {
        val rule = requireNotNull(repeatRule)
        val first = LocalDate.parse(rule.startDate)
        val date = LocalDate.parse(occ.original.date)
        val delta = first.daysUntil(date)
        require(delta >= 0)
        val location = rule.zone?.let { TimeZone.of(it) } ?: env.zone()
        val version = RuleVersion(rule, date.shift(-1).toString(), blocks, deadline)
        val already = if (rule.count == null) 0 else Recurrence.expand(id, rule, first, date.shift(-1), location).size
        return copy(versions = if (delta == 0) versions else versions + version,
            repeatRule = rule.copy(startDate = date.toString(), count = rule.count?.minus(already)),
            blocks = shifted(delta, location).blocks, deadline = shifted(delta, location).deadline)
    }

    private fun Task.shifted(days: Int, zone: TimeZone) = copy(
        blocks = blocks.map { it.shifted(days, zone) },
        deadline = deadline?.let { it.copy(date = LocalDate.parse(it.date).shift(days).toString()).validStart(zone) })

    private fun Task.zone() = repeatRule?.zone?.let { TimeZone.of(it) } ?: env.zone()

    /** A series keeps its deadline and blocks as if for its start date; each occurrence shifts them by its own
     * distance from there. A date picked for the task belongs to the latest occurrence on or before it, or to the
     * first one, so this is how far to move it for storage. A deadline that falls ahead of its occurrence ([lead])
     * belongs to the next one instead. Zero for a task that doesn't repeat. */
    fun toSeries(t: Task, date: String, lead: Boolean = false): Int {
        val rule = t.repeatRule ?: return 0
        val start = LocalDate.parse(rule.startDate)
        val picked = LocalDate.parse(date)
        fun next(from: LocalDate) = Recurrence.expand(t.id, rule, from, from.shift(400), t.zone()).minOfOrNull { it.original.date }
        fun last() = if (picked < start) null else Recurrence.expand(t.id, rule, start, picked, t.zone()).maxOfOrNull { it.original.date }
        val occurrence = (if (lead) next(maxOf(start, picked)) else null) ?: last() ?: next(start)
        return occurrence?.let { LocalDate.parse(it).daysUntil(start) } ?: 0
    }

    /** [due], as picked for the occurrence on screen, in the form the task stores. */
    fun deadline(t: Task, due: Deadline?): Deadline? {
        val placed = due?.resolved(env.zone()) ?: return null
        val rule = t.repeatRule ?: return placed
        // Saving the date already shown changes nothing.
        val shown = series.due(t).first.let { if (it == null) t.deadline else it.deadline }
        if (shown != null && shown.date == placed.date && shown.time == placed.time) return t.deadline
        val days = toSeries(t, placed.date, lead = t.deadline?.let { it.date < rule.startDate } == true)
        return if (days == 0) placed else placed.copy(date = LocalDate.parse(placed.date).shift(days).toString()).validStart(t.zone())
    }

    /** Gives the task [stored], in the form [deadline] returns. Repeats that were moved earlier follow. */
    fun moveDeadline(t: Task, stored: Deadline?) {
        if (t.repeatRule == null) tasks[t.id] = t.moveDeadline(stored, now)
        else {
            tasks[t.id] = t
            if (stored == t.deadline) return
            val occ = series.due(t).first
            val changed = t.copy(deadline = stored)
            reach(t, changed)
            // Dates from before the series was last split keep the deadline they had.
            val to = occ?.let { series.find(changed, it.id).deadline }
            val touched = occ?.takeIf { to != it.deadline }
            tasks[t.id] = changed.logged(t, touched, if (touched == null) stored else to, if (t.versions.isEmpty()) "all" else "future")
        }
    }

    fun setDeadline(t: Task, c: DeadlineChange) {
        require(c.scope in setOf("one", "future", "all")) { "Choose this one, this and future, or all." }
        val picked = c.deadline?.resolved(env.zone())
        if (t.repeatRule == null && c.occurrenceId == null) { tasks[t.id] = t.moveDeadline(picked, now); return }
        require(c.occurrenceId != null || c.scope == "all") { "Choose which date to change." }
        val occ = c.occurrenceId?.let { series.find(t, it) } ?: series.due(t).first
        if (c.scope == "one") {
            if (occ != null && picked != occ.deadline) state.exceptions[occ.id] = occ.moved(deadline = picked, at = now)
            return
        }
        val rule = requireNotNull(t.repeatRule) { "This task no longer repeats. Change this one only." }
        // The series counts its deadline in days from each date it falls on, without what this one was moved by.
        val due = picked?.within(t.zone())
        val days = if (due == null) 0 else if (occ == null) LocalDate.parse(rule.startDate).daysUntil(LocalDate.parse(deadline(t, picked)!!.date))
            else LocalDate.parse(occ.original.date).daysUntil(LocalDate.parse(due.date)) - drift(occ, series.planned(t, occ.id))
        fun from(rule: RepeatRule) = due?.copy(date = LocalDate.parse(rule.startDate).shift(days).toString())?.validStart(rule.zone?.let(TimeZone::of) ?: env.zone())
        val changed = if (c.scope == "future") t.split(occ!!).let { it.copy(deadline = from(it.repeatRule!!)) }
            else t.copy(deadline = from(rule), versions = t.versions.map { it.copy(deadline = from(it.rule)) })
        reach(t, changed.logged(t, occ, picked, c.scope))
    }

    /** Remembers that the deadline of several dates was changed on [occ] of [before]. */
    private fun Task.logged(before: Task, occ: Occurrence?, to: Deadline?, scope: String): Task {
        val from = if (occ != null) occ.deadline else before.deadline
        val first = from == null && before.deadline == null && before.deadlineHistory.isEmpty()
        return if (from == to || first) this
            else copy(otherDeadlineMoves = (otherDeadlineMoves + DeadlineMove(now, from, to, scope)).trimmed())
    }

    private fun Deadline.within(zone: TimeZone) = epochMillis?.let {
        val local = Instant.fromEpochMilliseconds(it).toLocalDateTime(zone)
        Deadline(local.date.toString(), local.time.toString().take(5), zone.id, it)
    } ?: this

    /** How many days this one's deadline was moved from its place in the series. */
    private fun drift(occ: Occurrence, planned: Occurrence?): Int {
        val from = planned?.deadline
        val to = occ.deadline
        return if (from != null && to != null) LocalDate.parse(from.date).daysUntil(LocalDate.parse(to.date))
            else if (planned != null && occ.blocks.isEmpty()) LocalDate.parse(planned.start.date).daysUntil(LocalDate.parse(occ.start.date)) else 0
    }

    /** Saves [changed] and brings its deadline to every open date that has a record of its own. */
    private fun reach(t: Task, changed: Task) {
        tasks[t.id] = changed
        for (occ in state.exceptions.values.filter { it.taskId == t.id && it.active }) {
            val now = series.planned(changed, occ.id) ?: continue
            val before = series.planned(t, occ.id)
            if (now.deadline == before?.deadline) continue
            val days = drift(occ, before)
            state.exceptions[occ.id] = occ.moved(deadline = now.deadline?.let {
                it.copy(date = LocalDate.parse(it.date).shift(days).toString()).validStart(changed.zone())
            }, at = this.now)
        }
    }

    fun block(t: Task, block: WorkBlock): WorkBlock {
        val placed = block.resolved(env.zone())
        val days = toSeries(t, placed.date)
        return if (days == 0) placed else placed.shifted(days, t.zone())
    }

    fun setRule(t: Task, c: SetRepeat) {
        val old = t.repeatRule
        val split = if (c.scope == "future") series.find(t, requireNotNull(c.occurrenceId)) else null
        val until = c.repeatRule?.until
        if (split != null && old != null && until != null && until < split.original.date) {
            // It ends before the next occurrence: there is no future part, so the series itself ends there.
            require(until >= old.startDate) { "The end date must be after the start date" }
            tasks[t.id] = t.copy(repeatRule = old.copy(until = until, count = null))
            state.exceptions.entries.removeAll { (_, occ) -> occ.taskId == t.id && occ.active && occ.original.date > until }
            return
        }
        val base = when {
            split != null -> t.split(split)
            old == null -> t
            else -> {
                // Moving the start of the whole series moves what is counted from it. Without a repeat, the task
                // keeps the dates of the occurrence on screen, not those of the first one.
                val from = LocalDate.parse(old.startDate)
                val to = c.repeatRule?.startDate ?: series.due(t).first?.original?.date ?: old.startDate
                val days = from.daysUntil(LocalDate.parse(to))
                if (days == 0) t else t.shifted(days, t.zone())
            }
        }
        val newRule = c.repeatRule?.let { rule ->
            if (split == null) rule else {
                // An untouched "after 10 times" counts what already happened, so only the rest is left.
                val rest = requireNotNull(base.repeatRule)
                rule.copy(startDate = rest.startDate, count = if (rule.count == old?.count) rest.count else rule.count)
            }
        }
        newRule?.validate()
        val replaced = c.scope == "all" && old != null && old != newRule
        tasks[t.id] = base.copy(repeatRule = newRule, versions = if (c.scope == "all") emptyList() else base.versions,
            earlierRules = if (replaced) (t.earlierRules + EarlierRule(now, old!!, t.blocks, t.deadline, t.versions)).trimmed() else t.earlierRules)
        val today = env.today().toString()
        state.exceptions.entries.removeAll { (_, occ) ->
            // Finished history stays: done, and what was skipped or deleted before today.
            val past = occ.status in setOf("skipped", "canceled") && occ.original.date < today
            occ.taskId == t.id && occ.status != "done" && !past && (c.scope == "all" || occ.original.date >= base.repeatRule!!.startDate)
        }
    }

    fun pause(t: Task, paused: Boolean) {
        val r = requireNotNull(t.repeatRule)
        val now = env.today()
        val ranges = if (paused) {
            if (r.pauses.any { it.end == null }) return
            r.pauses + PauseRange(now.toString())
        } else r.pauses.mapNotNull {
            if (it.end != null) it else if (it.start == now.toString()) null else it.copy(end = now.shift(-1).toString())
        }
        tasks[t.id] = t.copy(repeatRule = r.copy(pauses = ranges))
    }

    fun block(t: Task, blockId: String, replacement: WorkBlock?, occurrenceId: String?, scope: String) {
        val occurrence = occurrenceId?.let { series.find(t, it) }
        val edited = if (scope == "future") t.split(requireNotNull(occurrence)) else t
        val target = if (scope == "one") requireNotNull(occurrence).blocks else edited.blocks
        require(target.any { it.id == blockId }) { "Unknown block" }
        val updated = target.mapNotNull { original ->
            if (original.id != blockId) original else replacement?.let {
                val normalized = it.resolved(env.zone())
                val rule = t.repeatRule
                if (scope == "all" && occurrence != null && rule != null) {
                    val delta = LocalDate.parse(occurrence.start.date).daysUntil(LocalDate.parse(rule.startDate))
                    normalized.shifted(delta, rule.zone?.let(TimeZone::of) ?: env.zone())
                } else normalized
            }
        }
        if (scope == "one" && occurrence != null) state.exceptions[occurrence.id] = occurrence.moved(blocks = updated, at = now)
        else tasks[t.id] = edited.moveBlocks(updated, now)
    }
}
