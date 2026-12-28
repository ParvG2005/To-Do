package daylight.core

import kotlinx.datetime.*
import kotlinx.serialization.Serializable

/** What Today shows above the timeline. [current] is the work block running now, [next] the closest thing after it
 * today or tomorrow, and [missed] the unfinished work whose time has passed while its deadline has not. */
@Serializable data class TodayFocus(
    val current: PlanEvent? = null, val next: PlanEvent? = null, val missed: List<PlanEvent> = emptyList()
)

/** One thing that fell behind: a task, or one date of a repeating task. */
@Serializable data class CatchUpItem(val taskId: String, val occurrenceId: String? = null)

/** Moves everything in [items] to [date] as one change. Without a [time], today means "later today": work goes into
 * the free time left and a deadline becomes the end of the day; any other date keeps each item's own time. With a
 * [time], work starts then, one item after another. */
@Serializable data class CatchUp(val items: List<CatchUpItem>, val date: String, val time: String? = null)

private const val MINUTE = 60_000L

/** The millisecond work must end by: the time itself, or the end of a date without one. */
fun Deadline.closes(zone: TimeZone): Long =
    epochMillis ?: LocalDate.parse(date).shift(1).atStartOfDayIn(zone).toEpochMilliseconds()

/** When a block is over: its last minute, or the end of its last day. */
fun WorkBlock.ends(zone: TimeZone): Long = epochMillis?.plus(durationMin * MINUTE)
    ?: LocalDate.parse(date).shift(days).atStartOfDayIn(zone).toEpochMilliseconds()

/** A start for work that leaves room before [deadline]: the morning before it, else the next full hour, else as late
 * as still fits. Without a deadline it is the next full hour, or tomorrow morning when today is nearly over. */
fun suggestWork(deadline: Deadline?, minutes: Int, env: Environment): Deadline {
    val zone = env.zone()
    val now = env.now().toEpochMilliseconds()
    val today = env.today()
    val length = minutes * MINUTE
    fun morning(day: LocalDate) = day.atTime(9, 0).toInstant(zone).toEpochMilliseconds()
    fun start(at: Long): Deadline {
        val local = Instant.fromEpochMilliseconds(at).toLocalDateTime(zone)
        return Deadline(local.date.toString(), local.time.toString().take(5), zone.id, at)
    }
    val clock = env.now().toLocalDateTime(zone)
    val hour = now + (60 - clock.minute) * MINUTE - clock.second * 1000L - clock.nanosecond / 1_000_000
    val midnight = today.shift(1).atStartOfDayIn(zone).toEpochMilliseconds()
    val close = deadline?.resolved(zone)?.closes(zone)?.takeIf { it > now }
    val due = close?.let { deadline.localDate(zone) }
    val choices = buildList {
        if (due != null && due > today) add(morning(due.shift(-1)))
        if (hour + length <= midnight) add(hour)
        add(morning(if (due == null) today.shift(1) else due))
        if (close != null) add(close - length)
    }
    return start(choices.firstOrNull { it > now && (close == null || it + length <= close) } ?: hour)
}
