package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** Regressions for the 16 Dec 2026 walkthrough: unblocked dependents, list suggestions, week dots, quick-log reminders, postpone. */
class WalkthroughFixesTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally { driver.close() }
    }

    private fun Rig.raw(c: Command): JsonObject = codec.parseToJsonElement(store.execute(codec.encodeToString(Command.serializer(), c))).jsonObject
    private fun JsonObject.unblocked() = this["unblocked"]?.jsonArray?.map { it.jsonObject.getValue("title").jsonPrimitive.content }

    // #27: completing a prerequisite reports the dependents it made ready.
    @Test fun unblockedDependents() = scenario {
        val flour = run(CreateTask("Receive the flour delivery"))
        val butter = run(CreateTask("Order cultured butter"))
        val stollen = run(CreateTask("Stollen and fruit mince production"))
        val mince = run(CreateTask("Fruit mince pies"))
        run(AddDependency(flour, stollen)); run(AddDependency(flour, mince)); run(AddDependency(butter, mince))
        run(SetReady(stollen, true))
        val created = raw(CreateTask("Unrelated"))
        assertNull(created["unblocked"], "the key is absent when nothing became ready")
        assertEquals(setOf("ok", "id", "error", "change"), created.keys)

        val first = raw(CompleteTasks(listOf(flour), true))
        assertTrue(first.getValue("ok").jsonPrimitive.boolean)
        val ready = first.getValue("unblocked").jsonArray.single().jsonObject
        assertEquals(stollen, ready.getValue("id").jsonPrimitive.content)
        assertEquals("Stollen and fruit mince production", ready.getValue("title").jsonPrimitive.content)
        assertTrue(ready.getValue("readyToStart").jsonPrimitive.boolean)
        assertEquals(listOf("Fruit mince pies"), raw(CompleteTasks(listOf(butter), true)).unblocked())
        // Reopening re-blocks; completing a prerequisite together with its dependent lists nothing.
        run(CompleteTasks(listOf(flour, butter), false))
        assertNull(raw(CompleteTasks(listOf(flour, butter, stollen, mince), true))["unblocked"])
        run(CompleteTasks(listOf(flour, stollen), false))
        // Removing the last open prerequisite also makes the task ready.
        assertEquals(listOf("Stollen and fruit mince production"), raw(RemoveDependency(flour, stollen)).unblocked())
    }

    @Test fun unblockedNeverRevealsLockedPrivateTasks() = scenario {
        unlock(true)
        val personal = run(CreateList("Personal", isPrivate = true))
        val referral = run(CreateTask("Get the GP referral"))
        val physio = run(CreateTask("Book the physio", listId = personal))
        run(AddDependency(referral, physio))
        unlock(false)
        val locked = raw(CompleteTasks(listOf(referral), true))
        assertTrue(locked.getValue("ok").jsonPrimitive.boolean)
        assertNull(locked["unblocked"])
        assertFalse("physio" in locked.toString())
        run(Undo)
        unlock(true)
        assertEquals(listOf("Book the physio"), raw(CompleteTasks(listOf(referral), true)).unblocked())
    }

    // #34: filing suggestions.
    @Test fun listSuggestions() = scenario {
        fun suggest(id: String) = codec.decodeFromString<List<ListSuggestion>>(store.suggestLists(id)).map { it.name }
        unlock(true)
        val shop = run(CreateList("Shop & maintenance"))
        val supply = run(CreateList("Suppliers & orders"))
        val home = run(CreateList("Home"))
        val old = run(CreateList("Old shop"))
        val personal = run(CreateList("Personal", isPrivate = true))
        run(CreateTask("Call plumber about the floor drain", listId = shop))
        run(CreateTask("Fix the leaking dishwasher hose", listId = shop))
        run(CreateTask("Call Riverbend about the price increase", listId = supply))
        run(CreateTask("Call Mum", listId = home))
        run(CreateTask("Plumber invoice", listId = old))
        run(EditList(old, archived = true))
        run(CreateTask("Plumber quote for the flat", listId = personal))
        val inbox = run(CreateTask("Call plumber"))
        unlock(false)
        assertEquals(listOf("Shop & maintenance", "Suppliers & orders", "Home"), suggest(inbox))
        unlock(true)
        assertEquals("Shop & maintenance", suggest(inbox).first())
        assertTrue("Personal" in suggest(inbox), "Private lists are suggested only while unlocked")
        assertTrue(suggest(inbox).size <= 3)
        val hose = snapshot().tasks.single { it.title.startsWith("Fix the leaking") }.id
        assertFalse("Shop & maintenance" in suggest(hose), "never the task's own list")
        val secret = snapshot().tasks.single { it.title.startsWith("Plumber quote") }.id
        unlock(false)
        assertEquals("[]", store.suggestLists(secret))
        assertEquals("[]", store.suggestLists("missing"))
        assertTrue(suggest(run(CreateTask("Zebra"))).isEmpty())
        // Deterministic.
        assertEquals(store.suggestLists(inbox), store.suggestLists(inbox))
    }

    // #6: per-day week status uses the same rules as the streak.
    @Test fun trackerWeek() = scenario {
        fun progress(id: String) = snapshot().tracking!!.progress.single { it.trackerId == id }
        val zone = TimeZone.of("Asia/Kolkata")
        fun at(date: String, time: String) = LocalDate.parse(date).atTime(LocalTime.parse(time)).toInstant(zone).toEpochMilliseconds()
        run(Settings(firstWeekday = 2))
        val starter = snapshot().tracking!!.starters.single { it.starterKind == "water" }
        val water = run(SaveTracker(starter))
        run(LogEntry(water, listOf(TrackValue("amount", "9")), at = at("2026-12-13", "09:00")))
        run(LogEntry(water, listOf(TrackValue("amount", "3")), at = at("2026-12-14", "09:00")))
        run(LogEntry(water, listOf(TrackValue("amount", "8")), at = at("2026-12-15", "08:00")))
        run(ExcuseDays("2026-12-16", "2026-12-16", water, "Travel"))
        val stats = progress(water)
        assertEquals((14..20).map { "2026-12-$it" }, stats.week.map { it.day })
        assertEquals(listOf(true, true, false, false, false, false, false), stats.week.map { it.logged })
        assertEquals(listOf(false, true, false, false, false, false, false), stats.week.map { it.met })
        assertEquals("2026-12-16", stats.week.single { it.excused }.day)
        assertEquals(1, stats.streak)
        run(Settings(firstWeekday = 1))
        assertEquals((13..19).map { "2026-12-$it" }, progress(water).week.map { it.day })
        assertEquals(true, progress(water).week.first().met)
        // A weekly goal has no per-day result; a locked Private tracker exposes no days.
        val weekly = run(SaveTracker(starter.copy(name = "Weekly water", goal = TrackGoal("week", 40.0, "amount"))))
        assertTrue(progress(weekly).week.all { it.met == null })
        unlock(true)
        val mood = run(SaveTracker(snapshot().tracking!!.starters.single { it.starterKind == "mood" }.copy(isPrivate = true)))
        unlock(false)
        assertTrue(progress(mood).week.isEmpty())
    }

    // #28: a reminder's one-tap action is offered only where one tap is a sensible amount.
    @Test fun quickLogReminderCategory() = scenario {
        fun categories() = State(store.readRows()).trackerDeliveries(now, TimeZone.of("Asia/Kolkata"))
            .groupBy { it.ownerId }.mapValues { (_, d) -> d.map { it.category }.toSet() }
        val rule = RepeatRule("daily", "2026-12-15", times = listOf("20:00"))
        val alert = listOf(Alert("nudge", "occurrence"))
        val starter = snapshot().tracking!!.starters.single { it.starterKind == "water" }
        val water = run(SaveTracker(starter.copy(repeatRule = rule, alerts = alert)))
        val steps = run(SaveTracker(Tracker(name = "Steps", fields = listOf(TrackField("steps", "Steps", "count")),
            goal = TrackGoal("day", 8000.0, "steps"), repeatRule = rule, alerts = alert)))
        val pushups = run(SaveTracker(Tracker(name = "Push-ups", fields = listOf(TrackField("reps", "Reps", "count")),
            repeatRule = rule, alerts = alert)))
        val seen = categories()
        assertEquals(setOf("quickLog"), seen[water])
        assertEquals(setOf("log"), seen[steps])
        assertEquals(setOf("quickLog"), seen[pushups])
        // The Tracker rule mirrors the apps' "+1" chip; quickField itself is unchanged.
        val tracker = snapshot().tracking!!.trackers.single { it.id == steps }
        assertFalse(tracker.oneTapLog)
        assertNotNull(tracker.quickField)
    }

    // #2: the store accepts postponing a missed occurrence to tomorrow (the UI picks that default).
    @Test fun postponeMissedOccurrenceToTomorrow() = scenario {
        val id = run(CreateTask("Dairy order", deadline = Deadline("2026-12-10", "15:00"),
            repeatRule = RepeatRule("weekly", "2026-12-10", weekdays = listOf(5))))
        assertEquals(1, task(id).missed)
        val missed = task(id).nextOccurrenceId!!
        run(EditOccurrence(id, missed, "postponed", start = Deadline("2026-12-16", "15:00")))
        assertEquals(0, task(id).missed)
        assertEquals("2026-12-16", task(id).deadline?.date)
    }
}
