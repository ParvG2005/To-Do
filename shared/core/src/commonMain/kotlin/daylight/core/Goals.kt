package daylight.core

import kotlinx.datetime.*
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/** What a goal asks for. [listId], [tag] and [priority] narrow what counts; all empty is everything. For "deadlines"
 * [target] is a percentage, for "planned" it is minutes, and "overload" allows at most that many days over their capacity. [start] and [end] are only for the "custom" period. */
@Serializable data class GoalRule(
    val target: Double, val period: String, val atMost: Boolean = false,
    val listId: String? = null, val tag: String? = null, val priority: String? = null,
    val start: String? = null, val end: String? = null
) {
    fun validate(metric: String) {
        require(period in setOf("day", "week", "month", "custom")) { "Choose a day, a week, a month or your own dates." }
        require(target.isFinite() && (target > 0 || atMost && target == 0.0)) { "Enter a target above 0." }
        require(priority in setOf(null, "none", "low", "medium", "high"))
        require(tag == null || tag.isNotBlank())
        if (metric == "overload") require(atMost && listId == null && tag == null && priority == null) { "Choose the most days that may be too full, for all your work." }
        if (metric == "deadlines") require(!atMost && target <= 100) { "Enter a percentage from 1 to 100." }
        if (period == "custom") {
            val first = LocalDate.parse(requireNotNull(start) { "Choose a start and an end date." })
            require(first.daysUntil(LocalDate.parse(requireNotNull(end) { "Choose a start and an end date." })) in 0..365) {
                "Choose dates up to a year apart, with the end after the start." }
        } else require(start == null && end == null)
    }
}

/** [rule] as it applied from [since] on, until the next version. */
@Serializable data class GoalVersion(val since: String, val rule: GoalRule)

/** A goal as it is stored. A "tracker" goal has no [versions]: its target and their history stay on the tracker. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class Goal(
    val id: String, val metric: String, @EncodeDefault(NEVER) val trackerId: String? = null,
    val versions: List<GoalVersion> = emptyList(), @EncodeDefault(NEVER) val pinned: Boolean = false,
    @EncodeDefault(NEVER) val pauses: List<PauseRange> = emptyList(), @EncodeDefault(NEVER) val archived: Boolean = false
) {
    val paused get() = pauses.any { it.end == null }
    fun validate() {
        require(id.isNotBlank() && metric in metrics)
        require((metric == "tracker") == (trackerId != null) && (metric == "tracker") == versions.isEmpty())
        versions.forEach { LocalDate.parse(it.since); it.rule.validate(metric) }
        pauses.forEach { range -> val from = LocalDate.parse(range.start); range.end?.let { require(LocalDate.parse(it) >= from) } }
    }

    companion object { val metrics = setOf("finish", "deadlines", "tracker", "planned", "overload") }
}

/** What the goal builder saves. No [id] makes a new goal. A "tracker" goal takes the goal its tracker already has when
 * [target] is left out, and otherwise changes that one; without a [fieldId] it keeps counting what it did. */
@Serializable data class GoalInput(
    val id: String? = null, val metric: String, val target: Double? = null, val period: String? = null, val atMost: Boolean = false,
    val listId: String? = null, val tag: String? = null, val priority: String? = null, val start: String? = null, val end: String? = null,
    val trackerId: String? = null, val fieldId: String? = null
)

/** How one period went. [percent] is [value] out of [outOf], and null when there is nothing to divide by or a
 * percentage would mislead. [onTarget] is where it stands now; [met] is settled: reached, or kept to the end. Both are
 * null while there is nothing to judge: no target that day, paused, excused, or nothing was due.
 * [ids] are the items counted (dates for "overload"), [open] what is left to choose from. */
@Serializable data class GoalResult(
    val start: String, val end: String, val running: Boolean, val value: Double, val target: Double?, val atMost: Boolean,
    val percent: Int?, val outOf: Double?, val met: Boolean?, val onTarget: Boolean?,
    val ids: List<String> = emptyList(), val open: List<String> = emptyList()
)

/** The period before, up to the same point when [partial]. [nothing]: there is nothing to compare with. [difference]
 * is in the unit of the value, or in percentage [points]. [better] is null when nothing changed. */
@Serializable data class GoalComparison(
    val start: String, val end: String, val partial: Boolean, val nothing: Boolean, val value: Double, val percent: Int?, val outOf: Double?,
    val difference: Double, val points: Int?, val better: Boolean?, val ids: List<String> = emptyList()
)

/** A goal as it is now, how it is going, and apart from that how it compares. */
@Serializable data class GoalView(
    val id: String, val metric: String, val target: Double?, val period: String, val atMost: Boolean,
    val listId: String?, val tag: String?, val priority: String?, val start: String?, val end: String?,
    val trackerId: String?, val fieldId: String?, val pinned: Boolean, val paused: Boolean, val archived: Boolean,
    val result: GoalResult, val compared: GoalComparison?
)
