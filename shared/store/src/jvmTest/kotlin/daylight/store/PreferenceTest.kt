package daylight.store

import daylight.core.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.measureTime

/** How the app is arranged, and the small calls for widgets. Tuesday 15 December 2026, 10:00. */
class PreferenceTest {
    private fun Phone.prefs(): AppPreferences = ok(store.appPreferences()).read("preferences")
    private fun Phone.save(changes: String) = store.saveAppPreferences(changes)
    private fun Phone.near(): NowAndNext = ok(store.nowAndNext()).read("focus")
    private val usual = AppPreferences.sections

    @Test fun nothingChangesForSomeoneWhoNeverLooks() = onPhone {
        run(CreateTask("Essay"))
        assertEquals(AppPreferences("today", usual.map { TodaySection(it, null) }, null, null, Routine(), Routine(), Routine(), "file", "schedule", "comfortable"), prefs())
        assertFalse("settings" in store.readRows())
    }

    @Test fun oneUndoForEachSave() = onPhone {
        val change = ok(save("""{"openingTab":"plan","sleepHours":{"start":"23:30","end":"07:00"},"weekend":{"morning":true},"swipeLeft":"delete"}"""))
        prefs().let {
            assertEquals("plan", it.openingTab); assertEquals(SleepHours("23:30", "07:00"), it.sleepHours); assertEquals("delete", it.swipeLeft)
            assertEquals(Routine(morning = true), it.weekend); assertEquals(Routine(), it.today, "Tuesday is a weekday")
        }
        setClock(19, 10)
        assertEquals(Routine(morning = true), prefs().today)
        ok(save("""{"openingTab":null}"""))
        assertEquals("today", prefs().openingTab)
        assertEquals("delete", prefs().swipeLeft, "what is left out stays")
        run(Undo); assertEquals("plan", prefs().openingTab)
        ok(store.undoChange(change.getValue("change").jsonPrimitive.long))
        assertEquals("schedule", prefs().swipeLeft)
        assertEquals("Choose one of the options.", refused(save("""{"openingTab":"games"}""")))
        assertEquals("Choose one of the options.", refused(save("""{"density":"huge"}""")))
        assertEquals("Choose when you go to sleep and when you get up.", refused(save("""{"sleepHours":{"start":"07:00","end":"07:00"}}""")))
        assertEquals("Something here isn’t valid. Check it and try again.", refused(save("""{"colour":"red"}""")))
        assertNull(prefs().sleepHours)
    }

    @Test fun orderOfToday() = onPhone {
        ok(save("""{"sections":["timeline","overdue"]}"""))
        assertEquals(usual.toSet(), prefs().sections.map { it.id }.toSet())
        assertTrue(prefs().sections.map { it.id }.let { it.indexOf("timeline") < it.indexOf("overdue") })
        ok(save("""{"sections":["unscheduled","timeline","allDay","missed","overdue","routine","next"]}"""))
        assertEquals(usual.asReversed(), prefs().sections.map { it.id })
        ok(save("""{"collapsed":{"overdue":true}}""")); ok(save("""{"collapsed":{"missed":false}}"""))
        assertEquals(mapOf("overdue" to true, "missed" to false), prefs().sections.filter { it.collapsed != null }.associate { it.id to it.collapsed })
        ok(save("""{"collapsed":{"overdue":null}}"""))
        assertNull(prefs().sections.single { it.id == "overdue" }.collapsed)
        assertEquals("Choose one of the options.", refused(save("""{"collapsed":{"nothing":true}}""")))
        ok(save("""{"sections":null}"""))
        assertEquals(usual, prefs().sections.map { it.id })
    }

    @Test fun whatBelongsToOnePhone() = onPhone {
        ok(save("""{"density":"compact","collapsed":{"overdue":true},"openingTab":"track"}"""))
        val file = json(store.exportBackup(false, "1.3")).text("data")!!
        val before = store.lastChange()
        ok(save("""{"density":"comfortable"}""")); ok(save("""{"density":"compact"}"""))
        assertEquals(before, store.lastChange(), "how dense this screen is, is no undo step")
        onPhone {
            ok(store.restoreBackup(file, true))
            assertEquals("track", prefs().openingTab)
            assertEquals("comfortable", prefs().density)
            assertTrue(prefs().sections.all { it.collapsed == null })
        }
        ok(store.restoreBackup(file, true))
        assertEquals("compact", prefs().density, "a restore leaves this phone’s own choices")
    }

    @Test fun valuesFromAnotherVersion() {
        val rows = mapOf("settings" to """{"appearance":"dark","screen":{"openingTab":"games","sections":["gone","timeline","timeline"],"sleepHours":{"start":"late","end":"07:00"},"swipeRight":"fly"}}""")
        for (version in 5L..7L) onUpgradedPhone(version, rows) {
            prefs().let {
                assertEquals("today", it.openingTab); assertNull(it.sleepHours); assertEquals("file", it.swipeRight)
                assertEquals(usual.toSet(), it.sections.map { s -> s.id }.toSet()); assertEquals(usual.size, it.sections.size)
            }
            val file = json(store.exportBackup(false, "1.3")).text("data")!!
            ok(store.restoreBackup(file, true))
            ok(save("""{"openingTab":"plan"}"""))
            assertEquals("plan", prefs().openingTab)
            assertEquals("dark", snapshot().settings.appearance)
        }
    }

    @Test fun nowAndNextForAWidget() = onPhone {
        fun at(time: String, minutes: Int) = WorkBlock(date = "2026-12-15", time = time, durationMin = minutes)
        assertEquals(NowAndNext(null, null, near().until), near())
        val essay = run(CreateTask("Essay", block = at("09:30", 60)))
        unlock(true)
        val hidden = run(CreateList("Personal", isPrivate = true))
        val diary = run(CreateTask("Diary", listId = hidden, block = at("11:00", 30)))
        assertEquals("Diary", near().next!!.title)
        unlock(false)
        val answer = store.nowAndNext()
        assertFalse("Diary" in answer || diary in answer, answer)
        near().let {
            assertEquals("Essay", it.now!!.title); assertEquals(essay, it.now!!.taskId)
            assertTrue(it.next!!.locked); assertNull(it.next!!.title); assertNull(it.next!!.taskId)
            assertEquals(it.now!!.end, it.until, "it changes when the essay is over")
        }
        val both: TodayFocus = codec.decodeFromString(store.focus())
        assertEquals(both.current!!.taskId, near().now!!.taskId)
        assertEquals(both.next!!.start.epochMillis, near().next!!.start)
        run(CreateTask("Gym", repeatRule = RepeatRule("daily", "2026-12-14"), block = WorkBlock(date = "2026-12-14", time = "10:45", durationMin = 20)))
        assertEquals("Gym", near().next!!.title)
        run(Undo)
        run(DeleteTasks(listOf(essay)))
        run(CreateTask("Send", deadline = Deadline("2026-12-15", "10:30")))
        near().let { assertNull(it.now); assertEquals("deadline", it.next!!.kind); assertNull(it.next!!.end); assertEquals(it.next!!.start, it.until) }
    }

    /** The limit is far above what it takes; read the printed times. */
    @Test fun smallCallsAreCheap() = onPhone {
        db.transaction {
            repeat(5_000) { i -> db.recordsQueries.putRecord("task:t$i", codec.encodeToString(Task("t$i", "Task $i", notes = "Some words", order = i,
                blocks = if (i % 9 == 0) listOf(WorkBlock("b", "2026-12-${10 + i % 20}", "09:00").resolved(zone)) else emptyList()))) }
            repeat(20_000) { i -> db.recordsQueries.putRecord("entry:e$i", codec.encodeToString(TrackEntry("e$i", "w", 1, "Asia/Kolkata", "2026-12-01", listOf(TrackValue("amount", "1"))))) }
        }
        assertEquals(556, db.recordsQueries.planRows().executeAsList().size, "tasks without a date are not even read")
        ok(store.startFocus("""{"taskId":"t1"}"""))
        for ((name, read) in listOf("now and next" to { store.nowAndNext() }, "focus session" to { store.focusSession() }, "whole focus()" to { store.focus() })) {
            val median = List(9) { measureTime { read() }.inWholeMicroseconds }.sorted()[4]
            println("widget $name median=${median / 1000.0}ms")
            assertTrue(median < 2_000_000, name)
        }
    }
}
