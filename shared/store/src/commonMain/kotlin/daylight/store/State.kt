package daylight.store

import daylight.core.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.Serializable

@Serializable internal data class Change(val key: String, val before: String?, val after: String?)
@Serializable internal data class Journal(val changes: List<Change>, val privateAccess: Boolean)

/** Working copy scoped to a single SQL transaction. Only changed rows enter the journal. */
internal class State(rows: Map<String, String>) {
    val tasks = linkedMapOf<String, Task>()
    val lists = linkedMapOf<String, TaskList>()
    val templates = linkedMapOf<String, Template>()
    val presets = linkedMapOf<String, Preset>()
    val edges = linkedMapOf<String, Dependency>()
    val ranges = linkedMapOf<String, SavedRange>()
    val exceptions = linkedMapOf<String, Occurrence>()
    val memory = linkedMapOf<String, MemoryRecord>()
    val forgotten = mutableSetOf<String>()
    val trackers = linkedMapOf<String, Tracker>()
    val trackEntries = linkedMapOf<String, TrackEntry>()
    val trackLinks = linkedMapOf<String, TrackLink>()
    val excuses = linkedMapOf<String, Excuse>()
    val focusTimes = linkedMapOf<String, FocusTime>()
    var preferences = Preferences()
    fun planner(env: Environment, tasks: Map<String, Task> = this.tasks, exceptions: Map<String, Occurrence> = this.exceptions) =
        PlanningEngine(tasks, lists, edges.values, exceptions, env, preferences)

    init {
        for ((key, value) in rows) {
            val id = key.substringAfter(':')
            when (key.substringBefore(':')) {
                "task" -> tasks[id] = codec.decodeFromString(value)
                "list" -> lists[id] = codec.decodeFromString(value)
                "template" -> templates[id] = codec.decodeFromString(value)
                "preset" -> presets[id] = codec.decodeFromString(value)
                "edge" -> edges[id] = codec.decodeFromString(value)
                "range" -> ranges[id] = codec.decodeFromString(value)
                "occurrence" -> exceptions[id] = codec.decodeFromString(value)
                "memory" -> memory[id] = codec.decodeFromString(value)
                "forgotten" -> forgotten.add(id)
                "tracker" -> trackers[id] = codec.decodeFromString(value)
                "entry" -> trackEntries[id] = codec.decodeFromString(value)
                "trackLink" -> trackLinks[id] = codec.decodeFromString(value)
                "excuse" -> excuses[id] = codec.decodeFromString(value)
                "focus" -> focusTimes[id] = codec.decodeFromString(value)
                "settings" -> preferences = codec.decodeFromString(value)
            }
        }
    }

    fun records() = buildMap {
        excuses.forEach { (id, value) -> put("excuse:$id", codec.encodeToString(value)) }
        trackLinks.forEach { (id, value) -> put("trackLink:$id", codec.encodeToString(value)) }
        trackEntries.forEach { (id, value) -> put("entry:$id", codec.encodeToString(value)) }
        trackers.forEach { (id, value) -> put("tracker:$id", codec.encodeToString(value)) }
        tasks.forEach { (id, value) -> put("task:$id", codec.encodeToString(value)) }
        lists.forEach { (id, value) -> put("list:$id", codec.encodeToString(value)) }
        templates.forEach { (id, value) -> put("template:$id", codec.encodeToString(value)) }
        presets.forEach { (id, value) -> put("preset:$id", codec.encodeToString(value)) }
        edges.forEach { (id, value) -> put("edge:$id", codec.encodeToString(value)) }
        ranges.forEach { (id, value) -> put("range:$id", codec.encodeToString(value)) }
        exceptions.forEach { (id, value) -> put("occurrence:$id", codec.encodeToString(value)) }
        memory.forEach { (id, value) -> put("memory:$id", codec.encodeToString(value)) }
        forgotten.forEach { put("forgotten:$it", "true") }
        focusTimes.forEach { (id, value) -> put("focus:$id", codec.encodeToString(value)) }
        if (preferences != Preferences()) put("settings", codec.encodeToString(preferences))
    }

    fun availablePresets(): List<Preset> =
        (builtInPresets + presets.values).map { it.copy(trackerLink = safeLink(it.trackerLink)) }.associateBy { normalizedWords(it.name).joinToString(" ") }.values.filter {
            it.listId == null || lists[it.listId]?.let { l -> !l.archived && !l.isPrivate && l.deletedAt == null } == true
        }.sortedBy { it.name.lowercase() }

    /** A public task can come from a Private template; the link says so only while unlocked. */
    fun withoutPrivateSource(task: Task) =
        if (templates[task.sourceTemplate]?.privateListId == null) task else task.copy(sourceTemplate = null)

    fun snapshot(env: Environment, unlocked: Boolean, canUndo: Boolean, canRedo: Boolean): Snapshot {
        val hidden = if (unlocked) emptySet() else lists.values.filter { it.isPrivate }.map { it.id }.toSet()
        val planning = planner(env)
        val today = env.today()
        val privateCount = if (hidden.isEmpty()) 0 else planning.plan(today, today, null, null, false).days.single().privateCount
        val visible = tasks.values.mapNotNull { task ->
            if (task.listId !in hidden) planning.project(if (unlocked) task else withoutPrivateSource(task)) else {
                if (task.trashRoot) Task(task.id, "Private task", listId = task.listId,
                    deletedAt = task.deletedAt, trashRoot = true) else null
            }
        }
        val visibleIds = visible.filter { it.deletedAt == null }.map { it.id }.toSet()
        return Snapshot(
            lists.values.sortedBy { it.order }.map {
                if (it.id in hidden && it.deletedAt != null) it.copy(name = "Private list", icon = "lock", color = "") else it
            }, visible.sortedBy { it.order },
            templates.values.filter { it.privateListId == null || unlocked }.map { template ->
                val parentIds = template.tasks.mapNotNull { it.parentId }.toSet()
                val root = template.tasks.first().id
                val sections = template.tasks.filter { it.parentId == root && it.id in parentIds }
                    .sortedBy { it.order }.map { it.title }
                TemplateSummary(template.id, template.name, template.tasks.size, template.lastUsedAt, sections)
            },
            availablePresets(), preferences.copy(goals = emptyList(), smartLists = emptyList(), trackerChoices = emptyMap()), canUndo, canRedo, privateCount, unlocked,
            edges.values.filter { (it.from in visibleIds || it.to in visibleIds) &&
                tasks[it.from]?.deletedAt == null && tasks[it.to]?.deletedAt == null },
            ranges.values.filter { it.listId !in hidden }.sortedBy { it.order }, memoryItems(env).map { it.value },
            tracking = trackingData(env, unlocked, visibleIds)
        )
    }
}
