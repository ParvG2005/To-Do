package daylight.core

import kotlinx.serialization.Serializable
import kotlinx.datetime.*

@Serializable data class TrackOption(val id: String, val name: String)
@Serializable data class TrackField(
    val id: String, val name: String, val type: String, val required: Boolean = true,
    val unit: String = "", val displayUnit: String = unit, val options: List<TrackOption> = emptyList(),
    val hidden: Boolean = false, val role: String? = null, val formula: String? = null,
    val inputs: List<String> = emptyList(), val defaultValue: String? = null
)
@Serializable data class TrackGoal(
    val period: String, val target: Double, val fieldId: String? = null, val atMost: Boolean = false,
    val start: String? = null, val end: String? = null, val rangeId: String? = null
)
@Serializable data class GoalRevision(val since: String, val goal: TrackGoal?)
@Serializable data class Tracker(
    val id: String = "", val name: String, val fields: List<TrackField>, val starterKind: String? = null,
    val icon: String = "square.grid.2x2", val color: String = "moss", val isPrivate: Boolean = false,
    val checkIn: String = "auto", val goal: TrackGoal? = null, val repeatRule: RepeatRule? = null,
    val alerts: List<Alert> = emptyList(), val healthRead: Boolean = false, val healthWrite: Boolean = false,
    val archived: Boolean = false, val order: Int = 0, val deletedAt: Long? = null,
    val revisions: List<GoalRevision> = emptyList()
) {
    val quickField get() = fields.singleOrNull { it.required && !it.hidden && it.type != "derived" }
        ?.takeIf { it.type in setOf("count", "yesNo") }
    /** A one-tap log fits: a quick field, unless it is a count whose goal target is 100 or more (glasses, not
     * 8,000 steps). Same rule as the apps' "+1" chip; larger goals open the log sheet. */
    val oneTapLog get() = quickField != null && !(quickField?.type == "count" && (goal?.target ?: 0.0) >= 100)
}
@Serializable data class TrackValue(val fieldId: String, val value: String = "", val choices: List<String> = emptyList())
@Serializable data class EntryVersion(val at: Long, val zone: String, val day: String, val values: List<TrackValue>, val editedAt: Long)
@Serializable data class TrackEntry(
    val id: String, val trackerId: String, val at: Long, val zone: String, val day: String,
    val values: List<TrackValue>, val source: String = "manual", val sourceId: String? = null,
    val history: List<EntryVersion> = emptyList(), val deletedAt: Long? = null
) {
    fun value(fieldId: String) = values.firstOrNull { it.fieldId == fieldId }?.value
    fun version(now: Long) = EntryVersion(at, zone, day, values, now)
}
@Serializable data class TrackLink(val taskId: String, val trackerId: String, val values: List<TrackValue>)
@Serializable data class Excuse(val id: String, val start: String, val end: String, val trackerId: String? = null, val note: String = "")
@Serializable data class HealthSample(val sampleId: String, val start: Long, val end: Long, val value: String, val own: Boolean = false)
@Serializable data class CycleEstimate(
    val average: Int, val next: String, val earliest: String, val latest: String, val ovulation: String,
    val fertileStart: String, val fertileEnd: String
)
@Serializable data class Dose(val occurrenceId: String, val alertId: String, val time: String, val taken: Boolean?)
@Serializable data class TrackProgress(
    val trackerId: String, val due: Boolean = false, val todayCount: Int = 0, val total: Double = 0.0,
    val met: Boolean = false, val streak: Int = 0, val best: Int = 0, val missed: Int = 0, val completed: Int = 0,
    val start: String? = null, val end: String? = null, val cycle: CycleEstimate? = null,
    val doses: List<Dose> = emptyList(), val scheduled: Int = 0, val taken: Int = 0,
    /** The seven days of the current week, starting on the first weekday from settings. */
    val week: List<TrackDay> = emptyList()
)
/** One day of a tracker's week. [logged]: any entry that day. [met]: that day's goal was reached under the same
 * rules as the streak (an "at most" goal only counts once the day has ended); null when the goal in force that
 * day is not a daily goal. [excused]: the day is excused, so the streak neither counts nor breaks on it. */
@Serializable data class TrackDay(val day: String, val logged: Boolean, val met: Boolean?, val excused: Boolean = false)
@Serializable data class TrackData(
    val trackers: List<Tracker>, val entries: List<TrackEntry>, val links: List<TrackLink>,
    val excuses: List<Excuse>, val progress: List<TrackProgress>, val starters: List<Tracker>,
    val starterGroups: List<StarterGroup> = TrackStarters.groups
)
