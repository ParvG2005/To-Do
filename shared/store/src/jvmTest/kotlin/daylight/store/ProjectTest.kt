package daylight.store

import daylight.core.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.test.*

/** A project five levels deep, edited and put in another order. */
class ProjectTest {
    private fun Phone.view(id: String, hideDone: Boolean = false): ProjectView = ok(store.project(id, hideDone)).read("project")
    private fun Phone.titles(id: String, hideDone: Boolean = false): List<String> {
        val names = snapshot().tasks.associate { it.id to it.title }
        return view(id, hideDone).rows.map { "-".repeat(it.depth) + names[it.id] }
    }
    private fun Phone.move(where: String, target: String?, vararg ids: String) = store.moveSteps(codec.encodeToString(StepMove(ids.toList(), where, target)))

    private class Deep(val root: String, val a: String, val b: String, val c: String, val a1: String, val a2: String, val a11: String, val a111: String)
    private fun Phone.deep(): Deep {
        val root = run(CreateTask("Thesis"))
        val a = run(CreateTask("A", parentId = root)); val b = run(CreateTask("B", parentId = root)); val c = run(CreateTask("C", parentId = root))
        val a1 = run(CreateTask("A1", parentId = a)); val a2 = run(CreateTask("A2", parentId = a))
        val a11 = run(CreateTask("A11", parentId = a1)); val a111 = run(CreateTask("A111", parentId = a11))
        return Deep(root, a, b, c, a1, a2, a11, a111)
    }

    @Test fun moves() = onPhone { with(deep()) {
        assertEquals(listOf("-A", "--A1", "---A11", "----A111", "--A2", "-B", "-C"), titles(root))
        fun check(answer: String, vararg expected: String) {
            ok(answer)
            assertEquals(expected.toList(), titles(root))
            run(Undo)
            assertEquals(listOf("-A", "--A1", "---A11", "----A111", "--A2", "-B", "-C"), titles(root))
        }
        check(move("before", a, c), "-C", "-A", "--A1", "---A11", "----A111", "--A2", "-B")
        check(move("after", a, c), "-A", "--A1", "---A11", "----A111", "--A2", "-C", "-B")
        check(move("after", b, a), "-B", "-A", "--A1", "---A11", "----A111", "--A2", "-C")
        check(move("into", b, a1), "-A", "--A2", "-B", "--A1", "---A11", "----A111", "-C")
        check(move("out", null, a11), "-A", "--A1", "--A11", "---A111", "--A2", "-B", "-C")
        check(move("before", a1, b, c), "-A", "--B", "--C", "--A1", "---A11", "----A111", "--A2")
        check(move("out", null, a1, a2), "-A", "-A1", "--A11", "---A111", "-A2", "-B", "-C")
        ok(move("out", null, c))
        assertNull(task(c).parentId)
        assertEquals(1, snapshot().tasks.filter { it.parentId == null }.sortedBy { it.order }.indexOfFirst { it.id == c }, "just after the project it was in")
        run(Undo)
        assertEquals("A task can’t be moved inside itself.", refused(move("into", a11, a)))
        assertEquals("A task can’t be moved inside itself.", refused(move("after", a11, a)))
        assertEquals("This task isn’t inside another one.", refused(move("out", null, root)))
        assertEquals("Choose where to move it.", refused(move("before", null, a)))
        assertEquals("These steps are in different tasks. Move them one at a time.", refused(move("out", null, a1, b)))
    } }

    @Test fun pathAndHiddenSteps() = onPhone { with(deep()) {
        val deep = view(a11)
        assertEquals(listOf("Thesis", "A", "A1"), deep.path.map { it.title })
        assertEquals(listOf(ProjectRow(a111, a11, 1, 0, false)), deep.rows)
        run(CompleteTasks(listOf(a111, b), true))
        assertEquals(listOf("-A", "--A2", "-C"), titles(root, hideDone = true))
        assertEquals(4, view(root, true).hidden)
        assertEquals(0, view(root).hidden)
        assertTrue(view(root).rows.single { it.id == a11 }.done)
        assertEquals(2, view(root, true).rows.single { it.id == a }.steps)
    } }

    @Test fun lockedProjectsStayClosed() = onPhone {
        unlock(true)
        val hidden = run(CreateList("Personal", isPrivate = true))
        val task = run(CreateTask("Diary", listId = hidden)); val step = run(CreateTask("Page", parentId = task))
        val open = run(CreateTask("Open"))
        unlock(false)
        assertEquals("Unlock Private first", refused(store.project(task, false)))
        assertEquals("Unlock Private first", refused(move("out", null, step)))
        assertEquals("Unlock Private first", refused(move("into", task, open)))
    }

    /** Completing work in any way tells which tasks can be opened next. */
    @Test fun whatBecameReady() = onPhone {
        val a = run(CreateTask("Interview")); val b = run(CreateTask("Transcribe")); val c = run(CreateTask("Write up"))
        run(AddDependency(a, c)); run(AddDependency(b, c))
        fun ready(answer: String) = ok(answer)["unblocked"]?.let { codec.decodeFromJsonElement<List<ReadyTask>>(it) }.orEmpty().map { it.title }
        assertEquals(emptyList(), ready(store.finish(listOf(a), false)))
        assertEquals(listOf("Write up"), ready(store.finish(listOf(b), false)))
        unlock(true)
        val hidden = run(CreateList("Personal", isPrivate = true))
        run(CompleteTasks(listOf(b), false)); run(MoveTasks(listOf(c), listId = hidden)); unlock(false)
        assertEquals(emptyList(), ready(store.finish(listOf(b), false)), "a locked one is not named")
    }
}
