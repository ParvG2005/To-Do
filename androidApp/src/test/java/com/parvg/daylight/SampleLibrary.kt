package com.parvg.daylight

import android.app.Application
import com.parvg.daylight.surfaces.*
import daylight.core.*
import daylight.store.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.assertTrue
import java.time.ZonedDateTime

/** Two weeks of a student before placements, made day by day so that its history is real. It ends on Wednesday
 * 16 Dec 2026 at 10:29 UTC; weeks start on Monday and a day holds six hours. Thursday has more than fits. */
class SampleLibrary(app: Application) {
    var now: ZonedDateTime = ZonedDateTime.parse("2026-12-05T18:00:00Z")
    val store: DaylightStore = openTestStore(app, Environment(now = { kotlinx.datetime.Instant.fromEpochMilliseconds(now.toInstant().toEpochMilli()) },
        zone = { kotlinx.datetime.TimeZone.UTC }, systemFirstWeekday = { 2 }))
    val tasks = mutableMapOf<String, String>()
    val lists = mutableMapOf<String, String>()
    val goals = mutableListOf<String>()

    private class Plan(val title: String, val list: String, val day: Int, val time: String?, val minutes: Int, val due: Int? = null, val done: String? = null,
                       val priority: String = "none", val tag: String? = null)
    private val before = listOf(
        Plan("Aptitude set 1", "Placement", 7, "09:00", 90, 8, "07T10:40", "high", "practice"),
        Plan("Operating systems notes", "Semester", 7, "14:00", 120, null, "07T16:05"),
        Plan("Resume draft", "Placement", 8, "10:00", 120, 9, "08T12:10", "high"),
        Plan("Lab record 6", "Semester", 8, "15:00", 60, 9, "10T09:20", "medium"),
        Plan("Array problems", "Placement", 9, "09:00", 90, null, "09T11:00", "medium", "practice"),
        Plan("Groceries", "Home", 9, "18:00", 45, null, null),
        Plan("DBMS assignment", "Semester", 10, "10:00", 150, 11, "11T21:30", "high"),
        Plan("Mock interview 1", "Placement", 11, "16:00", 60, null, "11T17:10", "high"),
        Plan("Laundry", "Home", 12, "11:00", 45, null, "12T12:00"),
        Plan("Aptitude set 2", "Placement", 12, "15:00", 90, 13, null, "medium", "practice"))
    private val week = listOf(
        Plan("Linked list problems", "Placement", 14, "09:00", 90, null, "14T10:50", "medium", "practice"),
        Plan("Resume review", "Placement", 14, "14:00", 60, 15, "14T15:20", "high"),
        Plan("Lab record 7", "Semester", 14, "16:00", 60, 16, "15T09:30", "medium"),
        Plan("Computer networks notes", "Semester", 15, "10:00", 120, null, "15T12:15"),
        Plan("Aptitude set 3", "Placement", 15, "15:00", 90, 16, null, "medium", "practice"),
        Plan("Hostel fee", "Home", 15, null, 30, 14, null, "high"),
        Plan("Graph problems", "Placement", 16, "09:00", 60, null, "16T10:05", "medium", "practice"),
        Plan("Mock interview 2", "Placement", 16, "11:00", 60, 16, null, "high"),
        Plan("Seminar slides", "Semester", 16, "11:30", 90, 18, null, "high"),
        Plan("Compiler design assignment", "Semester", 17, "09:00", 180, 18, null, "high"),
        Plan("Company research", "Placement", 17, "13:00", 120, null, null, "medium"),
        Plan("Tree problems", "Placement", 17, "15:00", 150, null, null, "medium", "practice"),
        Plan("Groceries again", "Home", 18, "18:00", 45, null, null),
        Plan("Aptitude set 4", "Placement", 19, "10:00", 90, 20, null, "low", "practice"))

    private fun day(n: Int) = "2026-12-" + n.toString().padStart(2, '0')
    fun at(time: String) { now = ZonedDateTime.parse("2026-12-${time}:00Z") }
    fun save(command: Command) = store.command(command).also { assertTrue(it.toString(), it.succeeded) }.resultId.orEmpty()
    private fun ok(answer: String) = codec.parseToJsonElement(answer).jsonObject.also { assertTrue("$it", it.getValue("ok").jsonPrimitive.boolean) }["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
    private fun add(plans: List<Plan>) = plans.forEach { p ->
        tasks[p.title] = save(CreateTask(p.title, lists[p.list], tags = listOfNotNull(p.tag), priority = p.priority,
            block = WorkBlock(date = day(p.day), time = p.time, durationMin = p.minutes), deadline = p.due?.let { Deadline(day(it)) }))
    }
    private fun finish(plans: List<Plan>, until: String, also: Map<String, () -> Unit> = emptyMap()) =
        (plans.mapNotNull { p -> p.done?.let { it to { save(CompleteTasks(listOf(tasks.getValue(p.title)), true)); Unit } } } + also.toList())
            .filter { it.first <= until }.sortedBy { it.first }.forEach { (time, run) -> at(time); run() }
    private fun move(title: String, to: Int, time: String) {
        val block = store.readSnapshot().tasks.single { it.id == tasks[title] }.blocks.single()
        save(EditBlock(tasks.getValue(title), block.copy(date = day(to), time = time, epochMillis = null)))
    }

    init {
        save(Settings(timeFormat = "12", firstWeekday = 2))
        ok(store.saveProfile("""{"name":"Asha"}"""))
        for ((name, color) in listOf("Placement" to "blue", "Semester" to "purple", "Home" to "moss")) lists[name] = save(CreateList(name, color = color))
        val water = save(SaveTracker(TrackStarters.all(day(5)).first { it.starterKind == "water" }))
        val run = save(CreateTask("Morning run", block = WorkBlock(date = day(7), time = "06:30", durationMin = 30), repeatRule = RepeatRule("daily", day(7))))
        tasks["Morning run"] = run
        for (goal in listOf(GoalInput(metric = "finish", target = 8.0, period = "week", listId = lists["Placement"]),
            GoalInput(metric = "overload", target = 1.0, period = "week", atMost = true), GoalInput(metric = "tracker", trackerId = water),
            GoalInput(metric = "deadlines", target = 90.0, period = "week"))) goals += ok(store.saveGoal(codec.encodeToString(goal)))
        for (id in goals.take(3)) ok(store.pinGoal(id, true))
        at("06T20:00"); add(before)
        val runs = listOf(7, 8, 10, 11, 14, 15, 16).associate { n -> day(n).takeLast(2) + "T07:05" to { save(CompleteTasks(listOf(run), true, occurrenceId = "$run@${day(n)}")); Unit } }
        val moved = mapOf("08T21:00" to { move("Groceries", 10, "18:00") }, "10T08:00" to { move("Groceries", 13, "18:00") }, "13T08:30" to { move("Aptitude set 2", 14, "18:00") })
        finish(before, "13T19:59", runs.filterKeys { it < "13T19:59" } + moved)
        at("13T20:00"); add(week)
        val glasses = mapOf("15T20:00" to { save(LogEntry(water, listOf(TrackValue("amount", "7")), at = now.toInstant().toEpochMilli())); Unit },
            "16T10:00" to { save(LogEntry(water, listOf(TrackValue("amount", "4")), at = now.toInstant().toEpochMilli())); Unit })
        finish(week, "16T10:28", runs.filterKeys { it > "13T19:59" } + glasses)
        at("16T10:29")
    }

    /** Adds a project of five levels with lengths and prerequisites, and three Smart Lists. The ids of its steps are in [tasks]. */
    fun deep() {
        val placement = lists.getValue("Placement")
        fun step(title: String, parent: String?, minutes: Int? = null, done: Boolean = false, after: String? = null, tag: String? = null, priority: String = "none") {
            val id = save(CreateTask(title, placement, parentId = parent?.let(tasks::getValue), tags = listOfNotNull(tag), priority = priority))
            tasks[title] = id
            if (minutes != null) ok(store.setEstimate(id, minutes))
            if (after != null) save(AddDependency(tasks.getValue(after), id))
            if (done) save(CompleteTasks(listOf(id), true))
        }
        step("Campus placement plan", null)
        step("Aptitude", "Campus placement plan"); step("Arithmetic", "Aptitude"); step("Percentages", "Arithmetic")
        step("Revise the formulas", "Percentages", 15, true); step("Practice set A", "Percentages", 30, tag = "practice"); step("Practice set B", "Percentages", 45, tag = "practice")
        step("Ratios and proportions", "Arithmetic", 60); step("Reasoning", "Aptitude"); step("Seating arrangements", "Reasoning", 25, true); step("Blood relations", "Reasoning", 20)
        step("Resume", "Campus placement plan"); step("Ask Meera for feedback", "Resume", 10, priority = "high"); step("Fix the project section", "Resume", 45, after = "Ask Meera for feedback")
        step("Interviews", "Campus placement plan"); step("Collect past questions", "Interviews", tag = "practice")
        for ((name, filter) in listOf("Quick wins" to SearchFilter(minutes = 30), "Practice left" to SearchFilter(tag = "practice", status = "open"), "Placement, high priority" to SearchFilter(listId = placement, priority = "high")))
            ok(store.saveSmartList(codec.encodeToString(SmartListInput(name = name, filter = filter))))
        ok(store.pinSmartList(codec.parseToJsonElement(store.smartLists()).jsonObject.getValue("smartLists").jsonArray[1].jsonObject.getValue("id").jsonPrimitive.content, true))
    }

    /** More trackers, with a month that has every kind of day: met, missed, over, excused, logged and nothing. */
    fun habits() {
        val end = now
        fun add(kind: String, change: Tracker.() -> Tracker = { this }) = save(SaveTracker(TrackStarters.all(day(1)).first { it.starterKind == kind }.copy(isPrivate = false).change()))
        fun log(id: String, n: Int, field: String, amount: Int) = save(LogEntry(id, listOf(TrackValue(field, "$amount")), at = ZonedDateTime.parse("${day(n)}T08:30:00Z").toInstant().toEpochMilli()))
        val water = store.readSnapshot().tracking!!.trackers.first { it.starterKind == "water" }.id
        for ((n, amount) in listOf(1 to 8, 2 to 6, 3 to 9, 5 to 3, 6 to 8, 7 to 8, 8 to 5, 11 to 8, 12 to 10, 13 to 2, 14 to 8)) log(water, n, "amount", amount)
        save(ExcuseDays(day(9), day(10), water))
        ok(store.saveTrackerChoices(codec.encodeToString(TrackerChoicesInput(water, milestones = true))))
        val coffee = add("water") { copy(name = "Coffee", color = "olive", icon = "leaf", fields = fields.map { it.copy(unit = "cups", displayUnit = "cups") }, goal = TrackGoal("day", 2.0, "amount", atMost = true)) }
        for ((n, amount) in listOf(1 to 2, 2 to 1, 3 to 3, 4 to 2, 7 to 4, 8 to 1, 10 to 3, 14 to 2, 15 to 3)) log(coffee, n, "amount", amount)
        val calm = add("meditation"); for (n in listOf(2, 3, 9, 14)) log(calm, n, "duration", 10)
        ok(store.saveTrackerChoices(codec.encodeToString(TrackerChoicesInput(calm, favorite = true))))
        add("reading"); add("medication") { copy(name = "Vitamin D", repeatRule = RepeatRule("daily", day(1), times = listOf("09:00", "21:00"))) }
        now = end
    }

    /** A Focus session: "running" and "paused" on a project with steps, "watch" and "over" on one task. Six minutes of 25 went by, or all of them. */
    fun session(state: String) {
        codec.parseToJsonElement(store.focusSession()).jsonObject["session"]?.let { it as? JsonObject }?.let { ok(store.finishFocus(it.getValue("id").jsonPrimitive.content)) }
        val task = tasks.getValue(if (state in listOf("running", "paused", "bar")) "Campus placement plan" else "Practice set A")
        ok(store.startFocus(codec.encodeToString(FocusRequest(task, minutes = if (state == "watch") null else 25))))
        now = now.plusSeconds(if (state == "over") 1600 else 378)
        if (state == "paused") ok(store.pauseFocus())
    }

    fun planner(app: Application) = Planner(app, store).apply { secure = true; clock = { this@SampleLibrary.now }; now = this@SampleLibrary.now; selectedDate = today; refresh() }
}
