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
