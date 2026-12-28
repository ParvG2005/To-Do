package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.test.*

/** Goals and how a period compares with the one before. Weeks start on Monday: 14 December 2026 is one. */
class GoalsTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally { driver.close() }
    }

    private val zone = TimeZone.of("Asia/Kolkata")
    private fun Rig.at(day: Int, hour: Int, minute: Int = 0) { now = LocalDateTime(2026, 12, day, hour, minute).toInstant(zone) }
    private fun json(text: String) = codec.parseToJsonElement(text).jsonObject
    private fun good(text: String) = json(text).also { assertTrue(it.getValue("ok").jsonPrimitive.boolean, "$it") }
    private fun error(text: String) = json(text).also { assertFalse(it.getValue("ok").jsonPrimitive.boolean, "$it") }.getValue("error").jsonPrimitive.content
    private fun Rig.goal(input: GoalInput) = good(store.saveGoal(codec.encodeToString(input))).getValue("id").jsonPrimitive.content
    private fun Rig.refused(input: GoalInput) = error(store.saveGoal(codec.encodeToString(input)))
    private fun Rig.goals(date: String? = null): List<GoalView> = codec.decodeFromJsonElement(good(store.goals(date)).getValue("goals"))
    private fun Rig.done(day: Int, hour: Int, id: String) { at(day, hour); run(CompleteTasks(listOf(id), true)) }
    private fun GoalResult.text() = "${value.toInt()} of ${outOf?.toInt()} · $percent%"

    @Test fun placementWeekAgainstTheSamePointLastWeek() = scenario {
        at(7, 9)
        val list = run(CreateList("Placement"))
        val before = List(6) { run(CreateTask("Earlier $it", list, deadline = Deadline("2026-12-11"))) }
        for (i in 0..3) done(8 + i / 2, 11, before[i])
        done(10, 16, before[4]); done(11, 9, before[5])
        at(14, 8)
        val goal = goal(GoalInput(metric = "finish", target = 8.0, period = "week", listId = list))
        val tasks = List(8) { run(CreateTask("Placement $it", list, deadline = Deadline("2026-12-18"))) }
        done(15, 9, run(CreateTask("Not placement", deadline = Deadline("2026-12-18"))))
        for (i in 0..5) done(14 + i / 2, 12, tasks[i])
        at(17, 15)
        val view = goals().single()
        assertEquals(goal, view.id)
        assertEquals("6 of 8 · 75%", view.result.text())
        assertEquals(tasks.take(6).toSet(), view.result.ids.toSet())
        assertEquals(tasks.drop(6), view.result.open)
        assertEquals(false, view.result.met)
        assertTrue(view.result.running)
        assertEquals("2026-12-14" to "2026-12-20", view.result.start to view.result.end)
        val then = view.compared!!
        assertEquals("2026-12-07" to "2026-12-13", then.start to then.end)
        assertEquals(4.0, then.value, "one more was finished an hour later that Thursday")
        assertEquals(before.take(4).toSet(), then.ids.toSet())
        assertTrue(then.partial)
        assertEquals(2.0 to true, then.difference to then.better)

        // Planning time for one of the two that are left moves planned time and nothing else.
        fun minutes() = codec.decodeFromString<Plan>(store.plan("2026-12-14", "2026-12-20", null, null)).minutes
        assertEquals(0, minutes())
        run(ScheduleBlocks(listOf(tasks[6]), WorkBlock(date = "2026-12-18", time = "09:00", durationMin = 90)))
        assertEquals(90, minutes())
        assertEquals("6 of 8 · 75%", goals().single().result.text())
        run(Undo)
        assertEquals(0, minutes())
        assertEquals(view, goals().single())
        done(17, 16, tasks[6])
        assertEquals("7 of 8 · 88%", goals().single().result.text())
        assertEquals(5.0, goals().single().compared!!.value, "an hour later, last week had five")
        run(Undo)
        at(17, 15)
        assertEquals(view, goals().single())
    }

    @Test fun aChangedTargetLeavesEarlierPeriodsAlone() = scenario {
        at(7, 9)
        val id = goal(GoalInput(metric = "finish", target = 2.0, period = "week"))
        val a = run(CreateTask("A")); val b = run(CreateTask("B"))
        done(8, 9, a); done(9, 9, b)
        at(16, 9)
        goal(GoalInput(id, "finish", 5.0, "week"))
        goal(GoalInput(id, "finish", 6.0, "week"))
        fun Rig.week(date: String) = goals(date).single().result.let { it.target to it.met }
        assertEquals(2.0 to true, week("2026-12-09"))
        assertEquals(6.0 to false, week("2026-12-16"))
        assertEquals(6.0, goals("2026-12-09").single().target, "the goal itself is the new one")
        assertEquals(null to null, week("2026-12-01"), "there was no goal yet")
        // A new period starts with the change too; the weeks before it stay weeks.
        at(22, 9)
        goal(GoalInput(id, "finish", 1.0, "day"))
        assertEquals(2.0 to true, week("2026-12-09"))
        assertEquals("2026-12-07", goals("2026-12-09").single().result.start)
        assertEquals("2026-12-22", goals().single().result.start)
        restart()
        assertEquals(2.0 to true, week("2026-12-09"))
        assertEquals("A goal keeps what it counts. Add a new goal instead.", refused(GoalInput(id, "deadlines", 90.0, "week")))
    }

    @Test fun aTrackerGoalIsReusedAndNeverCopied() = scenario {
        val water = snapshot().tracking!!.starters.single { it.starterKind == "water" }
        val tracker = run(SaveTracker(water))
        val id = goal(GoalInput(metric = "tracker", trackerId = tracker))
        assertEquals(tracker, id.let { goals().single().trackerId })
        assertEquals("That tracker’s goal is already here.", refused(GoalInput(metric = "tracker", trackerId = tracker)))
        at(14, 9)
        run(LogEntry(tracker, listOf(TrackValue("amount", "3")), at = LocalDateTime(2026, 12, 14, 9, 0).toInstant(zone).toEpochMilliseconds()))
        run(LogEntry(tracker, listOf(TrackValue("amount", "4")), at = LocalDateTime(2026, 12, 14, 20, 0).toInstant(zone).toEpochMilliseconds()))
        at(15, 10)
        val entry = run(LogEntry(tracker, listOf(TrackValue("amount", "6"))))
        goals().single().let {
            assertEquals("6 of 8 · 75%", it.result.text())
            assertEquals(listOf(entry), it.result.ids)
            assertEquals(3.0 to 3.0, it.compared!!.value to it.compared!!.difference)
        }
        // Changing it here changes the tracker, and yesterday keeps its target.
        goal(GoalInput(id, "tracker", 6.0, "day", trackerId = tracker))
        val saved = snapshot().tracking!!.trackers.single()
        assertEquals(6.0, saved.goal!!.target)
        assertEquals(true, goals().single().result.met)
        assertEquals(snapshot().tracking!!.progress.single().met, goals().single().result.met)
        run(Undo)
        assertEquals(8.0, snapshot().tracking!!.trackers.single().goal!!.target)
        val walks = run(SaveTracker(Tracker(name = "Walks", fields = listOf(TrackField("walk", "Walk", "count")))))
        assertEquals("This tracker has no goal yet. Choose a target.", refused(GoalInput(metric = "tracker", trackerId = walks)))
        goal(GoalInput(metric = "tracker", trackerId = walks, target = 1.0, period = "day"))
        assertEquals(1.0, snapshot().tracking!!.trackers.single { it.id == walks }.goal!!.target)
        run(DeleteTracker(tracker))
        assertEquals(listOf(walks), goals().map { it.trackerId })
        run(DeleteNow(tracker, true))
        assertEquals(listOf(walks), goals().map { it.trackerId })
    }

    @Test fun keepingUnderATargetReadsFallingAsBetter() = scenario {
        val custom = Tracker(name = "Coffee", fields = listOf(TrackField("cups", "Cups", "count")), goal = TrackGoal("week", 5.0, "cups", atMost = true))
        val tracker = run(SaveTracker(custom))
        fun log(day: Int, cups: Int) = run(LogEntry(tracker, listOf(TrackValue("cups", "$cups")), at = LocalDateTime(2026, 12, day, 9, 0).toInstant(zone).toEpochMilliseconds()))
        log(7, 3); log(9, 4)
        log(14, 2)
        goal(GoalInput(metric = "tracker", trackerId = tracker))
        at(15, 10)
        goals().single().let {
            assertEquals(2.0, it.result.value)
            assertNull(it.result.percent, "a share of a limit reads like progress")
            assertEquals(true to false, it.result.onTarget to it.result.met, "met only once the week is over")
            assertEquals(-1.0 to true, it.compared!!.difference to it.compared!!.better)
        }
        at(21, 9)
        assertEquals(true, goals("2026-12-15").single().result.met)
        assertEquals(false, goals("2026-12-10").single().result.met)
        assertEquals(-5.0, goals("2026-12-15").single().compared!!.difference)
    }

    @Test fun deadlinesAreOutOfWhatWasDue() = scenario {
        at(7, 9)
        goal(GoalInput(metric = "deadlines", target = 90.0, period = "week"))
        val a = run(CreateTask("On the day", deadline = Deadline("2026-12-09")))
        val b = run(CreateTask("Late", deadline = Deadline("2026-12-09", "10:00")))
        done(9, 11, a); run(CompleteTasks(listOf(b), true))
        at(14, 9)
        assertEquals("1 of 2 · 50%", goals("2026-12-09").single().result.text())
        assertEquals(false, goals("2026-12-09").single().result.met)
        goals().single().result.let {
            assertEquals(null to null, it.percent to it.met)
            assertEquals(0.0, it.outOf)
        }
        val c = run(CreateTask("Early", deadline = Deadline("2026-12-18")))
        run(CreateTask("Missed", deadline = Deadline("2026-12-14")))
        val e = run(CreateTask("Still to come", deadline = Deadline("2026-12-19")))
        val f = run(CreateTask("Dropped", deadline = Deadline("2026-12-15"), repeatRule = RepeatRule("daily", "2026-12-15", count = 1)))
        run(EditOccurrence(f, "$f@2026-12-15", "skipped"))
        done(14, 12, c)
        at(16, 9)
        goals().single().let {
            assertEquals("1 of 2 · 50%", it.result.text())
            assertEquals(listOf(e), it.result.open)
            assertTrue(it.compared!!.nothing, "on Wednesday at nine nothing had been settled last week")
        }
        at(17, 9)
        assertEquals(0, goals().single().compared!!.points)
        assertFalse(goals().single().compared!!.nothing)
    }

    @Test fun stepsAndRepeatsCountOnce() = scenario {
        at(14, 9)
        goal(GoalInput(metric = "finish", target = 10.0, period = "week"))
        val project = run(CreateTask("Report", steps = listOf("Outline", "Draft", "Print")))
        val dated = run(CreateTask("Send", parentId = project, deadline = Deadline("2026-12-15")))
        val gym = run(CreateTask("Gym", repeatRule = RepeatRule("daily", "2026-12-14"), steps = listOf("Warm up", "Lift")))
        run(CompleteTasks(listOf(project), true))
        run(CompleteTasks(listOf(gym), true, occurrenceId = "$gym@2026-12-14"))
        run(CompleteTasks(listOf(gym), true, occurrenceId = "$gym@2026-12-15"))
        assertEquals(setOf(project, dated, "$gym@2026-12-14", "$gym@2026-12-15"), goals().single().result.ids.toSet())
        run(CompleteTasks(listOf(gym), false, occurrenceId = "$gym@2026-12-15"))
        assertEquals(3.0, goals().single().result.value, "undone work does not count")
    }

    @Test fun scopeFollowsListTagAndPriority() = scenario {
        val list = run(CreateList("Work"))
        val a = run(CreateTask("A", list, tags = listOf("dsa"), priority = "high"))
        val b = run(CreateTask("B", tags = listOf("DSA")))
        val c = run(CreateTask("C", list))
        run(CompleteTasks(listOf(a, b, c), true))
        fun add(input: GoalInput) = goal(input.copy(target = 3.0, period = "day"))
        val base = GoalInput(metric = "finish")
        add(base.copy(listId = list)); add(base.copy(tag = "dsa")); add(base.copy(priority = "high")); add(base.copy(listId = list, tag = "dsa"))
        fun values() = goals().map { it.result.value.toInt() }
        assertEquals(listOf(2, 2, 1, 1), values())
        run(RenameTag("dsa", "coding"))
        assertEquals(listOf(2, 2, 1, 1), values(), "a renamed tag keeps its goals")
        run(Undo)
        run(DeleteList(list))
        assertEquals(listOf<String?>("dsa", null), goals().map { it.tag })
        run(Restore(list))
        assertEquals(4, goals().size)
        run(DeleteList(list)); run(DeleteNow(list, true))
        assertEquals(2, goals().size)
        backupResult(store.restoreBackup(backupResult(store.exportBackup(false, "1.4")).data!!, true))
        assertEquals(2, goals().size)
        assertEquals("Unknown list", refused(base.copy(target = 1.0, period = "day", listId = "nope")))
    }

    @Test fun goalsPauseArchivePinAndReorder() = scenario {
        at(7, 9)
        val ids = List(5) { goal(GoalInput(metric = "finish", target = it + 1.0, period = "week")) }
        for (id in ids.take(3)) good(store.pinGoal(id, true))
        good(store.pinGoal(ids[0], true))
        assertEquals("Up to three goals can be pinned. Unpin one first.", error(store.pinGoal(ids[3], true)))
        good(store.archiveGoal(ids[0], true))
        assertFalse(goals().single { it.id == ids[0] }.pinned, "an archived goal gives up its place")
        good(store.pinGoal(ids[3], true))
        good(store.archiveGoal(ids[0], false))
        good(store.orderGoals(codec.encodeToString(ids.reversed())))
        assertEquals(ids.reversed(), goals().map { it.id })
        assertEquals("Unknown goal", error(store.orderGoals("""["x"]""")))
        good(store.pauseGoal(ids[4], true))
        at(16, 9)
        goals().first().let {
            assertTrue(it.paused)
            assertEquals(null to null, it.result.met to it.result.onTarget)
        }
        good(store.pauseGoal(ids[4], false))
        assertEquals(false, goals().first().result.met)
        assertNull(goals("2026-12-09").first().result.met, "the week it was paused is not judged later")
        at(23, 9)
        assertEquals(false, goals("2026-12-16").first().result.met)
        run(Undo)
        assertTrue(goals().first().paused)
    }

    @Test fun ownDatesCompareWithTheSameLengthBefore() = scenario {
        at(7, 9)
        val a = run(CreateTask("A")); val b = run(CreateTask("B")); val c = run(CreateTask("C"))
        done(10, 9, a); done(12, 9, b); done(14, 9, c)
        at(20, 9)
        goal(GoalInput(metric = "finish", target = 2.0, period = "custom", start = "2026-12-12", end = "2026-12-14"))
        goals().single().let {
            assertEquals("2 of 2 · 100%", it.result.text())
            assertEquals(true, it.result.met)
            assertEquals("2026-12-09" to "2026-12-11", it.compared!!.start to it.compared!!.end)
            assertEquals(1.0 to false, it.compared!!.value to it.compared!!.partial)
        }
        assertEquals("Choose dates up to a year apart, with the end after the start.",
            refused(GoalInput(metric = "finish", target = 2.0, period = "custom", start = "2026-12-12", end = "2026-12-01")))
        assertEquals("Enter a target above 0.", refused(GoalInput(metric = "finish", target = 0.0, period = "day")))
        assertEquals("Enter a percentage from 1 to 100.", refused(GoalInput(metric = "deadlines", target = 120.0, period = "day")))
    }

    @Test fun privateGoalsAndWorkStayHidden() = scenario {
        unlock(true)
        val personal = run(CreateList("Personal", isPrivate = true))
        val diary = run(CreateTask("Diary", personal, tags = listOf("me")))
        val open = run(CreateTask("Essay", tags = listOf("me")))
        run(CompleteTasks(listOf(diary, open), true))
        val public = goal(GoalInput(metric = "finish", target = 2.0, period = "day", tag = "me"))
        val hidden = goal(GoalInput(metric = "finish", target = 1.0, period = "day", listId = personal))
        val secret = run(SaveTracker(snapshot().tracking!!.starters.single { it.starterKind == "water" }.copy(isPrivate = true)))
        val water = goal(GoalInput(metric = "tracker", trackerId = secret))
        for (id in listOf(public, hidden, water)) good(store.pinGoal(id, true))
        assertEquals(listOf(2.0, 1.0, 0.0), goals().map { it.result.value })
        val file = backupResult(store.exportBackup(false, "1.4")).data!!
        assertFalse("goals" in store.snapshot(), "goals have their own call")
        unlock(false)
        assertEquals(listOf(public), goals().map { it.id })
        assertEquals(1.0 to listOf(open), goals().single().result.let { it.value to it.ids })
        for (text in listOf(store.goals(null), store.snapshot())) for (id in listOf(hidden, water, diary)) assertFalse(id in text)
        assertEquals("Unlock Private first", error(store.pinGoal(hidden, false)))
        assertEquals("Unlock Private first", error(store.saveGoal(codec.encodeToString(GoalInput(hidden, "finish", 1.0, "day")))))
        assertEquals("Unlock Private first", error(store.saveGoal(codec.encodeToString(GoalInput(metric = "tracker", trackerId = secret)))))
        run(Undo, false)
        good(store.orderGoals("""["$public"]"""))
        backupResult(store.restoreBackup(file, true))
        unlock(true)
        assertEquals(listOf(public), goals().map { it.id }, "a backup without Private has no goal about it")
    }

    @Test fun goalsSurviveUndoRestartAndBackup() = scenario {
        val id = goal(GoalInput(metric = "finish", target = 2.0, period = "week", tag = "uni"))
        good(store.pauseGoal(id, true))
        val before = goals()
        restart()
        assertEquals(before, goals())
        val file = backupResult(store.exportBackup(false, "1.4")).data!!
        run(Undo)
        assertFalse(goals().single().paused)
        run(Undo)
        assertTrue(goals().isEmpty())
        assertFalse(store.readRows().keys.contains("settings"), "a library without goals is written as before")
        backupResult(store.restoreBackup(file, true))
        assertEquals(before, goals())
        assertEquals(true, codec.parseToJsonElement(store.firstSteps()).jsonArray.last().jsonObject.getValue("done").jsonPrimitive.boolean)
    }
}
