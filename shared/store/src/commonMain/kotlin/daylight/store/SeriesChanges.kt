package daylight.store

import daylight.core.*
import kotlinx.datetime.*

internal class SeriesChanges(private val state: State, private val env: Environment) {
    private val tasks = state.tasks
    private val now = env.now().toEpochMilliseconds()
    private val series get() = SeriesEngine(env, state.exceptions)
    private val tree get() = Tree(tasks)

    private fun owner(t: Task): Task? = if (t.repeatRule != null) t else tree.ancestors(t.id)
        .mapNotNull { tasks[it] }.firstOrNull { it.repeatRule != null }

    fun complete(command: CompleteTasks, selected: List<Task>) {
        val branches = tree
        val items = selected.flatMap { branches.branch(it.id) }.associateBy { it.id }
        val pending = items.keys.toMutableSet()
        val affected = mutableMapOf<String, MutableList<String>>()
        while (pending.isNotEmpty()) {
            val id = pending.firstOrNull { id -> state.edges.values.none { it.to == id && it.from in pending } }
            requireNotNull(id) { "Dependency cycle" }
            val current = tasks.getValue(id)
            val parent = owner(current)
            val occurrence = if (parent == null) null else {
                command.occurrenceId?.let { series.find(parent, it) } ?: series.due(parent).first
            }
            val blocked = command.done && !current.done && state.planner(env).blocking(current, occurrence).any { it !in items }
            require(!blocked || command.overrideBlocked) { "Complete anyway?" }
            if (parent == null) {
                tasks[id] = current.mark(command.done, now, blocked)
            } else {
                requireNotNull(occurrence) { "No open occurrence" }
                affected.getOrPut(occurrence.id) { mutableListOf() }.add(id)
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
            state.exceptions[key] = occ.copy(completedSteps = doneIds, status = status,
                completedAt = if (complete) now else null, overrideBlocked = command.overrideBlocked)
            if (complete != (occ.status == "done")) tasks[root.id] = root.copy(
                history = root.history + Completion(now, complete, command.overrideBlocked))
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
        val due = c.deadline?.resolved(zone) ?: occ.deadline?.let {
            it.copy(date = LocalDate.parse(it.date).shift(shift).toString()).validStart(zone)
        }
        state.exceptions[occ.id] = occ.copy(status = c.status, start = start, deadline = due,
            blocks = occ.blocks.map { it.shifted(shift, zone) })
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
            blocks = blocks.map { it.shifted(delta, location) },
            deadline = deadline?.let { it.copy(date = LocalDate.parse(it.date).shift(delta).toString()).validStart(location) })
    }

    fun setRule(t: Task, c: SetRepeat) {
        val base = if (c.scope == "future") t.split(series.find(t, requireNotNull(c.occurrenceId))) else t
        val newRule = c.repeatRule?.let { rule ->
            if (c.scope == "future") rule.copy(startDate = requireNotNull(base.repeatRule).startDate) else rule
        }
        newRule?.validate()
        tasks[t.id] = base.copy(repeatRule = newRule, versions = if (c.scope == "all") emptyList() else base.versions)
        state.exceptions.entries.removeAll { (_, occ) ->
            occ.taskId == t.id && occ.status != "done" && (c.scope == "all" || occ.original.date >= base.repeatRule!!.startDate)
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
        if (scope == "one" && occurrence != null) state.exceptions[occurrence.id] = occurrence.copy(blocks = updated)
        else tasks[t.id] = edited.copy(blocks = updated)
    }
}
