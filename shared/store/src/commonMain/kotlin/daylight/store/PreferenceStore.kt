package daylight.store

import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/* How the app is arranged, and the small read for widgets. Density and folded sections belong to this phone: they are no
 * undo step and in no backup, and a restore leaves them. The rest is part of the library. */

private const val PHONE = "screen"
private val onPhone = setOf("density", "collapsed")
private val shared = setOf("openingTab", "sections", "sleepHours", "weekday", "weekend", "swipeRight", "swipeLeft")

private fun DaylightDatabase.phone(): PhonePreferences = profileQueries.read(PHONE).executeAsOneOrNull()?.let { codec.decodeFromString(it) } ?: PhonePreferences()

/** {"ok","preferences"}: the [AppPreferences], defaults filled in. */
fun DaylightStore.appPreferences(): String = answer {
    val settings = db.recordsQueries.record("settings").executeAsOneOrNull()?.let { codec.decodeFromString<Preferences>(it) } ?: Preferences()
    DaylightStore.Saved(more = mapOf("preferences" to codec.encodeToJsonElement(AppPreferences.of(settings, db.phone(), env.today()))))
}

/** Saves the keys that are given, as one undo step; null goes back to the default. "collapsed" is {"section": true,
 * false or null} and changes only the sections it names. */
fun DaylightStore.saveAppPreferences(changes: String): String = respond {
    val wanted = codec.parseToJsonElement(changes).jsonObject
    require(wanted.keys.all { it in onPhone || it in shared })
    if (wanted.keys.any { it in onPhone }) savePhone(wanted)
    val library = wanted.filterKeys { it in shared }
    if (library.isEmpty()) DaylightStore.Saved() else edit("saveAppPreferences") { editor ->
        editor.saveScreen { old ->
            codec.decodeFromJsonElement<ScreenPreferences>(JsonObject((codec.encodeToJsonElement(old).jsonObject + library).filterValues { it != JsonNull })).also { new ->
                if ("openingTab" in library) known(new.openingTab, AppPreferences.tabs)
                if ("swipeRight" in library) known(new.swipeRight, AppPreferences.swipes)
                if ("swipeLeft" in library) known(new.swipeLeft, AppPreferences.swipes)
                if ("sections" in library) new.sections.forEach { known(it, AppPreferences.sections) }
                if ("sleepHours" in library) new.sleepHours?.validate()
            }
        }
        DaylightStore.Saved()
    }
}

private fun known(value: String?, options: List<String>) = require(value == null || value in options) { "Choose one of the options." }

private fun DaylightStore.savePhone(wanted: JsonObject) {
    var phone = db.phone()
    if ("density" in wanted) phone = phone.copy(density = wanted.getValue("density").jsonPrimitive.contentOrNull.also { known(it, AppPreferences.densities) })
    (wanted["collapsed"] as? JsonObject)?.forEach { (section, folded) ->
        known(section, AppPreferences.sections)
        phone = phone.copy(collapsed = if (folded == JsonNull) phone.collapsed - section else phone.collapsed + (section to folded.jsonPrimitive.boolean))
    }
    if (wanted["collapsed"] == JsonNull) phone = phone.copy(collapsed = emptyMap())
    db.profileQueries.write(PHONE, codec.encodeToString(phone))
}

/** {"ok","focus"}: a [NowAndNext], the same two items as in [DaylightStore.focus]. It reads tasks and lists only. */
fun DaylightStore.nowAndNext(): String = answer {
    val state = State(db.recordsQueries.planRows().executeAsList().associate { it.key to it.payload })
    val zone = env.zone()
    fun item(e: PlanEvent) = NextItem(e.taskId.takeIf { !e.locked }, e.occurrenceId, state.tasks[e.taskId]?.title.takeIf { !e.locked }, e.locked, e.kind,
        e.start.epochMillis!!, e.block?.ends(zone))
    val (now, next) = state.planner(env).nowAndNext(isUnlocked).let { (now, next) -> now?.let(::item) to next?.let(::item) }
    val midnight = Deadline(env.today().toString()).closes(zone)
    DaylightStore.Saved(more = mapOf("focus" to codec.encodeToJsonElement(NowAndNext(now, next, listOfNotNull(now?.end, next?.start, midnight).min()))))
}
