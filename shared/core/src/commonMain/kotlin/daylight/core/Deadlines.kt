package daylight.core

import kotlinx.datetime.*
import kotlinx.serialization.Serializable

/** Within 24 hours for a deadline with a time, today or tomorrow for a date alone. An overdue one is no longer soon. */
fun Deadline.isDueSoon(now: Instant, zone: TimeZone): Boolean {
    if (isOverdue(now, zone)) return false
    val at = epochMillis ?: return localDate(zone) <= now.toLocalDateTime(zone).date.shift(1)
    return at <= now.toEpochMilliseconds() + 86_400_000L
}

/** Planned to end after [deadline]. Work without a time counts by its last day: it may still be done in time that day. */
fun WorkBlock.endsAfter(deadline: Deadline, zone: TimeZone): Boolean =
    if (time == null) LocalDate.parse(date).shift(days - 1) > deadline.localDate(zone) else ends(zone) > deadline.closes(zone)

/** Sets a deadline, or removes it when [deadline] is null. For a repeating task [scope] is "one", "future" or "all",
 * and [deadline] is the date picked for [occurrenceId]; the other dates get theirs at the same distance. */
@Serializable data class DeadlineChange(
    val id: String, val deadline: Deadline? = null, val occurrenceId: String? = null, val scope: String = "all"
)

/** The deadline of one task or one date of a repeating task, and what to say about it. [occurrenceId] is the date it
 * belongs to: open the editor on that one. */
@Serializable data class DeadlineState(
    val occurrenceId: String?, val deadline: Deadline?, val overdue: Boolean, val dueSoon: Boolean, val endsLate: Boolean
)
