package daylight.store

import daylight.core.*
import kotlinx.serialization.Serializable
import kotlin.math.ln

@Serializable data class ListSuggestion(val id: String, val name: String)

/**
 * Likely destinations for filing a task, best first (at most [limit]).
 *
 * Each candidate list is described by the words of its name and of its tasks' titles (done tasks
 * included, deleted ones not). A list scores the rarity-weighted sum of the task title's words it
 * contains: a word found in 1 of N lists weighs ln(1 + N), a word found in every list ln(2). Ties go to
 * the list with more matching tasks, then to list order. The Inbox, the task's own list, archived and
 * deleted lists are never suggested; Private lists only while unlocked, and a locked Private task gets
 * no suggestions.
 */
internal fun State.suggestLists(taskId: String, unlocked: Boolean, limit: Int = 3): List<ListSuggestion> {
    val task = tasks[taskId]?.takeIf { it.deletedAt == null } ?: return emptyList()
    if (!unlocked && lists[task.listId]?.isPrivate == true) return emptyList()
    val wanted = normalizedWords(task.title).toSet()
    if (wanted.isEmpty()) return emptyList()
    val candidates = lists.values.filter { it.id != task.listId && it.deletedAt == null && !it.archived && (unlocked || !it.isPrivate) }
        .sortedBy { it.order }
    if (candidates.isEmpty()) return emptyList()
    val titles = tasks.values.filter { it.deletedAt == null && it.id != task.id }.groupBy { it.listId }
    val words = candidates.associate { list ->
        val perTask = titles[list.id].orEmpty().map { normalizedWords(it.title).toSet() }
        list.id to (normalizedWords(list.name).toSet() to perTask)
    }
    val frequency = mutableMapOf<String, Int>()
    for ((name, perTask) in words.values) for (w in wanted) if (w in name || perTask.any { w in it }) frequency[w] = (frequency[w] ?: 0) + 1
    val scored = candidates.mapNotNull { list ->
        val (name, perTask) = words.getValue(list.id)
        val hits = wanted.filter { w -> w in name || perTask.any { w in it } }
        if (hits.isEmpty()) return@mapNotNull null
        val score = hits.sumOf { ln(1.0 + candidates.size.toDouble() / frequency.getValue(it)) }
        Triple(list, score, perTask.count { title -> hits.any { it in title } })
    }
    return scored.sortedWith(compareByDescending<Triple<TaskList, Double, Int>> { it.second }.thenByDescending { it.third })
        .take(limit).map { ListSuggestion(it.first.id, it.first.name) }
}
