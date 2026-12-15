package daylight.store

import daylight.core.*
import kotlin.test.*
import kotlin.time.Duration.Companion.hours

internal fun Rig.checkAndroidLedger() {
    val ledger = SqlAlarmLedger(store)
    val list = run(CreateList("Personal"))
    val task = run(CreateTask("Medical visit", listId = list, deadline = Deadline("2026-12-15", "11:00")))
    val item = store.alertWork().candidates.single()
    val alarm = AlarmRow(item.key, item.fireAt, true, 42)
    ledger.record(alarm)
    restart()
    val reopened = SqlAlarmLedger(store)
    assertEquals(listOf(alarm), reopened.pending())
    now += 2.hours
    assertEquals(item, reopened.deliveries(listOf(alarm)).single())
    assertTrue(reopened.deliveries(listOf(alarm.copy(fireAt = alarm.fireAt + 1))).isEmpty())
    run(EditList(list, archived = true))
    assertTrue(reopened.deliveries(listOf(alarm)).isEmpty())
    run(EditList(list, archived = false))
    unlock(true)
    run(EditList(list, isPrivate = true))
    unlock(false)
    val redacted = reopened.deliveries(listOf(alarm)).single()
    assertEquals("Daylight reminder", redacted.title)
    assertTrue(redacted.urgent && redacted.isPrivate)
    val background = DaylightStore(db, permanentlyLocked = true)
    background.setUnlocked(true)
    assertFalse(background.snapshot().contains("Medical visit"))
    unlock(true)
    run(CompleteTasks(listOf(task), true))
    assertTrue(reopened.deliveries(listOf(alarm)).isEmpty())
    reopened.remove(alarm.copy(fireAt = alarm.fireAt + 1))
    assertEquals(listOf(alarm), reopened.pending())
    reopened.remove(alarm)
    assertTrue(reopened.pending().isEmpty())
    reopened.record(alarm.copy(exact = false))
    reopened.clear()
    assertTrue(reopened.pending().isEmpty())
}
