package daylight.store

import daylight.core.*
import kotlinx.serialization.json.*
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/* Saved filters for the apps. They save like a command but are not one, because every command is part of the assistant's
 * trained schema. Each save is one undo step and answers like [DaylightStore.execute]. */

/** Not those of a list that is locked, or in Recently Deleted. */
internal fun State.visibleSmartLists(unlocked: Boolean) = preferences.smartLists.filter { smart ->
    lists[smart.filter.listId].let { it == null || it.deletedAt == null && (unlocked || !it.isPrivate) } }

/** {"ok","smartLists"}: every [SmartListView] in the person's order, with how many tasks are in it now. */
fun DaylightStore.smartLists(): String = answer {
    val state = projectionState()
    val search = Search(state, env, isUnlocked)
    DaylightStore.Saved(more = mapOf("smartLists" to codec.encodeToJsonElement(state.visibleSmartLists(isUnlocked).map {
        SmartListView(it.id, it.name, it.filter, it.pinned, search.tasks(it.filter).first.size)
    })))
}

/** Adds one, renames it or changes its filter: see [SmartListInput]. */
fun DaylightStore.saveSmartList(list: String): String = respond {
    val input = codec.decodeFromString<SmartListInput>(list)
    edit("saveSmartList") { DaylightStore.Saved(it.saveSmartList(input)) }
}

fun DaylightStore.pinSmartList(id: String, pinned: Boolean): String = respond { edit("changeSmartList") { it.changeSmartList(id) { list -> list.copy(pinned = pinned) }; DaylightStore.Saved(id) } }

/** Puts them in this order, a JSON array of ids. Any that are not named keep their places. */
fun DaylightStore.orderSmartLists(ids: String): String = respond {
    val wanted = codec.decodeFromString<List<String>>(ids)
    edit("orderSmartLists") { it.orderSmartLists(wanted); DaylightStore.Saved() }
}

fun DaylightStore.deleteSmartList(id: String): String = respond { edit("deleteSmartList") { it.changeSmartList(id) { null }; DaylightStore.Saved(id) } }

/** The part of an edit that is about Smart Lists. [list] refuses one that is locked. */
@OptIn(ExperimentalUuidApi::class)
internal class SmartListEditor(private val state: State, private val list: (String) -> TaskList) {
    private var all
        get() = state.preferences.smartLists
        set(value) { state.preferences = state.preferences.copy(smartLists = value) }

    private fun open(smart: SmartList) = smart.also { it.filter.listId?.takeIf { id -> id != SearchFilter.INBOX }?.let(list) }
    private fun find(id: String) = open(requireNotNull(all.find { it.id == id }) { "Unknown Smart List" })

    fun save(input: SmartListInput): String {
        val old = input.id?.let(::find)
        val name = requireNotNull((input.name ?: old?.name)?.trim()?.takeIf { it.isNotEmpty() }) { "Give the Smart List a name." }
        val filter = requireNotNull((input.filter ?: old?.filter)?.takeIf { !it.isEmpty }) { "Choose at least one filter or word." }
        filter.validate()
        val saved = open((old ?: SmartList(Uuid.random().toString(), name, filter)).copy(name = name, filter = filter.copy(query = filter.query.trim())))
        all = if (old == null) all + saved else all.map { if (it.id == saved.id) saved else it }
        return saved.id
    }

    fun change(id: String, change: (SmartList) -> SmartList?) {
        val changed = change(find(id))
        all = all.mapNotNull { if (it.id == id) changed else it }
    }

    fun order(ids: List<String>) {
        require(ids.distinct() == ids)
        val named = ids.map(::find).iterator()
        all = all.map { if (it.id in ids) named.next() else it }
    }
}

/** Keeps the filters in step with a tag that got a new name. */
internal fun State.renameSmartTag(old: String, new: String) = editSmartLists { it.map { smart ->
    if (smart.filter.tag.equals(old, true)) smart.copy(filter = smart.filter.copy(tag = new)) else smart } }

/** Drops those about lists that are gone for good. */
internal fun State.dropLostSmartLists() = editSmartLists { it.filter { smart ->
    smart.filter.listId.let { id -> id == null || id == SearchFilter.INBOX || id in lists } } }

private fun State.editSmartLists(change: (List<SmartList>) -> List<SmartList>) {
    if (preferences.smartLists.isNotEmpty()) preferences = preferences.copy(smartLists = change(preferences.smartLists))
}
