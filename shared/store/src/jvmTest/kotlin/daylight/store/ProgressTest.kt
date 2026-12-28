package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.test.*

/** My progress against a library counted by hand. Weeks start on Monday: 7 and 14 December 2026 are Mondays. */
class ProgressTest {
    private var zone = TimeZone.of("Asia/Kolkata")
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally { driver.close() }
    }

    private fun Rig.at(day: Int, hour: Int, minute: Int = 0, month: Int = 12) { now = LocalDateTime(2026, month, day, hour, minute).toInstant(zone) }
    private fun read(store: DaylightStore, request: ProgressRequest): ProgressView {
        val answer = codec.parseToJsonElement(store.progress(codec.encodeToString(request))).jsonObject
        assertEquals("true", answer["ok"].toString(), "$answer")
        return codec.decodeFromJsonElement(answer.getValue("progress"))
    }
    private fun Rig.progress(request: ProgressRequest) = read(store, request)
    private fun Rig.day(day: Int) = progress(ProgressRequest("day", "2026-12-" + "$day".padStart(2, '0')))
    private fun Rig.done(vararg ids: String) = run(CompleteTasks(ids.toList(), true))
    private fun Rig.doneOn(id: String, day: Int) = run(CompleteTasks(listOf(id), true, occurrenceId = on(id, day)))
    private fun on(id: String, day: Int) = "$id@2026-12-" + "$day".padStart(2, '0')
    private fun block(day: Int, time: String, minutes: Int) = WorkBlock(date = "2026-12-" + "$day".padStart(2, '0'), time = time, durationMin = minutes)
    private fun due(day: Int, time: String? = null) = Deadline("2026-12-" + "$day".padStart(2, '0'), time)
    private fun same(expected: List<String>, actual: List<String>, what: String = "") = assertEquals(expected.sorted(), actual.sorted(), what)
    private fun ProgressView.change(what: String) = changes.single { it.what == what }

    /** Two weeks of work, one step at a time. It ends on Tuesday 15 December at 10:00. */
    private inner class Library(rig: Rig) {
        val study: String; val home: String; val hidden: String
        val essay: String; val slides: String; val groceries: String; val fees: String; val gym: String
        val report: String; val send: String; val diary: String; val bank: String
        val mock: String; val email: String; val revise: String; val laundry: String

        init { with(rig) {
            at(6, 20); restart()
            study = run(CreateList("Study")); home = run(CreateList("Home"))
            unlock(true)
            hidden = run(CreateList("Personal", isPrivate = true))
            diary = run(CreateTask("Diary", hidden, block = block(7, "20:00", 30)))
            essay = run(CreateTask("Essay", study, tags = listOf("uni"), priority = "high", block = block(7, "09:00", 60), deadline = due(9)))
            slides = run(CreateTask("Slides", study, block = block(7, "09:30", 60)))
            groceries = run(CreateTask("Groceries", home, deadline = due(7)))
            fees = run(CreateTask("Fees", home, deadline = due(12)))
            gym = run(CreateTask("Gym", block = block(7, "07:00", 45), repeatRule = RepeatRule("daily", "2026-12-07"), steps = listOf("Warm up")))
            report = run(CreateTask("Report", study, steps = listOf("Outline")))
            send = run(CreateTask("Send", parentId = report, deadline = due(8)))
            at(7, 8); doneOn(gym, 7)
            at(7, 11); done(essay)
            at(7, 12); bank = run(CreateTask("Call the bank", deadline = due(7)))
            at(7, 13); done(bank)
            at(8, 7, 30); run(EditBlock(slides, task(slides).blocks.single().copy(date = "2026-12-09", time = "10:00")))
            at(8, 8); run(EditOccurrence(gym, on(gym, 8), "skipped"))
            at(8, 10); done(send)
            at(9, 9); run(EditBlock(slides, task(slides).blocks.single().copy(date = "2026-12-10")))
            at(9, 10); done(groceries)
            at(10, 8); doneOn(gym, 10)
            at(10, 10, 30); done(slides); run(Undo)
            at(11, 21); doneOn(gym, 11)
            at(13, 20)
            mock = run(CreateTask("Mock test", study, block = block(14, "09:00", 120)))
            email = run(CreateTask("Email", block = block(14, "12:00", 30)))
            revise = run(CreateTask("Revise", study, tags = listOf("uni"), deadline = due(17)))
            laundry = run(CreateTask("Laundry", home, block = block(15, "18:00", 60)))
            at(14, 8); doneOn(gym, 14)
            at(14, 11); done(mock)
            at(15, 8); doneOn(gym, 15)
            at(15, 10)
            unlock(false)
        } }
    }

    @Test fun oneDayAtATime() = scenario { with(Library(this)) {
        day(7).current.let {
            same(listOf(essay, slides, groceries, on(gym, 7)), it.planned)
            same(listOf(essay, on(gym, 7)), it.done)
            assertEquals(50, it.percent)
            same(listOf(bank), it.added)
            same(listOf(essay, on(gym, 7), bank), it.finished)
            same(listOf(slides, groceries), it.carriedOver)
            same(listOf(bank), it.onTime); same(listOf(groceries), it.late)
            assertEquals(105 to 30, it.minutes to it.privateMinutes)
            assertEquals(1, it.privateCount)
            assertFalse(it.partial)
        }
        day(8).current.let {
            same(listOf(send), it.planned, "a skipped date leaves the total")
            assertEquals(100, it.percent)
            same(listOf(on(gym, 8)), it.skipped)
            same(listOf(slides), it.postponed)
            assertTrue(it.carriedOver.isEmpty() && it.missed.isEmpty())
        }
        day(9).current.let {
            same(listOf(essay, slides, on(gym, 9)), it.planned)
            assertEquals(33, it.percent, "the essay was finished before its day")
            same(listOf(groceries), it.finished)
            same(listOf(on(gym, 9)), it.missed)
            assertTrue(it.carriedOver.isEmpty(), "moved before the day was over")
            assertEquals(45, it.minutes)
        }
        day(10).current.let {
            same(listOf(slides, on(gym, 10)), it.planned)
            same(listOf(on(gym, 10)), it.finished, "undone work does not count")
            same(listOf(slides), it.carriedOver)
        }
        assertEquals("2026-12-06", day(7).earlier.start)
        day(6).current.let { assertNull(it.percent); assertTrue(it.planned.isEmpty()) }
    } }

    @Test fun aWholeWeek() = scenario { with(Library(this)) {
        val view = progress(ProgressRequest("week", "2026-12-09"))
        with(view.current) {
            assertEquals("2026-12-07" to "2026-12-13", start to end)
            assertEquals(7, length)
            same(listOf(essay, slides, groceries, fees, send) + listOf(7, 9, 10, 11, 12, 13).map { on(gym, it) }, planned)
            same(listOf(essay, groceries, send) + listOf(7, 10, 11).map { on(gym, it) }, done)
            assertEquals(55, percent)
            same(listOf(essay, bank, groceries, send) + listOf(7, 10, 11).map { on(gym, it) }, finished)
            same(listOf(bank), added)
            same(listOf(essay, bank, send), onTime); same(listOf(groceries, fees), late)
            assertEquals(60, onTimePercent)
            same(listOf(7, 10, 11).map { on(gym, it) }, noDeadline)
            same(listOf(slides), postponed); same(listOf(slides), postponedOften)
            same(listOf(slides, groceries, fees), carriedOver)
            same(listOf(9, 12, 13).map { on(gym, it) }, missed)
            same(listOf(on(gym, 8)), skipped)
            same(listOf(slides, fees) + listOf(9, 12, 13).map { on(gym, it) }, remaining)
            assertTrue(ahead.isEmpty())
            assertEquals(60 + 60 + 6 * 45, minutes)
            assertEquals(30 to 1, privateMinutes to privateCount)
            assertEquals(listOf(2, 1, 1, 1, 1, 0, 0), days.map { it.done.size })
            assertEquals(listOf("2026-12-07", "2026-12-10"), busiest.take(2))
            byList.single { it.key == study }.let { assertEquals(120, it.minutes); same(listOf(essay, slides, send), it.planned); same(listOf(essay, send), it.done) }
            byList.single { it.key == null }.let { assertEquals(270, it.minutes) }
            byPriority.single { it.key == "high" }.let { assertEquals(60, it.minutes); same(listOf(essay), it.planned) }
            assertFalse(approximate)
        }
        assertFalse(view.earlier.approximate, "there was nothing before the app was used")
        assertTrue(view.change("done").nothing && view.change("onTime").nothing)
        assertNull(view.now)
        assertFalse(report in codec.encodeToString(view), "a project without a date of its own is no item")
    } }

    @Test fun halfAWeekAgainstTheSameHalf() = scenario { with(Library(this)) {
        val view = progress(ProgressRequest("week"))
        with(view.current) {
            assertTrue(partial)
            assertEquals(2, length)
            same(listOf(mock, email, laundry, on(gym, 14), on(gym, 15)), planned)
            same(listOf(mock, on(gym, 14), on(gym, 15)), done)
            assertEquals(60, percent)
            same(listOf(revise) + (16..20).map { on(gym, it) }, ahead)
            same(listOf(email, laundry, revise) + (16..20).map { on(gym, it) }, remaining)
            same(listOf(email), carriedOver, "today is not over")
            assertEquals(120 + 30 + 60 + 90 to 5 * 45, minutes to minutesAhead)
        }
        with(view.earlier) {
            assertEquals("2026-12-07" to "2026-12-13", start to end)
            assertTrue(partial)
            assertEquals(2, length)
            same(listOf(essay, slides, groceries, send, on(gym, 7)), planned)
            same(listOf(essay, send, on(gym, 7)), done)
            assertEquals(60, percent)
            same(listOf(essay, send, on(gym, 7), bank), finished)
            same(listOf(slides), postponed); assertTrue(postponedOften.isEmpty())
        }
        view.change("done").let { assertEquals(0 to null, it.points to it.better) }
        view.change("finished").let { assertEquals(listOf(3, 4, -1), listOf(it.now, it.before, it.difference)); assertEquals(false, it.better) }
        view.change("postponed").let { assertEquals(true, it.better) }
        assertTrue(view.sameLength)
        assertTrue(view.enoughData)
        val now = view.now!!
        same(listOf(fees), now.overdue); same(listOf(revise), now.coming); same(listOf(email), now.carriedOver)
        assertEquals(now, progress(ProgressRequest("day")).now)
        val today = progress(ProgressRequest("day", against = "lastWeek"))
        assertEquals("2026-12-08" to "2026-12-08", today.earlier.start to today.earlier.end)
        same(listOf(send), today.earlier.finished)
        same(listOf(laundry, on(gym, 15)), today.current.planned)
    } }

    @Test fun filtersNarrowEveryNumber() = scenario { with(Library(this)) {
        val week = ProgressRequest("week", "2026-12-09")
        progress(week.copy(listId = study)).current.let {
            same(listOf(essay, slides, send), it.planned); assertEquals(67, it.percent)
            assertEquals(120, it.minutes)
            assertEquals(105 + 30, it.days.first().load, "the day itself is as full as before")
            assertEquals(0 to 0, it.privateMinutes to it.privateCount)
        }
        same(listOf(essay), progress(week.copy(tag = "UNI")).current.planned)
        same(listOf(essay), progress(week.copy(priority = "high")).current.planned)
        progress(week.copy(listId = hidden)).current.let { assertTrue(it.planned.isEmpty()); assertEquals(0, it.privateMinutes) }
        same(listOf(revise), progress(ProgressRequest("week", tag = "uni")).now!!.coming)
        assertTrue(progress(ProgressRequest("week", tag = "uni")).now!!.overdue.isEmpty())
    } }

    @Test fun lockedPrivateWorkIsMinutesAndACount() = scenario { with(Library(this)) {
        val request = codec.encodeToString(ProgressRequest("week", "2026-12-09"))
        store.progress(request).let { assertFalse(diary in it || hidden in it) }
        unlock(true)
        day(7).current.let {
            assertTrue(diary in it.planned)
            assertEquals(135 to 0, it.minutes to it.privateMinutes)
            assertEquals(40, it.percent)
        }
    } }

    @Test fun minutesAndDaysAgreeWithThePlanner() = scenario { with(Library(this)) {
        for (open in listOf(false, true)) {
            unlock(open)
            val plan = codec.decodeFromString<Plan>(store.plan("2026-12-07", "2026-12-20", null, null))
            val days = progress(ProgressRequest("custom", start = "2026-12-07", end = "2026-12-20")).current.days
            assertEquals(plan.days.map { it.minutes }, days.map { it.load })
            assertEquals(plan.days.map { it.date }, days.map { it.date })
            assertEquals(plan.days.map { it.privateCount }, days.map { it.privateCount })
        }
        val today = codec.decodeFromString<Plan>(store.plan("2026-12-15", "2026-12-15", null, null))
        same(today.overdue.map { it.occurrenceId ?: it.taskId }, day(15).now!!.overdue)
    } }

    /** The screens that are there already count some things their own way. They keep their numbers for now; this shows by how much. */
    @Test fun whereTheOlderScreensDiffer() = scenario { with(Library(this)) {
        fun plan(from: Int, to: Int) = codec.decodeFromString<Plan>(store.plan(on("", from).drop(1), on("", to).drop(1), null, null))
        val outline = snapshot().tasks.single { it.title == "Outline" }.id
        done(outline)
        val book = run(CreateList("Course")); val exam = run(CreateTask("Exam", book, block = block(15, "20:00", 60)))
        done(exam)
        // Month counts a step without a date beside its project.
        assertEquals(13 to 12, plan(1, 31).completed to progress(ProgressRequest("month")).current.finished.size)
        // The widget adds what is overdue, and what came during the day, to today's total.
        val events = plan(15, 15).let { p -> (p.overdue + p.days.single().events).filter { !it.locked }.distinctBy { it.occurrenceId ?: it.taskId } }
        assertEquals(2 to 4, events.count { it.done } to events.size)
        day(15).current.let { assertEquals(listOf(1, 2, 1), listOf(it.done.size, it.planned.size, it.added.size)) }
        // Plan drops an archived list from days gone by, and measures them by the capacity of now.
        run(EditList(book, archived = true))
        at(16, 10)
        assertEquals(105 to 165, plan(15, 15).minutes to day(15).current.minutes)
        store.saveCapacity("[60,60,60,60,60,60,60]")
        assertEquals(60 to 360, plan(14, 14).days.single().capacity to day(14).current.days.single().capacity)
    } }

    @Test fun overloadedDaysFindRoom() = scenario {
        at(14, 9)
        assertTrue("\"ok\":true" in store.saveCapacity("[0,120,120,120,120,null,120]"))
        val a = run(CreateTask("A", block = block(15, "09:00", 90)))
        val b = run(CreateTask("B", block = block(15, "10:00", 90)))
        run(CreateTask("C", block = block(16, "09:00", 90)))
        run(CreateTask("D", block = block(18, "09:00", 600)))
        at(15, 8)
        val goal = codec.encodeToString(GoalInput(metric = "overload", target = 1.0, period = "week", atMost = true))
        assertTrue("\"ok\":true" in store.saveGoal(goal))
        fun goal() = codec.decodeFromJsonElement<List<GoalView>>(codec.parseToJsonElement(store.goals(null)).jsonObject.getValue("goals")).single()
        with(progress(ProgressRequest("week")).current) {
            assertEquals(listOf("2026-12-15"), overloaded, "a day without a capacity is never too full")
            days[1].let { assertEquals(180 to 60, it.load to it.over); assertEquals(RoomDay("2026-12-17", 120), it.room) }
            assertNull(days[4].capacity); assertTrue(days[6].closed)
            assertEquals(listOf(Conflict(a, b, listOf("2026-12-15"))), conflicts)
            assertTrue(repeatedConflicts.isEmpty())
        }
        goal().result.let { assertEquals(1.0, it.value); assertEquals(true to false, it.onTarget to it.met); assertNull(it.percent) }
        run(CreateTask("E", block = block(17, "06:00", 121)))
        assertEquals(false, goal().result.onTarget)
        assertEquals("2026-12-19", progress(ProgressRequest("week")).current.days[1].room!!.date)
        // A new capacity leaves the days before it alone.
        at(16, 9)
        assertTrue("\"ok\":true" in store.saveCapacity("[0,600,600,600,600,600,600]"))
        with(progress(ProgressRequest("week")).current) {
            assertEquals(120 to 60, days[1].capacity to days[1].over)
            assertEquals(600 to 0, days[3].capacity to days[3].over)
            assertNull(days[1].room, "that day is over")
        }
    }

    @Test fun twoRepeatsAtOneTimeAreARepeatedConflict() = scenario {
        at(13, 9)
        val a = run(CreateTask("Class", block = block(14, "09:00", 60), repeatRule = RepeatRule("daily", "2026-12-14", count = 3)))
        val b = run(CreateTask("Shift", block = block(15, "09:30", 60), repeatRule = RepeatRule("daily", "2026-12-15", count = 3)))
        with(progress(ProgressRequest("week", "2026-12-15")).current) {
            assertEquals(2, conflicts.size)
            assertEquals(listOf("2026-12-15", "2026-12-16"), repeatedConflicts.single().dates)
            same(listOf(a, b), repeatedConflicts.single().let { listOf(it.first, it.second) })
        }
    }

    @Test fun plannedTimeGoalsCountTheWholePeriod() = scenario {
        at(14, 9)
        val saved = store.saveGoal(codec.encodeToString(GoalInput(metric = "planned", target = 180.0, period = "week", tag = "study")))
        assertTrue("\"ok\":true" in saved, saved)
        fun goal() = codec.decodeFromJsonElement<List<GoalView>>(codec.parseToJsonElement(store.goals(null)).jsonObject.getValue("goals")).single().result
        val a = run(CreateTask("Read", tags = listOf("study"), block = block(18, "09:00", 90)))
        run(CreateTask("Cook", block = block(18, "12:00", 90)))
        goal().let { assertEquals(90.0 to 50, it.value to it.percent); assertEquals(listOf(a), it.ids); assertEquals(false, it.met) }
        run(ScheduleBlocks(listOf(a), block(19, "09:00", 90)))
        goal().let { assertEquals(180.0 to true, it.value to it.met) }
        assertFalse("\"ok\":true" in store.saveGoal(codec.encodeToString(GoalInput(metric = "overload", target = 1.0, period = "week", tag = "study"))))
    }

    @Test fun monthsOfDifferentLengthShowDailyRates() = scenario {
        at(1, 9, month = 11)
        val ids = List(12) { run(CreateTask("T$it")) }
        for (i in 0..5) { at(2 + i, 9, month = 11); done(ids[i]) }
        for (i in 6..11) { at(2 + i, 9); done(ids[i]) }
        at(4, 9, month = 1); now = LocalDateTime(2027, 1, 4, 9, 0).toInstant(zone)
        val view = progress(ProgressRequest("month", "2026-12-20"))
        assertEquals("2026-11-01" to "2026-11-30", view.earlier.start to view.earlier.end)
        assertEquals(31 to 30, view.current.length to view.earlier.length)
        assertFalse(view.sameLength)
        view.change("finished").let {
            assertEquals(0, it.difference)
            assertEquals(6 / 31.0, it.nowPerDay, 1e-9); assertEquals(6 / 30.0, it.beforePerDay, 1e-9)
        }
        val custom = progress(ProgressRequest("custom", start = "2026-12-08", end = "2026-12-09", against = "custom", againstStart = "2026-11-02", againstEnd = "2026-11-05"))
        assertEquals(2 to 4, custom.current.finished.size to custom.earlier.finished.size)
        val before = progress(ProgressRequest("custom", start = "2026-12-08", end = "2026-12-10"))
        assertEquals("2026-12-05" to "2026-12-07", before.earlier.start to before.earlier.end)
        for (bad in listOf(ProgressRequest("custom", start = "2026-12-08"), ProgressRequest("custom", start = "2026-12-08", end = "2026-12-01"),
            ProgressRequest("custom", start = "2020-01-01", end = "2026-12-01"), ProgressRequest("year")))
            assertTrue("\"ok\":false" in store.progress(codec.encodeToString(bad)), "$bad")
    }

    /** Tuesday 15 December. Everything on days to come lies ahead, and there is nothing yet to compare. */
    @Test fun daysToComeAreAllAhead() = scenario { with(Library(this)) {
        val exam = run(CreateTask("Exam form", study, block = block(22, "10:00", 90), deadline = due(23)))
        for (request in listOf(ProgressRequest("day", "2026-12-22"), ProgressRequest("week", "2026-12-21"), ProgressRequest("week", "2026-12-28"),
            ProgressRequest("month", "2027-01-05"), ProgressRequest("custom", start = "2026-12-20", end = "2027-01-09"))) {
            val view = progress(request)
            val p = view.current
            assertEquals(0, p.length, "$request")
            assertNull(p.percent)
            same(emptyList(), p.planned + p.finished + p.added + p.late + p.carriedOver + p.missed)
            assertEquals(0, p.minutes)
            assertEquals(p.days.sumOf { it.minutes }, p.minutesAhead)
            assertTrue(p.ahead.isNotEmpty())
            assertTrue((view.changes + view.focus!!).all { it.nothing && it.difference == 0 }, "$request ${view.changes}")
        }
        val week = progress(ProgressRequest("week", "2026-12-21")).current
        same((21..27).map { on(gym, it) } + exam, week.ahead)
        assertEquals(7 * 45 + 90, week.minutesAhead)
        // Tomorrow has always worked, and says the same.
        assertTrue(progress(ProgressRequest("day", "2026-12-16")).changes.all { it.nothing })
        // A deadline there that is already met still counts as met.
        done(exam)
        same(listOf(exam), progress(ProgressRequest("week", "2026-12-21")).current.onTime)
    } }

    @Test fun anEmptyPeriodSaysSo() = scenario {
        val view = progress(ProgressRequest("week"))
        assertNull(view.current.percent); assertNull(view.current.onTimePercent)
        assertTrue(view.changes.all { it.nothing && it.better == null })
        assertFalse(view.enoughData)
        assertEquals(ProgressNow(emptyList(), emptyList(), emptyList()), view.now)
    }

    @Test fun trendsWaitForFiveFinishedItemsAndSevenDays() = scenario {
        at(7, 9)
        val ids = List(5) { run(CreateTask("T$it", tags = if (it == 0) listOf("x") else emptyList())) }
        for (id in ids.take(4)) done(id)
        at(13, 9)
        assertFalse(progress(ProgressRequest("week")).enoughData)
        done(ids[4])
        assertTrue(progress(ProgressRequest("week")).enoughData)
        assertFalse(progress(ProgressRequest("week", tag = "x")).enoughData)
        run(DeleteTasks(listOf(ids[0])))
        assertTrue(progress(ProgressRequest("week")).enoughData)
        assertEquals(listOf(ids[0]), progress(ProgressRequest("week")).deleted)
    }

    @Test fun movedAndReplacedSeriesKeepThePastTheyHad() = scenario {
        at(7, 6)
        val gym = run(CreateTask("Gym", block = block(7, "07:00", 60), repeatRule = RepeatRule("daily", "2026-12-07")))
        at(9, 12)
        run(SetRepeat(gym, RepeatRule("weekly", "2026-12-07", weekdays = listOf(2)), on(gym, 9), "all"))
        at(10, 12)
        val days = progress(ProgressRequest("week")).current.days
        same(listOf(on(gym, 8)), days[1].planned, "Tuesday had it when Tuesday began")
        same(listOf(on(gym, 9)), days[2].planned)
        assertTrue(days[3].planned.isEmpty())
        same(listOf(on(gym, 8)), days[1].missed)
        assertTrue(days[2].missed.isEmpty(), "it was taken off that day before the day was over")
    }

    @Test fun aSeriesPushedLaterIsOnePostponement() = scenario {
        at(6, 20)
        val gym = run(CreateTask("Gym", block = block(7, "07:00", 60), repeatRule = RepeatRule("daily", "2026-12-07")))
        val rent = run(CreateTask("Rent", deadline = due(7), repeatRule = RepeatRule("weekly", "2026-12-07")))
        at(7, 6)
        val before = progress(ProgressRequest("week"))
        at(8, 12)
        run(EditBlock(gym, task(gym).blocks.single().copy(date = "2026-12-08", time = "18:00"), on(gym, 8), "all"))
        assertTrue("\"ok\":true" in store.setDeadline("""{"id":"$rent","deadline":{"date":"2026-12-09"},"scope":"all","occurrenceId":"${on(rent, 7)}"}"""))
        with(progress(ProgressRequest("week")).current) {
            same(listOf(gym, rent), postponed, "not one for each date")
            assertTrue(postponedOften.isEmpty())
            same(listOf(on(gym, 7), on(rent, 7)), days[0].planned, "Monday began with the old deadline")
            same(listOf(on(gym, 7), on(rent, 7)), days[0].missed)
            assertTrue(on(rent, 7) in days[2].planned)
        }
        run(EditBlock(gym, task(gym).blocks.single().copy(date = "2026-12-08", time = "06:00"), on(gym, 8), "all"))
        same(listOf(gym, rent), progress(ProgressRequest("week")).current.postponed, "earlier is not postponed")
        run(Undo); run(Undo); run(Undo)
        at(7, 6)
        assertEquals(before, progress(ProgressRequest("week")))
    }

    @Test fun aRestoredLibraryShowsTheSame() = scenario { with(Library(this)) {
        val view = progress(ProgressRequest("week"))
        val file = backupResult(store.exportBackup(false, "1.4")).data!!
        val rows = store.readRows()
        restart()
        assertEquals(view, progress(ProgressRequest("week")))
        assertEquals(rows, store.readRows(), "reading changes nothing")
        backupResult(store.restoreBackup(file, true))
        val again = progress(ProgressRequest("week"))
        same(view.current.done, again.current.done); same(view.current.planned, again.current.planned)
        assertEquals(0, again.earlier.privateMinutes, "the file was made without Private")
        assertFalse(again.current.approximate)
    } }

    @Test fun archivedAndDeletedWorkStaysInThePast() = scenario {
        at(7, 9)
        val list = run(CreateList("Course"))
        at(7, 9)
        val a = run(CreateTask("A", list, deadline = due(8))); val b = run(CreateTask("B", deadline = due(8))); val c = run(CreateTask("C", deadline = due(8)))
        at(8, 10); done(a, b)
        at(10, 9)
        run(EditList(list, archived = true)); run(DeleteTasks(listOf(b, c)))
        same(listOf(a, b, c), day(8).current.planned)
        same(listOf(a, b), day(8).current.done)
        same(listOf(b, c), day(8).deleted)
        same(listOf(c), day(8).current.late)
        run(DeleteNow(b, true))
        same(listOf(a, c), day(8).current.planned, "what is gone for good leaves the totals")
        // Today's plan has neither.
        assertTrue(day(10).current.planned.isEmpty())
    }

    @Test fun finishedWhereYouWere() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            val york = TimeZone.of("America/New_York")
            var here = york
            var now = LocalDateTime(2026, 12, 14, 8, 0).toInstant(york)
            val store = DaylightStore(DaylightDatabase(driver), Environment({ now }, { here }))
            fun run(command: Command) = codec.parseToJsonElement(store.execute(codec.encodeToString(command))).jsonObject.getValue("id").jsonPrimitive.content
            val id = run(CreateTask("Pack", deadline = due(14)))
            now = LocalDateTime(2026, 12, 14, 23, 30).toInstant(york)
            run(CompleteTasks(listOf(id), true))
            here = TimeZone.of("Asia/Kolkata")
            now = LocalDateTime(2026, 12, 16, 9, 0).toInstant(here)
            read(store, ProgressRequest("day", "2026-12-14")).current.let {
                assertEquals(listOf(id), it.finished); assertEquals(listOf(id), it.onTime)
            }
            assertTrue(read(store, ProgressRequest("day", "2026-12-15")).current.finished.isEmpty())
            val plan = codec.decodeFromString<Plan>(store.plan("2026-12-14", "2026-12-15", null, null))
            assertEquals(listOf(0, 1), plan.days.map { it.completed }, "the Month screen still counts it where the phone is now")
        } finally { driver.close() }
    }

    @Test fun pinnedGoalsComeAlongAndLastMonthKeepsItsTarget() = scenario {
        at(9, 9, month = 11)
        fun save(input: GoalInput) = codec.parseToJsonElement(store.saveGoal(codec.encodeToString(input))).jsonObject.getValue("id").jsonPrimitive.content
        val goal = save(GoalInput(metric = "finish", target = 1.0, period = "month"))
        save(GoalInput(metric = "finish", target = 9.0, period = "month"))
        store.pinGoal(goal, true)
        done(run(CreateTask("A")))
        at(15, 10)
        save(GoalInput(goal, "finish", 5.0, "month"))
        val november = progress(ProgressRequest("month", "2026-11-20")).goals.single()
        assertEquals(1.0 to true, november.result.target to november.result.met)
        assertEquals(5.0 to false, progress(ProgressRequest("month")).goals.single().result.let { it.target to it.met })
    }

    @Test fun daysBeforeChangesWereRecordedAreMarked() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            driver.execute(null, """INSERT INTO entity VALUES ('task:a', '{"id":"a","title":"Old","deadline":{"date":"2026-12-10"}}')""", 0)
            with(Rig(DaylightDatabase(driver))) {
                assertTrue(day(10).current.approximate)
                same(listOf("a"), day(10).current.planned)
                at(17, 9); restart()
                assertTrue(day(15).current.approximate, "the day it began was half over")
                assertFalse(day(16).current.approximate)
            }
        } finally { driver.close() }
    }
}
