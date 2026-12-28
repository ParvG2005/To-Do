package daylight.store

import daylight.core.*
import kotlinx.datetime.*
import kotlin.test.*
import kotlin.time.Duration.Companion.minutes

internal fun Rig.checkReminders() {
    val list = run(CreateList("Team"))
    val id = run(CreateTask("Talk", listId = list, deadline = Deadline("2026-12-18", "17:00"),
        block = WorkBlock(date = "2026-12-16")))
    assertEquals(2, task(id).alerts.size)
    assertEquals("09:00", task(id).alerts.single { it.anchor == "block" }.time)
    val initial = store.alertWork().candidates.single { it.urgent }
    run(SetAlertDefaults(timedMin = -10, dateTime = null, blockMin = null))
    run(Settings(appearance = "dark"))
    assertEquals(-10, snapshot().settings.alertDefaults.timedMin)
    assertEquals(initial, store.alertWork().candidates.single { it.urgent })
    run(EditTask(id, deadline = Deadline("2026-12-18", "18:00")))
    restart(); restart()
    val changed = store.alertWork().candidates.single { it.urgent }
    assertEquals(initial.key, changed.key)
    assertEquals(initial.fireAt + 3600000L, changed.fireAt)
    assertTrue(store.ledger().operations.isNotEmpty())
    run(EditList(list, archived = true))
    assertTrue(store.alertWork().candidates.isEmpty())
    run(EditList(list, archived = false))
    assertEquals(2, store.alertWork().candidates.size)
    val copy = run(ApplyTemplate(run(SaveTemplate(id)), anchor = "2027-01-04"))
    assertTrue(task(copy).alerts.none { copyAlert -> task(id).alerts.any { it.id == copyAlert.id } })
    assertEquals(2, store.alertWork().candidates.count { it.ownerId == copy })
    val dateOnly = run(CreateTask("Date", deadline = Deadline("2026-12-21")))
    assertTrue(task(dateOnly).alerts.isEmpty())
    val newTimed = run(CreateTask("New", deadline = Deadline("2026-12-21", "10:00")))
    assertEquals(-10, task(newTimed).alerts.single().offsetMin)
    run(DeleteAlert(newTimed, task(newTimed).alerts.single().id))
    run(EditTask(newTimed, title = "New title"))
    assertTrue(task(newTimed).alerts.isEmpty())
}

internal fun Rig.checkAlertActions() {
    unlock(true)
    val folder = run(CreateList("Sensitive", isPrivate = true))
    val id = run(CreateTask("Do not display", listId = folder, deadline = Deadline("2026-12-16", "12:00")))
    unlock(false)
    val request = store.alertWork().candidates.single()
    assertEquals("Daylight reminder", request.title)
    assertFalse(store.respondToAlert(request, "complete", false))
    assertTrue(store.respondToAlert(request, "snooze10", false))
    val at = now + 10.minutes
    now += 2.minutes
    restart()
    assertTrue(store.respondToAlert(request, "snooze10", false))
    val snooze = store.alertWork().candidates.single()
    assertEquals(at.toEpochMilliseconds(), snooze.fireAt)
    assertTrue(store.respondToAlert(snooze, "complete", true))
    assertTrue(store.respondToAlert(snooze, "complete", true))
    assertTrue(store.alertWork().candidates.isEmpty())
    unlock(true)
    assertEquals(1, task(id).history.size)
}

internal fun Rig.checkReadyAlerts() {
    val a = run(CreateTask("First"))
    val b = run(CreateTask("Second"))
    val c = run(CreateTask("Submit"))
    run(AddDependency(a, c)); run(AddDependency(b, c)); run(SetReady(c, true))
    assertEquals(1, store.alertWork().reserved)
    assertEquals("ready-to-start", task(c).alerts.single().kind)
    run(CompleteTasks(listOf(a), true))
    assertTrue(store.alertWork().candidates.isEmpty())
    run(CompleteTasks(listOf(b), true))
    val batch = store.alertWork()
    assertEquals(0, batch.reserved)
    assertTrue(batch.candidates.single().ready)
    assertEquals(now.toEpochMilliseconds(), batch.candidates.single().fireAt)
    val pending = AlertChanges(batch.revision, emptyList(), batch.candidates, 1, 0, null, emptyMap(), true, true)
    store.prepareChanges(pending)
    assertTrue(store.acknowledgeChanges(batch.revision, mapOf(batch.candidates.single().key to "Failed")))
    assertEquals(1, store.ledger().operations.single().attempts)
    restart()
    assertTrue(store.alertWork().candidates.single().ready)
    store.prepareChanges(pending)
    assertTrue(store.acknowledgeChanges(batch.revision, emptyMap()))
    assertTrue(store.alertWork().candidates.isEmpty())
    run(CompleteTasks(listOf(b), false))
    assertEquals(1, store.alertWork().reserved)
    run(SetReady(c, false))
    assertEquals(0, store.alertWork().reserved)
    assertTrue(task(c).alerts.isEmpty())
}

internal fun Rig.checkOccurrenceAlerts() {
    now = Instant.parse("2026-12-15T01:40:00Z")
    val rule = RepeatRule("weekly", "2026-12-15", weekdays = listOf(3, 6), times = listOf("07:30"), count = 3)
    val id = run(CreateTask("Water plants", repeatRule = rule, alerts = listOf(
        Alert(anchor = "occurrence", offsetMin = -10), Alert(anchor = "occurrence"))))
    val step = run(CreateTask("Check soil", parentId = id))
    run(SaveAlert(step, Alert(anchor = "occurrence", offsetMin = -15)))
    val original = store.alertWork().candidates.sortedBy { it.fireAt }
    assertEquals(9, original.size)
    assertEquals(original.last().occurrenceId, store.occurrence(id, original.last().occurrenceId)?.id)
    assertNull(store.occurrence(step, original.last().occurrenceId))
    val tuesday = original[1]
    now += 12.minutes
    assertTrue(store.respondToAlert(tuesday, "complete", false))
    assertTrue(store.respondToAlert(tuesday, "complete", false))
    assertEquals(6, store.alertWork().candidates.size)
    val friday = original[3]
    run(EditOccurrence(id, friday.occurrenceId, "postponed", Deadline("2026-12-19", "07:30")))
    val updated = store.alertWork().candidates.associateBy { it.key }
    assertEquals(friday.fireAt + DAY, updated[friday.key]?.fireAt)
    for (next in original.takeLast(3)) assertEquals(next, updated[next.key])
    run(PauseSeries(id, true))
    assertTrue(store.alertWork().candidates.isEmpty())
}

/** 04: one default per anchor; an explicit alert on that anchor replaces it; defaults never stack. */
internal fun Rig.checkDefaultReplacement() {
    val id = run(CreateTask("Book train tickets", deadline = Deadline("2026-12-16", "15:00")))
    assertEquals(listOf("deadline"), task(id).alerts.map { it.anchor })
    run(ScheduleBlocks(listOf(id), WorkBlock(date = "2026-12-16", time = "11:00", durationMin = 20)))
    assertEquals(setOf("deadline", "block"), task(id).alerts.map { it.anchor }.toSet())
    run(SaveAlert(id, Alert(anchor = "block", offsetMin = -10)))
    val alerts = task(id).alerts
    assertEquals(2, alerts.size, "the manual block alert replaces the block default")
    assertEquals(-10, alerts.single { it.anchor == "block" }.offsetMin)
    assertTrue(alerts.single { it.anchor == "deadline" }.isDefault, "the deadline default stays")
    run(SaveAlert(id, Alert(anchor = "deadline", offsetMin = -60)))
    assertEquals(listOf(-60), task(id).alerts.filter { it.anchor == "deadline" }.map { it.offsetMin })
    assertTrue(task(id).alerts.none { it.isDefault })

    val gym = run(CreateTask("Gym", repeatRule = RepeatRule("weekly", "2026-12-15", weekdays = listOf(2), times = listOf("07:00"))))
    val start = task(gym).alerts.single()
    assertEquals("occurrence", start.anchor); assertEquals(0, start.offsetMin); assertTrue(start.isDefault)
    run(SaveAlert(gym, Alert(anchor = "occurrence", offsetMin = -10)))
    assertEquals(listOf(-10), task(gym).alerts.map { it.offsetMin })
}

/** 08:28 custom create alerts keep other anchors' defaults; 04 repeat converts standalone; 01/03 locked Private load. */
internal fun Rig.checkAnchorsAndPrivatePlan() {
    val id = run(CreateTask("Dentist", deadline = Deadline("2026-12-18", "09:00"),
        block = WorkBlock(date = "2026-12-17", time = "18:00", durationMin = 30),
        alerts = listOf(Alert(anchor = "deadline", offsetMin = -60))))
    val alerts = task(id).alerts
    assertEquals(listOf(-60), alerts.filter { it.anchor == "deadline" }.map { it.offsetMin })
    assertTrue(alerts.single { it.anchor == "block" }.isDefault, "block default survives a custom deadline alert")

    val pill = run(CreateTask("Take pill", alerts = listOf(Alert(epochMillis = 1766001600000L, zone = "Asia/Kolkata"))))
    run(SetRepeat(pill, RepeatRule("daily", "2026-12-15", times = listOf("21:00"))))
    val converted = task(pill).alerts.single()
    assertEquals("occurrence", converted.anchor); assertNull(converted.epochMillis)

    unlock(true)
    val safe = run(CreateList("Safe", isPrivate = true))
    val therapy = run(CreateTask("Therapy", listId = safe, block = WorkBlock(date = "2026-12-15", time = "16:00", durationMin = 60)))
    unlock(false)
    val plan = codec.decodeFromString<Plan>(store.plan("2026-12-15", "2026-12-15", null, null))
    val day = plan.days.single()
    val locked = day.events.single { it.locked }
    assertEquals("private", locked.taskId); assertNull(locked.occurrenceId); assertEquals("", locked.block?.id)
    assertTrue(day.minutes >= 60, "locked Private minutes count toward load")
    assertEquals(1, day.privateCount)
    assertFalse(plan.toString().contains("Therapy"))
    assertEquals(1, plan.privateCount)
    unlock(true)
    run(CompleteTasks(listOf(therapy), true))
    val recurring = run(CreateTask("Private routine", listId = safe, tags = listOf("secret-tag"),
        repeatRule = RepeatRule("daily", "2026-12-16", times = listOf("09:00"))))
    val untimed = run(CreateTask("Private unscheduled", listId = safe))
    val overnight = run(CreateTask("Private overnight", listId = safe,
        block = WorkBlock(date = "2026-12-18", time = "23:00", durationMin = 120)))
    unlock(false)
    fun upcoming(list: String? = null, tag: String? = null) =
        store.plan("2026-12-16", "2026-12-22", list, tag)
    val raw = upcoming()
    val week = codec.decodeFromString<Plan>(raw)
    assertEquals(3, week.privateCount, "A series and an overnight block count once each, plus unscheduled")
    assertTrue(week.days.sumOf { it.privateCount } > week.privateCount)
    for (secret in listOf(safe, recurring, untimed, overnight, "Private routine", "Private unscheduled",
            "Private overnight", "secret-tag")) assertFalse(raw.contains(secret), "Private identifiers and metadata stay hidden")
    assertNull(store.occurrence(recurring, recurring + "@2026-12-16T09:00"))
    for (filtered in listOf(upcoming(list = safe), upcoming(tag = "secret-tag"))) {
        val result = codec.decodeFromString<Plan>(filtered)
        assertEquals(0, result.privateCount)
        assertTrue(result.days.all { it.privateCount == 0 && it.events.none { event -> event.locked } })
    }
    unlock(true)
    assertEquals(0, codec.decodeFromString<Plan>(upcoming()).privateCount)
    assertTrue(upcoming(tag = "secret-tag").contains(recurring))
}

/** Capture JSON at an early-morning clock carries the work block (e2e: "Team sync today 2pm for 1h"). */
internal fun Rig.checkCaptureBlockJson() {
    now = Instant.parse("2026-12-15T20:35:00Z") // 02:05 on 16 Dec in Asia/Kolkata
    val json = store.parseInList("Team sync today 2pm for 1h", null)
    val capture = codec.decodeFromString<ParsedCapture>(json)
    assertEquals("Team sync", capture.title, json)
    assertEquals("14:00", capture.block?.time, json)
    val range = store.parseInList("Team sync tomorrow 2pm to 3:30pm", null)
    assertTrue("\"durationMin\":90" in range && "\"title\":\"Team sync\"" in range, range)
}

/** The store cannot depend on the scheduler. Compare its queue inputs and every
 * externally reported limit against the exhaustive delivery/replay path. */
class ReconciliationWindowTest {
    private val ordering = compareBy<Delivery> { it.fireAt }.thenBy { it.key }

    private fun limits(work: AlertWork, reserved: Int, zone: TimeZone): AlertChanges {
        val all = work.candidates.distinctBy { it.key }.sortedWith(ordering)
        val (snoozed, normal) = all.partition { it.snoozed }
        val selected = snoozed.take(4) + (normal + snoozed.drop(4)).sortedBy { it.fireAt }.take(60 - reserved)
        val keys = selected.mapTo(mutableSetOf()) { it.key }
        val overflow = all.filter { it.key !in keys }
        val coverage = overflow.firstOrNull()?.let {
            Instant.fromEpochMilliseconds(it.fireAt).toLocalDateTime(zone).date.shift(-1).toString()
        }
        return AlertChanges(work.revision, emptyList(), selected, selected.size, reserved, coverage,
            overflow.groupBy { it.ownerId }.mapValues { (_, entries) -> entries.map { it.alertId }.distinct() },
            work.banner, work.hasAlerts)
    }

    @Test fun boundedQueuePreservesTiesOffsetsSnoozesOverridesAndCoverage() {
        val env = Environment({ Instant.parse("2026-03-07T12:00:00Z") }, { TimeZone.of("America/New_York") })
        val state = State(emptyMap())
        val rule = RepeatRule("weekly", "2026-03-01", times = listOf("02:30"))
        repeat(100) { i ->
            val id = "series-$i"
            val schedule = when (i) {
                90 -> rule.copy(count = 8)
                91 -> rule.copy(times = listOf("01:30", "08:15"))
                92 -> rule.copy(pauses = listOf(PauseRange("2026-03-08", "2026-04-05")))
                93 -> rule.copy(weekdays = listOf(2, 4))
                94 -> rule.copy(startDate = "2031-01-01")
                95 -> rule.copy(zone = "Pacific/Kiritimati", interval = 2)
                else -> rule
            }
            val alert = Alert("a-$i", "occurrence", offsetMin = when (i) {
                96 -> -30_240
                97 -> 14_400
                else -> 0
            })
            state.tasks[id] = Task(id, id, repeatRule = schedule, alerts = if (i == 98)
                listOf(alert, alert.copy(id = "extra", offsetMin = -5)) else listOf(alert))
        }
        val exception = Recurrence.expand("series-99", rule, env.today(), env.today().shift(7), env.zone()).single()
        state.exceptions[exception.id] = exception.copy(status = "skipped")
        val empty = AlertLedger()
        val original = state.taskDeliveries(env, empty)
        val snoozes = original.candidates.distinctBy { it.ownerId }.take(6).associate {
            it.key to it.copy(fireAt = env.now().toEpochMilliseconds() + 60_000, snoozed = true)
        }
        for (ledger in listOf(empty, empty.copy(revision = 7, snoozes = snoozes))) {
            val full = if (ledger == empty) original else state.taskDeliveries(env, ledger)
            val bounded = state.taskDeliveries(env, ledger, forReconciliation = true)
            assertTrue(bounded.candidates.size < full.candidates.size / 2)
            assertEquals(full.copy(candidates = emptyList()), bounded.copy(candidates = emptyList()))
            fun nearest(work: AlertWork) = work.candidates.filterNot { it.snoozed }.sortedWith(ordering).take(61)
            assertEquals(nearest(full), nearest(bounded))
            for (reserved in listOf(0, 1, 17, 59, 60)) {
                assertEquals(limits(full, reserved, env.zone()), limits(bounded, reserved, env.zone()))
            }
            val fallback = setOf("series-90", "series-91", "series-92", "series-93", "series-98", "series-99")
            assertEquals(full.candidates.filter { it.ownerId in fallback }, bounded.candidates.filter { it.ownerId in fallback })
        }
    }
}

/** 04 catch-up: a fired snooze survives later edits for 24 h, so a late alarm can still replay it,
 * without hiding a newly scheduled request for the same alert. */
internal fun Rig.checkSnoozeCatchUp() {
    val ledger = SqlAlarmLedger(store)
    val id = run(CreateTask("Call the bank", deadline = Deadline("2026-12-15", "10:30")))
    val request = store.alertWork().candidates.single()
    now = Instant.fromEpochMilliseconds(request.fireAt)
    assertTrue(store.respondToAlert(request, "snooze10", false))
    val snooze = store.alertWork().candidates.single()
    assertTrue(snooze.snoozed)
    val row = AlarmRow(snooze.key, snooze.fireAt, false, 7)
    // The inexact alarm is deferred past its time and an unrelated commit lands first.
    now += 25.minutes
    run(CreateTask("Unrelated edit"))
    restart()
    assertEquals(listOf(snooze.key), SqlAlarmLedger(store).deliveries(listOf(row)).map { it.key })
    assertEquals(snooze.fireAt, ledger.deliveries(listOf(row)).single().fireAt)
    // A fired snooze no longer replaces a new request for the same alert.
    run(EditTask(id, deadline = Deadline("2026-12-16", "10:30")))
    assertEquals(request.fireAt + DAY, store.alertWork().candidates.single { it.key == request.key }.fireAt)
    assertFalse(store.alertWork().candidates.single { it.key == request.key }.snoozed)
    assertEquals(listOf(snooze.key), ledger.deliveries(listOf(row)).map { it.key })
    // Pruned once catch-up (24 h) can no longer post it.
    now = Instant.fromEpochMilliseconds(snooze.fireAt + DAY + 1)
    run(CreateTask("Another edit"))
    assertTrue(store.ledger().snoozes.isEmpty())
}

/** A posted Ready-to-start alert is consumed even when its acknowledgement loses a race with an edit. */
internal fun Rig.checkReadyPostedOnce() {
    val a = run(CreateTask("Draft"))
    val c = run(CreateTask("Send"))
    run(AddDependency(a, c)); run(SetReady(c, true))
    run(CompleteTasks(listOf(a), true))
    val batch = store.reconciliationWork()
    val ready = batch.candidates.single { it.ready }
    store.prepareChanges(AlertChanges(batch.revision, emptyList(), batch.candidates, 1, 0, null, emptyMap(), true, true))
    SqlAlarmLedger(store).posted(ready)
    run(CreateTask("Edit racing the acknowledgement"))
    assertFalse(store.acknowledgeChanges(batch.revision, emptyMap()))
    assertTrue(store.reconciliationWork().candidates.none { it.ready }, "refresh must not post it again")
    // A new unblock records a new instant and fires again; a stale post cannot consume it.
    run(CompleteTasks(listOf(a), false))
    now += 1.minutes
    run(CompleteTasks(listOf(a), true))
    val again = store.reconciliationWork().candidates.single { it.ready }
    assertEquals(now.toEpochMilliseconds(), again.fireAt)
    SqlAlarmLedger(store).posted(ready)
    assertEquals(again, store.reconciliationWork().candidates.single { it.ready })
    SqlAlarmLedger(store).posted(again)
    assertTrue(store.reconciliationWork().candidates.none { it.ready })
}
