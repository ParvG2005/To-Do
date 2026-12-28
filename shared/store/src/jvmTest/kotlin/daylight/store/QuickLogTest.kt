package daylight.store

import daylight.core.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.test.*

/** Logging with one tap, and the month and day views of a tracker. Tuesday 15 December 2026, 10:00. */
class QuickLogTest {
    private fun starter(kind: String) = TrackStarters.all("2026-12-15").first { it.starterKind == kind }
    private fun Phone.add(kind: String, change: (Tracker) -> Tracker = { it }) = run(SaveTracker(change(starter(kind))))
    private fun Phone.quick(): List<QuickLogView> = ok(store.quickLogs()).read("trackers")
    private fun Phone.quick(id: String) = quick().single { it.trackerId == id }
    private fun Phone.log(request: QuickLogRequest) = store.quickLog(codec.encodeToString(request))
    private fun Phone.choose(input: TrackerChoicesInput) = store.saveTrackerChoices(codec.encodeToString(input))
    private fun Phone.month(id: String, month: String = "2026-12"): TrackerMonth = ok(store.trackerMonth(id, month)).read("month")
    private fun Phone.day(id: String, day: Int) = month(id).days.single { it.day == "2026-12-" + "$day".padStart(2, '0') }
    private fun Phone.ring(id: String) = snapshot().tracking!!.progress.single { it.trackerId == id }.total
    private fun Phone.entries() = snapshot().tracking!!.entries.filter { it.deletedAt == null }

    /** From the plan: 250 ml changes the ring, the entry and the goal together, and one Undo takes back all three. */
    @Test fun aGlassOfWater() = onPhone {
        val water = add("water")
        ok(store.saveGoal(codec.encodeToString(GoalInput(metric = "tracker", trackerId = water))))
        fun goal() = ok(store.goals(null)).read<List<GoalView>>("goals").single().result.value
        val view = quick(water)
        assertEquals("ml", view.unit)
        assertEquals(listOf("1" to 250.0, "2" to 500.0, "4" to 1000.0), view.amounts.map { it.value to it.shown })
        assertEquals("usual", view.from)
        assertFalse(view.confirm || view.sheet)
        val logged = ok(log(QuickLogRequest(water, "1")))
        assertEquals(250.0, logged.read<QuickAmount>("logged").shown)
        assertEquals(1.0, ring(water)); assertEquals(1.0, goal())
        val opened: List<TrackEntry> = ok(store.trackerDay(water, "2026-12-15")).read("entries")
        assertEquals(listOf(logged.text("id")), opened.map { it.id })
        assertEquals(1, day(water, 15).entries)
        ok(store.undoChange(logged.getValue("change").jsonPrimitive.long))
        assertEquals(0.0, ring(water)); assertEquals(0.0, goal()); assertEquals(emptyList(), entries())
        assertEquals("none", day(water, 15).state)
    }

    @Test fun ownAmountsAndUnits() = onPhone {
        val water = add("water")
        // A can is 330 ml, not the nearest tenth of a glass.
        assertEquals(QuickAmount("1.32", 330.0), ok(log(QuickLogRequest(water, amount = 330.0))).read("logged"))
        for (ml in 1..1000) assertEquals(ml.toDouble(), QuickLog.shown(starter("water").fields[0], QuickLog.stored(starter("water").fields[0], ml.toDouble()).toDouble()))
        assertEquals("Enter an amount above 0.", refused(log(QuickLogRequest(water, amount = 0.0))))
        assertEquals("Enter an amount above 0.", refused(log(QuickLogRequest(water, amount = 0.4))), "less than a millilitre")
        ok(choose(TrackerChoicesInput(water, amounts = listOf(750.0, 200.0))))
        quick(water).let { assertEquals("chosen", it.from); assertEquals(listOf(200.0, 750.0), it.amounts.map { a -> a.shown }) }
        run(Undo); assertEquals("usual", quick(water).from); run(Redo)
        ok(choose(TrackerChoicesInput(water, amounts = emptyList())))
        assertEquals("usual", quick(water).from)
        assertEquals("Choose up to four different amounts above 0.", refused(choose(TrackerChoicesInput(water, amounts = listOf(200.0, 200.2)))))
        run(SaveTracker(snapshot().tracking!!.trackers.single().let { t -> t.copy(fields = t.fields.map { it.copy(displayUnit = "oz") }) }))
        quick(water).let { assertEquals("oz", it.unit); assertEquals(listOf(8.0, 16.0, 32.0), it.amounts.map { a -> a.shown }) }
    }

    @Test fun amountsFitTheTracker() = onPhone {
        assertEquals(listOf("5", "10", "20"), quick(add("meditation")).amounts.map { it.value })
        val steps = run(SaveTracker(Tracker(name = "Steps", fields = listOf(TrackField("n", "Steps", "count")), goal = TrackGoal("day", 8000.0, "n"))))
        assertEquals(listOf("1000", "2000", "4000"), quick(steps).amounts.map { it.value })
        val pages = run(SaveTracker(Tracker(name = "Pages", fields = listOf(TrackField("n", "Pages", "count")), goal = TrackGoal("day", 20.0, "n"))))
        assertEquals(listOf("5", "10", "20"), quick(pages).amounts.map { it.value })
        val done = run(SaveTracker(Tracker(name = "Vitamins", fields = listOf(TrackField("y", "Taken", "yesNo")))))
        assertEquals(listOf("true"), quick(done).amounts.map { it.value })
        ok(log(QuickLogRequest(done, "true")))
        quick(add("fitness")).let { assertTrue(it.sheet, "a workout needs its type"); assertEquals("min", it.unit) }
        assertEquals("Open the log sheet to fill in the rest.", refused(log(QuickLogRequest(quick().last().trackerId, "30"))))
        assertTrue(quick(add("sleep")).let { it.sheet && it.amounts.isEmpty() })
        assertTrue(quick(add("spending")).amounts.isEmpty(), "nobody can guess what was spent")
    }

    @Test fun amountsAreLearned() = onPhone {
        val water = add("water")
        repeat(3) { ok(log(QuickLogRequest(water, amount = 750.0))) }
        assertEquals("usual", quick(add("meditation")).from)
        quick(water).let { assertEquals("learned", it.from); assertEquals(listOf(250.0, 500.0, 750.0), it.amounts.map { a -> a.shown }) }
        ok(log(QuickLogRequest(water, amount = 100.0)))
        assertEquals(listOf(250.0, 500.0, 750.0), quick(water).amounts.map { it.shown }, "once is not a habit")
        pass(200 * 24 * 60)
        assertEquals("usual", quick(water).from, "habits from half a year ago are over")
        unlock(true)
        val weight = add("weight")
        assertTrue(quick(weight).amounts.isEmpty())
        run(LogEntry(weight, listOf(TrackValue("weight", "72.4"))))
        assertEquals(listOf(72.4), quick(weight).amounts.map { it.shown })
    }

    @Test fun sensitiveLogsAskTwice() = onPhone {
        unlock(true)
        val water = add("water") { it.copy(isPrivate = true) }
        assertTrue(quick(water).confirm)
        val asked = json(log(QuickLogRequest(water, "1")))
        assertEquals("false", asked["ok"].toString())
        assertTrue(asked.getValue("confirm").jsonPrimitive.boolean)
        assertEquals(JsonNull, asked["again"])
        assertEquals(emptyList(), entries())
        val id = ok(log(QuickLogRequest(water, "1", confirmed = true))).text("id")
        pass(3)
        assertEquals(id, quick(water).recent!!.entryId)
        val again = json(log(QuickLogRequest(water, "1")))
        assertEquals("You logged the same a few minutes ago. Log it again?", again.text("error"))
        assertEquals(id, again.read<RecentLog>("again").entryId)
        assertEquals(JsonNull, json(log(QuickLogRequest(water, "2")))["again"], "another amount is another log")
        pass(3)
        assertNull(quick(water).recent)
        assertEquals(JsonNull, json(log(QuickLogRequest(water, "1")))["again"])
        val medicine = add("medication")
        quick(medicine).let { assertTrue(it.confirm && it.sheet) }
        run(LogEntry(medicine, listOf(TrackValue("dose", "5"), TrackValue("taken", "true"), TrackValue("time", "09:00"))))
        assertNotNull(quick(medicine).recent, "the sheet can say that a dose was just logged")
        unlock(false)
        assertEquals(emptyList(), quick())
        assertEquals("Unlock Private first", refused(log(QuickLogRequest(water, "1", confirmed = true))))
        assertEquals("Unlock Private first", refused(store.trackerMonth(water, "2026-12")))
        assertEquals("Unlock Private first", refused(store.trackerDay(water, "2026-12-15")))
        assertEquals("Unlock Private first", refused(choose(TrackerChoicesInput(water, favorite = true))))
    }

    @Test fun everyDayOfTheMonth() = onPhone {
        setClock(8, 9)
        val water = add("water") { it.copy(goal = TrackGoal("day", 2.0, "amount")) }
        val limit = run(SaveTracker(Tracker(name = "Coffee", fields = listOf(TrackField("n", "Cups", "count")), goal = TrackGoal("day", 2.0, "n", atMost = true))))
        val week = run(SaveTracker(Tracker(name = "Runs", fields = listOf(TrackField("n", "Runs", "count")), goal = TrackGoal("week", 3.0, "n"))))
        for ((day, cups) in listOf(9 to 1, 10 to 3, 12 to 1)) { setClock(day, 9); for (id in listOf(water, limit)) ok(log(QuickLogRequest(id, "$cups"))) }
        setClock(13, 9); ok(log(QuickLogRequest(week, "1")))
        setClock(15, 9)
        run(ExcuseDays("2026-12-11", "2026-12-12"))
        ok(log(QuickLogRequest(water, "1"))); ok(log(QuickLogRequest(limit, "1")))
        fun states(id: String) = (9..16).map { day(id, it).state }
        assertEquals(listOf("missed", "met", "excused", "excused", "none", "none", "logged", "none"), states(water))
        assertEquals(listOf("met", "over", "excused", "excused", "none", "none", "logged", "none"), states(limit))
        assertEquals("logged", day(week, 13).state, "a goal for the week doesn’t judge a day")
        day(water, 9).let { assertEquals(250.0, it.amount); assertEquals(50, it.share) }
        assertEquals(150, day(water, 10).share)
        assertEquals(31, month(water).days.size)
        assertEquals(1, day(water, 12).entries, "an excused day still opens its entries")
        ok(log(QuickLogRequest(water, "1")))
        assertEquals("met", day(water, 15).state, "reached before the day is over")
        ok(log(QuickLogRequest(limit, "2")))
        assertEquals("over", day(limit, 15).state)
    }

    @Test fun favouritesAndMilestones() = onPhone {
        val water = add("water"); val other = add("meditation")
        assertNull(month(water).milestones)
        ok(choose(TrackerChoicesInput(water, favorite = true)))
        ok(choose(TrackerChoicesInput(water, milestones = true)))
        assertEquals(listOf(true, false), listOf(water, other).map { quick(it).favorite })
        for (day in 1..8) { setClock(day, 9); ok(log(QuickLogRequest(water, "1"))); ok(log(QuickLogRequest(water, "1"))) }
        assertEquals(Milestones(8, listOf(Milestone(7, "2026-12-07")), 30), month(water).milestones)
        run(Undo)
        assertEquals(8, month(water).milestones!!.days)
        assertFalse("trackerChoices" in store.snapshot())
        val file = json(store.exportBackup(false, "1.3")).text("data")!!
        run(DeleteTracker(water)); run(DeleteNow(water, true))
        assertFalse(water in store.readRows()["settings"].orEmpty())
        ok(store.restoreBackup(file, true))
        assertTrue(quick(water).favorite)
        assertEquals(730, QuickLog.milestones(List(400) { "x" }).next)
    }

    @Test fun privateChoicesStayOutOfAPublicBackup() = onPhone {
        unlock(true)
        val water = add("water") { it.copy(isPrivate = true) }
        ok(choose(TrackerChoicesInput(water, favorite = true)))
        val file = json(store.exportBackup(false, "1.3")).text("data")!!
        ok(store.restoreBackup(file, true))
        assertFalse(water in store.readRows()["settings"].orEmpty())
    }
}
