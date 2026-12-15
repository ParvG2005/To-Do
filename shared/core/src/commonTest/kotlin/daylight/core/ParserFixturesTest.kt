package daylight.core

import kotlinx.datetime.*
import kotlin.test.*

/** Every parser fixture in docs/plan/08-testing.md, at the fixed clock Tue 15 Dec 2026 10:00 (device zone). */
class ParserFixturesTest {
    private val zone = TimeZone.of("Asia/Kolkata")
    private val env = Environment({ Instant.parse("2026-12-15T04:30:00Z") }, { zone })
    private val parser = DateParser(env)

    private fun deadline(c: ParsedCapture) = c.deadline?.let { listOfNotNull(it.date, it.time).joinToString(" ") }
    private fun at(local: String) = LocalDateTime.parse(local).toInstant(zone).toEpochMilliseconds()

    @Test fun deadlineTable() {
        val cases = listOf(
            Triple("Call mum tomorrow 3pm", "Call mum", "2026-12-16 15:00"),
            Triple("Pay rent Fri", "Pay rent", "2026-12-18"),
            Triple("Pay rent next Fri", "Pay rent", "2026-12-18"),
            Triple("Stretch Tue", "Stretch", "2026-12-22"),
            Triple("Standup 9am", "Standup", "2026-12-16 09:00"),
            Triple("Check oven in 2 hours", "Check oven", "2026-12-15 12:00"),
            Triple("Renew passport Dec 10", "Renew passport", "2027-12-10"),
            Triple("Gym tonight", "Gym", "2026-12-15 20:00"),
            Triple("Call bank at noon", "Call bank", "2026-12-15 12:00"),
        )
        for ((input, title, due) in cases) {
            val c = parser.parse(input)
            assertEquals(title, c.title, input)
            assertEquals(due, deadline(c), input)
        }
    }

    @Test fun literalsStayInTitle() {
        for (literal in listOf("Read Friday Night Lights", "Stand up at 3", "Pay rent on 10/12", "Call mum remind me 1 hour before")) {
            val c = parser.parse(literal)
            assertEquals(literal, c.title, literal)
            assertNull(c.deadline, literal); assertNull(c.block, literal); assertNull(c.repeatRule, literal)
            assertTrue(c.alerts.isEmpty(), literal)
        }
    }

    @Test fun phaseTwoBlocksAndRepeats() {
        val read = parser.parse("Read 3pm for 20 min")
        assertEquals("Read", read.title)
        assertEquals("2026-12-15", read.block?.date); assertEquals("15:00", read.block?.time); assertEquals(20, read.block?.durationMin)
        assertNull(read.deadline)

        for (input in listOf("Team sync today 2pm for 1h", "Team sync 2pm for 1 hour", "Team sync tomorrow 2pm for 90 min")) {
            val sync = parser.parse(input)
            assertEquals("Team sync", sync.title, input)
            assertNotNull(sync.block, input); assertEquals("14:00", sync.block?.time, input); assertNull(sync.deadline, input)
        }

        val water = parser.parse("Water plants every 3 days")
        assertEquals("Water plants", water.title)
        assertEquals("daily", water.repeatRule?.frequency); assertEquals(3, water.repeatRule?.interval)
        assertEquals("2026-12-15", water.repeatRule?.startDate)

        val tue = parser.parse("Water plants every Tue")
        assertEquals("Water plants", tue.title); assertEquals(listOf(3), tue.repeatRule?.weekdays)

        val stretch = parser.parse("Stretch every Mon and Thu")
        assertEquals("Stretch", stretch.title); assertEquals(listOf(2, 5), stretch.repeatRule?.weekdays)

        val card = parser.parse("Pay card every month on the 1st")
        assertEquals("Pay card", card.title); assertEquals("monthly", card.repeatRule?.frequency); assertEquals(1, card.repeatRule?.monthDay)

        val gym = parser.parse("Gym 7am every Mon")
        assertEquals("Gym", gym.title)
        assertEquals("weekly", gym.repeatRule?.frequency); assertEquals(listOf(2), gym.repeatRule?.weekdays)
        assertEquals(listOf("07:00"), gym.repeatRule?.times)
        assertNull(gym.deadline, "a time with every… sets the rule's time of day, not a deadline")
    }

    @Test fun phaseThreeReminders() {
        val dentist = parser.parse("Dentist Fri 9am remind me 1 hour before")
        assertEquals("Dentist", dentist.title); assertEquals("2026-12-18 09:00", deadline(dentist))
        assertEquals(at("2026-12-18T08:00"), dentist.alerts.single().trigger(dentist.deadline, zone))

        val pill = parser.parse("Take pill remind me at 9pm")
        assertEquals("Take pill", pill.title); assertNull(pill.deadline)
        assertEquals(at("2026-12-15T21:00"), pill.alerts.single().epochMillis)

        val rent = parser.parse("Pay rent Fri remind me 1 day before")
        assertEquals("Pay rent", rent.title); assertEquals("2026-12-18", deadline(rent))
        assertEquals(at("2026-12-17T09:00"), rent.alerts.single().trigger(rent.deadline, zone))

        val rentHour = parser.parse("Pay rent Fri remind me 1 hour before")
        assertEquals("Pay rent remind me 1 hour before", rentHour.title)
        assertEquals("2026-12-18", deadline(rentHour)); assertTrue(rentHour.alerts.isEmpty())

        val dentistAt = parser.parse("Dentist Fri remind me at 8am")
        assertEquals("Dentist", dentistAt.title); assertEquals("2026-12-18", deadline(dentistAt))
        val standalone = dentistAt.alerts.single()
        assertEquals("none", standalone.anchor); assertEquals(at("2026-12-18T08:00"), standalone.epochMillis)

        val stretch = parser.parse("Stretch 7am every Mon remind me 10 min before")
        assertEquals("Stretch", stretch.title); assertEquals(listOf("07:00"), stretch.repeatRule?.times)
        assertNull(stretch.deadline)
        val each = stretch.alerts.single()
        assertEquals("occurrence", each.anchor); assertEquals(-10, each.offsetMin)

        val daily = parser.parse("Take pill every day remind me at 9pm")
        assertEquals("Take pill", daily.title)
        assertEquals("daily", daily.repeatRule?.frequency); assertEquals(listOf("21:00"), daily.repeatRule?.times)
        val start = daily.alerts.single()
        assertEquals("occurrence", start.anchor); assertEquals(0, start.offsetMin)

        val later = parser.parse("Stretch 7am every Mon remind me at 6:30am")
        assertEquals(listOf("07:00"), later.repeatRule?.times); assertEquals(-30, later.alerts.single().offsetMin)
    }
}
