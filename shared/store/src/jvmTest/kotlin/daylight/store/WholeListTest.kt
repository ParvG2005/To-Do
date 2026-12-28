package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.test.*

/** "Move everything in X except Y": the model must see every task the request covers, or the app must say it can't. */
class WholeListTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally { driver.close() }
    }

    private fun shown(input: String) = codec.parseToJsonElement(input).jsonObject.getValue("context").jsonObject["tasks"]
        ?.jsonArray.orEmpty().map { it.jsonObject.getValue("title").jsonPrimitive.content }
    private fun Rig.titles(request: String) = shown(store.assistantContext(request))
    /** About 0.55 tokens per character, as in the fit tests. */
    private fun tokens(messages: String) = (messages.length * 0.55).toInt()
    private fun Rig.prompt(request: String) = store.assistantModelMessages(request, store.assistantModel.responseTokens, ::tokens)
    private fun promptTitles(messages: String) =
        shown(codec.parseToJsonElement(messages).jsonArray[1].jsonObject.getValue("content").jsonPrimitive.content)

    private val chores = listOf("Write essay on Wohnen", "Learn 40 new words", "Book the exam slot", "Return grammar book",
        "Fix the headphones", "Print worksheets", "Pay course fee", "Email Frau Keller")

    private fun Rig.course(count: Int = chores.size): String {
        val list = run(CreateList("Deutsch B1"))
        for (i in 0 until count) run(CreateTask(chores.getOrElse(i) { "Unit ${it + 1} workbook" }, listId = list))
        run(CreateTask("Sprachtandem at library", listId = list))
        val other = run(CreateList("Home"))
        run(CreateTask("Clean the kitchen", listId = other))
        return list
    }

    @Test fun everythingExceptANamedTaskShowsTheOthers() = scenario {
        course()
        for (request in listOf(
            "move everything in Deutsch B1 to 7 Jan, except Sprachtandem at library, still going for that this week",
            "Deutsch B1 ka sab Saturday pe daal do except Sprachtandem at library, woh theek hai",
            "Can you move all of Deutsch B1 to Friday but not Sprachtandem at library",
            "complete everything in Deutsch B1 except Sprachtandem at library")) {
            assertEquals((chores + "Sprachtandem at library").toSet(), titles(request).toSet(), request)
        }
    }

    @Test fun theWholeListCanBeMovedAndTheExceptionStaysPut() = scenario {
        val list = course()
        val request = "move everything in Deutsch B1 to 7 Jan, except Sprachtandem at library"
        store.assistantModel = AssistantModel.LARGE
        assertNotEquals("[]", prompt(request))
        val tasks = snapshot().tasks.filter { it.listId == list }
        val keep = tasks.single { it.title == "Sprachtandem at library" }.id
        val others = tasks.map { it.id } - keep
        fun answer(ids: List<String>) = codec.encodeToString(AssistantAnswer("propose",
            listOf(ScheduleTasks(ids, Deadline("2027-01-07")).assistantCall()), false, ""))
        fun outcome(ids: List<String>) = codec.decodeFromString<AssistantPreview>(store.assistantModelPreview(request, answer(ids), 5)).outcome
        assertEquals("propose", outcome(others))
        assertEquals("clarify", outcome(others + keep))
    }

    @Test fun aListLongerThanTheUsualCandidatesIsShownInFull() = scenario {
        course(30)
        store.assistantModel = AssistantModel.LARGE
        val shown = promptTitles(prompt("move everything in Deutsch B1 to 7 Jan, except Sprachtandem at library"))
        assertEquals(31, shown.size)
    }

    @Test fun aListThatCannotFitIsNeverShownInPart() = scenario {
        course(60)
        val request = "move everything in Deutsch B1 to 7 Jan"
        assertEquals("[]", prompt(request)) // The small model can't read 61 tasks, and must not move the first few.
        assertTrue("list" in store.assistantTooLong(request))
        assertEquals(store.assistantModel.tooLong, store.assistantTooLong("Add milk"))
    }

    @Test fun finishedTasksComeInOnlyWhenAskedFor() = scenario {
        val list = course()
        val done = snapshot().tasks.filter { it.listId == list }.filter { it.title in chores.take(3) }.map { it.id }
        run(CompleteTasks(done, true))
        val move = titles("move everything in Deutsch B1 to 7 Jan, except Sprachtandem at library")
        assertEquals((chores.drop(3) + "Sprachtandem at library").toSet(), move.toSet())
        for (request in listOf("Clear out everything I've already finished in Deutsch B1", "reopen everything in Deutsch B1"))
            assertTrue(titles(request).containsAll(chores.take(3)), request)
        assertTrue(titles("mark everything in Deutsch B1 completed").containsAll(chores.drop(3)))
    }

    @Test fun aReplyToAQuestionStillCoversTheWholeList() = scenario {
        course()
        store.assistantModelPreview("move everything in Deutsch B1", codec.encodeToString(
            AssistantAnswer("clarify", emptyList(), false, "Which day should I move them to?")), 5)
        assertTrue(titles("7 Jan").containsAll(chores))
    }

    @Test fun ordinaryRequestsAreNotWidened() = scenario {
        course(30)
        assertEquals(listOf("Pay course fee"), titles("move Pay course fee in Deutsch B1 to Friday"))
        assertEquals(listOf("Pay course fee"), titles("block all day Friday for Pay course fee in Deutsch B1"))
        assertTrue(titles("add buy all purpose flour to Deutsch B1").size <= 12)
        assertTrue(titles("what is everything pending in Deutsch B1").size <= 12)
    }

    @Test fun movingAWholeListCarriesNoHistoryOrLookAlikeTracker() = scenario {
        course()
        run(SetRepeat(snapshot().tasks.single { it.title == "Sprachtandem at library" }.id, RepeatRule("weekly", "2026-11-04", times = listOf("18:00"))))
        run(SaveTracker(Tracker(name = "Deutsch", fields = listOf(TrackField("duration", "Duration", "duration")))))
        val root = codec.parseToJsonElement(store.assistantContext(
            "move everything in Deutsch B1 to 7 Jan, except Sprachtandem at library, still going for that this week")).jsonObject
        assertTrue(root["observations"]?.jsonObject.orEmpty().keys.none { it in setOf("week", "review", "trackerHistory", "occurrenceHistory") }, root.toString())
        assertTrue(root.getValue("context").jsonObject["trackers"]?.jsonArray.isNullOrEmpty(), root.toString())
        // The tracker still comes in when it is asked for beside the list.
        assertTrue("Deutsch" in store.assistantContext("log 25 minutes in Deutsch"))
    }

    @Test fun aTightPromptDropsRemindersAndLaterDaysOfUnnamedTasksFirst() = scenario {
        val blocker = run(CreateTask("Ethics outline", deadline = Deadline("2026-12-19", "09:00"),
            alerts = listOf(Alert(anchor = "deadline", offsetMin = -60), Alert(anchor = "deadline", offsetMin = -120))))
        val child = run(CreateTask("Cut down to 250 words", prerequisiteIds = listOf(blocker), deadline = Deadline("2026-12-18", "09:00"),
            alerts = listOf(Alert(anchor = "deadline", offsetMin = -30))))
        val drill = run(CreateTask("Map drill", repeatRule = RepeatRule("daily", "2026-12-01", times = listOf("18:00"))))
        fun rows(input: String, key: String) = codec.parseToJsonElement(input).jsonObject.getValue("context").jsonObject[key]
            ?.jsonArray.orEmpty().map { it.jsonObject }
        val request = "why is Cut down to 250 words stuck? remind me 2 hours before it, and complete Map drill"
        val full = store.assistantContext(request)
        val fitted = AssistantFit.fit(full, request, 2)
        assertTrue(rows(full, "alerts").any { it.getValue("taskId").jsonPrimitive.content == blocker }, full)
        assertEquals(setOf(child, drill), rows(fitted, "alerts").mapTo(mutableSetOf()) { it.getValue("taskId").jsonPrimitive.content })
        assertTrue(rows(full, "occurrences").size > 2)
        assertEquals(rows(full, "occurrences").take(2), rows(fitted, "occurrences"))
        assertEquals(rows(full, "tasks").size, rows(fitted, "tasks").size)
    }

    /** Four planned tasks: each has a time block, a due date, two reminders and the block's own default one. */
    private fun Rig.planned(): String {
        val list = run(CreateList("Makkalu"))
        for ((i, title) in listOf("Pay school fee", "Buy drawing book", "Call class teacher", "Stitch uniform button").withIndex())
            run(CreateTask(title, listId = list, deadline = Deadline("2026-12-2${i + 1}", "18:00"),
                block = WorkBlock(date = "2026-12-2${i + 1}", time = "17:00", durationMin = 45),
                alerts = listOf(Alert(anchor = "deadline", offsetMin = -60), Alert(anchor = "deadline", offsetMin = -1440))))
        return list
    }
    /** The real tokenizer counts 0.28 to 0.32 tokens per character on these prompts; the estimate above is for longer ones. */
    private fun Rig.smallPrompt(request: String) =
        store.assistantModelMessages(request, store.assistantModel.responseTokens) { it.length / 3 }
    private fun rows(messages: String, key: String) = codec.parseToJsonElement(codec.parseToJsonElement(messages).jsonArray[1]
        .jsonObject.getValue("content").jsonPrimitive.content).jsonObject.getValue("context").jsonObject[key]?.jsonArray.orEmpty()

    @Test fun aShortListWithBlocksAndRemindersFitsTheSmallModel() = scenario {
        planned()
        for (request in listOf("move everything in Makkalu to friday", "delete everything in Makkalu",
            "Makkalu ka sab friday pe daal do", "mark everything in Makkalu done", "make everything in Makkalu high priority")) {
            val messages = smallPrompt(request)
            assertNotEquals("[]", messages, request)
            assertEquals(4, promptTitles(messages).size, request)
        }
    }

    @Test fun movingAShortPlannedListWorksFromTheTrimmedPrompt() = scenario {
        val list = planned()
        val request = "move everything in Makkalu to friday"
        assertNotEquals("[]", smallPrompt(request))
        val ids = snapshot().tasks.filter { it.listId == list }.map { it.id }
        val answer = codec.encodeToString(AssistantAnswer("propose",
            listOf(ScheduleTasks(ids, Deadline("2026-12-25")).assistantCall()), false, ""))
        assertEquals("propose", codec.decodeFromString<AssistantPreview>(store.assistantModelPreview(request, answer, 5)).outcome)
    }

    @Test fun aRequestAboutRemindersOrBlocksNeverLosesThem() = scenario {
        planned()
        fun kept(request: String, key: String): Int {
            val fitted = AssistantFit.fit(store.assistantContext(request), request, AssistantFit.MAX_LEVEL)
            return codec.parseToJsonElement(fitted).jsonObject.getValue("context").jsonObject[key]?.jsonArray.orEmpty().size
        }
        for (request in listOf("remove the reminders from everything in Makkalu", "Makkalu ke sab reminder hata do",
            "turn off notifications for everything in Makkalu")) {
            assertEquals(12, kept(request, "alerts"), request)
            assertEquals(0, kept(request, "blocks"), request)
        }
        for (request in listOf("delete the time blocks of everything in Makkalu", "push everything in Makkalu by an hour",
            "Makkalu ka sab ek ghanta aage karo")) {
            assertEquals(4, kept(request, "blocks"), request)
            assertEquals(0, kept(request, "alerts"), request)
        }
        // A task named on its own keeps its details, even next to the rest of its list.
        assertEquals(3, kept("reserve an hour for Pay school fee and move everything in Makkalu to friday", "alerts"))
    }

    @Test fun aPlannedListThatFitsKeepsEveryDetail() = scenario {
        planned()
        store.assistantModel = AssistantModel.LARGE
        val messages = prompt("move everything in Makkalu to friday")
        assertEquals(12, rows(messages, "alerts").size)
        assertEquals(4, rows(messages, "blocks").size)
    }
}
