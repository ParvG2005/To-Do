package daylight.core

import kotlinx.serialization.Serializable

/** The days My progress is about. "day", "week" and "month" are the ones that hold [date], or today; "custom" is
 * [start] to [end]. [against] is "previous", "lastWeek" (a day against the same weekday), or "custom" with its own
 * dates. [listId], [tag] and [priority] narrow what counts. */
@Serializable data class ProgressRequest(
    val period: String = "day", val date: String? = null, val start: String? = null, val end: String? = null,
    val against: String = "previous", val againstStart: String? = null, val againstEnd: String? = null,
    val listId: String? = null, val tag: String? = null, val priority: String? = null
)

/** Every list below holds the ids of its items, so a number is the size of its list and can open it. An id is a task's,
 * or a date's of a repeating task ("task@date"). Locked Private work is in none of them. */
@Serializable data class ProgressView(
    val period: String, val current: PeriodProgress, val earlier: PeriodProgress, val changes: List<ProgressChange>,
    /** Both sides cover as many days. When they don't, show the daily rates of [changes] beside the totals. */
    val sameLength: Boolean,
    /** False: say "Not enough data yet" where a trend would be. */
    val enoughData: Boolean,
    /** Only when the period holds today. */
    val now: ProgressNow?,
    /** The pinned goals, for the period of each that holds the day asked for. */
    val goals: List<GoalView>,
    /** Tasks named above that are in Recently Deleted now. */
    val deleted: List<String>,
    /** How the focus time compares: like one of [changes], with "focus" as its name. */
    val focus: ProgressChange? = null
)

/** [start] to [end], counted up to now, or up to the same point when it is compared with a period that still runs. */
@Serializable data class PeriodProgress(
    val start: String, val end: String,
    /** Part of it only: it still runs, or is held against one that does. */
    val partial: Boolean,
    /** Days that had begun. */
    val length: Int,
    /** Some of these days are from before changes were recorded: say "based on current dates". */
    val approximate: Boolean,
    /** Planned when one of the days so far began, and of those what was done by the end. */
    val planned: List<String>, val done: List<String>, val percent: Int?,
    /** Planned for the days still to come. */
    val ahead: List<String>,
    /** Given a day only after that day had begun. */
    val added: List<String>,
    /** Everything finished, planned or not. */
    val finished: List<String>,
    /** On one of the days, past or to come, and still to do. */
    val remaining: List<String>,
    /** By the deadline as it is now, for deadlines on these days that were met or have passed. */
    val onTime: List<String>, val late: List<String>, val onTimePercent: Int?,
    /** Finished without a deadline: neither on time nor late. */
    val noDeadline: List<String>,
    val postponed: List<String>, val postponedOften: List<String>, val carriedOver: List<String>, val missed: List<String>, val skipped: List<String>,
    /** Planned minutes of the days so far, of the days to come, and of locked Private work in both. */
    val minutes: Int, val minutesAhead: Int, val privateMinutes: Int, val privateCount: Int,
    /** Dates with more planned than their capacity, and up to three with the most planned. */
    val overloaded: List<String>, val busiest: List<String>,
    val conflicts: List<Conflict>,
    /** The same two tasks at the same time on two days or more. */
    val repeatedConflicts: List<Conflict>,
    val byList: List<ProgressShare>, val byPriority: List<ProgressShare>, val days: List<DayProgress>,
    /** Focus time: minutes measured by sessions that were finished, and on what. Never part of the planned [minutes]. */
    val focusMinutes: Int = 0, val focused: List<String> = emptyList()
)

/** One day, by the same rules as [PeriodProgress]. On a day to come [planned] is what stands there now. */
@Serializable data class DayProgress(
    val date: String, val approximate: Boolean, val planned: List<String>, val done: List<String>, val percent: Int?, val added: List<String>,
    val finished: List<String>, val postponed: List<String>, val carriedOver: List<String>, val missed: List<String>, val skipped: List<String>,
    /** Planned minutes that match the filters, of locked Private work, and of everything on that day. */
    val minutes: Int, val privateMinutes: Int, val privateCount: Int, val load: Int,
    /** As it was that day. Null: none set. [over] stays 0 on a [closed] day and without a capacity. */
    val capacity: Int?, val closed: Boolean, val over: Int,
    /** For a day from today on with [over]: the next day the extra work fits on. */
    val room: RoomDay?,
    /** Measured by focus sessions, apart from the planned [minutes]. */
    val focusMinutes: Int = 0
)

@Serializable data class RoomDay(val date: String, val free: Int)

/** Two items planned at the same time. [dates] has every day it happened. */
@Serializable data class Conflict(val first: String, val second: String, val dates: List<String>)

/** What one list or priority had: [key] is a list's id, null for no list, or a priority. */
@Serializable data class ProgressShare(val key: String?, val minutes: Int, val planned: List<String>, val done: List<String>)

/** [what] is "planned", "finished", "done" or "onTime" (percentages, so the change is in [points]), "postponed", "carriedOver", "missed",
 * "minutes" or "overloaded". [nothing]: one side has nothing to compare. The rates are per day. [better] is null when nothing changed or
 * neither way is better. */
@Serializable data class ProgressChange(
    val what: String, val now: Int, val before: Int, val difference: Int, val points: Int?, val nothing: Boolean,
    val nowPerDay: Double, val beforePerDay: Double, val better: Boolean?
)

/** Today as it stands: what is overdue on Today, deadlines in the next seven days, and what yesterday left over. */
@Serializable data class ProgressNow(val overdue: List<String>, val coming: List<String>, val carriedOver: List<String>)
