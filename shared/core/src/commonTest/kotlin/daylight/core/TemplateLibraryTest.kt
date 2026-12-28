package daylight.core

import kotlinx.datetime.*
import kotlin.test.*

/** What every built-in template must hold, whatever its content. */
class TemplateLibraryTest {
    private val names = mapOf(
        "Students" to "Semester planner|Exam preparation|Assignment submission|Placement preparation",
        "Professionals" to "Workweek planning|Project delivery|Meeting preparation|Onboarding",
        "Business" to "Inventory review|Client follow-up|Invoice collection|Monthly accounting",
        "Household" to "Weekly cleaning|Grocery planning|Monthly maintenance",
        "Hostel and independent living" to "Room maintenance|Laundry|Budgeting|Meal preparation",
        "Personal development" to "Reading plan|Skill development|Course completion",
        "Fitness and wellness" to "Workout schedule|Meal preparation|Wellness routine",
        "Travel" to "Packing checklist|Itinerary preparation|International travel",
        "Finance" to "Monthly bills|Salary allocation|Subscription review",
        "Events" to "Birthday planning|Wedding preparation|Festival preparation",
        "Family" to "School preparation|Household coordination|Appointment planning",
        "Life administration" to "Moving house|Document renewal|Vehicle maintenance"
    ).mapValues { it.value.split('|').toSet() }

    private val symbol = Regex("[a-z0-9]+(\\.[a-z0-9]+)*")
    private val kinds = TrackStarters.all("2026-12-15").mapNotNull { it.starterKind }.toSet()

    private fun Task.first(): LocalDate? = (blocks.map { it.date } + listOfNotNull(deadline?.date)).minOrNull()?.let { LocalDate.parse(it) }
    private fun Task.last(): LocalDate? = (blocks.map { LocalDate.parse(it.date).shift(it.days - 1) } +
        listOfNotNull(deadline?.date, repeatRule?.until).map { LocalDate.parse(it) }).maxOrNull()

    /** Runs one check over all forty and lists everything that is wrong, not only the first. */
    private fun audit(test: (Template, (Boolean, String) -> Unit) -> Unit) {
        val wrong = mutableListOf<String>()
        TemplateLibrary.all.forEach { (_, t) -> test(t) { ok, what -> if (!ok) wrong += "${t.id}: $what" } }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n", "\n"))
    }

    @Test fun allFortyAreThere() {
        assertEquals(40, TemplateLibrary.all.size)
        assertEquals(40, TemplateLibrary.all.map { it.template.id }.toSet().size)
        assertEquals(names, TemplateLibrary.all.groupBy({ it.category }, { it.template.name }).mapValues { it.value.toSet() })
        assertEquals(names.keys, TemplateLibrary.categories.map { it.name }.toSet())
        assertTrue(TemplateLibrary.categories.all { symbol.matches(it.icon) })
    }

    @Test fun everyTemplateIsSound() = audit { t, check ->
        val byId = t.tasks.associateBy { it.id }
        val tree = Tree(byId)
        check(Regex("[a-z]+(-[a-z]+)*").matches(t.id) && t.version!! >= 1, "id or version")
        check(symbol.matches(t.icon!!), "icon ${t.icon}")
        check(t.summary!!.length in 30..140 && '\n' !in t.summary, "summary has ${t.summary?.length} letters")
        check(t.tracker == null || t.tracker in kinds, "tracker ${t.tracker}")
        check(byId.size == t.tasks.size && t.tasks.first().parentId == null && t.tasks.drop(1).all { it.parentId in byId }, "tree")
        check(t.tasks.size >= 15 && t.tasks.any { it.parentId != null && it.parentId != "root" }, "only ${t.tasks.size} steps")
        check(t.tasks.any { it.blocks.isNotEmpty() } && t.tasks.any { it.alerts.isNotEmpty() }, "no planned time or no reminder")
        for (step in t.tasks) {
            check(step.title.isNotBlank() && step.title == step.title.trim() && step.title.length <= 70, "title '${step.title}'")
            check(step.notes == step.notes.trim(), "note on ${step.id}")
            check(step.priority in listOf("none", "low", "medium", "high") && step.tags.all { it.isNotBlank() }, step.id)
            check(tree.childrenOf(step.id).map { it.title }.let { it.toSet().size == it.size }, "the same step twice under ${step.id}")
            step.blocks.forEach { check(it.durationMin in 5..360, "${step.id} takes ${it.durationMin} minutes") }
            step.alerts.forEach { it.validateDefinition() }
            step.alerts.forEach { check(it.anchor != "deadline" || step.deadline != null, "reminder on ${step.id}") }
            step.repeatRule?.let { rule ->
                rule.validate()
                // The 29th to 31st do not exist in every month, so such a repeat would skip some.
                check(rule.frequency != "monthly" || rule.monthDay in 1..28, "${step.id} can skip months")
                check(rule.until == null || Recurrence.expand("x", rule, LocalDate.parse(rule.startDate), LocalDate.parse(rule.until),
                    TimeZone.UTC).size >= 2, "${step.id} repeats less than twice")
            }
            val repeating = tree.ancestors(step.id).any { byId.getValue(it).repeatRule != null }
            check(!repeating || step.blocks.isEmpty() && step.deadline == null && step.repeatRule == null, "${step.id} has dates inside a repeat")
            step.first()?.let { first ->
                val ends = tree.ancestors(step.id).mapNotNull { byId.getValue(it).deadline?.date }.firstOrNull()
                check(step.deadline == null || step.blocks.isEmpty() || first <= LocalDate.parse(step.deadline.date), "${step.id} is due before its work")
                // Follow-up work after the big day is allowed; inside a section nothing outlives the section.
                check(ends == null || step.parentId == "root" || step.last()!!.toString() <= ends, "${step.id} ends after its section")
            }
        }
    }

    @Test fun nothingComesBeforeWhatItWaitsFor() = audit { t, check ->
        val byId = t.tasks.associateBy { it.id }
        val tree = Tree(byId)
        assertEquals(t.dependencies.size, t.dependencies.map { it.from to it.to }.toSet().size, t.id)
        val links = mutableListOf<Dependency>()
        for (link in t.dependencies) {
            val from = assertNotNull(byId[link.from], "${t.id}: ${link.from} is missing")
            val to = assertNotNull(byId[link.to], "${t.id}: ${link.to} is missing")
            tree.checkDependency(link.from, link.to, links)
            links += link
            for (id in listOf(from.id, to.id)) check(tree.ancestors(id).none { byId.getValue(it).repeatRule != null }, "$id repeats")
            check(from.repeatRule == null, "repeating ${from.id} must not hold up ${to.id}")
            val done = assertNotNull(tree.branch(from.id).mapNotNull { it.last() }.maxOrNull(), "${t.id}: ${from.id} has no date")
            val begins = assertNotNull(tree.branch(to.id).mapNotNull { it.first() }.minOrNull(), "${t.id}: ${to.id} has no date")
            check(done < begins || done == begins && from.blocks.singleOrNull()?.time.let { a -> a != null && a < (to.blocks.singleOrNull()?.time ?: "") } ||
                done == begins && to.blocks.isEmpty(), "${to.id} on $begins waits for ${from.id} until $done")
        }
    }

    @Test fun theLoadIsSensible() = audit { t, check ->
        val dates = t.tasks.flatMap { listOfNotNull(it.first(), it.last()) }
        val span = dates.min().daysUntil(dates.max()) + 1
        // A routine has no end, so only a template with a deadline has a length to judge.
        if (t.tasks.first().deadline != null) check(span in 4..205, "lasts $span days")
        val first = dates.min()
        val minutes = mutableMapOf<LocalDate, Int>()
        for (step in t.tasks) for (block in step.blocks) {
            val days = step.repeatRule?.let { rule -> Recurrence.expand("x", rule, first, first.shift(204), TimeZone.UTC).map { LocalDate.parse(it.original.date) } }
                ?: listOf(LocalDate.parse(block.date))
            days.forEach { minutes[it] = (minutes[it] ?: 0) + block.durationMin }
        }
        minutes.forEach { (day, total) -> check(total <= 420, "plans $total minutes on day ${first.daysUntil(day)}") }
        check(minutes.values.sum() >= 60, "too little work")
    }

    @Test fun placementFollowsTheReference() {
        val t = TemplateLibrary.find("placement-preparation")!!.template
        val byId = t.tasks.associateBy { it.id }
        fun day(id: String) = LocalDate.parse(t.anchor).daysUntil(byId.getValue(id).first()!!)
        assertEquals(55, day("root"), "eight weeks")
        assertTrue(LocalDate.parse(t.anchor).daysUntil(byId.getValue("resume-final").last()!!) < day("mock-1"))
        assertEquals("daily", byId.getValue("coding").repeatRule?.frequency)
        assertEquals("weekly", byId.getValue("aptitude").repeatRule?.frequency)
        assertEquals(4, t.tasks.count { it.parentId == "mocks" })
        val offer = t.tasks.filter { it.parentId == "offer" }.minOf { day(it.id) }
        assertTrue(t.tasks.filter { it.parentId !in listOf("offer", null) && it.id != "offer" && it.first() != null }.all { day(it.id) < offer })
        for (word in listOf("Resume", "coding", "aptitude", "subjects", "mock", "Company", "Applications", "Follow up", "Offer"))
            assertTrue(t.tasks.any { it.parentId == "root" && word in it.title }, word)
    }
}
