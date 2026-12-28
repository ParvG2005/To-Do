package daylight.core

import kotlinx.datetime.TimeZone
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

private const val MINUTE = 60_000L

/** One stretch between a start and a pause: when it began, and how long it was measured to be. */
@Serializable data class FocusRun(val at: Long, val ms: Long)

/** The measured time of one finished session. [zone] is where the person was, so it stays on its day after they travel. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class FocusTime(
    val id: String, val taskId: String, @EncodeDefault(NEVER) val occurrenceId: String? = null, val zone: String, val runs: List<FocusRun>
) {
    fun validate() {
        require(id.isNotBlank() && (occurrenceId == null || '@' in occurrenceId) && runs.isNotEmpty())
        TimeZone.of(zone)
        require(runs.all { it.at >= 0 && it.ms > 0 })
    }
}

/** The one session on this phone. It holds moments, never a counter, so it is the same after the app was closed. */
@Serializable data class FocusSession(
    val id: String, val taskId: String, val occurrenceId: String?, val blockId: String?,
    /** Null for a stopwatch. */
    val length: Long?,
    val zone: String, val startedAt: Long, val runs: List<FocusRun> = emptyList(),
    /** When it was last started, by the clock and by the time since the phone started. Null while it is paused. */
    val since: Long? = null, val uptime: Uptime? = null
) {
    private val before get() = runs.sumOf { it.ms }

    /** Everything that went by, also past the end of a timer. The clock is only trusted when the phone started again. */
    private fun passed(env: Environment): Long {
        val since = since ?: return before
        val up = env.uptime()
        return before + maxOf(0, if (up != null && up.boot == uptime?.boot) up.ms - uptime.ms else env.now().toEpochMilliseconds() - since)
    }

    /** A timer never measures more than its length: nobody said that they went on after it. */
    fun elapsed(env: Environment): Long = passed(env).let { if (length == null) it else minOf(it, length) }

    fun state(env: Environment) = when {
        length != null && passed(env) >= length -> "over"
        since == null -> "paused"
        else -> "running"
    }

    /** By the clock as it is now. For a timer that is over, when that was. */
    fun endsAt(env: Environment): Long? = when {
        length == null -> null
        since != null -> env.now().toEpochMilliseconds() + length - passed(env)
        before >= length -> runs.last().let { it.at + it.ms }
        else -> null
    }

    fun paused(env: Environment): FocusSession {
        val run = FocusRun(since ?: return this, elapsed(env) - before)
        return copy(runs = if (run.ms > 0) runs + run else runs, since = null, uptime = null)
    }

    fun resumed(env: Environment): FocusSession =
        if (since != null) this else copy(since = env.now().toEpochMilliseconds(), uptime = env.uptime())

    /** Adds time to a timer. One that was over goes on from now, without the time in between. */
    fun extended(minutes: Int, env: Environment): FocusSession {
        val more = requireNotNull(length) { "A stopwatch has no end to move." } + minutes * MINUTE
        return if (state(env) == "over") paused(env).resumed(env).copy(length = more) else copy(length = more)
    }
}

/** What to start. No [minutes] is a stopwatch. A repeating task without an [occurrenceId] takes its next open date.
 * [replace] is true after the person agreed to end the session that runs. */
@Serializable data class FocusRequest(
    val taskId: String, val occurrenceId: String? = null, val blockId: String? = null, val minutes: Int? = null, val replace: Boolean = false
)

/** The session as it stands now; times are in milliseconds. [state] is "running", "paused", or "over" for a timer that
 * reached its end. A running stopwatch counts from [countFrom], a timer to [endsAt]; ask again when the clock or the
 * zone changes. [done]: the task, or this date of it, was finished meanwhile. While Private is [locked] nothing says
 * what the session is about. */
@Serializable data class FocusView(
    val id: String, val state: String, val locked: Boolean, val taskId: String?, val occurrenceId: String?, val blockId: String?,
    val title: String?, val done: Boolean, val length: Long?, val elapsed: Long, val left: Long?, val startedAt: Long, val countFrom: Long?, val endsAt: Long?
)
