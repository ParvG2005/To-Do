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

    /** The capture sheet suggests “every Tue 7:30am”, so the time must work on either side of the repeat. */
    @Test fun aTimeAfterTheRepeat() {
        fun rule(input: String, title: String): RepeatRule {
            val c = parser.parse(input)
            assertEquals(title, c.title, input); assertNull(c.deadline, input)
            return assertNotNull(c.repeatRule, input)
        }
        for (input in listOf("Water plants every Tue 7:30am", "Water plants every Tue at 7:30am", "Water plants 7:30am every Tue")) {
            val r = rule(input, "Water plants")
            assertEquals(listOf(3), r.weekdays, input); assertEquals(listOf("07:30"), r.times, input)
        }
        for (input in listOf("Gym every day 7am", "Gym everyday 7am", "Gym daily at 7am", "Gym every morning 7am")) {
            val r = rule(input, "Gym")
            assertEquals("daily", r.frequency, input); assertEquals(listOf("07:00"), r.times, input)
        }
        assertEquals(listOf(7, 1), rule("Laundry every sat and sun 9am", "Laundry").weekdays)
        assertEquals(listOf(2, 4, 6), rule("Run every mon, wed and fri 6am", "Run").weekdays)
        assertEquals((2..6).toList(), rule("Standup every weekday 10am", "Standup").weekdays)
        assertEquals(2, rule("Water plants every other day", "Water plants").interval)
        for (input in listOf("Pay rent every month on 1st", "Pay rent on the 1st of every month")) assertEquals(1, rule(input, "Pay rent").monthDay, input)
        val read = parser.parse("Read every day 3pm for 20 min")
        assertEquals("Read", read.title); assertEquals("15:00", read.block?.time); assertEquals("daily", read.repeatRule?.frequency)
        val pill = parser.parse("Take pill every day 9pm remind me 10 min before")
        assertEquals("Take pill", pill.title); assertEquals(listOf("21:00"), pill.repeatRule?.times); assertEquals(-10, pill.alerts.single().offsetMin)
    }

    /** “9am to 10am” is a time to work on it, like “9am for 60 min”. Only the capture bar reads ranges. */
    @Test fun aStartAndEndTimeMakeABlock() {
        val capture = DateParser(env, ranges = true)
        for ((input, date, time, minutes) in listOf(
            listOf("Gym 11am to 12pm", "2026-12-15", "11:00", 60),
            listOf("Gym tomorrow 9am to 10am", "2026-12-16", "09:00", 60),
            listOf("Gym tomorrow from 9am till 10:30am", "2026-12-16", "09:00", 90),
            listOf("Gym 9-10am tomorrow", "2026-12-16", "09:00", 60),
            listOf("Gym tomorrow 9 - 10 am", "2026-12-16", "09:00", 60),
            listOf("Gym tomorrow at 9:30–11am", "2026-12-16", "09:30", 90),
            listOf("Gym tomorrow 14:00-15:30", "2026-12-16", "14:00", 90),
            listOf("Gym tomorrow 11-1pm", "2026-12-16", "11:00", 120),
            listOf("Gym tomorrow 10am to noon", "2026-12-16", "10:00", 120),
            listOf("Gym tomorrow 11pm to 1am", "2026-12-16", "23:00", 120),
            listOf("Gym fri 5-6pm", "2026-12-18", "17:00", 60),
        )) {
            val c = capture.parse(input as String)
            assertEquals("Gym", c.title, input)
            assertNull(c.deadline, input)
            assertEquals(listOf(date, time, minutes), c.block?.let { listOf(it.date, it.time, it.durationMin) }, input)
        }
        for (input in listOf("Gym 9-10am every Tue", "Gym every Tue 9am to 10am", "Gym every Tue 9-10am remind me 10 min before")) {
            val c = capture.parse(input)
            assertEquals("Gym", c.title, input)
            assertEquals(listOf(3), c.repeatRule?.weekdays, input)
            assertEquals("09:00", c.block?.time, input); assertEquals(60, c.block?.durationMin, input)
        }
    }

    @Test fun numbersThatAreNotATimeRangeStay() {
        val capture = DateParser(env, ranges = true)
        for (literal in listOf("Read pages 9-10", "Read chapters 3 to 5", "Move standup from 9am to 10am", "Shift gym 5pm to 6pm",
            "Party 9pm to 9pm", "Trip 5pm to 3pm", "Pay rent 5/1 9-10am", "Order 12-9-10am", "9am to 10am")) {
            val c = capture.parse(literal)
            assertEquals(literal, c.title, literal)
            assertNull(c.deadline, literal); assertNull(c.block, literal); assertNull(c.repeatRule, literal)
        }
        assertEquals("Gym tomorrow 9am to 10am", parser.parse("Gym tomorrow 9am to 10am").title, "ranges are off unless asked for")
    }

    @Test fun commonWaysToWriteADay() {
        for ((input, title, due) in listOf(
            Triple("Doctor day after tomorrow 5pm", "Doctor", "2026-12-17 17:00"),
            Triple("Doctor the day after tomorrow", "Doctor", "2026-12-17"),
            Triple("Submit form 5th jan 5pm", "Submit form", "2027-01-05 17:00"),
            Triple("Submit form jan 5th", "Submit form", "2027-01-05"),
            Triple("Submit form on 5th of march", "Submit form", "2027-03-05"),
            Triple("Buy milk tmrw 6pm", "Buy milk", "2026-12-16 18:00"),
            Triple("Pay fee tomorrow, 6pm", "Pay fee", "2026-12-16 18:00"),
        )) {
            val c = parser.parse(input)
            assertEquals(title, c.title, input); assertEquals(due, deadline(c), input)
        }
    }

    /** A date the parser only half understands stays in the title instead of landing on the wrong day. */
    @Test fun halfADateIsLeftAlone() {
        for (literal in listOf("Submit form 5/1 5pm", "Pay rent on 1st 5pm", "Meet Asha next week 6pm", "Pay fee by tomorrow evening",
            "Skim the daily", "Meeting 3pm every day 7am", "Stretch every now and then 7am", "Gym every morning")) {
            val c = parser.parse(literal)
            assertEquals(literal, c.title, literal)
            assertNull(c.deadline, literal); assertNull(c.block, literal); assertNull(c.repeatRule, literal)
        }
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
