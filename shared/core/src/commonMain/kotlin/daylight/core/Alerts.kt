package daylight.core

import kotlinx.datetime.*
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable data class Alert(
    val id: String = "", val anchor: String = "none", val blockId: String? = null,
    val offsetMin: Int = 0, val daysBefore: Int = 0, val time: String? = null,
    val epochMillis: Long? = null, val zone: String? = null, val kind: String = "normal"
) {
    fun validateDefinition() {
        require(anchor in setOf("deadline", "block", "occurrence", "none")) { "Unknown alert anchor" }
        require(kind == "normal") { "Use Ready to start for dependency alerts" }
        require(offsetMin in -525600..525600 && daysBefore in 0..3650) { "Invalid alert interval" }
        if (time != null) require(Regex("[0-2]\\d:[0-5]\\d").matches(time) && LocalTime.parse(time).hour < 24)
        if (zone != null) TimeZone.of(zone)
        require(blockId == null || anchor == "block")
        if (anchor == "none") {
            require(epochMillis != null && zone != null && time == null && daysBefore == 0 && offsetMin == 0) {
                "Choose a date, time and time zone"
            }
        } else {
            require(epochMillis == null && (offsetMin == 0 || daysBefore == 0 && time == null))
        }
    }

    /** Whole days are calendar offsets. Minute offsets and snoozes use elapsed time. */
    fun trigger(reference: Deadline?, localZone: TimeZone): Long? {
        if (anchor == "none") return epochMillis
        if (reference == null) return null
        val location = reference.zone?.let(TimeZone::of) ?: localZone
        val date = LocalDate.parse(reference.date).minus(daysBefore, DateTimeUnit.DAY)
        val clock = LocalTime.parse(time ?: reference.time ?: "09:00")
        val at = if (time == null && daysBefore == 0 && reference.epochMillis != null) reference.epochMillis
            else date.atTime(clock).toInstant(location).toEpochMilliseconds()
        return at + offsetMin * 60_000L
    }
}

@Serializable data class AlertDefaults(
    val timedMin: Int? = 0, val dateTime: String? = "09:00",
    val blockMin: Int? = 0, val allDayTime: String? = "09:00", val urgent: Boolean = true,
    val quiet: Boolean = false, val quietFrom: String = "22:00", val quietTo: String = "07:00",
    val banner: Boolean = true, val recurringMin: Int? = 0
) {
    fun isQuiet(at: Long, zone: TimeZone): Boolean {
        if (!quiet) return false
        val time = Instant.fromEpochMilliseconds(at).toLocalDateTime(zone).time.toString().take(5)
        return if (quietFrom < quietTo) time >= quietFrom && time < quietTo else time >= quietFrom || time < quietTo
    }
}

@Serializable @SerialName("saveAlert") data class SaveAlert(val id: String, val alert: Alert) : Command
@Serializable @SerialName("deleteAlert") data class DeleteAlert(val id: String, val alertId: String) : Command
@Serializable @SerialName("setReady") data class SetReady(val id: String, val enabled: Boolean) : Command
@Serializable @SerialName("alertDefaults") data class SetAlertDefaults(
    val timedMin: Int? = 0, val dateTime: String? = "09:00",
    val blockMin: Int? = 0, val allDayTime: String? = "09:00", val urgent: Boolean = true,
    val quiet: Boolean = false, val quietFrom: String = "22:00", val quietTo: String = "07:00",
    val banner: Boolean = true, val recurringMin: Int? = 0
) : Command {
    fun validated() : AlertDefaults {
        for (v in listOfNotNull(timedMin, blockMin, recurringMin)) require(v in -525600..525600)
        for (v in listOfNotNull(dateTime, allDayTime, quietFrom, quietTo)) {
            require(v.length == 5 && LocalTime.parse(v).hour in 0..23) { "Use HH:mm" }
        }
        require(!quiet || quietFrom != quietTo) { "Choose different quiet hours" }
        return AlertDefaults(timedMin, dateTime, blockMin, allDayTime, urgent, quiet, quietFrom, quietTo, banner, recurringMin)
    }
}

@Serializable data class Delivery(
    val ownerId: String, val occurrenceId: String, val alertId: String,
    val fireAt: Long, val title: String, val isPrivate: Boolean = false,
    val category: String = "task", val urgent: Boolean = false, val ready: Boolean = false,
    val silent: Boolean = false, val snoozed: Boolean = false
) {
    val key: String get() = "dl:$occurrenceId/$alertId"
    fun redacted() = if (isPrivate) copy(title = "Daylight reminder") else this
}

@Serializable data class SchedulingOperation(
    val target: String, val action: String, val createdAt: Long,
    val attempts: Int = 0, val lastError: String? = null
)

@Serializable data class AlertWork(
    val revision: Long = 0, val candidates: List<Delivery> = emptyList(),
    val reserved: Int = 0, val banner: Boolean = true, val hasAlerts: Boolean = false
)

@Serializable data class AlertChanges(
    val revision: Long, val remove: List<String>, val add: List<Delivery>,
    val scheduled: Int, val reserved: Int, val coverage: String?, val beyond: Map<String, List<String>>,
    val banner: Boolean, val hasAlerts: Boolean
)

private val reminderSuffix = Regex(
    """(?i)\s+remind\s+me\s+(?:at\s+(.+?)|(\d{1,6})\s+(min|minutes?|hours?|days?)\s+before)$"""
)

/** Remove the reminder first, before the date, duration and recurrence grammar. */
internal fun parseReminder(input: String, env: Environment, parseBase: (String) -> ParsedCapture): ParsedCapture? {
    val text = input.trim()
    val match = reminderSuffix.find(text) ?: return null
    val base = parseBase(text.take(match.range.first))
    if (base.title.isBlank()) return null
    val (clock, number, unit) = match.destructured
    val reminder = if (clock.isNotEmpty()) {
        val parsed = parseBase("Reminder at $clock")
        val deadline = parsed.deadline ?: return null
        if (parsed.title != "Reminder" || deadline.epochMillis == null) return null
        Alert(epochMillis = deadline.epochMillis, zone = deadline.zone ?: env.zone().id)
    } else {
        val count = number.toInt()
        val anchor = when { base.block != null -> "block"; base.deadline != null -> "deadline"; else -> return null }
        val timed = (base.block?.time ?: base.deadline?.time) != null
        when {
            unit.startsWith("day", true) && count <= 3650 -> Alert(anchor = anchor, daysBefore = count, time = if (timed) null else "09:00")
            !timed -> return null
            unit.startsWith("hour", true) && count <= 8760 -> Alert(anchor = anchor, offsetMin = -count * 60)
            unit.startsWith("min", true) && count <= 525600 -> Alert(anchor = anchor, offsetMin = -count)
            else -> return null
        }
    }
    return base.copy(alerts = listOf(reminder), phrase = listOfNotNull(base.phrase, match.value.trim()).joinToString(" "))
}
