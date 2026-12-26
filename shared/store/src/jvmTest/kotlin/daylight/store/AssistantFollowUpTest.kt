package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.json.*
import kotlin.test.*

/** A short reply ("the Braid Studio one", "make it 4 instead") names nothing by itself. What it refers to
 * must reach the model again, and the change must still pass when it is confirmed. */
class AssistantFollowUpTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).apply { store.assistantModel = AssistantModel.LARGE }.test() // Tuesday 15 December 2026, 10:00
        } finally { driver.close() }
    }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun Rig.rows(request: String, key: String) = Json.parseToJsonElement(store.assistantContext(request)).jsonObject
        .getValue("context").jsonObject[key]?.jsonArray.orEmpty().map { it.jsonObject }
    private fun Rig.titles(request: String) = rows(request, "tasks").map { it.text("title") }
    private fun Rig.trackers(request: String) = rows(request, "trackers").map { it.text("name") }
    private fun clarify(message: String) =
        """{"commands":[],"message":"$message","outcome":"clarify","requiresConfirmation":false}"""
    private fun propose(tool: String, arguments: String, confirm: Boolean = false) =
        """{"commands":[{"arguments":$arguments,"tool":"$tool"}],"message":"","outcome":"propose","requiresConfirmation":$confirm}"""
    private fun Rig.preview(request: String, response: String): String {
        store.assistantModelMessages(request, 192) { 1 } // The model's IDs come from the prompt it was shown.
        return store.assistantModelPreview(request, response, 5)
    }
    /** The short ID the model sees for [id]. */
    private fun Rig.shortId(request: String, id: String): String {
        store.assistantModelMessages(request, 192) { 1 }
        val ids = AssistantIds.of(store.assistantContext(request))
        return Regex("[0-9a-f]{10}").findAll(ids.prompt).map { it.value }.distinct().firstOrNull { ids.restore("\"$it\"") == "\"$id\"" } ?: id
    }
    private fun outcome(preview: String) = Json.parseToJsonElement(preview).jsonObject.text("outcome")
    private fun Rig.confirm(preview: String) = Json.parseToJsonElement(store.assistantApply(preview)).jsonObject.text("ok")
    private val Rig.starters get() = snapshot().tracking!!.starters

    private class Captions(val braid: String, val flyover: String, val decoy: String)
    private fun Rig.captions(): Captions {
        val studio = run(CreateList("Braid Studio"))
        val film = run(CreateList("Under the Flyover"))
        for (i in 1..14) run(CreateTask("Studio errand $i", listId = studio))
        val decoy = run(CreateTask("One frame every station", listId = film))
        return Captions(run(CreateTask("Check captions", listId = studio)), run(CreateTask("Check captions", listId = film)), decoy)
    }
    private val which = clarify("Do you mean the “Check captions” in Braid Studio or the one in Under the Flyover?")

    @Test fun aReplyToAQuestionSeesTheTasksItWasAbout() = scenario {
        captions()
        preview("mark check captions as done", which)
        val shown = titles("the braid studio one")
        assertEquals(listOf("Check captions", "Check captions"), shown)
        assertEquals(2, titles("braid studio").count { it == "Check captions" })
    }

    @Test fun theChosenTaskCanBeConfirmed() = scenario {
        val c = captions()
        preview("mark check captions as done", which)
        val reply = "the braid studio one"
        val card = preview(reply, propose("completeTasks", """{"done":true,"ids":["${shortId(reply, c.braid)}"]}"""))
        assertEquals("propose", outcome(card), card)
        assertEquals("true", confirm(card))
        assertTrue(task(c.braid).done)
        assertFalse(task(c.flyover).done)
    }

    @Test fun theSmallModelCanFollowUpToo() = scenario {
        store.assistantModel = AssistantModel.SMALL
        val c = captions()
        preview("mark check captions as done", which)
        val reply = "the braid studio one"
        val card = preview(reply, propose("completeTasks", """{"done":true,"ids":["${shortId(reply, c.braid)}"]}"""))
        assertEquals("true", confirm(card), card)
        assertTrue(task(c.braid).done)
    }

    @Test fun aReplyKeepsTheDeleteItAnswersButANewRequestDoesNot() = scenario {
        val c = captions()
        preview("delete check captions", which)
        val reply = "the braid studio one"
        val card = preview(reply, propose("deleteTasks", """{"ids":["${shortId(reply, c.braid)}"]}""", confirm = true))
        assertEquals("propose", outcome(card), card)
        store.assistantCancel(); store.assistantForget()

        preview("delete check captions", which)
        val other = "mark One frame every station done"
        val wrong = preview(other, propose("deleteTasks", """{"ids":["${shortId(other, c.decoy)}"]}""", confirm = true))
        assertEquals("clarify", outcome(wrong), wrong)
    }

    @Test fun aReplyStillProtectsWhatTheQuestionExcluded() = scenario {
        val c = captions()
        val keep = run(CreateTask("Buy tape"))
        preview("complete check captions except Buy tape", which)
        val reply = "the braid studio one"
        val card = preview(reply, propose("completeTasks", """{"done":true,"ids":["${shortId(reply, c.braid)}"]}"""))
        assertEquals("propose", outcome(card), card)
        val bad = store.assistantModelPreview(reply, propose("completeTasks", """{"done":true,"ids":["$keep"]}"""), 5)
        assertEquals("clarify", outcome(bad), bad)
    }

    @Test fun theListNamedLastWins() = scenario {
        val c = captions()
        preview("mark check captions in Braid Studio as done", which)
        val reply = "no, the Under the Flyover one"
        val old = preview(reply, propose("completeTasks", """{"done":true,"ids":["${shortId(reply, c.braid)}"]}"""))
        assertEquals("clarify", outcome(old), old)
        store.assistantForget()
        preview("mark check captions in Braid Studio as done", which)
        val card = preview(reply, propose("completeTasks", """{"done":true,"ids":["${shortId(reply, c.flyover)}"]}"""))
        assertEquals("true", confirm(card), card)
        assertTrue(task(c.flyover).done)
        assertFalse(task(c.braid).done)
    }

    @Test fun anUnrelatedRequestDropsTheOpenQuestion() = scenario {
        captions()
        run(CreateTask("Buy stamps"))
        preview("mark check captions as done", which)
        assertEquals(listOf("Buy stamps"), titles("mark Buy stamps done"))
        assertFalse("Check captions" in titles("add call mum on friday"))
    }

    @Test fun aCorrectionSeesTheTaskOfAProposalStillOnScreen() = scenario {
        val id = run(CreateTask("Export vertical teaser"))
        run(CreateTask("Make thumbnail"))
        val first = "move export vertical teaser to tomorrow"
        preview(first, propose("scheduleTasks", """{"deadline":{"date":"2026-12-16"},"ids":["${shortId(first, id)}"]}"""))
        assertTrue("Export vertical teaser" in titles("make it friday instead"))
    }

    @Test fun aCorrectionSeesTheTrackerItWasAbout() = scenario {
        run(SaveTracker(starters.single { it.starterKind == "water" }))
        val water = snapshot().tracking!!.trackers.single().id
        val first = "log 2 glasses of water"
        preview(first, propose("logEntry", """{"trackerId":"${shortId(first, water)}","values":[{"fieldId":"amount","value":"2"}]}"""))
        val fix = "make it 4 instead"
        assertEquals(listOf("Water"), trackers(fix))
        val card = preview(fix, propose("logEntry", """{"trackerId":"${shortId(fix, water)}","values":[{"fieldId":"amount","value":"4"}]}"""))
        assertEquals("true", confirm(card), card)
        assertTrue(trackers("add buy milk on friday").isEmpty())
    }

    @Test fun trackersAreFoundByWhatPeopleSay() = scenario {
        for (kind in listOf("sleep", "water")) run(SaveTracker(starters.single { it.starterKind == kind }))
        assertEquals(listOf("Sleep"), trackers("i slept at 2 and woke up at 9"))
        assertEquals(listOf("Water"), trackers("do glass paani pi liya"))
        assertEquals(setOf("Sleep", "Water"), trackers("slept at 1 and had 2 glasses of water").toSet())
        assertTrue(trackers("wake me up at 7 tomorrow").isEmpty())
    }

    @Test fun aPrivateTrackerIsNeverFoundThisWay() = scenario {
        unlock(true)
        run(SaveTracker(starters.single { it.starterKind == "sleep" }.copy(isPrivate = true)))
        unlock(false)
        assertTrue(trackers("i slept at 2 and woke up at 9").isEmpty())
    }

    @Test fun overdueEditsSeeTheOverdueTasks() = scenario {
        val kit = run(CreateList("Invoices & kit"))
        for (i in 1..14) run(CreateTask("Kit invoice $i", listId = kit))
        run(CreateTask("Change labels", listId = kit, deadline = Deadline("2026-12-10")))
        run(CreateTask("Pizza money", deadline = Deadline("2026-12-11")))
        val shown = titles("move all my overdue invoices & kit tasks to next monday")
        assertEquals("Change labels", shown.first())
        assertTrue("Pizza money" in shown)
        assertFalse("Pizza money" in titles("add pay the overdue bill"))
    }
}
