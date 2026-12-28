package daylight.store

import daylight.core.*
import kotlinx.datetime.*
import kotlin.test.*
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

private fun Rig.book() = requireNotNull(snapshot().tracking)
private fun Rig.starter(kind: String) = book().starters.single { it.starterKind == kind }
private fun Rig.stats(id: String) = book().progress.single { it.trackerId == id }
private fun Rig.alerts() = State(db.recordsQueries.allRecords().executeAsList().associate { it.key to it.payload })
    .trackerDeliveries(now, TimeZone.of("Asia/Kolkata"))

internal fun Rig.checkTrackerLifecycle() {
    assertEquals(13, book().starters.size)
    val water = starter("water").copy(repeatRule = RepeatRule("daily", "2026-12-15", times = listOf("10:00","14:00","18:00")),
        alerts = listOf(Alert("drink","occurrence")), healthRead = true)
    val id = run(SaveTracker(water))
    repeat(4) {
        run(LogEntry(id, listOf(TrackValue("amount","8"))))
        now += 1.days
    }
    now += 210.minutes
    run(LogEntry(id, listOf(TrackValue("amount","7"))))
    assertEquals(4, stats(id).streak)
    assertTrue(alerts().any { it.occurrenceId.endsWith("2026-12-19T14:00") })
    val logged = run(LogEntry(id, quick = true))
    assertEquals(5, stats(id).streak)
    assertFalse(alerts().any { it.occurrenceId.contains("2026-12-19") })
    run(ExcuseDays("2026-12-20","2026-12-20",id,"Travel"))
    now += 2.days
    assertEquals(5, stats(id).streak)
    assertEquals(0, stats(id).missed)
    run(LogEntry(id,listOf(TrackValue("amount","8"))))
    assertEquals(6, stats(id).streak)
    val before = book().entries.single { it.id == logged }
    run(LogEntry(id,listOf(TrackValue("amount","3")),id = logged))
    assertEquals(1, book().entries.single { it.id == logged }.history.size)
    run(Undo)
    assertEquals(before,book().entries.single { it.id == logged })
    run(DeleteEntry(logged)); run(Undo)
    assertEquals(before,book().entries.single { it.id == logged })
    val sample = HealthSample("abc",now.toEpochMilliseconds(),now.toEpochMilliseconds(),"330")
    repeat(2) { run(ImportHealth(id,listOf(sample,sample.copy(sampleId = "own",own = true)))) }
    assertEquals("1.32",book().entries.single { it.source == "health" }.value("amount"))
    val existing = book().trackers.single()
    run(SaveTracker(existing.copy(fields = existing.fields.map { it.copy(displayUnit = "oz") })))
    assertEquals("1.32",book().entries.single { it.source == "health" }.value("amount"))
    run(SaveTracker(existing.copy(isPrivate = true)),false)
    unlock(true)
    run(SaveTracker(existing.copy(isPrivate = true, name = "Sensitive")))
    unlock(false)
    assertEquals("Private",book().trackers.single().name)
    assertTrue(book().entries.isEmpty())
    assertTrue(alerts().isNotEmpty() && alerts().all { it.title == "Daylight reminder" && it.category == "log" })
    run(LogEntry(id,quick = true),false)
    unlock(true)
    run(SaveTracker(existing.copy(archived = true)))
    assertTrue(alerts().isEmpty())
    run(DeleteTracker(id)); run(Restore(id)); run(DeleteTracker(id))
    now += 31.days
    restart()
    assertTrue(book().trackers.isEmpty())
    assertTrue(book().entries.isEmpty())
}

internal fun Rig.checkTrackerLinks() {
    val fitness = run(SaveTracker(starter("fitness")))
    run(Settings(firstWeekday = 2))
    val series = RepeatRule("weekly","2026-12-15",weekdays = listOf(3),times = listOf("10:00"))
    val task = run(CreateTask("Run 5k",repeatRule = series))
    val values = listOf(TrackValue("workout",choices = listOf("run")),TrackValue("duration","32"))
    run(LinkTracker(task,fitness,emptyList()),false)
    run(LinkTracker(task,fitness,values))
    val occurrence = task + "@2026-12-15T10:00"
    repeat(2) { run(CompleteTasks(listOf(task),true,occurrenceId = occurrence)) }
    assertEquals(1.0,stats(fitness).total)
    assertEquals(occurrence,book().entries.single().sourceId)
    run(Undo)
    assertEquals(0.0,stats(fitness).total)
    val water = run(SaveTracker(starter("water").copy(repeatRule = series, alerts = listOf(Alert("log","occurrence")))))
    val alert = LogEntry(water,quick = true,occurrenceId = water + "@2026-12-15T10:00",alertId = "log")
    assertEquals(run(alert),run(alert))
    assertEquals(1.0,stats(water).total)
    val range = run(SaveRange("Next month",rollingDays = 30))
    val tracker = book().trackers.single { it.id == water }
    run(SaveTracker(tracker.copy(goal = TrackGoal("custom",3.0,rangeId = range))))
    run(DeleteRange(range))
    val frozen = requireNotNull(book().trackers.single { it.id == water }.goal)
    assertNull(frozen.rangeId)
    assertEquals("2026-12-15",frozen.start)
    assertEquals("2027-01-13",frozen.end)
    unlock(true)
    val medicine = run(SaveTracker(starter("medication")))
    assertNull(stats(medicine).doses.single().taken)
    now += 1.days
    assertNull(stats(medicine).doses.single().taken)
    assertTrue(book().entries.none { it.trackerId == medicine })
}

class TrackMathTest {
    private val t = TrackStarters.all("2026-12-15").first { it.starterKind == "period" }
    private fun estimate(days: String): CycleEstimate? {
        val records = days.split(" ").map { day -> TrackEntry(day,t.id,0,"UTC","2026-" + day,
            listOf(TrackValue("flow",choices = listOf("medium")))) }
        assertNull(TrackMath.cycle(t.copy(starterKind = null),records))
        return TrackMath.cycle(t,records)
    }
    @Test fun cycles() {
        val regular = requireNotNull(estimate("09-01 09-29 10-27 11-24"))
        assertEquals("2026-12-22",regular.next)
        assertEquals("2026-12-03",regular.fertileStart)
        assertEquals("2026-12-09",regular.fertileEnd)
        val seven = requireNotNull(estimate("08-01 08-27 09-29 10-30"))
        assertEquals(seven.earliest,seven.latest)
        val irregular = requireNotNull(estimate("08-01 08-26 09-30 10-30"))
        assertEquals("2026-11-24",irregular.earliest)
        assertEquals("2026-12-04",irregular.latest)
        assertEquals(28,estimate("04-01 05-11 06-08 07-06 08-03 08-31 09-28 10-26")?.average)
        assertEquals(29,estimate("09-01 09-29 10-28")?.average)
        assertNull(estimate("11-01 11-29"))
    }
    @Test fun crossMidnightAndConversions() {
        val sleep = TrackStarters.all("2026-12-15").first { it.starterKind == "sleep" }
        val values = TrackMath.values(sleep,listOf(TrackValue("bed","23:10"),TrackValue("wake","06:50")))
        assertEquals("460",values.single { it.fieldId == "duration" }.value)
        assertEquals(250.0,TrackMath.convert(1.0,"glasses","ml"))
        assertEquals(29.5735,TrackMath.convert(1.0,"oz","ml"))
    }
    @Test fun atMostAndWeeks() {
        val date = LocalDate.parse("2026-12-15")
        val week = TrackGoal("week",3.0)
        assertEquals("2026-12-13",week.window(date,1){ null }.start.toString())
        assertEquals("2026-12-14",week.window(date,2){ null }.start.toString())
        val goal = TrackGoal("day",2.0,atMost = true)
        val t = t.copy(goal = goal,revisions = listOf(GoalRevision("2026-12-10",goal)))
        val history = GoalHistory(t,emptyList(),listOf(Excuse("1","2026-12-12","2026-12-12")),2) { null }
        assertEquals(4,history.progress(date,false).completed)
        assertFalse(history.progress(date,false).met)
        assertFalse(history.progress(date,false).due)
        assertTrue(history.progress(date,true).due)
    }
}
