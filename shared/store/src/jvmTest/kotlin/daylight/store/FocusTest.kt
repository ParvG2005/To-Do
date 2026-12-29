package daylight.store

import daylight.core.*
import kotlinx.datetime.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.test.*

/** One focus session at a time, worked out from saved moments. */
class FocusTest {
    private val minute = 60_000L
    private fun Phone.session(): FocusView? = ok(store.focusSession()).read("session")
    private fun Phone.start(task: String, minutes: Int? = null, occurrence: String? = null, block: String? = null, replace: Boolean = false) =
        store.startFocus(codec.encodeToString(FocusRequest(task, occurrence, block, minutes, replace)))
    private fun view(answer: JsonObject): FocusView = answer.read("session")
    private fun Phone.saved() = rows("focus:").values.map { codec.decodeFromString<FocusTime>(it) }
    private fun Phone.measured() = saved().sumOf { t -> t.runs.sumOf { it.ms } } / minute

    /** From the plan: a short ready prerequisite is worked on across a restart, and its project goes on afterwards. */
    @Test fun placementProject() = onPhone {
        val project = run(CreateTask("Placement project"))
        val ready = run(CreateTask("Read the brief", parentId = project, block = WorkBlock(date = "2026-12-15", durationMin = 20)))
        val next = run(CreateTask("Write the outline", parentId = project))
        run(AddDependency(ready, next))
        assertEquals(listOf(ready), task(next).blockedBy)

        val id = view(ok(start(ready, 25))).id
        pass(6)
        ok(store.pauseFocus())
        reboot(30)
        session()!!.let {
            assertEquals("paused", it.state)
            assertEquals(6 * minute, it.elapsed)
            assertEquals(19 * minute, it.left)
            assertEquals(id, it.id)
        }
        ok(store.resumeFocus())
        pass(9)
        ok(store.finishFocus(id))
        assertNull(session())
        assertFalse(task(ready).done, "ending a session never completes the task")
        assertEquals(15, measured())

        val done = ok(store.execute(codec.encodeToString<Command>(CompleteTasks(listOf(ready), true))))
        assertEquals(listOf(next), done.read<List<ReadyTask>>("unblocked").map { it.id })
        assertEquals(emptyList(), task(next).blockedBy)
        ok(store.finishFocus(id)); restart(); ok(store.finishFocus(id))
        assertEquals(15, measured(), "counted once")
        assertEquals(15, progress().current.focusMinutes)
    }

    @Test fun elapsedComesFromMoments() = onPhone {
        val task = run(CreateTask("Essay"))
        ok(start(task, 25))
        pass(10)
        session()!!.let {
            assertEquals("running", it.state)
            assertEquals(10 * minute, it.elapsed)
            assertEquals(15 * minute, it.left)
            assertEquals(now.toEpochMilliseconds() + 15 * minute, it.endsAt)
            assertEquals(now.toEpochMilliseconds() - 10 * minute, it.countFrom)
        }
        restart()
        assertEquals(10 * minute, session()!!.elapsed, "the app was closed")
        // Someone sets the clock three hours ahead, then a day back. The phone kept counting.
        setClock(15, 13, 10)
        assertEquals(10 * minute, session()!!.elapsed)
        assertEquals(now.toEpochMilliseconds() + 15 * minute, session()!!.endsAt)
        setClock(14, 9)
        assertEquals(10 * minute, session()!!.elapsed)
        zone = TimeZone.of("Europe/London")
        restart()
        assertEquals(10 * minute, session()!!.elapsed)
        pass(5)
        ok(store.extendFocus(10))
        assertEquals(20 * minute, session()!!.left)
        assertEquals(35 * minute, session()!!.length)
    }

    @Test fun aRestartedPhoneUsesTheClock() = onPhone {
        val task = run(CreateTask("Essay"))
        ok(start(task))
        pass(10)
        reboot(5)
        assertEquals(15 * minute, session()!!.elapsed, "it went on while the phone was off")
        // From here the new start of the phone counts, not the clock.
        setClock(16, 10)
        assertEquals(15 * minute, session()!!.elapsed)
        pass(1)
        assertEquals(16 * minute, session()!!.elapsed)
        // The clock is behind after another start: what was saved stays, and nothing is taken away.
        now = Instant.parse("2026-12-01T00:00:00Z"); up = Uptime("third", 1000); restart()
        assertEquals(15 * minute, session()!!.elapsed)
        up = null
        restart()
        pass(2)
        assertEquals(17 * minute, session()!!.elapsed, "a phone that can’t tell uses the clock")
    }

    @Test fun aTimerThatEndedWhileTheAppWasClosed() = onPhone {
        val task = run(CreateTask("Essay"))
        val id = view(ok(start(task, 25))).id
        val end = now.toEpochMilliseconds() + 25 * minute
        pass(90)
        restart()
        session()!!.let {
            assertEquals("over", it.state)
            assertEquals(25 * minute, it.elapsed, "nobody said that the work went on")
            assertEquals(0, it.left)
            assertEquals(end, it.endsAt)
        }
        reboot(10)
        assertEquals("over", session()!!.state)
        assertEquals(end, session()!!.endsAt)
        // Going on starts from now, without the time in between.
        ok(store.extendFocus(10))
        assertEquals("running", session()!!.state)
        assertEquals(10 * minute, session()!!.left)
        pass(4)
        ok(store.finishFocus(id))
        assertEquals(29, measured())
        assertEquals(2, saved().single().runs.size)
    }

    @Test fun pausesAreLeftOut() = onPhone {
        val task = run(CreateTask("Essay"))
        ok(start(task))
        session()!!.let { assertNull(it.length); assertNull(it.left); assertNull(it.endsAt) }
        assertEquals("A stopwatch has no end to move.", refused(store.extendFocus(5)))
        pass(3); ok(store.pauseFocus()); ok(store.pauseFocus())
        assertNull(session()!!.countFrom)
        pass(60); ok(store.resumeFocus()); ok(store.resumeFocus()); pass(4)
        assertEquals(7 * minute, session()!!.elapsed)
        assertEquals("Choose between 1 minute and 24 hours.", refused(store.extendFocus(0)))
    }

    @Test fun startingAnotherAsks() = onPhone {
        val first = run(CreateTask("Essay")); val second = run(CreateTask("Slides"))
        val id = view(ok(start(first, 25))).id
        pass(5)
        assertEquals(id, view(ok(start(first, 25))).id, "a second tap is not a second session")
        val asked = json(start(second, 10))
        assertEquals("false", asked["ok"].toString())
        assertEquals("Essay", asked.read<FocusView>("running").title)
        assertEquals("You’re still focusing on “Essay”. End that session first?", asked.text("error"))
        assertEquals(id, session()!!.id)
        ok(start(second, 10, replace = true))
        assertEquals("Slides", session()!!.title)
        assertEquals(listOf(first), saved().map { it.taskId })
        assertEquals(5, measured())
        assertEquals("That session has already ended.", refused(store.finishFocus("nothing")))
    }

    @Test fun whatCanBeStarted() = onPhone {
        val done = run(CreateTask("Finished")); run(CompleteTasks(listOf(done), true))
        assertEquals("That task is already done. Reopen it first.", refused(start(done)))
        val gone = run(CreateTask("Gone")); run(DeleteTasks(listOf(gone)))
        assertEquals("Task was deleted", refused(start(gone)))
        val task = run(CreateTask("Essay", block = WorkBlock(date = "2026-12-15", time = "11:00", durationMin = 45)))
        assertEquals("Choose between 1 minute and 24 hours.", refused(start(task, 0)))
        assertEquals("That work block no longer exists.", refused(start(task, 10, block = "nothing")))
        val block = task(task).blocks.single().id
        assertEquals(block, view(ok(start(task, 45, block = block))).blockId)
        // Work that still waits on something can be started.
        val waiting = run(CreateTask("After")); run(AddDependency(task, waiting))
        ok(start(waiting, 10, replace = true))
    }

    @Test fun oneDateOfARepeat() = onPhone {
        val gym = run(CreateTask("Gym", repeatRule = RepeatRule("daily", "2026-12-14")))
        val yesterday = "$gym@2026-12-14"; val today = "$gym@2026-12-15"
        run(CompleteTasks(listOf(gym), true, occurrenceId = yesterday))
        assertEquals("That date is already done. Reopen it first.", refused(start(gym, 30, yesterday)))
        assertEquals(today, view(ok(start(gym, 30))).occurrenceId)
        pass(30)
        run(CompleteTasks(listOf(gym), true, occurrenceId = today))
        assertTrue(session()!!.done, "completing it does not end the session")
        ok(store.finishFocus(session()!!.id))
        assertEquals(listOf(today), saved().map { it.occurrenceId })
        assertEquals(listOf(today), progress().current.focused)
        assertTrue(view(ok(start(gym, 30))).occurrenceId == "$gym@2026-12-16")
    }

    @Test fun finishingIsOneUndoStep() = onPhone {
        val task = run(CreateTask("Essay"))
        val id = view(ok(start(task, 25))).id
        pass(12)
        val finished = ok(store.finishFocus(id))
        assertEquals(12 * minute, finished["measured"]!!.jsonPrimitive.long)
        assertEquals(12, progress().current.focusMinutes)
        ok(store.undoChange(finished["change"]!!.jsonPrimitive.long))
        assertEquals(0, progress().current.focusMinutes)
        assertNull(session(), "undo takes the time back, it does not start the session again")
        run(Redo)
        assertEquals(12, progress().current.focusMinutes)
        // Pausing and starting are not undo steps.
        val before = store.lastChange()
        ok(start(task, 5)); ok(store.pauseFocus()); ok(store.resumeFocus())
        assertEquals(before, store.lastChange())
        ok(store.finishFocus(session()!!.id))
        assertEquals(1, saved().size, "nothing was measured, so nothing is saved")
    }

    @Test fun deletingTheTask() = onPhone {
        val task = run(CreateTask("Essay")); val other = run(CreateTask("Slides"))
        ok(start(task, 25))
        pass(5)
        run(DeleteTasks(listOf(task)))
        assertNull(session())
        pass(30)
        run(Undo)
        session()!!.let { assertEquals("paused", it.state); assertEquals(5 * minute, it.elapsed) }
        ok(store.resumeFocus())
        pass(1)
        run(DeleteTasks(listOf(task)))
        ok(start(other))
        assertEquals(6, measured(), "its time is kept with the deleted task")
        run(Restore(task))
        assertEquals("Slides", session()!!.title)
        ok(store.finishFocus(session()!!.id))
        run(DeleteTasks(listOf(task))); run(DeleteNow(task, true))
        assertEquals(emptyMap(), rows("focus:"), "gone for good, and its time with it")
        assertFalse(db.recordsQueries.allOperations().executeAsList().any { task in it.changes })
        // Undoing the creation ends it in the same way.
        val short = run(CreateTask("Short"))
        ok(start(short, 25)); pass(1); run(Undo)
        assertNull(session())
        pass(10); run(Redo)
        assertEquals(1 * minute, session()!!.elapsed)
        run(DeleteTasks(listOf(short))); run(DeleteNow(short, true))
        assertNull(session())
        ok(start(other))
        assertEquals("Slides", session()!!.title)
    }

    @Test fun lockedPrivateSaysNothing() = onPhone {
        unlock(true)
        val hidden = run(CreateList("Personal", isPrivate = true))
        val task = run(CreateTask("Diary", listId = hidden)); val open = run(CreateTask("Essay"))
        val id = view(ok(start(task, 25))).id
        pass(5)
        unlock(false)
        val answer = store.focusSession()
        assertFalse("Diary" in answer || task in answer, answer)
        session()!!.let { assertTrue(it.locked); assertEquals("running", it.state); assertEquals(20 * minute, it.left) }
        val asked = start(open)
        assertFalse("Diary" in asked || task in asked, asked)
        assertEquals("You’re still focusing on a Private task. End that session first?", refused(asked))
        for (reply in listOf(store.pauseFocus(), store.resumeFocus(), store.extendFocus(5))) { ok(reply); assertFalse("Diary" in reply || task in reply, reply) }
        pass(3)
        val finished = store.finishFocus(id)
        ok(finished)
        assertFalse("Diary" in finished || task in finished, finished)
        assertEquals("Unlock Private first", refused(store.execute(codec.encodeToString<Command>(Undo))))
        progress().let { assertEquals(0, it.current.focusMinutes); assertEquals(emptyList(), it.current.focused) }
        assertEquals("Unlock Private first", refused(start(task)))
        unlock(true)
        assertEquals(8, progress().current.focusMinutes)
    }

    /** The tracker belongs to finishing the task. A session is time, so it never logs one. */
    @Test fun aLinkedTrackerIsLoggedOnce() = onPhone {
        val water = run(SaveTracker(TrackStarters.all("2026-12-15").first { it.starterKind == "water" }))
        val field = snapshot().tracking!!.trackers.single().fields.first().id
        val task = run(CreateTask("Walk"))
        run(LinkTracker(task, water, listOf(TrackValue(field, "1"))))
        ok(start(task, 10)); pass(10)
        ok(store.finishFocus(session()!!.id))
        assertEquals(0, rows("entry:").size)
        ok(start(task, 10)); pass(2)
        run(CompleteTasks(listOf(task), true))
        assertEquals(1, rows("entry:").size)
        ok(store.finishFocus(session()!!.id))
        assertEquals(1, rows("entry:").size)
    }

    /** The message after a session leaves the seconds out, and so does My progress. The total is of all the seconds. */
    @Test fun secondsAreLeftOut() = onPhone {
        val essay = run(CreateTask("Essay"))
        setClock(14, 10); ok(start(essay)); pass(9, 40); ok(store.finishFocus(session()!!.id))
        setClock(15, 10); ok(start(essay)); pass(5, 40); ok(store.finishFocus(session()!!.id))
        progress(ProgressRequest("week")).current.let {
            assertEquals(listOf(9, 5), it.days.take(2).map { day -> day.focusMinutes })
            assertEquals(15, it.focusMinutes)
        }
        assertEquals(5, progress().current.focusMinutes)
    }

    /** Nobody pauses on a whole second. The parts of a second at each pause add up to the same time in both places. */
    @Test fun aPauseCostsNoMinuteInProgress() = onPhone {
        ok(start(run(CreateTask("Essay")), 25))
        pass(10, millis = 900); ok(store.pauseFocus())
        pass(5, millis = 100); ok(store.resumeFocus())
        pass(20)
        assertEquals(25 * minute, ok(store.finishFocus(session()!!.id)).getValue("measured").jsonPrimitive.long)
        assertEquals(25, progress().current.focusMinutes)
        assertEquals(25, progress().current.days.single().focusMinutes)
    }

    @Test fun focusTimeInProgress() = onPhone {
        val uni = run(CreateList("Uni"))
        val essay = run(CreateTask("Essay", listId = uni, tags = listOf("term"), block = WorkBlock(date = "2026-12-15", time = "09:00", durationMin = 60)))
        val slides = run(CreateTask("Slides"))
        setClock(14, 23, 40); ok(start(slides, 50)); pass(50); ok(store.finishFocus(session()!!.id))
        setClock(15, 10); ok(start(essay)); pass(12, 20); ok(store.pauseFocus()); pass(5); ok(store.resumeFocus()); pass(3)
        assertEquals(30, progress().current.focusMinutes, "a session that still runs is not counted")
        ok(store.finishFocus(session()!!.id))
        progress().let {
            assertEquals(45, it.current.focusMinutes)
            assertEquals(60, it.current.minutes, "planned time stays as it is")
            assertEquals(45, it.current.days.single().focusMinutes)
            assertEquals(setOf(essay, slides), it.current.focused.toSet())
            // The day before, up to the same time of day.
            assertEquals(0, it.earlier.focusMinutes)
            assertEquals("focus", it.focus!!.what)
            assertTrue(it.focus!!.nothing)
            assertTrue(it.changes.none { change -> change.what == "focus" })
        }
        progress(ProgressRequest("week")).let {
            assertEquals(65, it.current.focusMinutes)
            assertEquals(listOf(20, 45), it.current.days.take(2).map { day -> day.focusMinutes })
        }
        assertEquals(15, progress(ProgressRequest(listId = uni)).current.focusMinutes)
        assertEquals(15, progress(ProgressRequest(tag = "Term")).current.focusMinutes)
        // It stays on its day after travelling.
        zone = TimeZone.of("America/New_York")
        assertEquals(20, progress(ProgressRequest("day", "2026-12-14")).current.focusMinutes)
    }

    @Test fun backups() = onPhone {
        unlock(true)
        val plain = store.exportBackup(true, "1.3")
        val task = run(CreateTask("Essay")); val hidden = run(CreateList("Personal", isPrivate = true)); val diary = run(CreateTask("Diary", listId = hidden))
        for (id in listOf(task, diary)) { ok(start(id, 25)); pass(10); ok(store.finishFocus(session()!!.id)) }
        ok(start(task, 25))
        fun file(private: Boolean) = json(store.exportBackup(private, "1.3")).text("data")!!
        val all = file(true); val public = file(false)
        ok(store.restoreBackup(all, true))
        assertNull(session(), "a running session belongs to this phone, not to the file")
        assertEquals(setOf(task, diary), saved().map { it.taskId }.toSet())
        assertFalse(store.isUnlocked)
        ok(store.restoreBackup(public, true))
        assertEquals(listOf(task), saved().map { it.taskId })
        assertEquals(10, progress().current.focusMinutes)
        // A file from before focus time has none, and is still whole.
        ok(store.restoreBackup(json(plain).text("data")!!, true))
        assertEquals(emptyList(), saved())
    }

    @Test fun librariesFromOlderVersions() {
        val task = codec.encodeToString(Task("a", "Essay", createdAt = 1))
        assertFalse("estimate" in task)
        for (version in 5L..7L) onUpgradedPhone(version, mapOf("task:a" to task)) {
            assertNull(session(), "version $version")
            ok(start("a", 25)); pass(5); restart()
            ok(store.finishFocus(session()!!.id))
            assertEquals(5, progress().current.focusMinutes)
            assertEquals(task, store.readRows()["task:a"], "the task itself is not written again")
        }
    }

    @Test fun anEstimateIsOneUndoStep() = onPhone {
        val task = run(CreateTask("Essay"))
        ok(store.setEstimate(task, 40))
        assertEquals(40, task(task).estimateMin)
        run(Undo)
        assertNull(task(task).estimateMin)
        run(Redo)
        ok(store.setEstimate(task, null))
        assertNull(task(task).estimateMin)
        assertEquals("Choose between 1 minute and 24 hours.", refused(store.setEstimate(task, 0)))
        ok(store.setEstimate(task, 40))
        val template = run(SaveTemplate(task))
        assertEquals(40, task(run(ApplyTemplate(template, anchor = "2027-01-04"))).estimateMin)
        ok(store.restoreBackup(json(store.exportBackup(false, "1.3")).text("data")!!, true))
        assertEquals(40, task(task).estimateMin)
    }
}
