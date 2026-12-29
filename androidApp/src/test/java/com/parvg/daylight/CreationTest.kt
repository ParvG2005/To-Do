package com.parvg.daylight

import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import daylight.core.*
import org.junit.Assert.*
import org.junit.Test

/** One sheet with every field, and one draft. */
class CreationTest : CoreScreenTest() {
    private fun click(part: String) { find(hasText(part, substring = true) and hasText("×", substring = true) and hasClickAction()).performClick(); ui.waitForIdle() }
    private fun capture() { model.sheet("capture"); show("today") }
    private fun title(text: String) = ui.onNodeWithTag("capture-title").assert(hasText(text))

    // ---- One sheet

    @Test fun everyMainFieldIsLabelledBeforeAnythingIsTapped() {
        shell()
        for (tab in listOf("today", "inbox", "lists", "plan", "track")) {
            ui.onNodeWithTag("tab-$tab").performClick()
            ui.waitForIdle()
            tap("Capture…")
            ui.onNodeWithTag("capture-title").assertIsFocused()
            // In the order they are used most, so the first four stay above the keyboard.
            val tops = listOf("List" to "Inbox", "Deadline" to "None", WORK_ON_IT to "None", "Priority" to "None",
                "Remind me" to "None", "Repeat" to "None").map { (name, unset) ->
                find(hasText(name) and hasText(unset) and hasClickAction()).assertIsDisplayed().getUnclippedBoundsInRoot().top
            }
            assertEquals(tab, tops.sorted(), tops)
            for (name in listOf("Description", "Duration and more blocks", "Subtasks", "Tags", "Links", "Waits on / Blocks", "Tracker"))
                find(hasText(name) and hasClickAction()).performScrollTo().assertIsDisplayed()
            find(hasText("Add") and hasClickAction()).assertIsDisplayed()
            tap("Cancel")
            assertNull(tab, model.modal)
        }
    }

    @Test fun theCapturePillHasNoSecondAddButton() {
        shell()
        for (name in listOf("New task with all fields", "Add task")) ui.onAllNodesWithContentDescription(name).assertCountEquals(0)
    }

    /** It is 10:05. "9am" alone is read as tomorrow, but on an opened day it means that day, like "5pm" does. */
    @Test fun aTimeOnAnOpenedDayBelongsToThatDayEvenWhenItHasPassedToday() {
        fun due(text: String) = NewTask(title = text, day = "2026-12-18").read(codec.decodeFromString<ParsedCapture>(store.parse(text)), day).due
        for (text in listOf("Lab report 9am", "Lab report 5pm")) assertEquals(text, "2026-12-18", due(text)?.date)
        for ((text, date) in listOf("Lab report today 5pm" to day, "Lab report tomorrow 9am" to "2026-12-16", "Lab report wed 9am" to "2026-12-16",
            "Lab report 16 dec 9am" to "2026-12-16", "Lab report in 2 hours" to day)) assertEquals(text, date, due(text)?.date)
    }

    // ---- Fewer fields and all fields

    @Test fun theLastLayoutIsRememberedAfterARestart() {
        capture()
        seen("Fewer fields")
        tap("Fewer fields")
        seen("All fields")
        gone("Description")
        tap("Cancel")
        ui.runOnIdle { model.sheet("capture") }
        seen("All fields")
        gone("Description")
        restart()
        ui.runOnIdle { model.sheet("dictate") }
        seen("All fields")
        gone("Description")
        tap("All fields")
        seen("Description")
        restart()
        ui.runOnIdle { model.sheet("capture") }
        seen("Fewer fields")
        seen("Description")
    }

    @Test fun switchingLayoutsBothWaysKeepsEveryValue() {
        val college = save(CreateList("College"))
        capture()
        type("Essay friday 5pm #writing")
        tap("List"); tap("College")
        tap("Priority"); tap("High")
        tap(WORK_ON_IT); tap("Tomorrow")
        tap("Remind me"); tap("10 min before")
        tap("Description"); fill("Description", "Two pages")
        tap("Links"); fill("Links, one per line", "https://a.example")
        tap("Subtasks"); tap("Add subtask"); fill("Subtask", "Outline")
        repeat(2) {
            tap("Fewer fields")
            title("Essay friday 5pm #writing")
            for (shown in listOf("College", "High", "Fri 18 Dec 5 PM", "Two pages", "1 link", "1 subtask")) seen(shown)
            tap("All fields")
            title("Essay friday 5pm #writing")
        }
        tap("Fewer fields")
        tap("Add")
        val essay = task("Essay")
        assertEquals(listOf(college, "high", "Two pages"), listOf(essay.listId, essay.priority, essay.notes))
        assertEquals(listOf("writing") to listOf("https://a.example"), essay.tags to essay.links)
        assertEquals("2026-12-18" to "17:00", essay.deadline?.let { it.date to it.time })
        assertEquals("2026-12-16", essay.blocks.single().date)
        assertEquals(-10, essay.alerts.single { !it.isDefault }.offsetMin)
        assertEquals(essay.id, task("Outline").parentId)
    }

    @Test fun aTypedReminderStaysRemovedInTheShortLayout() {
        capture()
        type("Call mum tomorrow 5pm remind me 10 min before")
        // The title is read a moment after it is typed.
        ui.waitUntil(8000L) { model.creation("capture").reading.alerts?.size == 1 }
        tap("Fewer fields")
        click("10 min before")
        assertEquals(emptyList<Alert>(), model.creation("capture").reading.alerts)
    }

    /** Looking at one hidden field is not a choice of layout. */
    @Test fun aSetFieldOpensFromTheShortLayout() {
        capture()
        type("Essay")
        tap("Subtasks"); tap("Add subtask"); fill("Subtask", "Outline")
        tap("Fewer fields")
        tap("1 subtask")
        find(hasSetTextAction() and hasText("Outline"))
        tap("Add")
        ui.runOnIdle { model.sheet("capture") }
        seen("All fields")
    }

    @Test fun typedTextFillsTheRows() {
        capture()
        type("Essay friday 5pm #college")
        find(hasText("Deadline") and hasText("Fri 18 Dec 5 PM"))
        find(hasText("Tags") and hasText("#college"))
        ui.onNodeWithTag("capture-title").performTextReplacement("Gym every monday")
        settle()
        find(hasText("Repeat") and hasText("Every week · Mon"))
        find(hasText("Deadline") and hasText("None"))
        press("Remove repeat")
        find(hasText("Repeat") and hasText("None"))
        ui.onNodeWithTag("capture-title").performTextReplacement("Lab record every friday 5pm")
        settle()
        find(hasText("Repeat") and hasText("Every week · Fri · 5 PM"))
    }

    @Test fun theSheetKeepsItsHeightWhileTyping() {
        capture()
        fun top() = ui.onNodeWithTag("sheet-content").getUnclippedBoundsInRoot().let { it.top to it.bottom }
        val before = top()
        type("Essay friday 5pm")
        assertEquals(before, top())
        tap("Tags")
        assertEquals(before, top())
    }

    // ---- One draft

    @Test fun typedAndChosenFieldsAreSavedTogether() {
        val college = save(CreateList("College"))
        capture()
        type("Essay friday 5pm #writing")
        tap("List"); tap("College")
        tap("Priority"); tap("High")
        tap(WORK_ON_IT); tap("Tomorrow")
        tap("Description"); fill("Description", "Two pages")
        tap("Links"); fill("Links, one per line", "https://a.example")
        tap("Subtasks"); tap("Add subtask"); fill("Subtask", "Outline")
        tap("Add")
        val essay = task("Essay")
        assertEquals(listOf(college, "high", "Two pages"), listOf(essay.listId, essay.priority, essay.notes))
        assertEquals(listOf("writing") to listOf("https://a.example"), essay.tags to essay.links)
        assertEquals("2026-12-18" to "17:00", essay.deadline?.let { it.date to it.time })
        assertEquals("2026-12-16", essay.blocks.single().date)
        assertEquals(essay.id, task("Outline").parentId)
    }

    @Test fun aDraftReturnsAfterTheAppIsClosed() {
        capture()
        type("Essay on rivers")
        tap("Description"); fill("Description", "Two pages")
        settle()
        assertTrue(store.draft()!!.contains("Essay on rivers"))
        restart()
        ui.runOnIdle { model.sheet("capture") }
        settle()
        title("Essay on rivers")
        find(hasSetTextAction() and hasText("Two pages"))
        tap("Add")
        assertEquals("Two pages", task("Essay on rivers").notes)
        assertNull(store.draft())
    }

    @Test fun closingOffersToKeepOrDiscardTheDraft() {
        capture()
        type("Essay")
        tap("Cancel")
        seen("Discard draft?")
        tap("Keep for later")
        assertNull(model.modal)
        assertNotNull(store.draft())
        ui.runOnIdle { model.sheet("capture") }
        title("Essay")
        tap("Cancel"); tap("Keep editing")
        title("Essay")
        tap("Cancel"); tap("Discard")
        assertNull(model.modal)
        assertNull(store.draft())
        assertTrue(model.state.tasks.isEmpty())
    }

    @Test fun aPrivateDraftStaysInMemoryAndClearsOnLock() {
        unlock()
        val secret = save(CreateList("Secret", isPrivate = true))
        capture()
        type("Therapy notes")
        settle()
        assertNotNull(store.draft())
        tap("List"); tap("Secret")
        settle()
        assertNull("the public version goes too", store.draft())
        tap("Cancel"); tap("Keep for later")
        assertNull(store.draft())
        ui.runOnIdle { model.sheet("capture") }
        title("Therapy notes")
        tap("Cancel"); tap("Keep for later")
        ui.runOnIdle { model.lock(); model.sheet("capture") }
        ui.waitForIdle()
        gone("Therapy notes")
        assertNull(store.draft())
        ui.runOnIdle { model.dismiss() }
        unlock()
        model.sheet("capture")
        ui.waitForIdle()
        gone("Therapy notes")
        // An open sheet about something Private closes with the lock.
        type("Diary"); tap("List"); tap("Secret")
        ui.runOnIdle { model.lock() }
        ui.waitForIdle()
        assertNull(model.modal)
        assertNull(store.draft())
        unlock()
        assertTrue(model.state.tasks.none { it.listId == secret })
    }

    @Test fun aStepAndASharedLinkNeverReplaceTheDraft() {
        capture()
        type("Essay")
        tap("Cancel"); tap("Keep for later")
        val trip = save(CreateTask("Trip"))
        ui.runOnIdle { model.sheet("addStep/$trip") }
        ui.waitForIdle()
        gone("Essay")
        type("Pack")
        tap("Add")
        assertEquals(trip, task("Pack").parentId)
        assertTrue(store.draft()!!.contains("Essay"))
    }

    // ---- Every field, one save, one undo

    @Test fun theStudentExampleIsOneSaveAndOneUndo() {
        capture()
        type("Operating systems assignment friday 5pm")
        tap(WORK_ON_IT); tap("Today"); tap("1h 30m")
        tap("Remind me"); tap("Date and time")
        seen("16 Dec 9 AM  ×")
        seen("16 Dec 9 AM + usual")
        seen("The work time and the deadline keep their usual reminder.")
        tap("Add")
        val made = task("Operating systems assignment")
        assertEquals("2026-12-18" to "17:00", made.deadline?.let { it.date to it.time })
        assertEquals(day to 90, made.blocks.single().let { it.date to it.durationMin })
        // Tomorrow morning at nine, whatever happens to the other two.
        assertEquals(java.time.ZonedDateTime.parse("2026-12-16T09:00:00Z").toInstant().toEpochMilli(),
            made.alerts.single { it.anchor == "none" }.epochMillis)
        model.undo(model.message!!.change!!)
        assertTrue(model.state.tasks.none { it.deletedAt == null })
    }

    @Test fun everyFieldCanBeSetBeforeSaving() {
        val notes = save(CreateTask("Collect notes"))
        val portal = save(CreateTask("Submit on the portal"))
        val water = tracker()
        capture()
        type("Assignment")
        tap("Deadline"); tap("Tomorrow")
        tap(WORK_ON_IT); tap("Today")
        tap("Remind me"); tap("10 min before"); tap("1 day before · 9 AM")
        tap("Duration and more blocks"); tap("Add time block")
        tap("Tags"); fill("Tags, separated by commas", "os, theory")
        tap("Links"); fill("Links, one per line", "https://a.example")
        tap("Waits on / Blocks"); tap("Add a task to wait on"); tap("Collect notes")
        tap("Add a task this blocks"); tap("Submit on the portal")
        tap("Tracker"); tap("Water"); fill("glasses", "2")
        tap("Add")
        assertNull(model.error)
        val made = task("Assignment")
        assertEquals(2, made.blocks.size)
        assertEquals(setOf("block", "deadline"), made.alerts.filter { !it.isDefault }.map { it.anchor }.toSet())
        assertEquals(-10, made.alerts.single { it.anchor == "block" && !it.isDefault }.offsetMin)
        assertEquals(1, made.alerts.single { it.anchor == "deadline" }.daysBefore)
        assertEquals(listOf("os", "theory"), made.tags)
        assertEquals(setOf(notes to made.id, made.id to portal), model.state.dependencies.map { it.from to it.to }.toSet())
        assertEquals(water, model.state.tracking!!.links.single { it.taskId == made.id }.trackerId)
    }

    @Test fun repeatIsSetBeforeSaving() {
        capture()
        type("Gym")
        tap("Repeat"); tap("Weekly")
        ui.onAllNodes(hasText("Save") and hasAnyAncestor(isDialog())).onLast().performClick()
        ui.waitForIdle()
        seen("Every week")
        tap("Add")
        assertEquals("weekly", task("Gym").repeatRule?.frequency)
    }

    @Test fun subtasksNestAndComeBackOut() {
        capture()
        type("Assignment")
        tap("Subtasks"); tap("Add subtask")
        for (name in listOf("Numericals", "Scheduling", "Round robin", "Write up")) {
            ui.onAllNodes(hasSetTextAction() and hasContentDescription("Subtask")).onLast().performTextInput(name)
            if (name != "Write up") ui.onAllNodes(hasSetTextAction() and hasContentDescription("Subtask")).onLast().performImeAction()
            ui.waitForIdle()
        }
        press("Options for Scheduling"); tap("Make it a step of “Numericals”")
        for (above in listOf("Numericals", "Scheduling")) { press("Options for Round robin"); tap("Make it a step of “$above”") }
        for (above in listOf("Numericals", "Scheduling", "Round robin")) { press("Options for Write up"); tap("Make it a step of “$above”") }
        press("Options for Write up"); tap("Move out one level")
        tap("Add")
        val made = task("Assignment")
        assertEquals(made.id, task("Numericals").parentId)
        assertEquals(task("Numericals").id, task("Scheduling").parentId)
        assertEquals(task("Scheduling").id, task("Round robin").parentId)
        assertEquals(task("Scheduling").id, task("Write up").parentId)
    }

    @Test fun tenTasksInARowKeepTheListAndDate() {
        val college = save(CreateList("College"))
        capture()
        tap("List"); tap("College")
        tap(WORK_ON_IT); tap("Tomorrow")
        for (n in 1..10) {
            type("Task $n")
            if (n == 1) { tap("Priority"); tap("High") }
            tap("Add another")
            ui.onNodeWithTag("capture-title").assertIsFocused().assert(hasText(""))
        }
        assertEquals("capture", model.modal)
        val made = (1..10).map { task("Task $it") }
        assertTrue(made.all { it.listId == college && it.blocks.single().date == "2026-12-16" })
        assertEquals("high" to "none", made[0].priority to made[1].priority)
        // The last one can be undone from here, and each one on its own.
        seen("“Task 10” added")
        tap("Undo")
        assertEquals(9, model.state.tasks.count { it.deletedAt == null })
        assertTrue(model.send(Undo))
        assertEquals(8, model.state.tasks.count { it.deletedAt == null })
        // The list and date that were carried over are nothing to lose.
        settle()
        assertNull(store.draft())
        tap("Cancel")
        assertNull(model.modal)
    }

    // ---- Context

    @Test fun theOpenListAndTheDayInPlanAreFilledInAndCanBeRemoved() {
        val college = save(CreateList("College"))
        model.route = "list/$college"
        model.sheet("capture")
        show("list/$college")
        type("Essay")
        tap("Add")
        assertEquals(college, task("Essay").listId)
        model.route = "plan"
        model.openDay = { model.schedule(java.time.LocalDate.parse("2026-12-17")) }
        model.sheet("capture")
        ui.waitForIdle()
        seen("Thu 17 Dec")
        type("Lab")
        press("Remove work on it")
        tap("Add")
        assertTrue(task("Lab").blocks.isEmpty() && task("Lab").deadline == null)
    }

    // ---- Typed dates

    @Test fun aTypedDayIsADeadlineUntilOneTapMakesItWork() {
        model.sheet("capture"); show("today")
        type("essay friday")
        seen("Fri 18 Dec · End of day")
        tap("Work on Fri instead")
        seen("Fri 18 Dec · All day")
        tap("Deadline Fri instead")
        tap("Work on Fri instead")
        tap("Add")
        val essay = task("essay")
        assertNull(essay.deadline)
        assertEquals("2026-12-18" to null, essay.blocks.single().let { it.date to it.time })
    }

    @Test fun aTypedRangeIsWorkTime() {
        model.sheet("capture"); show("today")
        type("Standup tomorrow 9am to 10am")
        seen("Tomorrow 9 AM · 1h")
        tap("Add")
        val made = task("Standup")
        assertNull(made.deadline)
        assertEquals(Triple("2026-12-16", "09:00", 60), made.blocks.single().let { Triple(it.date, it.time, it.durationMin) })
    }

    @Test fun groupsSayWhetherTheyAreOpen() {
        capture()
        val group = ui.onNode(hasText("Description") and hasClickAction() and !hasSetTextAction())
        group.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        tap("Description")
        group.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
    }

    @Test fun whatIsUnderASubtaskWithoutANameMovesUp() {
        val task = NewTask(steps = listOf(NewStep("a", "Pack"), NewStep("b"), NewStep("c", "Tickets", 1), NewStep("d", "Seats", 2)))
        assertEquals(listOf("Pack", "Tickets"), task.tree().map { it.title })
        assertEquals(listOf("Seats"), task.tree()[1].steps.map { it.title })
    }
}
