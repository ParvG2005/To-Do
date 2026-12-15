package daylight.core

import kotlinx.datetime.*
import kotlin.test.*

class EnvironmentTest {
    @Test fun civilDateUsesTheInjectedZone() {
        val fixed = { Instant.parse("2026-12-15T20:30:00Z") }
        assertEquals("2026-12-16", Environment(fixed, { TimeZone.of("Asia/Kolkata") }).today().toString())
        assertEquals("2026-12-15", Environment(fixed, { TimeZone.UTC }).today().toString())
    }
}
