package daylight.core

import kotlinx.datetime.*
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

@Serializable data class WorkBlock(
    val id: String = "", val date: String, val time: String? = null, val zone: String? = null,
    val durationMin: Int = 30, val days: Int = 1, val epochMillis: Long? = null
) {
    fun start() = Deadline(date, time, zone, epochMillis)
    fun resolved(defaultZone: TimeZone): WorkBlock {
        require(durationMin in 1..525600 && days in 1..366) { "Enter how long it takes" }
        val start = start().resolved(defaultZone)
        return copy(zone = start.zone, epochMillis = start.epochMillis)
    }
}

@Serializable data class PauseRange(val start: String, val end: String? = null)
@Serializable data class RepeatRule(
    val frequency: String, val startDate: String, val interval: Int = 1, val weekdays: List<Int> = emptyList(),
    val monthDay: Int? = null, val nth: Int? = null, val times: List<String> = emptyList(),
    val until: String? = null, val count: Int? = null, val zone: String? = null, val pauses: List<PauseRange> = emptyList(), val skipWeekends: Boolean = false
) {
    fun validate() {
        require(frequency in setOf("daily", "weekly", "monthly", "yearly"))
        val first = LocalDate.parse(startDate)
        require(interval in 1..9999 && weekdays.all { it in 1..7 } && weekdays.distinct() == weekdays)
        require(monthDay == null || monthDay in 1..31)
        require(nth == null || (nth == -1 || nth in 1..5) && weekdays.size == 1 && monthDay == null)
        require(times.distinct() == times && times.all { it.length == 5 && LocalTime.parse(it).second == 0 })
        require(until == null || count == null)
        require(until == null || LocalDate.parse(until) >= first) { "The end date must be after the start date" }
        require(count == null || count > 0)
        zone?.let { TimeZone.of(it) }
        pauses.forEach { p ->
            val date = LocalDate.parse(p.start)
            require(p.end == null || LocalDate.parse(p.end) >= date)
        }
    }
    fun pausedOn(day: LocalDate) = pauses.any { LocalDate.parse(it.start) <= day && (it.end == null || LocalDate.parse(it.end) >= day) }
    fun sameSchedule(other: RepeatRule) = frequency == other.frequency && interval == other.interval &&
        weekdays.toSet() == other.weekdays.toSet() && times.toSet() == other.times.toSet() &&
        monthDay == other.monthDay && nth == other.nth && skipWeekends == other.skipWeekends
}

@Serializable data class RuleVersion(
    val rule: RepeatRule, val through: String, val blocks: List<WorkBlock>, val deadline: Deadline?
)
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class Occurrence(
    val id: String, val taskId: String, val original: Deadline, val start: Deadline,
    val deadline: Deadline? = null, val blocks: List<WorkBlock> = emptyList(),
    val status: String = "open", val completedSteps: List<String> = emptyList(),
    val completedAt: Long? = null, val overrideBlocked: Boolean = false,
    /** Where the person was when they finished it. */
    @EncodeDefault(NEVER) val completedZone: String? = null,
    /** When it was skipped or canceled. */
    @EncodeDefault(NEVER) val droppedAt: Long? = null,
    @EncodeDefault(NEVER) val blockMoves: List<BlockMove> = emptyList(),
    /** Changes to the date it stands on: how a repeat with neither a block nor a deadline was postponed. */
    @EncodeDefault(NEVER) val startMoves: List<DeadlineMove> = emptyList(),
    @EncodeDefault(NEVER) val deadlineMoves: List<DeadlineMove> = emptyList(),
    /** A deadline set again after it was removed. */
    @EncodeDefault(NEVER) val otherDeadlineMoves: List<DeadlineMove> = emptyList()
) {
    /** Every change to the deadline of this date after the first, oldest first. */
    val deadlineHistory: List<DeadlineMove> get() = (deadlineMoves + otherDeadlineMoves).sortedBy { it.at }
    val active get() = status == "open" || status == "postponed"
    val visible get() = status != "canceled" && status != "skipped"

    /** Moves this one date and logs what changed, the same way a one-off task does. */
    fun moved(start: Deadline = this.start, deadline: Deadline? = this.deadline, blocks: List<WorkBlock> = this.blocks, at: Long) =
        copy(start = start, deadline = deadline, blocks = blocks, blockMoves = blockMoves.logged(this.blocks, blocks, at),
            startMoves = if (start == this.start) startMoves else (startMoves + DeadlineMove(at, this.start, start)).trimmed(),
            deadlineMoves = if (deadline == this.deadline || this.deadline == null) deadlineMoves
                else (deadlineMoves + DeadlineMove(at, this.deadline, deadline)).trimmed(),
            otherDeadlineMoves = if (deadline == null || this.deadline != null) otherDeadlineMoves
                else otherDeadlineMoves.setAgain(deadlineHistory, deadline, at))

    fun withStatus(status: String, at: Long) = copy(status = status, droppedAt = when (status) {
        this.status -> droppedAt
        "skipped", "canceled" -> at
        else -> null
    })
}

@Serializable data class SavedRange(
    val id: String, val name: String, val start: String? = null, val end: String? = null,
    val rollingDays: Int? = null, val listId: String? = null, val tag: String? = null, val order: Int = 0
) {
    fun dates(today: LocalDate): Pair<LocalDate, LocalDate> {
        if (rollingDays != null) {
            require(rollingDays in 2..92 && start == null && end == null)
            return today to today.plus(rollingDays - 1, DateTimeUnit.DAY)
        }
        val first = LocalDate.parse(requireNotNull(start))
        val last = LocalDate.parse(requireNotNull(end))
        require(first.daysUntil(last) in 1..91) { "Pick a range of 2 to 92 days." }
        return first to last
    }
}

@Serializable data class PlanEvent(
    val taskId: String, val occurrenceId: String?, val kind: String, val block: WorkBlock?,
    val start: Deadline, val minutes: Int, val overlap: Boolean, val done: Boolean,
    val blockedBy: List<String>, val missed: Int, val status: String,
    /** A locked Private task: drawn as an untitled segment; taskId is "private" and no identity is exposed (01, DESIGN). */
    val locked: Boolean = false,
    /** For a timed block: the part of the block that falls on this day, as epoch milliseconds [start, end).
     * A block that crosses midnight appears on each day it touches; [start] and [block] keep the whole block,
     * while [minutes] and this segment describe only this day's part. Null for deadlines, occurrences and all-day blocks. */
    val segmentStart: Long? = null, val segmentEnd: Long? = null,
    /** On a deadline: it is near. On a block: the work ends after its deadline. Never set on finished or locked work. */
    val dueSoon: Boolean = false, val endsLate: Boolean = false
)
@Serializable data class DayPlan(
    val date: String, val minutes: Int, val capacity: Int, val recurringMinutes: Int, val commitments: Int,
    val completed: Int, val deadlines: Int, val privateCount: Int, val events: List<PlanEvent>,
    /** Things due on this day: every deadline (timed or not) plus each date-only occurrence of a series that has
     * neither a deadline nor a block. [deadlines] counts deadlines only. */
    val due: Int = 0,
    /** Capacity is explicitly 0 for this weekday (for example a shop that closes on Mondays). */
    val closed: Boolean = false,
    /** False when this weekday has no capacity: say "Capacity not set" and compare [minutes] with nothing. */
    val capacitySet: Boolean = true
)
@Serializable data class Plan(
    val days: List<DayPlan>, val minutes: Int, val capacity: Int, val recurringMinutes: Int, val commitments: Int,
    val completed: Int, val deadlines: Int, val taskCount: Int, val unscheduled: List<String>, val overdue: List<PlanEvent>,
    /** Distinct locked tasks across the range and unscheduled tray, with no task identities. */
    val privateCount: Int = 0,
    /** Sum of [DayPlan.due] across the range. */
    val due: Int = 0
)

fun LocalDate.weekday() = (dayOfWeek.ordinal + 1) % 7 + 1
fun LocalDate.shift(days: Int) = plus(days, DateTimeUnit.DAY)
