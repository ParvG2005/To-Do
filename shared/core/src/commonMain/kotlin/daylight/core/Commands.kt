package daylight.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val codec = Json { classDiscriminator = "op"; encodeDefaults = true }

@Serializable sealed interface Command

@Serializable @SerialName("createTask")
data class CreateTask(
    val title: String, val listId: String? = null, val parentId: String? = null,
    val notes: String = "", val links: List<String> = emptyList(), val tags: List<String> = emptyList(),
    val priority: String = "none", val deadline: Deadline? = null, val steps: List<String> = emptyList(),
    val block: WorkBlock? = null, val repeatRule: RepeatRule? = null, val suggestionId: String? = null,
    val prerequisites: List<String> = emptyList(),
    val alerts: List<Alert>? = null,
    val prerequisiteIds: List<String> = emptyList()) : Command

@Serializable @SerialName("editTask")
data class EditTask(
    val id: String, val title: String? = null, val notes: String? = null,
    val links: List<String>? = null, val tags: List<String>? = null, val priority: String? = null,
    val deadline: Deadline? = null, val clearDeadline: Boolean = false
) : Command

@Serializable @SerialName("moveTasks")
data class MoveTasks(val ids: List<String>, val listId: String? = null, val parentId: String? = null, val index: Int? = null) : Command

@Serializable @SerialName("completeTasks")
data class CompleteTasks(val ids: List<String>, val done: Boolean, val overrideBlocked: Boolean = false, val occurrenceId: String? = null) : Command

@Serializable @SerialName("scheduleTasks")
data class ScheduleTasks(val ids: List<String>, val deadline: Deadline? = null) : Command

@Serializable @SerialName("deleteTasks")
data class DeleteTasks(val ids: List<String>) : Command

@Serializable @SerialName("tagTasks")
data class TagTasks(val ids: List<String>, val tags: List<String>) : Command

@Serializable @SerialName("createList")
data class CreateList(val name: String, val color: String = "terracotta", val icon: String = "list.bullet", val isPrivate: Boolean = false) : Command

@Serializable @SerialName("editList")
data class EditList(val id: String, val name: String? = null, val color: String? = null, val icon: String? = null, val isPrivate: Boolean? = null, val archived: Boolean? = null, val index: Int? = null) : Command

@Serializable @SerialName("deleteList")
data class DeleteList(val id: String) : Command

@Serializable @SerialName("restore")
data class Restore(val id: String, val moreIds: List<String> = emptyList()) : Command

@Serializable @SerialName("deleteNow")
data class DeleteNow(val id: String, val confirmed: Boolean, val moreIds: List<String> = emptyList()) : Command

@Serializable @SerialName("deleteAll")
data class DeleteAll(val confirmed: Boolean) : Command

@Serializable @SerialName("saveTemplate")
data class SaveTemplate(val id: String, val name: String? = null) : Command

@Serializable @SerialName("applyTemplate")
data class ApplyTemplate(val id: String, val listId: String? = null, val anchor: String? = null) : Command

@Serializable @SerialName("deleteTemplate")
data class DeleteTemplate(val id: String) : Command

@Serializable @SerialName("renameTemplate")
data class RenameTemplate(val id: String, val name: String) : Command

@Serializable @SerialName("savePreset")
data class SavePreset(val id: String, val confirmed: Boolean = false) : Command

@Serializable @SerialName("renameTag")
data class RenameTag(val name: String, val newName: String) : Command

@Serializable @SerialName("deleteTag")
data class DeleteTag(val name: String) : Command

@Serializable @SerialName("addDependency")
data class AddDependency(val from: String, val to: String) : Command

@Serializable @SerialName("removeDependency")
data class RemoveDependency(val from: String, val to: String) : Command

@Serializable @SerialName("settings")
data class Settings(val appearance: String? = null, val firstWeekday: Int? = null, val timeFormat: String? = null, val lockDelay: Int? = null, val capacity: List<Int>? = null, val pauseLearning: Boolean? = null) : Command

@Serializable @SerialName("scheduleBlocks")
data class ScheduleBlocks(val ids: List<String>, val block: WorkBlock) : Command

@Serializable @SerialName("editBlock")
data class EditBlock(val id: String, val block: WorkBlock, val occurrenceId: String? = null, val scope: String = "all") : Command

@Serializable @SerialName("deleteBlock")
data class DeleteBlock(val id: String, val blockId: String, val occurrenceId: String? = null, val scope: String = "all") : Command

@Serializable @SerialName("setRepeat")
data class SetRepeat(val id: String, val repeatRule: RepeatRule? = null, val occurrenceId: String? = null, val scope: String = "all") : Command

@Serializable @SerialName("pauseSeries")
data class PauseSeries(val id: String, val paused: Boolean) : Command

@Serializable @SerialName("editOccurrence")
data class EditOccurrence(val id: String, val occurrenceId: String, val status: String, val start: Deadline? = null,
    val deadline: Deadline? = null, val overrideBlocked: Boolean = false) : Command

@Serializable @SerialName("saveRange")
data class SaveRange(val name: String, val id: String? = null, val start: String? = null, val end: String? = null,
    val rollingDays: Int? = null, val listId: String? = null, val tag: String? = null, val order: Int? = null) : Command

@Serializable @SerialName("deleteRange")
data class DeleteRange(val id: String) : Command

@Serializable @SerialName("editMemory")
data class EditMemory(val id: String, val pinned: Boolean? = null, val muted: Boolean? = null, val name: String? = null,
    val listId: String? = null, val priority: String? = null, val tags: List<String>? = null, val steps: List<String>? = null,
    val durationMin: Int? = null, val timeOfDay: String? = null, val weekdays: List<Int>? = null, val repeatRule: RepeatRule? = null, val clear: List<String> = emptyList(),
    val alerts: List<Alert>? = null) : Command

@Serializable @SerialName("dismissSuggestion")
data class DismissSuggestion(val id: String) : Command

@Serializable @SerialName("forgetMemory")
data class ForgetMemory(val id: String, val confirmed: Boolean) : Command

@Serializable @SerialName("forgetAll")
data class ForgetAll(val confirmed: Boolean) : Command

@Serializable @SerialName("undo") data object Undo : Command
@Serializable @SerialName("redo") data object Redo : Command

@Serializable @SerialName("saveTracker")
data class SaveTracker(val tracker: Tracker) : Command

@Serializable @SerialName("deleteTracker")
data class DeleteTracker(val id: String) : Command

@Serializable @SerialName("logEntry")
data class LogEntry(val trackerId: String, val values: List<TrackValue> = emptyList(), val id: String? = null, val at: Long? = null, val occurrenceId: String? = null, val alertId: String? = null, val quick: Boolean = false) : Command

@Serializable @SerialName("deleteEntry")
data class DeleteEntry(val id: String) : Command

@Serializable @SerialName("linkTracker")
data class LinkTracker(val taskId: String, val trackerId: String? = null, val values: List<TrackValue> = emptyList()) : Command

@Serializable @SerialName("excuseDays")
data class ExcuseDays(val start: String, val end: String, val trackerId: String? = null, val note: String = "") : Command

@Serializable @SerialName("removeExcuse")
data class RemoveExcuse(val id: String) : Command

@Serializable @SerialName("importHealth")
data class ImportHealth(val trackerId: String, val samples: List<HealthSample>) : Command

fun Command.validate() {
    fun validName(name: String) = require(name.isNotBlank()) { "Enter a name" }
    fun validIds(ids: List<String>) = require(ids.isNotEmpty() && ids.all(String::isNotBlank) && ids.distinct() == ids) { "Select distinct tasks" }
    fun validPriority(value: String) = require(value in listOf("none", "low", "medium", "high")) { "Invalid priority" }
    when (this) {
        is SaveAlert -> { validName(id); alert.validateDefinition() }
        is DeleteAlert -> { validName(id); validName(alertId) }
        is SetReady -> validName(id)
        is SetAlertDefaults -> validated()
        is CreateTask -> { alerts?.forEach { it.validateDefinition() }; validName(title); validPriority(priority); steps.forEach(::validName) }
        is EditTask -> { title?.let(::validName); priority?.let(::validPriority); require(deadline == null || !clearDeadline) }
        is MoveTasks -> { validIds(ids); require(index == null || index >= 0) }
        is CompleteTasks -> validIds(ids)
        is DeleteTasks -> validIds(ids)
        is ScheduleTasks -> validIds(ids)
        is ScheduleBlocks -> validIds(ids)
        is EditBlock -> require(scope in listOf("one", "future", "all"))
        is DeleteBlock -> require(scope in listOf("one", "future", "all"))
        is SetRepeat -> { require(scope in listOf("future", "all")); repeatRule?.validate() }
        is EditOccurrence -> require(status in listOf("open", "done", "skipped", "canceled", "postponed"))
        is SaveRange -> validName(name)
        is ForgetMemory -> require(confirmed)
        is ForgetAll -> require(confirmed)
        is EditMemory -> {
            alerts?.forEach { it.validateDefinition(); require(it.anchor != "none") }
            name?.let(::validName)
            priority?.let(::validPriority)
            require(durationMin == null || durationMin in 1..525600)
            require(weekdays == null || weekdays.all { it in 1..7 })
            repeatRule?.validate()
        }
        is TagTasks -> { validIds(ids); require(tags.isNotEmpty()); tags.forEach(::validName) }
        is CreateList -> validName(name)
        is EditList -> { name?.let(::validName); require(index == null || index >= 0) }
        is RenameTemplate -> validName(name)
        is SaveTemplate -> name?.let(::validName)
        is DeleteTag -> validName(name)
        is RenameTag -> { validName(name); validName(newName) }
        is AddDependency -> require(from != to) { "A task cannot depend on itself" }
        is Settings -> {
            require(appearance == null || appearance in listOf("system", "dark", "light"))
            require(firstWeekday == null || firstWeekday in 0..7)
            require(timeFormat == null || timeFormat in listOf("system", "12", "24"))
            require(capacity == null || capacity.size == 7 && capacity.all { it in 0..1440 })
            require(lockDelay == null || lockDelay in listOf(0, 60, 300))
        }
        is DeleteNow -> require(confirmed) { "Confirmation required" }
        is DeleteAll -> require(confirmed) { "Confirmation required" }
        else -> Unit
    }
}
