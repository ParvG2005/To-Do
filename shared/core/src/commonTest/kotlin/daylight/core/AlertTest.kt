package daylight.core

import kotlinx.datetime.*
import kotlin.test.*

class AlertTest {
    private val zone = TimeZone.of("Asia/Kolkata")
    private val env = Environment({ Instant.parse("2026-12-15T04:30:00Z") }, { zone })
    private val parser = DateParser(env)
    @Test fun captureAndStripInOrder() {
        val dentist = parser.parse("Dentist Fri 9am remind me 1 hour before")
        assertEquals("Dentist", dentist.title)
        assertEquals(-60, dentist.alerts.single().offsetMin)
        assertEquals(Instant.parse("2026-12-18T02:30:00Z").toEpochMilliseconds(),
            dentist.alerts.single().trigger(dentist.deadline, zone))
        val pill = parser.parse("Take pill remind me at 9pm")
        assertEquals("Take pill", pill.title)
        assertNull(pill.deadline)
        assertEquals(Instant.parse("2026-12-15T15:30:00Z").toEpochMilliseconds(), pill.command().alerts!!.single().epochMillis)
        val block = parser.parse("Read 3pm for 20 min every day remind me 10 min before")
        assertEquals("Read", block.title)
        assertEquals("block", block.alerts.single().anchor)
        assertEquals("daily", block.repeatRule?.frequency)
        assertEquals(20, block.block?.durationMin)
    }

    @Test fun dayBeforeAcrossDstAndSilentIntervals() {
        val location = TimeZone.of("America/New_York")
        val due = Deadline("2027-03-14", "09:00").resolved(location)
        val alert = Alert(anchor = "deadline", daysBefore = 1, time = "09:00")
        assertEquals(Instant.parse("2027-03-13T14:00:00Z").toEpochMilliseconds(), alert.trigger(due, location))
        assertEquals(23 * 3600000L, due.epochMillis!! - alert.trigger(due, location)!!)
        val options = AlertDefaults(quiet = true)
        assertTrue(options.isQuiet(Instant.parse("2027-03-14T04:00:00Z").toEpochMilliseconds(), location))
        assertFalse(options.isQuiet(due.epochMillis, location))
    }
}
