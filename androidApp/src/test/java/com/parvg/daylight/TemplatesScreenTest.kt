package com.parvg.daylight

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.parvg.daylight.surfaces.*
import daylight.core.*
import daylight.store.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*
import java.time.ZonedDateTime
import java.util.TimeZone

/** The template library, the preview and what a template adds, through the real screens.
 * Tuesday 15 Dec 2026, 10:05 UTC. One dp is one pixel. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w411dp-h914dp-mdpi")
class TemplatesScreenTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val now = ZonedDateTime.parse("2026-12-15T10:05:00Z")
    private val day = "2026-12-15"
    private val zone = TimeZone.getDefault()
    private val placement = "placement-preparation"
    private lateinit var model: Planner
    /** The pages opened so far, as the app's navigation keeps them. */
    private val pages = mutableStateListOf<String>()

    @Before fun open() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val app = RuntimeEnvironment.getApplication() as Application
        model = Planner(app, openTestStore(app, Environment(
            now = { kotlinx.datetime.Instant.fromEpochMilliseconds(now.toInstant().toEpochMilli()) },
            zone = { kotlinx.datetime.TimeZone.UTC }, systemFirstWeekday = { 2 })))
        model.secure = true
        model.clock = { now }
        model.now = now
        model.selectedDate = now.toLocalDate()
        save(Settings(timeFormat = "12"))
    }
    @After fun restore() = TimeZone.setDefault(zone)

    private fun save(command: Command): String {
        val reply = model.store.command(command)
        assertTrue(reply.toString(), reply.succeeded)
        model.refresh()
        return reply.resultId.orEmpty()
    }
    private fun String.reply() = codec.parseToJsonElement(this).jsonObject.also { assertTrue(it.toString(), it.getValue("ok").jsonPrimitive.boolean) }
    private fun String.id() = reply().getValue("id").jsonPrimitive.content
    private fun unlock() { model.store.setUnlocked(true); model.refresh() }
    private fun shelf(): TemplateShelf = codec.decodeFromString(model.store.templateLibrary("", null))
    private fun entry(id: String) = shelf().templates.single { it.id == id }
    private fun mine() = shelf().templates.filter { !it.builtIn }
    private val alive get() = model.state.tasks.filter { it.deletedAt == null }
    private fun roots(title: String) = alive.filter { it.title == title && it.parentId == null }
    private fun branch(id: String) = Tree(model.state.tasks.associateBy { it.id }).branch(id)

    private fun show(page: String, scale: Float = 1f) {
        pages += page
        model.route = page
        RuntimeEnvironment.setFontScale(scale)
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                DaylightTheme("light") {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f)) { key(pages.last()) { Route(model, pages.last()) } }
                        model.message?.let { MessageBar(model, it) }
                    }
                    Dialogs(model)
                }
            }
        }
        follow()
    }
    /** Goes where the screens asked to go. */
    private fun follow() {
        ui.waitForIdle()
        while (true) {
            val next = model.destinations.tryReceive().getOrNull() ?: break
            if (next == "back") pages.removeAt(pages.lastIndex) else pages += next
            model.route = pages.last()
        }
        ui.waitForIdle()
    }
    private fun find(what: SemanticsMatcher, unmerged: Boolean = false): SemanticsNodeInteraction {
        ui.waitUntil(8000L) { ui.onAllNodes(what, unmerged).fetchSemanticsNodes().isNotEmpty() }
        return ui.onAllNodes(what, unmerged).onFirst()
    }
    private fun seen(text: String) = find(hasText(text, substring = true), true)
    private fun gone(text: String) = ui.waitUntil(8000L) { count(text) == 0 }
    private fun count(text: String) = ui.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size
    private fun tap(text: String) { find(hasText(text) and hasClickAction()).performClick(); follow() }
    private fun press(description: String) { find(hasContentDescription(description) and hasClickAction()).performClick(); follow() }
    /** Something further down a list that loads as it scrolls. */
    private fun reach(what: SemanticsMatcher): SemanticsNodeInteraction {
        find(hasScrollToNodeAction())
        ui.waitUntil(8000L) { runCatching { ui.onAllNodes(hasScrollToNodeAction()).onLast().performScrollToNode(what) }.isSuccess }
        return ui.onAllNodes(what).onFirst()
    }
    private fun step(title: String) = reach(hasText(title, substring = true) and isToggleable())
    private fun toggle(title: String) { step(title).performClick(); ui.waitForIdle() }
    private fun choose(date: String) {
        find((hasText(date, substring = true) or hasContentDescription(date, substring = true)) and hasClickAction()).performClick()
        tap("OK")
    }
    private val adds = hasText("Add ", substring = true) and hasText("step", substring = true) and hasClickAction()

    // ---- The library

    @Test fun everyIconOfTheLibraryHasASymbol() {
        save(CreateTask("Trip"))
        model.store.templateFromTask(alive.single().id, null).id()
        val names = TemplateLibrary.categories.map { it.icon } + TemplateLibrary.all.map { it.template.icon!! } +
            shelf().categories.map { it.icon } + shelf().templates.map { it.icon }
        assertTrue(names.size > 90)
        assertEquals(emptyList<String>(), names.distinct().filter { templateSymbol(it) == null })
    }

    @Test fun allFortyAreListedInTheirTwelveCategories() {
        show("templates")
        for (category in TemplateLibrary.categories) reach(hasText(category.name) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        for (built in TemplateLibrary.all) reach(hasText(built.template.name) and hasClickAction())
        assertEquals(40, TemplateLibrary.all.size)
    }

    @Test fun allFortyOpenAndAddAndComeBackWithOneUndo() {
        val before = alive
        show("templates")
        for (built in TemplateLibrary.all) {
            val template = built.template
            val rest = template.tasks.size - 1
            ui.runOnIdle { model.open("template/" + template.id) }
            follow()
            find(hasText("Add $rest steps") and hasClickAction()).performClick()
            follow()
            assertNull(template.id + ": " + model.error, model.error)
            assertEquals(template.id, "task", pages.last().substringBefore('/'))
            assertEquals(template.id, rest + 1, branch(pages.last().substringAfter('/')).size)
            tap("Undo")
            assertEquals(template.id, before, alive)
            pages.removeRange(1, pages.size)
            ui.waitForIdle()
        }
    }

    @Test fun searchLooksInsideStepsAndACategoryNarrowsTheList() {
        show("templates")
        find(hasSetTextAction()).performTextInput("mock interview")
        gone("Semester planner")
        seen("Placement preparation").assertIsDisplayed()
        find(hasSetTextAction()).performTextReplacement("zebra")
        seen("No templates match “zebra”")
        press("Clear search")
        reach(hasText("Semester planner"))
        ui.onAllNodes(hasScrollToNodeAction()).onLast().performScrollToIndex(0)
        find(hasText("Finance") and isSelectable()).performScrollTo().performClick()
        gone("Placement preparation")
        seen("Monthly bills").assertIsDisplayed()
        find(hasText("Finance") and isSelectable()).assertIsSelected()
    }

    @Test fun theLibraryIsOfferedBeforeAnyTemplateWasMade() {
        show("today")
        press("More")
        tap("Start from template")
        assertEquals("templates", pages.last())
        seen("Placement preparation")
        assertEquals(0, count("No templates yet"))
        pages += "lists"
        reach(hasText("All templates") and hasClickAction()).performClick()
        follow()
        assertEquals("templates", pages.last())
    }

    @Test fun theFirstDayOffersTemplatesToo() {
        show("today")
        find(hasText("Capture your first task"))
        find(hasText("Start from template") and hasClickAction())
    }

    // ---- The preview

    @Test fun thePreviewShowsNestedStepsInOrderWithTheirDates() {
        show("template/$placement")
        seen("Eight weeks from resume to offer")
        find(hasText("Start") and hasText("Today") and hasClickAction())
        step("Resume and portfolio")
        step("Update your resume").assert(hasStateDescriptionPart("Level 2"))
        step("Ask a senior to review it").assert(hasText("Waits for Update your resume", substring = true))
        step("The problem and who it was for").assert(hasStateDescriptionPart("Level 3"))
        step("Daily coding practice").assert(hasText("Every day", substring = true)).assert(hasText("7 PM", substring = true))
        step("Mock interview 1").assert(hasText("Reminds", substring = true)).assert(hasText("5 PM", substring = true))
        assertEquals("nothing is saved by looking", 0, alive.size)
    }
    private fun hasStateDescriptionPart(text: String) = SemanticsMatcher("state has $text") {
        text in it.config.getOrNull(SemanticsProperties.StateDescription).orEmpty()
    }

    @Test fun aStartDateOrADeadlineMovesTheWholePlan() {
        val list = save(CreateList("College"))
        show("template/assignment-submission")
        tap("Deadline")
        choose("December 30, 2026")
        find(hasText("Deadline") and hasText("Wed 30 Dec") and hasClickAction())
        tap("List")
        tap("College")
        find(adds).performClick()
        follow()
        val first = branch(pages.last().substringAfter('/')).first()
        assertEquals("2026-12-30", first.deadline!!.date)
        assertEquals(list, first.listId)
        tap("Undo")
        follow()
        assertEquals("template/assignment-submission", pages.last())
        tap("Start")
        choose("December 28, 2026")
        find(hasText("Mon 28 Dec", substring = true) and hasText("Start") and hasClickAction())
        find(adds).performClick()
        follow()
        val days = branch(pages.last().substringAfter('/')).flatMap { t -> t.blocks.map { it.date } + listOfNotNull(t.deadline?.date) }
        assertEquals("2026-12-28", days.min())
    }

    @Test fun untickingAParentRemovesItsStepsAndTickingBringsThemBack() {
        show("template/$placement")
        val all = TemplateLibrary.find(placement)!!.template.tasks.size - 1
        find(hasText("Add $all steps"))
        toggle("Company research")
        step("Company research").assertIsOff()
        seen("6 steps left out")
        assertEquals(0, ui.onAllNodes(hasText("List 15 companies you would like to join") and isToggleable()).fetchSemanticsNodes().size)
        find(hasText("Add ${all - 7} steps"))
        step("Make one list of applications")
        find(hasText("Make one list of applications", substring = true) and hasText("No longer waits for List 15 companies", substring = true))
        toggle("Company research")
        step("List 15 companies you would like to join").assertIsOn()
        find(hasText("Add $all steps"))
        // One step left out by hand stays out when its parent comes back.
        toggle("Talk to two seniors")
        toggle("Company research")
        toggle("Company research")
        step("Talk to two seniors").assertIsOff()
        find(hasText("Add ${all - 1} steps")).performClick()
        follow()
        assertEquals(all, branch(pages.last().substringAfter('/')).size)
        assertTrue(alive.none { it.title == "Talk to two seniors who work there" })
    }

    @Test fun pastStepsAndOverlapsAreListedBeforeAdding() {
        save(CreateTask("Dinner with Priya", block = WorkBlock(date = "2026-12-16", time = "19:30", durationMin = 60)))
        show("template/$placement")
        seen("other work")
        assertEquals(0, count("in the past"))
        reach(hasText("Overlaps Dinner with Priya", substring = true))
        tap("Start")
        choose("December 9, 2026")
        seen("in the past")
        val group = find(hasText("steps are in the past", substring = true) and hasClickAction())
        if (group.fetchSemanticsNode().config[SemanticsProperties.StateDescription] == "Collapsed") group.performClick()
        reach(hasText("Update your resume") and !isToggleable())
        step("Update your resume").assert(hasText("In the past", substring = true))
        assertEquals(1, alive.size)
    }

    @Test fun addingTwiceAsksAndADoubleTapAddsOnce() {
        show("template/laundry-routine")
        val button = find(adds)
        ui.runOnUiThread {
            val click = button.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            click(); click()
        }
        follow()
        assertEquals(1, roots("Laundry").size)
        assertEquals(listOf("template/laundry-routine", "task/" + roots("Laundry").single().id), pages.toList())
        pages.removeAt(pages.lastIndex)
        ui.waitForIdle()
        seen("Already added on 15 Dec")
        find(adds).performClick()
        follow()
        find(hasText("Already added on 15 Dec. Add another copy?"))
        assertNull(model.error)
        assertEquals(1, roots("Laundry").size)
        tap("Add another copy")
        assertEquals(2, roots("Laundry").size)
        tap("Undo")
        assertEquals("only the second copy goes", 1, roots("Laundry").size)
        assertTrue(branch(roots("Laundry").single().id).size > 20)
    }

    @Test fun twoHundredStepsLoadAsTheyScroll() {
        val steps = listOf(Task("root", "Thesis")) + (1..200).map { n ->
            Task("s$n", "Section $n", parentId = if (n % 10 == 1) "root" else "s${(n - 1) / 10 * 10 + 1}",
                blocks = listOf(WorkBlock("b", "2027-01-01", "09:00", durationMin = 30)))
        }
        val id = model.store.saveTemplate(codec.encodeToString(Template.serializer(), Template("", "Thesis", steps, emptyList(), "2027-01-01"))).id()
        model.refresh()
        show("template/$id")
        find(hasText("Add 200 steps"))
        val drawn = ui.onAllNodes(isToggleable()).fetchSemanticsNodes().size
        assertTrue("$drawn rows exist at once", drawn in 1..40)
        step("Section 200").assertIsDisplayed()
        find(hasText("Add 200 steps")).performClick()
        follow()
        assertEquals(201, alive.size)
        tap("Undo")
        assertEquals(0, alive.size)
    }

    // ---- Managing

    @Test fun aChangedBuiltInIsMarkedAndCanBeReset() {
        show("template/$placement")
        val original = codec.parseToJsonElement(model.store.readTemplate(placement)).jsonObject["template"]
        assertEquals(0, count("Changed by you"))
        press("Template options")
        assertEquals("a built-in can't be deleted", 0, count("Delete"))
        tap("Rename")
        ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("Campus placements")
        find(hasText("Rename") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        follow()
        seen("Campus placements")
        seen("Changed by you")
        pages += "templates"
        reach(hasText("Campus placements") and hasClickAction()).assert(hasText("Changed by you", substring = true))
        reach(hasText("Semester planner") and hasClickAction()).assert(!hasText("Changed by you", substring = true))
        pages.removeAt(pages.lastIndex)
        ui.waitForIdle()
        press("Template options")
        tap("Reset to original")
        seen("Placement preparation")
        gone("Changed by you")
        assertEquals(original, codec.parseToJsonElement(model.store.readTemplate(placement)).jsonObject["template"])
        tap("Undo")
        assertEquals("Campus placements", entry(placement).name)
    }

    @Test fun ownTemplatesAreDuplicatedRenamedAndDeletedWithUndo() {
        val task = save(CreateTask("Lab record week", steps = listOf("Collect readings", "Draw graphs")))
        val id = model.store.templateFromTask(task, null).id()
        model.refresh()
        show("templates")
        seen("My templates")
        find(hasText("Lab record week") and hasClickAction()).assert(hasText("2 steps", substring = true)).performTouchInput { longClick() }
        tap("Duplicate")
        assertEquals(listOf("Lab record week", "Lab record week copy"), mine().map { it.name })
        find(hasText("Lab record week copy") and hasClickAction()).performClick()
        follow()
        press("Template options")
        tap("Delete")
        assertEquals("templates", pages.last())
        assertEquals(listOf(id), mine().map { it.id })
        tap("Undo")
        assertEquals(2, mine().size)
        assertEquals("the task is untouched", 3, alive.size)
    }

    @Test fun aTaskOrAWholeListBecomesATemplate() {
        val list = save(CreateList("Goa trip"))
        save(CreateTask("Book the train", listId = list))
        save(CreateTask("Pack", listId = list, steps = listOf("Charger")))
        show("templates")
        press("New template")
        tap("From a list")
        find(hasText("Goa trip") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        follow()
        assertEquals(listOf("Goa trip" to 4), mine().map { it.name to it.steps })
        press("New template")
        tap("From a task")
        find(hasText("Pack") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        follow()
        assertEquals(setOf("Goa trip" to 4, "Pack" to 2), mine().map { it.name to it.steps }.toSet())
        tap("Undo")
        assertEquals(listOf("Goa trip"), mine().map { it.name })
        pages += "list/$list"
        press("More")
        tap("Save as template")
        assertEquals(2, mine().size)
        assertEquals("Template saved", model.notice)
    }

    // ---- Private

    private fun privateTemplate(): Pair<String, String> {
        unlock()
        val list = save(CreateList("Therapy", isPrivate = true))
        val id = model.store.templateFromTask(save(CreateTask("Session notes", listId = list, steps = listOf("Write feelings"))), null).id()
        model.refresh()
        return list to id
    }

    @Test fun lockedPrivateTemplatesNeverShowTheirNames() {
        val (_, id) = privateTemplate()
        show("templates")
        seen("Session notes")
        assertTrue(model.routeIsPrivate("template/$id"))
        assertFalse(model.routeIsPrivate("template/$placement"))
        ui.runOnIdle { model.lock() }
        gone("Session notes")
        assertEquals("the library itself stays", "templates", pages.last())
        reach(hasText("Unlock private templates"))
        pages += "template/$id"
        ui.waitForIdle()
        find(hasText("Unlock") and hasClickAction())
        assertEquals(0, count("Session") + count("feelings") + count("Therapy"))
    }

    @Test fun aLockWhileAPreviewIsOpenHidesWhatWasPrivate() {
        val (list, _) = privateTemplate()
        save(CreateTask("Doctor", listId = list, block = WorkBlock(date = "2026-12-16", time = "19:30", durationMin = 60)))
        show("template/$placement")
        reach(hasText("Overlaps Doctor", substring = true))
        ui.onAllNodes(hasScrollToNodeAction()).onLast().performScrollToIndex(0)
        tap("List")
        tap("Therapy")
        seen("Therapy")
        ui.runOnIdle { model.lock() }
        follow()
        assertEquals("a public template stays open", "template/$placement", pages.last())
        gone("Therapy")
        gone("Doctor")
        reach(hasText("Overlaps private work", substring = true))
        ui.onAllNodes(hasScrollToNodeAction()).onLast().performScrollToIndex(0)
        tap("List")
        assertEquals(0, count("Therapy"))
        find(hasText("Private") and hasClickAction())
        tap("Inbox")
        find(adds).performClick()
        follow()
        assertNull(roots("Placement preparation").single().listId)
    }

    // ---- Large text and screen readers

    @Test fun largeTextIsWholeAndTheButtonStaysInView() {
        show("template/$placement", scale = 2f)
        find(adds).assertIsDisplayed()
        whole()
        reach(hasText("Mock interview 1", substring = true) and isToggleable())
        whole()
        pages += "templates"
        seen("Placement preparation")
        whole()
    }
    /** No text on screen is cut off or broken inside a word. */
    private fun whole() {
        val texts = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), true)
        for (i in texts.fetchSemanticsNodes().indices) {
            val found = mutableListOf<TextLayoutResult>()
            texts[i].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(found) }
            for (layout in found) {
                val text = layout.layoutInput.text.text
                assertFalse("“$text” is cut", layout.didOverflowHeight)
                for (line in 0 until layout.lineCount) {
                    assertTrue("“$text” is too wide", !layout.isLineEllipsized(line) && layout.getLineRight(line) <= layout.size.width + 1)
                    val end = layout.getLineEnd(line)
                    if (end in 1 until text.length) assertFalse("“$text” breaks inside a word", text[end - 1].isLetterOrDigit() && text[end].isLetterOrDigit())
                }
            }
        }
    }

    @Test fun stepsAreTickBoxesOfAFullSizeAndIconsAreNamed() {
        show("template/$placement")
        val row = step("Resume and portfolio")
        row.assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f))
        assertEquals(Role.Checkbox, row.fetchSemanticsNode().config[SemanticsProperties.Role])
        assertEquals(ToggleableState.On, row.fetchSemanticsNode().config[SemanticsProperties.ToggleableState])
        ui.onNodeWithContentDescription("Template options").assertExists()
        ui.onNodeWithContentDescription("Back").assertExists()
    }
}
