package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.encodeToString
import kotlin.test.*

/** The model's own words are checked against the store before the user sees them: "which one?" must offer
 * choices the user can tell apart, and "already done" must be true. */
class AssistantReplyTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).apply { store.assistantModel = AssistantModel.LARGE }.test() // Tuesday 15 December 2026, 10:00
        } finally { driver.close() }
    }

    private fun Rig.reply(request: String, outcome: String, message: String): AssistantPreview {
        store.assistantModelMessages(request, 192) { 1 }
        return codec.decodeFromString(store.assistantModelPreview(request,
            codec.encodeToString(AssistantAnswer(outcome, emptyList(), false, message)), 5))
    }
    private fun Rig.asks(request: String, message: String) = reply(request, "clarify", message).also { assertEquals("clarify", it.outcome) }.message
    private fun Rig.claims(request: String, message: String) = reply(request, "unchanged", message)
    private fun Rig.confirm(p: AssistantPreview) = assertEquals("""{"ok":true}""", store.assistantApply(codec.encodeToString(p)))
    private fun at(date: String, time: String) = Deadline(date, time, "Asia/Kolkata")

    @Test fun tasksInDifferentListsAreToldApartByList() = scenario {
        val meera = run(CreateList("Meera's Martabaan"))
        run(CreateTask("Call the printer", listId = meera, deadline = Deadline("2026-12-13")))
        run(CreateTask("Call the printer", deadline = Deadline("2026-12-18")))
        val question = "Which “Call the printer” do you mean: the one in Meera's Martabaan or the one in Inbox?"
        for (vague in listOf("Which list is the task in?", "Which “Call the printer” do you mean: the one in Accounts or the one on your calendar?"))
            assertEquals(question, asks("called the printer, mark Call the printer done", vague))
    }

    @Test fun tasksInOneListAreToldApartByDate() = scenario {
        val notes = run(CreateList("Classes & notes"))
        for ((day, time) in listOf("2026-12-22" to "10:00", "2026-12-25" to "10:00", "2026-12-28" to "14:30"))
            run(CreateTask("End-sem exam", listId = notes, deadline = at(day, time)))
        assertEquals("Which “End-sem exam” do you mean: the one due Tue 22 Dec at 10 AM, the one due Fri 25 Dec at 10 AM or the one due Mon 28 Dec at 2:30 PM?",
            asks("move my end-sem exam to monday", "Which “End-sem exam” do you mean: the one in Classes & notes or the one in Inbox?"))
    }

    @Test fun aListAndADateAreUsedTogetherOnlyWhereNeeded() = scenario {
        val hostel = run(CreateList("B wing"))
        run(CreateTask("Laundry", listId = hostel))
        run(CreateTask("Laundry", listId = hostel, deadline = Deadline("2026-12-17")))
        run(CreateTask("Laundry"))
        val message = asks("Laundry ho gaya, tick it", "Which “Laundry” do you mean: the one in B wing or the one in your Inbox?")
        for (choice in listOf("the one in B wing with no date", "the one in B wing due Thu 17 Dec", "the one in Inbox"))
            assertTrue(choice in message, message)
    }

    @Test fun finishedStepsRepeatsAndIdenticalTasks() = scenario {
        val trip = run(CreateTask("Goa trip"))
        run(CreateTask("Pack", parentId = trip))
        run(CreateTask("Pack", repeatRule = RepeatRule("weekly", "2026-12-15")))
        run(CompleteTasks(listOf(run(CreateTask("Pack"))), true))
        val pack = asks("mark Pack done", "Which “Pack” do you mean?")
        assertTrue("under “Goa trip”" in pack && "in Inbox" in pack && pack.split("the one").size == 3, pack)
        repeat(2) { run(CreateTask("Buy soap")) }
        assertTrue("look the same" in asks("tick Buy soap", "Which “Buy soap” do you mean?"))
        repeat(7) { run(CreateTask("Call home", deadline = Deadline("2026-12-2$it"))) }
        assertTrue("one of the other 4?" in asks("tick Call home", "Which “Call home” do you mean?"))
    }

    @Test fun otherQuestionsKeepTheirWords() = scenario {
        run(CreateList("Home"))
        repeat(2) { run(CreateTask("Laundry", deadline = Deadline("2026-12-1${it + 7}"))) }
        for (message in listOf("Which list should I move “Laundry” to?", "What time should I use?", "I can’t find a list called “Office”. Which list should I use?"))
            assertEquals(message, asks("move Laundry to Office", message))
        run(CreateTask("Pay rent"))
        assertEquals("Which day do you mean?", asks("move Pay rent", "Which day do you mean?"))
    }

    @Test fun idsAreNeverShown() = scenario {
        val rent = run(CreateTask("Pay rent"))
        val home = run(CreateList("Home"))
        store.assistantModelMessages("is Pay rent in Home due", 192) { 1 }
        assertEquals("“Pay rent” is next. Also “Home”.", reply("is Pay rent in Home due", "answer", "$rent is next. Also “$home”.").message)
        assertEquals("Do you mean that item?", asks("move Pay rent", "Do you mean 0cffd23e-f29f-4ad2-9c85-560408a0eacb?"))
    }

    @Test fun aWrongAlreadyDueBecomesTheChangeAskedFor() = scenario {
        val torch = run(CreateTask("Charge torch", deadline = at("2026-12-16", "20:00")))
        val request = "move Charge torch to tomorrow 6 pm, I'll be leaving for nights by 8"
        val p = claims(request, "“Charge torch” is already due then.")
        assertEquals("propose", p.outcome, p.toString())
        confirm(p)
        assertEquals("18:00", task(torch).deadline?.time)
        assertEquals("unchanged", claims(request, "“Charge torch” is already due then.").outcome)
        assertEquals("unchanged", claims("move Charge torch to tomorrow", "That deadline is already set.").outcome)
        assertEquals("unchanged", claims("Charge torch ko kal shaam 6 baje kar do", "That deadline is already set.").outcome)
        // The app can't read this time, morning or evening, so it has no reason to doubt the reply.
        assertEquals("unchanged", claims("Charge torch ko 5 baje kar do", "That deadline is already set.").outcome)
        confirm(claims("Charge torch ko aaj 5pm kar do", "That deadline is already set."))
        assertEquals("2026-12-15" to "17:00", task(torch).deadline?.let { it.date to it.time })
        confirm(claims("Charge torch ko parso subah 9 baje kar do", "That deadline is already set."))
        assertEquals("2026-12-17" to "09:00", task(torch).deadline?.let { it.date to it.time })
    }

    @Test fun aTaskWithNoDateIsNeverAlreadyDue() = scenario {
        val passport = run(CreateTask("Renew passport"))
        val p = claims("Renew passport 5 baje tak kar do", "That deadline is already set.")
        assertEquals("clarify" to "“Renew passport” has no date yet. What should I change?", p.outcome to p.message)
        confirm(claims("Renew passport kal tak kar do", "That deadline is already set."))
        assertEquals("2026-12-16", task(passport).deadline?.date)
    }

    @Test fun wrongDoneAndPriorityClaimsBecomeProposals() = scenario {
        val book = run(CreateTask("Return library book"))
        assertEquals("propose", claims("mark Return library book done", "That task is already complete.").also { confirm(it) }.outcome)
        assertTrue(task(book).done)
        assertEquals("That task is already complete.", claims("mark Return library book done", "That task is already complete.").message)
        val permit = run(CreateTask("Permit renewal", priority = "low"))
        confirm(claims("Permit renewal is high priority now", "“Permit renewal” is already high priority."))
        assertEquals("high", task(permit).priority)
        assertEquals("unchanged", claims("Permit renewal is high priority now", "“Permit renewal” already has high priority.").outcome)
    }

    @Test fun oneOfSeveralThingsIsNotOfferedAlone() = scenario {
        run(CreateTask("Return library book"))
        run(CreateTask("Pay rent"))
        val p = claims("mark Return library book done and add milk", "“Return library book” is already complete.")
        assertEquals("clarify" to "“Return library book” is still open. What should I change?", p.outcome to p.message)
        // Two tasks named and neither quoted: which one the claim is about is unknown.
        assertEquals("unchanged", claims("mark Return library book, Pay rent done", "Those tasks are already complete.").outcome)
    }

    @Test fun settingsClaimsAreCheckedToo() = scenario {
        run(Settings(appearance = "light", firstWeekday = 1))
        confirm(claims("go dark please", "That theme is already selected."))
        assertEquals("dark", snapshot().settings.appearance)
        assertEquals("unchanged", claims("go dark please", "That theme is already selected.").outcome)
        confirm(claims("make the week start on Monday, the Sunday start confuses me", "The week already starts on Monday."))
        assertEquals(2, snapshot().settings.firstWeekday)
        assertEquals("unchanged", claims("make the week start on Monday", "The week already starts on Monday.").outcome)
    }

    @Test fun anExceptionStillHolds() = scenario {
        val rent = run(CreateTask("Pay rent"))
        val p = claims("tick everything except Pay rent", "“Pay rent” is already complete.")
        assertNotEquals("propose", p.outcome, p.toString())
        assertFalse(task(rent).done)
    }
}
