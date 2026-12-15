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
    val doses: List<Dose> = emptyList(), val scheduled: Int = 0, val taken: Int = 0
)
@Serializable data class TrackData(
    val trackers: List<Tracker>, val entries: List<TrackEntry>, val links: List<TrackLink>,
    val excuses: List<Excuse>, val progress: List<TrackProgress>, val starters: List<Tracker>
)
