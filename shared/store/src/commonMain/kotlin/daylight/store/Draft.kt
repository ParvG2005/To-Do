package daylight.store

import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.json.*

/** The one unfinished task from the creation sheet. It is not part of the library: no undo, no backup, and a draft
 * that names anything Private is never written. */
internal class Draft(private val db: DaylightDatabase) {
    private fun record(key: String) = db.recordsQueries.record(key).executeAsOneOrNull()

    /** False when the draft was left out because it belongs to Private. Any earlier version of it goes too. */
    fun save(text: String): Boolean {
        val draft = codec.parseToJsonElement(text)
        require(draft is JsonObject)
        db.draftQueries.clear()
        if (namesPrivate(draft)) return false
        db.draftQueries.store(text)
        return true
    }

    fun load(): String? = db.draftQueries.load().executeAsOneOrNull()
    fun clear() { db.draftQueries.clear() }

    /** The sheet may keep fields of its own in the draft, so look at every value rather than at known fields. */
    fun namesPrivate(value: JsonElement): Boolean = when (value) {
        is JsonObject -> value.values.any(::namesPrivate)
        is JsonArray -> value.any(::namesPrivate)
        is JsonPrimitive -> value.isString && isPrivate(value.content.substringBefore('@'))
    }

    private fun isPrivate(id: String): Boolean {
        fun list(id: String?) = record("list:$id")?.let { codec.decodeFromString<TaskList>(it).isPrivate } == true
        return list(id) || record("task:$id")?.let { list(codec.decodeFromString<Task>(it).listId) } == true ||
            record("tracker:$id")?.let { codec.decodeFromString<Tracker>(it).isPrivate } == true ||
            record("template:$id")?.let { codec.decodeFromString<Template>(it).privateListId != null } == true
    }
}
