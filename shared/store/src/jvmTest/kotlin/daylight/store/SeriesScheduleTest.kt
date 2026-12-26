package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.test.*

/** A repeating task keeps its deadline and work blocks as days from each occurrence, but people pick a real
 * date. Whatever they pick must show up on that date, not weeks later. */
class SeriesScheduleTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test() // Tuesday 15 December 2026, 10:00
        } finally { driver.close() }
    }
    private fun Rig.on(id: String, day: String): Occurrence {
        val state = State(store.readRows())
        return SeriesEngine(store.env, state.exceptions).between(state.tasks.getValue(id), LocalDate.parse(day), LocalDate.parse(day)).single()
    }

    @Test fun aBlockAddedTodayLandsToday() = scenario {
        val gym = run(CreateTask("Gym", repeatRule = RepeatRule("daily", "2026-09-01")))
        run(ScheduleBlocks(listOf(gym), WorkBlock(date = "2026-12-15", time = "18:00", durationMin = 60)))
        assertEquals("2026-12-15", on(gym, "2026-12-15").blocks.single().date)
        assertEquals("2026-12-16", on(gym, "2026-12-16").blocks.single().date)
    }

    @Test fun aDeadlineCountsFromTheOccurrenceBeforeIt() = scenario {
        val report = run(CreateTask("Weekly report", repeatRule = RepeatRule("weekly", "2026-09-07", weekdays = listOf(2))))
        run(ScheduleTasks(listOf(report), Deadline("2026-12-16")))
        assertEquals("2026-12-16", on(report, "2026-12-14").deadline?.date)
        assertEquals("2026-12-23", on(report, "2026-12-21").deadline?.date)
    }

    @Test fun datesUpToTheFirstOccurrenceStayAsTheyAre() = scenario {
        val rent = run(CreateTask("Rent", repeatRule = RepeatRule("monthly", "2026-12-20")))
        run(ScheduleTasks(listOf(rent), Deadline("2026-12-18")))
        assertEquals("2026-12-18", on(rent, "2026-12-20").deadline?.date)
        val once = run(CreateTask("One-off"))
        run(ScheduleTasks(listOf(once), Deadline("2026-12-30")))
        assertEquals("2026-12-30", task(once).deadline?.date)
    }

    @Test fun movingTheStartOfARepeatKeepsItsOffsets() = scenario {
        val gym = run(CreateTask("Gym", deadline = Deadline("2026-09-02"), repeatRule = RepeatRule("daily", "2026-09-01")))
        run(ScheduleBlocks(listOf(gym), WorkBlock(date = "2026-09-01", time = "18:00", durationMin = 60)))
        run(SetRepeat(gym, RepeatRule("daily", "2026-12-15", interval = 2)))
        val today = on(gym, "2026-12-15")
        assertEquals("2026-12-16", today.deadline?.date)
        assertEquals("2026-12-15", today.blocks.single().date)
    }

    private fun Rig.reply(command: Command) = Json.parseToJsonElement(store.execute(json.encodeToString<Command>(command))).jsonObject
    private fun Rig.error(command: Command) = reply(command).getValue("error").jsonPrimitive.contentOrNull
    private val json = Json { classDiscriminator = "op" }

    @Test fun savingTheShownDeadlineChangesNothing() = scenario {
        val gym = run(CreateTask("Gym", deadline = Deadline("2026-12-02"), repeatRule = RepeatRule("daily", "2026-12-01")))
        val rent = run(CreateTask("Rent", deadline = Deadline("2026-11-18"), repeatRule = RepeatRule("monthly", "2026-11-20")))
        for (id in listOf(gym, rent)) {
            val before = task(id).deadline
            val shown = SeriesEngine(store.env, emptyMap()).due(task(id)).first!!.deadline!!
            run(EditTask(id, title = "Renamed", deadline = shown.copy(zone = null, epochMillis = null)))
            assertEquals(before, task(id).deadline)
        }
        // A deadline ahead of its occurrence stays ahead of the next one.
        run(ScheduleTasks(listOf(rent), Deadline("2026-12-17")))
        assertEquals("2026-12-17", on(rent, "2026-12-20").deadline?.date)
    }

    @Test fun aRunningRepeatCanEnd() = scenario {
        val gym = run(CreateTask("Gym", repeatRule = RepeatRule("weekly", "2026-09-07", weekdays = listOf(2))))
        run(SetRepeat(gym, RepeatRule("weekly", "2026-09-07", weekdays = listOf(2), until = "2026-12-16"), "$gym@2026-12-21", "future"))
        assertEquals("2026-12-16", task(gym).repeatRule?.until)
        assertEquals("2026-09-07", task(gym).repeatRule?.startDate)
        assertEquals("The end date must be after the start date",
            error(SetRepeat(gym, RepeatRule("weekly", "2026-09-07", weekdays = listOf(2), until = "2026-09-01"), scope = "all")))
    }

    @Test fun aLimitCountsWhatAlreadyHappened() = scenario {
        val course = run(CreateTask("Course", repeatRule = RepeatRule("daily", "2026-12-10", count = 10)))
        run(SetRepeat(course, RepeatRule("daily", "2026-12-10", count = 10, times = listOf("18:00")), "$course@2026-12-16", "future"))
        assertEquals(4, task(course).repeatRule?.count)
    }

    @Test fun editingARepeatKeepsWhatWasSkipped() = scenario {
        val gym = run(CreateTask("Gym", repeatRule = RepeatRule("daily", "2026-12-10")))
        run(EditOccurrence(gym, "$gym@2026-12-12", "skipped"))
        run(EditOccurrence(gym, "$gym@2026-12-18", "skipped"))
        run(SetRepeat(gym, RepeatRule("daily", "2026-12-10", times = listOf("18:00"))))
        val kept = State(store.readRows()).exceptions.keys
        assertEquals(setOf("$gym@2026-12-12"), kept)
    }

    @Test fun aPausedRepeatDoesNotStopTheRest() = scenario {
        val gym = run(CreateTask("Gym", repeatRule = RepeatRule("daily", "2026-12-15")))
        val milk = run(CreateTask("Buy milk"))
        run(CompleteTasks(listOf(gym), true))
        run(PauseSeries(gym, true))
        assertFalse(snapshot().tasks.single { it.id == gym }.done)
        run(CompleteTasks(listOf(gym, milk), true))
        assertTrue(task(milk).done)
        assertEquals("“Gym” is paused. Resume it first.", error(CompleteTasks(listOf(gym), true)))
    }

    @Test fun aFifthFridayIsFoundMonthsAhead() = scenario {
        val club = run(CreateTask("Club", repeatRule = RepeatRule("monthly", "2027-01-29", nth = 5, weekdays = listOf(6))))
        run(EditOccurrence(club, "$club@2027-01-29", "done"))
        assertNotNull(SeriesEngine(store.env, State(store.readRows()).exceptions).due(task(club)).first)
    }

    @Test fun waitingTasksAreNamed() = scenario {
        val cut = run(CreateTask("Final cut"))
        val video = run(CreateTask("Video"))
        val captions = run(CreateTask("Captions", parentId = video))
        run(AddDependency(cut, captions))
        val refused = reply(CompleteTasks(listOf(video), true))
        assertEquals("Complete anyway?", refused.getValue("error").jsonPrimitive.content)
        assertEquals(listOf("Final cut"), refused.getValue("waitingOn").jsonArray.map { it.jsonPrimitive.content })
        unlock(true)
        val safe = run(CreateList("Safe", isPrivate = true))
        val hidden = run(CreateTask("Hidden", listId = safe))
        run(AddDependency(hidden, captions))
        unlock(false)
        assertEquals(setOf("Final cut", "Private task"),
            reply(CompleteTasks(listOf(video), true)).getValue("waitingOn").jsonArray.map { it.jsonPrimitive.content }.toSet())
    }

    @Test fun restoringSaysWhatToRestoreFirst() = scenario {
        val trips = run(CreateList("Trips"))
        val visa = run(CreateTask("Visa", listId = trips))
        run(DeleteTasks(listOf(visa)))
        run(EditList(trips, archived = true))
        run(Restore(visa))
        run(EditList(trips, archived = false))
        run(DeleteTasks(listOf(visa)))
        run(DeleteList(trips))
        assertEquals("Restore the list “Trips” first", error(Restore(visa)))
    }

    @Test fun trackerProblemsAreSaidPlainly() = scenario {
        fun field(name: String, required: Boolean = false) = TrackField(name.lowercase().ifEmpty { "x" }, name, "number", required)
        assertEquals("Name every field", error(SaveTracker(Tracker("", "Reading", listOf(field(""))))))
        val reading = run(SaveTracker(Tracker("", "Reading", listOf(field("Pages")))))
        val read = run(CreateTask("Read a chapter"))
        run(LinkTracker(read, reading, listOf(TrackValue("pages", "10"))))
        val saved = snapshot().tracking!!.trackers.single { it.id == reading }
        val message = error(SaveTracker(saved.copy(fields = saved.fields + field("Minutes", required = true))))
        assertEquals("“Read a chapter” logs here when done. Enter Minutes: add a default value, or unlink it.", message)
    }

    @Test fun removingARepeatKeepsTheDateOnScreen() = scenario {
        val rent = run(CreateTask("Rent", deadline = Deadline("2026-09-22"), repeatRule = RepeatRule("monthly", "2026-09-20")))
        val shown = snapshot().tasks.single { it.id == rent }.deadline?.date
        run(SetRepeat(rent, null))
        assertEquals(shown, task(rent).deadline?.date)
    }

    @Test fun aFinishedRepeatKeepsItsDeadlineWhenSavedUnchanged() = scenario {
        val course = run(CreateTask("Course", deadline = Deadline("2026-12-03"), repeatRule = RepeatRule("daily", "2026-12-01", count = 5)))
        (1..5).forEach { run(EditOccurrence(course, "$course@2026-12-0$it", "done")) }
        val before = task(course).deadline
        run(EditTask(course, title = "Done course", deadline = Deadline("2026-12-03")))
        assertEquals(before, task(course).deadline)
    }
}
