package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlin.test.*

class PrerequisiteIdTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally {
            driver.close()
        }
    }

    @Test fun duplicateTitlesResolveOnlyTheSuppliedId() = scenario {
        val first = run(CreateTask("Inspect"))
        val second = run(CreateTask("Inspect"))
        val result = run(CreateTask("Approve", prerequisiteIds = listOf(second)))
        val edge = snapshot().dependencies.single()
        assertEquals(second, edge.from)
        assertEquals(result, edge.to)
        run(Undo)
        assertEquals(setOf(first, second), snapshot().tasks.map { it.id }.toSet())
        assertTrue(snapshot().dependencies.isEmpty())
        run(Redo)
        assertEquals(edge, snapshot().dependencies.single())
    }

    @Test fun rejectsUnresolvableOrConflictingInputsAtomically() = scenario {
        val id = run(CreateTask("Inspect"))
        unlock(true)
        val privateList = run(CreateList("Personal", isPrivate = true))
        val secret = run(CreateTask("Personal item", listId = privateList))
        val before = store.readRows()
        for (ids in listOf(listOf(id, "absent"), listOf(id, id), listOf("Inspect"), listOf(secret))) {
            run(CreateTask("Approve", prerequisiteIds = ids), false)
        }
        run(CreateTask("Approve", prerequisites = listOf("Inspect"), prerequisiteIds = listOf(id)), false)
        run(CreateTask("Child", parentId = id, prerequisiteIds = listOf(id)), false)
        assertEquals(before, store.readRows())
    }

    @Test fun oldPresetTitleFormatStillWorks() = scenario {
        val id = run(CreateTask("Inspect"))
        val legacy = codec.decodeFromString<Command>(
            """{"op":"createTask","title":"Approve","prerequisites":["Inspect"]}"""
        )
        val result = run(legacy)
        assertEquals(id to result, snapshot().dependencies.single().let { it.from to it.to })
    }
}
