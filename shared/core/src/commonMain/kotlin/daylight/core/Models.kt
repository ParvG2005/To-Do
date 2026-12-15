package daylight.core

import kotlinx.datetime.*
import kotlinx.serialization.Serializable

@Serializable
data class Deadline(
    val date: String, val time: String? = null, val zone: String? = null, val epochMillis: Long? = null
) {
    fun resolved(defaultZone: TimeZone): Deadline {
        val day = LocalDate.parse(date)
        if (time == null) return Deadline(day.toString())
        require(time.length == 5) { "Time must be HH:mm" }
        val location = zone?.let(TimeZone::of) ?: defaultZone
        val instant = day.atTime(LocalTime.parse(time)).toInstant(location)
        return copy(zone = location.id, epochMillis = instant.toEpochMilliseconds())
    }

    fun isOverdue(now: Instant, zone: TimeZone): Boolean =
        epochMillis?.let { it <= now.toEpochMilliseconds() } ?: (date < now.toLocalDateTime(zone).date.toString())

    fun localDate(zone: TimeZone) = epochMillis?.let { Instant.fromEpochMilliseconds(it).toLocalDateTime(zone).date }
        ?: LocalDate.parse(date)
}

@Serializable data class TaskList(
    val id: String, val name: String, val color: String, val icon: String,
    val isPrivate: Boolean = false, val archived: Boolean = false,
    val deletedAt: Long? = null, val order: Int = 0
)

@Serializable data class Completion(val at: Long, val done: Boolean)

@Serializable data class Task(
    val id: String, val title: String, val notes: String = "", val links: List<String> = emptyList(),
    val tags: List<String> = emptyList(), val priority: String = "none", val listId: String? = null,
    val parentId: String? = null, val order: Int = 0, val deadline: Deadline? = null,
    val done: Boolean = false, val completed: Int = 0, val total: Int = 1,
    val history: List<Completion> = emptyList(), val deletedAt: Long? = null,
    val trashRoot: Boolean = false, val deletedBy: String? = null
) {
    fun mark(value: Boolean, at: Long) = if (value == done) this
        else copy(done = value, history = history + Completion(at, value))
}

@Serializable data class Dependency(val from: String, val to: String, val createdAt: Long = 0)
@Serializable data class Template(
    val id: String, val name: String, val tasks: List<Task>, val dependencies: List<Dependency>,
    val anchor: String, val privateListId: String? = null,
    val lastUsedAt: Long? = null
)
@Serializable data class TemplateSummary(
    val id: String, val name: String, val count: Int,
    val lastUsedAt: Long? = null, val sections: List<String> = emptyList()
)

@Serializable data class Preferences(
    val appearance: String = "system", val firstWeekday: Int = 0, val timeFormat: String = "system", val lockDelay: Int = 0
)

@Serializable data class Preset(
    val id: String, val name: String, val listId: String? = null, val tags: List<String> = emptyList(),
    val priority: String = "none", val steps: List<String> = emptyList(), val source: String = "built-in"
)

@Serializable data class Snapshot(
    val lists: List<TaskList>, val tasks: List<Task>, val templates: List<TemplateSummary>,
    val presets: List<Preset>, val settings: Preferences, val canUndo: Boolean, val canRedo: Boolean,
    val privateCount: Int, val unlocked: Boolean, val dependencies: List<Dependency>
)

val builtInPresets = listOf(
    Preset("gym", "Gym", tags = listOf("health")),
    Preset("pay bills", "Pay bills", tags = listOf("money"), priority = "medium"),
    Preset("laundry", "Laundry", tags = listOf("home"), steps = listOf("Wash", "Dry", "Fold")),
    Preset("dentist", "Dentist", tags = listOf("health"), priority = "medium"),
    Preset("water plants", "Water plants", tags = listOf("home")),
    Preset("groceries", "Groceries", tags = listOf("errands")),
    Preset("weekly review", "Weekly review", tags = listOf("planning")),
    Preset("packing", "Packing", tags = listOf("travel"), steps = listOf("Clothes", "Chargers", "Documents", "Toiletries"))
)

fun matchesPreset(name: String, query: String): Boolean {
    val words = normalizedWords(query)
    if (words.isEmpty()) return false
    var i = 0
    for (token in normalizedWords(name)) if (token.startsWith(words[i]) && ++i == words.size) return true
    return false
}
