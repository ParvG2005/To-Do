package com.parvg.daylight

import android.app.Application
import android.os.Looper
import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import daylight.core.*
import daylight.store.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** One search over everything, and Smart Lists made from it. Now is Wednesday 16 Dec 2026, 10:29. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w411dp-h1200dp-mdpi")
class SearchScreenTest : ScreenTest("2026-12-16T10:29:00Z") {
    private val day = "2026-12-16"
    private fun task(title: String) = planner.state.tasks.single { it.title == title && it.deletedAt == null }
    private fun field() = find(hasSetTextAction())
    private fun type(text: String) { field().performTextReplacement(text); ui.waitForIdle() }
    private fun heading(text: String) = find(isHeading() and hasText(text))
    private fun recent() = codec.decodeFromJsonElement<List<RecentView>>(store.recentSearches().reply().getValue("recent"))
    private fun smart(): List<SmartListView> = codec.decodeFromJsonElement(store.smartLists().reply().getValue("smartLists"))
    private fun smart(name: String, filter: SearchFilter) = store.saveSmartList(codec.encodeToString(SmartListInput(name = name, filter = filter))).id().also { planner.refresh() }
    private fun top(text: String) = find(hasText(text) and hasClickAction()).fetchSemanticsNode().boundsInRoot.top
    /** A filter in the strip, which may be out of sight to the right. */
    private fun chip(text: String) { find(hasText(text, substring = true) and hasClickAction()).performScrollTo().performClick(); follow() }

    private fun everything() {
        val placement = save(CreateList("Placement plan"))
        val drive = save(CreateTask("Campus drive", listId = placement))
        val forms = save(CreateTask("Forms", parentId = drive, listId = placement))
        save(CreateTask("Résumé for the placement cell", parentId = forms, listId = placement))
        save(CreateTask("Buy folder", notes = "Two copies of everything, one of them for the placement office", tags = listOf("placement")))
        save(SaveTracker(TrackStarters.all(day).first { it.starterKind == "water" }.copy(name = "Placement practice")))
        save(SaveTemplate(drive, "Placement drive"))
    }

    @Test fun oneBoxFindsEveryKindWithTheWayToEachTask() {
        everything()
        show("search")
        type("placement")
        for (kind in listOf("Tasks", "Lists", "Tags", "Templates", "Trackers")) heading(kind)
        // The way to a step, from its list down.
        seen("Placement plan › Campus drive › Forms")
        seen("one of them for the placement office")
        assertEquals(1, count("Placement drive"))
        // Accents and case do not matter, and every word may be somewhere else.
        type("OFFICE folder")
        seen("Buy folder")
        type("resume")
        tap("Résumé for the placement cell")
        assertEquals("task/" + task("Résumé for the placement cell").id, pages.last())
        back()
        assertEquals("resume", field().fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        type("nowhere")
        seen("Nothing found")
    }

    @Test fun theEmptyBoxShowsWhatWasOpenedLast() {
        everything()
        show("search")
        gone("Recent")
        type("placement")
        tap("Placement plan")
        assertTrue(pages.last(), pages.last().startsWith("list/"))
        back()
        type("folder")
        tap("Buy folder")
        back()
        press("Clear search")
        heading("Recent")
        assertEquals(listOf("Buy folder", "Placement plan"), recent().map { it.name })
        assertTrue(top("Buy folder") < top("Placement plan"))
        tap("Buy folder")
        assertEquals("task/" + task("Buy folder").id, pages.last())
        back()
        tap("Clear")
        gone("Buy folder")
        assertTrue(recent().isEmpty())
    }

    @Test fun aTagThatWasFoundBecomesTheFilter() {
        everything()
        show("search")
        type("placement")
        reach(hasText("#placement"), "results")
        find(hasText("#placement") and hasClickAction() and !hasText("Buy folder")).performClick(); follow()
        seen("Tag: #placement")
        seen("Buy folder")
        gone("Campus drive")
        assertEquals("tag", recent().single().kind)
    }

    @Test fun freeTimeShowsWhatFitsAndWhatHasNoLengthYet() {
        val short = save(CreateTask("Reply to mentor"))
        val long = save(CreateTask("Write essay"))
        store.setEstimate(short, 15).reply(); store.setEstimate(long, 120).reply()
        save(CreateTask("Sort photos"))
        save(CreateTask("Print photos", prerequisites = listOf("Sort photos")))
        show("search")
        chip("Length")
        tap("30m available")
        heading("Fits in 30m")
        heading("No length yet")
        seen("Reply to mentor"); seen("Sort photos")
        gone("Write essay"); gone("Print photos")
        press("Set the length of Sort photos")
        tap("45m")
        gone("Sort photos")
        assertEquals(45, task("Sort photos").estimateMin)
        seen("Undo")
        // Any other length of free time.
        chip("30m available ×")
        chip("Length")
        tap("Other time", part = true)
        find(hasSetTextAction() and hasText("Minutes")).performTextInput("50")
        tap("Show")
        heading("Fits in 50m")
        seen("Sort photos")
    }

    @Test fun datesAreOneTap() {
        save(CreateTask("Hand in", deadline = Deadline(day)))
        save(CreateTask("Pack bags", deadline = Deadline("2026-12-22")))
        save(CreateTask("Pay fee", deadline = Deadline("2027-01-08")))
        show("search")
        chip("Date")
        tap("Next 7 days")
        seen("Hand in"); seen("Pack bags"); gone("Pay fee")
        chip("Next 7 days ×")
        chip("Date")
        tap("Today")
        seen("Hand in"); gone("Pack bags")
    }

    @Test fun aBulkEditFromResultsIsOneUndo() {
        val ids = listOf("Mock test one", "Mock test two", "Mock test three").map { save(CreateTask(it)) }
        show("search")
        type("mock")
        seen("Mock test three")
        ui.runOnIdle { planner.selection = ids.take(1).toSet() }
        tap("Select all")
        seen("3 selected")
        ui.runOnIdle { planner.selection = ids.toSet() }
        assertTrue(planner.setPriority(ids, "high"))
        ui.waitForIdle()
        assertEquals(listOf("high", "high", "high"), ids.map { planner.item(it)!!.priority })
        ui.runOnIdle { planner.undo(planner.message!!.change!!) }
        assertEquals(listOf("none", "none", "none"), ids.map { planner.item(it)!!.priority })
    }

    @Test fun theSelectionBarSetsAPriority() {
        val ids = listOf("Mock test one", "Mock test two").map { save(CreateTask(it)) }
        shell()
        ui.runOnIdle { planner.open("search") }
        type("mock")
        seen("Mock test two")
        tap("Select")
        ui.runOnIdle { planner.selection = ids.toSet() }
        find(hasText("Priority") and hasClickAction() and hasAnyAncestor(hasTestTag("bulk-bar"))).performScrollTo().performClick()
        ui.waitForIdle()
        find(hasText("High") and hasClickAction()).performClick()
        ui.waitForIdle()
        assertEquals(listOf("high", "high"), ids.map { planner.item(it)!!.priority })
        assertEquals("2 tasks changed", planner.notice)
        assertTrue(planner.selection.isEmpty())
    }

    @Test fun nothingOfPrivateStaysAfterARelock() {
        unlock()
        val secret = save(CreateList("Therapy", isPrivate = true))
        save(CreateTask("Therapy notes", listId = secret, tags = listOf("therapy")))
        save(CreateTask("Therapy bus pass"))
        show("search")
        type("therapy")
        seen("Therapy notes")
        // Opening it is not remembered, not even the words.
        find(hasText("Therapy notes") and hasClickAction()).performClick(); follow(); back()
        assertTrue(recent().isEmpty())
        ui.runOnIdle { planner.lock() }
        ui.waitForIdle()
        assertFalse(texts(), "herapy" in texts())
        type("therapy")
        seen("Therapy bus pass")
        assertEquals(0, count("Therapy notes"))
        assertEquals(0, count("#therapy"))
        seen("private list hidden")
    }

    // ---- Smart Lists

    @Test fun aFilterIsSavedAndStaysOnLists() {
        save(CreateTask("Mock test", priority = "high")); save(CreateTask("Laundry"))
        show("search")
        chip("Priority ▾")
        tap("High")
        seen("Mock test")
        tap("Save as Smart List")
        find(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("Do first")
        tap("Save")
        assertEquals(SearchFilter(priority = "high"), smart().single().filter)
        ui.runOnIdle { planner.open("lists") }; follow()
        heading("Smart Lists")
        find(hasText("Do first") and hasText("1"))
        save(CreateTask("Call company", priority = "high"))
        find(hasText("Do first") and hasText("2")).performClick(); follow()
        assertEquals("smart/" + smart().single().id, pages.last())
        seen("High priority"); seen("Mock test"); seen("Call company"); gone("Laundry")
    }

    @Test fun smartListsArePinnedMovedRenamedAndDeleted() {
        save(CreateTask("Mock test", priority = "high"))
        val a = smart("First", SearchFilter(priority = "high"))
        val b = smart("Second", SearchFilter(status = "open"))
        val c = smart("Third", SearchFilter(status = "done"))
        show("lists")
        seen("Third")
        fun option(of: String, name: String) { press("Options for $of"); tap(name) }
        option("Third", "Pin")
        ui.waitUntil(8000) { top("Third") < top("First") }
        option("First", "Move down")
        ui.waitUntil(8000) { top("Second") < top("First") }
        assertEquals(listOf(b, a), smart().map { it.id }.filter { it != c })
        option("First", "Rename")
        find(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("Urgent")
        tap("Save")
        seen("Urgent")
        option("Urgent", "Change filter")
        assertEquals("editSmart/$a", pages.last())
        chip("Priority: High ×")
        chip("Status ▾")
        tap("Done")
        tap("Save")
        assertEquals(SearchFilter(status = "done"), smart().single { it.id == a }.filter)
        assertEquals("lists", pages.last())
        option("Urgent", "Delete")
        gone("Urgent")
        tap("Undo")
        seen("Urgent")
        option("Third", "Unpin")
        ui.waitUntil(8000) { top("Second") < top("Third") }
    }

    @Test fun draggingASmartListMovesIt() {
        for (name in listOf("First", "Second", "Third")) smart(name, SearchFilter(status = "open"))
        show("lists")
        seen("Third")
        val far = top("Third") - top("First")
        ui.onNodeWithTag("smart-grip-0").performTouchInput { down(center); advanceEventTime(800); for (i in 1..8) moveBy(androidx.compose.ui.geometry.Offset(0f, far / 8 + 2)); up() }
        ui.waitUntil(8000) { smart().map { it.name } == listOf("Second", "Third", "First") }
    }

    @Test fun aSmartListOfALockedListIsNotShownAndItsPageCloses() {
        unlock()
        val secret = save(CreateList("Therapy", isPrivate = true))
        save(CreateTask("Session", listId = secret))
        val id = smart("Sessions", SearchFilter(listId = secret))
        val all = smart("Everything open", SearchFilter(status = "open"))
        assertTrue(planner.routeIsPrivate("smart/$id"))
        assertTrue(planner.routeIsPrivate("editSmart/$id"))
        assertFalse(planner.routeIsPrivate("smart/$all"))
        show("smart/$all")
        seen("Session")
        ui.runOnIdle { planner.lock() }
        gone("Session")
        ui.runOnIdle { planner.open("lists") }; follow()
        find(hasText("Everything open") and hasText("0"))
        assertEquals(0, count("Sessions"))
    }

    // ---- Speed

    @Test fun anOldAnswerNeverReplacesANewerOneAndTypingNeverWaits() {
        save(CreateTask("Alpha")); save(CreateTask("Alpha beta"))
        val held = CountDownLatch(1)
        val asked = java.util.Collections.synchronizedList(mutableListOf<Pair<String, Boolean>>())
        val real = planner.finder
        planner.finder = { filter ->
            asked += filter.query to (Looper.myLooper() == Looper.getMainLooper())
            if (filter.query == "alpha") held.await(8, TimeUnit.SECONDS)
            real(filter)
        }
        show("search")
        type("alpha")
        ui.waitUntil(8000) { asked.any { it.first == "alpha" } }
        // The first search still runs; the box takes the next letters at once.
        type("alpha beta")
        assertEquals("alpha beta", field().fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        held.countDown()
        ui.waitUntil(8000) { count("1 result") == 1 }
        Thread.sleep(300); ui.waitForIdle()
        assertEquals(1, count("1 result"))
        assertTrue(asked.none { it.second })
    }

    @Test fun fiveThousandTasksAreSearchedAwayFromTheMainThread() {
        // One command makes them all, so this takes a second and not a minute.
        save(CreateTask("Everything", steps = (0 until 5000).map { "Practice set $it" }))
        val main = java.util.concurrent.atomic.AtomicInteger()
        val real = planner.finder
        planner.finder = { if (Looper.myLooper() == Looper.getMainLooper()) main.incrementAndGet(); real(it) }
        show("search")
        for (word in listOf("p", "pr", "pra", "practice", "practice set 49", "practice set 499")) type(word)
        ui.waitUntil(20000) { count("15 results") == 1 }
        assertEquals(0, main.get())
    }
}
