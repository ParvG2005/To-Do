package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.encodeToString
import kotlin.test.*

class ListOrderTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally {
            driver.close()
        }
    }

    @Test fun onlyPublicListAlreadyFirstDoesNotTouchPrivateOrHistory() = scenario {
        unlock(true)
        run(CreateList("Private", isPrivate = true))
        val public = run(CreateList("Public"))
        unlock(false)
        val before = store.readRows()
        val history = db.recordsQueries.allOperations().executeAsList()
        run(EditList(public, index = 0))
        run(EditList(public, name = "Invalid", index = 1), false)
        assertEquals(before, store.readRows())
        assertEquals(history, db.recordsQueries.allOperations().executeAsList())
    }

    @Test fun publicMoveKeepsPrivateArchivedAndDeletedSlotsAcrossUndoAndRedo() = scenario {
        val first = run(CreateList("First"))
        unlock(true)
        run(CreateList("Private", isPrivate = true))
        val archived = run(CreateList("Archived"))
        run(EditList(archived, archived = true))
        val second = run(CreateList("Second"))
        val deleted = run(CreateList("Deleted"))
        run(DeleteList(deleted))
        val third = run(CreateList("Third"))
        val before = store.readRows()
        run(EditList(third, index = 0, name = "Moved"))
        val after = store.readRows()
        assertEquals(setOf("list:$first", "list:$second", "list:$third"),
            before.keys.filter { before[it] != after[it] }.toSet())
        assertEquals(listOf("Moved", "Private", "Archived", "First", "Deleted", "Second"),
            snapshot().lists.map { it.name })
        restart()
        run(Undo)
        assertEquals(before, store.readRows())
        run(Redo)
        assertEquals(after, store.readRows())
        run(EditList(first, index = 0))
        assertEquals(listOf(first, third, second),
            snapshot().lists.filter { !it.archived && !it.isPrivate && it.deletedAt == null }.map { it.id })
    }

    @Test fun privateMoveRequiresUnlockAndLeavesPublicListInPlace() = scenario {
        unlock(true)
        val first = run(CreateList("First", isPrivate = true))
        val public = run(CreateList("Public"))
        val last = run(CreateList("Last", isPrivate = true))
        unlock(false)
        run(EditList(first, index = 1), false)
        unlock(true)
        run(EditList(first, index = 1))
        assertEquals(listOf(last, public, first), snapshot().lists.map { it.id })
        unlock(false)
        run(Undo, false)
        unlock(true)
        run(Undo)
        assertEquals(listOf(first, public, last), snapshot().lists.map { it.id })
    }

    @Test fun reorderUsesResultingArchiveAndPrivacyState() = scenario {
        val first = run(CreateList("First"))
        val second = run(CreateList("Second"))
        run(EditList(second, archived = true, index = 0), false)
        assertFalse(snapshot().lists.last().archived)
        run(EditList(second, archived = true))
        run(EditList(second, archived = false, index = 0))
        assertEquals(listOf(second, first), snapshot().lists.map { it.id })
        unlock(true)
        val other = run(CreateList("Private", isPrivate = true))
        run(EditList(second, isPrivate = true, index = 1))
        assertEquals(listOf(other, first, second), snapshot().lists.map { it.id })
        assertTrue(snapshot().lists.last().isPrivate)
    }

    @Test fun tiedLegacyRanksReorderWithoutTakingProtectedSlots() = scenario {
        val rows = listOf(
            TaskList("a", "A", "moss", "list.bullet", order = 5),
            TaskList("b", "B", "moss", "list.bullet", order = 5),
            TaskList("p", "Private", "moss", "list.bullet", isPrivate = true, order = 6)
        )
        rows.forEach { db.recordsQueries.putRecord("list:${it.id}", codec.encodeToString(it)) }
        run(EditList("b", index = 0))
        restart()
        assertEquals(listOf("b" to 5, "p" to 6, "a" to 7), snapshot().lists.map { it.id to it.order })
    }
}
