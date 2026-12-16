package daylight.store

import daylight.core.*
import kotlinx.datetime.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/** Device state is local. Never include it in templates, undo snapshots or backups. */
@Serializable internal data class AlertLedger(
    val revision: Long = 0,
    val operations: List<SchedulingOperation> = emptyList(),
    val snoozes: Map<String, Delivery> = emptyMap(),
    val ready: Map<String, Long> = emptyMap(),
    val processed: Map<String, Long> = emptyMap()
)

internal fun DaylightStore.ledger(): AlertLedger = db.notificationsQueries.load("alerts").executeAsOneOrNull()
    ?.let { codec.decodeFromString(it) } ?: AlertLedger()

/** A snooze replaces its original request only until it fires. After that it is kept for the 24 h
 * catch-up window (04) so a late alarm can still be replayed, but it no longer hides a new request. */
private fun AlertLedger.snoozing(key: String, ms: Long) = snoozes[key]?.let { it.fireAt > ms } == true

private fun DaylightStore.persist(value: AlertLedger) = db.notificationsQueries.store("alerts", codec.encodeToString(value))

private fun State.readyTasks(env: Environment): Map<String, Task> {
    if (tasks.values.none { it.readyToStart }) return emptyMap()
    return snapshot(env, true, false, false).tasks.filter {
        it.readyToStart && !it.done && it.deletedAt == null && lists[it.listId]?.archived != true
    }.associateBy { it.id }
}

/** Runs inside the same transaction as the edit, including undo, redo and notification actions. */
internal fun DaylightStore.invalidateAlerts(before: Map<String, String>, after: Map<String, String>) {
    val prior = ledger()
    val now = env.now().toEpochMilliseconds()
    val ready = prior.ready.toMutableMap()
    if (ready.isNotEmpty() || after.values.any { it.contains("\"readyToStart\":true") }) {
        val old = State(before).readyTasks(env)
        val current = State(after).readyTasks(env)
        ready.keys.retainAll(current.filterValues { it.blockedBy.isEmpty() }.keys)
        for ((id, task) in current) {
            if (task.blockedBy.isEmpty() && old[id]?.blockedBy?.isNotEmpty() == true) ready[id] = now
        }
        require(current.values.count { it.blockedBy.isNotEmpty() } <= 60) { "All 60 alert slots are reserved" }
    }
    // Coalesce invalidations while preserving failed device operations and their attempt count.
    val operations = prior.operations.filterNot { it.target == "*" } + SchedulingOperation("*", "reconcile", now)
    persist(prior.copy(revision = prior.revision + 1, ready = ready, operations = operations,
        // Keep fired snoozes until catch-up can no longer need them (24 h past fireAt).
        snoozes = prior.snoozes.filterValues { it.fireAt > now - DAY },
        processed = prior.processed.filterValues { it > now - 30 * DAY }))
}

private fun State.canAct(delivery: Delivery, env: Environment): Boolean {
    val task = tasks[delivery.ownerId] ?: return false
    val list = lists[task.listId]
    if (list?.archived == true || list?.deletedAt != null || task.deletedAt != null ||
        task.alerts.none { it.id == delivery.alertId }) return false
    val root = seriesFor(task) ?: return !task.done && delivery.occurrenceId == task.id
    if (root.repeatRule?.pauses?.any { it.end == null && it.start <= env.today().toString() } == true) return false
    if (delivery.occurrenceId == task.id) return !task.done
    val occurrence = runCatching { SeriesEngine(env, exceptions).find(root, delivery.occurrenceId) }.getOrNull() ?: return false
    return occurrence.active && task.id !in occurrence.completedSteps
}

internal fun State.taskDeliveries(env: Environment, ledger: AlertLedger, forReconciliation: Boolean = false): AlertWork {
    val now = env.now()
    val ms = now.toEpochMilliseconds()
    val zone = env.zone()
    val defaults = preferences.alertDefaults
    val engine = SeriesEngine(env, exceptions)
    val readyTasks = readyTasks(env)
    val deliveries = mutableListOf<Delivery>()
    val bySeries = mutableMapOf<String, MutableList<Task>>()
    val trackers = trackerDeliveries(now, zone, env.systemFirstWeekday())
    var hasAlerts = trackers.isNotEmpty()
    fun emit(task: Task, alert: Alert, occurrence: Occurrence? = null) {
        val reference = when (alert.anchor) {
            "deadline" -> if (occurrence == null) task.deadline else occurrence.deadline
            "block" -> (occurrence?.blocks ?: task.blocks).find { it.id == alert.blockId }?.start()
            "occurrence" -> occurrence?.start
            else -> null
        }
        val ready = alert.kind == "ready-to-start"
        val fire = if (ready) ledger.ready[task.id] ?: return
            else alert.trigger(reference, zone)?.takeIf { it > ms } ?: return
        val urgent = alert.anchor == "deadline" && defaults.urgent
        val request = Delivery(task.id, occurrence?.id ?: (if (ready) readyTasks[task.id]?.nextOccurrenceId else null) ?: task.id,
            alert.id, fire, if (ready) "Ready to start: ${task.title}" else task.title,
            lists[task.listId]?.isPrivate == true, urgent = urgent, ready = ready,
            silent = !urgent && defaults.isQuiet(fire, zone))
        if (!ledger.snoozing(request.key, ms)) deliveries += request.redacted()
    }

    for (task in tasks.values) {
        val list = lists[task.listId]
        if (task.alerts.isEmpty() || task.deletedAt != null || list?.archived == true || list?.deletedAt != null) continue
        val root = seriesFor(task)
        if (root == null && task.done) continue
        if (root?.repeatRule?.pauses?.any { it.start <= env.today().toString() && it.end == null } == true) continue
        hasAlerts = true
        for (alert in task.alerts) if (root == null || alert.anchor == "none") emit(task, alert)
        if (root != null && task.alerts.any { it.anchor != "none" }) bySeries.getOrPut(root.id) { mutableListOf() } += task
    }

    // Include the first overflow request to compute the last completely covered local day.
    // Expand each series once, even if every step owns several reminders.
    var cutoff: Long? = null
    for ((index, series) in bySeries.entries.withIndex()) {
        val (rootId, owners) = series
        // A previous 61st distinct normal request remains an upper bound on the
        // first overflow even if more alarms, reservations or snoozes are added.
        // Refresh at powers of two to tighten the bound without sorting per series.
        if (forReconciliation && (index and (index - 1)) == 0 && deliveries.size >= 61) {
            cutoff = deliveries.asSequence().distinctBy { it.key }.map { it.fireAt }.sorted().elementAtOrNull(60)
        }
        val root = tasks.getValue(rootId)
        val rule = root.repeatRule ?: continue
        val anchors = owners.flatMap { it.alerts }.filter { it.anchor != "none" }
        val origin = LocalDate.parse(rule.startDate)
        val dates = root.blocks.map { it.date } + listOfNotNull(root.deadline?.date)
        val offsets = dates.map { origin.daysUntil(LocalDate.parse(it)) } + 0
        val pastDays = 2 + offsets.max() + anchors.maxOf { maxOf(0, it.offsetMin) / 1440 }
        val leadDays = 2 - offsets.min() + anchors.maxOf { it.daysBefore + maxOf(0, -it.offsetMin) / 1440 }
        val today = env.today()
        var first = maxOf(engine.firstDay(root).minus(2, DateTimeUnit.DAY), today.minus(pastDays, DateTimeUnit.DAY))
        val window = when (rule.frequency) {
            "daily" -> 64
            "weekly" -> 448
            "monthly" -> 1922
            else -> 22646
        }
        val span = (window * rule.interval).coerceAtMost(36600)
        var last = maxOf(first, today).plus(span + leadDays, DateTimeUnit.DAY)
        val startSize = deliveries.size
        val finalException = exceptions.values.filter { it.taskId == root.id }.maxOfOrNull { it.start.date }
        val finalDate = maxOf(rule.until.orEmpty(), finalException.orEmpty())
        // Only a single timed, unedited weekly occurrence alarm is eligible.
        // Its trigger is the exact occurrence instant plus a fixed minute offset.
        // Allow two days for calendar/zone boundaries, then one whole interval
        // for an overflow witness. If one isn't present use the full expansion.
        val alert = root.alerts.singleOrNull()
        val limit = cutoff
        val preview = if (limit != null && owners.singleOrNull()?.id == root.id &&
            alert != null && alert.kind == "normal" && alert.anchor == "occurrence" &&
            alert.daysBefore == 0 && alert.time == null && rule.frequency == "weekly" &&
            rule.times.size == 1 && rule.weekdays.size <= 1 && !rule.skipWeekends &&
            rule.count == null && rule.until == null && rule.pauses.isEmpty() &&
            root.versions.isEmpty() && finalException == null &&
            ledger.snoozes.values.none { it.ownerId == root.id }) {
            val threshold = limit - alert.offsetMin * 60_000L
            val day = Instant.fromEpochMilliseconds(threshold).toLocalDateTime(TimeZone.UTC).date
            val through = maxOf(day, first).shift(7 * rule.interval + 4)
            if (through < last) engine.between(root, first, through).takeIf { prefix ->
                prefix.lastOrNull()?.start?.epochMillis?.let { it > threshold } == true
            } else null
        } else null
        for (page in 0..3) {
            val occurrences = preview ?: engine.between(root, first, last)
            for (occ in occurrences) {
                if (!occ.active) continue
                for (task in owners) {
                    if (task.id in occ.completedSteps) continue
                    for (alert in task.alerts) if (alert.anchor != "none") emit(task, alert, occ)
                }
            }
            if (preview != null || deliveries.size - startSize >= 61 || (rule.until != null && finalDate <= last.toString()) ||
                (rule.count != null && occurrences.isEmpty() && finalDate <= last.toString())) break
            first = last.plus(1, DateTimeUnit.DAY)
            last = first.plus(span, DateTimeUnit.DAY)
        }
    }
    val liveTrackers = trackers.associateBy { it.key }
    deliveries += trackers.filter { it.fireAt > ms && !ledger.snoozing(it.key, ms) }.map { it.redacted() }
    for ((key, snooze) in ledger.snoozes) {
        if (snooze.fireAt <= ms) continue
        if (snooze.category == "task") {
            if (!canAct(snooze, env)) continue
            val task = tasks.getValue(snooze.ownerId)
            deliveries += snooze.copy(title = task.title, isPrivate = lists[task.listId]?.isPrivate == true).redacted()
        } else liveTrackers[key]?.let { deliveries += it.copy(fireAt = snooze.fireAt, snoozed = true).redacted() }
    }
    return AlertWork(ledger.revision, deliveries, readyTasks.values.count { it.blockedBy.isNotEmpty() }, defaults.banner, hasAlerts)
}


internal fun DaylightStore.currentWork(): AlertWork = db.transactionWithResult {
    State(readRows()).taskDeliveries(env, ledger())
}

/** Only for the 60-slot system queue. Delivery replay and general queries need the full set. */
fun DaylightStore.reconciliationWork(): AlertWork = db.transactionWithResult {
    State(readRows()).taskDeliveries(env, ledger(), forReconciliation = true)
}

internal fun DaylightStore.enqueueChanges(changes: AlertChanges) = db.transaction {
    val current = ledger()
    if (changes.revision != current.revision) return@transaction
    val pending = current.operations.associateBy { it.target }
    val now = env.now().toEpochMilliseconds()
    val operations = changes.remove.map { pending[it]?.copy(action = "remove") ?: SchedulingOperation(it, "remove", now) } +
        changes.add.map { pending[it.key]?.copy(action = "add") ?: SchedulingOperation(it.key, "add", now) }
    persist(current.copy(operations = operations))
}

internal fun DaylightStore.finishChanges(revision: Long, failures: Map<String, String>): Boolean = db.transactionWithResult {
    val current = ledger()
    if (current.revision != revision) return@transactionWithResult false
    val failed = current.operations.mapNotNull { op ->
        failures[op.target]?.let { op.copy(attempts = op.attempts + 1, lastError = it.take(200)) }
    }
    val ready = if (current.ready.isEmpty() || failed.isEmpty()) emptyMap() else {
        val failedReady = failed.mapTo(mutableSetOf()) { it.target.substringAfterLast('/') }
        val state = State(readRows())
        current.ready.filterKeys { id -> state.tasks[id]?.alerts?.any { it.id in failedReady } == true }
    }
    persist(current.copy(operations = failed, ready = ready))
    true
}

/** A posted Ready-to-start alert is consumed at once, independently of the acknowledged revision:
 * an edit racing the acknowledgement must not post it again. A later unblock records a new instant
 * and still fires. Does not bump the revision, so the pending acknowledgement remains valid. */
internal fun DaylightStore.consumeReady(posted: Delivery) = db.transaction {
    if (!posted.ready) return@transaction
    val current = ledger()
    if (current.ready[posted.ownerId] == posted.fireAt) persist(current.copy(ready = current.ready - posted.ownerId))
}

internal fun DaylightStore.performAlertAction(request: Delivery, action: String, authenticated: Boolean): Boolean =
    db.transactionWithResult {
        val rows = readRows()
        val state = State(rows)
        val prior = ledger()
        val token = "${request.key}@${request.fireAt}"
        if (token in prior.processed) return@transactionWithResult true
        val now = env.now().toEpochMilliseconds()
        val task = state.tasks[request.ownerId]
        if (request.category == "task") {
            if (!state.canAct(request, env)) return@transactionWithResult false
        } else if (state.trackerDeliveries(env.now(), env.zone(), env.systemFirstWeekday()).none { it.key == request.key }) return@transactionWithResult false
        when (action) {
            "complete" -> {
                if (task == null || request.category != "task") return@transactionWithResult false
                if (state.lists[task.listId]?.isPrivate == true && !authenticated) return@transactionWithResult false
                val editor = Editor(state, env, authenticated)
                val command = CompleteTasks(listOf(task.id), true, overrideBlocked = true,
                    occurrenceId = request.occurrenceId.takeUnless { it == task.id })
                command.validate()
                editor.applyCommand(command)
                commit(rows, state.records(), editor, "completeTasks")
            }
            "snooze10", "snooze60" -> {
                val interval = if (action == "snooze10") 10 else 60
                val updated = request.copy(fireAt = now + interval * 60_000L, ready = false, snoozed = true).redacted()
                persist(prior.copy(revision = prior.revision + 1, snoozes = prior.snoozes + (request.key to updated),
                    operations = prior.operations + SchedulingOperation(request.key, "update", now)))
            }
            else -> return@transactionWithResult false
        }
        val current = ledger()
        persist(current.copy(processed = current.processed + (token to now)))
        true
    }
