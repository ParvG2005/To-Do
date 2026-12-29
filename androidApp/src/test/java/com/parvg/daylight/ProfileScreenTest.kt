package com.parvg.daylight

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import com.parvg.daylight.alerts.openAlert
import com.parvg.daylight.surfaces.route
import daylight.core.*
import daylight.store.*
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*

/** The name question, the avatar, the greeting, Profile and what the export asks. Tuesday 15 Dec 2026, 10:05 UTC. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w411dp-h914dp-mdpi")
class ProfileScreenTest : ScreenTest("2026-12-15T10:05:00Z") {
    private val question = "What should we call you?"
    private val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    private fun open(intent: Intent) { ui.runOnUiThread { planner.receive(intent) }; ui.waitForIdle() }
    private fun type(text: String) { find(hasSetTextAction()).performTextReplacement(text); ui.waitForIdle() }
    private fun reminder(task: String) = openAlert(app, Delivery(task, task, "a", 0, "Mock test"))

    // ---- The question

    @Test fun anOrdinaryOpenAsksOnceAndGreetsByName() {
        open(launcher)
        shell()
        seen(question)
        // Nothing behind it can be reached, so a screen reader stays on the question.
        ui.onNodeWithTag("tab-lists").assertDoesNotExist()
        tap("Continue")
        seen("Enter a name, or choose Not now.")
        type("  Asha ")
        tap("Continue")
        gone(question)
        seen("Good morning, Asha")
        ui.onNodeWithTag("tab-lists").performClick()
        restart()
        open(launcher)
        ui.waitForIdle()
        seen("Good morning, Asha")
        assertEquals(0, count(question))
    }

    @Test fun notNowIsAnAnswer() {
        save(CreateTask("Essay"))
        open(launcher)
        shell()
        tap("Not now")
        gone(question)
        seen("Good morning")
        assertEquals(0, count("Good morning,"))
        assertNull(profile().name)
        restart()
        open(launcher)
        ui.waitForIdle()
        assertEquals(0, count(question))
    }

    @Test fun backLeavesTheQuestionForGood() {
        open(launcher)
        shell()
        seen(question)
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        gone(question)
        assertTrue(profile().asked)
        assertFalse(ui.activity.isFinishing)
    }

    @Test fun aReminderOpensItsTaskFirstAndTheQuestionWaits() {
        val task = save(CreateTask("Mock test"))
        restart()
        open(reminder(task))
        shell()
        find(hasText("Mock test"))
        assertEquals("task/$task", planner.route)
        assertEquals(0, count(question))
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
        assertEquals("today", planner.route)
        assertEquals(0, count(question))
        // The next ordinary open asks.
        restart()
        open(launcher)
        seen(question)
        // A reminder that comes in now still goes first.
        open(reminder(task))
        gone(question)
        assertEquals("task/$task", planner.route)
        assertFalse(profile().asked)
    }

    @Test fun widgetsSharesAndLinksGoFirstToo() {
        val task = save(CreateTask("Mock test"))
        shell()
        for (intent in listOf(route(app, "task", task), route(app, "capture"), route(app, "search"),
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Read this"))) {
            open(intent)
            assertEquals(intent.toString(), 0, count(question))
            ui.runOnUiThread { planner.dismiss() }
        }
        assertFalse(profile().asked)
    }

    // ---- The avatar

    @Test fun everyMainScreenOpensProfile() {
        planner.pro.activate(ProPlan.entries.first())
        store.saveProfile("""{"name":"Asha Rao"}""")
        planner.refresh()
        shell()
        for (tab in listOf("today", "inbox", "lists", "plan", "track")) {
            ui.onNodeWithTag("tab-$tab").performClick()
            ui.waitForIdle()
            val avatar = find(hasContentDescription("Profile") and hasClickAction())
            val box = avatar.fetchSemanticsNode().touchBoundsInRoot
            assertTrue("$tab: $box", box.right > 380 && box.right <= 411 && box.top < 100 && box.width >= 48 && box.height >= 48)
            seen("AR")
            assertTrue(tab, planner.pro.reserved.values.any { it.contains(box.center) })
            avatar.performClick()
            ui.waitForIdle()
            assertEquals("profile", planner.route)
            ui.runOnIdle { planner.back() }
            ui.waitForIdle()
            assertEquals(tab, planner.route)
        }
    }

    /** Large text on a narrow phone: titles wrap between words, and every button stays on the screen. */
    @Test @Config(qualifiers = "en-rUS-w360dp-h800dp-mdpi") fun largeTextKeepsEveryButton() {
        save(CreateTask("Essay"))
        shell(2f)
        val buttons = mapOf("today" to listOf("Settings", "More"), "inbox" to listOf("Search", "More"), "lists" to listOf("New list", "More"),
            "plan" to listOf("Previous Week", "Next Week", "Planning options"), "track" to listOf("Tracker options"))
        for ((tab, names) in buttons) {
            ui.onNodeWithTag("tab-$tab").performClick()
            ui.waitForIdle()
            for (name in names + "Profile") {
                val box = find(hasContentDescription(name) and hasClickAction()).fetchSemanticsNode().touchBoundsInRoot
                assertTrue("$tab $name $box", box.left >= 0 && box.right <= 360 && box.width >= 48 && box.height >= 48)
            }
            val title = mapOf("today" to "Today", "inbox" to "Inbox", "lists" to "Lists", "plan" to "Week 51", "track" to "Track").getValue(tab)
            find(hasText(title) and SemanticsMatcher("in the page") { it.boundsInRoot.top < 400 }, true)
            for (node in ui.onAllNodes(hasText(title), true).fetchSemanticsNodes().filter { it.boundsInRoot.top < 400 }) {
                val layouts = mutableListOf<TextLayoutResult>()
                node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                val text = layouts.single()
                for (line in 1 until text.lineCount) assertEquals("$tab breaks inside a word", ' ', title[text.getLineStart(line) - 1])
            }
        }
    }

    // ---- The greeting

    @Test fun theGreetingFollowsTheClockAndTheName() {
        show("today")
        seen("Good morning")
        ui.runOnIdle { at("2026-12-15T14:00:00Z") }
        seen("Good afternoon")
        store.saveProfile("""{"name":"आशा"}""")
        ui.runOnIdle { at("2026-12-15T19:00:00Z") }
        seen("Good evening, आशा")
        store.saveProfile("""{"name":"आशा","showName":false}""")
        ui.runOnIdle { planner.refresh() }
        gone("आशा")
        seen("Good evening")
    }

    // ---- Profile

    @Test fun theNameIsEditedHiddenAndRemovedWithNothingElseTouched() {
        val essay = save(CreateTask("Essay"))
        done(essay)
        val before = planner.state.tasks
        show("profile")
        tap("Add your name")
        type("Asha")
        tap("Save")
        assertEquals("profile", pages.last())
        seen("Asha"); find(hasTextExactly("A"), true)
        tap("Edit")
        type("")
        tap("Save")
        seen("Enter a name, or choose Remove profile.")
        type("Asha Rao")
        find(hasText("Show my name") and hasClickAction()).performClick()
        tap("Save")
        gone("Asha")
        seen("Your name is hidden")
        assertEquals("Asha Rao", profile().name)
        assertNull(profile().greetingName)
        tap("Edit")
        tap("Remove profile")
        seen("Your tasks, trackers, goals and history stay.")
        tap("Remove")
        assertNull(profile().name)
        assertTrue("it is never asked again", profile().asked)
        seen("Add your name")
        assertEquals(before, planner.state.tasks)
    }

    @Test fun firstStepsLeaveWhenTheyAreDoneOrHidden() {
        show("profile")
        seen("First steps")
        for (step in listOf("Try a starter template", "Add a task", "Reserve time for a task", "Start a tracker", "Set a goal")) reach(hasText(step))
        ui.runOnIdle { save(CreateTask("Essay")) }
        gone("Add a task")
        press("Hide: Start a tracker")
        gone("Start a tracker")
        tap("Try a starter template")
        assertEquals("templates", pages.last())
        back()
        seen("Reserve time for a task")
        tap("Hide all")
        gone("First steps")
        val left: List<FirstStep> = codec.decodeFromString(store.firstSteps())
        assertTrue(left.all { it.done || it.dismissed })
    }

    // ---- Export

    @Test fun theExportIncludesTheNameOnlyWhenAsked() {
        show("backup")
        assertEquals("there is nothing to include yet", 0, count("Include your name"))
        ui.runOnIdle { store.saveProfile("""{"name":"Asha"}"""); planner.refresh() }
        find(hasText("Include your name") and hasClickAction()).assertIsOff()
        fun exported(): String {
            val file = java.io.ByteArrayOutputStream()
            val uri = Uri.parse("content://test/file")
            Shadows.shadowOf(app.contentResolver).registerOutputStream(uri, file)
            tap("Export all data")
            ui.waitUntil(8000L) { ui.waitForIdle(); Shadows.shadowOf(ui.activity).peekNextStartedActivityForResult() != null }
            val asked = Shadows.shadowOf(ui.activity).nextStartedActivityForResult
            ui.runOnUiThread { Shadows.shadowOf(ui.activity).receiveResult(asked.intent, android.app.Activity.RESULT_OK, Intent().setData(uri)) }
            ui.waitUntil(8000L) { ui.waitForIdle(); file.size() > 0 }
            return store.inspectBackup(java.util.Base64.getEncoder().encodeToString(file.toByteArray()))
        }
        assertFalse(exported().contains("\"includesProfile\":true"))
        find(hasText("Include your name") and hasClickAction()).performClick()
        assertTrue(exported().contains("\"includesProfile\":true"))
    }
}
