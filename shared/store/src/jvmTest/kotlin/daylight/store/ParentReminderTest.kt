package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.Instant
import kotlin.test.*

class ParentReminderTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally {
            driver.close()
        }
    }

    @Test fun timedCaptureKeepsOneParentAlertAcrossUndoAndProgress() = scenario {
        val id = run(CreateTask("Prepare the report", deadline = Deadline("2026-12-16", "16:15"),
            steps = listOf("Review figures", "Check references")))
        val parent = task(id)
        assertEquals(2, parent.total)
        val alert = parent.alerts.single()
        assertTrue(alert.isDefault)
        assertEquals("deadline", alert.anchor)
        val delivery = store.alertWork().candidates.single()
        assertEquals(id, delivery.ownerId)
        assertEquals(alert.id, delivery.alertId)
        assertEquals(Instant.parse("2026-12-16T10:45:00Z").toEpochMilliseconds(), delivery.fireAt)

        run(Undo)
        assertTrue(snapshot().tasks.isEmpty())
        assertTrue(store.alertWork().candidates.isEmpty())
        run(Redo)
        restart()
        assertEquals(parent, task(id))
        assertEquals(delivery, store.alertWork().candidates.single())

        val steps = snapshot().tasks.filter { it.parentId == id }
        assertEquals(2, steps.size)
        assertTrue(steps.all { it.alerts.isEmpty() })
        run(CompleteTasks(listOf(steps.first().id), true))
        assertEquals(1, task(id).completed)
        assertEquals(delivery, store.alertWork().candidates.single())
        run(CompleteTasks(listOf(steps.last().id), true))
        assertTrue(task(id).done)
        assertTrue(store.alertWork().candidates.isEmpty())
        run(Undo)
        assertEquals(delivery, store.alertWork().candidates.single())
    }

    @Test fun customDeadlineAndConfiguredBlockDefaultSurviveTogether() = scenario {
        run(SetAlertDefaults(timedMin = -5, blockMin = -10))
        val id = run(CreateTask("Rehearse", steps = listOf("Sound", "Lighting"),
            deadline = Deadline("2026-12-16", "16:15"),
            block = WorkBlock(date = "2026-12-16", time = "14:00", durationMin = 30),
            alerts = listOf(Alert(anchor = "deadline", offsetMin = -30))))
        val parent = task(id)
        val due = parent.alerts.single { it.anchor == "deadline" }
        assertFalse(due.isDefault)
        assertEquals(-30, due.offsetMin)
        val block = parent.alerts.single { it.anchor == "block" }
        assertTrue(block.isDefault)
        assertEquals(parent.blocks.single().id, block.blockId)
        assertEquals(-10, block.offsetMin)
        assertEquals(setOf(due.id, block.id), store.alertWork().candidates.map { it.alertId }.toSet())
    }

    @Test fun repeatingParentKeepsOccurrenceAlertsAndHonorsDisabledDefaults() = scenario {
        val rule = RepeatRule("daily", "2026-12-16", times = listOf("09:00"), count = 2)
        val id = run(CreateTask("Open shop", steps = listOf("Lights", "Register"), repeatRule = rule))
        val alert = task(id).alerts.single()
        assertEquals("occurrence", alert.anchor)
        assertTrue(alert.isDefault)
        val deliveries = store.alertWork().candidates
        assertEquals(2, deliveries.size)
        assertTrue(deliveries.all { it.ownerId == id && it.alertId == alert.id })

        run(SetAlertDefaults(recurringMin = null))
        val other = run(CreateTask("Close shop", steps = listOf("Tidy", "Lock"), repeatRule = rule))
        assertTrue(task(other).alerts.isEmpty())
        assertEquals(deliveries, store.alertWork().candidates)
    }
}
