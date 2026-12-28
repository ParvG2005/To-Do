package daylight.core

import kotlinx.datetime.*
import kotlinx.serialization.Serializable

/** Time since the phone started, asleep or not. It keeps counting when someone changes the clock, and starts again with
 * another [boot]. */
@Serializable data class Uptime(val boot: String, val ms: Long)

/** Inject a fixed instant, zone and calendar for deterministic planning and migration tests. */
class Environment(
    val now: () -> Instant = { Clock.System.now() },
    val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
    val dateAt: (Instant, TimeZone) -> LocalDate = { instant, zone -> instant.toLocalDateTime(zone).date },
    val systemFirstWeekday: () -> Int = { 2 },
    /** Null when the phone can't tell; only the clock is used then. */
    val uptime: () -> Uptime? = { null }
) {
    fun today() = dateAt(now(), zone())
}
