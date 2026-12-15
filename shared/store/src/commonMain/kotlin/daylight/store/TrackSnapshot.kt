package daylight.store

import daylight.core.*
import kotlinx.datetime.*

internal fun State.trackingData(env: Environment, unlocked: Boolean, visible: Set<String>): TrackData {
    val firstWeekday = preferences.firstWeekday.takeIf { it > 0 } ?: env.systemFirstWeekday()
    val today = env.today()
    val hidden = trackers.values.filter { it.isPrivate && !unlocked }.map { it.id }.toSet()
    val byTracker = trackEntries.values.groupBy { it.trackerId }
    val summaries = trackers.values.filter { !it.archived && it.deletedAt == null }.map { t ->
        val logs = byTracker[t.id].orEmpty().filter { it.deletedAt == null }
        val medicine = t.starterKind == "medication"
        val events = t.repeatRule?.let { rule ->
            val start = if (medicine) maxOf(today.shift(-29), LocalDate.parse(rule.startDate)) else today
            Recurrence.expand(t.id, rule, start.shift(-1), today.shift(1), env.zone()).filter { it.start.localDate(env.zone()) in start..today }
        }.orEmpty()
        val current = events.filter { it.start.localDate(env.zone()) == today }
        val history = GoalHistory(t, logs, excuses.values.toList(), firstWeekday) { trackWindow(it, today) }
        val progress = history.progress(today, current.isNotEmpty() && t.alerts.isNotEmpty())
        if (t.id in hidden) TrackProgress(t.id, progress.due)
        else if (!medicine) progress
        else {
            val alert = t.alerts.firstOrNull()?.id.orEmpty()
            val takenField = t.fields.firstOrNull { it.role == "medicationTaken" }?.id.orEmpty()
            val bySource = logs.associateBy { it.sourceId }
            fun status(occ: Occurrence) = bySource[occ.id]?.value(takenField)?.toBooleanStrictOrNull()
            progress.copy(doses = current.map { Dose(it.id, alert, it.start.time.orEmpty(), status(it)) },
                scheduled = events.count { it.start.moment(env.zone()) <= env.now().toEpochMilliseconds() },
                taken = events.count { it.start.moment(env.zone()) <= env.now().toEpochMilliseconds() && status(it) == true })
        }
    }
    return TrackData(
        trackers.values.sortedBy { it.order }.map { t -> if (t.id !in hidden) t else
            Tracker(t.id, "Private", emptyList(), icon = "lock", isPrivate = true, archived = t.archived, deletedAt = t.deletedAt) },
        trackEntries.values.mapNotNull { e ->
            if (e.trackerId !in hidden) e else if (e.deletedAt == null) null else
                TrackEntry(e.id, e.trackerId, 0, "", "", emptyList(), deletedAt = e.deletedAt)
        },
        trackLinks.values.filter { it.taskId in visible && it.trackerId in trackers }
            .map { if (it.trackerId in hidden) it.copy(values = emptyList()) else it },
        excuses.values.filter { it.trackerId !in hidden }, summaries, TrackStarters.all(today.toString()))
}

/** Generate the queue from the same rules and local periods used for in-app check-ins. */
internal fun State.trackerDeliveries(now: Instant, zone: TimeZone, systemFirstWeekday: Int = 2): List<Delivery> {
    val firstWeekday = preferences.firstWeekday.takeIf { it > 0 } ?: systemFirstWeekday
    val today = now.toLocalDateTime(zone).date
    val cutoff = now.toEpochMilliseconds()
    val output = mutableListOf<Delivery>()
    for (t in trackers.values) {
        val rule = t.repeatRule ?: continue
        if (t.archived || t.deletedAt != null || t.alerts.isEmpty()) continue
        val history = GoalHistory(t, trackEntries.values.toList(), excuses.values.toList(), firstWeekday) { trackWindow(it, today) }
        val goal = t.goal?.takeUnless { it.atMost }
        val reached = goal?.let { g -> g.window(today, firstWeekday) { trackWindow(it, today) }
            .takeIf { history.amount(g, it) >= g.target } }
        val recorded = trackEntries.values.filter { it.trackerId == t.id && it.source == "reminder" }.mapTo(mutableSetOf()) { it.sourceId }
        val span = when (rule.frequency) { "daily" -> 1; "weekly" -> 7; "monthly" -> 32; else -> 366 }
        val last = maxOf(today, LocalDate.parse(rule.startDate)).shift((span.toLong() * rule.interval * 65).coerceAtMost(50000).toInt() + 14)
        val series = mutableListOf<Delivery>()
        for (occ in Recurrence.expand(t.id, rule, today.shift(-2), last, zone)) {
            for (alert in t.alerts) {
                if (occ.id in recorded || (occ.id + "/" + alert.id) in recorded) continue
                val fire = alert.trigger(occ.start, zone) ?: continue
                if (fire < cutoff - DAY) continue
                if (reached != null && occ.start.localDate(zone) in reached.start..reached.end) continue
                series.add(Delivery(t.id, occ.id, alert.id, fire, if (t.isPrivate) "Daylight reminder" else t.name, t.isPrivate,
                    if (t.quickField != null && !t.isPrivate) "quickLog" else "log", silent = preferences.alertDefaults.isQuiet(fire, zone)))
            }
        }
        output += series.filter { it.fireAt <= cutoff }
        output += series.filter { it.fireAt > cutoff }.sortedBy { it.fireAt }.take(61)
    }
    return output
}

internal fun State.safeLink(link: TrackLink?): TrackLink? {
    val t = link?.let { trackers[it.trackerId] } ?: return null
    if (t.archived || t.isPrivate || t.deletedAt != null) return null
    return link
}

@kotlinx.serialization.Serializable
internal data class HealthImport(val id: String, val kind: String, val through: Long?)
