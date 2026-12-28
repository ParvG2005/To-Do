package daylight.core

import kotlinx.serialization.Serializable

/** What to add from a template. Give [start] or [deadline], or neither to start today. [skip] lists the steps that
 * were unticked; their own steps go with them. [key] comes from the preview and is used once, so a double tap adds one
 * copy. [again] is true after the person agreed to add a second copy. */
@Serializable data class TemplateUse(
    val id: String, val start: String? = null, val deadline: String? = null, val listId: String? = null,
    val skip: List<String> = emptyList(), val key: String? = null, val again: Boolean = false
)

/** One row of the template library. [days] is how long it takes, 0 for a routine without
 * an end. [updated]: the built-in has a
 * newer version than the one this copy was changed from. [addedAt]: when it was last added, if that copy still exists. */
@Serializable data class TemplateEntry(
    val id: String, val name: String, val category: String, val summary: String, val icon: String,
    val tracker: String?, val steps: Int, val days: Int, val builtIn: Boolean, val customised: Boolean,
    val updated: Boolean, val byDeadline: Boolean, val isPrivate: Boolean, val addedAt: Long?
)
@Serializable data class TemplateShelf(val categories: List<TemplateCategory>, val templates: List<TemplateEntry>)

/** Existing timed work at the same time. Locked Private work has no title or id of its own. [times]: on how many days. */
@Serializable data class TemplateOverlap(val title: String, val taskId: String?, val start: Deadline, val times: Int)

/** One step with the dates it would get. [unlinked]: the unticked steps it no longer waits for. [past]: some of it
 * would already be over. [reminders]: for a repeating step, those of its next date. */
@Serializable data class TemplateStep(
    val id: String, val parentId: String?, val title: String, val notes: String, val priority: String, val tags: List<String>,
    val included: Boolean, val deadline: Deadline?, val blocks: List<WorkBlock>, val repeatRule: RepeatRule?,
    val waitsOn: List<String>, val unlinked: List<String>, val reminders: List<Long>, val past: Boolean,
    val overlaps: List<TemplateOverlap>
)
@Serializable data class TemplatePreview(
    val key: String, val id: String, val name: String, val start: String, val deadline: String, val byDeadline: Boolean,
    val listId: String?, val listName: String, val addedAt: Long?, val steps: List<TemplateStep>
)
