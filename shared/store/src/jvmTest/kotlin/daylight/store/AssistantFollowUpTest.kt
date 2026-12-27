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
    private fun Rig.observed(request: String, key: String) =
        Json.parseToJsonElement(store.assistantContext(request)).jsonObject["observations"]?.jsonObject?.get(key)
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

    private fun cards(preview: String) = Json.parseToJsonElement(preview).jsonObject.getValue("cards").jsonArray.map { it.jsonObject }
    private fun JsonObject.needsOk() = getValue("requiresConfirmation").jsonPrimitive.boolean

    @Test fun aWaitingTaskCanBeCompletedAnyway() = scenario {
        val cut = run(CreateTask("Final cut"))
        val captions = run(CreateTask("Check captions"))
        run(AddDependency(cut, captions))
        val request = "mark check captions done"
        val card = preview(request, propose("completeTasks", """{"done":true,"ids":["${shortId(request, captions)}"]}"""))
        assertEquals("propose", outcome(card), card)
        assertEquals("Complete anyway? Still open: Final cut", cards(card).single().text("meta"))
        assertTrue(Json.parseToJsonElement(card).jsonObject.needsOk())
        assertEquals("true", confirm(card))
        assertTrue(task(captions).done)
        assertFalse(task(cut).done)
    }

    @Test fun finishingBothAtOnceAsksNothing() = scenario {
        val cut = run(CreateTask("Final cut"))
        val captions = run(CreateTask("Check captions"))
        run(AddDependency(cut, captions))
        val request = "mark final cut and check captions done"
        val card = preview(request, propose("completeTasks",
            """{"done":true,"ids":["${shortId(request, captions)}","${shortId(request, cut)}"]}"""))
        assertFalse(Json.parseToJsonElement(card).jsonObject.needsOk(), card)
        assertEquals("true", confirm(card))
    }

    @Test fun aPrivateTaskItWaitsOnIsNotNamed() = scenario {
        unlock(true)
        val hidden = run(CreateList("Secret", isPrivate = true))
        val cut = run(CreateTask("Hidden errand", listId = hidden))
        val captions = run(CreateTask("Check captions"))
        run(AddDependency(cut, captions))
        unlock(false)
        val request = "mark check captions done"
        val card = preview(request, propose("completeTasks", """{"done":true,"ids":["${shortId(request, captions)}"]}"""))
        assertEquals("Complete anyway? Still open: 1 task", cards(card).single().text("meta"))
        assertFalse("Hidden" in card || "Secret" in card)
    }

    @Test fun aWaitingRepeatCanBeCompletedAnyway() = scenario {
        val cut = run(CreateTask("Final cut"))
        val gym = run(CreateTask("Weekly upload", repeatRule = RepeatRule("daily", "2026-12-15")))
        run(AddDependency(cut, gym))
        val request = "mark weekly upload done today"
        val id = shortId(request, gym)
        val card = preview(request, propose("completeTasks", """{"done":true,"ids":["$id"],"occurrenceId":"$id@2026-12-15"}"""))
        assertEquals("propose", outcome(card), card)
        assertEquals("Complete anyway? Still open: Final cut", cards(card).single().text("meta"))
        assertEquals("true", confirm(card), card)
    }

    @Test fun aTaskIsCompletedWithItsOpenSteps() = scenario {
        val rules = run(CreateTask("Sign off routing rules"))
        val step = run(CreateTask("Ask the vendor", parentId = rules))
        val request = "mark sign off routing rules done"
        val card = preview(request, propose("completeTasks", """{"done":true,"ids":["${shortId(request, rules)}"]}"""))
        assertEquals("propose", outcome(card), card)
        assertTrue(Json.parseToJsonElement(card).jsonObject.needsOk())
        assertEquals("true", confirm(card))
        assertTrue(task(step).done)
    }

    @Test fun anExistingLinkDoesNotBlockTheRest() = scenario {
        val approve = run(CreateTask("Get trip approved"))
        val book = run(CreateTask("Book return flight"))
        run(AddDependency(approve, book))
        val request = "get trip approved has to happen before book return flight, and make book return flight high priority"
        val a = shortId(request, approve); val b = shortId(request, book)
        val link = """{"arguments":{"from":"$a","to":"$b"},"tool":"addDependency"}"""
        val both = preview(request, """{"commands":[$link,{"arguments":{"id":"$b","priority":"high"},"tool":"editTask"}],""" +
            """"message":"","outcome":"propose","requiresConfirmation":false}""")
        assertEquals("propose", outcome(both), both)
        assertEquals(1, cards(both).size)
        assertEquals("true", confirm(both))
        assertEquals("high", task(book).priority)
        val again = preview(request, propose("addDependency", """{"from":"$a","to":"$b"}"""))
        assertEquals("unchanged", outcome(again), again)
    }

    @Test fun whatIsMissingIsSaidPlainly() = scenario {
        run(SaveTracker(starters.single { it.starterKind == "sleep" }))
        val sleep = snapshot().tracking!!.trackers.single().id
        val request = "log sleep from 2 am"
        val card = preview(request, propose("logEntry",
            """{"trackerId":"${shortId(request, sleep)}","values":[{"fieldId":"bed","value":"02:00"}]}"""))
        assertEquals("clarify", outcome(card))
        assertEquals("I also need “Wake time” to log this.", Json.parseToJsonElement(card).jsonObject.text("message"))
        assertEquals(listOf("Sleep"), trackers("woke up at 9"))
    }

    @Test fun aLinkThatCannotWorkSaysWhy() = scenario {
        val trip = run(CreateTask("Amma coming to stay"))
        val sheets = run(CreateTask("Find clean sheets", parentId = trip))
        val request = "find clean sheets has to be done before amma coming to stay"
        val card = preview(request, propose("addDependency", """{"from":"${shortId(request, sheets)}","to":"${shortId(request, trip)}"}"""))
        assertEquals("A task can’t wait on its own steps, or a step on its own task.", Json.parseToJsonElement(card).jsonObject.text("message"))
    }

    @Test fun aShortCorrectionSeesTheTaskItIsAbout() = scenario {
        for (i in 1..14) run(CreateTask("Errand $i"))
        val gym = run(CreateTask("Renew gym pass"))
        val first = "move Renew gym pass to Friday"
        for (reply in listOf("actually saturday", "no, 6pm", "sorry sunday", "saturday 11 am", "nahi saturday", "wait not friday, saturday", "tomorrow", "kal shaam 6 baje", "parso")) {
            store.assistantForget()
            preview(first, propose("scheduleTasks", """{"deadline":{"date":"2026-12-18"},"ids":["${shortId(first, gym)}"]}"""))
            assertEquals(listOf("Renew gym pass"), titles(reply), reply)
        }
        // A new request is not a correction, however short.
        for (reply in listOf("add milk tomorrow", "no more errands please, what's due today", "open settings")) {
            store.assistantForget()
            preview(first, propose("scheduleTasks", """{"deadline":{"date":"2026-12-18"},"ids":["${shortId(first, gym)}"]}"""))
            assertFalse("Renew gym pass" in titles(reply), reply)
        }
    }

    @Test fun aLookupSeesWhatIsDueThen() = scenario { // Tuesday 15 December 2026
        for ((title, day) in listOf("Pay rent" to 15, "Buy milk" to 16, "Fix bike" to 17, "Hike" to 19, "Call mum" to 20, "Gym fees" to 23, "Trek kit" to 27))
            run(CreateTask(title, deadline = Deadline("2026-12-$day")))
        assertEquals(listOf("Buy milk"), titles("kal kya due hai"))
        assertEquals(listOf("Buy milk"), titles("what do I have tomorrow, anything due"))
        assertEquals(listOf("Fix bike"), titles("parso kya kya karna hai"))
        assertEquals(listOf("Hike", "Call mum"), titles("anything due this weekend?"))
        assertEquals(listOf("Trek kit"), titles("what's planned next weekend"))
        assertEquals(listOf("Gym fees", "Trek kit"), titles("what's due next week"))
        assertEquals(listOf("Pay rent", "Buy milk", "Fix bike", "Hike", "Call mum"), titles("is hafte kya kya baaki hai"))
        assertFalse("Buy milk" in titles("kal kya karna tha"))
        assertEquals(emptyList(), titles("add wash the car this weekend"))
    }

    @Test fun aLookupCountsWhatIsDueEvenWhenItDoesNotFit() = scenario { // Tuesday 15 December 2026, 10:00
        val home = run(CreateList("Home"))
        for (i in 1..12) run(CreateTask("Old errand $i", listId = if (i <= 2) home else null, deadline = Deadline("2026-12-0${1 + i % 9}")))
        run(CreateTask("Call mum", deadline = Deadline("2026-12-16", "18:30")))
        run(CreateTask("Pay rent", deadline = Deadline("2026-12-16")))
        run(SetRepeat(run(CreateTask("Water plants")), RepeatRule("daily", startDate = "2026-12-01")))
        fun due(request: String, model: AssistantModel) = run {
            store.assistantModel = model
            Json.parseToJsonElement(Json.parseToJsonElement(store.assistantModelMessages(request, model.responseTokens) { it.length / 4 })
                .jsonArray.last().jsonObject.text("content")).jsonObject["observations"]?.jsonObject?.get("due")?.jsonObject
        }
        for (model in AssistantModel.entries) {
            val late = due("what's overdue?", model)!!.getValue("overdue").jsonObject
            assertEquals("12", late.text("count"))
            assertEquals(10, late.getValue("tasks").jsonArray.size)
            val kal = due("kal kya due hai", model)!!.getValue("open").jsonObject
            assertEquals("3", kal.text("count"))
            assertEquals(listOf("Call mum · 2026-12-16 18:30", "Pay rent · 2026-12-16", "Water plants · 2026-12-16"),
                kal.getValue("tasks").jsonArray.map { it.jsonPrimitive.content })
            assertEquals("1", due("anything due on 17 December", model)!!.getValue("open").jsonObject.text("count")) // Water plants
            assertEquals("2", due("what's overdue in Home", model)!!.getValue("overdue").jsonObject.text("count"))
            assertNull(due("when is Pay rent due", model))
            assertNull(due("add buy milk due tomorrow", model))
        }
    }

    @Test fun anyShortMessageAboutAProposalOnScreenKeepsItsTask() = scenario {
        val c = captions()
        val first = "mark one frame every station done"
        for (reply in listOf("wednesday better hai", "shukravaar kar do", "usko parso shift bhi karo", "make it friday")) {
            preview(first, propose("completeTasks", """{"done":true,"ids":["${shortId(first, c.decoy)}"]}"""))
            assertTrue(titles(reply).contains("One frame every station"), reply)
        }
        // Applied proposals are finished: an unrelated short message starts afresh.
        store.assistantForget()
        assertFalse(titles("wednesday better hai").contains("One frame every station"))
    }

    @Test fun aDateTellsSameNamedTasksApartInOneGo() = scenario { // Tuesday 15 December 2026
        val old = run(CreateTask("Pay rent", deadline = Deadline("2026-12-10")))
        val new = run(CreateTask("Pay rent", deadline = Deadline("2027-01-06")))
        fun outcome(request: String, id: String) = outcome(preview(request, propose("completeTasks", """{"done":true,"ids":["${shortId(request, id)}"]}""")))
        assertEquals("propose", outcome("tick pay rent, the one due 6 jan", new))
        assertEquals("clarify", outcome("tick pay rent, the one due 6 jan", old))
        assertEquals("propose", outcome("pay rent (10 dec wala) ho gaya", old))
        assertEquals("propose", outcome("the overdue pay rent is done", old))
        assertEquals("clarify", outcome("pay rent is done", new))
    }

    @Test fun hinglishDeletesNeedADeleteOfTheTaskItself() = scenario {
        val id = run(CreateTask("Pay rent"))
        fun delete(request: String) = outcome(preview(request, propose("deleteTasks", """{"ids":["${shortId(request, id)}"]}""", confirm = true)))
        for (request in listOf("pay rent hata do", "pay rent hatao yaar", "pay rent ab nahi chahiye, hata do", "pay rent mita do"))
            assertEquals("propose", delete(request), request)
        for (request in listOf("pay rent ka tick hata do", "pay rent se date hata do", "pay rent mat hatao", "pay rent ho gaya"))
            assertEquals("clarify", delete(request), request)
    }

    @Test fun aDateWithoutAYearIsTheNearestOne() = scenario { // Tuesday 15 December 2026
        run(CreateTask("Pay rent", deadline = Deadline("2027-01-06")))
        val due = observed("anything due on 6 jan", "due")!!.jsonObject
        assertEquals("2027-01-06", due.text("from"))
        assertEquals("1", due.getValue("open").jsonObject.text("count"))
        assertEquals("2026-11-20", observed("what's due on 20 nov", "due")!!.jsonObject.text("from"))
    }

    @Test fun dueAndOverdueShareTheRoomOfOneListInTheTightestPrompt() {
        fun fitted(open: Int, late: Int, level: Int): List<Int> {
            fun group(n: Int) = buildJsonObject {
                put("count", 30)
                putJsonArray("tasks") { repeat(n) { add("Errand $it · 2026-12-16") } }
            }
            val input = buildJsonObject {
                putJsonObject("context") { putJsonArray("tasks") {} }
                putJsonObject("observations") { putJsonObject("due") {
                    put("from", "2026-12-15"); put("to", "2026-12-21"); put("open", group(open)); put("overdue", group(late))
                } }
            }
            val due = Json.parseToJsonElement(AssistantFit.fit(input.toString(), "what's due this week and overdue", level))
                .jsonObject.getValue("observations").jsonObject.getValue("due").jsonObject
            assertEquals("2026-12-21", due.text("to"))
            return listOf("open", "overdue").map {
                assertEquals("30", due.getValue(it).jsonObject.text("count"))
                due.getValue(it).jsonObject.getValue("tasks").jsonArray.size
            }
        }
        assertEquals(listOf(10, 10), fitted(10, 10, 2))
        assertEquals(listOf(5, 5), fitted(10, 10, 3))
        assertEquals(listOf(2, 8), fitted(2, 10, 3))
        assertEquals(listOf(0, 10), fitted(0, 10, 3))
    }

    @Test fun trackerTotalsAreAddedUpByTheApp() = scenario { // Tuesday 15 December 2026, 10:00
        fun at(day: Int, hour: Int = 9) = Deadline("2026-12-" + "$day".padStart(2, '0'), "$hour:00".padStart(5, '0'), "Asia/Kolkata").resolved(kotlinx.datetime.TimeZone.of("Asia/Kolkata")).epochMillis
        run(SaveTracker(Tracker(name = "Café shifts", fields = listOf(TrackField("m", "Minutes", "duration", unit = "min")))))
        run(SaveTracker(Tracker(name = "Living costs", fields = listOf(TrackField("a", "Amount", "number"),
            TrackField("c", "Category", "single", required = false, options = listOf(TrackOption("f", "Food"), TrackOption("t", "Travel")))))))
        val (cafe, costs) = listOf("Café shifts", "Living costs").map { n -> snapshot().tracking!!.trackers.single { it.name == n }.id }
        for ((day, min) in listOf(14 to "75", 15 to "60", 8 to "300")) run(LogEntry(cafe, listOf(TrackValue("m", min)), at = at(day)))
        for ((amount, kind) in listOf("120.5" to "f", "40" to "f", "300" to "t"))
            run(LogEntry(costs, listOf(TrackValue("a", amount), TrackValue("c", choices = listOf(kind))), at = at(14)))
        fun totals(request: String) = Json.parseToJsonElement(store.assistantContext(request)).jsonObject["observations"]
            ?.jsonObject?.get("trackerTotals")?.jsonArray.orEmpty().map { it.jsonObject }
        fun field(row: JsonObject, name: String) = row.getValue(name).jsonObject
        store.execute("""{"op":"settings","firstWeekday":2}""")
        val week = totals("how many minutes of cafe shifts this week").single()
        assertEquals(listOf("135", "min", "2 h 15 min"), listOf("total", "unit", "said").map { field(week, "Minutes").text(it) })
        assertEquals(listOf("2026-12-14", "2026-12-15", "2", "2"), listOf("from", "to", "entries", "daysLogged").map { week.text(it) })
        assertEquals("60", field(totals("cafe shifts kitna hua aaj").single(), "Minutes").text("total"))
        assertEquals("300", field(totals("total cafe shifts last week").single(), "Minutes").text("total"))
        val food = totals("how much did I spend on food this week").single()
        assertEquals("Food" to "160.5", food.text("only") to field(food, "Amount").text("total"))
        assertEquals("460.5", field(totals("kitna kharcha hua is hafte").single(), "Amount").text("total"))
        assertEquals("0", totals("how much did I spend on travel today").single().text("entries"))
        assertEquals(emptyList(), totals("log 30 min cafe shifts"))
    }

    @Test fun aLogFindsItsTrackerByWhatHappened() = scenario {
        for (kind in listOf("sleep", "water", "fitness", "reading", "meditation"))
            run(SaveTracker(starters.single { it.starterKind == kind }))
        run(SaveTracker(starters.single { it.starterKind == "food" }.copy(name = "Meals")))
        run(SaveTracker(starters.single { it.starterKind == "spending" }.copy(name = "Living costs")))
        run(SaveTracker(Tracker(name = "Prep", fields = listOf(TrackField("m", "Minutes", "duration", unit = "min"),
            TrackField("t", "Topic", "single", options = listOf(TrackOption("a", "Aptitude"), TrackOption("o", "Other")))))))
        fun found(request: String) = Json.parseToJsonElement(store.assistantContext(request)).jsonObject.getValue("context")
            .jsonObject["trackers"]?.jsonArray.orEmpty().map { it.jsonObject.text("name") }.toSet()
        assertEquals(setOf("Living costs"), found("spent 240 on food"))
        assertEquals(setOf("Living costs"), found("kharcha 120 khana"))
        assertEquals(setOf("Living costs", "Water"), found("log 3 glasses of water and spent €12.50 on auto"))
        assertEquals(setOf("Prep"), found("did 45 min of aptitude"))
        assertEquals(setOf("Meals"), found("had idli for breakfast"))
        assertEquals(setOf("Fitness"), found("ran 5km in 30 min"))
        assertEquals(setOf("Reading"), found("padhe 20 pages"))
        // These are about tasks, not logs.
        assertEquals(emptySet(), found("paid the rent, tick it off"))
        assertEquals(emptySet(), found("block 45 min for aptitude tomorrow"))
        assertEquals(emptySet(), found("lunch with Priya on friday"))
        assertEquals(emptySet(), found("i had to push the other one"))
    }

    @Test fun aFollowUpKeepsWhatTheLastAnswerWasAbout() = scenario { // Tuesday 15 December 2026, 10:00
        fun answer(message: String) = """{"commands":[],"message":"$message","outcome":"answer","requiresConfirmation":false}"""
        fun open(request: String) = observed(request, "due")?.jsonObject?.get("open")?.jsonObject?.get("tasks")?.jsonArray.orEmpty().map { it.jsonPrimitive.content.substringBefore(" ·") }
        val papers = run(CreateList("Paperwork"))
        for ((title, day) in listOf("Fix bike" to 19, "Call Amma" to 20, "Cook rajma" to 20)) run(CreateTask(title, deadline = Deadline("2026-12-$day")))
        run(CreateTask("Sign lease", listId = papers, deadline = Deadline("2026-12-19")))
        assertEquals(listOf("Call Amma", "Cook rajma"), open("sunday ko kya kya hai"))
        preview("what is due saturday", answer("Fix bike and Sign lease are due on Saturday."))
        assertEquals(listOf("Call Amma", "Cook rajma"), open("what about sunday?"))
        assertEquals(listOf("Sign lease"), open("and in paperwork?"))
        assertEquals(setOf("Fix bike", "Sign lease"), titles("tick the first two").toSet())
        // A new request is not a follow-up to the answer.
        assertEquals(emptyList(), open("add milk on sunday"))
        run(SaveTracker(Tracker(name = "Café hours", fields = listOf(TrackField("m", "Minutes", "duration", unit = "min")))))
        val cafe = snapshot().tracking!!.trackers.single().id
        run(LogEntry(cafe, listOf(TrackValue("m", "300"))))
        assertEquals(listOf("Café hours"), trackers("did a 5 hour cafe shift"))
        preview("how many cafe hours last week", answer("None."))
        assertEquals("300", observed("and this week?", "trackerTotals")!!.jsonArray.single().jsonObject.getValue("Minutes").jsonObject.text("total"))
    }

    @Test fun addingToAProposalKeepsBothInView() = scenario {
        val (machine, passbook) = listOf("Take card machine home", "Bring passbook").map { run(CreateTask(it)) }
        run(SaveTracker(starters.single { it.starterKind == "water" }))
        val water = snapshot().tracking!!.trackers.single().id
        val request = "take card machine home is done"
        preview(request, propose("completeTasks", """{"done":true,"ids":["${shortId(request, machine)}"]}"""))
        assertEquals(setOf("Take card machine home", "Bring passbook"), titles("and bring passbook too").toSet())
        val more = "and bring passbook too"
        val both = preview(more, propose("completeTasks", """{"done":true,"ids":["${shortId(more, machine)}","${shortId(more, passbook)}"]}"""))
        assertEquals("propose", outcome(both), both)
        val log = "log 3 glasses of water"
        val card = preview(log, propose("logEntry", """{"trackerId":"${shortId(log, water)}","values":[{"fieldId":"amount","value":"3"}]}"""))
        assertEquals("propose", outcome(card), card)
        assertEquals(listOf("Water"), trackers("2 not 3"))
        assertEquals("true", confirm(card))
        assertEquals(listOf("Water"), trackers("aur 2 aur"))
        assertEquals(listOf("Water"), trackers("2 more"))
    }

    @Test fun aPickCanBeSaidInAnyWay() = scenario {
        val list = run(CreateList("Dealer rounds"))
        val early = run(CreateTask("Send revised rates", listId = list, deadline = Deadline("2026-12-14")))
        val later = run(CreateTask("Send revised rates", listId = list, deadline = Deadline("2026-12-19")))
        fun ask() = preview("tick send revised rates", clarify("Which one?"))
        fun pick(reply: String, vararg ids: String) =
            preview(reply, propose("completeTasks", """{"done":true,"ids":[${ids.joinToString { "\"${shortId(reply, it)}\"" }}]}"""))
        // One guess out of two is still turned down before the user has said which.
        assertEquals("clarify", outcome(pick("tick send revised rates", early)))
        store.assistantForget()
        ask(); assertEquals("clarify", outcome(pick("yes", early)))
        store.assistantForget()
        ask(); assertEquals("propose", outcome(pick("the overdue one", early)))
        store.assistantForget()
        ask(); assertEquals("propose", outcome(pick("both", early, later)))
        store.assistantForget()
        ask(); assertEquals("propose", outcome(pick("dealer rounds, the later one", later)))
    }

    @Test fun trimmingKeepsWhatIsMeantAlongsideTheNamedTask() = scenario {
        // Enough similar tasks to make the prompt long, so trimming to the named task takes effect.
        for (i in 1..14) run(CreateTask("Bring sample box $i for the card counter", notes = "Ask Ravi about sample $i"))
        val (machine, passbook) = listOf("Take card machine home", "Bring passbook").map { run(CreateTask(it)) }
        run(SaveTracker(starters.single { it.starterKind == "fitness" }))
        assertEquals(listOf("Bring passbook"), titles("bring passbook is done"))
        assertEquals(listOf(snapshot().tracking!!.trackers.single().name), trackers("bring passbook is done, and I ran 5 km"))
        val request = "take card machine home is done"
        preview(request, propose("completeTasks", """{"done":true,"ids":["${shortId(request, machine)}"]}"""))
        val more = "and bring passbook too"
        assertEquals(setOf("Take card machine home", "Bring passbook"), titles(more).toSet())
        val both = preview(more, propose("completeTasks", """{"done":true,"ids":["${shortId(more, machine)}","${shortId(more, passbook)}"]}"""))
        assertEquals("propose", outcome(both), both)
    }
}
