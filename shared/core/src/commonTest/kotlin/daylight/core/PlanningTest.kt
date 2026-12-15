package daylight.core

import kotlinx.datetime.*
import kotlin.random.Random
import kotlin.test.*

class PlanningTest {
    private val env = Environment({ Instant.parse("2026-12-15T04:30:00Z") }, { TimeZone.of("Asia/Kolkata") })
    private val day = env.today()
    private fun expand(rule: RepeatRule, length: Int = 120): List<Occurrence> {
        val first = LocalDate.parse(rule.startDate)
        return Recurrence.expand("task", rule, first, first.shift(length), env.zone())
    }

    @Test fun grammar() {
        val p = DateParser(env)
        assertEquals("2026-12-15", p.parse("Read 3pm for 20 min").block?.date)
        assertEquals(20, p.parse("Read 3pm for 20 min").block?.durationMin)
        assertEquals(60, p.parse("Read 3pm for 1h").block?.durationMin)
        assertEquals(3, p.parse("Water plants every 3 days").repeatRule?.interval)
        assertEquals(listOf(2, 5), p.parse("Stretch every Mon and Thu").repeatRule?.weekdays)
        assertEquals(1, p.parse("Pay card every month on the 1st").repeatRule?.monthDay)
        assertEquals("Water plants", p.parse("Water plants every Tue").title)
        assertNull(p.parse("Invoice every month on the 32nd").repeatRule)
        assertNull(p.parse("Stretch every now and then").repeatRule)
    }

    @Test fun calendarEdgeCases() {
        assertEquals(listOf("2027-01-31", "2027-03-31", "2027-05-31"),
            expand(RepeatRule("monthly", "2027-01-31"), 125).map { it.start.date })
        assertEquals(listOf("2026-12-25", "2027-01-29", "2027-02-26"),
            expand(RepeatRule("monthly", "2026-12-01", weekdays = listOf(6), nth = -1), 90).map { it.start.date })
        assertEquals(listOf("2024-02-29", "2028-02-29"),
            expand(RepeatRule("yearly", "2024-02-29"), 1461).map { it.start.date })
        assertEquals(listOf("2026-12-15", "2026-12-18", "2026-12-21"), expand(RepeatRule("daily",
            "2026-12-15", count = 3, pauses = listOf(PauseRange("2026-12-16", "2026-12-17")), skipWeekends = true)).map { it.start.date })
    }

    @Test fun islandOfExceptionsAndStableIdentity() {
        val random = Random(85)
        repeat(32) {
            val interval = random.nextInt(1, 9)
            val rule = RepeatRule("daily", day.toString(), interval = interval, times = listOf("07:30", "21:00"))
            val occurrences = expand(rule)
            assertEquals((120 / interval + 1) * 2, occurrences.size)
            assertEquals(occurrences.map { it.id }.distinct(), expand(rule).map { it.id })
            val original = occurrences.random(random)
            val postponed = original.copy(status = "postponed", start = Deadline(day.shift(130).toString()))
            val task = Task("task", "Read", repeatRule = rule)
            val engine = SeriesEngine(env, mapOf(original.id to postponed))
            assertFalse(engine.between(task, day, day.shift(120)).any { it.id == original.id })
            assertEquals(1, engine.between(task, day.shift(130), day.shift(130)).count { it.id == original.id })
        }
    }

    @Test fun dstAndZones() {
        fun actual(date: String, time: String, zone: String): String {
            val occ = expand(RepeatRule("daily", date, count = 1, times = listOf(time), zone = zone)).single()
            return Instant.fromEpochMilliseconds(occ.start.epochMillis!!).toString()
        }
        assertEquals("2026-03-08T07:00:00Z", actual("2026-03-08", "02:15", "America/New_York"))
        assertEquals("2026-11-01T05:30:00Z", actual("2026-11-01", "01:30", "America/New_York"))
        assertEquals("2026-03-29T01:00:00Z", actual("2026-03-29", "02:30", "Europe/Berlin"))
        assertEquals("2026-10-25T00:30:00Z", actual("2026-10-25", "02:30", "Europe/Berlin"))
    }

    @Test fun planMidnightCapacityAndOverlap() {
        fun block(id: String, start: String?, length: Int) = WorkBlock(id, day.toString(), start,
            durationMin = length).resolved(env.zone())
        val task = Task("one", "Presentation", blocks = listOf(block("a", "23:00", 120),
            block("b", "10:00", 360), block("c", null, 10), block("d", "11:00", 30)))
        val engine = PlanningEngine(mapOf(task.id to task), emptyMap(), emptyList(), emptyMap(), env, Preferences())
        val plan = engine.plan(day, day.shift(6), null, null, true)
        assertEquals(450, plan.days[0].minutes)
        assertEquals(60, plan.days[1].minutes)
        assertEquals(510, plan.minutes)
        assertEquals(1, plan.taskCount)
        assertEquals(4, plan.commitments)
        assertEquals(90, plan.days[0].minutes - plan.days[0].capacity)
        assertEquals(2, plan.days[0].events.count { it.overlap })
        assertEquals(plan.minutes, engine.plan(day, day.shift(1), null, null, true).minutes)
        assertTrue(plan.unscheduled.isEmpty())
    }

    @Test fun dstPeriodSplits() {
        val zone = TimeZone.of("America/New_York")
        for ((date, hours) in listOf("2026-03-08" to 23, "2026-11-01" to 25)) {
            val localEnv = Environment(env.now, { zone })
            val block = WorkBlock("a", date, "00:00", durationMin = 2160).resolved(zone)
            val task = Task("one", "Shift", blocks = listOf(block))
            val engine = PlanningEngine(mapOf(task.id to task), emptyMap(), emptyList(), emptyMap(), localEnv, Preferences())
            val first = LocalDate.parse(date)
            val result = engine.plan(first, first.shift(1), null, null, true)
            assertEquals(hours * 60, result.days[0].minutes)
            assertEquals(2160, result.minutes)
        }
    }
}
