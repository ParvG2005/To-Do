package daylight.core

import kotlinx.datetime.*
import kotlinx.serialization.Serializable

/** The part of each day that suggestions and "later today" may use. Off while it is null. */
@Serializable data class WorkHours(val start: String, val end: String) {
    fun validate() {
        for (time in listOf(start, end)) require(time.length == 5) { "Choose both a start and an end time." }
        require(LocalTime.parse(start) < LocalTime.parse(end)) { "Choose an end time after the start time." }
    }
    fun opens(day: LocalDate, zone: TimeZone) = day.atTime(LocalTime.parse(start)).toInstant(zone).toEpochMilliseconds()
    fun closes(day: LocalDate, zone: TimeZone) = day.atTime(LocalTime.parse(end)).toInstant(zone).toEpochMilliseconds()
}

/** Where a block is being dragged. No [blockId] is new work for the task; no time in [start] is work for the whole day.
 * A repeating task needs the [occurrenceId] of the date that moves. */
@Serializable data class MoveRequest(
    val taskId: String, val start: Deadline, val durationMin: Int? = null, val blockId: String? = null, val occurrenceId: String? = null
)

/** What would happen if the block were dropped now. [block] is ready to save. [overlaps] and [DayLoad.over] are separate
 * facts: two things at one time, and a day that is too full. [endsLate]: it would end after the deadline. */
@Serializable data class MovePreview(val block: WorkBlock, val overlaps: List<Overlap>, val days: List<DayLoad>, val endsLate: Boolean)

/** Work at the same time. Locked Private work is only "Busy", with no ids. */
@Serializable data class Overlap(
    val title: String, val taskId: String?, val occurrenceId: String?, val start: Deadline, val minutes: Int, val locked: Boolean
)

/** Planned minutes of one affected day. [capacity] is null when that weekday has none set; a [closed] day has 0.
 * [over] is how far [after] goes past the capacity, and stays 0 on a day that is closed or has none set. */
@Serializable data class DayLoad(val date: String, val before: Int, val after: Int, val capacity: Int?, val closed: Boolean, val over: Int)

private fun quarter(minutes: Int) = (minutes + 7) / 15 * 15

/** The nearest quarter hour, on the next day from 23:53 on. */
fun Deadline.snapped(zone: TimeZone): Deadline {
    val clock = LocalTime.parse(time ?: return Deadline(date))
    val minutes = quarter(clock.hour * 60 + clock.minute)
    val day = LocalDate.parse(date).shift(minutes / 1440)
    return Deadline(day.toString(), LocalTime(minutes % 1440 / 60, minutes % 60).toString().take(5)).validStart(this.zone?.let(TimeZone::of) ?: zone)
}

fun snappedLength(minutes: Int) = quarter(minutes).coerceIn(15, 525600)
