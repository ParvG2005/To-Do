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
    var preferences = Preferences()

    init {
        for ((key, value) in rows) {
            val id = key.substringAfter(':')
            when (key.substringBefore(':')) {
                "task" -> tasks[id] = codec.decodeFromString(value)
                "list" -> lists[id] = codec.decodeFromString(value)
                "template" -> templates[id] = codec.decodeFromString(value)
                "preset" -> presets[id] = codec.decodeFromString(value)
                "edge" -> edges[id] = codec.decodeFromString(value)
                "settings" -> preferences = codec.decodeFromString(value)
            }
        }
    }

    fun records() = buildMap {
        tasks.forEach { (id, value) -> put("task:$id", codec.encodeToString(value)) }
        lists.forEach { (id, value) -> put("list:$id", codec.encodeToString(value)) }
        templates.forEach { (id, value) -> put("template:$id", codec.encodeToString(value)) }
        presets.forEach { (id, value) -> put("preset:$id", codec.encodeToString(value)) }
        edges.forEach { (id, value) -> put("edge:$id", codec.encodeToString(value)) }
        if (preferences != Preferences()) put("settings", codec.encodeToString(preferences))
    }

    fun availablePresets(): List<Preset> =
        (builtInPresets + presets.values).associateBy { normalizedWords(it.name).joinToString(" ") }.values.filter {
            it.listId == null || lists[it.listId]?.let { l -> !l.archived && !l.isPrivate && l.deletedAt == null } == true
        }.sortedBy { it.name.lowercase() }

    fun snapshot(env: Environment, unlocked: Boolean, canUndo: Boolean, canRedo: Boolean): Snapshot {
        val hidden = if (unlocked) emptySet() else lists.values.filter { it.isPrivate }.map { it.id }.toSet()
        var privateCount = 0
        val today = env.today()
        val zone = env.zone()
        val visible = tasks.values.mapNotNull { task ->
            if (task.listId !in hidden) task else {
                if (!task.done && lists[task.listId]?.archived == false && task.deletedAt == null &&
                    task.deadline?.localDate(zone)?.let { it <= today } == true) privateCount++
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
            availablePresets(), preferences, canUndo, canRedo, privateCount, unlocked,
            edges.values.filter { it.from in visibleIds && it.to in visibleIds }
        )
    }
}
