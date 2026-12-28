package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.*
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration.Companion.days

/** Editable task templates. The clock starts on Tuesday 15 December 2026 at 10:00 in India. */
class TemplatesTest {
    private fun database(test: (DaylightDatabase) -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            test(DaylightDatabase(driver))
        } finally { driver.close() }
    }
    private fun scenario(test: Rig.() -> Unit) = database { Rig(it).test() }

    private val placement = "placement-preparation"
    private val String.json get() = codec.parseToJsonElement(this).jsonObject
    private val JsonObject.ok get() = getValue("ok").jsonPrimitive.boolean
    private val JsonObject.id get() = getValue("id").jsonPrimitive.content
    private val JsonObject.error get() = this["error"]?.jsonPrimitive?.contentOrNull
    private val JsonObject.change get() = this["change"]?.jsonPrimitive?.long
    private inline fun <reified T> JsonObject.read(): T = lenient.decodeFromJsonElement(this)
    private val lenient = Json { ignoreUnknownKeys = true }

    private fun DaylightStore.shelf(query: String = "", category: String? = null): TemplateShelf = codec.decodeFromString(templateLibrary(query, category))
    private fun DaylightStore.entry(id: String) = shelf().templates.single { it.id == id }
    private fun DaylightStore.read(id: String): Template = readTemplate(id).json.also { assertTrue(it.ok, "$it") }.getValue("template").jsonObject.read()
    private fun DaylightStore.preview(use: TemplateUse): TemplatePreview =
        previewTemplate(codec.encodeToString(TemplateUse.serializer(), use)).json.also { assertTrue(it.ok, "$it") }.read()
    private fun DaylightStore.send(use: TemplateUse) = addFromTemplate(codec.encodeToString(TemplateUse.serializer(), use)).json
    /** Previews and then adds, as the app does. */
    private fun DaylightStore.add(use: TemplateUse) = send(use.copy(key = preview(use).key))
    private fun JsonObject.good() = also { assertTrue(it.ok, "$it") }
    private fun DaylightStore.save(t: Template) = saveTemplate(codec.encodeToString(Template.serializer(), t)).json
    private fun DaylightStore.all(): Snapshot = codec.decodeFromString(snapshot())
    private fun Snapshot.under(root: String): List<Task> {
        val tree = Tree(tasks.associateBy { it.id })
        return tree.branch(root)
    }
    private fun List<Task>.named(title: String) = single { it.title == title }
    private fun Task.day() = (blocks.map { it.date } + listOfNotNull(deadline?.date)).min()
    private fun TemplatePreview.step(id: String) = steps.single { it.id == id }

    // The library

    @Test fun everyBuiltInAddsCleanly() = scenario {
        val before = snapshot().tasks.size
        for (entry in store.shelf().templates) {
            val shown = store.preview(TemplateUse(entry.id, start = "2027-01-04"))
            assertTrue(shown.steps.none { it.past }, entry.id)
            assertEquals("2027-01-04", shown.start, entry.id)
            val made = store.add(TemplateUse(entry.id, start = "2027-01-04")).good()
            val all = snapshot()
            val branch = all.under(made.id)
            assertEquals(entry.steps, branch.size, entry.id)
            assertEquals("2027-01-04", branch.mapNotNull { t -> runCatching { t.day() }.getOrNull() }.min(), entry.id)
            val ids = branch.map { it.id }.toSet()
            val template = TemplateLibrary.find(entry.id)!!.template
            assertEquals(template.dependencies.size, all.dependencies.count { it.from in ids && it.to in ids }, entry.id)
            assertTrue(branch.none { it.warning }, "${entry.id}: ${branch.filter { it.warning }.map { it.title }} start too early")
            assertEquals(template.tasks.sumOf { it.alerts.size }, branch.sumOf { it.alerts.size }, "${entry.id}: only the reminders it shows")
            // What the preview promised is what was saved.
            for (step in shown.steps) {
                val copy = branch.single { it.title == step.title && all.parentTitle(it) == shown.parentTitle(step) }
                assertEquals(step.deadline, copy.deadline ?: step.deadline.takeIf { copy.repeatRule != null }, "${entry.id} ${step.title}")
            }
            run(Undo)
            assertEquals(before, snapshot().tasks.size, entry.id)
            assertNull(store.entry(entry.id).addedAt, entry.id)
        }
        assertTrue(snapshot().templates.isEmpty(), "using a built-in does not save a copy of it")
    }
    private fun Snapshot.parentTitle(t: Task) = tasks.find { it.id == t.parentId }?.title
    private fun TemplatePreview.parentTitle(s: TemplateStep) = steps.find { it.id == s.parentId }?.title

    @Test fun theLibraryIsGroupedAndSearchable() = scenario {
        val all = store.shelf()
        assertEquals(40, all.templates.size)
        assertEquals(12, all.categories.size)
        assertEquals(all.categories.map { it.name }, all.templates.map { it.category }.distinct())
        assertEquals(4, store.shelf(category = "Students").templates.size)
        assertEquals(placement, store.shelf("plac").templates.first().id)
        assertTrue(placement in store.shelf("mock interview").templates.map { it.id }, "steps are searched too")
        assertEquals(setOf("room-maintenance", "laundry-routine", "hostel-budget", "hostel-meals"), store.shelf("hostel independent").templates.map { it.id }.toSet())
        assertTrue(store.shelf("zebra").templates.isEmpty())
        val task = run(CreateTask("Trip to Goa"))
        store.templateFromTask(task, null).json.good()
        val mine = store.shelf()
        assertEquals("My templates", mine.categories.first().name)
        assertEquals(listOf("Trip to Goa"), store.shelf(category = "My templates").templates.map { it.name })
        assertFalse(mine.templates.first().builtIn)
    }

    // The master plan's acceptance case

    @Test fun placementFromPreviewToUndo() = scenario {
        val other = run(CreateTask("Pay mess bill", deadline = Deadline("2026-12-20")))
        val first = store.preview(TemplateUse(placement, start = "2026-12-21"))
        assertEquals("2026-12-21" to "2027-02-14", first.start to first.deadline)
        assertEquals("Inbox", first.listName)
        val college = run(CreateList("College"))
        // A new start moves every date by the same number of days.
        val wanted = TemplateUse(placement, start = "2027-01-04", listId = college, skip = listOf("companies"))
        val shown = store.preview(wanted)
        for (step in shown.steps) if (step.blocks.isNotEmpty())
            assertEquals(LocalDate.parse(first.step(step.id).blocks.single().date).shift(14).toString(), step.blocks.single().date, step.title)
        assertEquals("College", shown.listName)
        assertEquals(setOf("companies", "company-list", "company-list-1", "company-list-2", "company-list-3", "company-notes", "company-seniors"),
            shown.steps.filter { !it.included }.map { it.id }.toSet(), "unticking a section drops its steps")
        assertEquals(listOf("List 15 companies you would like to join"), shown.step("sheet").unlinked)
        assertEquals(listOf("Write short notes on your top five"), shown.step("apply-2").unlinked)
        assertEquals(listOf("apply-1"), shown.step("apply-2").waitsOn)
        assertEquals(listOf(at("2027-01-18", "16:00")), shown.step("mock-1").reminders, "an hour before 5 PM on day 14")

        val before = snapshot()
        val made = store.send(wanted.copy(key = shown.key)).good()
        val copy = snapshot().under(made.id)
        assertEquals(shown.steps.count { it.included }, copy.size)
        assertTrue(copy.all { it.listId == college && !it.done })
        assertEquals("2027-02-28", copy.first().deadline?.date)
        assertEquals("2027-01-18", copy.named("Mock interview 1: your introduction and resume").day())
        val resume = copy.named("Fix the comments and export a PDF")
        assertTrue(resume.id in copy.named("Mock interview 1: your introduction and resume").blockedBy)
        assertTrue(copy.named("Daily coding practice").id !in copy.flatMap { it.blockedBy }, "practice holds nothing up")

        // Editing the original leaves the applied copy alone.
        val original = store.read(placement)
        store.save(original.copy(name = "My placement", tasks = original.tasks.map {
            if (it.id == "coding") it.copy(title = "Two problems a day") else it })).good()
        assertEquals(copy, snapshot().under(made.id))
        assertEquals("My placement", store.entry(placement).name)
        run(Undo)

        // One undo removes the whole application and nothing else.
        assertTrue(store.undoChange(made.change!!).json.ok)
        assertEquals(before.copy(canRedo = true), snapshot().copy(canUndo = before.canUndo))
        assertEquals("Pay mess bill", task(other).title)
    }
    private fun at(day: String, time: String) = LocalDate.parse(day).atTime(LocalTime.parse(time)).toInstant(TimeZone.of("Asia/Kolkata")).toEpochMilliseconds()

    @Test fun copiesStandAlone() = scenario {
        val a = store.add(TemplateUse(placement, start = "2027-01-04")).good().id
        val b = store.add(TemplateUse(placement, start = "2027-03-01", again = true)).good().id
        val all = snapshot()
        val one = all.under(a)
        val two = all.under(b)
        assertTrue(one.map { it.id }.intersect(two.map { it.id }.toSet()).isEmpty())
        assertTrue(one.flatMap { it.alerts + it.blocks }.map { if (it is Alert) it.id else (it as WorkBlock).id }
            .intersect(two.flatMap { t -> t.alerts.map { it.id } + t.blocks.map { it.id } }.toSet()).isEmpty())
        run(EditTask(one.named("Update LinkedIn to match your resume").id, title = "Changed"))
        assertEquals(two, snapshot().under(b))
    }

    // Preview

    @Test fun previewCanCountFromEitherEnd() = scenario {
        val exam = store.preview(TemplateUse("exam-preparation", deadline = "2027-02-10"))
        assertTrue(exam.byDeadline)
        assertEquals("2027-01-13" to "2027-02-10", exam.start to exam.deadline)
        assertEquals("2027-02-10", exam.step("root").deadline?.date)
        assertEquals(exam.steps, store.preview(TemplateUse("exam-preparation", start = "2027-01-13")).steps)
        val job = store.preview(TemplateUse(placement, deadline = "2027-02-28"))
        assertFalse(job.byDeadline)
        assertEquals("2027-01-04" to "2027-02-28", job.start to job.deadline)
        assertEquals("2026-12-15", store.preview(TemplateUse(placement)).start, "today, when no date was chosen")
        val both = store.previewTemplate("""{"id":"$placement","start":"2027-01-04","deadline":"2027-02-28"}""").json
        assertEquals("Choose a start date or a deadline, not both.", both.error)
    }

    @Test fun previewSavesNothing() = scenario {
        val before = store.snapshot()
        store.preview(TemplateUse(placement))
        assertEquals(before, store.snapshot())
        assertNull(store.lastChange())
    }

    @Test fun previewListsWhatIsAlreadyOver() = scenario {
        val shown = store.preview(TemplateUse("exam-preparation", deadline = "2027-01-05")) // starts on 8 December
        assertEquals("2026-12-08", shown.start)
        assertTrue(shown.step("topics").past && shown.step("plan").past)
        assertTrue(shown.step("read").past, "a repeat that began last week has missed dates already")
        assertFalse(shown.step("paper-1").past)
        assertTrue(shown.step("topics").reminders.isEmpty() && shown.step("read").reminders.all { it > now.toEpochMilliseconds() })
        assertFalse(store.preview(TemplateUse("exam-preparation", start = "2026-12-15")).steps.any { it.past }, "today is not over")
    }

    @Test fun previewShowsOverlapsWithExistingWork() = scenario {
        val lab = run(CreateTask("Lab viva", block = WorkBlock(date = "2027-01-18", time = "17:30", durationMin = 60)))
        run(CreateTask("Cricket", block = WorkBlock(date = "2027-01-04", time = "19:30", durationMin = 60), repeatRule = RepeatRule("weekly", "2027-01-04")))
        run(CreateTask("Ends as it starts", block = WorkBlock(date = "2027-01-28", time = "16:00", durationMin = 60)))
        run(CreateTask("Untimed", block = WorkBlock(date = "2027-01-18")))
        val shown = store.preview(TemplateUse(placement, start = "2027-01-04"))
        assertEquals(listOf(TemplateOverlap("Lab viva", lab, Deadline("2027-01-18", "17:30", "Asia/Kolkata", at("2027-01-18", "17:30")), 1)),
            shown.step("mock-1").overlaps)
        val coding = shown.step("coding").overlaps.single()
        assertEquals("Cricket" to 7, coding.title to coding.times, "each Monday of the seven weeks of practice")
        assertTrue(shown.step("mock-2").overlaps.isEmpty())
        assertTrue(store.preview(TemplateUse(placement, start = "2027-01-04", skip = listOf("mocks"))).step("mock-1").overlaps.isEmpty())
    }

    // Applying twice

    @Test fun aDoubleTapAddsOneCopy() = scenario {
        val use = TemplateUse("monthly-bills").let { it.copy(key = store.preview(it).key) }
        val first = store.send(use).good()
        val count = snapshot().tasks.size
        val second = store.send(use).good()
        assertEquals(first.id, second.id)
        assertNull(second.change, "nothing new to undo")
        assertEquals(count, snapshot().tasks.size)
        assertEquals(second.id, store.send(use.copy(again = true)).good().id)
        assertEquals(count, snapshot().tasks.size)
        assertFalse(store.send(TemplateUse("monthly-bills")).ok, "a key is needed")
    }

    @Test fun addingAgainAsksFirst() = scenario {
        assertNull(store.preview(TemplateUse(placement)).addedAt)
        val first = store.add(TemplateUse(placement)).good()
        val added = now.toEpochMilliseconds()
        now += 19.days // 3 January
        assertEquals(added, store.preview(TemplateUse(placement)).addedAt)
        assertEquals(added, store.entry(placement).addedAt)
        val refused = store.add(TemplateUse(placement))
        assertFalse(refused.ok)
        assertEquals("Already added on 15 Dec. Add another copy?", refused.error)
        assertEquals(added, refused.getValue("addedAt").jsonPrimitive.long)
        val second = store.add(TemplateUse(placement, again = true)).good()
        assertNotEquals(first.id, second.id)
        // Once the copies are gone there is nothing to ask about.
        run(DeleteTasks(listOf(first.id, second.id)))
        assertNull(store.preview(TemplateUse(placement)).addedAt)
        store.add(TemplateUse(placement)).good()
    }

    @Test fun aBackupRemembersWhatWasAdded() = scenario {
        val made = store.add(TemplateUse(placement)).good()
        assertEquals(placement, task(made.id).sourceTemplate)
        assertTrue(store.all().under(made.id).drop(1).all { it.sourceTemplate == null }, "only the main task")
        val file = backupResult(store.exportBackup(false, "1.3")).data!!
        run(DeleteTasks(listOf(made.id)))
        backupResult(store.restoreBackup(file, true))
        assertEquals(now.toEpochMilliseconds(), store.entry(placement).addedAt)
    }

    @Test fun everyWayOfAddingCounts() = scenario {
        val mine = store.templateFromTask(run(CreateTask("Pack for home", steps = listOf("Charger"))), null).json.good().id
        assertNull(store.entry(mine).addedAt)
        run(ApplyTemplate(mine))
        assertEquals(now.toEpochMilliseconds(), store.entry(mine).addedAt)
    }

    // The person's own templates

    @Test fun aCustomisedBuiltInResetsExactly() = scenario {
        val original = store.read(placement)
        assertEquals(TemplateLibrary.find(placement)!!.template, original)
        val steps = original.tasks.filter { it.id != "linkedin" }
        store.save(original.copy(name = "Placements", tasks = steps + Task("new", "Visit the careers office", parentId = "applications"))).good()
        val entry = store.entry(placement)
        assertTrue(entry.builtIn && entry.customised && !entry.updated)
        assertEquals("Students", entry.category)
        assertEquals("Placements", store.shelf(category = "Students").templates.single { it.id == placement }.name)
        assertEquals("Visit the careers office", store.read(placement).tasks.last().title)
        assertEquals(40, store.shelf().templates.size, "it takes the place of the original")
        restart()
        assertEquals("Placements", store.entry(placement).name)
        assertFalse(store.deleteTemplate(placement).json.ok)
        val reset = store.resetTemplate(placement).json.good()
        assertEquals(original, store.read(placement))
        assertFalse(store.entry(placement).customised)
        assertTrue(store.undoChange(reset.change!!).json.ok)
        assertEquals("Placements", store.entry(placement).name)
        // Putting everything back by hand is the same as a reset.
        store.save(original).good()
        assertFalse(store.entry(placement).customised)
        assertNull(store.resetTemplate(placement).json.good().change)
    }

    @Test fun anUpdateNeverOverwritesACustomisedOne() = database { db ->
        // Written by an older version of the app: version 0 stands for any version before this one.
        val old = TemplateLibrary.find("reading-plan")!!.template.copy(name = "My reading", version = 0)
        db.recordsQueries.putRecord("template:reading-plan", codec.encodeToString(Template.serializer(), old))
        val rig = Rig(db)
        assertEquals(old, rig.store.read("reading-plan"))
        assertTrue(rig.store.entry("reading-plan").updated)
        rig.store.save(old.copy(name = "Mine")).good()
        assertTrue(rig.store.entry("reading-plan").updated, "saving again does not claim the new version")
        rig.store.resetTemplate("reading-plan").json.good()
        assertEquals(TemplateLibrary.find("reading-plan")!!.template, rig.store.read("reading-plan"))
        assertFalse(rig.store.entry("reading-plan").updated)
        // A built-in that a later version no longer ships stays as the person's own.
        db.recordsQueries.putRecord("template:retired", codec.encodeToString(Template.serializer(), old.copy(id = "retired")))
        assertEquals("My templates", rig.store.entry("retired").category)
        assertFalse(rig.store.entry("retired").builtIn)
    }

    @Test fun ownTemplatesCanBeManaged() = scenario {
        val copy = store.duplicateTemplate("laundry-routine").json.good().id
        assertEquals("Laundry copy", store.entry(copy).name)
        assertFalse(store.entry(copy).builtIn)
        assertEquals("washer", store.entry(copy).icon)
        store.renameTemplate(copy, " PG laundry ").json.good()
        assertEquals("PG laundry", store.entry(copy).name)
        store.renameTemplate("laundry-routine", "Dhobi").json.good()
        assertTrue(store.entry("laundry-routine").customised)
        assertEquals("Built-in templates can’t be deleted. Reset it instead.", store.deleteTemplate("laundry-routine").json.error)
        assertFalse(store.resetTemplate(copy).json.ok)
        val gone = store.deleteTemplate(copy).json.good()
        assertTrue(store.shelf().templates.none { it.id == copy })
        assertFalse(store.readTemplate(copy).json.ok)
        assertTrue(store.undoChange(gone.change!!).json.ok)
        assertEquals("PG laundry", store.entry(copy).name)
        // The templates screen and the assistant that exist today still work with them.
        run(RenameTemplate(copy, "Renamed"))
        val made = run(ApplyTemplate(copy, anchor = "2027-01-04"))
        assertEquals("Laundry", task(made).title)
        run(DeleteTemplate(copy))
    }

    @Test fun savingChecksTheTemplate() = scenario {
        fun refused(t: Template) = store.save(t).also { assertFalse(it.ok) }.error
        val base = Template("", "Trip", listOf(Task("a", "Trip"), Task("b", "Pack", parentId = "a"), Task("c", "Leave", parentId = "a")),
            listOf(Dependency("b", "c")), "2026-12-15")
        assertEquals("Enter a name", refused(base.copy(name = " ")))
        assertEquals("Add at least one step.", refused(base.copy(tasks = emptyList())))
        assertEquals("Every step needs a name.", refused(base.copy(tasks = base.tasks.map { if (it.id == "b") it.copy(title = " ") else it })))
        assertEquals("Those tasks would end up waiting on each other.", refused(base.copy(dependencies = listOf(Dependency("b", "c"), Dependency("c", "b")))))
        assertNotNull(refused(base.copy(tasks = listOf(base.tasks[0], base.tasks[1].copy(parentId = "c"), base.tasks[2].copy(parentId = "b")))))
        assertEquals("Steps of a repeating task can’t have their own dates. Remove the date from “Pack” first.", refused(base.copy(tasks = listOf(
            base.tasks[0].copy(repeatRule = RepeatRule("weekly", "2026-12-15")), base.tasks[1].copy(deadline = Deadline("2026-12-16")), base.tasks[2]))))
        assertEquals("That template no longer exists.", refused(base.copy(id = "missing")))
        assertTrue(snapshot().templates.isEmpty())
        // Array order is the order shown, a link to a removed step goes with it, and progress never travels.
        val id = store.save(base.copy(tasks = listOf(base.tasks[0], base.tasks[2].copy(order = 9, done = true), base.tasks[1]),
            dependencies = base.dependencies + Dependency("gone", "b"))).good().id
        val saved = store.read(id)
        assertEquals(listOf("Leave" to 0, "Pack" to 1), saved.tasks.drop(1).map { it.title to it.order })
        assertEquals(base.dependencies, saved.dependencies)
        assertTrue(saved.tasks.none { it.done })
        // A new block and its reminder need no ids from the app.
        store.save(saved.copy(tasks = saved.tasks.map { if (it.title != "Pack") it else it.copy(
            blocks = listOf(WorkBlock(date = "2026-12-16", time = "18:00")), alerts = listOf(Alert(anchor = "block", offsetMin = -10))) })).good()
        val made = store.add(TemplateUse(id, start = "2027-01-04")).good().id
        val pack = snapshot().under(made).named("Pack")
        assertEquals("2027-01-05", pack.blocks.single().date)
        assertEquals(at("2027-01-05", "17:50"), store.alertWork().candidates.single { it.ownerId == pack.id }.fireAt)
    }

    @Test fun remindersFollowTheirDates() = scenario {
        val root = Task("r", "Gym", repeatRule = RepeatRule("weekly", "2026-12-15"), blocks = listOf(WorkBlock("b", "2026-12-15", "07:00")))
        val pack = Task("p", "Pack the bag", parentId = "r", alerts = listOf(Alert(anchor = "block", blockId = "b", offsetMin = -60)))
        val id = store.save(Template("", "Gym", listOf(root, pack), emptyList(), "2026-12-15")).good().id
        val shown = store.preview(TemplateUse(id, start = "2027-01-04"))
        assertEquals(listOf(at("2027-01-04", "06:00")), shown.step("p").reminders, "a step is reminded by its task's time")
        val made = store.add(TemplateUse(id, start = "2027-01-04")).good().id
        val step = snapshot().under(made).named("Pack the bag")
        assertEquals(at("2027-01-04", "06:00"), store.alertWork().candidates.filter { it.ownerId == step.id }.minOf { it.fireAt })
        // Removing the time removes the reminders that counted from it.
        store.save(store.read(id).let { t -> t.copy(tasks = t.tasks.map { it.copy(blocks = emptyList()) }) }).good()
        assertTrue(store.read(id).tasks.all { it.alerts.isEmpty() })
        assertEquals(listOf(0, 0, 56, 11, 29), listOf(id, "monthly-bills", placement, "assignment-submission", "exam-preparation")
            .map { store.entry(it).days }, "a routine has no length")
    }

    @Test fun aTaskBecomesATemplate() = scenario {
        val talk = run(CreateTask("Seminar talk", deadline = Deadline("2026-12-20", "11:00"), priority = "high", tags = listOf("college")))
        val slides = run(CreateTask("Slides", parentId = talk, block = WorkBlock(date = "2026-12-17", time = "18:00", durationMin = 90)))
        val print = run(CreateTask("Print", parentId = talk, deadline = Deadline("2026-12-19")))
        run(AddDependency(slides, print))
        run(CompleteTasks(listOf(slides), true))
        val id = store.templateFromTask(talk, "Talk").json.good().id
        val entry = store.entry(id)
        assertEquals(listOf("Talk", "My templates", 3, 4, true), listOf(entry.name, entry.category, entry.steps, entry.days, entry.byDeadline))
        val made = store.add(TemplateUse(id, deadline = "2027-01-20")).good().id
        val copy = snapshot().under(made)
        assertEquals(listOf("2027-01-20", "2027-01-17", "2027-01-19"), listOf("Seminar talk", "Slides", "Print").map { copy.named(it).day() })
        assertEquals("11:00", copy.first().deadline?.time)
        assertTrue(copy.none { it.done })
        assertEquals(listOf(copy.named("Slides").id), copy.named("Print").blockedBy)
        assertTrue(task(slides).done, "the task itself is untouched")
    }

    @Test fun aWholeListBecomesATemplate() = scenario {
        val list = run(CreateList("Goa trip"))
        assertEquals("Add a task to that list first.", store.templateFromList(list, null).json.error)
        val pack = run(CreateTask("Pack", listId = list, deadline = Deadline("2026-12-24"), steps = listOf("Clothes", "Charger")))
        val leave = run(CreateTask("Leave", listId = list, deadline = Deadline("2026-12-25", "06:00")))
        run(AddDependency(pack, leave))
        run(DeleteTasks(listOf(run(CreateTask("Thrown away", listId = list)))))
        run(CreateTask("Elsewhere"))
        val id = store.templateFromList(list, null).json.good().id
        val saved = store.read(id)
        assertEquals(listOf("Goa trip", "Pack", "Clothes", "Charger", "Leave"), saved.tasks.map { it.title })
        val made = store.add(TemplateUse(id, start = "2027-02-01")).good().id
        val copy = snapshot().under(made)
        assertEquals(listOf("2027-02-01", "2027-02-02"), listOf("Pack", "Leave").map { copy.named(it).day() })
        assertEquals(listOf(copy.named("Pack").id), copy.named("Leave").blockedBy)
    }

    // Size, clocks and calendars

    @Test fun twoHundredStepsInOneUndo() = scenario {
        val steps = listOf(Task("root", "Big move")) + (1..199).map { i ->
            Task("s$i", "Step $i", parentId = if (i % 10 == 0 || i < 10) "root" else "s${i / 10 * 10}",
                deadline = Deadline(LocalDate.parse("2027-01-01").shift(i).toString()), alerts = listOf(Alert(anchor = "deadline", time = "09:00")))
        }
        val links = (11..199).filter { it % 10 > 1 }.map { Dependency("s${it - 1}", "s$it") }
        val id = store.save(Template("", "Big move", steps, links, "2027-01-01")).good().id
        val before = snapshot()
        val made = store.add(TemplateUse(id, start = "2027-01-01")).good()
        assertEquals(200, snapshot().under(made.id).size)
        assertEquals(links.size, snapshot().dependencies.size)
        assertTrue(store.undoChange(made.change!!).json.ok)
        assertEquals(before.tasks to before.dependencies, snapshot().tasks to snapshot().dependencies)
        run(Redo)
        assertEquals(200, snapshot().under(made.id).size)
    }

    @Test fun datesSurviveClockChangesAndMonthEnds() = database { db ->
        val zone = TimeZone.of("America/New_York")
        val store = DaylightStore(db, Environment({ Instant.parse("2027-03-01T15:00:00Z") }, { zone }))
        fun one(day: String, time: String?) = Task("s$day$time", "Due $day $time", parentId = "root", deadline = Deadline(day, time))
        val walk = Task("walk", "Walk", parentId = "root", repeatRule = RepeatRule("daily", "2027-01-01", until = "2027-01-20"),
            blocks = listOf(WorkBlock("w", "2027-01-01", "07:00", durationMin = 30)))
        val id = store.save(Template("", "Dates", listOf(Task("root", "Dates"), one("2027-01-01", "02:30"), one("2027-01-15", "09:00"),
            one("2027-01-31", null), walk), emptyList(), "2027-01-01")).good().id
        fun local(d: Deadline) = Instant.fromEpochMilliseconds(d.epochMillis!!).toLocalDateTime(zone)
        // Clocks go forward at 2 AM on 14 March 2027.
        val spring = store.add(TemplateUse(id, start = "2027-03-14")).good().id
        val copy = store.all().under(spring)
        val gap = copy[1].deadline!!
        assertEquals("2027-03-14" to "03:00", gap.date to gap.time, "2:30 does not exist that night")
        assertEquals(LocalDateTime.parse("2027-03-28T09:00"), local(copy[2].deadline!!))
        assertEquals(Deadline("2027-04-13"), copy[3].deadline, "thirty days on, across a month of 31")
        val day = codec.decodeFromString<Plan>(store.plan("2027-03-20", "2027-03-20", null, null)).days.single().events.single()
        assertEquals("07:00", local(day.start).time.toString())
        // Days are counted, so the end of January lands on real dates in February and in a leap year.
        fun due(start: String) = store.preview(TemplateUse(id, start = start)).steps.mapNotNull { it.deadline?.date }
        assertEquals(listOf("2027-01-31", "2027-02-14", "2027-03-02"), due("2027-01-31"))
        assertEquals(listOf("2028-01-30", "2028-02-13", "2028-02-29"), due("2028-01-30"))
        val fall = store.preview(TemplateUse(id, start = "2027-10-31"))
        assertEquals("09:00", local(fall.steps[2].deadline!!).time.toString(), "after the clocks go back")
    }

    @Test fun monthlyRepeatsSkipNoMonth() = scenario {
        val made = store.add(TemplateUse("monthly-bills", start = "2027-01-31")).good().id
        val rent = snapshot().under(made).named("Pay rent")
        val days = (0..3).map { m ->
            val first = LocalDate(2027, 2, 1).plus(m, DateTimeUnit.MONTH)
            codec.decodeFromString<Plan>(store.plan("$first", "${first.plus(1, DateTimeUnit.MONTH).shift(-1)}", null, null))
                .days.flatMap { it.events }.filter { it.taskId == rent.id }.map { it.start.date }
        }
        assertEquals(listOf(emptyList(), listOf("2027-03-02"), listOf("2027-04-02"), listOf("2027-05-02")), days, "set-up ends on 5 February")
    }

    // Private

    @Test fun privateTemplatesStayPrivate() = scenario {
        unlock(true)
        val list = run(CreateList("Personal", isPrivate = true))
        val task = run(CreateTask("Clinic visit", listId = list, deadline = Deadline("2026-12-20")))
        val a = store.templateFromTask(task, null).json.good().id
        val b = store.templateFromList(list, "Clinic list").json.good().id
        val c = store.duplicateTemplate(a).json.good().id
        // The app cannot make it public by leaving a field out.
        store.save(store.read(a).copy(privateListId = null)).good()
        val laundered = store.save(store.read(a).copy(id = "", privateListId = null)).good().id
        val ids = listOf(a, b, c, laundered)
        assertTrue(ids.all { store.entry(it).isPrivate })
        val copy = store.add(TemplateUse(a, start = "2027-01-04")).good().id
        assertEquals(list, task(copy).listId, "without a list it goes back to its Private one")
        val bills = store.add(TemplateUse("monthly-bills", listId = list)).good().id
        unlock(false)
        assertTrue(store.shelf().templates.none { it.id in ids })
        assertTrue(store.shelf("clinic").templates.none { it.id in ids })
        for (id in ids) for (answer in listOf(store.readTemplate(id), store.duplicateTemplate(id), store.renameTemplate(id, "x"), store.deleteTemplate(id),
            store.addFromTemplate("""{"id":"$id","key":"00000000-0000-4000-8000-000000000000"}"""), store.previewTemplate("""{"id":"$id"}"""))) {
            assertEquals("Unlock Private first", answer.json.error)
            assertFalse("Clinic" in answer)
        }
        assertFalse(store.templateFromTask(task, null).json.ok || store.templateFromList(list, null).json.ok)
        // Nor does it say that a copy was added to a Private list.
        assertNull(store.entry("monthly-bills").addedAt)
        assertNull(store.preview(TemplateUse("monthly-bills")).addedAt)
        store.add(TemplateUse("monthly-bills")).good()
        assertFalse(store.previewTemplate("""{"id":"monthly-bills","listId":"$list"}""").json.ok)
        unlock(true)
        assertEquals("Pay rent", snapshot().under(bills).named("Pay rent").title)
    }

    @Test fun overlapsHideLockedPrivateWork() = scenario {
        unlock(true)
        val list = run(CreateList("Personal", isPrivate = true))
        val clinic = run(CreateTask("Clinic", listId = list, block = WorkBlock(date = "2027-01-18", time = "17:00", durationMin = 60)))
        assertEquals("Clinic", store.preview(TemplateUse(placement, start = "2027-01-04")).step("mock-1").overlaps.single().title)
        unlock(false)
        val request = codec.encodeToString(TemplateUse.serializer(), TemplateUse(placement, start = "2027-01-04"))
        val answer = store.previewTemplate(request)
        val hidden = answer.json.good().read<TemplatePreview>().step("mock-1").overlaps.single()
        assertEquals("Private task" to null, hidden.title to hidden.taskId)
        assertFalse("Clinic" in answer || clinic in answer || list in answer)
    }

    // Backups and older data

    @Test fun backupsCarryTemplatesBothWays() = scenario {
        val original = store.read(placement)
        store.save(original.copy(name = "Mine")).good()
        store.add(TemplateUse(placement, start = "2027-01-04")).good()
        val before = store.read(placement)
        val file = backupResult(store.exportBackup(false, "1.0")).data!!
        store.resetTemplate(placement).json.good()
        assertTrue(backupResult(store.restoreBackup(file, true)).ok)
        assertEquals(before, store.read(placement))
        assertTrue(store.entry(placement).customised)
    }

    @Test fun olderTemplatesKeepTheirText() = database { db ->
        val text = """{"id":"t","name":"Old","tasks":[{"id":"a","title":"Old"}],"dependencies":[],"anchor":"2026-12-01","privateListId":null,"lastUsedAt":null}"""
        val template = codec.decodeFromString(Template.serializer(), text)
        val saved = codec.encodeToString(Template.serializer(), template)
        assertTrue(listOf("summary", "icon", "tracker", "version").none { "\"$it\":" in saved }, saved)
        db.recordsQueries.putRecord("template:t", text)
        val store = Rig(db).store
        assertEquals("My templates", store.entry("t").category)
        store.add(TemplateUse("t", start = "2027-01-04")).good()
    }
}
