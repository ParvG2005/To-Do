package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.*
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** Core app improvements, release 1. The clock starts on Tuesday 15 December 2026 at 10:00. */
class FirstSetTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally { driver.close() }
    }

    private fun json(text: String) = codec.parseToJsonElement(text).jsonObject
    private fun Rig.raw(c: Command) = json(store.execute(codec.encodeToString(Command.serializer(), c)))
    private val JsonObject.ok get() = getValue("ok").jsonPrimitive.boolean
    private val JsonObject.change get() = this["change"]?.jsonPrimitive?.long
    private fun Rig.undo(change: Long?) = json(store.undoChange(requireNotNull(change)))
    private fun Rig.focus(): TodayFocus = codec.decodeFromString(store.focus())
    private fun Rig.plan(day: String): Plan = codec.decodeFromString(store.plan(day, day, null, null))
    private fun Rig.titles(events: List<PlanEvent>) = events.map { task(it.taskId).title }
    private fun Rig.catchUp(date: String, vararg items: CatchUpItem, time: String? = null) =
        json(store.catchUp(codec.encodeToString(CatchUp.serializer(), CatchUp(items.toList(), date, time)))).also { assertTrue(it.ok, "$it") }
    private fun Rig.count(name: String, r: JsonObject) = r.getValue(name).jsonPrimitive.int
    private fun at(day: String, time: String, minutes: Int = 60) = WorkBlock(date = day, time = time, durationMin = minutes)

    // Undo

    @Test fun undoReversesOnlyItsOwnAction() = scenario {
        val first = raw(CreateTask("First"))
        val second = raw(CreateTask("Second"))
        val refused = undo(first.change)
        assertFalse(refused.ok, "a newer change is on top")
        assertEquals("Something changed after that. Use Undo in the menu.", refused.getValue("error").jsonPrimitive.content)
        assertEquals(2, snapshot().tasks.size)
        assertTrue(undo(second.change).ok)
        assertEquals(listOf("First"), snapshot().tasks.map { it.title })
        assertFalse(undo(second.change).ok, "a second tap must not reach the action before it")
        assertEquals(1, snapshot().tasks.size)
        assertTrue(undo(first.change).ok)
        run(Redo); run(Redo)
        assertEquals(setOf("First", "Second"), snapshot().tasks.map { it.title }.toSet())
    }

    @Test fun nothingChangedOffersNoUndo() = scenario {
        val id = run(CreateTask("Read", tags = listOf("home")))
        assertNull(raw(TagTasks(listOf(id), listOf("home"))).change)
        assertNull(raw(Undo).change)
        assertNull(store.lastChange(), "nothing left to undo")
        val made = raw(CreateTask("Write"))
        assertEquals(made.change, store.lastChange())
    }

    @Test fun undoOfPrivateWorkNeedsUnlock() = scenario {
        unlock(true)
        val list = run(CreateList("Personal", isPrivate = true))
        val made = raw(CreateTask("Diary", listId = list))
        unlock(false)
        assertFalse(undo(made.change).ok)
        unlock(true)
        assertTrue(undo(made.change).ok)
    }

    // Now and next

    @Test fun nowAndNextThroughTheDay() = scenario {
        run(CreateTask("Standup", block = at("2026-12-15", "09:30")))
        run(CreateTask("Report", block = at("2026-12-15", "15:00")))
        run(CreateTask("Rent", deadline = Deadline("2026-12-15", "18:00")))
        run(CreateTask("Night shift", block = at("2026-12-15", "23:00", 120)))
        run(CreateTask("Gym", block = at("2026-12-16", "07:00")))
        fun names() = focus().let { f -> listOf(f.current, f.next).map { e -> e?.let { task(it.taskId).title } } }
        assertEquals(listOf("Standup", "Report"), names())
        now += 5.hours // 15:00 exactly: the block has started
        assertEquals(listOf("Report", "Rent"), names())
        now += 2.hours
        assertEquals(listOf(null, "Rent"), names())
        now += 6.hours + 30.minutes // 23:30
        assertEquals(listOf("Night shift", "Gym"), names())
        now += 1.hours // 00:30 the next day, the same block is still running
        assertEquals(listOf("Night shift", "Gym"), names())
        now += 9.hours
        assertEquals(TodayFocus(), focus().copy(missed = emptyList()))
    }

    @Test fun finishedWorkIsNeitherNowNorNext() = scenario {
        val now = run(CreateTask("Standup", block = at("2026-12-15", "09:30")))
        val next = run(CreateTask("Report", block = at("2026-12-15", "15:00")))
        run(CompleteTasks(listOf(now, next), true))
        assertEquals(TodayFocus(), focus())
    }

    @Test fun lockedPrivateWorkStaysUntitled() = scenario {
        unlock(true)
        val list = run(CreateList("Personal", isPrivate = true))
        val id = run(CreateTask("Clinic", listId = list, block = at("2026-12-15", "09:30")))
        run(CreateTask("Old", listId = list, block = at("2026-12-14", "09:30")))
        unlock(false)
        assertTrue(focus().current!!.locked)
        assertTrue(focus().missed.isEmpty())
        assertFalse(id in store.focus() || "Clinic" in store.focus())
    }

    // Missed work

    @Test fun missedWorkIsPastUnfinishedAndNotAlreadyOverdue() = scenario {
        run(CreateTask("Essay", block = at("2026-12-14", "18:00"), deadline = Deadline("2026-12-18")))
        run(CreateTask("Call bank", block = at("2026-12-15", "08:00", 30)))
        run(CreateTask("Late form", block = at("2026-12-13", "18:00"), deadline = Deadline("2026-12-14")))
        run(CreateTask("Running now", block = at("2026-12-15", "09:30")))
        run(CreateTask("Whole day", block = WorkBlock(date = "2026-12-15")))
        val again = run(CreateTask("Has another session", block = at("2026-12-14", "10:00")))
        run(ScheduleBlocks(listOf(again), at("2026-12-17", "10:00")))
        run(CompleteTasks(listOf(run(CreateTask("Finished", block = at("2026-12-14", "09:00")))), true))
        assertEquals(listOf("Essay", "Call bank"), titles(focus().missed))
        assertEquals(listOf("Late form"), titles(plan("2026-12-15").overdue))
        now += 1.days
        assertTrue("Whole day" in titles(focus().missed))
    }

    @Test fun aRepeatShowsOnlyItsLatestMiss() = scenario {
        val gym = run(CreateTask("Gym", block = at("2026-12-10", "07:00"), repeatRule = RepeatRule("daily", "2026-12-10")))
        assertEquals("$gym@2026-12-15", focus().missed.single().occurrenceId)
        run(CompleteTasks(listOf(gym), true, occurrenceId = "$gym@2026-12-15"))
        assertTrue(focus().missed.isEmpty(), "a finished newer date replaces the older misses")
        now += 14.hours // Wednesday 00:00, before the next session
        assertTrue(focus().missed.isEmpty())
        now += 9.hours
        assertEquals("$gym@2026-12-16", focus().missed.single().occurrenceId)
        run(PauseSeries(gym, true))
        assertTrue(focus().missed.isEmpty())
    }

    // Catch up

    @Test fun thirtyItemsMoveInOneActionAndOneUndo() = scenario {
        val ids = (1..30).map { run(CreateTask("Task $it", deadline = Deadline("2026-12-14", if (it % 2 == 0) "17:00" else null))) }
        val before = snapshot().tasks
        val moved = catchUp("2026-12-16", *ids.map { CatchUpItem(it) }.toTypedArray())
        assertEquals(30, count("moved", moved)); assertEquals(0, count("left", moved)); assertEquals(0, count("late", moved))
        assertTrue(plan("2026-12-15").overdue.isEmpty())
        assertEquals(setOf("17:00", null), snapshot().tasks.map { it.deadline!!.time }.toSet())
        assertTrue(snapshot().tasks.all { it.deadline!!.date == "2026-12-16" && it.slips.size == 1 })
        assertTrue(undo(moved.change).ok)
        assertEquals(before, snapshot().tasks)
    }

    @Test fun missedWorkMovesWithoutTouchingItsDeadline() = scenario {
        val id = run(CreateTask("Essay", block = at("2026-12-14", "18:00"), deadline = Deadline("2026-12-16", "12:00")))
        val moved = catchUp("2026-12-16", CatchUpItem(id))
        assertEquals("2026-12-16" to "18:00", task(id).blocks.single().let { it.date to it.time })
        assertEquals("2026-12-16" to "12:00", task(id).deadline!!.let { it.date to it.time })
        assertEquals(1, count("late", moved), "the work now ends after its deadline")
        assertTrue(task(id).deadlineMoves.isEmpty())
    }

    @Test fun laterTodayFillsTheFreeTimeInOrder() = scenario {
        run(CreateTask("Meeting", block = at("2026-12-15", "10:30")))
        val a = run(CreateTask("A", block = at("2026-12-14", "08:00", 45)))
        val b = run(CreateTask("B", block = at("2026-12-14", "09:00", 30)))
        val long = run(CreateTask("Long", block = at("2026-12-14", "10:00", 720)))
        val due = run(CreateTask("Due", deadline = Deadline("2026-12-14", "17:00")))
        now += 2.minutes
        catchUp("2026-12-15", CatchUpItem(a), CatchUpItem(b), CatchUpItem(long), CatchUpItem(due))
        assertEquals("11:30", task(a).blocks.single().time, "10:15 would run into the meeting")
        assertEquals("12:15", task(b).blocks.single().time)
        assertNull(task(long).blocks.single().time, "what no longer fits today becomes all-day work")
        assertEquals("2026-12-15" to null, task(due).deadline!!.let { it.date to it.time })
        assertTrue(focus().missed.isEmpty() && plan("2026-12-15").overdue.isEmpty())
    }

    @Test fun aChosenTimeIsUsedExactly() = scenario {
        run(CreateTask("Meeting", block = at("2026-12-17", "09:00")))
        val a = run(CreateTask("A", block = at("2026-12-14", "08:00", 45), deadline = Deadline("2026-12-14", "12:00")))
        val b = run(CreateTask("B", deadline = Deadline("2026-12-14")))
        catchUp("2026-12-17", CatchUpItem(a), CatchUpItem(b), time = "09:00")
        assertEquals("09:00", task(a).blocks.single().time)
        assertNull(task(a).deadline!!.time, "work and its deadline must not land on the same minute")
        assertEquals("09:00", task(b).deadline!!.time)
    }

    @Test fun catchingUpARepeatMovesOnlyThatDate() = scenario {
        val gym = run(CreateTask("Gym", block = at("2026-12-10", "07:00"), repeatRule = RepeatRule("daily", "2026-12-10")))
        val rule = task(gym).repeatRule
        catchUp("2026-12-17", CatchUpItem(gym, "$gym@2026-12-15"))
        assertEquals(rule, task(gym).repeatRule)
        assertEquals(setOf("$gym@2026-12-15", "$gym@2026-12-17"), plan("2026-12-17").days.single().events.map { it.occurrenceId }.toSet())
        assertEquals("$gym@2026-12-16", plan("2026-12-16").days.single().events.single().occurrenceId)
        val bills = run(CreateTask("Bills", deadline = Deadline("2026-12-12"), repeatRule = RepeatRule("daily", "2026-12-12")))
        assertEquals(3, task(bills).missed)
        val moved = catchUp("2026-12-16", CatchUpItem(bills, "$bills@2026-12-14"))
        assertEquals(1, count("left", moved), "the two older misses are still open")
        assertEquals(2, task(bills).missed)
    }

    @Test fun catchingUpKeepsTheRepeatsOwnTimeZone() = scenario {
        val rule = RepeatRule("daily", "2026-12-14", times = listOf("09:00"), zone = "Europe/London")
        val call = run(CreateTask("London call", block = at("2026-12-14", "09:00").copy(zone = "Europe/London"), repeatRule = rule))
        catchUp("2026-12-17", CatchUpItem(call, "$call@2026-12-14T09:00"))
        val moved = store.occurrence(call, "$call@2026-12-14T09:00")!!
        assertEquals("2026-12-17 09:00 Europe/London", moved.start.let { "${it.date} ${it.time} ${it.zone}" })
        assertEquals("2026-12-17 09:00 Europe/London", moved.blocks.single().let { "${it.date} ${it.time} ${it.zone}" })
    }

    // Deadlines

    @Test fun aDeadlineWithoutATimeMeansTheEndOfTheDay() {
        var clock = Instant.parse("2026-12-15T18:29:00Z") // 23:59 in Kolkata
        var zone = TimeZone.of("Asia/Kolkata")
        val due = Deadline("2026-12-15").resolved(zone)
        assertNull(due.time)
        assertFalse(due.isOverdue(clock, zone))
        clock += 1.minutes
        assertTrue(due.isOverdue(clock, zone))
        zone = TimeZone.of("America/New_York") // still 15 December there
        assertFalse(due.isOverdue(clock, zone))
        assertEquals(LocalDate(2026, 12, 15), due.localDate(zone))
    }

    @Test fun suggestedWorkLeavesRoomBeforeTheDeadline() = scenario {
        fun suggest(due: Deadline?, minutes: Int = 60) =
            codec.decodeFromString<Deadline>(store.suggestWork(due?.let { codec.encodeToString(Deadline.serializer(), it) }, minutes)).let { it.date to it.time }
        assertEquals("2026-12-15" to "11:00", suggest(null))
        assertEquals("2026-12-17" to "09:00", suggest(Deadline("2026-12-18")))
        assertEquals("2026-12-15" to "11:00", suggest(Deadline("2026-12-16", "17:00")), "yesterday morning of tomorrow is already past")
        assertEquals("2026-12-15" to "11:00", suggest(Deadline("2026-12-15")))
        assertEquals("2026-12-15" to "10:20", suggest(Deadline("2026-12-15", "11:20")))
        now += 13.hours // 23:00, no room left tonight
        assertEquals("2026-12-16" to "09:00", suggest(null))
        assertEquals("2026-12-16" to "09:00", suggest(Deadline("2026-12-16")))
    }

    @Test fun postponingARepeatKeepsItsDeadlineWhenWorkIsSeparate() = scenario {
        val rule = RepeatRule("weekly", "2026-12-15", weekdays = listOf(3))
        val report = run(CreateTask("Report", block = at("2026-12-15", "14:00"), deadline = Deadline("2026-12-18", "17:00"), repeatRule = rule))
        run(EditOccurrence(report, "$report@2026-12-15", "postponed", start = Deadline("2026-12-16")))
        assertEquals("2026-12-16", task(report).blocks.single().date)
        assertEquals("2026-12-18", task(report).deadline!!.date)
        val bill = run(CreateTask("Bill", deadline = Deadline("2026-12-15"), repeatRule = rule))
        run(EditOccurrence(bill, "$bill@2026-12-15", "postponed", start = Deadline("2026-12-17")))
        assertEquals("2026-12-17", task(bill).deadline!!.date)
    }

    // Reminders

    @Test fun choosingNoReminderAddsNone() = scenario {
        val none = run(CreateTask("Quiet", deadline = Deadline("2026-12-16", "15:00"), block = at("2026-12-16", "11:00"), alerts = emptyList()))
        assertTrue(task(none).alerts.isEmpty())
        val usual = run(CreateTask("Usual", deadline = Deadline("2026-12-16", "15:00")))
        assertEquals(1, task(usual).alerts.size)
        val repeat = run(CreateTask("Vitamins", repeatRule = RepeatRule("daily", "2026-12-15", times = listOf("21:00")), alerts = emptyList()))
        assertTrue(task(repeat).alerts.isEmpty())
    }

    @Test fun aReminderUsesTheDayItNames() = scenario {
        fun alert(text: String) = codec.decodeFromString<ParsedCapture>(store.parse(text)).let { p ->
            Instant.fromEpochMilliseconds(p.alerts.single().epochMillis!!).toLocalDateTime(TimeZone.of("Asia/Kolkata")).toString() to p.deadline?.date }
        assertEquals("2026-12-16T09:00" to "2026-12-18", alert("Essay Friday 5pm remind me at Wed 9am"))
        assertEquals("2026-12-16T09:00" to "2026-12-18", alert("Essay Friday 5pm remind me at 9am tomorrow"))
        assertEquals("2026-12-18T09:00" to "2026-12-18", alert("Essay Friday 5pm remind me at 9am"))
    }

    // Projects with a repeating step

    @Test fun aProjectFinishesOnceItsRepeatingStepHasEnded() = scenario {
        val project = run(CreateTask("Placement prep", steps = listOf("Resume")))
        val resume = snapshot().tasks.single { it.title == "Resume" }.id
        val practice = run(CreateTask("Practice", parentId = project, repeatRule = RepeatRule("daily", "2026-12-15", until = "2026-12-16")))
        run(CompleteTasks(listOf(resume), true))
        assertEquals(1 to 2, task(project).let { it.completed to it.total })
        run(CompleteTasks(listOf(practice), true))
        assertFalse(task(project).done, "tomorrow's practice is still open")
        now += 1.days
        run(CompleteTasks(listOf(practice), true))
        assertTrue(task(project).done)
        run(SetRepeat(practice, RepeatRule("daily", "2026-12-15", until = "2026-12-20")))
        assertFalse(task(project).done, "extending the repeat reopens the project")
    }

    @Test fun finishingAProjectEndsItsRepeatsInOneUndo() = scenario {
        val project = run(CreateTask("Placement prep", steps = listOf("Resume")))
        val practice = run(CreateTask("Practice", parentId = project, deadline = Deadline("2026-12-12"),
            repeatRule = RepeatRule("daily", "2026-12-12")))
        val paused = run(CreateTask("Mock interviews", parentId = project, repeatRule = RepeatRule("weekly", "2026-12-15")))
        run(PauseSeries(paused, true))
        val before = snapshot()
        val done = json(store.finish(listOf(project), false))
        assertTrue(done.ok, "$done")
        assertTrue(task(project).done)
        assertTrue(plan("2026-12-15").overdue.isEmpty())
        now += 3.days
        assertTrue(plan("2026-12-18").days.single().events.isEmpty() && plan("2026-12-18").overdue.isEmpty())
        now -= 3.days
        assertTrue(undo(done.change).ok)
        assertEquals(before.tasks, snapshot().tasks)
        assertFalse(task(practice).done)
    }

    @Test fun finishingLogsTheLinkedTrackerAndUndoTakesItBack() = scenario {
        val reading = run(SaveTracker(Tracker("", "Reading", listOf(TrackField("pages", "Pages", "number")))))
        val chapter = run(CreateTask("Read a chapter"))
        run(LinkTracker(chapter, reading, listOf(TrackValue("pages", "10"))))
        fun logged() = snapshot().tracking!!.entries.filter { it.trackerId == reading }.map { it.value("pages") }
        val done = json(store.finish(listOf(chapter), false))
        assertTrue(done.ok, "$done")
        assertEquals(listOf<String?>("10"), logged())
        assertTrue(undo(done.change).ok)
        assertTrue(logged().isEmpty())
    }

    @Test fun finishingAsksAboutWaitingTasksFirst() = scenario {
        val project = run(CreateTask("Move house", steps = listOf("Pack")))
        val lease = run(CreateTask("Sign lease"))
        run(AddDependency(lease, project))
        val refused = json(store.finish(listOf(project), false))
        assertEquals("Complete anyway?", refused.getValue("error").jsonPrimitive.content)
        assertEquals(listOf("Sign lease"), refused.getValue("waitingOn").jsonArray.map { it.jsonPrimitive.content })
        assertTrue(json(store.finish(listOf(project), true)).ok)
        assertTrue(task(project).done)
    }

    // Tracker templates

    @Test fun everyStarterSitsInOneGroup() = scenario {
        val data = snapshot().tracking!!
        assertEquals(listOf("Health & body", "Movement & mind", "Learning & hobbies", "Money"), data.starterGroups.map { it.name })
        val grouped = data.starterGroups.flatMap { it.kinds }
        assertEquals(grouped.distinct(), grouped)
        assertEquals(data.starters.mapNotNull { it.starterKind }.toSet(), grouped.toSet())
    }
}
