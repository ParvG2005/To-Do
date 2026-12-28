package daylight.store

import daylight.core.*
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/* Goals for the apps. They save like a command but are not one, because every command is part of the assistant's
 * trained schema. Each save is one undo step and answers like [DaylightStore.execute]. */

private const val PINS = 3

internal fun State.review(env: Environment, unlocked: Boolean, since: LocalDate? = null) = Review(ReviewLibrary(tasks, lists, exceptions,
    trackers, trackEntries.values, excuses.values, preferences, { trackWindow(it, env.today()) }, since, focusTimes.values), env, unlocked)

/** Whether a goal is about something Private. */
internal fun State.isPrivate(goal: Goal) = trackers[goal.trackerId]?.isPrivate == true || goal.versions.any { lists[it.rule.listId]?.isPrivate == true }

/** The goals that can be shown: not those of locked Private, nor of a list or tracker in Recently Deleted. */
internal fun State.visibleGoals(unlocked: Boolean): List<Goal> {
    var pins = 0
    return preferences.goals.filter { goal -> (unlocked || !isPrivate(goal)) && trackers[goal.trackerId]?.deletedAt == null &&
        lists[goal.versions.lastOrNull()?.rule?.listId]?.deletedAt == null
    }.map { if (it.pinned && ++pins > PINS) it.copy(pinned = false) else it }
}

/** {"ok","goals"}: every [GoalView] in the person's order, for the periods that hold [date], or today. */
fun DaylightStore.goals(date: String?): String = answer {
    val day = date?.let(LocalDate::parse) ?: env.today()
    val state = projectionState()
    DaylightStore.Saved(more = mapOf("goals" to codec.encodeToJsonElement(state.review(env, isUnlocked).goals(state.visibleGoals(isUnlocked), day))))
}

/** Adds or changes a goal from a [GoalInput]. A new target counts from today; earlier periods keep theirs. */
fun DaylightStore.saveGoal(goal: String): String = respond {
    val input = codec.decodeFromString<GoalInput>(goal)
    edit("saveGoal") { DaylightStore.Saved(it.saveGoal(input)) }
}

/** While it is paused, and for any period that ends paused, a goal is neither met nor missed. */
fun DaylightStore.pauseGoal(id: String, paused: Boolean): String = respond { change(id) { goal ->
    val today = env.today()
    when {
        goal.paused == paused -> goal
        paused -> goal.copy(pauses = goal.pauses + PauseRange(today.toString()))
        else -> goal.copy(pauses = goal.pauses.mapNotNull {
            if (it.end != null) it else if (it.start == today.toString()) null else it.copy(end = today.shift(-1).toString())
        })
    }
} }

fun DaylightStore.archiveGoal(id: String, archived: Boolean): String = respond { change(id) { it.copy(archived = archived, pinned = it.pinned && !archived) } }

/** Pins a goal to the top of My progress, up to three. */
fun DaylightStore.pinGoal(id: String, pinned: Boolean): String = respond { change(id) { goal ->
    require(!pinned || !goal.archived) { "Bring this goal back before pinning it." }
    require(!pinned || goal.pinned || State(readRows()).visibleGoals(isUnlocked).count { it.pinned } < PINS) {
        "Up to three goals can be pinned. Unpin one first." }
    goal.copy(pinned = pinned)
} }

/** Puts the goals in this order, a JSON array of ids. Any that are not named keep their places. */
fun DaylightStore.orderGoals(ids: String): String = respond {
    val wanted = codec.decodeFromString<List<String>>(ids)
    edit("orderGoals") { it.orderGoals(wanted); DaylightStore.Saved() }
}

private fun DaylightStore.change(id: String, block: (Goal) -> Goal) = edit("changeGoal") { it.changeGoal(id, block); DaylightStore.Saved(id) }

/** The part of an edit that is about goals. */
@OptIn(ExperimentalUuidApi::class)
internal class GoalEditor(private val state: State, private val env: Environment, private val unlock: () -> Unit,
                          private val list: (String) -> TaskList, private val tracking: TrackEditor) {
    private var goals
        get() = state.preferences.goals
        set(value) { state.preferences = state.preferences.copy(goals = value) }

    private fun goal(id: String): Goal {
        val goal = requireNotNull(goals.find { it.id == id }) { "Unknown goal" }
        if (state.isPrivate(goal)) unlock()
        return goal
    }

    fun change(id: String, block: (Goal) -> Goal) {
        val changed = block(goal(id))
        goals = goals.map { if (it.id == id) changed else it }
    }

    fun order(ids: List<String>) {
        require(ids.distinct() == ids)
        val named = ids.map(::goal).iterator()
        goals = goals.map { if (it.id in ids) named.next() else it }
    }

    fun save(input: GoalInput): String {
        val old = input.id?.let(::goal)
        require(old == null || old.metric == input.metric && old.trackerId == input.trackerId) { "A goal keeps what it counts. Add a new goal instead." }
        require(input.metric in Goal.metrics)
        val versions = if (input.metric == "tracker") { track(input, old); emptyList() } else {
            val rule = GoalRule(requireNotNull(input.target) { "Enter a target above 0." }, requireNotNull(input.period) { "Choose a day, a week, a month or your own dates." },
                input.atMost, input.listId, input.tag?.trim(), input.priority, input.start, input.end)
            rule.validate(input.metric)
            rule.listId?.let(list)
            val today = env.today().toString()
            // Several changes on one day are one.
            if (old?.versions?.last()?.rule == rule) old.versions else old?.versions.orEmpty().filter { it.since < today } + GoalVersion(today, rule)
        }
        val saved = (old ?: Goal(Uuid.random().toString(), input.metric, input.trackerId)).copy(versions = versions)
        saved.validate()
        goals = if (old == null) goals + saved else goals.map { if (it.id == saved.id) saved else it }
        return saved.id
    }

    /** The target belongs to the tracker, so its own screens and My progress can't disagree. */
    private fun track(input: GoalInput, old: Goal?) {
        val tracker = requireNotNull(state.trackers[requireNotNull(input.trackerId) { "Choose a tracker." }]) { "Unknown tracker" }
        if (tracker.isPrivate) unlock()
        require(tracker.deletedAt == null && !tracker.archived) { "Tracker unavailable" }
        require(old != null || goals.none { it.trackerId == tracker.id }) { "That tracker’s goal is already here." }
        require(input.listId == null && input.tag == null && input.priority == null) { "A tracker goal counts everything logged there." }
        val target = input.target
        if (target == null) { requireNotNull(tracker.goal) { "This tracker has no goal yet. Choose a target." }; return }
        val goal = TrackGoal(requireNotNull(input.period) { "Choose a day, a week, a month or your own dates." }, target, input.fieldId ?: tracker.goal?.fieldId, input.atMost, input.start, input.end)
        if (goal != tracker.goal?.copy(rangeId = null)) tracking.apply(SaveTracker(tracker.copy(goal = goal)))
    }
}

/** Keeps goals in step with a tag that got a new name. */
internal fun State.renameGoalTag(old: String, new: String) = editGoals { it.map { goal ->
    goal.copy(versions = goal.versions.map { v -> if (v.rule.tag.equals(old, true)) v.copy(rule = v.rule.copy(tag = new)) else v })
} }

/** Drops goals about lists and trackers that are gone for good. */
internal fun State.dropLostGoals() = editGoals { it.filter { goal ->
    (goal.trackerId == null || goal.trackerId in trackers) && goal.versions.all { v -> v.rule.listId == null || v.rule.listId in lists }
} }

private fun State.editGoals(change: (List<Goal>) -> List<Goal>) {
    if (preferences.goals.isEmpty()) return
    preferences = preferences.copy(goals = change(preferences.goals))
}
