package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

/** What My progress will need later and nobody can rebuild. The clock starts on Tuesday 15 December 2026 at 10:00. */
class HistoryTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally { driver.close() }
    }

    private fun at(day: String, time: String, minutes: Int = 60) = WorkBlock(date = day, time = time, durationMin = minutes)
    private fun WorkBlock?.text() = this?.let { "$date $time $durationMin" }
    private fun List<BlockMove>.text() = map { it.from.text() to it.to.text() }
    private fun Rig.ms() = now.toEpochMilliseconds()
    private fun Rig.occ(id: String, day: String) = store.occurrence(id, "$id@$day")!!
    private fun Rig.catchUp(date: String, vararg items: CatchUpItem) =
        assertTrue("\"ok\":true" in store.catchUp(codec.encodeToString(CatchUp(items.toList(), date))))

    @Test fun everyWayOfMovingWorkIsRecorded() = scenario {
        val id = run(CreateTask("Essay", block = at("2026-12-14", "18:00"), deadline = Deadline("2026-12-20")))
        val other = run(CreateTask("Slides"))
        assertTrue(task(id).blockMoves.isEmpty(), "the first plan is not a move")
        val created = ms()
        now += 1.hours
        // Bulk schedule
        run(ScheduleBlocks(listOf(id, other), at("2026-12-16", "09:00")))
        assertEquals(listOf(null to "2026-12-16 09:00 60"), task(id).blockMoves.text())
        assertEquals(listOf(null to "2026-12-16 09:00 60"), task(other).blockMoves.text())
        // Edit or drag, then a drag of the edge
        val block = task(id).blocks.first()
        run(EditBlock(id, block.copy(date = "2026-12-13", time = "20:00")))
        run(EditBlock(id, block.copy(date = "2026-12-13", time = "20:00", durationMin = 90)))
        run(EditBlock(id, block.copy(date = "2026-12-13", time = "20:00", durationMin = 90)))
        assertEquals(3, task(id).blockMoves.size, "saving the same time again is not a move")
        assertEquals("2026-12-14 18:00 60" to "2026-12-13 20:00 60", task(id).blockMoves.text()[1])
        assertEquals("2026-12-13 20:00 60" to "2026-12-13 20:00 90", task(id).blockMoves.text()[2])
        // Catch up
        val second = task(id).blocks[1]
        run(DeleteBlock(id, second.id))
        assertEquals("2026-12-16 09:00 60" to null, task(id).blockMoves.text().last())
        catchUp("2026-12-17", CatchUpItem(id))
        assertEquals("2026-12-13 20:00 90" to "2026-12-17 20:00 90", task(id).blockMoves.text().last())
        assertEquals(created + 3_600_000, task(id).blockMoves.last().at)
        assertTrue(task(id).deadlineMoves.isEmpty())
        assertEquals("2026-12-20", task(id).deadline!!.date, "no way of moving work moves the deadline")
        // Undo takes the record back with the change
        run(Undo)
        assertEquals(4, task(id).blockMoves.size)
    }

    @Test fun theFirstPlanAndTheLatestNineteenAreKept() = scenario {
        val id = run(CreateTask("Essay", block = at("2026-12-14", "18:00")))
        val block = task(id).blocks.single()
        repeat(25) { run(EditBlock(id, block.copy(date = "2026-12-16", time = "10:${10 + it}"))) }
        assertEquals(20, task(id).blockMoves.size)
        assertEquals("2026-12-14 18:00 60", task(id).blockMoves.first().from.text())
        assertEquals("2026-12-16 10:34 60", task(id).blockMoves.last().to.text())
    }

    @Test fun oneDateOfARepeatKeepsItsOwnMoves() = scenario {
        val gym = run(CreateTask("Gym", block = at("2026-12-14", "07:00"), deadline = Deadline("2026-12-14", "09:00"),
            repeatRule = RepeatRule("daily", "2026-12-14")))
        val block = task(gym).blocks.single()
        run(EditBlock(gym, block.copy(date = "2026-12-16", time = "08:00"), "$gym@2026-12-16", "one"))
        assertEquals(listOf("2026-12-16 07:00 60" to "2026-12-16 08:00 60"), occ(gym, "2026-12-16").blockMoves.text())
        assertTrue(task(gym).blockMoves.isEmpty())
        run(EditOccurrence(gym, "$gym@2026-12-16", "postponed", start = Deadline("2026-12-18")))
        occ(gym, "2026-12-16").let { o ->
            assertEquals("2026-12-16 08:00 60" to "2026-12-18 08:00 60", o.blockMoves.text().last())
            assertEquals("2026-12-16" to "2026-12-18", o.startMoves.single().let { it.from!!.date to it.to!!.date })
            assertTrue(o.deadlineMoves.isEmpty())
        }
        catchUp("2026-12-17", CatchUpItem(gym, "$gym@2026-12-14"))
        occ(gym, "2026-12-14").let { o ->
            assertEquals(listOf("2026-12-14 07:00 60" to "2026-12-17 07:00 60"), o.blockMoves.text())
            assertEquals("2026-12-14" to "2026-12-17", o.deadlineMoves.single().let { it.from!!.date to it.to!!.date })
        }
        // Moving the whole series is recorded on the series.
        run(EditBlock(gym, block.copy(date = "2026-12-20", time = "06:00"), "$gym@2026-12-20", "all"))
        assertEquals("2026-12-14 07:00 60" to "2026-12-14 06:00 60", task(gym).blockMoves.text().single())
        // A repeat with only a date has nothing but its start to move.
        val plants = run(CreateTask("Water plants", repeatRule = RepeatRule("daily", "2026-12-15")))
        run(EditOccurrence(plants, "$plants@2026-12-15", "postponed", start = Deadline("2026-12-16")))
        assertEquals("2026-12-16", occ(plants, "2026-12-15").startMoves.single().to!!.date)
        run(Undo)
        assertTrue(occ(plants, "2026-12-15").startMoves.isEmpty())
    }

    @Test fun skippingAndCancelingRememberWhen() = scenario {
        val gym = run(CreateTask("Gym", repeatRule = RepeatRule("daily", "2026-12-15")))
        val skipped = ms()
        run(EditOccurrence(gym, "$gym@2026-12-15", "skipped"))
        now += 2.hours
        run(EditOccurrence(gym, "$gym@2026-12-16", "canceled"))
        assertEquals(skipped, occ(gym, "2026-12-15").droppedAt)
        assertEquals(ms(), occ(gym, "2026-12-16").droppedAt)
        run(EditOccurrence(gym, "$gym@2026-12-15", "open"))
        assertNull(occ(gym, "2026-12-15").droppedAt)
        val project = run(CreateTask("Placement prep", steps = listOf("Resume")))
        val practice = run(CreateTask("Practice", parentId = project, deadline = Deadline("2026-12-14"), repeatRule = RepeatRule("daily", "2026-12-14")))
        store.finish(listOf(project), false)
        assertEquals(ms(), occ(practice, "2026-12-15").droppedAt, "a finished project skips what is left of its repeats")
    }

    @Test fun editingAWholeSeriesKeepsWhatItWas() = scenario {
        val daily = RepeatRule("daily", "2026-12-14")
        val gym = run(CreateTask("Gym", block = at("2026-12-14", "07:00"), repeatRule = daily))
        run(SetRepeat(gym, daily.copy(interval = 2), "$gym@2026-12-18", "future"))
        assertTrue(task(gym).earlierRules.isEmpty(), "the split already keeps the first part")
        val split = task(gym)
        val weekly = RepeatRule("weekly", "2026-12-15")
        run(SetRepeat(gym, weekly))
        val kept = task(gym).earlierRules.single()
        assertEquals(EarlierRule(ms(), split.repeatRule!!, listOf(kept.blocks.single()), null, split.versions), kept)
        assertEquals("2026-12-18", kept.blocks.single().date)
        run(SetRepeat(gym, weekly))
        assertEquals(1, task(gym).earlierRules.size, "saving the same rule again changes nothing")
        run(SetRepeat(gym, null))
        assertEquals(weekly, task(gym).earlierRules.last().rule, "stopping the repeat keeps it too")
        run(Undo)
        assertEquals(1, task(gym).earlierRules.size)
    }

    @Test fun aCompletionKeepsItsTimeZone() = scenario {
        val once = run(CreateTask("Essay", steps = listOf("Outline")))
        val gym = run(CreateTask("Gym", repeatRule = RepeatRule("daily", "2026-12-15")))
        run(CompleteTasks(listOf(once, gym), true))
        assertEquals("Asia/Kolkata", task(once).history.single().zone)
        assertEquals("Asia/Kolkata", task(gym).history.single().zone)
        assertEquals("Asia/Kolkata", occ(gym, "2026-12-15").completedZone)
        run(EditOccurrence(gym, "$gym@2026-12-15", "open"))
        assertNull(occ(gym, "2026-12-15").completedZone)
    }

    @Test fun capacityChangesKeepTheirDate() = scenario {
        val usual = Preferences().capacity
        val exams = List(7) { 60 }
        run(Settings(appearance = "dark", capacity = usual))
        assertTrue(snapshot().settings.capacityChanges.isEmpty())
        run(Settings(capacity = List(7) { 30 }))
        run(Settings(capacity = exams))
        assertEquals(listOf(CapacityChange("2026-12-15", usual, exams)), snapshot().settings.capacityChanges, "one entry per day")
        now += 3.days
        run(Settings(capacity = usual))
        assertEquals(CapacityChange("2026-12-18", exams, usual), snapshot().settings.capacityChanges.last())
        run(Settings(timeFormat = "24"))
        assertEquals(2, snapshot().settings.capacityChanges.size)
        run(Undo); run(Undo)
        assertEquals(1, snapshot().settings.capacityChanges.size)
    }

    @Test fun historySurvivesRestartExportAndRestoreAndStaysOutOfTemplates() = scenario {
        val id = run(CreateTask("Essay", block = at("2026-12-14", "18:00")))
        run(EditBlock(id, task(id).blocks.single().copy(date = "2026-12-16")))
        val gym = run(CreateTask("Gym", block = at("2026-12-14", "07:00"), repeatRule = RepeatRule("daily", "2026-12-14")))
        run(EditOccurrence(gym, "$gym@2026-12-16", "postponed", start = Deadline("2026-12-18")))
        run(EditOccurrence(gym, "$gym@2026-12-17", "skipped"))
        run(SetRepeat(gym, RepeatRule("daily", "2026-12-14", interval = 2), "$gym@2026-12-16", "all"))
        run(CompleteTasks(listOf(id, gym), true))
        run(Settings(capacity = List(7) { 60 }))
        val copy = run(ApplyTemplate(run(SaveTemplate(id))))
        assertTrue(task(copy).blockMoves.isEmpty())
        val rows = store.readRows()
        assertTrue(listOf("blockMoves", "earlierRules", "completedZone", "capacityChanges", "\"zone\":\"Asia/Kolkata\"").all { name -> rows.values.any { name in it } })
        restart()
        assertEquals(rows, store.readRows())
        val file = backupResult(store.exportBackup(false, "1.3")).data!!
        run(DeleteTasks(listOf(id, gym)))
        backupResult(store.restoreBackup(file, true))
        assertEquals(rows, store.readRows())
    }

    @Test fun theSourceTemplateOfPrivateWorkStaysPrivate() = scenario {
        unlock(true)
        val list = run(CreateList("Personal", isPrivate = true))
        val template = run(SaveTemplate(run(CreateTask("Diary", listId = list))))
        val id = run(CreateTask("Public copy"))
        db.recordsQueries.putRecord("task:$id", codec.encodeToString(task(id).copy(sourceTemplate = template)))
        assertEquals(template, task(id).sourceTemplate)
        val file = backupResult(store.exportBackup(false, "1.3")).data!!
        unlock(false)
        assertNull(task(id).sourceTemplate)
        backupResult(store.restoreBackup(file, true))
        unlock(true)
        assertNull(task(id).sourceTemplate)
    }

    @Test fun theAssistantNeverSeesTheNewHistory() = scenario {
        val id = run(CreateTask("Essay", block = at("2026-12-14", "18:00"), deadline = Deadline("2026-12-18")))
        val gym = run(CreateTask("Gym", block = at("2026-12-15", "18:00"), repeatRule = RepeatRule("daily", "2026-12-14")))
        run(EditBlock(id, task(id).blocks.single().copy(date = "2026-12-16")))
        run(EditOccurrence(gym, "$gym@2026-12-16", "postponed", start = Deadline("2026-12-18")))
        run(CompleteTasks(listOf(id), true))
        val asked = listOf("When did I finish Essay?", "How is my week, am I overbooked?", "What about Gym?", "What did I finish this week?")
        val seen = asked.map { store.assistantContext(it) }
        val rows = store.readRows()
        // The same library without the new fields must read the same.
        for ((key, value) in rows) {
            val plain = codec.parseToJsonElement(value).let { j -> if (j !is JsonObject) j else JsonObject(j.filterKeys {
                it !in setOf("blockMoves", "startMoves", "deadlineMoves".takeIf { key.startsWith("occurrence:") }, "earlierRules", "droppedAt", "completedZone", "capacityChanges") }) }
            db.recordsQueries.putRecord(key, plain.toString().replace(",\"zone\":\"Asia/Kolkata\"}]", "}]"))
        }
        restart()
        assertNotEquals(rows, store.readRows())
        assertEquals(seen, asked.map { store.assistantContext(it) })
    }
}
