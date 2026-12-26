package daylight.store

import daylight.core.*
import kotlinx.datetime.*
import kotlin.math.roundToInt
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalUuidApi::class)
private fun nextId() = Uuid.random().toString()

internal fun State.trackWindow(id: String, day: LocalDate): TrackWindow? = ranges[id]?.let {
    val (start, end) = it.dates(day)
    TrackWindow(start, end, it.rollingDays != null)
}

internal class TrackEditor(private val s: State, private val env: Environment, private val unlock: () -> Unit) {
    private val now get() = env.now().toEpochMilliseconds()
    private val today get() = env.today().toString()
    private val doneBefore = s.trackLinks.keys.filter { s.tasks[it]?.done == true }.toSet()
    private val occurredBefore = s.exceptions.values.filter { it.status == "done" && it.taskId in s.trackLinks }.map { it.id }.toSet()
    private val oldRanges = s.ranges.toMap()
    private fun read(id: String, archived: Boolean = false): Tracker {
        val tracker = requireNotNull(s.trackers[id]) { "Unknown tracker" }
        if (tracker.isPrivate) unlock()
        require(tracker.deletedAt == null && (archived || !tracker.archived)) { "Tracker unavailable" }
        return tracker
    }

    private fun save(t: Tracker): String {
        val old = if (t.id.isEmpty()) null else read(t.id, true)
        if (t.isPrivate) unlock()
        require(t.name.isNotBlank()) { "Name this tracker" }
        require(t.icon.isNotBlank() && t.checkIn in setOf("auto", "pinned", "hidden"))
        require(t.color in setOf("blue", "moss", "purple", "rose", "teal", "slate", "olive"))
        require(t.fields.any { !it.hidden && it.type != "derived" }) { "Add a field" }
        require(t.fields.map { it.id }.distinct().size == t.fields.size)
        require(t.fields.count { it.type == "derived" && !it.hidden } <= 1) { "Use only one calculated field" }
        require(t.starterKind == null || TrackStarters.all(today).any { it.starterKind == t.starterKind })
        require(old == null || old.starterKind == t.starterKind)
        require(!(t.healthRead || t.healthWrite) || t.starterKind in setOf("fitness", "period", "water", "sleep"))
        val fields = t.fields.map { f ->
            require(f.name.isNotBlank()) { "Name every field" }
            require(f.id.isNotBlank() && f.type in setOf("number", "duration", "time", "yesNo", "count", "scale", "single", "multi", "text", "derived"))
            require(f.options.all { it.name.isNotBlank() }) { "Name every option" }
            require(f.options.all { it.id.isNotBlank() } && f.options.map { it.id }.distinct().size == f.options.size)
            TrackMath.convert(1.0, f.unit, f.displayUnit)
            if (f.type == "derived" && !f.hidden) {
                val types = f.inputs.map { input -> t.fields.firstOrNull { !it.hidden && it.id == input }?.type }
                require((f.formula == "elapsed" && types == listOf("time", "time")) ||
                    (f.formula == "sum" && types.size >= 2 && types.all { it == "number" })) { "Choose which fields to calculate from" }
                require(f.inputs.distinct() == f.inputs)
            }
            val prior = old?.fields?.find { it.id == f.id }
            if (prior == null) f else {
                require(prior.unit == f.unit && prior.type == f.type) { "Change the display unit instead" }
                f.copy(options = f.options + prior.options.filter { option -> f.options.none { it.id == option.id } })
            }
        } + old?.fields.orEmpty().filter { prior -> t.fields.none { it.id == prior.id } }.map { it.copy(hidden = true) }
        t.goal?.let { g ->
            require(g.period in setOf("day", "week", "month", "custom") && g.target.isFinite())
            require(g.target > 0 || g.atMost && g.target == 0.0) { "Enter a goal above 0" }
            if (g.fieldId != null) require(fields.any { !it.hidden && it.id == g.fieldId && it.type in setOf("count", "number", "duration", "derived") }) { "Choose a goal field" }
            if (g.period == "custom") {
                if (g.rangeId != null) require(g.rangeId in s.ranges)
                val window = g.window(env.today(), s.preferences.firstWeekday) { s.trackWindow(it, env.today()) }
                require(window.start.daysUntil(window.end) in 0..36600) { "Check the goal dates" }
            }
        }
        t.repeatRule?.let { rule -> rule.validate(); require(rule.times.isNotEmpty()) { "Choose a reminder time" } }
        if (t.starterKind == "medication") require(t.repeatRule?.times?.isNotEmpty() == true) { "Choose a dose time" }
        val definitions = if (t.repeatRule != null && t.alerts.isEmpty() && old?.repeatRule == null)
            listOfNotNull(s.preferences.alertDefaults.recurringMin?.let { Alert(anchor = "occurrence", offsetMin = it, isDefault = true) }) else t.alerts
        val alerts = definitions.distinctBy { listOf(it.offsetMin.toString(), it.time, it.daysBefore.toString()) }.map { a ->
            require(a.anchor == "occurrence")
            a.validateDefinition()
            a.copy(id = a.id.ifBlank { nextId() })
        }
        require(alerts.map { it.id }.distinct().size == alerts.size)
        val revisions = if (old == null || old.goal != t.goal) old?.revisions.orEmpty().filter { it.since < today } +
            GoalRevision(today, t.goal) else old.revisions
        val id = old?.id ?: nextId()
        val stored = t.copy(id = id, fields = fields, name = t.name.trim(), alerts = alerts, deletedAt = null,
            order = old?.let { t.order } ?: s.trackers.size, revisions = revisions)
        for (link in s.trackLinks.values.filter { it.trackerId == id }) {
            val editable = link.values.filter { v -> fields.any { it.id == v.fieldId && !it.hidden && it.type != "derived" } }
            val values = try { TrackMath.values(stored, editable) } catch (e: IllegalArgumentException) {
                val task = s.tasks[link.taskId]
                val name = if (task == null || s.lists[task.listId]?.isPrivate == true) "A linked task" else "“${task.title.short()}”"
                throw IllegalArgumentException("$name logs here when done. ${e.message}: add a default value, or unlink it.")
            }
            s.trackLinks[link.taskId] = link.copy(values = values)
        }
        s.trackers[id] = stored
        return id
    }

    private fun record(t: Tracker, values: List<TrackValue>, at: Long, source: String, key: String?, old: TrackEntry? = null): String {
        val zone = if (old?.at == at) old.zone else env.zone().id
        val day = Instant.fromEpochMilliseconds(at).toLocalDateTime(TimeZone.of(zone)).date.toString()
        val stored = TrackMath.values(t, values, source == "health") + old?.values.orEmpty().filter { v -> t.fields.any { it.id == v.fieldId && it.hidden } }
        val id = old?.id ?: nextId()
        if (old?.values == stored && old.at == at) return id
        s.trackEntries[id] = TrackEntry(id, t.id, at, zone, day, stored, source, key,
            old?.let { it.history + it.version(now) }.orEmpty())
        return id
    }

    private fun log(c: LogEntry): String {
        val t = read(c.trackerId)
        val old = c.id?.let { requireNotNull(s.trackEntries[it]).also { e -> require(e.trackerId == t.id && e.deletedAt == null) } }
        require((c.occurrenceId == null) == (c.alertId == null))
        val key = c.occurrenceId?.let { occurrence ->
            // A dose still belongs to its schedule when notification defaults are off.
            val silentDose = t.starterKind == "medication" && t.alerts.isEmpty() && c.alertId == ""
            require(old == null && occurrence.startsWith(t.id + "@") && (silentDose || t.alerts.any { it.id == c.alertId }))
            val day = LocalDate.parse(occurrence.substringAfter('@').take(10))
            require(Recurrence.expand(t.id, requireNotNull(t.repeatRule), day, day, env.zone()).any { it.id == occurrence })
            if (t.starterKind == "medication") occurrence else occurrence + "/" + c.alertId
        }
        val existing = if (key == null) null else s.trackEntries.values.firstOrNull { it.trackerId == t.id && it.source == "reminder" && it.sourceId == key }
        if (existing != null && (t.starterKind != "medication" || existing.deletedAt != null)) return existing.id
        val input = if (c.quick) {
            require(!t.isPrivate || key == null) { "Open the log sheet first" }
            val f = requireNotNull(t.quickField)
            listOf(TrackValue(f.id, if (f.type == "count") "1" else "true"))
        } else c.values
        val dose = (key ?: old?.sourceId)?.takeIf { t.starterKind == "medication" && it.startsWith(t.id + "@") }
        val resolved = if (dose != null) {
            val field = t.fields.first { it.role == "scheduledTime" }
            input.filterNot { it.fieldId == field.id } + TrackValue(field.id, dose.takeLast(5))
        } else input
        return record(t, resolved, c.at ?: old?.at ?: existing?.at ?: now, old?.source ?: if (key == null) "manual" else "reminder", old?.sourceId ?: key, old ?: existing)
    }

    fun apply(c: Command): String? {
        when (c) {
            is SaveTracker -> return save(c.tracker)
            is DeleteTracker -> s.trackers[c.id] = read(c.id, true).copy(deletedAt = now)
            is LogEntry -> return log(c)
            is DeleteEntry -> {
                val e = requireNotNull(s.trackEntries[c.id])
                read(e.trackerId)
                require(e.deletedAt == null)
                s.trackEntries[c.id] = e.copy(history = e.history + e.version(now), deletedAt = now)
            }
            is LinkTracker -> {
                val task = requireNotNull(s.tasks[c.taskId])
                require(task.deletedAt == null)
                if (s.lists[task.listId]?.isPrivate == true) unlock()
                s.trackLinks[task.id]?.let { read(it.trackerId, true) }
                val trackerId = c.trackerId
                if (trackerId == null) s.trackLinks.remove(task.id)
                else s.trackLinks[task.id] = TrackLink(task.id, trackerId, TrackMath.values(read(trackerId), c.values))
            }
            is ExcuseDays -> {
                c.trackerId?.let { read(it) }
                require(LocalDate.parse(c.start) <= LocalDate.parse(c.end))
                val id = nextId()
                s.excuses[id] = Excuse(id, c.start, c.end, c.trackerId, c.note)
                return id
            }
            is RemoveExcuse -> {
                val excuse = requireNotNull(s.excuses[c.id])
                excuse.trackerId?.let { read(it) }
                s.excuses.remove(c.id)
            }
            is ImportHealth -> {
                val t = requireNotNull(s.trackers[c.trackerId])
                require(t.healthRead && !t.archived && t.deletedAt == null)
                val existing = s.trackEntries.values.filter { it.trackerId == t.id && it.source == "health" }.associateBy { it.sourceId }
                for ((key, sample) in healthEntries(t, c.samples, env.zone())) {
                    val old = existing[key]
                    if (old?.deletedAt != null || old?.history?.isNotEmpty() == true) continue
                    if (old != null && old.values == sample.second) continue
                    record(t, sample.second, sample.first, "health", key, old)
                }
            }
            else -> error("Invalid tracking command")
        }
        return null
    }

    fun finish() {
        if (s.trackers.isEmpty()) return
        val deletedRanges = oldRanges.keys - s.ranges.keys
        if (deletedRanges.isNotEmpty()) for ((id, t) in s.trackers) {
            fun freeze(g: TrackGoal?): TrackGoal? {
                if (g?.rangeId !in deletedRanges || g == null) return g
                val (start, end) = oldRanges.getValue(requireNotNull(g.rangeId)).dates(env.today())
                return g.copy(rangeId = null, start = start.toString(), end = end.toString())
            }
            s.trackers[id] = t.copy(goal = freeze(t.goal), revisions = t.revisions.map { it.copy(goal = freeze(it.goal)) })
        }
        s.trackLinks.keys.retainAll(s.tasks.keys)
        fun completed(taskId: String, sourceId: String, done: Boolean) {
            val link = s.trackLinks[taskId] ?: return
            val tracker = s.trackers[link.trackerId] ?: return
            if (tracker.archived || tracker.deletedAt != null) return
            val old = s.trackEntries.values.firstOrNull { it.source == "task" && it.sourceId == sourceId }
            if (!done && old != null) s.trackEntries.remove(old.id)
            if (done && old == null) record(tracker, link.values.filter { v -> tracker.fields.none { it.id == v.fieldId && it.type == "derived" } }, now, "task", sourceId)
        }
        for ((id, link) in s.trackLinks) {
            val task = s.tasks[id] ?: continue
            if (task.repeatRule == null && task.done != (id in doneBefore) && id in initialLinks) completed(link.taskId, id, task.done)
        }
        for (occ in s.exceptions.values) if ((occ.status == "done") != (occ.id in occurredBefore) && occ.taskId in initialLinks)
            completed(occ.taskId, occ.id, occ.status == "done")
    }
    private val initialLinks = s.trackLinks.keys.toSet()

    fun trash(id: String, purge: Boolean): Boolean {
        val e = s.trackEntries[id]
        val t = s.trackers[e?.trackerId ?: id] ?: return false
        if (t.isPrivate) unlock()
        if (e != null) {
            require(e.deletedAt != null)
            if (purge) s.trackEntries.remove(id) else s.trackEntries[id] = e.copy(deletedAt = null)
        } else {
            require(t.deletedAt != null)
            if (purge) {
                s.trackers.remove(id)
                s.trackEntries.keys.removeAll(s.trackEntries.values.filter { it.trackerId == id }.map { it.id }.toSet())
                s.trackLinks.keys.removeAll(s.trackLinks.values.filter { it.trackerId == id }.map { it.taskId }.toSet())
                s.excuses.keys.removeAll(s.excuses.values.filter { it.trackerId == id }.map { it.id }.toSet())
            } else s.trackers[id] = t.copy(deletedAt = null)
        }
        return true
    }
}

internal fun State.trackingTrash(through: Long = Long.MAX_VALUE) =
    trackEntries.values.filter { (it.deletedAt ?: Long.MAX_VALUE) <= through && it.deletedAt != null }.map { it.id } +
        trackers.values.filter { (it.deletedAt ?: Long.MAX_VALUE) <= through && it.deletedAt != null }.map { it.id }

internal fun healthEntries(t: Tracker, input: List<HealthSample>, zone: TimeZone): Map<String, Pair<Long, List<TrackValue>>> {
    val samples = input.filter { !it.own && it.end >= it.start }.distinctBy { it.sampleId }
    fun local(at: Long) = Instant.fromEpochMilliseconds(at).toLocalDateTime(zone)
    fun clock(at: Long) = local(at).time.toString().take(5)
    fun choice(field: String, id: String) = TrackValue(field, choices = listOf(id))
    return when (t.starterKind) {
        "water" -> samples.associate { sample ->
            val f = t.fields.first { it.id == "amount" }
            val amount = TrackMath.convert(sample.value.toDouble(), "ml", f.unit)
            val rounded = if (f.unit == "glasses") (amount * 10).roundToInt() / 10.0 else amount
            sample.sampleId to (sample.start to listOf(TrackValue(f.id, rounded.toString())))
        }
        "fitness" -> samples.associate { sample ->
            sample.sampleId to (sample.start to listOf(choice("workout", sample.value),
                TrackValue("duration", ((sample.end - sample.start) / 60000.0).roundToInt().toString())))
        }
        "period" -> samples.groupBy { local(it.start).date }.map { (day, records) ->
            val weights = listOf("none", "light", "medium", "heavy")
            val id = records.map { it.value.takeIf(weights::contains) ?: "medium" }.maxBy { weights.indexOf(it) }
            "flow:$day" to (records.minOf { it.start } to listOf(choice("flow", id)))
        }.toMap()
        "sleep" -> samples.groupBy { local(it.end).let { dt -> if (dt.hour >= 18) dt.date.shift(1) else dt.date } }.map { (_, spans) ->
            val wake = spans.maxOf { it.end }
            "sleep:" + local(wake).date to (wake to listOf(TrackValue("bed", clock(spans.minOf { it.start })), TrackValue("wake", clock(wake))))
        }.toMap()
        else -> emptyMap()
    }
}
