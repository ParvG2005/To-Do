package daylight.core

import kotlinx.serialization.Serializable

/** What the detailed sheet saves: one task, or one of its [steps]. Fields shared with quick capture mean the same here.
 *
 * [waitsOn] and [holdsUp] name other tasks by id, or a task in this same request by its [key]. An alert on one of
 * several [blocks] names it by the id the sheet gave that block; saving replaces both. A step is filed with its task,
 * so it has no list, parent or suggestion of its own. */
@Serializable data class DetailedTask(
    val title: String, val listId: String? = null, val parentId: String? = null, val notes: String = "",
    val links: List<String> = emptyList(), val tags: List<String> = emptyList(), val priority: String = "none",
    val deadline: Deadline? = null, val blocks: List<WorkBlock> = emptyList(), val repeatRule: RepeatRule? = null,
    /** Null adds the usual reminders; an empty list is a choice of none. */
    val alerts: List<Alert>? = null,
    val waitsOn: List<String> = emptyList(), val holdsUp: List<String> = emptyList(), val tracker: TrackerChoice? = null,
    val steps: List<DetailedTask> = emptyList(), val key: String? = null,
    val suggestionId: String? = null, val prerequisites: List<String> = emptyList()
) {
    fun command(parentId: String?) = CreateTask(title, listId, parentId, notes, links, tags, priority, deadline,
        repeatRule = repeatRule, suggestionId = suggestionId, prerequisites = prerequisites, alerts = alerts)
}

/** The tracker a task logs to when it is done, and what it logs. */
@Serializable data class TrackerChoice(val trackerId: String, val values: List<TrackValue> = emptyList())
