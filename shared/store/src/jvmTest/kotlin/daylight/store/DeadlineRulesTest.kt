package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** Due soon, work after the deadline, and changing one, later or all deadlines of a repeat. Tuesday 15 December 2026, 10:00. */
class DeadlineRulesTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally { driver.close() }
    }

    private fun at(day: String, time: String?, minutes: Int = 60) = WorkBlock(date = day, time = time, durationMin = minutes)
    private fun Rig.due(id: String, day: String) = store.occurrence(id, "$id@$day")!!.deadline?.let { listOfNotNull(it.date, it.time).joinToString(" ") }
    private fun Rig.set(id: String, deadline: Deadline?, day: String? = null, scope: String = "all"): JsonObject =
        codec.parseToJsonElement(store.setDeadline(codec.encodeToString(DeadlineChange(id, deadline, day?.let { "$id@$it" }, scope)))).jsonObject
    private fun JsonObject.done() = apply { assertTrue(getValue("ok").jsonPrimitive.boolean, "$this") }
    private fun Rig.state(id: String, day: String? = null) = store.deadline(id, day?.let { "$id@$it" })?.let { codec.decodeFromString<DeadlineState>(it) }

    @Test fun dueSoonIsADayAheadOrTomorrow() {
        val zone = TimeZone.of("Asia/Kolkata")
        val now = Instant.parse("2026-12-15T04:30:00Z")
        fun soon(date: String, time: String? = null, at: Instant = now, where: TimeZone = zone) = Deadline(date, time).resolved(where).isDueSoon(at, where)
        assertTrue(soon("2026-12-15", "10:01"))
        assertTrue(soon("2026-12-16", "10:00"), "24 hours exactly")
        assertFalse(soon("2026-12-16", "10:01"))
        assertFalse(soon("2026-12-15", "10:00"), "that one is overdue")
        assertTrue(soon("2026-12-15")); assertTrue(soon("2026-12-16"))
        assertFalse(soon("2026-12-14")); assertFalse(soon("2026-12-17"))
        assertTrue(soon("2026-12-17", at = now + 14.hours), "midnight has passed")
        // The clocks go forward on 28 March 2027 in London: 24 hours is not the same time tomorrow.
        val london = TimeZone.of("Europe/London")
        val before = LocalDateTime(2027, 3, 27, 12, 0).toInstant(london)
        assertTrue(soon("2027-03-28", "13:00", before, london))
        assertFalse(soon("2027-03-28", "13:01", before, london))
    }

    @Test fun workAfterTheDeadlineIsKnown() {
        val zone = TimeZone.of("Asia/Kolkata")
        fun late(block: WorkBlock, due: Deadline) = block.resolved(zone).endsAfter(due.resolved(zone), zone)
        val five = Deadline("2026-12-18", "17:00")
        assertFalse(late(at("2026-12-18", "16:00"), five))
        assertTrue(late(at("2026-12-18", "16:01"), five))
        assertFalse(late(at("2026-12-18", "23:00"), Deadline("2026-12-18")))
        assertTrue(late(at("2026-12-18", "23:30"), Deadline("2026-12-18")))
        assertFalse(late(at("2026-12-18", null), five), "work without a time on that day may still be in time")
        assertTrue(late(at("2026-12-18", null).copy(days = 2), five))
        assertTrue(late(at("2026-12-19", null), Deadline("2026-12-18")))
    }

    @Test fun theAppsReadBothFactsWhereTheyShowTheTask() = scenario {
        val id = run(CreateTask("Essay", block = at("2026-12-16", "09:30"), deadline = Deadline("2026-12-16", "10:00")))
        assertTrue(task(id).dueSoon && task(id).endsLate)
        val events = codec.decodeFromString<Plan>(store.plan("2026-12-16", "2026-12-16", null, null)).days.single().events
        assertEquals(mapOf("deadline" to (true to false), "block" to (false to true)), events.associate { it.kind to (it.dueSoon to it.endsLate) })
        run(CompleteTasks(listOf(id), true))
        assertFalse(task(id).dueSoon || task(id).endsLate)
        unlock(true)
        val list = run(CreateList("Personal", isPrivate = true))
        run(CreateTask("Clinic", listId = list, block = at("2026-12-15", "12:00"), deadline = Deadline("2026-12-15", "12:30")))
        unlock(false)
        val hidden = codec.decodeFromString<Plan>(store.plan("2026-12-15", "2026-12-15", null, null)).days.single().events
        assertTrue(hidden.isNotEmpty() && hidden.none { it.dueSoon || it.endsLate })
    }

    @Test fun oneOccurrenceHasOneDeadlineToReadAndEdit() = scenario {
        val rent = run(CreateTask("Rent", deadline = Deadline("2026-12-14", "17:00"), repeatRule = RepeatRule("daily", "2026-12-14")))
        assertEquals("$rent@2026-12-14", state(rent)!!.occurrenceId, "without a date: the one its checkbox means")
        assertTrue(state(rent)!!.overdue)
        assertEquals("2026-12-16", state(rent, "2026-12-16")!!.deadline!!.date)
        set(rent, Deadline("2026-12-19"), "2026-12-16", "one").done()
        assertEquals(DeadlineState("$rent@2026-12-16", Deadline("2026-12-19"), overdue = false, dueSoon = false, endsLate = false), state(rent, "2026-12-16"))
        assertEquals("2026-12-15", state(rent, "2026-12-15")!!.deadline!!.date)
        val plain = run(CreateTask("Essay"))
        assertEquals(DeadlineState(null, null, false, false, false), state(plain))
        assertNull(state("nothing"))
        unlock(true)
        val list = run(CreateList("Personal", isPrivate = true))
        val diary = run(CreateTask("Diary", listId = list, deadline = Deadline("2026-12-15")))
        assertNotNull(state(diary))
        unlock(false)
        assertNull(state(diary))
    }

    private fun DeadlineMove.text() = listOfNotNull(from?.date, "->", to?.date, scope).joinToString(" ")

    @Test fun aDeadlineSetAgainIsInTheHistory() = scenario {
        val id = run(CreateTask("Essay"))
        set(id, Deadline("2026-12-18")).done()
        assertEquals(emptyList(), task(id).deadlineHistory, "a first deadline is not a change")
        now += 1.minutes; set(id, null).done()
        now += 1.minutes; set(id, Deadline("2026-12-20")).done()
        now += 1.minutes; set(id, Deadline("2026-12-21")).done()
        assertEquals(listOf("2026-12-18 ->", "-> 2026-12-20", "2026-12-20 -> 2026-12-21"), task(id).deadlineHistory.map { it.text() })
        assertEquals(2, task(id).deadlineMoves.size, "what counts as a move stays the same")
        run(Undo); run(Undo)
        assertEquals(listOf("2026-12-18 ->"), task(id).deadlineHistory.map { it.text() })
    }

    @Test fun oneDateOfARepeatRemembersADeadlineSetAgain() = scenario {
        val id = run(CreateTask("Report", deadline = Deadline("2026-12-14", "17:00"), repeatRule = RepeatRule("daily", "2026-12-14")))
        set(id, null, "2026-12-16", "one").done()
        now += 1.minutes; set(id, Deadline("2026-12-17"), "2026-12-16", "one").done()
        assertEquals(listOf("2026-12-16 ->", "-> 2026-12-17"), store.occurrence(id, "$id@2026-12-16")!!.deadlineHistory.map { it.text() })
        assertEquals(emptyList(), task(id).deadlineHistory)
    }

    @Test fun aDeadlineChangedForSeveralDatesIsInTheHistory() = scenario {
        val id = run(CreateTask("Report", deadline = Deadline("2026-12-14", "17:00"), repeatRule = RepeatRule("daily", "2026-12-14")))
        set(id, Deadline("2026-12-17", "17:00"), "2026-12-16", "future").done()
        now += 1.minutes; set(id, null, "2026-12-16", "all").done()
        now += 1.minutes; set(id, Deadline("2026-12-16", "09:00"), "2026-12-16", "all").done()
        now += 1.minutes; set(id, Deadline("2026-12-16", "09:00"), "2026-12-16", "all").done()
        now += 1.minutes; run(EditTask(id, title = "Weekly report"))
        now += 1.minutes; run(ScheduleTasks(listOf(id)))
        val wanted = listOf("2026-12-16 -> 2026-12-17 future", "2026-12-17 -> all", "-> 2026-12-16 all", "2026-12-16 -> future")
        assertEquals(wanted, task(id).deadlineHistory.map { it.text() })
        assertEquals(emptyList(), task(id).deadlineMoves)
        val file = backupResult(store.exportBackup(false, "1.3")).data!!
        run(DeleteTasks(listOf(id)))
        backupResult(store.restoreBackup(file, true))
        assertEquals(wanted, task(id).deadlineHistory.map { it.text() })
        assertEquals(emptyList(), task(run(ApplyTemplate(run(SaveTemplate(id))))).deadlineHistory, "a copy starts clean")
    }

    @Test fun aDeadlineChangedForAWholeRepeatNamesItsNextDate() = scenario {
        val id = run(CreateTask("Report", deadline = Deadline("2026-12-14", "17:00"), repeatRule = RepeatRule("daily", "2026-12-14")))
        run(CompleteTasks(listOf(id), true, occurrenceId = "$id@2026-12-14"))
        run(ScheduleTasks(listOf(id), Deadline("2026-12-15", "09:00")))
        val change = task(id).deadlineHistory.single()
        assertEquals(listOf("2026-12-15", "17:00", "2026-12-15", "09:00", "all"),
            listOf(change.from?.date, change.from?.time, change.to?.date, change.to?.time, change.scope))
    }

    @Test fun aSeriesDeadlineReachesRepeatsThatWereMoved() = scenario {
        // Work and deadline are separate: the moved date keeps its work time and gets the new deadline.
        val report = run(CreateTask("Report", block = at("2026-12-15", "14:00"), deadline = Deadline("2026-12-15", "17:00"), repeatRule = RepeatRule("daily", "2026-12-15")))
        run(EditOccurrence(report, "$report@2026-12-17", "postponed", start = Deadline("2026-12-18")))
        run(CompleteTasks(listOf(report), true, occurrenceId = "$report@2026-12-15"))
        run(EditOccurrence(report, "$report@2026-12-16", "skipped"))
        run(EditTask(report, deadline = Deadline("2026-12-18", "19:00")))
        assertEquals("2026-12-17 19:00", due(report, "2026-12-17"))
        assertEquals("2026-12-18", store.occurrence(report, "$report@2026-12-17")!!.blocks.single().date)
        assertEquals("2026-12-18 19:00", due(report, "2026-12-18"))
        assertEquals("2026-12-15 17:00", due(report, "2026-12-15"), "what is finished keeps the deadline it had")
        assertEquals("2026-12-16 17:00", due(report, "2026-12-16"))
        run(Undo)
        assertEquals("2026-12-17 17:00", due(report, "2026-12-17"))
        run(ScheduleTasks(listOf(report)))
        assertNull(due(report, "2026-12-17")); assertNull(due(report, "2026-12-18"))

        // With only a deadline, that is what was moved: it keeps its extra days and takes the new time.
        val bill = run(CreateTask("Bill", deadline = Deadline("2026-12-15", "17:00"), repeatRule = RepeatRule("daily", "2026-12-15")))
        run(EditOccurrence(bill, "$bill@2026-12-16", "postponed", start = Deadline("2026-12-19")))
        set(bill, Deadline("2026-12-15", "12:00"), "2026-12-15").done()
        assertEquals("2026-12-19 12:00", due(bill, "2026-12-16"))
        assertEquals("2026-12-19 17:00" to "2026-12-19 12:00", store.occurrence(bill, "$bill@2026-12-16")!!.deadlineMoves.last().let { "${it.from!!.date} ${it.from!!.time}" to "${it.to!!.date} ${it.to!!.time}" })
    }

    @Test fun deadlinesChangeForOneLaterOrAll() = scenario {
        val id = run(CreateTask("Report", deadline = Deadline("2026-12-14", "17:00"), repeatRule = RepeatRule("daily", "2026-12-14")))
        val start = store.readRows()
        fun dues() = (14..18).map { due(id, "2026-12-$it")?.drop(8) }
        assertEquals(listOf("14 17:00", "15 17:00", "16 17:00", "17 17:00", "18 17:00"), dues())
        val one = set(id, Deadline("2026-12-17", "09:00"), "2026-12-16", "one").done()
        assertEquals(listOf("14 17:00", "15 17:00", "17 09:00", "17 17:00", "18 17:00"), dues())
        assertEquals("open", store.occurrence(id, "$id@2026-12-16")!!.status)
        assertTrue("change" in one)
        set(id, null, "2026-12-16", "one").done()
        assertNull(due(id, "2026-12-16"))
        run(Undo); run(Undo)
        assertEquals(start, store.readRows())

        set(id, Deadline("2026-12-17", "12:00"), "2026-12-16", "future").done()
        assertEquals(listOf("14 17:00", "15 17:00", "17 12:00", "18 12:00", "19 12:00"), dues())
        set(id, null, "2026-12-18", "future").done()
        assertEquals(listOf("14 17:00", "15 17:00", "17 12:00", "18 12:00", null), dues())
        set(id, Deadline("2026-12-15", "20:00"), "2026-12-15", "all").done()
        assertEquals(listOf("14 20:00", "15 20:00", "16 20:00", "17 20:00", "18 20:00"), dues(), "all means the earlier part too")
        set(id, null, scope = "all").done()
        assertEquals(List(5) { null }, dues())
        // Adding one back to a series that has none.
        set(id, Deadline("2026-12-17"), "2026-12-16").done()
        assertEquals(listOf("15", "16", "17", "18", "19"), dues())

        val once = run(CreateTask("Essay", deadline = Deadline("2026-12-15")))
        set(once, Deadline("2026-12-17")).done()
        assertEquals("2026-12-17", task(once).deadline!!.date)
        assertEquals(1, task(once).deadlineMoves.size)
        assertNull(set(once, Deadline("2026-12-17")).done()["change"], "nothing changed")
    }

    @Test fun theDateOnScreenIsTheDateSaved() = scenario {
        // The moved repeat's deadline sits three days after its place in the series.
        val bill = run(CreateTask("Bill", deadline = Deadline("2026-12-15"), repeatRule = RepeatRule("weekly", "2026-12-15")))
        run(EditOccurrence(bill, "$bill@2026-12-22", "postponed", start = Deadline("2026-12-25")))
        set(bill, Deadline("2026-12-26"), "2026-12-22").done()
        assertEquals("2026-12-26", due(bill, "2026-12-22"))
        assertEquals("2026-12-16", due(bill, "2026-12-15"))
        // A series in another time zone keeps the moment that was picked.
        val call = run(CreateTask("London call", deadline = Deadline("2026-12-15", "09:00", "Europe/London"),
            repeatRule = RepeatRule("daily", "2026-12-15", zone = "Europe/London")))
        set(call, Deadline("2026-12-16", "17:30"), "2026-12-16").done()
        assertEquals("2026-12-16 12:00", due(call, "2026-12-16"))
        assertEquals("2026-12-17 12:00", due(call, "2026-12-17"))
    }

    @Test fun deadlineChangesAreRefusedInPlainWords() = scenario {
        val id = run(CreateTask("Report", deadline = Deadline("2026-12-14"), repeatRule = RepeatRule("daily", "2026-12-14")))
        fun error(r: JsonObject) = r.getValue("error").jsonPrimitive.content
        assertEquals("Choose which date to change.", error(set(id, null, scope = "one")))
        assertEquals("Choose which date to change.", error(set(id, null, scope = "future")))
        assertEquals("Choose this one, this and future, or all.", error(set(id, null, "2026-12-15", "some")))
        unlock(true)
        val diary = run(CreateTask("Diary", listId = run(CreateList("Personal", isPrivate = true))))
        unlock(false)
        assertEquals("Unlock Private first", error(set(diary, Deadline("2026-12-15"))))
        val project = run(CreateTask("Trip", repeatRule = RepeatRule("weekly", "2026-12-15"), steps = listOf("Pack")))
        val step = snapshot().tasks.single { it.parentId == project }.id
        assertEquals("Steps of a repeating task can’t have their own dates. Remove the date from “Pack” first.", error(set(step, Deadline("2026-12-15"))))
    }
}
