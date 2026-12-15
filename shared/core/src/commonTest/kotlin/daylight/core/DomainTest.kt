package daylight.core

import kotlinx.datetime.*
import kotlin.random.Random
import kotlin.test.*

class DomainTest {
    private val env = Environment({ Instant.parse("2026-12-15T04:30:00Z") }, { TimeZone.of("Asia/Kolkata") })
    private val parser = DateParser(env)

    @Test fun presetMatching() {
        assertEquals(normalizedWords("Go gym"), normalizedWords("The gym session"))
        assertEquals(normalizedWords("Pack boxes"), normalizedWords("Packing the boxes"))
        assertEquals(normalizedWords("Run"), normalizedWords("running"))
        assertTrue(matchesPreset("Weekly review", "we rev"))
        assertTrue(matchesPreset("Laundry", "lau"))
        assertTrue(matchesPreset("Gym", "gy"))
        assertFalse(matchesPreset("Packing", "the"))
        assertEquals(listOf("mañana", "gym"), normalizedWords("Mañana gym"))
    }

    @Test fun captureFixtures() {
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
            Triple("Report due Thu 3:30pm to Sam", "Report to Sam", "2026-12-17 15:30"),
            Triple("Trip 15:00 tomorrow", "Trip", "2026-12-16 15:00"),
            Triple("Check tire in 3 weeks", "Check tire", "2027-01-05"),
            Triple("Buy stamps 3 Jan", "Buy stamps", "2027-01-03")
        )
        for ((input, title, expected) in cases) {
            val capture = parser.parse(input)
            assertEquals(title, capture.title, input)
            val d = assertNotNull(capture.deadline, input)
            assertEquals(expected, listOfNotNull(d.date, d.time).joinToString(" "), input)
            assertEquals(d, capture.command().deadline)
        }
        for (literal in listOf("Read Friday Night Lights", "Water plants every Tue", "Stand up at 3",
            "Pay rent on 10/12", "Water plants every 3 days", "Stretch every Mon and Thu", "Pay card every month on the 1st",
            "Dentist Fri 9am remind me 1 hour before", "Take pill remind me at 9pm", "Read 3pm for 20 min",
            "Try Feb 31", "Call 25:99", "Meeting Friday tomorrow", "Run at 3:90pm")) {
            assertEquals(ParsedCapture(literal), parser.parse(literal), literal)
        }
    }

    @Test fun localDayAndAbsoluteTimeAreDistinct() {
        val now = env.now()
        val dateOnly = Deadline("2026-12-15").resolved(env.zone())
        val timed = Deadline("2026-12-15", "10:00").resolved(env.zone())
        assertFalse(dateOnly.isOverdue(now, env.zone()))
        assertTrue(timed.isOverdue(now, TimeZone.UTC))
        assertEquals("2026-12-14", timed.localDate(TimeZone.of("America/Los_Angeles")).toString())
        assertEquals("2026-12-15", dateOnly.localDate(TimeZone.of("America/Los_Angeles")).toString())
    }

    @Test fun seededRollupsAndCycleDetection() {
        val random = Random(1907)
        val tasks = (0..80).associate { i ->
            val id = i.toString()
            id to Task(id, id, parentId = if (i == 0) null else random.nextInt(i).toString(), done = random.nextBoolean())
        }.toMutableMap()
        repeat(100) {
            val tree = Tree(tasks)
            tree.recompute(tasks, 0)
            val leaves = tasks.values.filter { tree.childrenOf(it.id).isEmpty() }
            val root = tasks.getValue("0")
            assertEquals(leaves.size, root.total)
            assertEquals(leaves.count { it.done }, root.completed)
            val child = tasks.values.filterNot { it.id == "0" }.random(random)
            val parent = tasks.keys.filter { it != child.id && child.id !in tree.ancestors(it) }.random(random)
            tasks[child.id] = child.copy(parentId = parent)
        }
        val singletons = listOf("A","B","C").associateWith { Task(it,it) }
        val chain = listOf(Dependency("A", "B"), Dependency("B","C"))
        assertFailsWith<IllegalArgumentException> { Tree(singletons).checkDependency("C", "A", chain) }
        assertFailsWith<IllegalArgumentException> { Tree(tasks).checkDependency("0", "1", emptyList()) }
    }
}
