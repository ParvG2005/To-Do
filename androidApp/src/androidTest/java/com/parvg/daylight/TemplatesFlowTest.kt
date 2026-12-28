package com.parvg.daylight

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import daylight.core.*
import daylight.store.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Adding a template inside the whole app, on a real database: 200 steps, one Undo, and the way back. */
@RunWith(AndroidJUnit4::class)
class TemplatesFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val model get() = ui.activity.model
    private val name = "Thesis " + System.nanoTime()
    private lateinit var id: String

    @Before fun make() {
        val steps = listOf(Task("root", name)) + (1..200).map { n ->
            Task("s$n", "Section $n", parentId = if (n % 10 == 1) "root" else "s${(n - 1) / 10 * 10 + 1}",
                blocks = listOf(WorkBlock("b", "2027-01-01", "09:00", durationMin = 30)))
        }
        val template = Template("", name, steps, emptyList(), "2027-01-01")
        id = codec.parseToJsonElement(model.store.saveTemplate(codec.encodeToString(template))).jsonObject.getValue("id").jsonPrimitive.content
        ui.runOnIdle { model.refresh() }
    }
    @After fun clear() = ui.runOnIdle {
        val made = model.state.tasks.filter { it.title == name }.map { it.id }
        if (made.isNotEmpty()) { model.send(DeleteTasks(made)); made.forEach { model.send(DeleteNow(it, true)) } }
        model.store.deleteTemplate(id)
        model.refresh()
        model.open("today")
    }
    private fun wait(what: SemanticsMatcher) = ui.waitUntil(15000) { ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }

    @Test fun twoHundredStepsAreAddedAndUndoneAsOneChange() {
        ui.runOnIdle { model.open("templates") }
        val row = hasText(name) and hasClickAction()
        wait(row)
        ui.onNode(row).performClick()
        val add = hasText("Add 200 steps") and hasClickAction()
        wait(add)
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Section 200") and isToggleable())
        ui.onNode(hasText("Section 200") and isToggleable()).assertIsDisplayed().performClick()
        val fewer = hasText("Add 199 steps") and hasClickAction()
        wait(fewer)
        ui.onNode(fewer).performClick()
        ui.waitUntil(15000) { model.route.startsWith("task/") }
        val task = model.route.substringAfter('/')
        assertEquals(200, Tree(model.state.tasks.associateBy { it.id }).branch(task).size)
        ui.onNodeWithText("Undo").performClick()
        ui.waitUntil(15000) { model.state.tasks.none { it.title == name } }
        // Back leads to the preview, which can add again.
        ui.runOnIdle { model.back() }
        wait(fewer)
        ui.runOnIdle { model.back() }
        wait(row)
        assertEquals("templates", model.route)
    }
}
