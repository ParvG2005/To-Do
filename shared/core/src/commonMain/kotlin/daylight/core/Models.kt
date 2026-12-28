package daylight.core

import kotlinx.datetime.*
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.ExperimentalSerializationApi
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

@Serializable data class Completion(val at: Long, val done: Boolean, val overrideBlocked: Boolean = false)

@Serializable data class Task(
    val id: String, val title: String, val notes: String = "", val links: List<String> = emptyList(),
    val tags: List<String> = emptyList(), val priority: String = "none", val listId: String? = null,
    val parentId: String? = null, val order: Int = 0, val deadline: Deadline? = null,
    val done: Boolean = false, val completed: Int = 0, val total: Int = 1,
    val history: List<Completion> = emptyList(), val deletedAt: Long? = null,
    val trashRoot: Boolean = false, val deletedBy: String? = null,
    val blocks: List<WorkBlock> = emptyList(), val repeatRule: RepeatRule? = null,
    val versions: List<RuleVersion> = emptyList(), val blockedBy: List<String> = emptyList(),
    val reopenedPrerequisite: Boolean = false, val warning: Boolean = false, val nextOccurrenceId: String? = null,
    val missed: Int = 0, val createdAt: Long = 0,
    val alerts: List<Alert> = emptyList(), val readyToStart: Boolean = false,
    val deadlineMoves: List<DeadlineMove> = emptyList()
) {
    /** Sets the deadline and, when a one-off task's existing deadline changes, logs the move. A first deadline
     *  is not a move, and repeating tasks keep their own per-occurrence history. The log keeps the first move
     *  (the original goal) and the latest 19. */
    val slips: List<DeadlineMove> get() = deadlineMoves.filter { it.isSlip }

    fun moveDeadline(to: Deadline?, at: Long): Task =
        if (to == deadline || deadline == null || repeatRule != null) copy(deadline = to)
        else copy(deadline = to, deadlineMoves = (deadlineMoves + DeadlineMove(at, deadline, to)).trimmed())

    // Keep the first move, which holds the original goal, and the latest 19.
    private fun List<DeadlineMove>.trimmed() = if (size <= 20) this else listOf(first()) + takeLast(19)

    fun mark(value: Boolean, at: Long, overrideBlocked: Boolean = false) = if (value == done) this
        else copy(done = value, history = history + Completion(at, value, overrideBlocked))
}

/** One change to a one-off task's deadline: when it happened, and the deadline before and after (null = cleared). */
@Serializable data class DeadlineMove(val at: Long, val from: Deadline?, val to: Deadline?) {
    /** Pushed later or dropped. Pulling a deadline earlier is not slipping. An untimed date counts as end of day. */
    val isSlip: Boolean get() = from != null && (to == null || later(to, from))

    private fun later(a: Deadline, b: Deadline): Boolean {
        val x = a.epochMillis
        val y = b.epochMillis
        // Two timed deadlines compare as instants, so a zone change can't fake a slip.
        // An untimed date counts as the end of that day.
        return if (x != null && y != null) x > y else a.date + (a.time ?: "24:00") > b.date + (b.time ?: "24:00")
    }
}

@Serializable data class Dependency(val from: String, val to: String, val createdAt: Long = 0)
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class Template(
    val id: String, val name: String, val tasks: List<Task>, val dependencies: List<Dependency>,
    val anchor: String, val privateListId: String? = null,
    val lastUsedAt: Long? = null,
    // Left out of the saved text while empty, so templates from before these fields keep their exact text.
    @EncodeDefault(NEVER) val summary: String? = null, @EncodeDefault(NEVER) val icon: String? = null,
    /** The kind of a [TrackStarters] tracker that goes well with this template. */
    @EncodeDefault(NEVER) val tracker: String? = null,
    /** Only on a built-in: the version it is, or the one the person's own copy was changed from. */
    @EncodeDefault(NEVER) val version: Int? = null
)
@Serializable data class TemplateSummary(
    val id: String, val name: String, val count: Int,
    val lastUsedAt: Long? = null, val sections: List<String> = emptyList()
)

@Serializable data class Preferences(
    val appearance: String = "system", val firstWeekday: Int = 0, val timeFormat: String = "system", val lockDelay: Int = 0,
    val capacity: List<Int> = listOf(120,360,360,360,360,360,120), val pauseLearning: Boolean = false,
    val alertDefaults: AlertDefaults = AlertDefaults()
)

@Serializable data class Preset(
    val id: String, val name: String, val listId: String? = null, val tags: List<String> = emptyList(),
    val priority: String = "none", val steps: List<String> = emptyList(), val source: String = "built-in",
    val durationMin: Int? = null, val timeOfDay: String? = null, val weekdays: List<Int> = emptyList(),
    val repeatRule: RepeatRule? = null, val prerequisites: List<String> = emptyList(),
    val seen: Int = 0, val accepted: Int = 0, val dismissed: Int = 0, val pinned: Boolean = false,
    val muted: Boolean = false, val lastUsedAt: Long? = null, val block: WorkBlock? = null, val deadline: Deadline? = null,
    val alerts: List<Alert> = emptyList(),
    val trackerLink: TrackLink? = null
)

@Serializable data class Snapshot(
    val lists: List<TaskList>, val tasks: List<Task>, val templates: List<TemplateSummary>,
    val presets: List<Preset>, val settings: Preferences, val canUndo: Boolean, val canRedo: Boolean,
    val privateCount: Int, val unlocked: Boolean, val dependencies: List<Dependency>,
    val ranges: List<SavedRange> = emptyList(), val memory: List<Preset> = emptyList(),
    val tracking: TrackData? = null
)

val builtInPresets = listOf(
    Preset("gym", "Gym", tags = listOf("health"), durationMin = 60, timeOfDay = "07:00"),
    Preset("pay bills", "Pay bills", tags = listOf("money"), priority = "medium"),
    Preset("laundry", "Laundry", tags = listOf("home"), steps = listOf("Wash", "Dry", "Fold")),
    Preset("dentist", "Dentist", tags = listOf("health"), priority = "medium",
        alerts = listOf(Alert(anchor = "deadline", daysBefore = 1, time = "09:00"))),
    Preset("water plants", "Water plants", tags = listOf("home")),
    Preset("groceries", "Groceries", tags = listOf("errands")),
    Preset("weekly review", "Weekly review", tags = listOf("planning"), durationMin = 30, timeOfDay = "16:00", weekdays = listOf(6)),
    Preset("packing", "Packing", tags = listOf("travel"), steps = listOf("Clothes", "Chargers", "Documents", "Toiletries"))
)

fun matchesPreset(name: String, query: String): Boolean {
    val words = normalizedWords(query)
    if (words.isEmpty()) return false
    var i = 0
    for (token in normalizedWords(name)) if (token.startsWith(words[i]) && ++i == words.size) return true
    return false
}
