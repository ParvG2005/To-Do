package daylight.store

import daylight.core.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/* Task templates for the apps: the built-in library and the person's own. They save like a command but are not one,
 * because every command is part of the assistant's trained schema. Each save is one undo step and answers like
 * [DaylightStore.execute]. */

/** A [TemplateShelf]: the library, the person's own templates first. [query] also looks inside the steps. */
fun DaylightStore.templateLibrary(query: String, category: String?): String =
    codec.encodeToString(look { it.shelf(query, category) })

/** {"ok","entry","template"}: a [TemplateEntry] and the whole [Template] to edit. Its dates count from "anchor". */
fun DaylightStore.readTemplate(id: String): String = read {
    look { buildJsonObject {
        val template = it.open(id)
        put("entry", codec.encodeToJsonElement(it.entry(template)))
        put("template", codec.encodeToJsonElement(template))
    } }
}

/** A [TemplatePreview] of a [TemplateUse], with "ok". Nothing is saved. */
fun DaylightStore.previewTemplate(request: String): String = read {
    val use = codec.decodeFromString<TemplateUse>(request)
    codec.encodeToJsonElement(look { it.preview(use) }).jsonObject
}

/** Adds the ticked steps of a [TemplateUse] as new tasks; "id" is the new main task. If an earlier copy still exists it
 * is refused with "addedAt" until "again" is true. The same key twice adds nothing and answers with the first copy. */
fun DaylightStore.addFromTemplate(request: String): String = respond {
    val use = codec.decodeFromString<TemplateUse>(request)
    change { it.add(use) }
}

/** Saves an edited [Template]. An empty id makes a new one; a built-in's id keeps the person's own copy of it.
 * Steps follow the order of the array, the main task first. */
fun DaylightStore.saveTemplate(template: String): String = respond {
    val wanted = codec.decodeFromString<Template>(template)
    change { it.save(wanted) }
}

fun DaylightStore.duplicateTemplate(id: String): String = respond { change { it.duplicate(id) } }
fun DaylightStore.renameTemplate(id: String, name: String): String = respond { change { it.rename(id, name) } }
/** Only the person's own. A built-in is [resetTemplate] instead. */
fun DaylightStore.deleteTemplate(id: String): String = respond { change { it.delete(id) } }
/** Puts a built-in back exactly as it ships. */
fun DaylightStore.resetTemplate(id: String): String = respond { change { it.reset(id) } }

/** Saves a task and all its steps as a new template, unticked. Without a name it takes the task's title. */
fun DaylightStore.templateFromTask(id: String, name: String?): String = respond { change { it.fromTask(id, name) } }
/** Saves every task of a list as the steps of one new template. */
fun DaylightStore.templateFromList(id: String, name: String?): String = respond { change { it.fromList(id, name) } }

private fun DaylightStore.change(block: (TemplateEditor) -> String) =
    edit("templates") { editor -> DaylightStore.Saved(editor.templates(block)) }

/** Works on a copy of the library that is thrown away, so a preview runs the same code as adding. */
private fun <T> DaylightStore.look(block: (TemplateEditor) -> T): T = db.transactionWithResult {
    val state = State(readRows())
    block(TemplateEditor(state, env, isUnlocked, Editor(state, env, isUnlocked)))
}

private fun DaylightStore.read(block: () -> JsonObject): String = answer { DaylightStore.Saved(more = block()) }
