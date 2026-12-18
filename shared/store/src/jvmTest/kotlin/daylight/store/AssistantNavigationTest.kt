package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.test.*

/** Read-only answers and screen navigation: the two reply kinds that change no data. */
class AssistantNavigationTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test() // 10:00 on Tuesday 15 December 2026, Kolkata
        } finally { driver.close() }
    }

    private fun String.preview() = codec.decodeFromString<AssistantPreview>(this)
    private fun reply(outcome: String, calls: List<AssistantCall>, message: String = "") =
        codec.encodeToString(AssistantAnswer(outcome, calls, false, message))
    private fun go(screen: String, id: String = "", period: String = "", date: String = "") =
        AssistantNavigation.call(screen, id, period, date)

    @Test fun answersReadBackWithoutChanges() = scenario {
        run(CreateTask("Lab record", deadline = Deadline("2026-12-15")))
        val request = "What's left for today?"
        val message = "One task is due today: Lab record."
        val answer = store.assistantModelPreview(request, reply("answer", emptyList(), message), 5).preview()
        assertEquals("answer", answer.outcome)
        assertEquals(message, answer.message)
        assertTrue(answer.cards.isEmpty() && answer.destination == null)
        // An answer never carries commands, and never comes back empty.
        val withCommand = reply("answer", listOf(CreateTask("x").assistantCall()), message)
        assertEquals("clarify", store.assistantModelPreview(request, withCommand, 5).preview().outcome)
        assertEquals("clarify", store.assistantModelPreview(request, reply("answer", emptyList(), " "), 5).preview().outcome)
        // Answers get the longer limit; other outcomes keep theirs.
        val long = "a".repeat(700)
        assertEquals(600, store.assistantModelPreview(request, reply("answer", emptyList(), long), 5).preview().message.length)
        assertEquals(300, store.assistantModelPreview(request, reply("clarify", emptyList(), long), 5).preview().message.length)
    }

    @Test fun navigationAloneOpensAScreenWithNoReview() = scenario {
        val raw = store.assistantModelPreview("Point me to today's tasks",
            reply("propose", listOf(go("plan", period = "day", date = "2026-12-15"))), 5).preview()
        assertEquals("navigate", raw.outcome)
        assertEquals(AssistantDestination("plan", period = "day", date = "2026-12-15"), raw.destination)
        assertTrue(raw.cards.isEmpty() && raw.token.isEmpty())
    }

    @Test fun navigationAfterChangesOpensOnceTheyApply() = scenario {
        val list = run(CreateList("Groceries"))
        val request = "Add milk to Groceries and open Groceries"
        val raw = store.assistantModelPreview(request,
            reply("propose", listOf(CreateTask("Milk", listId = list).assistantCall(), go("list", list))), 5)
        val preview = raw.preview()
        assertEquals("propose", preview.outcome)
        assertEquals(1, preview.cards.size)
        assertEquals(AssistantDestination("list", list), preview.destination)
        assertTrue(codec.parseToJsonElement(store.assistantApply(raw)).jsonObject.getValue("ok").jsonPrimitive.boolean)
    }

    @Test fun navigationIsCheckedLikeAnyCommand() = scenario {
        val list = run(CreateList("Groceries"))
        unlock(true)
        val hidden = run(CreateList("Diary", isPrivate = true))
        unlock(false)
        val task = run(CreateTask("Milk", listId = list))
        val request = "Open Groceries"
        fun outcome(vararg calls: AssistantCall) = store.assistantModelPreview(request, reply("propose", calls.toList()), 5).preview().outcome
        assertEquals("navigate", outcome(go("list", list)))
        // Only last, only once.
        assertEquals("clarify", outcome(go("list", list), CreateTask("Eggs", listId = list).assistantCall()))
        assertEquals("clarify", outcome(go("today"), go("list", list)))
        // Never a private, unseen, unknown or mistyped target.
        assertEquals("clarify", outcome(go("list", hidden)))
        assertEquals("clarify", outcome(go("list", task)))
        assertEquals("clarify", outcome(go("list", "no-such-list")))
        assertEquals("clarify", outcome(go("list")))
        assertEquals("clarify", outcome(go("today", list)))
        assertEquals("clarify", outcome(go("lock")))
        // Period and date only for Plan, and only real ones.
        assertEquals("clarify", outcome(go("today", period = "day")))
        assertEquals("clarify", outcome(go("plan", period = "year")))
        assertEquals("clarify", outcome(go("plan", period = "day", date = "2026-02-30")))
    }

    @Test fun theBuiltInParserOpensScreens() = scenario {
        val list = run(CreateList("Groceries"))
        fun destination(request: String) = store.assistantPreview(request).preview().also {
            assertEquals("navigate", it.outcome, request)
        }.destination
        assertEquals(AssistantDestination("plan", period = "day", date = "2026-12-15"), destination("Point me to today's tasks"))
        assertEquals(AssistantDestination("plan", period = "day", date = "2026-12-16"), destination("Show me tomorrow's plan"))
        assertEquals(AssistantDestination("plan", period = "week", date = "2026-12-15"), destination("Open this week"))
        assertEquals(AssistantDestination("settings"), destination("Take me to settings"))
        assertEquals(AssistantDestination("trash"), destination("open recently deleted"))
        assertEquals(AssistantDestination("track"), destination("Go to the track tab"))
        assertEquals(AssistantDestination("list", list), destination("Open my Groceries list"))
        // Not a screen: the request goes on to the normal parser.
        assertNotEquals("navigate", store.assistantPreview("Open a new task called call mom").preview().outcome)
    }

    @Test fun lookupsSeeTasksDueThenAndOverdue() = scenario {
        val today = run(CreateTask("Lab record", deadline = Deadline("2026-12-15")))
        val late = run(CreateTask("Viva prep", deadline = Deadline("2026-12-12")))
        val friday = run(CreateTask("Night-out form", deadline = Deadline("2026-12-18")))
        val done = run(CreateTask("Old essay", deadline = Deadline("2026-12-15")))
        run(CompleteTasks(listOf(done), true))
        fun context(request: String) = store.assistantContext(request)
        context("What's left for today?").let {
            assertTrue(today in it && late in it, it)
            assertFalse(friday in it || done in it, it)
        }
        context("aaj kya bacha hai").let { assertTrue(today in it && late in it, it) }
        context("What's due this week?").let { assertTrue(today in it && friday in it && late !in it, it) }
        context("Anything overdue?").let { assertTrue(late in it && today !in it, it) }
        // An edit that mentions a time does not pull in everything due then.
        context("Add buy chalk due today").let { assertFalse(today in it || late in it, it) }
    }
}
