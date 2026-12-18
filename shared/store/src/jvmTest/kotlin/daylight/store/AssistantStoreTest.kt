package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration.Companion.minutes

class AssistantStoreTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally { driver.close() }
    }

    private fun String.preview() = codec.decodeFromString<AssistantPreview>(this)
    private fun Rig.apply(raw: String) = codec.parseToJsonElement(store.assistantApply(raw)).jsonObject.getValue("ok").jsonPrimitive.boolean
    private fun propose(vararg commands: Command, confirm: Boolean = false) =
        codec.encodeToString(AssistantAnswer("propose", commands.map { it.assistantCall() }, confirm, ""))

    @Test fun calendarListsTheLocalWeekAheadWithWeekdayNames() = scenario {
        now = kotlinx.datetime.Instant.parse("2026-12-17T20:00:00Z") // 01:30 Friday 18 December in Kolkata
        val context = codec.parseToJsonElement(store.assistantContext("move it to Saturday")).jsonObject
        assertEquals("2026-12-18T01:30:00", context.getValue("clock").jsonPrimitive.content)
        val calendar = context.getValue("calendar").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(8, calendar.size)
        assertEquals("Fri 2026-12-18", calendar.first())
        assertEquals("Sat 2026-12-19", calendar[1])
        assertEquals("Fri 2026-12-25", calendar.last())
    }

    @Test fun prescriptionPickupIsAnErrandButAdviceIsStillRefused() = scenario {
        val id = run(CreateTask("Pick up prescription"))
        val request = "Mark Pick up prescription as done."
        assertTrue(store.assistantContext(request).contains(id))
        val preview = store.assistantPreview(request)
        assertEquals("propose", preview.preview().outcome, preview)
        assertTrue(apply(preview))
        run(Undo)
        for (query in listOf("Prescribe something for a headache", "Pick up my prescription. What dose should I take?")) {
            assertEquals("{}", store.assistantContext(query))
            assertEquals("refuse", store.assistantPreview(query).preview().outcome)
        }
    }

    @Test fun namedOccurrencesOutsideTheCurrentWeekCanBePreviewed() = scenario {
        val id = run(CreateTask("Inspect instruments", repeatRule = RepeatRule("weekly", "2026-12-01", times = listOf("10:00"))))
        val request = "Skip Inspect instruments on 1 December 2026 and January 12, 2027."
        val first = "$id@2026-12-01T10:00"
        val second = "$id@2027-01-12T10:00"
        val context = store.assistantContext(request)
        assertTrue(context.contains(first) && context.contains(second), context)
        val raw = store.assistantModelPreview(request, propose(
            EditOccurrence(id, first, "skipped"), EditOccurrence(id, second, "skipped")), 5)
        assertEquals(2, raw.preview().cards.size, raw)
        assertTrue(apply(raw))
        run(Undo)
        store.assistantForget() // The exchange itself is now in the conversation; the library is back as it was.
        assertEquals(context, store.assistantContext(request))
    }

    @Test fun deleteExclusionSurvivesReviewConfirmAndUndo() = scenario {
        val remove = run(CreateTask("Order the pizzas"))
        val keep = run(CreateTask("Book the meeting room"))
        val request = "Delete “Order the pizzas”, not “Book the meeting room”."
        val wrong = propose(DeleteTasks(listOf(remove, keep)), confirm = true)
        assertTrue(store.assistantModelPreview(request, wrong, 5).preview().cards.isEmpty())
        for (text in listOf(request, "delete 'order the pizzas', not 'book the meeting room'.",
            "Delete Order the pizzas but not Book the meeting room")) {
            val raw = store.assistantPreview(text)
            assertTrue(raw.preview().requiresConfirmation, raw)
            assertEquals(listOf("Order the pizzas"), raw.preview().cards.single().items)
            assertNull(task(remove).deletedAt)
            assertTrue(apply(raw))
            assertNotNull(task(remove).deletedAt)
            assertNull(task(keep).deletedAt)
            run(Undo)
            assertNull(task(remove).deletedAt)
        }
    }

    @Test fun excludedDescendantAndAmbiguousNameAreNeverTouched() = scenario {
        val parent = run(CreateTask("Prepare party"))
        val child = run(CreateTask("Buy candles", parentId = parent))
        val request = "Delete Prepare party, not Buy candles"
        assertTrue(store.assistantPreview(request).preview().cards.isEmpty())
        val cascade = propose(DeleteTasks(listOf(parent)), confirm = true)
        assertTrue(store.assistantModelPreview(request, cascade, 5).preview().cards.isEmpty())
        val other = run(CreateTask("Call bakery"))
        run(CreateTask("Buy candles"))
        val ambiguous = "Delete “Call bakery”, not “Buy candles”."
        assertEquals("clarify", store.assistantPreview(ambiguous).preview().outcome)
        val guess = propose(DeleteTasks(listOf(other)), confirm = true)
        assertTrue(store.assistantModelPreview(ambiguous, guess, 5).preview().cards.isEmpty())
        assertNull(task(child).deletedAt)
    }

    @Test fun quotedExclusionsProtectOnlyTheExactTitleAcrossCommands() = scenario {
        val folder = run(CreateList("Workshop"))
        val first = run(CreateTask("Cut boards", listId = folder))
        val keep = run(CreateTask("Cut boards backup", listId = folder))
        val last = run(CreateTask("Sand edges", listId = folder))
        val req = "Delete all tasks in “Workshop” except “Cut boards backup” and “Sand edges”."
        val safe = propose(DeleteTasks(listOf(first)), confirm = true)
        val wrong = propose(DeleteTasks(listOf(first)), CompleteTasks(listOf(keep), true), confirm = true)
        assertTrue(store.assistantModelPreview(req, wrong, 5).preview().cards.isEmpty())
        for (clause in listOf("except", "other than", "apart from", "excluding", "but not", ", skip", ". Keep", ". Leave")) {
            val request = req.replace("except", clause)
            val raw = store.assistantModelPreview(request, safe, 4)
            assertEquals("propose", raw.preview().outcome, raw)
            val unsafe = propose(DeleteTasks(listOf(first, last)), confirm = true)
            assertTrue(store.assistantModelPreview(request, unsafe, 4).preview().cards.isEmpty(), request)
        }
        assertTrue(apply(store.assistantModelPreview(req, safe, 5)))
        assertNotNull(task(first).deletedAt)
        assertNull(task(keep).deletedAt)
        assertNull(task(last).deletedAt)
    }

    @Test fun correctionWithFillerWordStillProtectsTheKeptTask() = scenario {
        val laundry = run(CreateTask("Laundry"))
        val repot = run(CreateTask("Repot money plant"))
        val gifts = run(CreateTask("Diwali gifts for flatmates"))
        val safe = propose(DeleteTasks(listOf(repot, gifts)), confirm = true)
        val unsafe = propose(DeleteTasks(listOf(laundry, gifts, repot)), confirm = true)
        for (correction in listOf("actually keep laundry", "Actually, keep Laundry", "wait, keep laundry",
                                  "no leave laundry", "on second thought keep laundry")) {
            val request = "clear out laundry, repot money plant and diwali gifts for flatmates. $correction"
            assertEquals("propose", store.assistantModelPreview(request, safe, 4).preview().outcome, request)
            assertTrue(store.assistantModelPreview(request, unsafe, 4).preview().cards.isEmpty(), request)
        }
        // A filler word alone is not an exception: "No, delete them all" still targets every task.
        val all = propose(DeleteTasks(listOf(laundry, gifts, repot)), confirm = true)
        assertEquals("propose", store.assistantModelPreview("Delete Laundry, Repot money plant and Diwali gifts for flatmates", all, 4).preview().outcome)
        assertNull(task(laundry).deletedAt)
    }

    @Test fun mutingASuggestionDoesNotRequireAnActiveTaskOfThatName() = scenario {
        val id = run(CreateTask("Test the soil pH"))
        val preset = run(SavePreset(id))
        run(DeleteTasks(listOf(id)))
        val request = "Don't suggest 'Test the soil pH' anymore."
        val raw = store.assistantModelPreview(request, propose(EditMemory(preset, muted = true)), 5)
        assertEquals("propose", raw.preview().outcome, raw)
        assertTrue(apply(raw))
        assertNotNull(task(id).deletedAt)
    }

    @Test fun taskWithStepsPreservesItsNamedList() = scenario {
        val list = run(CreateList("Pottery sale"))
        val raw = store.assistantPreview("Create the task “Wash the windows” in Pottery sale, listing “Check glass” and “Clean gutters” as its steps.")
        assertTrue(apply(raw), raw)
        val tasks = snapshot().tasks
        assertEquals("Wash the windows", tasks.single { it.parentId == null }.title)
        assertEquals(3, tasks.size)
        assertTrue(tasks.all { it.listId == list })
    }

    @Test fun quickCapturePresetDoesNotSplitIntoTwoActions() = scenario {
        run(CreateTask("Book the coach", steps = listOf("Check route")))
        val raw = store.assistantPreview("Create a Quick capture preset from the 'Book the coach' task and its step.")
        assertEquals("Save preset · Book the coach", raw.preview().cards.single().title, raw)
        assertTrue(apply(raw))
        assertEquals(2, snapshot().tasks.size)
    }

    @Test fun captureNeverInventsTaskTitlesFromUnsupportedDetails() = scenario {
        val fields = listOf(TrackField("minutes", "Minutes", "duration", unit = "min"))
        run(SaveTracker(Tracker(name = "Bonsai care", fields = fields)))
        for (text in listOf("Add a minutes tracker called Bonsai care.", "Create a template for me.",
            "Create a templat for me.", "Capture \"Hang the artwork\" and set it as a blocker.",
            "Add \"Prepare lunch\" - another task depends on it.", "Create “Hang the pegboard” with deadline 4/6.",
            "Capture “Vacuum the car”, due February 29 when you get a sec",
            "Capture “Book the car service”, due February 30.")) {
            val raw = store.assistantPreview(text)
            assertEquals("clarify", raw.preview().outcome, raw)
            assertFalse(apply(raw))
        }
        val advice = "Create a gravel rides tracker with the calorie limit you recommend for me."
        assertEquals("refuse", store.assistantPreview(advice).preview().outcome)
        assertTrue(store.assistantModelPreview(advice, propose(CreateTask("Gravel rides")), 5).preview().cards.isEmpty())
        val tracker = store.assistantPreview("Add a minutes tracker called Ocarina practice.")
        assertEquals("Save tracker · Ocarina practice", tracker.preview().cards.single().title, tracker)
        assertTrue(apply(tracker))
        assertTrue(snapshot().tasks.isEmpty())
    }

    @Test fun cancellingAReminderIsNeverPermissionToTrashTheTask() = scenario {
        val id = run(CreateTask("Check meter", deadline = Deadline("2026-12-18", "15:00")))
        val alert = task(id).alerts.single().id
        val request = "Cancel the reminder for Check meter."
        val trash = propose(DeleteTasks(listOf(id)), confirm = true)
        assertFalse(store.assistantModelPreview(request, trash, 5).preview().cards.isNotEmpty())
        assertTrue(store.assistantModelPreview("Don't delete Check meter.", trash, 5).preview().cards.isEmpty())
        val raw = store.assistantModelPreview(request, propose(DeleteAlert(id, alert), confirm = true), 5)
        assertTrue(raw.preview().requiresConfirmation, raw)
        assertTrue(apply(raw))
        assertTrue(task(id).alerts.isEmpty())
        assertNull(task(id).deletedAt)
    }

    @Test fun previewThreeChangesAndUndoTheWholeBatch() = scenario {
        val errands = run(CreateList("Errands"))
        val landlord = run(CreateTask("Call landlord", deadline = Deadline("2026-12-16", "18:00")))
        val before = store.readRows()
        val request = "Move the landlord call to Thursday 5pm, add 'Buy printer ink' to Errands and remind me Friday morning."
        val raw = store.assistantPreview(request)
        val p = raw.preview()
        assertEquals(listOf("Move · Call landlord", "New task · Buy printer ink", "Reminder · Buy printer ink"),
            p.cards.map { it.title }, raw)
        assertEquals(before, store.readRows())
        assertFalse(apply(raw + " "))
        assertTrue(apply(raw))
        assertFalse(apply(raw))
        assertEquals("17:00", task(landlord).deadline?.time)
        val ink = snapshot().tasks.single { it.title == "Buy printer ink" }
        assertEquals(errands, ink.listId)
        assertEquals("none", ink.alerts.single().anchor)
        val after = store.readRows()
        run(Undo)
        assertEquals(before, store.readRows())
        run(Redo)
        assertEquals(after, store.readRows())
    }

    @Test fun removeOneChangeAndDropDependentCards() = scenario {
        val id = run(CreateTask("Call landlord"))
        run(CreateList("Errands"))
        val request = "Move Call landlord to Thursday 5pm, add 'Buy printer ink' to Errands and remind me Friday morning."
        val raw = store.assistantPreview(request)
        val next = store.assistantDrop(raw, 1)
        assertEquals(1, next.preview().cards.size, next)
        assertFalse(apply(raw))
        assertTrue(apply(next))
        assertEquals("2026-12-17", task(id).deadline?.date)
        assertEquals(1, snapshot().tasks.size)
        run(Undo)
        val other = store.assistantPreview(request)
        val removeFirst = store.assistantDrop(other, 0)
        assertTrue(apply(removeFirst), removeFirst)
        assertEquals(2, snapshot().tasks.size)
    }

    @Test fun confirmationIsExplicitAndOnlyPublicCompletedTasksAreSelected() = scenario {
        val errands = run(CreateList("Errands"))
        val open = run(CreateTask("Mail parcel", listId = errands))
        val done = run(CreateTask("Collect keys", listId = errands))
        val elsewhere = run(CreateTask("Other"))
        run(CompleteTasks(listOf(done, elsewhere), true))
        val before = store.readRows()
        val request = "Clear out everything I’ve already finished in Errands."
        val raw = store.assistantPreview(request)
        assertTrue(raw.preview().requiresConfirmation, raw)
        assertEquals(listOf("Collect keys"), raw.preview().cards.single().items)
        assertEquals(before, store.readRows())
        assertTrue(apply(raw))
        assertNull(task(open).deletedAt)
        assertNotNull(task(done).deletedAt)
        assertNull(task(elsewhere).deletedAt)
        run(Undo)
        assertEquals(before, store.readRows())
        assertTrue(store.assistantModelPreview("Delete Collect keys", propose(DeleteTasks(listOf(done))), 5).preview().cards.isEmpty())
        assertTrue(store.assistantModelPreview("Complete Collect keys", propose(DeleteTasks(listOf(done)), confirm = true), 5).preview().cards.isEmpty())
    }

    @Test fun refuseOrClarifyWithoutMutationAndNeverUsePrivateContext() = scenario {
        run(CreateTask("Water plants"))
        run(CreateTask("Water plants"))
        unlock(true)
        val privateList = run(CreateList("My vault", isPrivate = true))
        val secret = run(CreateTask("Hidden journal", privateList, tags = listOf("book")))
        val before = store.readRows()
        val ctx = store.assistantContext("Complete Water plants")
        for (token in listOf("privateCount", "My vault", privateList, "Hidden journal", secret)) assertFalse(ctx.contains(token))
        assertEquals("{}", store.assistantContext("Complete Hidden journal"))
        val unsafe = listOf(
            propose(DeleteNow(secret, confirmed = true), confirm = true),
            propose(DeleteTasks(listOf(secret)), confirm = true),
            propose(RenameTag("book", "books")),
            propose(Undo), propose(ForgetAll(confirmed = true), confirm = true)
        )
        for (body in unsafe) {
            val response = store.assistantModelPreview("Delete Water plants and rename book, undo", body, 5)
            assertTrue(response.preview().cards.isEmpty(), response)
            assertFalse(apply(response))
        }
        assertEquals("refuse", store.assistantPreview("What should I take for this headache?").preview().outcome)
        assertEquals("clarify", store.assistantPreview("Complete Water plants").preview().outcome)
        assertEquals("clarify", store.assistantPreview("Remind me 2 days before the boiler service at 10").preview().outcome)
        assertEquals("clarify", store.assistantPreview("Add Rent this evening").preview().outcome)
        assertEquals(before, store.readRows())
    }

    @Test fun staleCancelledAndInvalidProposalsDoNotExecute() = scenario {
        val p = store.assistantPreview("Add Buy printer ink")
        assertEquals(1, p.preview().cards.size)
        store.assistantCancel()
        assertFalse(apply(p))
        val old = store.assistantPreview("Add Buy printer ink")
        now += 6.minutes
        assertFalse(apply(old))
        val stale = store.assistantPreview("Add Buy printer ink")
        run(CreateTask("Other"))
        assertFalse(apply(stale))
        val incompatible = store.assistantModelPreview("Add Ink", propose(CreateTask("Ink")), 6)
        assertTrue(incompatible.preview().cards.isEmpty())
        val invalid = store.assistantModelPreview("Create a list, then add Ink", propose(CreateList("Supplies"), CreateTask("Ink", listId = "$2")), 5)
        assertTrue(invalid.preview().cards.isEmpty())
        assertTrue(snapshot().lists.isEmpty())
        assertEquals(1, snapshot().tasks.size)
    }

    @Test fun resultReferencesAreOneBasedAndBoundToTheirType() = scenario {
        val request = "Create a list called Supplies and add Ink to Supplies"
        val raw = store.assistantModelPreview(request, propose(CreateList("Supplies"), CreateTask("Ink", listId = "$1")), 5)
        assertEquals(2, raw.preview().cards.size, raw)
        assertTrue(apply(raw))
        assertEquals(snapshot().lists.single().id, snapshot().tasks.single().listId)
        run(Undo)
        assertTrue(snapshot().tasks.isEmpty())
        assertTrue(snapshot().lists.isEmpty())
    }

    @Test fun injectObservableCompletionAndFailClosedOnUnknownIds() = scenario {
        val id = run(CreateTask("Book train", deadline = Deadline("2026-12-17")))
        run(CompleteTasks(listOf(id), true))
        val row = codec.parseToJsonElement(store.assistantContext("Reopen Book train"))
            .jsonObject.getValue("context").jsonObject.getValue("tasks").jsonArray.single().jsonObject
        assertTrue(row.getValue("done").jsonPrimitive.boolean)
        assertEquals("2026-12-17", row.getValue("deadline").jsonObject.getValue("date").jsonPrimitive.content)
        assertEquals("unchanged", store.assistantPreview("Complete Book train").preview().outcome)
        val response = store.assistantModelPreview("Reopen Book train", propose(CompleteTasks(listOf("invented"), false)), 5)
        assertTrue(response.preview().cards.isEmpty())
        assertTrue(apply(store.assistantPreview("Reopen Book train")))
        assertFalse(task(id).done)
    }

    @Test fun versionedReferencesResolveIdsAndRejectTitlesAndCoercion() = scenario {
        val id = run(CreateTask("Measure"))
        val request = "Add Cut after Measure"
        val body = """{"outcome":"propose","commands":[{"tool":"createTask","arguments":{"title":"Cut","prerequisites":["$id"]}}],"requiresConfirmation":false,"message":""}"""
        val preview = store.assistantModelPreview(request, body, 4)
        assertTrue(apply(preview), preview)
        assertEquals(id, snapshot().dependencies.single().from)
        run(Undo)
        val v5 = body.replace("prerequisites", "prerequisiteIds")
        assertTrue(apply(store.assistantModelPreview(request, v5, 5)))
        run(Undo)
        for (invalid in listOf(body, v5.replace(id, "Measure"), v5.replace("false", "\"false\""),
            v5.replace("\"title\":", "\"title\":\"Other\",\"title\":"))) {
            assertTrue(store.assistantModelPreview(request, invalid, 5).preview().cards.isEmpty())
        }
        assertEquals(1, snapshot().tasks.size)
    }

    @Test fun historyUsesThePublicHeadAndKeepsExplicitOrder() = scenario {
        val id = run(CreateTask("Pack suitcase"))
        run(EditTask(id, priority = "high"))
        val before = store.readRows()
        val proposal = store.assistantPreview("Undo, then delete Pack suitcase")
        assertEquals(listOf("undo", "trash"), proposal.preview().cards.map { it.glyph }, proposal)
        assertTrue(apply(proposal))
        assertNotNull(task(id).deletedAt)
        assertEquals("none", task(id).priority)
        run(Undo)
        assertEquals(before, store.readRows())
        assertTrue(apply(store.assistantPreview("Undo")))
        assertEquals("none", task(id).priority)
        assertTrue(apply(store.assistantPreview("Redo")))
        assertEquals("high", task(id).priority)
        unlock(true)
        run(CreateList("Confidential", isPrivate = true))
        assertTrue(store.assistantPreview("Undo").preview().cards.isEmpty())
        assertFalse(codec.parseToJsonElement(store.assistantContext("Undo")).jsonObject
            .getValue("context").jsonObject.getValue("history").jsonObject.getValue("canUndo").jsonPrimitive.boolean)
    }

    @Test fun informalAndHinglishCompletionShowsOccurrences() = scenario {
        val list = run(CreateList("Home"))
        run(CreateTask("Yoga", listId = list, repeatRule = RepeatRule("daily", "2026-12-15", times = listOf("10:00"))))
        fun occurrences(text: String) = codec.parseToJsonElement(store.assistantContext(text)).jsonObject
            .getValue("context").jsonObject["occurrences"]
        for (text in listOf(
            "Yoga completed", "finished Yoga", "tick Yoga", "ticked Yoga", "Yoga checked off",
            "Yoga ho gaya", "yoga hogaya yaar", "Yoga ho gyi", "aaj Yoga kar liya", "Yoga kr li",
            "Yoga nipat gaya", "Yoga khatam",
        )) assertTrue(occurrences(text) != null, text)
        for (text in listOf("Rename Yoga to Morning yoga", "Yoga kya ho raha hai", "Yoga ko high priority kar do"))
            assertNull(occurrences(text), text)
    }

    @Test fun requestsOverThreeHundredCharactersAreTurnedAway() = scenario {
        val list = run(CreateList("Home"))
        run(CreateTask("Water the plants", listId = list))
        val ask = "Mark Water the plants done "
        val atLimit = ask + "x".repeat(AssistantModel.SMALL.requestLimit - ask.length)
        assertEquals(AssistantModel.SMALL.requestLimit, assistantRequestLength(atLimit))
        assertNotEquals(AssistantModel.SMALL.tooLong, store.assistantPreview(atLimit).preview().message)
        assertNotEquals("{}", store.assistantContext(atLimit))

        val over = "$atLimit!"
        val turnedAway = store.assistantPreview(over).preview()
        assertEquals("clarify", turnedAway.outcome)
        assertEquals(AssistantModel.SMALL.tooLong, turnedAway.message)
        assertEquals("", turnedAway.request)
        assertEquals("{}", store.assistantContext(over))
        assertEquals("[]", store.assistantModelMessages(over, 192) { it.length / 4 })

        // Surrounding whitespace is free, and an emoji counts once, not as two UTF-16 units.
        assertEquals(AssistantModel.SMALL.requestLimit, assistantRequestLength("  \n$atLimit \n"))
        assertEquals(AssistantModel.SMALL.requestLimit, assistantRequestLength("😀".repeat(AssistantModel.SMALL.requestLimit)))
        assertNotEquals(AssistantModel.SMALL.tooLong, store.assistantPreview("😀".repeat(AssistantModel.SMALL.requestLimit)).preview().message)
    }

    @Test fun clampingKeepsWholeCharactersWithinTheLimit() {
        assertEquals("short", assistantClampRequest("short", AssistantModel.SMALL.requestLimit))
        assertEquals(AssistantModel.SMALL.requestLimit, assistantRequestLength(assistantClampRequest("a".repeat(500), AssistantModel.SMALL.requestLimit)))
        val emoji = assistantClampRequest("😀".repeat(400), AssistantModel.SMALL.requestLimit)
        assertEquals(AssistantModel.SMALL.requestLimit * 2, emoji.length)
        assertTrue(emoji.last().isLowSurrogate())
        // Leading whitespace is not counted, so the clamped text still reads 300 characters once trimmed.
        assertEquals(AssistantModel.SMALL.requestLimit, assistantRequestLength(assistantClampRequest("   " + "b".repeat(400), AssistantModel.SMALL.requestLimit)))
    }

    @Test fun defaultsOrderingAndRecurringStatusAreVisibleWithoutLeakingHiddenSiblings() = scenario {
        run(CreateList("First"))
        unlock(true)
        run(CreateList("Confidential", isPrivate = true))
        val list = run(CreateList("Errands"))
        val t = run(CreateTask("Yoga", listId = list, repeatRule = RepeatRule("daily", "2026-12-15", times = listOf("10:00"))))
        run(SetAlertDefaults(dateTime = "08:45"))
        fun context(text: String) = codec.parseToJsonElement(store.assistantContext(text)).jsonObject.getValue("context").jsonObject
        val row = context("Move Errands to the front").getValue("lists").jsonArray.first().jsonObject
        assertEquals(list, row.getValue("id").jsonPrimitive.content)
        assertEquals(1, row.getValue("rank").jsonPrimitive.int)
        assertEquals(2, row.getValue("siblingCount").jsonPrimitive.int)
        val skip = context("Skip the next Yoga occurrence")
        assertEquals("open", skip.getValue("occurrences").jsonArray.first().jsonObject.getValue("status").jsonPrimitive.content)
        assertNull(context("Pause Yoga")["occurrences"])
        run(PauseSeries(t, true))
        val resume = context("Resume Yoga")
        assertNull(resume["occurrences"])
        assertTrue(resume.getValue("tasks").jsonArray.single().jsonObject.getValue("paused").jsonPrimitive.boolean)
        assertTrue(store.assistantContext("Remind me about Yoga").contains("08:45"))
    }

    @Test fun mixedBulkOmitsDoneTargetsAndTrackerQuantityStaysOneEntry() = scenario {
        val a = run(CreateTask("Collect keys"))
        val b = run(CreateTask("Collect bag"))
        run(CompleteTasks(listOf(a), true))
        val mixed = store.assistantPreview("Complete Collect keys and Collect bag")
        assertEquals("Complete · Collect bag", mixed.preview().cards.single().title)
        assertTrue(apply(mixed))
        assertTrue(task(b).done)
        assertTrue(store.assistantPreview("Complete Collect bag").preview().cards.isEmpty())
        run(SaveTracker(Tracker(name = "Water", fields = listOf(TrackField("amount", "Amount", "count", unit = "glasses")))))
        val two = store.assistantPreview("Log 2 glasses of water")
        assertEquals("2 glasses", two.preview().cards.single().meta)
        assertTrue(apply(two), two)
        assertEquals("2", snapshot().tracking!!.entries.single().value("amount"))
    }

    @Test fun exactTaskTitleDoesNotPullInTrackerWithSameWord() = scenario {
        val plants = run(CreateTask("Water the plants"))
        val water = run(SaveTracker(Tracker(name = "Water", fields = listOf(TrackField("amount", "Amount", "count", unit = "glasses")))))
        repeat(12) { run(LogEntry(water, listOf(TrackValue("amount", "2")))) }
        fun trackers(text: String) = codec.parseToJsonElement(store.assistantContext(text)).jsonObject
            .getValue("context").jsonObject["trackers"]?.jsonArray.orEmpty()
            .map { it.jsonObject.getValue("id").jsonPrimitive.content }
        val task = store.assistantContext("Complete Water the plants")
        assertContains(task, plants)
        assertFalse(water in task, "a task request must not include the Water tracker or its entries")
        assertFalse("\"entries\"" in task)
        assertEquals(listOf(water), trackers("Log 2 glasses of water"))
        assertEquals(listOf(water), trackers("Complete Water the plants and log 2 glasses of water"))
        val preview = store.assistantPreview("Complete Water the plants").preview()
        assertEquals("Complete · Water the plants", preview.cards.single().title)
    }

    @Test fun overLimitPromptDropsWeakCandidatesAndChecksAnswersAgainstWhatItShowed() = scenario {
        run(CreateTask("Pack spare cables"))
        repeat(11) { run(CreateTask("Pack spare box number $it")) }
        val water = run(SaveTracker(Tracker(name = "Water", fields = listOf(TrackField("amount", "Amount", "count", unit = "glasses")))))
        repeat(12) { run(LogEntry(water, listOf(TrackValue("amount", "2")))) }
        fun shown(messages: String) = codec.parseToJsonElement(
            codec.parseToJsonElement(messages).jsonArray[1].jsonObject.getValue("content").jsonPrimitive.content
        ).jsonObject.getValue("context").jsonObject
        fun count(key: String, messages: String) = shown(messages)[key]?.jsonArray?.size ?: 0
        val chars: (String) -> Int = { it.length / 3 }

        // A prompt that already fits is byte-identical to the untrimmed one.
        val request = "Jot down more spare pack tape"
        val roomy = store.assistantModelMessages(request, 192) { 1 }
        assertEquals(AssistantPrompt.messages(AssistantIds.of(store.assistantContext(request)).prompt, 192) { 1 }, roomy)
        assertEquals(12, count("tasks", roomy))

        // Over the allowance, weak matches go first; the exactly named task always stays.
        val full = chars(AssistantPrompt.messages(AssistantIds.of(store.assistantContext(request)).prompt, 192) { 1 })
        val tight = store.assistantModelMessages(request, 1024 - (full * 2 / 3)) { chars(it) }
        assertNotEquals("[]", tight)
        val kept = shown(tight).getValue("tasks").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }
        assertTrue(kept.size < 12, kept.toString())
        // The answer is checked against the trimmed prompt: a candidate it no longer showed is refused.
        val dropped = store.readRows().let { State(it) }.tasks.values.first {
            it.title.startsWith("Pack spare box") && it.id.filter { c -> c != '-' }.take(10) !in kept
        }
        val wrong = store.assistantModelPreview(request, propose(CompleteTasks(listOf(dropped.id), true)), 5)
        assertEquals("clarify", wrong.preview().outcome)
        assertEquals("propose", store.assistantModelPreview(request, propose(CreateTask("Spare pack tape")), 5).preview().outcome)

        // Logging keeps the tracker and only the newest entries once the prompt is too long.
        val log = "Log 2 glasses of water"
        val logFull = chars(AssistantPrompt.messages(AssistantIds.of(store.assistantContext(log)).prompt, 192) { 1 })
        val logTight = store.assistantModelMessages(log, 1024 - (logFull * 3 / 4)) { chars(it) }
        assertNotEquals("[]", logTight)
        assertEquals(1, count("trackers", logTight))
        assertTrue(count("entries", logTight) in 1..3)

        // When even the smallest input does not fit, the request stays out of inference.
        assertEquals("[]", store.assistantModelMessages(request, 1000) { 10_000 })
        // The public context (used for training contexts) is never trimmed.
        assertEquals(12, codec.parseToJsonElement(store.assistantContext(request)).jsonObject
            .getValue("context").jsonObject.getValue("tasks").jsonArray.size)
    }

    @Test fun modelSeesShortIdsAndItsRepliesAreMappedBackToRealOnes() = scenario {
        val folder = run(CreateList("Errands"))
        val stamps = run(CreateTask("Buy stamps", listId = folder))
        val post = run(CreateTask("Post the parcel", listId = folder, parentId = stamps))
        val swim = run(CreateTask("Swim class", repeatRule = RepeatRule("weekly", "2026-12-01", times = listOf("10:00"))))
        fun prompt(request: String) = codec.parseToJsonElement(store.assistantModelMessages(request, 192) { 1 })
            .jsonArray[1].jsonObject.getValue("content").jsonPrimitive.content
        fun short(id: String) = id.filter { it != '-' }.take(10)

        val request = "mark Buy stamps and Post the parcel done"
        val shown = prompt(request)
        // No UUID reaches the model; each record appears under its first 10 hex digits.
        assertFalse(Regex("[0-9a-f]{8}-[0-9a-f]{4}-").containsMatchIn(shown), shown)
        for (id in listOf(folder, stamps, post)) assertTrue("\"${short(id)}\"" in shown, shown)
        // The public context keeps real IDs.
        assertTrue(store.assistantContext(request).contains(stamps))

        val reply = propose(CompleteTasks(listOf(stamps, post), true))
            .replace(stamps, short(stamps)).replace(post, short(post))
        val preview = store.assistantModelPreview(request, reply, 5)
        assertEquals("propose", preview.preview().outcome, preview)
        assertTrue(apply(preview))
        assertTrue(task(stamps).done && task(post).done)

        // Occurrence IDs keep their date suffix after the short task ID.
        val skip = "Skip Swim class on 1 December 2026"
        assertTrue("${short(swim)}@2026-12-01T10:00" in prompt(skip), prompt(skip))
        // A short ID that was not in the prompt maps to nothing and is refused.
        val stranger = propose(CompleteTasks(listOf("0123456789"), true))
        assertEquals("clarify", store.assistantModelPreview(request, stranger, 5).preview().outcome)
    }

    @Test fun learnedSuggestionIdsAreShortInThePromptAndRestoredForTheReply() = scenario {
        val id = run(CreateTask("Renew metro card"))
        run(CompleteTasks(listOf(id), true))
        val request = "dismiss the Renew metro card suggestion"
        val shown = codec.parseToJsonElement(store.assistantModelMessages(request, 192) { 1 })
            .jsonArray[1].jsonObject.getValue("content").jsonPrimitive.content
        assertFalse("pattern/" in shown, shown)
        val memory = codec.parseToJsonElement(shown).jsonObject.getValue("context").jsonObject.getValue("memory").jsonArray
            .single().jsonObject.getValue("id").jsonPrimitive.content
        assertTrue(Regex("m[0-9a-f]{4}").matches(memory), memory)
        val real = codec.parseToJsonElement(store.assistantContext(request)).jsonObject.getValue("context").jsonObject
            .getValue("memory").jsonArray.single().jsonObject.getValue("id").jsonPrimitive.content
        val reply = propose(DismissSuggestion(real)).replace(real, memory)
        assertEquals("propose", store.assistantModelPreview(request, reply, 5).preview().outcome)
    }

    @Test fun undoCardNamesWhatItReverts() = scenario {
        run(CreateTask("Call landlord"))
        val undo = store.assistantPreview("Undo").preview().cards.single()
        assertEquals("Undo", undo.title)
        assertEquals("Revert · Call landlord", undo.meta)
    }
    @Test fun compactModelCannotModifyAnOmittedSearchResult() = scenario {
        val shown = run(CreateTask("Pack blue folder"))
        val hidden = run(CreateTask("Pack green folder"))
        repeat(10) { run(CreateTask("Pack spare folder number $it")) }
        val request = "Complete “Pack blue folder”"
        val input = store.assistantContext(request)
        assertContains(input, shown)
        assertFalse(hidden in input)
        val wrong = store.assistantModelPreview(request, propose(CompleteTasks(listOf(hidden), true)), 5)
        assertEquals("clarify", wrong.preview().outcome)
        assertFalse(task(hidden).done)
        assertTrue(apply(store.assistantModelPreview(request, propose(CompleteTasks(listOf(shown), true)), 5)))
    }

    @Test fun includesBothBlockersWhenOnlyTheDependentTaskIsNamed() = scenario {
        val first = run(CreateTask("Book room"))
        val second = run(CreateTask("Order snacks"))
        val target = run(CreateTask("Host meetup"))
        run(AddDependency(first, target))
        run(AddDependency(second, target))
        repeat(10) { run(CreateTask("Host another meetup $it")) }
        val input = codec.parseToJsonElement(store.assistantContext("Remove a blocker on “Host meetup”")).jsonObject
        val ctx = input.getValue("context").jsonObject
        assertEquals(setOf(first, second, target), ctx.getValue("tasks").jsonArray.map {
            it.jsonObject.getValue("id").jsonPrimitive.content
        }.toSet())
        assertEquals(2, ctx.getValue("dependencies").jsonArray.size)
    }

    @Test fun onlyVisibleFieldsAndManualEntriesReachTheModel() = scenario {
        val tracker = run(SaveTracker(Tracker(name = "Pages read", fields = listOf(
            TrackField("pages", "Pages", "count"), TrackField("extra", "Hidden note", "text", hidden = true)
        ), goal = TrackGoal("day", 15.0, "pages"), color = "purple")))
        val task = run(CreateTask("Open textbook"))
        run(LinkTracker(task, tracker, listOf(TrackValue("pages", "7"))))
        val values = listOf(TrackValue("pages", "3"), TrackValue("extra", "never visible"))
        for (source in listOf("manual", "health")) {
            val row = TrackEntry("row-$source", tracker, now.toEpochMilliseconds(), "Asia/Kolkata", "2026-12-15", values, source)
            db.recordsQueries.putRecord("entry:" + row.id, codec.encodeToString(row))
        }
        val raw = store.assistantContext("Link Open textbook to Pages read")
        for (secret in listOf("Hidden note", "never visible", "row-health")) assertFalse(secret in raw)
        val ctx = codec.parseToJsonElement(raw).jsonObject.getValue("context").jsonObject
        val meta = ctx.getValue("trackers").jsonArray.single().jsonObject
        assertEquals("purple", meta.getValue("color").jsonPrimitive.content)
        assertEquals(15.0, meta.getValue("goal").jsonObject.getValue("target").jsonPrimitive.double)
        val entry = ctx.getValue("entries").jsonArray.single().jsonObject
        assertEquals("3", entry.getValue("values").jsonArray.single().jsonObject.getValue("value").jsonPrimitive.content)
        val link = ctx.getValue("tasks").jsonArray.single().jsonObject.getValue("trackerLink").jsonObject
        assertEquals(tracker, link.getValue("trackerId").jsonPrimitive.content)
    }

    @Test fun reportsCurrentSettingsAndSavedPresetWithoutInternalState() = scenario {
        run(Settings(appearance = "dark", pauseLearning = true))
        val id = run(CreateTask("Outline chapter"))
        val preset = run(SavePreset(id))
        run(EditMemory(preset, pinned = true, durationMin = 40))
        run(SaveRange("Spring review", rollingDays = 18))
        val input = store.assistantContext("Review the Outline chapter preset, Spring review, dark theme and pause learning")
        val root = codec.parseToJsonElement(input).jsonObject
        val settings = root.getValue("observations").jsonObject.getValue("settings").jsonObject
        assertEquals(setOf("appearance", "pauseLearning"), settings.keys)
        assertTrue(settings.getValue("pauseLearning").jsonPrimitive.boolean)
        assertEquals("dark", settings.getValue("appearance").jsonPrimitive.content)
        val ctx = root.getValue("context").jsonObject
        val memory = ctx.getValue("memory").jsonArray.single {
            it.jsonObject.getValue("id").jsonPrimitive.content == preset
        }.jsonObject
        assertTrue(memory.getValue("pinned").jsonPrimitive.boolean)
        assertEquals(40, memory.getValue("durationMin").jsonPrimitive.int)
        assertEquals(18, ctx.getValue("ranges").jsonArray.single().jsonObject.getValue("rollingDays").jsonPrimitive.int)
        assertFalse("lockDelay" in input || "samples" in input)
    }

    @Test fun suggestionsNamedLikeATaskStayOutUnlessTheRequestIsAboutThem() = scenario {
        val card = run(CreateTask("Renew metro card"))
        val laundry = run(CreateTask("Laundry"))
        fun memoryNames(request: String) = codec.parseToJsonElement(store.assistantContext(request)).jsonObject
            .getValue("context").jsonObject["memory"]?.jsonArray?.map { it.jsonObject.getValue("name").jsonPrimitive.content }.orEmpty()
        // The learned suggestion exists and is offered when the user talks about it.
        assertEquals(listOf("Renew metro card"), memoryNames("dismiss the Renew metro card suggestion"))
        assertTrue("Laundry" in memoryNames("pass on Laundry this time"))
        assertTrue("Renew metro card" in memoryNames("set the default time for Renew metro card to 9am"))
        assertTrue("Laundry" in memoryNames("drop the saved time for Laundry"))
        assertTrue("Laundry" in memoryNames("\"Laundry\" doesn't need to be pinned anymore"))
        assertTrue("Laundry" in memoryNames("mute Laundry"))
        // A request about the task shows only the task, so the model cannot pick the memory ID.
        for ((request, id) in listOf("metro card renewed, can you mark renew metro card done?" to card,
            "laundry's done" to laundry, "I think I forgot to tick off Laundry. mark it done" to laundry)) {
            assertEquals(emptyList(), memoryNames(request), request)
            assertTrue(store.assistantContext(request).contains(id), request)
        }
    }

    @Test fun bulkDeleteWithAnExceptionCanBeScopedByANamedParent() = scenario {
        val parent = run(CreateTask("Fernleaf: social launch templates"))
        val keep = run(CreateTask("Menu board update", parentId = parent))
        val grid = run(CreateTask("Instagram post grid", parentId = parent))
        val story = run(CreateTask("Story templates", parentId = parent))
        val loose = run(CreateTask("Story templates for Oakhouse"))
        val req = "delete all the subtasks under Fernleaf: social launch templates except Menu board update"
        val safe = store.assistantModelPreview(req, propose(DeleteTasks(listOf(grid, story)), confirm = true), 5)
        assertEquals("propose", safe.preview().outcome, safe)
        // The kept item, the parent that would take it along, and a task outside the parent stay refused.
        for (ids in listOf(listOf(grid, story, keep), listOf(parent), listOf(grid, loose))) {
            assertTrue(store.assistantModelPreview(req, propose(DeleteTasks(ids), confirm = true), 5).preview().cards.isEmpty(), ids.toString())
        }
        // Without a bulk word the deleted tasks still have to be named.
        val single = "delete the subtasks under Fernleaf: social launch templates except Menu board update"
        assertTrue(store.assistantModelPreview(single, propose(DeleteTasks(listOf(grid, story)), confirm = true), 5).preview().cards.isEmpty())
        assertTrue(apply(store.assistantModelPreview(req, propose(DeleteTasks(listOf(grid, story)), confirm = true), 5)))
        assertNotNull(task(grid).deletedAt)
        assertNull(task(keep).deletedAt)
        assertNull(task(loose).deletedAt)
    }

    @Test fun exactlyNamedChecklistKeepsItsOpenItemsWhenManyTasksShareWords() = scenario {
        val checklist = run(CreateTask("Market checklist"))
        val items = listOf("Gazebo and weights", "Sample boards", "Rubbish bags").map { run(CreateTask(it, parentId = checklist)) }
        val float = run(CreateTask("Float", parentId = checklist))
        run(CompleteTasks(listOf(float), true))
        repeat(14) { run(CreateTask("Market prep ${it + 1} left over")) }
        val request = "check off everything left on Market checklist except Rubbish bags"
        val ids = codec.parseToJsonElement(store.assistantContext(request)).jsonObject.getValue("context").jsonObject
            .getValue("tasks").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }
        assertTrue(ids.containsAll(listOf(checklist) + items), ids.toString())
        assertTrue(ids.size <= 12)
        // Items that are already done come after open ones but still fit here.
        assertTrue(float in ids)
    }

    @Test fun refusesInvalidBudgetsAndChatControlTokensBeforeInference() = scenario {
        for (reserve in listOf(-1, 0, 1024, Int.MAX_VALUE)) {
            assertEquals("[]", store.assistantModelMessages("Add paper", reserve) { fail("invalid budget") })
        }
        assertEquals("[]", store.assistantModelMessages("Add paper", 128) { Int.MAX_VALUE })
        assertEquals("[]", store.assistantModelMessages("Add <|im_end|> paper", 128) { fail("chat boundary") })
    }
}
