package com.parvg.daylight

import android.app.Application
import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import com.parvg.daylight.alerts.*
import com.parvg.daylight.track.summary
import daylight.core.*
import daylight.store.*
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*

/** What a walkthrough of the whole app found on 29 Dec 2026. Now is Tuesday 15 Dec 2026, 10:29. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w411dp-h1200dp-mdpi")
class WalkthroughScreenTest : ScreenTest("2026-12-15T10:29:00Z") {
    private val day = "2026-12-15"
    private fun named(title: String) = planner.state.tasks.single { it.title == title && it.deletedAt == null }
    private fun block(time: String?, minutes: Int = 60, date: String = day) = WorkBlock(date = date, time = time, durationMin = minutes)
    private fun type(text: String) = ui.onNodeWithTag("capture-title").performTextInput(text)

    // ---- Add another

    private fun another(text: String) { type(text); tap("Add another") }

    @Test fun aDayTypedInOneTitleIsNotCarriedToTheNext() {
        show("today")
        ui.runOnIdle { planner.sheet("capture") }
        another("Dentist friday 5pm-6pm")
        another("Client call tomorrow 3-4pm")
        another("Buy milk")
        assertEquals(listOf("2026-12-18 17:00 60", "2026-12-16 15:00 60"), listOf("Dentist", "Client call").map { named(it).blocks.single().run { "$date $time $durationMin" } })
        assertTrue(named("Buy milk").run { blocks.isEmpty() && deadline == null })
    }

    @Test fun aChosenDayIsCarriedAndGivesWayToATypedOne() {
        show("today")
        ui.runOnIdle { planner.sheet("capture") }
        tap(WORK_ON_IT); tap("Tomorrow")
        another("Read paper")
        another("Lab 3-4pm")
        another("Client call friday 3-4pm")
        another("Notes")
        assertEquals(listOf("2026-12-16 11:00", "2026-12-16 15:00", "2026-12-18 15:00", "2026-12-16 null"),
            listOf("Read paper", "Lab", "Client call", "Notes").map { named(it).blocks.single().run { "$date $time" } })
    }

    @Test fun theOpenedDayIsCarriedWithoutItsHour() {
        ui.runOnUiThread { planner.selectedDate = java.time.LocalDate.parse("2026-12-17"); planner.selectedTime = "09:00"; planner.sheet("captureDate") }
        show("plan")
        another("Lab")
        another("Report")
        assertEquals(listOf("2026-12-17 09:00", "2026-12-17 null"), listOf("Lab", "Report").map { named(it).blocks.single().run { "$date $time" } })
    }

    // ---- Alerts that ring

    private fun alerts(status: AlertStatus) { DaylightAlerts.mutableState.value = status }
    @After fun forgetAlerts() = alerts(AlertStatus())

    @Test fun aRepeatWithLaterDatesOutsideTheQueueStillHasItsAlert() {
        val standup = save(CreateTask("Standup", block = block("11:00", 15), repeatRule = RepeatRule("daily", day)))
        val ring = named("Standup").alerts.single().id
        val beyond = mapOf(standup to listOf(ring))
        val row = AlarmRow("dl:$standup@$day/$ring", 0, true, 1)
        assertEquals(emptyMap<String, List<String>>(), silent(beyond, listOf(row)))
        assertEquals(beyond, silent(beyond, listOf(row.copy(key = "dl:other@$day/bell"))))
        alerts(AlertStatus(loaded = true, allowed = true, coverage = "2026-12-20", beyond = silent(beyond, listOf(row))))
        show("today")
        seen("Standup"); gone("Alerts off")
        ui.runOnIdle { planner.open("task/$standup") }; follow()
        reach(hasText("Alerts")); gone("Alerts scheduled through")
    }

    /** One that rang this morning is not off because next week's is still to be scheduled. */
    @Test fun onlyADateThatIsNotScheduledYetSaysItsAlertsAreOff() {
        val review = save(CreateTask("Review", block = block("09:00", 15), repeatRule = RepeatRule("daily", day)))
        val report = save(CreateTask("Report", block = block("14:00")))
        alerts(AlertStatus(loaded = true, allowed = true, coverage = day, beyond = mapOf(review to named("Review").alerts.map { it.id })))
        show("today")
        seen("Review"); gone("Alerts off")
        ui.runOnIdle { alerts(AlertStatus(loaded = true, allowed = true, coverage = "2026-12-14", beyond = mapOf(report to named("Report").alerts.map { it.id }))) }
        seen("Alerts off"); assertEquals(1, count("Alerts off"))
        ui.runOnIdle { alerts(AlertStatus(loaded = true, allowed = false)) }
        ui.waitUntil(8000L) { count("Alerts off") == 2 }
        ui.runOnIdle { alerts(AlertStatus(loaded = true, allowed = true, blocked = setOf("task"))) }
        ui.waitForIdle(); assertEquals(2, count("Alerts off"))
    }

    // ---- Plan and the day

    @Test fun planMovesToTheNewDayButKeepsADayAhead() {
        fun midnight(to: String) = ui.runOnIdle { now = java.time.ZonedDateTime.parse(to + "T08:00:00Z"); planner.refresh() }
        shell()
        assertEquals(day, planner.selectedDate.toString())
        midnight("2026-12-16")
        assertEquals("2026-12-16", planner.selectedDate.toString())
        ui.runOnIdle { planner.selectedDate = java.time.LocalDate.parse("2026-12-18") }
        midnight("2026-12-17")
        assertEquals("2026-12-18", planner.selectedDate.toString())
        midnight("2026-12-19")
        assertEquals("2026-12-19", planner.selectedDate.toString())
        // A day that was looked up stays while the day is the same.
        ui.runOnIdle { planner.selectedDate = java.time.LocalDate.parse("2026-12-01"); planner.refresh() }
        assertEquals("2026-12-01", planner.selectedDate.toString())
    }

    @Test fun thePlanTabOnPlanGoesToToday() {
        shell()
        val tab = ui.onNodeWithTag("tab-plan")
        tab.performClick(); ui.waitForIdle()
        ui.runOnIdle { planner.selectedDate = java.time.LocalDate.parse("2026-12-24") }
        ui.onNodeWithTag("tab-today").performClick(); ui.waitForIdle()
        tab.performClick(); ui.waitForIdle()
        assertEquals("2026-12-24", planner.selectedDate.toString())
        tab.performClick(); ui.waitForIdle()
        assertEquals(day, planner.selectedDate.toString())
    }

    // ---- Selecting

    private fun bulk(name: String) = find(hasText(name) and hasClickAction() and hasAnyAncestor(hasTestTag("bulk-bar")))

    @Test fun selectStartsWithNothingTicked() {
        val hostel = save(CreateList("Hostel"))
        val ids = listOf("Buy milk", "Call mum").map { save(CreateTask(it)) } + listOf("Rent", "Mess bill").map { save(CreateTask(it, listId = hostel)) }
        shell()
        ui.onNodeWithTag("tab-inbox").performClick(); ui.waitForIdle()
        tap("Select")
        seen("0 selected")
        assertTrue(planner.selection.isEmpty())
        for (name in listOf("File", "Deadline", WORK_ON_IT, "Complete", "Tag", "Priority", "Delete")) bulk(name).assertIsNotEnabled()
        press("Select Buy milk")
        seen("1 selected"); bulk("Delete").assertIsEnabled()
        // Taking the last tick back does not end it; Done and Back do.
        press("Deselect Buy milk")
        seen("0 selected")
        find(hasText("Done") and hasClickAction()).performClick(); ui.waitForIdle()
        gone("selected"); assertFalse(planner.selecting)
        tap("Select")
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }; ui.waitForIdle()
        assertFalse(planner.selecting); seen("Buy milk")
        ui.runOnIdle { planner.open("list/$hostel") }; ui.waitForIdle()
        tap("Select"); seen("0 selected")
        press("Select Rent"); press("Select Mess bill")
        bulk("Complete").performClick(); ui.waitForIdle()
        assertTrue(ids.drop(2).all { planner.item(it)!!.done })
        assertFalse(planner.selecting)
    }

    @Test fun everyBulkActionIsReadableWithoutScrolling() {
        save(CreateTask("Buy milk"))
        for (scale in listOf(1f, 2f)) {
            if (scale == 1f) shell() else { ui.runOnUiThread { planner.selection = emptySet() }; this.scale = scale }
            ui.onNodeWithTag("tab-inbox").performClick(); ui.waitForIdle()
            tap("Select")
            val bar = ui.onNodeWithTag("bulk-bar").fetchSemanticsNode().boundsInRoot
            for (name in listOf("File", "Deadline", WORK_ON_IT, "Complete", "Tag", "Priority", "Delete")) {
                val word = find(hasText(name) and hasAnyAncestor(hasTestTag("bulk-bar")), true)
                val at = word.fetchSemanticsNode()
                assertTrue("$name at $scale: ${at.boundsInRoot} in $bar", at.boundsInRoot.left >= bar.left && at.boundsInRoot.right <= bar.right)
                assertEquals("$name at $scale", at.size.width.toFloat(), at.boundsInRoot.width, 1f)
                val shown = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                word.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(shown) }
                assertTrue("$name at $scale", shown.single().lineCount <= if (scale == 1f) 1 else name.split(" ").size)
            }
        }
    }

    // ---- When the work is planned

    @Test fun rowsSayWhenWorkIsPlannedBeforeTheDeadline() {
        val sat = "2026-12-19"
        save(CreateTask("Essay", block = block("17:00", date = sat), deadline = Deadline("2026-12-20")))
        save(CreateTask("Gym", block = block("07:00"), repeatRule = RepeatRule("daily", day)))
        save(CreateTask("Call mum", repeatRule = RepeatRule("weekly", sat, weekdays = listOf(7))))
        save(CreateTask("Read", block = block(null, date = "2026-12-29")))
        val done = save(CreateTask("Laundry", block = block("09:00"))); done(done)
        val waits = save(CreateTask("Print", block = block("18:00", date = sat))); save(AddDependency(named("Essay").id, waits))
        // Moved on this date only, so the row must not show the day of the rule.
        val plants = save(CreateTask("Plants", repeatRule = RepeatRule("weekly", sat, weekdays = listOf(7))))
        save(EditOccurrence(plants, "$plants@$sat", "postponed", start = Deadline("2026-12-21")))
        show("inbox")
        seen("Sat 5 PM"); seen("Due Sun 20 Dec")
        val time = find(hasText("Sat 5 PM"), true).fetchSemanticsNode().boundsInRoot
        val due = find(hasText("Due Sun 20 Dec", substring = true), true).fetchSemanticsNode().boundsInRoot
        assertTrue("the time comes first, on the same line", time.right <= due.left && kotlin.math.abs(time.top - due.top) < 2)
        // This morning's gym is still to be done.
        seen("Today 7 AM")
        assertEquals(1, ui.onAllNodesWithText("Sat", useUnmergedTree = true).fetchSemanticsNodes().size)
        find(hasText("Mon"), true); seen("Tue 29 Dec")
        seen("Blocked by Essay · Sat 6 PM")
        assertEquals(0, count("9 AM"))
        ui.runOnIdle { planner.open("search") }; follow()
        ui.onNode(hasSetTextAction()).performTextInput("essay")
        reach(hasText("Sat 5 PM"))
    }

    // ---- Catch up

    @Test fun catchUpSaysWhatIsLeftAndWhenTheDayIsFull() {
        store.saveCapacity(List(7) { 90 }.joinToString(",", "[", "]")).reply(); planner.refresh()
        save(CreateTask("Standup", block = block("09:00", 15, "2026-12-14"), repeatRule = RepeatRule("daily", "2026-12-14")))
        save(CreateTask("Client report", block = block("09:00", 90, "2026-12-14")))
        ui.runOnUiThread { planner.sheet("catchUp") }
        show("today")
        tap("Tomorrow")
        // Standup is there tomorrow anyway, and today's moved beside it. Yesterday's is still open.
        assertEquals("2 moved · That day is over by 30m · older misses remain", planner.notice)
        ui.runOnIdle { planner.undo(planner.message!!.change!!); planner.sheet("catchUp") }
        find(hasText("Standup") and isToggleable()).performClick()
        tap("Later today")
        assertEquals("1 moved · Today is over by 15m", planner.notice)
    }

    /** With much to catch up on, one tap clears the ticks, so a few can be chosen. */
    @Test fun catchUpCanStartFromNothing() {
        for (title in listOf("Essay", "Laundry", "Call the bank")) save(CreateTask(title, block = block("09:00", 15, "2026-12-14")))
        ui.runOnUiThread { planner.sheet("catchUp") }
        show("today")
        seen("3 selected")
        tap("Clear")
        seen("Nothing selected")
        find(hasText("Laundry") and isToggleable()).performClick()
        seen("1 selected")
        tap("Select all")
        seen("3 selected")
    }

    /** Without room to keep the buttons in view they come before the rows: after them, forty tasks would be scrolled past to move one. */
    @Test @Config(qualifiers = "en-rUS-w411dp-h560dp-mdpi")
    fun catchUpButtonsAreAtHandInASmallWindow() {
        repeat(14) { save(CreateTask("Loose $it", block = block("09:00", 15, "2026-12-14"))) }
        ui.runOnUiThread { planner.sheet("catchUp") }
        show("today")
        seen("14 selected")
        find(hasText("Tomorrow") and hasClickAction()).assertIsDisplayed()
    }

    // ---- Blocks are as long as their time

    /** Where the card of [title] ends, in hours of the timeline. An hour takes 64 dp, also where one with more to show is taller. */
    private fun ends(title: String): Float {
        val card = find(hasText(title) and hasClickAction() and hasAnyAncestor(hasTestTag("timeline"))).fetchSemanticsNode()
        val bottom = card.positionInRoot.y + card.size.height
        val rows = (8..17).associateWith { find(hasTestTag("hour-$it")).fetchSemanticsNode() }
        val (hour, row) = rows.entries.last { it.value.positionInRoot.y <= bottom }
        return hour + (bottom - row.positionInRoot.y) / 64
    }

    @Test fun aBlockBesideAnotherItemInItsHourIsDrawnToItsEnd() {
        save(CreateTask("Lecture", block = block("13:00", 90)))
        save(CreateTask("Pay rent", deadline = Deadline(day, "13:00")))
        show("today")
        // The card keeps 2 dp free around itself.
        assertEquals(14.5f, ends("Lecture"), .06f)
        save(CreateTask("Call", block = block("13:15", 15)))
        ui.waitForIdle()
        assertEquals(14.5f, ends("Lecture"), .06f)
    }

    @Test fun twoBlocksSideBySideAreBothDrawnToTheirEnds() {
        save(CreateTask("Lecture", block = block("13:00", 150)))
        save(CreateTask("A call with a long name that takes more than one line", block = block("13:45", 45)))
        show("today")
        assertEquals(15.5f, ends("Lecture"), .06f)
        assertTrue(ends("A call with a long name that takes more than one line") >= 14.4f)
    }

    /** At 2 PM something begins at the half hour, so the half before it is not free either. */
    @Test fun aBlockReachesIntoTheNextHourUntilItsFirstItem() {
        save(CreateTask("Lecture", block = block("13:00", 90)))
        save(CreateTask("Lab", block = block("14:45", 15)))
        show("today")
        assertEquals(14.5f, ends("Lecture"), .06f)
    }

    // ---- Folded steps

    @Test fun foldedStepsStayFoldedOnEveryPageAndAfterARestart() {
        val hostel = save(CreateList("Hostel"))
        save(CreateTask("Pack", listId = hostel, steps = listOf("Clothes", "Books")))
        show("list/$hostel")
        press("Hide steps of Pack"); gone("Clothes")
        val before = store.exportBackup(false, "test")
        ui.runOnIdle { planner.open("lists") }; follow()
        ui.runOnIdle { planner.open("list/$hostel") }; follow()
        seen("Pack"); gone("Clothes")
        restart(); pages += "list/$hostel"; ui.waitForIdle()
        seen("Pack"); gone("Clothes")
        assertEquals(before, store.exportBackup(false, "test"))
        press("Show steps of Pack"); seen("Clothes")
    }

    @Test fun aProjectOpensWhereItWasLeftAlsoAfterARestart() {
        unlock()
        val hostel = save(CreateList("Private", isPrivate = true))
        val task = save(CreateTask("Move out", listId = hostel))
        val pack = save(CreateTask("Pack", parentId = task, listId = hostel))
        save(CreateTask("Clothes", parentId = pack, listId = hostel))
        show("project/$task")
        reach(hasText("Clothes"))
        tap("Collapse all"); gone("Clothes")
        restart(); unlock(); pages += "project/$task"; ui.waitForIdle()
        reach(hasText("Pack")); gone("Clothes")
    }

    // ---- Pages that open and close

    @Test fun undoOfAnAddedTemplateLeavesItsPages() {
        shell()
        ui.runOnIdle { planner.open("templates") }
        ui.waitForIdle()
        val reply = store.addFromTemplate(codec.encodeToString(TemplateUse("placement-preparation", start = day, key = java.util.UUID.randomUUID().toString()))).reply()
        val id = reply.getValue("id").jsonPrimitive.content
        ui.runOnIdle { planner.refresh(); planner.open("task/$id") }
        find(hasText("Open project"), true)
        ui.runOnIdle { planner.open("project/$id") }
        reach(hasText("Add step"))
        assertEquals("project/$id", planner.route)
        ui.runOnIdle { planner.undo(reply.getValue("change").jsonPrimitive.long) }
        ui.waitForIdle()
        gone("This task is no longer available.")
        assertEquals("templates", planner.route)
        assertEquals("Undone", planner.notice)
    }

    @Test fun undoElsewhereStaysOnThePage() {
        val kept = save(CreateTask("Buy milk"))
        shell()
        ui.runOnIdle { planner.open("task/$kept") }; ui.waitForIdle()
        ui.runOnIdle { planner.send(EditTask(kept, priority = "high"), "Priority changed") }
        ui.runOnIdle { planner.undo(planner.message!!.change!!) }; ui.waitForIdle()
        assertEquals("task/$kept", planner.route)
    }

    @Test fun aQuickDoubleTapOpensAPageOnce() {
        val id = save(CreateTask("Water plants", repeatRule = RepeatRule("daily", day)))
        shell()
        ui.onNodeWithTag("tab-inbox").performClick(); ui.waitForIdle()
        ui.runOnUiThread { planner.nextId = "$id@2026-12-16"; planner.open("task/$id"); planner.open("task/$id") }
        ui.waitForIdle(); seen("Occurrence · Tomorrow")
        // The same task on another date changes what the page shows.
        ui.runOnUiThread { planner.nextId = "$id@2026-12-18"; planner.open("task/$id") }
        ui.waitForIdle(); seen("Occurrence · Fri")
        ui.runOnIdle { planner.back() }; ui.waitForIdle()
        assertEquals("inbox", planner.route)
    }

    // ---- Goals and progress tell the truth

    @Test fun deadlinesStillToComeAreNotCalledNone() {
        save(CreateTask("Report", deadline = Deadline("2026-12-18"))); done(save(CreateTask("Buy milk")))
        store.saveGoal(codec.encodeToString(GoalInput(metric = "deadlines", target = 90.0, period = "week"))).reply()
        planner.refresh()
        show("progress")
        reach(hasText("No deadlines have passed yet this week"))
        ui.runOnIdle { planner.open("goals") }; follow()
        reach(hasText("No deadlines have passed yet this week"))
    }

    @Test fun aGoalSaysWhatItCounts() {
        val said = mapOf("finish" to "A step counts only when it has a date of its own.", "deadlines" to "Only tasks with a deadline count, once it is met or has passed.",
            "planned" to "Only work with a time counts.")
        val ids = said.keys.associateWith { store.saveGoal(codec.encodeToString(GoalInput(metric = it, target = 5.0, period = "week"))).id() }
        planner.refresh()
        show("goals")
        for ((metric, words) in said) for (page in listOf("goal", "editGoal")) {
            ui.runOnIdle { planner.open("$page/${ids[metric]}") }; follow()
            reach(hasText(words))
        }
    }

    @Test fun aWeekdayTypedOnAnotherDayShowsItsOwnFirstDate() {
        fun sheet(text: String, opened: String, shown: String, vararg saved: String) {
            planner.selectedDate = java.time.LocalDate.parse(opened)
            ui.runOnUiThread { planner.sheet("captureDate") }; ui.waitForIdle()
            type(text)
            find(hasText(shown, substring = true), true)
            tap("Add another")
            val made = planner.state.tasks.last()
            assertEquals(saved.toList(), planner.schedule(planner.today, planner.today.plusDays(14)).days.flatMap { it.events }.filter { it.taskId == made.id }.map { it.start.date })
            ui.runOnUiThread { planner.dismiss() }; ui.waitForIdle()
        }
        show("plan")
        sheet("DBMS lecture every fri 9am for 1h", day, "Fri 18 Dec 9 AM · 1h", "2026-12-18", "2026-12-25")
        sheet("Gym every fri", "2026-12-17", "Fri 18 Dec", "2026-12-18", "2026-12-25")
    }

    // ---- Smaller things

    @Test fun unsavedCapacityIsAskedAboutBeforeItIsLost() {
        shell()
        ui.runOnIdle { planner.open("capacity") }; ui.waitForIdle()
        val boxes = hasSetTextAction() and hasText("360")
        reach(boxes)
        ui.onAllNodes(boxes).onFirst().performTextReplacement("90"); ui.waitForIdle()
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }; ui.waitForIdle()
        seen("Discard changes?"); tap("Cancel")
        assertEquals("capacity", planner.route)
        press("Back"); seen("Discard changes?"); tap("Discard")
        assertEquals("today", planner.route)
        // Nothing was changed, so nothing is asked.
        ui.runOnIdle { planner.open("capacity") }; ui.waitForIdle()
        press("Back"); gone("Discard changes?")
        assertEquals("today", planner.route)
    }

    @Test fun nameDialogsAreReadyToTypeIn() {
        val hostel = save(CreateList("Hostel")); val task = save(CreateTask("Pack", listId = hostel))
        val name = save(CreateTask("Rent"))
        show("inbox")
        ui.runOnIdle { planner.selection = setOf(name); planner.sheet("move") }
        reach(hasText("New list")).performClick()
        ui.waitForIdle()
        find(hasSetTextAction() and hasText("Name")).assertIsFocused()
        tap("Cancel")
        ui.runOnIdle { planner.dismiss(); planner.selection = emptySet(); planner.sheet("newList") }
        find(hasSetTextAction() and hasContentDescription("List name")).assertIsFocused()
        seen("Colour")
        assertTrue(task.isNotEmpty())
    }

    @Test fun aRenameStartsAfterTheOldName() {
        ui.setContent { DaylightTheme("light") { Prompt("Range name", "Exam", close = {}) {} } }
        ui.waitForIdle()
        val field = find(hasSetTextAction())
        field.assertIsFocused()
        assertEquals(androidx.compose.ui.text.TextRange(4), field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
    }

    @Test fun everyTrackerIconHasAName() {
        assertEquals(com.parvg.daylight.track.glyphs.keys, com.parvg.daylight.track.glyphNames.keys)
        ui.runOnUiThread { planner.sheet("trackNew") }
        show("track")
        reach(hasText("Water")).performClick()
        tap("Continue")
        reach(hasContentDescription("Exercise"))
        assertEquals(0, ui.onAllNodesWithContentDescription("figure.run", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    private fun weeksStartOnMonday() {
        fun left(n: Int) = find(hasText("December $n, 2026", substring = true) and hasClickAction()).fetchSemanticsNode().boundsInRoot.left
        assertTrue("Sunday 13 is in the last column", left(7) < left(13) && left(7) == left(14))
    }
    @Test fun aRangeInPlanStartsItsWeeksOnTheChosenDay() { show("plan"); tap("Custom"); tap("15 – 28 Dec"); weeksStartOnMonday() }
    @Test fun theDatesOfASearchStartTheirWeeksOnTheChosenDay() { show("search"); tap("Date ▾"); tap("Choose dates…"); weeksStartOnMonday() }

    @Test fun aCountWithoutAUnitNamesItselfFirst() {
        val tracker = Tracker(name = "Practice", fields = listOf(TrackField("n", "Problems", "count"), TrackField("m", "Pages", "count", unit = "pages")))
        assertEquals("Problems 1 · 2 pages", tracker.summary(planner, listOf(TrackValue("n", "1"), TrackValue("m", "2"))))
    }

    @Test fun theTaskPageSaysWaitsOnAndHowLongIsPlanned() {
        val id = save(CreateTask("Essay", block = block("17:00", 90)))
        val first = save(CreateTask("Outline")); save(AddDependency(first, id))
        show("task/$id")
        reach(hasText("Waits on 1")); reach(hasText("Waits on"))
        assertEquals(0, count("Blocked by"))
        reach(hasText("+ Add a task to wait on")); reach(hasText("+ Add a task this blocks"))
        reach(hasText("1h 30m planned"))
        store.setEstimate(id, 60).reply(); planner.refresh(); ui.waitForIdle()
        reach(hasText("1h"))
        gone("1h 30m planned")
    }
}
