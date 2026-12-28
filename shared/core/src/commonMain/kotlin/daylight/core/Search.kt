package daylight.core

import kotlinx.datetime.*
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/** What to look for. Everything given must fit. [listId] is a list or "inbox"; [status] is "open", "done", "ready"
 * (neither it nor a task it is in waits on anything), "blocked", "overdue" or "unplanned" (no date at all). Dates are
 * [start] to [end], either may be left out, or the next [days] with today; a repeating task answers for its next open
 * date. [minutes] asks what fits in the time there is: ready tasks only. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class SearchFilter(
    @EncodeDefault(NEVER) val query: String = "", @EncodeDefault(NEVER) val listId: String? = null, @EncodeDefault(NEVER) val tag: String? = null,
    @EncodeDefault(NEVER) val priority: String? = null, @EncodeDefault(NEVER) val status: String? = null,
    @EncodeDefault(NEVER) val start: String? = null, @EncodeDefault(NEVER) val end: String? = null, @EncodeDefault(NEVER) val days: Int? = null,
    @EncodeDefault(NEVER) val estimated: Boolean? = null, @EncodeDefault(NEVER) val minutes: Int? = null
) {
    /** Only words, so lists, tags, templates and trackers can answer too. */
    val onlyWords get() = this == SearchFilter(query)
    val isEmpty get() = onlyWords && query.isBlank()

    fun validate() {
        require(status in setOf(null, "open", "done", "ready", "blocked", "overdue", "unplanned"))
        require(priority in setOf(null, "none", "low", "medium", "high"))
        require(minutes == null || minutes in 1..1440) { "Enter up to 24 hours." }
        require(days == null || days in 1..366 && start == null && end == null) { "Choose dates or a number of days, not both." }
        val first = start?.let(LocalDate::parse)
        val last = end?.let(LocalDate::parse)
        require(first == null || last == null || first <= last) { "Choose an end date after the start date." }
    }

    companion object { const val INBOX = "inbox" }
}

/** A task that was found. [parents] is the way to it, outermost first. [where] is the first of "title", "notes",
 * "links" and "tags" that has one of the words; null without words. */
@Serializable data class SearchHit(val id: String, val parents: List<String>, val where: String?)

/** [unestimated] is only for a filter with minutes: ready tasks that nobody said the length of. */
@Serializable data class SearchResults(
    val tasks: List<SearchHit>, val unestimated: List<SearchHit> = emptyList(), val lists: List<String> = emptyList(),
    val tags: List<String> = emptyList(), val templates: List<TemplateEntry> = emptyList(), val trackers: List<String> = emptyList()
)

/** A saved filter. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class SmartList(
    val id: String, val name: String, val filter: SearchFilter, @EncodeDefault(NEVER) val pinned: Boolean = false
) {
    fun validate() {
        require(id.isNotBlank() && name.isNotBlank())
        filter.validate()
        require(!filter.isEmpty)
    }
}
/** Without an [id] a new one, which needs a [name] and a [filter]. With one, what is left out stays as it is. */
@Serializable data class SmartListInput(val id: String? = null, val name: String? = null, val filter: SearchFilter? = null)
/** [count] is the number of tasks in it now, without locked Private ones. */
@Serializable data class SmartListView(val id: String, val name: String, val filter: SearchFilter, val pinned: Boolean, val count: Int)

/** Something opened from Search: [kind] is "task", "list", "tag", "template" or "tracker"; a tag's id is its name. */
@Serializable data class RecentItem(val kind: String, val id: String, val query: String = "")
@Serializable data class RecentView(val kind: String, val id: String, val query: String, val name: String)

/** Changes several tasks as one undo step. What is left out stays as it is. */
@Serializable data class TaskEdits(
    val ids: List<String>, val priority: String? = null, val addTags: List<String> = emptyList(), val removeTags: List<String> = emptyList()
)

/** Moves tasks "before" or "after" [target], "into" it as its last steps, or "out" of the task they are in, to just
 * after it. "out" needs no target. */
@Serializable data class StepMove(val ids: List<String>, val where: String, val target: String? = null)

/** A project from top to bottom. [path] is the way to it, outermost first; [hidden] counts the rows left out because
 * they are done. */
@Serializable data class ProjectView(val id: String, val path: List<TaskName>, val rows: List<ProjectRow>, val hidden: Int)
@Serializable data class TaskName(val id: String, val title: String)
/** [depth] is 1 for a step of the project itself. [steps] are the ones right below it, done or not. */
@Serializable data class ProjectRow(val id: String, val parentId: String, val depth: Int, val steps: Int, val done: Boolean)

private const val ACCENTED = "àáâãäåāăąçćčďđèéêëēęěğìíîïīłñńňòóôõöøōőŕřśşšţťùúûüūůűýÿžźż"
private const val PLAIN = "aaaaaaaaacccddeeeeeeegiiiiilnnnoooooooorrsssttuuuuuuuyyzzz"

/** Text as it is compared: without case and accents, so "cafe" finds "Café". */
fun folded(text: String): String = buildString {
    for (c in text.lowercase()) if (c !in '\u0300'..'\u036F') append(ACCENTED.indexOf(c).let { if (it < 0) c else PLAIN[it] })
}
