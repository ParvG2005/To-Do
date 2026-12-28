package daylight.store

import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/* Focus for the apps. The session that runs belongs to this phone: it is no undo step and in no backup, and observers of
 * the library don't hear of it. Only ending it saves something, the time that was measured, as one undo step.
 * A session never logs a tracker. A tracker linked to the task is logged when the task is completed, and only then. */

private const val FOCUS = "focus"

private fun DaylightDatabase.loadFocus(): FocusSession? =
    profileQueries.read(FOCUS).executeAsOneOrNull()?.let { codec.decodeFromString(it) }
private fun DaylightDatabase.storeFocus(session: FocusSession) = profileQueries.write(FOCUS, codec.encodeToString(session))
internal fun DaylightDatabase.forgetFocus() = profileQueries.remove(FOCUS)

/** After the phone started again its own count is a new one. What went by until now is saved, so from here on a
 * changed clock changes nothing. */
internal fun DaylightStore.keepFocus() {
    val session = db.loadFocus()?.takeIf { it.since != null } ?: return
    val up = env.uptime() ?: return
    if (up.boot == session.uptime?.boot) return
    val saved = session.paused(env)
    db.storeFocus(if (session.state(env) == "over") saved else saved.resumed(env))
}

/** A task that is deleted can't be worked on. Its session stops here, and is there again if the task comes back. */
internal fun DaylightStore.focusLost(taskId: String) {
    val session = db.loadFocus()?.takeIf { it.taskId == taskId && it.since != null } ?: return
    db.storeFocus(session.paused(env))
}

private inline fun <reified T> DaylightStore.row(key: String): T? =
    db.recordsQueries.record(key).executeAsOneOrNull()?.let { codec.decodeFromString<T>(it) }

/** Null when its task is deleted. Reads three rows, not the library. */
internal fun DaylightStore.focusView(session: FocusSession): FocusView? {
    val task = row<Task>("task:" + session.taskId)?.takeIf { it.deletedAt == null } ?: return null
    val locked = !isUnlocked && task.listId?.let { row<TaskList>("list:$it") }?.isPrivate == true
    val done = !locked && (session.occurrenceId?.let { row<Occurrence>("occurrence:$it")?.status == "done" } ?: task.done)
    val state = session.state(env)
    val elapsed = session.elapsed(env)
    return FocusView(session.id, state, locked, task.id.takeIf { !locked }, session.occurrenceId.takeIf { !locked }, session.blockId.takeIf { !locked },
        task.title.takeIf { !locked }, done, session.length, elapsed, session.length?.minus(elapsed), session.startedAt,
        if (state == "running") env.now().toEpochMilliseconds() - elapsed else null, session.endsAt(env))
}

private fun DaylightStore.shown(session: FocusSession?, more: Map<String, JsonElement> = emptyMap()) =
    DaylightStore.Saved(session?.id, more + ("session" to codec.encodeToJsonElement(session?.let(::focusView))))

/** {"ok","session"}: the [FocusView], or null when there is none. Small enough for a widget. */
fun DaylightStore.focusSession(): String = answer { db.transactionWithResult { shown(db.loadFocus()?.takeIf { focusView(it) != null }) } }

/** Starts a [FocusRequest]. While another session is there the answer is a refusal with "running", its [FocusView]: ask,
 * then send it again with "replace". The time of the other one is saved. */
fun DaylightStore.startFocus(request: String): String = respond {
    val wanted = codec.decodeFromString<FocusRequest>(request)
    require(wanted.minutes == null || wanted.minutes in 1..1440) { LENGTH }
    val session = begin(wanted)
    val other = db.loadFocus()
    val view = other?.let(::focusView)
    if (view != null && view.state != "over" && other.taskId == session.taskId && other.occurrenceId == session.occurrenceId)
        return@respond shown(other)
    if (view != null && !wanted.replace) throw Refused("You’re still focusing on ${if (view.locked) "a Private task" else "“${view.title!!.short()}”"}. End that session first?",
        mapOf("running" to codec.encodeToJsonElement(view)))
    val saved = other?.let(::end)?.more.orEmpty()
    db.storeFocus(session)
    shown(session, saved)
}

@OptIn(ExperimentalUuidApi::class)
private fun DaylightStore.begin(wanted: FocusRequest): FocusSession {
    val state = State(readRows())
    val task = Editor(state, env, isUnlocked).task(wanted.taskId)
    val shown = state.planner(env).project(task)
    val series = task.repeatRule != null || task.versions.isNotEmpty()
    val date = if (wanted.occurrenceId == null && !series) null else SeriesEngine(env, state.exceptions).find(task,
        wanted.occurrenceId ?: requireNotNull(shown.nextOccurrenceId) { "This task has no dates left." })
    require(date?.status != "done") { "That date is already done. Reopen it first." }
    require(date?.visible != false) { "That date was skipped. Choose another one." }
    require(date != null || !shown.done) { "That task is already done. Reopen it first." }
    require(wanted.blockId == null || (date?.blocks ?: task.blocks).any { it.id == wanted.blockId }) { "That work block no longer exists." }
    return FocusSession(Uuid.random().toString(), task.id, date?.id, wanted.blockId, wanted.minutes?.let { it * 60_000L }, env.zone().id,
        env.now().toEpochMilliseconds()).resumed(env)
}

private const val LENGTH = "Choose between 1 minute and 24 hours."

private fun DaylightStore.change(block: (FocusSession) -> FocusSession) = respond {
    val session = requireNotNull(db.loadFocus()?.takeIf { focusView(it) != null }) { "No session is running. Start one first." }
    shown(block(session).also(db::storeFocus))
}

fun DaylightStore.pauseFocus(): String = change { it.paused(env) }
/** A timer that is over needs more time instead: see [extendFocus]. */
fun DaylightStore.resumeFocus(): String = change {
    require(it.state(env) != "over") { "The time is up. Add time to go on." }
    it.resumed(env)
}
/** Adds time to a timer. One that is over goes on from now. */
fun DaylightStore.extendFocus(minutes: Int): String = change {
    require(minutes in 1..1440) { LENGTH }
    it.extended(minutes, env)
}

/** Ends the session and saves its time, once: the same [id] again changes nothing. The task stays as it is. The answer
 * has "measured" in milliseconds. */
fun DaylightStore.finishFocus(id: String): String = respond {
    val session = db.loadFocus()?.takeIf { it.id == id }
    if (session != null) end(session) else {
        val before = requireNotNull(row<FocusTime>("focus:$id")) { "That session has already ended." }
        DaylightStore.Saved(id, mapOf("measured" to JsonPrimitive(before.runs.sumOf { it.ms })))
    }
}

private fun DaylightStore.end(session: FocusSession): DaylightStore.Saved {
    val runs = session.paused(env).runs
    db.forgetFocus()
    return edit("focus") {
        it.saveFocus(FocusTime(session.id, session.taskId, session.occurrenceId, session.zone, runs))
        DaylightStore.Saved(session.id, mapOf("measured" to JsonPrimitive(runs.sumOf { run -> run.ms })))
    }
}

/** How long the person thinks [id] takes, in minutes; null forgets it. Answers like [DaylightStore.execute]. */
fun DaylightStore.setEstimate(id: String, minutes: Int?): String = respond { edit("setEstimate") { it.setEstimate(id, minutes); DaylightStore.Saved(id) } }
