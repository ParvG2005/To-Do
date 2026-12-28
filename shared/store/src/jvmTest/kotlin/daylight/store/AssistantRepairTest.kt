package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.json.*
import kotlin.test.*

/** A reply that says the right thing in a slightly wrong shape must still work, and one with a real gap must ask a
 * question the user can answer. */
class AssistantRepairTest {
    private fun scenario(model: AssistantModel = AssistantModel.LARGE, test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).apply { store.assistantModel = model }.test() // Tuesday 15 December 2026, 10:00
        } finally { driver.close() }
    }
    private fun call(tool: String, arguments: String) = AssistantCall(tool, Json.parseToJsonElement(arguments).jsonObject)
    private fun Rig.reply(request: String, vararg calls: AssistantCall): AssistantPreview {
        store.assistantForget() // Asked again in one conversation, a request would count as the answer to the question.
        store.assistantModelMessages(request, 192) { 1 }
        return codec.decodeFromString(store.assistantModelPreview(request,
            codec.encodeToString(AssistantAnswer.serializer(), AssistantAnswer("propose", calls.toList(), calls.any { it.tool.startsWith("delete") }, "")), 5))
    }
    private fun Rig.confirm(p: AssistantPreview) {
        assertEquals("propose", p.outcome, p.message)
        assertEquals("""{"ok":true}""", store.assistantApply(codec.encodeToString(AssistantPreview.serializer(), p)))
    }
    private fun Rig.asks(question: String, p: AssistantPreview) {
        assertEquals("clarify" to question, p.outcome to p.message)
        assertTrue(p.request.isNotEmpty(), "The question stays in the conversation")
    }
    private fun Rig.task(id: String) = State(store.readRows()).tasks.getValue(id)
    private fun Rig.entries() = State(store.readRows()).trackEntries.values.filter { it.deletedAt == null }
    private fun Rig.drill() = run(CreateTask("Map drill", repeatRule = RepeatRule("weekly", "2026-12-01", weekdays = listOf(3, 5), times = listOf("09:00"))))
    private val today = "@2026-12-15T09:00"
    private fun Rig.day(id: String) = State(store.readRows()).exceptions[id + today]?.status

    @Test fun tickingARepeatingTaskBesideAnotherPicksToday() = scenario {
        val drill = drill(); val legend = run(CreateTask("Fix legend"))
        val p = reply("did Fix legend and Map drill this morning, tick both", call("completeTasks", """{"done":true,"ids":["$legend","$drill"]}"""))
        assertEquals(2, p.cards.size)
        confirm(p)
        assertTrue(task(legend).done)
        assertEquals("done", day(drill))
    }

    @Test fun aSkippedDayCanStillBeDone() = scenario {
        val drill = drill()
        run(EditOccurrence(drill, drill + today, "skipped"))
        confirm(reply("did Map drill today after all, mark it done", call("completeTasks", """{"done":true,"ids":["$drill"]}""")))
        assertEquals("done", day(drill))
    }

    @Test fun theDayNamedIsTheOneTicked() = scenario {
        val drill = drill()
        confirm(reply("I finished Map drill on 10 December, mark it done", call("completeTasks", """{"done":true,"ids":["$drill"]}""")))
        assertEquals("done", State(store.readRows()).exceptions["$drill@2026-12-10T09:00"]?.status)
        assertNull(day(drill))
    }

    @Test fun whatIsAlreadyDoneIsLeftOut() = scenario {
        val a = run(CreateTask("Buy soap")); val b = run(CreateTask("Call bank"))
        run(CompleteTasks(listOf(a), true))
        val p = reply("tick Buy soap and Call bank, both done", call("completeTasks", """{"done":true,"ids":["$a","$b"]}"""))
        assertEquals(1, p.cards.size)
        confirm(p)
        assertTrue(task(b).done)
    }

    @Test fun twoTasksOfOneNameAreAskedAbout() = scenario {
        val godown = run(CreateList("Godown"))
        val a = run(CreateTask("Count cables")); val b = run(CreateTask("Count cables", listId = godown))
        val question = "Which “Count cables” do you mean: the one in Inbox or the one in Godown?"
        asks(question, reply("cables are counted, tick Count cables", call("completeTasks", """{"done":true,"ids":["$a","$b"]}""")))
        asks(question, reply("cables are counted, tick Count cables", call("completeTasks", """{"done":true,"ids":["$a"]}""")))
        // A finished task of the same name leaves only one to tick.
        run(CompleteTasks(listOf(b), true))
        confirm(reply("cables are counted, tick Count cables", call("completeTasks", """{"done":true,"ids":["$a"]}""")))
        assertTrue(task(a).done)
    }

    @Test fun anUnknownItemIsAskedAboutPlainly() = scenario {
        asks("I can’t find that one. What is it called in the app?", reply("tick that errand off, it is done", call("completeTasks", """{"done":true,"ids":["errand"]}""")))
        asks("I can’t find a task called “Gym”. Which task did you mean?", reply("gym done for today, tick it off", call("completeTasks", """{"done":true,"ids":["gym"]}""")))
    }

    @Test fun aReminderOnItsOwnDateIsSetForThatDate() = scenario {
        val lamp = run(CreateTask("Buy lamp", deadline = Deadline("2026-12-24")))
        confirm(reply("nudge me about Buy lamp on the 22nd, 10 in the morning",
            call("saveAlert", """{"id":"$lamp","alert":{"anchor":"deadline","date":"2026-12-22","time":"10:00","zone":"Asia/Kolkata"}}""")))
        val alert = task(lamp).alerts.single { !it.isDefault }
        assertEquals("none", alert.anchor)
        assertEquals(kotlinx.datetime.Instant.parse("2026-12-22T04:30:00Z").toEpochMilliseconds(), alert.epochMillis)
    }

    @Test fun aReminderWithNoTimeIsAskedAbout() = scenario {
        asks("When should I remind you about “Renew card”?", reply("set a reminder to renew my card", call("createTask", """{"title":"Renew card"}""")))
        confirm(reply("add renew card", call("createTask", """{"title":"Renew card"}""")))
        confirm(reply("remind me to renew card tomorrow", call("createTask", """{"title":"Renew card 2","deadline":{"date":"2026-12-16"}}""")))
    }

    @Test fun theHalfOfTheDaySaidWins() = scenario {
        val id = run(CreateTask("Meet Ravi"))
        fun at(request: String, time: String): String? {
            confirm(reply(request, call("scheduleTasks", """{"ids":["$id"],"deadline":{"date":"2026-12-18","time":"$time","zone":"Asia/Kolkata"}}""")))
            return task(id).deadline?.time
        }
        assertEquals("08:20", at("Meet Ravi ko 18 dec subah 8:20 pe karo", "20:20"))
        assertEquals("18:00", at("move Meet Ravi to 18 dec 6pm", "06:00"))
        assertEquals("17:00", at("move Meet Ravi to 18 dec at 5", "17:00"), "No half of the day was given, so nothing is changed")
        assertEquals("21:00", at("move Meet Ravi to 18 dec 21:00, not 9am", "21:00"), "A time the user typed stays")
    }

    private fun Rig.tracker(kind: String) = store.snapshot().let { codec.decodeFromString<Snapshot>(it) }.tracking!!.starters.first { it.starterKind == kind }
        .let { s -> val id = run(SaveTracker(s)); State(store.readRows()).trackers.getValue(id) }

    @Test fun logsReadTheUsersOwnWords() = scenario {
        val food = tracker("food")
        val meal = food.fields.first { it.type == "single" && it.required }
        val items = food.fields.first { it.type == "text" }
        confirm(reply("log lunch as curd rice in ${food.name}", call("logEntry",
            """{"trackerId":"${food.id}","values":[{"fieldId":"${items.id}","value":"curd rice"},{"fieldId":"${meal.id}","value":"Lunch"}]}""")))
        assertEquals(listOf("lunch"), entries().single().values.first { it.fieldId == meal.id }.choices)
        val bad = reply("log curd rice in ${food.name} after work", call("logEntry",
            """{"trackerId":"${food.id}","values":[{"fieldId":"${items.id}","value":"curd rice"},{"fieldId":"${meal.id}","choices":["after"]}]}"""))
        assertEquals("clarify", bad.outcome)
        assertTrue("Lunch" in bad.message && bad.request.isNotEmpty(), bad.message)
    }

    @Test fun theTypeNamedBesideTheAmountIsUsed() = scenario {
        val fitness = tracker("fitness")
        val type = fitness.fields.first { it.type == "single" && it.required }
        val duration = fitness.fields.first { it.type == "duration" }
        val log = call("logEntry", """{"trackerId":"${fitness.id}","values":[{"fieldId":"${duration.id}","value":"40"}]}""")
        confirm(reply("walk 40 min in ${fitness.name}", log))
        assertEquals(listOf("walk"), entries().single().values.first { it.fieldId == type.id }.choices)
        // The walk is another matter here, so the type is asked for.
        asks("I also need “${type.name}” to log this.", reply("log 40 min in ${fitness.name} and take the dog for a walk", log))
    }

    @Test fun sleepAsksForTheTimesBehindTheTotal() = scenario {
        val sleep = tracker("sleep")
        val total = sleep.fields.first { it.type == "derived" }
        val (bed, wake) = total.inputs
        val p = reply("only got 4 hrs, log it in ${sleep.name}", call("logEntry", """{"trackerId":"${sleep.id}","values":[{"fieldId":"${total.id}","value":"240"}]}"""))
        assertEquals("clarify", p.outcome)
        assertTrue("worked out from" in p.message && p.request.isNotEmpty(), p.message)
        // With both times given, the total is the app's to work out.
        confirm(reply("slept subah 8:20 se dopahar 2:10 tak, log it in ${sleep.name}", call("logEntry",
            """{"trackerId":"${sleep.id}","values":[{"fieldId":"$bed","value":"20:20"},{"fieldId":"$wake","value":"14:10"},{"fieldId":"${total.id}","value":"240"}]}""")))
        assertEquals("350", entries().single().value(total.id))
    }

    @Test fun aTotalForTwoNamedDaysIsGivenDayByDay() = scenario {
        val water = tracker("water")
        val amount = water.fields.first { it.type == "count" || it.type == "number" }
        for ((day, n) in listOf(14 to "4", 14 to "2", 15 to "3")) run(LogEntry(water.id, listOf(TrackValue(amount.id, n)),
            at = kotlinx.datetime.Instant.parse("2026-12-${day}T04:00:00Z").toEpochMilliseconds()))
        fun totals(request: String): JsonObject {
            val messages = Json.parseToJsonElement(store.assistantModelMessages(request, 192) { 1 }).jsonArray
            return Json.parseToJsonElement(messages[1].jsonObject.getValue("content").jsonPrimitive.content).jsonObject
                .getValue("observations").jsonObject.getValue("trackerTotals").jsonArray.single().jsonObject
        }
        assertEquals("""{"Mon 2026-12-14":6,"Tue 2026-12-15":3}""", totals("how many glasses of ${water.name} on monday and tuesday this week")["days"].toString())
        assertNull(totals("how many glasses of ${water.name} this week")["days"])
    }

    private fun Rig.deletes(request: String, vararg ids: String) =
        reply(request, call("deleteTasks", """{"ids":[${ids.joinToString(",") { "\"$it\"" }}]}""")).outcome == "propose"

    @Test fun deletingAListExceptOneTask() = scenario {
        val ghar = run(CreateList("Ghar")); val work = run(CreateList("Work"))
        val bill = run(CreateTask("Jio fiber bill", listId = ghar)); val soap = run(CreateTask("Buy soap", listId = ghar))
        val plumber = run(CreateTask("Call plumber", listId = ghar)); val deck = run(CreateTask("Send deck", listId = work))
        for (request in listOf(
            "Ghar ka sab delete kar do except jio fiber bill",
            "delete kar do Ghar ke sabhi items, but not Jio fiber bill",
            "Except for Jio fiber bill just clear all of Ghar",
            "Jio fiber bill rehne do, Ghar ka baaki sab delete",
            "i want all of Ghar removed, only keep jio fiber bill",
            "Ghar se saari cheezein hata dena, jio fiber bill ke alawa",
            "ok dont remove Jio fiber bill, remove everything else in Ghar",
        )) {
            assertTrue(deletes(request, soap, plumber), request)
            assertFalse(deletes(request, soap, bill), "$request: the one to keep")
            assertFalse(deletes(request, soap, deck), "$request: another list")
        }
    }

    @Test fun deletingNamedTasksButNotOneOfThem() = scenario {
        val a = run(CreateTask("Eb bill")); val b = run(CreateTask("Fitness certificate")); val c = run(CreateTask("Buy new tyre"))
        for (request in listOf(
            "delete karo eb bill, fitness certificate and buy new tyre, fitness certificate mat hatana",
            "delete eb bill, fitness certificate and buy new tyre. changed my mind about fitness certificate, keep it",
            "eb bill, buy new tyre aur fitness certificate hata do, par fitness certificate mat delete karna",
            "eb bill, fitness certificate and buy new tyre can be deleted, wait not fitness certificate",
            "i want eb bill, fitness certificate and buy new tyre removed, actually fitness certificate should stay thx",
        )) {
            assertTrue(deletes(request, a, c), request)
            assertFalse(deletes(request, a, b), request)
        }
    }

    @Test fun aStepToKeepIsNotDeletedWithItsParent() = scenario {
        val trip = run(CreateTask("Plan trip")); val pass = run(CreateTask("Renew passport", parentId = trip)); val soap = run(CreateTask("Buy soap"))
        assertFalse(deletes("Plan trip aur Buy soap delete kar do, Renew passport rehne do", trip, soap))
        assertTrue(deletes("Buy soap delete kar do, Renew passport rehne do", soap))
        assertFalse(task(pass).done)
    }

    /** When it is not certain which ones are to stay, nothing is deleted. */
    @Test fun anUnclearKeepDeletesNothing() = scenario {
        val ghar = run(CreateList("Ghar"))
        val (a, b, c, d) = listOf("Jio bill", "Buy soap", "Call plumber", "Fix fan").map { run(CreateTask(it, listId = ghar)) }
        for (request in listOf(
            "Except Jio bill, Buy soap and Call plumber clear all of Ghar",
            "Ghar ka sab delete karo, Jio bill aur Buy soap mat hatana",
            "Ghar ka sab delete karo, Jio bill, Buy soap aur Call plumber mat hatana",
            "delete everything in Ghar except Jio bill, Buy soap and Call plumber",
            "delete everything in Ghar except Jio bill and Buy soap",
        )) {
            assertFalse(deletes(request, d, a), request)
            assertFalse(deletes(request, d, b), request)
        }
        assertFalse(deletes("don't delete anything in Ghar", c, d), "don't delete anything in Ghar")
        assertFalse(deletes("Ghar ka sab mat hatana", c, d), "Ghar ka sab mat hatana")
        assertFalse(deletes("don't delete Jio bill, Buy soap and Fix fan", b, d), "don't delete Jio bill, Buy soap and Fix fan")
        assertFalse(deletes("Ghar ka kuch delete mat karo, Jio bill rehne do", c, d), "Ghar ka kuch delete mat karo, Jio bill rehne do")
        assertFalse(deletes("move everything in Ghar to friday except Jio bill", c, d), "move everything in Ghar to friday except Jio bill")
    }

    @Test fun aStepCalledKeepTheReceiptIsNotAnException() = scenario {
        val card = run(CreateTask("Renew metro card")); val fan = run(CreateTask("Geyser repair")); val soap = run(CreateTask("Buy soap"))
        run(CompleteTasks(listOf(soap), true))
        confirm(reply("add order rice bag with steps check the list, keep the receipt. move Renew metro card to friday",
            call("createTask", """{"title":"Order rice bag","steps":["Check the list","Keep the receipt"]}"""),
            call("scheduleTasks", """{"ids":["$card"],"deadline":{"date":"2026-12-18"}}""")))
        confirm(reply("dont let anything else in, block 45 min today 2:15 pm for Geyser repair",
            call("scheduleBlocks", """{"ids":["$fan"],"block":{"date":"2026-12-15","time":"14:15","durationMin":45}}""")))
        confirm(reply("move Geyser repair to sunday and dont count Buy soap as done",
            call("scheduleTasks", """{"ids":["$fan"],"deadline":{"date":"2026-12-20"}}"""), call("completeTasks", """{"done":false,"ids":["$soap"]}""")))
        assertFalse(task(soap).done)
        assertEquals("clarify", reply("move all my tasks to friday, keep the gifts, Geyser repair",
            call("scheduleTasks", """{"ids":["$card","$fan"],"deadline":{"date":"2026-12-18"}}""")).outcome)
    }

    @Test fun aWrongAlreadyIsChecked() = scenario {
        val id = run(CreateTask("Meet mechanic", deadline = Deadline("2026-12-15", "15:00", "Asia/Kolkata")))
        store.assistantModelMessages("Meet mechanic ko aaj 5pm kar do", 192) { 1 }
        confirm(codec.decodeFromString(store.assistantModelPreview("Meet mechanic ko aaj 5pm kar do",
            """{"commands":[],"message":"That deadline already has this time.","outcome":"unchanged","requiresConfirmation":false}""", 5)))
        assertEquals("17:00", task(id).deadline?.time)
    }

    @Test fun theLastTrimKeepsWhatTheRequestNeeds() = scenario(AssistantModel.SMALL) {
        val list = run(CreateList("Showroom"))
        repeat(9) { run(CreateTask("Item $it", listId = list, deadline = if (it == 0) Deadline("2026-12-13") else null)) }
        fun tasks(request: String, level: Int) = Json.parseToJsonElement(AssistantFit.fit(store.assistantContext(request), request, level)).jsonObject
            .getValue("context").jsonObject.getValue("tasks").jsonArray.map { it.jsonObject }
        val request = "tick everything in Showroom except Item 3"
        val (full, bare) = tasks(request, 3) to tasks(request, 4)
        assertEquals(full.map { it["id"] }, bare.map { it["id"] })
        assertTrue(bare.count { "deadline" in it } == 1 && bare.none { "rank" in it }, bare.toString())
        assertTrue(tasks("move Item 3 to the top of Showroom", 4).all { "rank" in it }, "An order change needs the ranks")
    }
}
