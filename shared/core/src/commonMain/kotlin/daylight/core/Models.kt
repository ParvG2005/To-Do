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

/** [zone] is where the person was, so the day it counts for stays the same after they travel. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class Completion(val at: Long, val done: Boolean, val overrideBlocked: Boolean = false,
    @EncodeDefault(NEVER) val zone: String? = null)

/** History fields are left out of the record while empty, so a library saved by an older build is not rewritten. */
@OptIn(ExperimentalSerializationApi::class)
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
    /** When the date [nextOccurrenceId] starts, also after only that date was moved. */
    @EncodeDefault(NEVER) val nextStart: Deadline? = null,
    val missed: Int = 0, val createdAt: Long = 0,
    val alerts: List<Alert> = emptyList(), val readyToStart: Boolean = false,
    val deadlineMoves: List<DeadlineMove> = emptyList(),
    /** The changes [deadlineMoves] leaves out, because slips are counted from it: a deadline set again after it was
     * removed and, on a repeating task, one changed for several dates. */
    @EncodeDefault(NEVER) val otherDeadlineMoves: List<DeadlineMove> = emptyList(),
    /** Every change to where the work was planned. For a repeating task these are changes to the whole series. */
    @EncodeDefault(NEVER) val blockMoves: List<BlockMove> = emptyList(),
    /** What the series was each time "All" replaced it. */
    @EncodeDefault(NEVER) val earlierRules: List<EarlierRule> = emptyList(),
    /** The template this task was made from. */
    @EncodeDefault(NEVER) val sourceTemplate: String? = null,
    /** How long the person thinks it takes. Without it the length of the planned work stands in. */
    @EncodeDefault(NEVER) val estimateMin: Int? = null,
    /** Worked out when the task is read, like [warning]: its deadline is near, or its work is planned past it. */
    @EncodeDefault(NEVER) val dueSoon: Boolean = false, @EncodeDefault(NEVER) val endsLate: Boolean = false
) {
    val slips: List<DeadlineMove> get() = deadlineMoves.filter { it.isSlip }

    /** Every change to the deadline after the first, oldest first. */
    val deadlineHistory: List<DeadlineMove> get() = (deadlineMoves + otherDeadlineMoves).sortedBy { it.at }

    /** Sets the deadline and, when a one-off task's existing deadline changes, logs the move. A first deadline
     *  is not a move, one set again after it was removed is only in [deadlineHistory], and repeating tasks keep their own per-occurrence history. The log keeps the first move
     *  (the original goal) and the latest 19. */
    fun moveDeadline(to: Deadline?, at: Long): Task =
        if (to == deadline || repeatRule != null) copy(deadline = to)
        else if (deadline == null) copy(deadline = to, otherDeadlineMoves = otherDeadlineMoves.setAgain(deadlineHistory, to, at))
        else copy(deadline = to, deadlineMoves = (deadlineMoves + DeadlineMove(at, deadline, to)).trimmed())

    /** Replaces the work blocks and logs each one that was added, moved, resized or removed. */
    fun moveBlocks(to: List<WorkBlock>, at: Long): Task = copy(blocks = to, blockMoves = blockMoves.logged(blocks, to, at))

    fun mark(value: Boolean, at: Long, overrideBlocked: Boolean = false, zone: String? = null) = if (value == done) this
        else copy(done = value, history = history + Completion(at, value, overrideBlocked, zone))
}

// Keep the first change, which holds the original plan, and the latest 19.
fun <T> List<T>.trimmed() = if (size <= 20) this else listOf(first()) + takeLast(19)

/** Adds the deadline [to] that follows a removal. With no [history] it is the first one, which is not a change. */
internal fun List<DeadlineMove>.setAgain(history: List<DeadlineMove>, to: Deadline?, at: Long) =
    if (history.isEmpty()) this else (this + DeadlineMove(at, null, to)).trimmed()

/** One change to a work block: when it happened, and the block before and after (null = added or removed). */
@Serializable data class BlockMove(val at: Long, val from: WorkBlock?, val to: WorkBlock?) {
    /** The same work starting later. Without a time on both sides only the day tells. */
    val isLater: Boolean get() = from != null && to != null &&
        if (from.epochMillis != null && to.epochMillis != null) to.epochMillis > from.epochMillis else to.date > from.date
}

internal fun List<BlockMove>.logged(from: List<WorkBlock>, to: List<WorkBlock>, at: Long): List<BlockMove> {
    val old = from.associateBy { it.id }
    val new = to.associateBy { it.id }
    return (this + (old.keys + new.keys).filter { old[it] != new[it] }.map { BlockMove(at, old[it], new[it]) }).trimmed()
}

/** A series as it was before [at]: the dates it produced can still be worked out from this. */
@Serializable data class EarlierRule(
    val at: Long, val rule: RepeatRule, val blocks: List<WorkBlock>, val deadline: Deadline?, val versions: List<RuleVersion>
)

/** One change to a deadline: when it happened, and the deadline before and after (null = cleared). On a repeating task
 * [scope] is "future" or "all", and the deadlines are those of the date it was changed on. */
@Serializable data class DeadlineMove(val at: Long, val from: Deadline?, val to: Deadline?, @EncodeDefault(NEVER) val scope: String? = null) {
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

/** Planned minutes per weekday before and after a change that took effect on [since]; null is a day without a value. */
@Serializable data class CapacityChange(val since: String, val from: List<Int?>, val to: List<Int?>)

@OptIn(ExperimentalSerializationApi::class)
@Serializable data class Preferences(
    val appearance: String = "system", val firstWeekday: Int = 0, val timeFormat: String = "system", val lockDelay: Int = 0,
    val capacity: List<Int> = listOf(120,360,360,360,360,360,120), val pauseLearning: Boolean = false,
    val alertDefaults: AlertDefaults = AlertDefaults(),
    @EncodeDefault(NEVER) val capacityChanges: List<CapacityChange> = emptyList(),
    /** Weekdays (1 is Sunday) that have no capacity. Their number in [capacity] is only the last one used. */
    @EncodeDefault(NEVER) val noCapacity: List<Int> = emptyList(),
    @EncodeDefault(NEVER) val workHours: WorkHours? = null,
    /** In the order the person keeps them. A snapshot leaves them out: read them with goals(). */
    @EncodeDefault(NEVER) val goals: List<Goal> = emptyList(),
    /** In the order the person keeps them. A snapshot leaves them out: read them with smartLists(). */
    @EncodeDefault(NEVER) val smartLists: List<SmartList> = emptyList(),
    /** By tracker. A snapshot leaves them out: read them with quickLogs(). */
    @EncodeDefault(NEVER) val trackerChoices: Map<String, TrackerChoices> = emptyMap(),
    /** Read it with appPreferences(), which fills in the defaults. */
    @EncodeDefault(NEVER) val screen: ScreenPreferences = ScreenPreferences()
) {
    val capacities: List<Int?> get() = capacity.mapIndexed { i, minutes -> minutes.takeIf { i + 1 !in noCapacity } }

    /** Changes the planned minutes from [today] on. Several changes on one day count as one. */
    fun withCapacity(value: List<Int?>, today: String): Preferences {
        if (value == capacities) return this
        val from = capacityChanges.lastOrNull()?.takeIf { it.since == today }?.from ?: capacities
        val earlier = capacityChanges.filter { it.since != today }
        return copy(capacity = value.mapIndexed { i, minutes -> minutes ?: capacity[i] },
            noCapacity = value.indices.filter { value[it] == null }.map { it + 1 }, capacityChanges = if (from == value) earlier else earlier + CapacityChange(today, from, value))
    }
}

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
