package daylight.store

import daylight.core.*
import kotlinx.datetime.*
import kotlin.test.*
import kotlin.time.Duration.Companion.days

internal fun Rig.checkPlanning() {
    val root = run(CreateTask("Draft report", deadline = Deadline("2026-12-18"), steps = listOf("Fix spelling")))
    val relation = run(CreateTask("Collect notes", deadline = Deadline("2026-12-16", "10:00")))
    run(AddDependency(relation, root))
    run(ScheduleBlocks(listOf(root), WorkBlock(date = "2026-12-15", time = "09:00", durationMin = 420)))
    assertTrue(task(root).warning)
    assertEquals(listOf(relation), task(root).blockedBy)
    run(CompleteTasks(listOf(root), true), false)
    run(CompleteTasks(listOf(root), true, true))
    assertTrue(task(root).history.last().overrideBlocked)
    run(Undo)
    run(CompleteTasks(listOf(root, relation), true))
    assertTrue(task(root).done)
    assertFalse(task(root).history.last().overrideBlocked)
    run(CompleteTasks(listOf(relation), false))
    assertTrue(task(root).reopenedPrerequisite)
    val block = task(root).blocks.single()
    run(EditBlock(root, block.copy(date = "2026-12-17")))
    assertEquals(420, task(root).blocks.single().durationMin)
    assertEquals("2026-12-18", task(root).deadline?.date)
    run(DeleteBlock(root, block.id))
    assertTrue(task(root).blocks.isEmpty())
    run(SaveRange("Invalid", rollingDays = 93), false)
    val rangeId = run(SaveRange("Week", rollingDays = 7))
    run(Settings(capacity = listOf(0, 60, 120, 180, 240, 300, 0)))
    restart()
    assertEquals(120, snapshot().settings.capacity[2])
    assertEquals(7, snapshot().ranges.single().rollingDays)
    run(DeleteRange(rangeId))
    assertTrue(snapshot().ranges.isEmpty())
}

internal fun Rig.checkRepeat() {
    val rule = RepeatRule("daily", "2026-12-13")
    val id = run(CreateTask("Evening walk", deadline = Deadline("2026-12-13", "21:00"), repeatRule = rule,
        steps = listOf("Shoes", "Water")))
    assertEquals(2, task(id).missed)
    val first = task(id).nextOccurrenceId!!
    val step = snapshot().tasks.first { it.parentId == id }
    run(CompleteTasks(listOf(step.id), true))
    assertEquals(1, task(id).completed)
    run(CompleteTasks(listOf(id), true))
    assertEquals(1, task(id).missed)
    assertFalse(task(step.id).done)
    val second = task(id).nextOccurrenceId!!
    assertNotEquals(first, second)
    run(EditOccurrence(id, second, "skipped"))
    assertEquals(0, task(id).missed)
    assertEquals("2026-12-15", task(id).deadline?.date)
    val current = task(id).nextOccurrenceId!!
    run(EditOccurrence(id, current, "postponed", start = Deadline("2026-12-20")))
    assertEquals("2026-12-16", task(id).deadline?.date)
    run(Undo)
    run(PauseSeries(id, true))
    assertNull(task(id).nextOccurrenceId)
    now += 3.days
    run(PauseSeries(id, false))
    assertEquals("2026-12-18", task(id).deadline?.date)
    run(CreateTask("No absolute date", parentId = id, deadline = Deadline("2027-01-02")), false)
}

internal fun Rig.checkSuggestions() {
    val env = Environment({ now }, { TimeZone.of("Asia/Kolkata") })
    val store = DaylightStore(db, env)
    val list = run(CreateList("Health"))
    fun suggestions() = codec.decodeFromString<ParsedCapture>(store.parseInList("gy", list)).suggestions
    val block = WorkBlock(date = "2026-12-14", time = "07:00", durationMin = 60)
    now = Instant.parse("2026-12-14T01:20:00Z")
    repeat(3) { run(CreateTask("Gym", listId = list, block = block)) }
    val gym = suggestions().first()
    assertEquals("pattern", gym.source)
    assertEquals(3, gym.seen)
    assertEquals("07:00", gym.block?.time)
    assertEquals(60, gym.durationMin)
    assertEquals("2026-12-14", gym.block?.date)
    repeat(3) { run(DismissSuggestion(gym.id)) }
    assertTrue(suggestions().isEmpty())
    run(EditMemory(gym.id, pinned = true))
    now += 120.days
    assertTrue(suggestions().single().pinned)
    run(Settings(pauseLearning = true))
    run(CreateTask("Gym"))
    assertEquals(3, suggestions().single().seen)
    run(ForgetAll(true))
    assertEquals("built-in", suggestions().single().source)
}
