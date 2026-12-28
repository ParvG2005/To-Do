package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration.Companion.hours

/** The preview shown while a block is dragged, working hours, and days without a capacity. Tuesday 15 December 2026, 10:00. */
class CalendarRulesTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally { driver.close() }
    }

    private fun at(day: String, time: String?, minutes: Int = 60) = WorkBlock(date = day, time = time, durationMin = minutes)
    private fun json(text: String) = codec.parseToJsonElement(text).jsonObject
    private fun JsonObject.done() = apply { assertTrue(getValue("ok").jsonPrimitive.boolean, "$this") }
    private fun JsonObject.error() = getValue("error").jsonPrimitive.content
    private fun Rig.raw(id: String, day: String, time: String?, minutes: Int? = null, block: String? = task(id).blocks.firstOrNull()?.id, occ: String? = null) =
        json(store.previewMove(codec.encodeToString(MoveRequest(id, Deadline(day, time), minutes, block, occ))))
    private fun Rig.preview(id: String, day: String, time: String?, minutes: Int? = null, block: String? = task(id).blocks.firstOrNull()?.id, occ: String? = null) =
        codec.decodeFromJsonElement(MovePreview.serializer(), JsonObject(raw(id, day, time, minutes, block, occ).done() - setOf("ok", "id", "error")))
    private fun MovePreview.start() = "${block.date} ${block.time}"
    private fun Rig.day(date: String) = codec.decodeFromString<Plan>(store.plan(date, date, null, null)).days.single()

    // Preview

    @Test fun aDragSnapsToQuarterHours() = scenario {
        val id = run(CreateTask("Study", block = at("2026-12-16", "09:10", 50)))
        assertEquals("2026-12-16 11:00" to 50, preview(id, "2026-12-16", "11:07").let { it.start() to it.block.durationMin }, "moving never changes the length")
        assertEquals("2026-12-16 11:15", preview(id, "2026-12-16", "11:08").start())
        assertEquals("2026-12-17 00:00", preview(id, "2026-12-16", "23:55").start())
        assertEquals("2026-12-16 09:10" to 75, preview(id, "2026-12-16", "09:10", 70).let { it.start() to it.block.durationMin }, "dragging the edge keeps the start")
        assertEquals(15, preview(id, "2026-12-16", "09:10", 3).block.durationMin)
        val block = preview(id, "2026-12-17", "14:02").block
        assertEquals(task(id).blocks.single().id, block.id)
        run(EditBlock(id, block))
        assertEquals("2026-12-17 14:00", task(id).blocks.single().let { "${it.date} ${it.time}" })
        assertNull(preview(id, "2026-12-18", null).block.time)
        // 09:10 in London is 14:40 in Kolkata: the same moment is not a move, whatever clock it is read on.
        val call = run(CreateTask("London call", block = at("2026-12-16", "09:10").copy(zone = "Europe/London")))
        assertEquals("2026-12-16 09:10 Europe/London", preview(call, "2026-12-16", "14:40", 90).block.let { "${it.date} ${it.time} ${it.zone}" })
    }

    @Test fun aDragShowsOverlapsAndBothDaysLoad() = scenario {
        run(Settings(capacity = listOf(120, 360, 360, 90, 60, 360, 0)))
        val study = run(CreateTask("Study", block = at("2026-12-16", "09:00", 120), deadline = Deadline("2026-12-17", "11:30")))
        run(CreateTask("Call with Priya", block = at("2026-12-17", "10:00", 30)))
        run(CreateTask("Lunch", block = at("2026-12-17", "11:00", 45)))
        val rows = store.readRows()
        val p = preview(study, "2026-12-17", "10:00", 75)
        assertEquals(rows, store.readRows(), "looking changes nothing")
        assertEquals(listOf("Call with Priya", "Lunch"), p.overlaps.map { it.title })
        assertEquals(listOf(DayLoad("2026-12-16", 120, 0, 90, false, 0), DayLoad("2026-12-17", 75, 150, 60, false, 90)), p.days)
        assertFalse(p.endsLate)
        assertTrue(preview(study, "2026-12-17", "10:30").endsLate)
        // Two separate facts: a full day without an overlap, and an overlap on a day with room.
        assertTrue(preview(study, "2026-12-17", "15:00").let { it.overlaps.isEmpty() && it.days.last().over > 0 })
        run(CreateTask("Dentist", block = at("2026-12-18", "09:00", 30)))
        assertTrue(preview(study, "2026-12-18", "09:00").let { it.overlaps.isNotEmpty() && it.days.last().over == 0 })
        assertEquals(emptyList(), preview(study, "2026-12-16", "09:00").overlaps, "it never overlaps itself")
        assertEquals(DayLoad("2026-12-19", 0, 120, 0, true, 0), preview(study, "2026-12-19", "09:00").days.last(), "a closed day is not over")
        // The preview and the calendar after the move agree, across midnight too.
        val night = preview(study, "2026-12-17", "23:00")
        assertEquals(listOf("2026-12-16", "2026-12-17", "2026-12-18"), night.days.map { it.date })
        run(EditBlock(study, night.block))
        assertEquals(night.days.map { it.after }, night.days.map { day(it.date).minutes })
        // A task without a block yet
        val plain = run(CreateTask("Read"))
        val added = preview(plain, "2026-12-17", "10:00", block = null)
        assertEquals("Call with Priya" to 30, added.overlaps.single().title to added.block.durationMin)
        assertEquals(listOf("2026-12-17"), added.days.map { it.date })
    }

    @Test fun oneDateOfARepeatIsPreviewedAlone() = scenario {
        val gym = run(CreateTask("Gym", block = at("2026-12-15", "07:00"), repeatRule = RepeatRule("daily", "2026-12-15")))
        val p = preview(gym, "2026-12-18", "07:30", occ = "$gym@2026-12-17")
        assertEquals("$gym@2026-12-18", p.overlaps.single().occurrenceId)
        assertEquals(listOf(60 to 0, 60 to 120), p.days.map { it.before to it.after })
        assertEquals("Choose which date to move.", raw(gym, "2026-12-18", "07:30").error())
    }

    @Test fun lockedPrivateWorkIsOnlyBusy() = scenario {
        unlock(true)
        val list = run(CreateList("Personal", isPrivate = true))
        val clinic = run(CreateTask("Clinic", listId = list, block = at("2026-12-16", "10:00")))
        val id = run(CreateTask("Study", block = at("2026-12-17", "09:00")))
        assertEquals("Clinic", preview(id, "2026-12-16", "10:30").overlaps.single().title)
        unlock(false)
        val text = store.previewMove(codec.encodeToString(MoveRequest(id, Deadline("2026-12-16", "10:30"), blockId = task(id).blocks.single().id)))
        assertFalse("Clinic" in text || clinic in text || list in text)
        val p = preview(id, "2026-12-16", "10:30")
        assertEquals(Overlap("Busy", null, null, p.overlaps.single().start, 60, true), p.overlaps.single())
        assertEquals(60 to 120, p.days.first().let { it.before to it.after })
        assertEquals("Unlock Private first", raw(clinic, "2026-12-16", "12:00", block = null).error())
        assertEquals("Unknown task", json(store.previewMove("""{"taskId":"x","start":{"date":"2026-12-16"}}""")).error())
        assertEquals("Unknown block", raw(id, "2026-12-16", "12:00", block = "x").error())
    }

    // Working hours

    @Test fun workingHoursAreOffUntilBothEndsAreSet() = scenario {
        assertNull(snapshot().settings.workHours)
        assertEquals("Choose both a start and an end time.", json(store.saveWorkHours("09:00", null)).error())
        assertEquals("Choose an end time after the start time.", json(store.saveWorkHours("18:00", "09:00")).error())
        assertFalse(json(store.saveWorkHours("9", "25:00")).getValue("ok").jsonPrimitive.boolean)
        json(store.saveWorkHours("10:30", "18:00")).done()
        assertEquals(WorkHours("10:30", "18:00"), snapshot().settings.workHours)
        run(Settings(appearance = "dark"))
        assertEquals(WorkHours("10:30", "18:00"), snapshot().settings.workHours, "other settings leave it alone")
        val file = backupResult(store.exportBackup(false, "1.3")).data!!
        json(store.saveWorkHours(null, null)).done()
        assertNull(snapshot().settings.workHours)
        backupResult(store.restoreBackup(file, true))
        assertEquals(WorkHours("10:30", "18:00"), snapshot().settings.workHours)
    }

    @Test fun suggestionsStayInsideWorkingHours() = scenario {
        fun suggest(due: Deadline?, minutes: Int = 60) =
            codec.decodeFromString<Deadline>(store.suggestWork(due?.let { codec.encodeToString(it) }, minutes)).let { "${it.date} ${it.time}" }
        json(store.saveWorkHours("11:30", "18:00")).done()
        assertEquals("2026-12-15 11:30", suggest(null))
        assertEquals("2026-12-17 11:30", suggest(Deadline("2026-12-18")))
        now += 7.hours // 17:00
        assertEquals("2026-12-16 11:30", suggest(null), "18:00 is closing time")
        assertEquals("2026-12-16 11:30", suggest(null, 600), "work longer than the day starts when it opens")
        assertEquals("2026-12-16 11:30", suggest(Deadline("2026-12-16", "12:45")))
        assertEquals("2026-12-15 18:00", suggest(Deadline("2026-12-15", "20:00")), "a deadline tonight matters more than the hours")
    }

    @Test fun laterTodayStaysInsideWorkingHours() = scenario {
        json(store.saveWorkHours("11:30", "14:00")).done()
        run(CreateTask("Meeting", block = at("2026-12-15", "12:00", 30)))
        val ids = listOf(45, 60, 30).map { run(CreateTask("Work $it", block = at("2026-12-14", "09:00", it))) }
        json(store.catchUp(codec.encodeToString(CatchUp(ids.map { CatchUpItem(it) }, "2026-12-15")))).done()
        assertEquals(listOf("12:30", null, "13:15"), ids.map { task(it).blocks.single().time }, "what does not fit stays on the day without a time")
        // A time the person picks is theirs.
        val late = run(CreateTask("Late", block = at("2026-12-14", "09:00")))
        json(store.catchUp(codec.encodeToString(CatchUp(listOf(CatchUpItem(late)), "2026-12-15", "21:00")))).done()
        assertEquals("21:00", task(late).blocks.single().time)
    }

    // Capacity

    @Test fun aDayWithoutACapacityIsNotAFreeDay() = scenario {
        assertTrue(day("2026-12-16").capacitySet)
        json(store.saveCapacity("[120,360,360,null,0,360,120]")).done()
        run(CreateTask("Study", block = at("2026-12-15", "09:00", 120)))
        val id = task(run(CreateTask("Essay", block = at("2026-12-16", "09:00", 600)))).id
        day("2026-12-16").let { assertFalse(it.capacitySet); assertFalse(it.closed) }
        day("2026-12-17").let { assertTrue(it.capacitySet); assertTrue(it.closed) }
        assertEquals(DayLoad("2026-12-16", 600, 600, null, false, 0), preview(id, "2026-12-16", "10:00").days.single())
        assertEquals(720, codec.decodeFromString<Plan>(store.plan("2026-12-14", "2026-12-17", null, null)).capacity, "a week adds up only the days that have one")
        assertEquals(CapacityChange("2026-12-15", Preferences().capacity, listOf(120, 360, 360, null, 0, 360, 120)), snapshot().settings.capacityChanges.single())
        // The older settings call sends seven numbers. Only a number that changed sets that day.
        run(Settings(capacity = snapshot().settings.capacity.toMutableList().also { it[0] = 60 }))
        assertFalse(day("2026-12-16").capacitySet)
        run(Settings(capacity = snapshot().settings.capacity.toMutableList().also { it[3] = 200 }))
        assertEquals(200, day("2026-12-16").let { assertTrue(it.capacitySet); it.capacity })
        assertEquals("Enter up to 24 hours for each of the seven days.", json(store.saveCapacity("[1,2]")).error())
        assertEquals("Enter up to 24 hours for each of the seven days.", json(store.saveCapacity("[1,2,3,4,5,6,1441]")).error())
    }
}
