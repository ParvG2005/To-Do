package daylight.store

import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/* The name and the first steps for the apps. None of it is in the library: no undo, nothing in a snapshot or in what
 * the assistant reads, and a backup holds the name only when asked. Saves answer like [DaylightStore.execute]. */

private const val NAME = "name"
private const val ASKED = "asked"
private const val DISMISSED = "firstSteps"
private val steps = listOf("template", "task", "block", "tracker", "goal")

internal fun DaylightDatabase.loadProfile(): Profile? =
    profileQueries.read(NAME).executeAsOneOrNull()?.let { codec.decodeFromString(it) }

internal fun DaylightDatabase.storeProfile(profile: Profile) {
    profileQueries.write(NAME, codec.encodeToString(profile.checked()))
    profileQueries.write(ASKED, "true")
}

/** A [ProfileView] as JSON. Read it again after a save here or a restore: observers only follow the library. */
fun DaylightStore.profile(): String = db.transactionWithResult {
    val saved = db.loadProfile()
    val shown = saved?.name?.takeIf { saved.showName }
    codec.encodeToString(ProfileView(saved?.name, saved?.showName ?: true, db.profileQueries.read(ASKED).executeAsOneOrNull() != null,
        shown, shown?.let(::initials)))
}

/** Saves {"name","showName"?}. Without "showName" a hidden name stays hidden. */
fun DaylightStore.saveProfile(profile: String): String = respond {
    val wanted = codec.parseToJsonElement(profile).jsonObject
    val show = wanted["showName"]?.jsonPrimitive?.boolean ?: db.loadProfile()?.showName ?: true
    db.storeProfile(Profile(wanted.getValue("name").jsonPrimitive.content, show))
    DaylightStore.Saved()
}

/** "Not now": the question is answered and is not asked again. */
fun DaylightStore.skipName(): String = respond { db.profileQueries.write(ASKED, "true"); DaylightStore.Saved() }

/** Forgets the name and nothing else. The question stays answered. */
fun DaylightStore.removeProfile(): String = respond {
    db.profileQueries.remove(NAME)
    db.profileQueries.write(ASKED, "true")
    DaylightStore.Saved()
}

private fun DaylightDatabase.dismissed(): List<String> =
    profileQueries.read(DISMISSED).executeAsOneOrNull()?.let { codec.decodeFromString(it) } ?: emptyList()

/** The [FirstStep]s in order, as JSON. Offer the ones that are neither done nor dismissed. */
fun DaylightStore.firstSteps(): String = db.transactionWithResult {
    val state = State(readRows())
    fun hidden(listId: String?) = !isUnlocked && state.lists[listId]?.isPrivate == true
    val tasks = state.tasks.values.filter { it.deletedAt == null && !hidden(it.listId) }
    val dismissed = db.dismissed()
    codec.encodeToString(steps.map { step ->
        FirstStep(step, when (step) {
            "template" -> tasks.any { it.sourceTemplate != null }
            "task" -> tasks.isNotEmpty()
            "block" -> tasks.any { it.blocks.isNotEmpty() }
            "tracker" -> state.trackers.values.any { it.deletedAt == null && (isUnlocked || !it.isPrivate) }
            else -> state.visibleGoals(isUnlocked).isNotEmpty()
        }, step in dismissed)
    })
}

fun DaylightStore.dismissFirstStep(id: String): String = respond {
    require(id in steps) { "That step isn’t here." }
    db.profileQueries.write(DISMISSED, codec.encodeToString((db.dismissed() + id).distinct()))
    DaylightStore.Saved()
}
