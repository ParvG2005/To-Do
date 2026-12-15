package daylight.core

import kotlinx.datetime.*

/** Inject a fixed instant, zone and calendar for deterministic planning and migration tests. */
class Environment(
    val now: () -> Instant = { Clock.System.now() },
    val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
    val dateAt: (Instant, TimeZone) -> LocalDate = { instant, zone -> instant.toLocalDateTime(zone).date },
    val systemFirstWeekday: () -> Int = { 2 }
) {
    fun today() = dateAt(now(), zone())
}
