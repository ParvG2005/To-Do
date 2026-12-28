package daylight.store

import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.*
import kotlinx.serialization.json.encodeToJsonElement

/** The first day from which every change was recorded, or "" when that is all of them. */
private const val SINCE = "historySince"

/** {"ok","progress"}: a [ProgressView] for a [ProgressRequest]. It reads the whole library once; call it off the main
 * thread and keep the answer until the next change, the next minute, or a lock. */
fun DaylightStore.progress(request: String): String = answer {
    val wanted = codec.decodeFromString<ProgressRequest>(request)
    val state = projectionState()
    val since = db.profileQueries.read(SINCE).executeAsOneOrNull()?.takeIf { it.isNotEmpty() }?.let(LocalDate::parse)
    val view = state.review(env, isUnlocked, since).progress(wanted, state.visibleGoals(isUnlocked).filter { it.pinned && !it.archived })
    DaylightStore.Saved(more = mapOf("progress" to codec.encodeToJsonElement(view)))
}

/** Remembers from when the history can be trusted: once for a library, and again for one that is restored. */
internal fun DaylightDatabase.markHistory(state: State, env: Environment, again: Boolean = false) {
    if (again || profileQueries.read(SINCE).executeAsOneOrNull() == null) profileQueries.write(SINCE, state.historySince(env))
}

/** Work from before changes were recorded looks as if it had always been where it is now. The first change that was
 * recorded shows when that ended; its own day may have started without. */
private fun State.historySince(env: Environment): String {
    if (tasks.isEmpty()) return ""
    val zone = env.zone()
    val changes = tasks.values.flatMap { task -> task.blockMoves.map { it.at } + task.earlierRules.map { it.at } +
        task.otherDeadlineMoves.map { it.at } + task.history.filter { it.zone != null }.map { it.at } } +
        exceptions.values.flatMap { occ -> occ.blockMoves.map { it.at } + occ.startMoves.map { it.at } +
            listOfNotNull(occ.droppedAt, occ.completedAt.takeIf { occ.completedZone != null }) }
    val first = changes.minOrNull()?.let { Instant.fromEpochMilliseconds(it).toLocalDateTime(zone).date }
    val capacity = preferences.capacityChanges.firstOrNull()?.since?.let(LocalDate::parse)
    return listOfNotNull(first, capacity, env.today()).min().shift(1).toString()
}
