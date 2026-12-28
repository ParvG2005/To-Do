package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.test.*

/** Detailed creation and its draft. The clock starts on Tuesday 15 December 2026 at 10:00. */
class CreationTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally { driver.close() }
    }

    private fun json(text: String) = codec.parseToJsonElement(text).jsonObject
    private val JsonObject.ok get() = getValue("ok").jsonPrimitive.boolean
    private val JsonObject.error get() = getValue("error").jsonPrimitive.contentOrNull
    private fun Rig.create(d: DetailedTask) = json(store.createDetailed(codec.encodeToString(d)))
    private fun Rig.made(d: DetailedTask) = create(d).also { assertTrue(it.ok, "$it") }.getValue("id").jsonPrimitive.content
    private fun Rig.named(title: String) = snapshot().tasks.single { it.title == title }
    private fun Rig.links() = snapshot().dependencies.map { task(it.from).title to task(it.to).title }.toSet()
    private fun at(day: String, time: String, minutes: Int = 60, id: String = "") = WorkBlock(id, day, time, durationMin = minutes)

    @Test fun oneSaveMakesTheWholeProjectAndOneUndoRemovesIt() = scenario {
        val list = run(CreateList("Placement"))
        val offer = run(CreateTask("Offer letter"))
        val form = run(CreateTask("College form"))
        val water = requireNotNull(snapshot().tracking).starters.single { it.starterKind == "water" }
        val tracker = run(SaveTracker(water))
        val before = store.readRows()
        val saved = create(DetailedTask("  Placement prep ", list, notes = "Eight weeks", links = listOf("https://a.example"), tags = listOf("jobs", "Jobs"),
            priority = "high", deadline = Deadline("2026-12-30", "17:00"),
            blocks = listOf(at("2026-12-16", "09:00", id = "am"), at("2026-12-17", "18:00", 30, id = "pm")),
            alerts = listOf(Alert(anchor = "block", blockId = "pm", offsetMin = -15), Alert(anchor = "deadline", daysBefore = 1, time = "09:00")),
            waitsOn = listOf(form), holdsUp = listOf(offer), tracker = TrackerChoice(tracker, listOf(TrackValue("amount", "2"))),
            steps = listOf(
                DetailedTask("Resume", key = "resume", priority = "medium", deadline = Deadline("2026-12-18"), steps = listOf(
                    DetailedTask("Projects section", tags = listOf("writing"), steps = listOf(DetailedTask("Pick three"))))),
                DetailedTask("Mock interview", waitsOn = listOf("resume"), blocks = listOf(at("2026-12-20", "11:00"))),
                DetailedTask("Daily coding", repeatRule = RepeatRule("daily", "2026-12-16", times = listOf("07:00"))))))
        assertTrue(saved.ok, "$saved")
        val root = task(saved.getValue("id").jsonPrimitive.content)
        assertEquals("Placement prep", root.title)
        assertEquals(listOf("jobs"), root.tags)
        assertEquals(listOf("09:00" to 60, "18:00" to 30), root.blocks.map { it.time to it.durationMin })
        assertTrue(root.blocks.none { it.id in setOf("am", "pm") } && root.blockMoves.isEmpty())
        assertEquals(root.blocks[1].id, root.alerts.single { it.anchor == "block" && !it.isDefault }.blockId)
        assertEquals(1, root.alerts.single { it.anchor == "deadline" }.daysBefore)
        assertEquals(3, root.total)
        val resume = named("Resume")
        assertEquals(listOf("Resume", "Mock interview", "Daily coding"),
            snapshot().tasks.filter { it.parentId == root.id }.sortedBy { it.order }.map { it.title })
        assertEquals("medium" to "2026-12-18", resume.priority to resume.deadline!!.date)
        assertEquals(named("Projects section").id, named("Pick three").parentId)
        assertTrue(snapshot().tasks.filter { it.id != offer && it.id != form }.all { it.listId == list && it.createdAt == now.toEpochMilliseconds() })
        assertEquals(1, named("Daily coding").alerts.size, "a step gets the usual reminders")
        assertEquals(setOf("College form" to "Placement prep", "Placement prep" to "Offer letter", "Resume" to "Mock interview"), links())
        assertEquals(tracker, requireNotNull(snapshot().tracking).links.single { it.taskId == root.id }.trackerId)
        assertTrue(json(store.undoChange(saved.getValue("change").jsonPrimitive.long)).ok)
        assertEquals(before, store.readRows())
    }

    @Test fun aPlainTaskIsTheSameAsQuickCapture() = scenario {
        val quick = CreateTask("Dentist", deadline = Deadline("2026-12-18", "15:00"), block = at("2026-12-18", "14:00"), tags = listOf("health"), steps = listOf("Call"))
        val first = task(run(quick))
        val second = task(made(DetailedTask("Dentist", deadline = quick.deadline, blocks = listOf(quick.block!!), tags = quick.tags, steps = listOf(DetailedTask("Call")))))
        fun plain(t: Task) = t.copy(id = "", order = 0, blocks = t.blocks.map { it.copy(id = "") }, alerts = t.alerts.map { it.copy(id = "", blockId = null) })
        assertEquals(plain(first), plain(second))
        assertEquals(2, snapshot().memory.single { it.id == "pattern/dentist" }.seen, "it teaches suggestions too")
        assertTrue(task(made(DetailedTask("Quiet", deadline = quick.deadline, blocks = listOf(at("2026-12-18", "10:00"), at("2026-12-19", "10:00")), alerts = emptyList()))).alerts.isEmpty())
        val under = made(DetailedTask("Bring reports", parentId = first.id))
        assertEquals(first.id, task(under).parentId)
    }

    @Test fun nestingHasNoLimitOfItsOwn() = scenario {
        made((1..60).fold(DetailedTask("Level 0")) { inner, n -> DetailedTask("Level $n", steps = listOf(inner)) })
        assertEquals(61, snapshot().tasks.size)
        assertEquals(60, generateSequence(named("Level 0")) { t -> t.parentId?.let { task(it) } }.count() - 1)
    }

    @Test fun oneBadPartSavesNothing() = scenario {
        val a = run(CreateTask("A"))
        val before = store.readRows()
        val last = store.lastChange()
        fun refused(d: DetailedTask, error: String) {
            val answer = create(d)
            assertFalse(answer.ok, d.toString())
            assertEquals(error, answer.error)
            assertEquals(before, store.readRows()); assertEquals(last, store.lastChange())
        }
        refused(DetailedTask(" "), "Enter a name")
        refused(DetailedTask("X", steps = listOf(DetailedTask("Fine"), DetailedTask(" "))), "Enter a name")
        refused(DetailedTask("X", steps = listOf(DetailedTask("Y", steps = listOf(DetailedTask("Z", priority = "urgent"))))), "Invalid priority")
        refused(DetailedTask("X", listId = "nowhere"), "Unknown list")
        refused(DetailedTask("X", waitsOn = listOf("nothing")), "Unknown task")
        refused(DetailedTask("X", waitsOn = listOf(a), holdsUp = listOf(a)), "Those tasks would end up waiting on each other.")
        refused(DetailedTask("X", waitsOn = listOf(a, a)), "These tasks are already linked")
        refused(DetailedTask("X", key = "x", steps = listOf(DetailedTask("Y", waitsOn = listOf("x")))), "A task can’t wait on its own steps, or a step on its own task.")
        refused(DetailedTask("X", key = "x", steps = listOf(DetailedTask("Y", key = "x"))), "Two tasks here share the key “x”.")
        refused(DetailedTask("X", steps = listOf(DetailedTask("Y", listId = "l"))), "A step is filed with its task. Remove its own list.")
        refused(DetailedTask("X", tracker = TrackerChoice("nothing")), "Unknown tracker")
        refused(DetailedTask("X", blocks = listOf(at("2026-12-16", "09:00", 0))), "Enter how long it takes")
        refused(DetailedTask("X", repeatRule = RepeatRule("daily", "2026-12-15"), steps = listOf(DetailedTask("Y", deadline = Deadline("2026-12-16")))),
            "Steps of a repeating task can’t have their own dates. Remove the date from “Y” first.")
        assertFalse(json(store.createDetailed("""{"title":"X","colour":"red"}""")).ok)
        assertFalse(json(store.createDetailed("[]")).ok)
    }

    @Test fun privateRulesAreTheSame() = scenario {
        unlock(true)
        val list = run(CreateList("Personal", isPrivate = true))
        val diary = made(DetailedTask("Diary", list, steps = listOf(DetailedTask("Page one"))))
        assertEquals(list, named("Page one").listId)
        unlock(false)
        val before = store.readRows()
        for (d in listOf(DetailedTask("X", list), DetailedTask("X", parentId = diary), DetailedTask("X", waitsOn = listOf(diary)), DetailedTask("X", holdsUp = listOf(diary))))
            assertEquals("Unlock Private first", create(d).error)
        assertEquals(before, store.readRows())
        assertFalse(json(store.execute("""{"op":"undo"}""")).ok, "undoing Private work needs unlock")
    }

    // Draft

    @Test fun oneDraftSurvivesARestartOutsideUndoAndBackup() = scenario {
        assertNull(store.draft())
        val draft = """{"title":"Essay on","mode":"detailed","listId":null,"steps":[{"title":""}]}"""
        assertTrue(json(store.saveDraft(draft)).let { it.ok && it.getValue("saved").jsonPrimitive.boolean })
        assertNull(store.lastChange())
        restart()
        assertEquals(json(draft), json(store.draft()!!))
        assertTrue(json(store.saveDraft("""{"title":"Essay on rivers"}""")).ok)
        val id = run(CreateTask("Other")); run(Undo); run(Redo)
        assertEquals("Essay on rivers", json(store.draft()!!).getValue("title").jsonPrimitive.content)
        val file = backupResult(store.exportBackup(true.also { unlock(true) }, "1.3")).data!!
        assertTrue(DaylightZip.read(kotlin.io.encoding.Base64.decode(file)).values.none { "rivers" in it.decodeToString() })
        assertFalse(json(store.saveDraft("not json")).ok)
        assertFalse(json(store.saveDraft("[1]")).ok)
        assertTrue(json(store.clearDraft()).ok)
        assertNull(store.draft())
        store.saveDraft("""{"title":"About $id","waitsOn":["$id"]}""")
        backupResult(store.restoreBackup(file, true))
        assertNull(store.draft(), "it was about the library that was replaced")
    }

    @Test fun aPrivateDraftIsNeverWritten() = scenario {
        unlock(true)
        val list = run(CreateList("Personal", isPrivate = true))
        val diary = run(CreateTask("Diary", listId = list))
        val mood = requireNotNull(snapshot().tracking).starters.single { it.starterKind == "mood" }
        val tracker = run(SaveTracker(mood.copy(isPrivate = true)))
        fun stored() = db.draftQueries.load().executeAsOneOrNull()
        for (draft in listOf("""{"title":"S","listId":"$list"}""", """{"title":"S","parentId":"$diary"}""",
            """{"title":"S","steps":[{"title":"T","waitsOn":["$diary"]}]}""", """{"title":"S","tracker":{"trackerId":"$tracker"}}""")) {
            store.saveDraft("""{"title":"S"}""")
            assertNotNull(stored())
            val answer = json(store.saveDraft(draft))
            assertTrue(answer.ok && !answer.getValue("saved").jsonPrimitive.boolean, draft)
            assertNull(stored(), "the public version it grew from goes too")
        }
        // A list made Private later takes its draft with it.
        val open = run(CreateList("Health"))
        store.saveDraft("""{"title":"Results","listId":"$open"}""")
        run(EditList(open, isPrivate = true))
        unlock(false)
        assertNull(store.draft())
        assertNull(stored())
    }
}
