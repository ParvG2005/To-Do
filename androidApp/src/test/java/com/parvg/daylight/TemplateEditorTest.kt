package com.parvg.daylight

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import daylight.core.*
import daylight.store.*
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.RuntimeEnvironment

/** The step editor of a template. Today is Tuesday 15 Dec 2026, which it calls day 1. */
class TemplateEditorTest : CoreScreenTest() {
    private fun String.reply() = codec.parseToJsonElement(this).jsonObject.also { assertTrue(it.toString(), it.getValue("ok").jsonPrimitive.boolean) }
    private fun String.id() = reply().getValue("id").jsonPrimitive.content
    private fun read(id: String): Template = codec.decodeFromJsonElement(Template.serializer(), store.readTemplate(id).reply().getValue("template"))
    private fun shelf(): TemplateShelf = codec.decodeFromString(store.templateLibrary("", null))
    private fun entry(id: String) = shelf().templates.single { it.id == id }
    private fun keep(template: Template) = store.saveTemplate(codec.encodeToString(template)).id().also { model.refresh() }

    /** Trip: Pack (Clothes, Charger), Tickets, Hotel. Tickets is on day 4 and due on day 6. */
    private fun trip(): String = keep(Template("", "Trip", listOf(
        Task("root", "Trip"), Task("pack", "Pack", parentId = "root"), Task("clothes", "Clothes", parentId = "pack"),
        Task("charger", "Charger", parentId = "pack"),
        Task("tickets", "Tickets", notes = "Window seats if there are any", parentId = "root", priority = "high", deadline = Deadline("2027-03-06"),
            blocks = listOf(WorkBlock("b", "2027-03-04", "18:00", durationMin = 30)), alerts = listOf(Alert("a", "block", "b", offsetMin = -10))),
        Task("hotel", "Hotel", parentId = "root")), listOf(Dependency("tickets", "hotel")), "2027-03-01"))

    private val rows = hasTestTag("template-steps")
    private fun reach(what: SemanticsMatcher): SemanticsNodeInteraction {
        find(rows)
        ui.onNode(rows).performScrollToNode(what)
        return ui.onAllNodes(what).onFirst()
    }
    private fun row(title: String) = hasText(title) and SemanticsMatcher("is a closed step") {
        it.config.getOrNull(SemanticsProperties.StateDescription)?.startsWith("Collapsed, level") == true
    }
    /** Opens a step. */
    private fun step(title: String) { reach(row(title)).performClick(); ui.waitForIdle() }
    /** Scrolls the page until [text] is in the middle: a chip in a strip only scrolls its strip by itself. */
    private fun reveal(text: String) {
        val page = ui.onNode(rows).fetchSemanticsNode().boundsInRoot
        val by = find(hasText(text) and hasClickAction()).fetchSemanticsNode().let { it.positionInRoot.y + it.size.height / 2f } - page.center.y
        ui.onNode(rows).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, by) }
        ui.waitForIdle()
    }
    private fun edit(id: String) { show("editTemplate/$id"); find(rows) }
    private fun save() { tap("Save"); assertEquals("back", model.destinations.tryReceive().getOrNull()); assertNull(model.error) }
    private fun outline(id: String): List<String> {
        val steps = read(id).tasks
        val byId = steps.associateBy { it.id }
        return steps.map { step -> "-".repeat(generateSequence(step) { byId[it.parentId] }.count() - 1) + step.title }
    }

    // ---- What must not change

    @Test fun allFortyComeBackFromTheEditorAsTheyWere() {
        for ((_, template) in TemplateLibrary.all) {
            val draft = TemplateDraft(model, template, false)
            assertEquals(template.id, template, draft.template())
            // Looking at a step is not a change, whatever it holds.
            for (row in draft.steps) draft.open(row.key)
            assertFalse(template.id, draft.changed)
            assertEquals(template.id, template, draft.template())
        }
    }
    @Test fun savingWithoutAChangeKeepsTheOriginal() {
        edit("placement-preparation")
        step("Resume and portfolio")
        save()
        assertFalse(entry("placement-preparation").customised)
        assertNull(model.message)
    }
    @Test fun tasksAddedBeforeStayAsTheyAre() {
        val id = trip()
        val key = store.previewTemplate(codec.encodeToString(TemplateUse(id))).reply().getValue("key").jsonPrimitive.content
        store.addFromTemplate(codec.encodeToString(TemplateUse(id, key = key))).id()
        model.refresh()
        val before = model.state.tasks
        edit(id)
        step("Pack")
        fill("Step name", "!")
        save()
        assertEquals(before, model.state.tasks)
    }

    // ---- Names and steps

    @Test fun aChangedBuiltInIsKeptAsYoursAndUndoBringsItBack() {
        edit("laundry-routine")
        ui.onNode(hasSetTextAction() and hasText("Laundry")).performTextReplacement("Sunday laundry")
        save()
        assertEquals("Sunday laundry", entry("laundry-routine").name)
        assertTrue(entry("laundry-routine").customised)
        ui.runOnIdle { model.undo(model.message!!.change!!) }
        assertFalse(entry("laundry-routine").customised)
        assertEquals(TemplateLibrary.find("laundry-routine")!!.template, read("laundry-routine"))
    }
    @Test fun stepsAreAddedAndNamed() {
        val id = trip()
        edit(id)
        step("Pack")
        tap("Add step inside")
        fill("Step name", "Shoes")
        reach(hasText("Add step") and hasClickAction()).performClick()
        fill("Step name", "Photos")
        save()
        assertEquals(listOf("Trip", "-Pack", "--Clothes", "--Charger", "--Shoes", "-Tickets", "-Hotel", "-Photos"), outline(id))
    }
    @Test fun aNewStepLeftWithoutANameIsDroppedAndAClearedOneKeepsItsName() {
        val id = trip()
        edit(id)
        step("Hotel")
        ui.onNode(hasSetTextAction() and hasContentDescription("Step name")).performTextClearance()
        reach(hasText("Add step") and hasClickAction()).performClick()
        save()
        assertEquals(listOf("Trip", "-Pack", "--Clothes", "--Charger", "-Tickets", "-Hotel"), outline(id))
        assertNull(model.message)
    }
    @Test fun whatIsUnderAStepWithoutANameMovesUp() {
        val draft = TemplateDraft(model, read(trip()), false)
        draft.add(draft.steps.lastIndex, false)
        draft.add(draft.steps.lastIndex, true)
        draft.rename(draft.open!!, "Photos")
        assertEquals("root", draft.template().tasks.single { it.title == "Photos" }.parentId)
    }
    @Test fun aReminderFollowsAWorkTimeThatWasClearedAndSetAgain() {
        val id = trip()
        val draft = TemplateDraft(model, read(id), false)
        draft.open("tickets")
        val form = draft.form!!
        val work = form.reading.work!!
        form.task = form.task.withWork(null)
        form.task = form.task.withWork(WorkBlock(date = work.date, time = "19:00"))
        store.saveTemplate(codec.encodeToString(draft.template())).reply()
        val step = read(id).tasks.single { it.title == "Tickets" }
        assertEquals("19:00", step.blocks.single().time)
        assertEquals(listOf(step.blocks.single().id to -10), step.alerts.map { it.blockId to it.offsetMin })
    }
    @Test fun stepsMoveWithEverythingUnderThem() {
        val id = trip()
        edit(id)
        step("Pack")
        ui.onNode(hasContentDescription("Move up")).assertIsNotEnabled()
        press("Move down")
        press("Move down")
        ui.onNode(hasContentDescription("Move down")).assertIsNotEnabled()
        press("Move inside Hotel")
        save()
        assertEquals(listOf("Trip", "-Tickets", "-Hotel", "--Pack", "---Clothes", "---Charger"), outline(id))
        again()
        step("Pack")
        press("Move out one level")
        ui.onNode(hasContentDescription("Move out one level")).assertIsNotEnabled()
        press("Move up")
        save()
        assertEquals(listOf("Trip", "-Tickets", "-Pack", "--Clothes", "--Charger", "-Hotel"), outline(id))
    }
    /** The same page after the app was closed and opened again. */
    private fun again() { restart(); find(rows) }

    @Test fun aStepThatMovesOutLeavesTheOthersWhereTheyWere() {
        val id = trip()
        edit(id)
        step("Clothes")
        press("Move out one level")
        save()
        assertEquals(listOf("Trip", "-Pack", "--Charger", "-Clothes", "-Tickets", "-Hotel"), outline(id))
    }
    @Test fun theInnerStepIsOpenedWhenAStepWaitsOnOneInsideIt() {
        val id = keep(Template("", "Trip", listOf(Task("root", "Trip"), Task("a", "Pack", parentId = "root"), Task("b", "Lists", parentId = "root")),
            listOf(Dependency("b", "a")), day))
        edit(id)
        step("Lists")
        press("Move inside Pack")
        press("Close step")
        tap("Save")
        seen("“Pack” waits for “Lists”.")
        tap("OK")
        press("Move out one level")
        save()
        assertEquals(listOf("Trip", "-Pack", "-Lists"), outline(id))
    }
    @Test fun thePageFollowsAStepThatMovesOutOfSight() {
        val id = keep(Template("", "Thesis", listOf(Task("root", "Thesis"), Task("a", "Chapter", parentId = "root")) + (1..40).map {
            Task("s$it", "Section $it", parentId = "a") }, emptyList(), day))
        edit(id)
        step("Section 1")
        press("Move out one level")
        find(hasContentDescription("Step name") and hasSetTextAction()).assertIsDisplayed()
    }
    @Test fun aStepIsDroppedOnAnotherOrInsideIt() {
        fun list(vararg rows: String) = rows.map { NewStep(it.trimStart('-'), it.trimStart('-'), it.takeWhile { c -> c == '-' }.length) }
        fun List<NewStep>.words() = map { "-".repeat(it.depth) + it.title }
        val steps = list("R", "-A", "--A1", "-B", "--B1", "-C")
        assertEquals(listOf("R", "-B", "--B1", "-A", "--A1", "-C"), steps.dropped(1, 3, false).words())
        assertEquals(listOf("R", "-C", "-A", "--A1", "-B", "--B1"), steps.dropped(5, 1, false).words())
        assertEquals(listOf("R", "-B", "--B1", "--A", "---A1", "-C"), steps.dropped(1, 3, true).words())
        assertEquals(listOf("R", "-B", "--B1", "--A", "---A1", "-C"), steps.dropped(1, 4, false).words())
        // Nothing goes inside itself, and everything stays under the main task.
        assertEquals(steps, steps.dropped(1, 2, true))
        assertEquals(steps, steps.dropped(0, 3, false))
        assertEquals(listOf("R", "-C", "-A", "--A1", "-B", "--B1"), steps.dropped(5, 0, false).words())
    }
    @Test fun removingAStepWithStepsAsksFirst() {
        val id = trip()
        edit(id)
        step("Pack")
        press("Remove step")
        seen("Its 2 steps go too.")
        tap("Cancel")
        press("Remove step")
        tap("Remove")
        step("Tickets")
        press("Remove step")
        save()
        assertEquals(listOf("Trip", "-Hotel"), outline(id))
        assertEquals(emptyList<Dependency>(), read(id).dependencies)
    }
    @Test fun theMainTaskCannotBeMovedOrRemoved() {
        edit(trip())
        step("Trip")
        seen("Main task")
        for (label in listOf("Move up", "Move out one level", "Remove step")) ui.onAllNodesWithContentDescription(label).assertCountEquals(0)
        seen("Deadline")
    }

    // ---- The fields of a step

    @Test fun datesCountFromTheFirstDay() {
        val id = trip()
        edit(id)
        seen("Day 1 is today while you edit")
        reach(hasText("Day 4, 6 PM · 30m · due day 6", substring = true))
        step("Tickets")
        seen("Day 6 · End of day")
        seen("Day 4, 6 PM · 30m")
        tap("Deadline")
        find(hasText("Date") and hasText("Sun 20 Dec"))
        tap("Tomorrow")
        seen("Day 2 · End of day")
        save()
        val step = read(id).tasks.single { it.id == "tickets" }
        assertEquals("2027-03-02", step.deadline!!.date)
        assertEquals("2027-03-04", step.blocks.single().date)
        assertEquals("a", step.alerts.single().id)
        assertEquals(step.blocks.single().id, step.alerts.single().blockId)
    }
    @Test fun aTemplateCountedFromItsDeadlineStaysSo() {
        val id = "assignment-submission"
        assertTrue(entry(id).byDeadline)
        val before = read(id)
        val name = before.tasks.first().title
        edit(id)
        step(name)
        tap("Deadline")
        tap("Tomorrow")
        save()
        assertTrue(entry(id).byDeadline)
        assertEquals(read(id).anchor, read(id).tasks.first().deadline!!.date)
        assertEquals(before.tasks.drop(1), read(id).tasks.drop(1))
    }
    @Test fun everyFieldHasTheRowsOfNewTask() {
        val id = trip()
        edit(id)
        step("Hotel")
        // What a step of a template cannot have is not offered.
        gone("Inbox"); gone("Subtasks"); gone("Tracker")
        tap("Priority"); tap("Medium")
        tap("Deadline")
        tap("Deadline")
        tap("Work on it"); reveal("45m"); tap("45m")
        tap("Work on it")
        tap("Remind me")
        gone("Usual")
        ui.onAllNodes(hasText("30 min before") and hasClickAction()).onFirst().performScrollTo().performClick()
        tap("Remind me")
        tap("Description"); fill("Description", "Near the station")
        tap("Tags"); fill("Tags, separated by commas", "travel, stay")
        tap("Links"); fill("Links, one per line", "https://example.com")
        save()
        val step = read(id).tasks.single { it.id == "hotel" }
        assertEquals("medium", step.priority)
        assertEquals("2027-03-01", step.deadline!!.date)
        assertEquals(45, step.blocks.single().durationMin)
        assertEquals(listOf("block" to -30), step.alerts.map { it.anchor to it.offsetMin })
        assertEquals("Near the station", step.notes)
        assertEquals(listOf("travel", "stay"), step.tags)
        assertEquals(listOf("https://example.com"), step.links)
        assertEquals(listOf("tickets" to "hotel"), read(id).dependencies.map { it.from to it.to })
        // And it can still be added.
        store.previewTemplate(codec.encodeToString(TemplateUse(id))).reply()
    }
    @Test fun aReminderThatIsSetShowsAsChosenAndCanBeTakenOff() {
        val id = trip()
        edit(id)
        step("Tickets")
        tap("Remind me")
        find(hasText("10 min before block start  ×") and hasClickAction()).performScrollTo().performClick()
        tap("10 min before")
        save()
        assertEquals("a", read(id).tasks.single { it.id == "tickets" }.alerts.single().id)
        again()
        step("Tickets")
        tap("Remind me"); tap("None")
        save()
        assertEquals(emptyList<Alert>(), read(id).tasks.single { it.id == "tickets" }.alerts)
    }
    @Test fun aStepRepeatsAndHasNoPauseToSet() {
        val id = trip()
        edit(id)
        step("Clothes")
        tap("Repeat"); tap("Weekly")
        ui.onAllNodesWithText("Save").onLast().performClick(); ui.waitForIdle()
        seen("Every week")
        tap("Repeat")
        gone("Pause series")
        tap("Cancel")
        save()
        val rule = read(id).tasks.single { it.id == "clothes" }.repeatRule!!
        assertEquals("weekly" to "2027-03-01", rule.frequency to rule.startDate)
    }
    @Test fun aStepWaitsOnOtherStepsOnly() {
        save(CreateTask("Call the bank"))
        val id = trip()
        edit(id)
        step("Tickets")
        tap("Waits on / Blocks")
        seen("Hotel")
        tap("Add a step to wait on")
        // Not itself, the main task, one that already waits on it, or a task outside the template.
        for (title in listOf("Call the bank", "Trip")) ui.onAllNodes(hasText(title) and hasClickAction() and hasAnyAncestor(isDialog())).assertCountEquals(0)
        ui.onAllNodes(hasText("Hotel") and hasClickAction() and hasAnyAncestor(isDialog())).assertCountEquals(0)
        ui.onNode(hasText("Charger") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        press("Remove Hotel")
        save()
        assertEquals(listOf("charger" to "tickets"), read(id).dependencies.map { it.from to it.to })
    }
    @Test fun whatTheStoreRefusesIsSaidAndNothingIsLost() {
        val id = trip()
        edit(id)
        step("Hotel")
        // Hotel waits on Tickets, so it cannot become one of its steps.
        press("Move inside Tickets")
        press("Close step")
        tap("Save")
        seen("“Hotel” waits for “Tickets”. A task can’t wait on its own steps")
        tap("OK")
        // The step to correct is open.
        assertNull(model.destinations.tryReceive().getOrNull())
        press("Move out one level")
        assertEquals(listOf("Trip", "-Pack", "--Clothes", "--Charger", "-Tickets", "-Hotel"), outline(id))
    }

    // ---- The page

    @Test fun leavingWithChangesAsks() {
        val id = trip()
        edit(id)
        press("Back")
        assertEquals("back", model.destinations.tryReceive().getOrNull())
        step("Pack")
        fill("Step name", "!")
        press("Back")
        seen("Discard changes?")
        assertNull(model.destinations.tryReceive().getOrNull())
        tap("Cancel")
        seen("Pack")
        press("Back")
        tap("Discard")
        assertEquals("back", model.destinations.tryReceive().getOrNull())
        assertNull(model.editing)
        assertEquals("Pack", read(id).tasks[1].title)
    }
    @Test fun aNewTemplateStartsEmpty() {
        show("editTemplate/new")
        find(rows)
        tap("Save")
        seen("Enter a name"); tap("OK")
        fill("Name", "Move house")
        reach(hasText("Add step") and hasClickAction()).performClick()
        fill("Step name", "Boxes")
        // The keyboard's Next key starts the one after it.
        ui.onNode(hasSetTextAction() and hasContentDescription("Step name")).performImeAction()
        fill("Step name", "Van")
        save()
        val made = shelf().templates.single { !it.builtIn }
        assertEquals("Move house" to 3, made.name to made.steps)
        assertEquals(listOf("Move house", "-Boxes", "-Van"), outline(made.id))
    }
    @Test fun aPrivateDraftGoesWithTheLock() {
        unlock()
        val list = save(CreateList("Clinic", isPrivate = true))
        val task = save(CreateTask("Therapy", listId = list, steps = listOf("Book a slot")))
        val id = store.templateFromTask(task, null).id()
        model.refresh()
        edit(id)
        step("Therapy")
        assertTrue(model.routeIsPrivate("editTemplate/$id"))
        ui.runOnIdle { model.lock() }
        ui.waitForIdle()
        gone("Therapy"); gone("Book a slot")
        assertNull(model.editing)
        assertEquals("today", model.destinations.tryReceive().getOrNull())
    }
    @Test fun twoHundredStepsLoadAsTheyScroll() {
        val id = keep(Template("", "Thesis", listOf(Task("root", "Thesis")) + (1..200).map {
            Task("s$it", "Section $it", parentId = if (it % 10 == 1) "root" else "s${(it - 1) / 10 * 10 + 1}") }, emptyList(), day))
        edit(id)
        assertTrue(ui.onAllNodesWithText("Section", substring = true).fetchSemanticsNodes().size < 40)
        step("Section 200")
        fill("Step name", "Last ")
        save()
        assertEquals(201, read(id).tasks.size)
        assertTrue(read(id).tasks.last().title.contains("Last"))
    }
    @Test fun largeTextIsWholeAndTargetsAreFullSize() {
        val id = trip()
        RuntimeEnvironment.setFontScale(2f)
        model.route = "editTemplate/$id"
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                DaylightTheme("light") { Box(Modifier.fillMaxSize()) { Route(model, model.route) }; Dialogs(model) }
            }
        }
        find(rows)
        step("Tickets")
        for (label in listOf("Move up", "Move down", "Move inside Pack", "Move out one level", "Remove step"))
            find(hasContentDescription(label)).assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f)).assertWidthIsAtLeast(androidx.compose.ui.unit.Dp(48f))
        find(hasText("Waits on / Blocks"))
        val texts = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), true)
        for (i in texts.fetchSemanticsNodes().indices) {
            val found = mutableListOf<TextLayoutResult>()
            texts[i].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(found) }
            for (layout in found) {
                val text = layout.layoutInput.text.text
                // A closed row shows the first line of the description, and all of it when it is opened.
                if (text != "Window seats if there are any") assertFalse("“$text” is cut", layout.didOverflowHeight)
                for (line in 0 until layout.lineCount) {
                    val end = layout.getLineEnd(line)
                    if (end in 1 until text.length) assertFalse("“$text” breaks inside a word", text[end - 1].isLetterOrDigit() && text[end].isLetterOrDigit())
                }
            }
        }
    }
}
