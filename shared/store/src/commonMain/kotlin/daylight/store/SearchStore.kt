package daylight.store

import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/* Search for the apps, and what can be done with its results. Saves answer like [DaylightStore.execute]. */

/** {"ok","results"}: the [SearchResults] of a [SearchFilter]. An empty filter finds nothing. */
fun DaylightStore.search(filter: String): String = answer {
    val wanted = codec.decodeFromString<SearchFilter>(filter)
    wanted.validate()
    val state = projectionState()
    DaylightStore.Saved(more = mapOf("results" to codec.encodeToJsonElement(Search(state, env, isUnlocked).results(wanted))))
}

/** Changes several tasks as one undo step: see [TaskEdits]. */
fun DaylightStore.editTasks(edits: String): String = respond {
    val wanted = codec.decodeFromString<TaskEdits>(edits)
    edit("editTasks") { it.editTasks(wanted); DaylightStore.Saved() }
}

/** Moves tasks in, out of, or beside another one: see [StepMove]. */
fun DaylightStore.moveSteps(move: String): String = respond {
    val wanted = codec.decodeFromString<StepMove>(move)
    edit("moveTasks") { it.moveSteps(wanted); DaylightStore.Saved() }
}

/** {"ok","project"}: a [ProjectView] of any task. With [hideDone], a finished step is left out with everything in it. */
fun DaylightStore.project(id: String, hideDone: Boolean): String = answer {
    val state = projectionState()
    val root = Editor(state, env, isUnlocked).task(id)
    val tree = Tree(state.tasks)
    val planner = state.planner(env)
    val rows = mutableListOf<ProjectRow>()
    // Not recursive, so a very deep project is safe.
    val waiting = ArrayDeque(tree.childrenOf(root.id).map { it to 1 })
    while (waiting.isNotEmpty()) {
        val (step, depth) = waiting.removeFirst()
        val steps = tree.childrenOf(step.id)
        val done = planner.project(step).done
        if (!done || !hideDone) {
            rows += ProjectRow(step.id, step.parentId!!, depth, steps.size, done)
            waiting.addAll(0, steps.map { it to depth + 1 })
        }
    }
    val path = tree.ancestors(root.id).map(state.tasks::getValue).map { TaskName(it.id, it.title) }.toList().asReversed()
    DaylightStore.Saved(more = mapOf("project" to codec.encodeToJsonElement(ProjectView(root.id, path, rows, tree.branch(root.id).size - 1 - rows.size))))
}

/** Finds things in one reading of the library. What is locked, archived or deleted is not in it at all. */
internal class Search(private val state: State, private val env: Environment, private val unlocked: Boolean) {
    private val zone = env.zone()
    private val lists = state.lists.values.filter { !it.archived && it.deletedAt == null && (unlocked || !it.isPrivate) }.sortedBy { it.order }
    private val open = lists.mapTo(hashSetOf<String?>(null)) { it.id }
    private val tasks = state.tasks.values.filter { it.deletedAt == null && it.listId in open }
    private val planner = state.planner(env)
    private val shown = hashMapOf<String, Task>()
    private fun shown(task: Task) = shown.getOrPut(task.id) { planner.project(task) }
    private fun words(query: String) = folded(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
    private fun parents(task: Task) = generateSequence(state.tasks[task.parentId]) { state.tasks[it.parentId] }

    /** A step can't be started while the task it belongs to waits. */
    private fun waits(task: Task) = shown(task).blockedBy.isNotEmpty() || parents(task).any { shown(it).blockedBy.isNotEmpty() }

    /** What the person said, or the length of the planned work. A block for the whole day has no length. */
    private fun estimate(task: Task) = task.estimateMin ?: shown(task).blocks.filter { it.time != null }.sumOf { it.durationMin }.takeIf { it > 0 }

    private fun SearchFilter.holds(task: Task): Boolean {
        if (listId != null && listId != (task.listId ?: SearchFilter.INBOX)) return false
        if (tag != null && task.tags.none { it.equals(tag, true) } || priority != null && task.priority != priority) return false
        val fits = when (if (minutes != null && status == null) "ready" else status) {
            null -> true
            "open" -> !shown(task).done
            "done" -> shown(task).done
            "ready" -> !shown(task).done && !waits(task)
            "blocked" -> !shown(task).done && waits(task)
            "overdue" -> shown(task).let { !it.done && it.deadline?.isOverdue(env.now(), zone) == true }
            else -> shown(task).let { !it.done && it.deadline == null && it.blocks.isEmpty() && it.repeatRule == null }
        }
        if (!fits || estimated != null && estimated != (estimate(task) != null)) return false
        // Time that is free now is for work that can start, whatever else was asked.
        if (minutes != null && (shown(task).done || waits(task))) return false
        val first = if (days != null) env.today() else start?.let(LocalDate::parse)
        val last = if (days != null) env.today().shift(days!! - 1) else end?.let(LocalDate::parse)
        return first == null && last == null || shown(task).days().any { (first == null || it.endInclusive >= first) && (last == null || it.start <= last) }
    }

    private fun Task.days(): List<ClosedRange<LocalDate>> {
        val planned = blocks.map { b ->
            val begin = b.start().localDate(zone)
            begin..(if (b.time == null) begin.shift(b.days - 1) else maxOf(begin, Instant.fromEpochMilliseconds(b.epochMillis!! + b.durationMin * 60_000L - 1).toLocalDateTime(zone).date))
        } + listOfNotNull(deadline?.localDate(zone)?.let { it..it })
        return planned.ifEmpty { listOfNotNull(planner.next(state.tasks.getValue(id)).first?.start?.localDate(zone)?.let { it..it }) }
    }

    private class Found(val task: Task, val rank: Int, val where: String?)

    /** Null when a word is nowhere in it. */
    private fun find(task: Task, words: List<String>, query: String): Found? {
        if (words.isEmpty()) return Found(task, 0, null)
        val title = folded(task.title)
        if (words.all { it in title }) return Found(task, if (title.startsWith(query)) 0 else 1, "title")
        val parts = listOf("title" to title, "notes" to folded(task.notes), "links" to folded(task.links.joinToString("\n")), "tags" to folded(task.tags.joinToString("\n")))
        if (words.any { word -> parts.none { word in it.second } }) return null
        return Found(task, 2, parts.first { part -> words.any { it in part.second } }.first)
    }

    /** Best match first, then open before done, then as the lists show them, each task with its steps after it. With
     * minutes, the second list has what nobody said the length of. */
    fun tasks(filter: SearchFilter): Pair<List<SearchHit>, List<SearchHit>> {
        if (filter.isEmpty) return emptyList<SearchHit>() to emptyList()
        val words = words(filter.query)
        val found = tasks.mapNotNull { find(it, words, words.joinToString(" ")) }.filter { filter.holds(it.task) }
        val places = lists.withIndex().associate { it.value.id to it.index + 1 }
        val order = found.associate { f -> f.task.id to (listOf(places[f.task.listId] ?: 0) + (listOf(f.task) + parents(f.task)).map { it.order }.asReversed()) }
        val sorted = found.sortedWith(compareBy<Found>({ it.rank }, { shown(it.task).done }).then { a, b ->
            val x = order.getValue(a.task.id); val y = order.getValue(b.task.id)
            x.zip(y).firstOrNull { it.first != it.second }?.let { it.first.compareTo(it.second) } ?: (x.size - y.size)
        }.thenBy { it.task.id })
        fun hit(f: Found) = SearchHit(f.task.id, parents(f.task).map { it.id }.toList().asReversed(), f.where)
        val minutes = filter.minutes ?: return sorted.map(::hit) to emptyList()
        val (known, unknown) = sorted.partition { estimate(it.task) != null }
        // A task with steps to do is worked on through them, so it is not missing an estimate.
        val busy = tasks.filter { !shown(it).done }.mapTo(hashSetOf()) { it.parentId }
        return known.filter { estimate(it.task)!! <= minutes }.map(::hit) to unknown.filter { it.task.id !in busy }.map(::hit)
    }

    fun results(filter: SearchFilter): SearchResults {
        val (tasks, unestimated) = tasks(filter)
        if (!filter.onlyWords || filter.isEmpty) return SearchResults(tasks, unestimated)
        val words = words(filter.query)
        fun named(name: String) = folded(name).let { text -> words.all { it in text } }
        return SearchResults(tasks, unestimated, lists.filter { named(it.name) }.map { it.id }, tags().filter(::named),
            TemplateEditor(state, env, unlocked, Editor(state, env, unlocked)).shelf(filter.query, null).templates,
            trackers().filter { named(it.name) }.map { it.id })
    }

    private fun tags() = tasks.flatMap { it.tags }.distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
    private fun trackers() = state.trackers.values.filter { !it.archived && it.deletedAt == null && (unlocked || !it.isPrivate) }

    /** What a recent item is called now. Null when it can't be shown to anyone who picks up the phone: it is gone,
     * archived or Private, also while that is unlocked. */
    fun name(item: RecentItem): String? = when (item.kind) {
        "task" -> tasks.find { it.id == item.id }?.takeIf { state.lists[it.listId]?.isPrivate != true }?.title
        "list" -> lists.find { it.id == item.id }?.takeIf { !it.isPrivate }?.name
        "tag" -> tasks.filter { state.lists[it.listId]?.isPrivate != true }.flatMap { it.tags }.find { it.equals(item.id, true) }
        "template" -> (state.templates[item.id] ?: TemplateLibrary.find(item.id)?.template)?.takeIf { t ->
            t.privateListId == null && t.tasks.none { state.lists[it.listId]?.isPrivate == true } }?.name
        "tracker" -> trackers().find { it.id == item.id }?.takeIf { !it.isPrivate }?.name
        else -> throw IllegalArgumentException()
    }
}

// Recent items stay on this phone: no undo, and in no backup.

private const val RECENT = "recent"
private const val KEEP = 10
private fun DaylightDatabase.recent(): List<RecentItem> = profileQueries.read(RECENT).executeAsOneOrNull()?.let { codec.decodeFromString(it) } ?: emptyList()
internal fun DaylightDatabase.forgetRecent() = profileQueries.remove(RECENT)

/** {"ok","recent"}: up to ten [RecentView]s, the latest first. Only what can still be shown. */
fun DaylightStore.recentSearches(): String = answer {
    val items = db.recent()
    val search = if (items.isEmpty()) null else Search(projectionState(), env, isUnlocked)
    DaylightStore.Saved(more = mapOf("recent" to codec.encodeToJsonElement(items.mapNotNull { item ->
        search!!.name(item)?.let { RecentView(item.kind, item.id, item.query, it) } }.take(KEEP))))
}

/** Remembers a [RecentItem] that was opened from Search. "saved" is false when it is Private or gone; then neither it nor
 * the words that found it are kept. */
fun DaylightStore.rememberSearch(item: String): String = respond {
    val wanted = codec.decodeFromString<RecentItem>(item)
    val public = Search(State(readRows()), env, isUnlocked).name(wanted) != null
    if (public) db.profileQueries.write(RECENT, codec.encodeToString((listOf(wanted.copy(query = wanted.query.trim())) +
        db.recent().filterNot { it.kind == wanted.kind && it.id == wanted.id }).take(KEEP)))
    DaylightStore.Saved(more = mapOf("saved" to JsonPrimitive(public)))
}

fun DaylightStore.clearRecentSearches(): String = respond { db.forgetRecent(); DaylightStore.Saved() }
