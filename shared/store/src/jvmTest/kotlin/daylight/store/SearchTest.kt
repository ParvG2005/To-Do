package daylight.store

import daylight.core.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.measureTime

/** One search for both apps, and the Smart Lists made from it. */
class SearchTest {
    private fun Phone.find(filter: SearchFilter): SearchResults = ok(store.search(codec.encodeToString(filter))).read("results")
    private fun Phone.ids(filter: SearchFilter) = find(filter).tasks.map { it.id }
    private fun Phone.titles(filter: SearchFilter) = snapshot().tasks.associate { it.id to it.title }.let { names -> ids(filter).map(names::getValue) }
    private fun Phone.smart(): List<SmartListView> = ok(store.smartLists()).read("smartLists")
    private fun Phone.saveList(input: SmartListInput) = store.saveSmartList(codec.encodeToString(input))
    private fun Phone.recent(): List<RecentView> = ok(store.recentSearches()).read("recent")
    private fun Phone.remember(kind: String, id: String, query: String = "") =
        ok(store.rememberSearch(codec.encodeToString(RecentItem(kind, id, query)))).getValue("saved").jsonPrimitive.boolean
    private fun block(day: Int, minutes: Int, time: String? = "09:00") = WorkBlock(date = "2026-12-$day", time = time, durationMin = minutes)

    @Test fun wordsAreFoundEverywhere() = onPhone {
        val uni = run(CreateList("Café plans"))
        val essay = run(CreateTask("Résumé essay", listId = uni, notes = "Ask Priya about the café"))
        val step = run(CreateTask("Outline", parentId = essay, tags = listOf("Cafe")))
        val link = run(CreateTask("Read", links = listOf("https://cafe.example/menu")))
        val first = run(CreateTask("Cafe booking"))
        val done = run(CreateTask("Cafe bill")); run(CompleteTasks(listOf(done), true))
        run(SaveTracker(TrackStarters.all("2026-12-15").first { it.starterKind == "water" }.copy(name = "Cafe visits")))
        val found = find(SearchFilter("  CAFÉ "))
        assertEquals(listOf(first, done), found.tasks.take(2).map { it.id }, "titles first, and open before done")
        assertEquals(setOf(essay, step, link), found.tasks.drop(2).map { it.id }.toSet())
        assertEquals(mapOf(first to "title", done to "title", essay to "notes", step to "tags", link to "links"), found.tasks.associate { it.id to it.where })
        assertEquals(listOf(essay), found.tasks.single { it.id == step }.parents)
        assertEquals(listOf(uni), found.lists)
        assertEquals(listOf("Cafe"), found.tags)
        assertEquals(1, found.trackers.size)
        assertEquals(listOf(essay), ids(SearchFilter("resume priya")), "every word, in any place")
        assertEquals(emptyList(), ids(SearchFilter("cafe zebra")))
        assertTrue(find(SearchFilter("exam")).templates.isNotEmpty())
        find(SearchFilter(" ")).let { assertEquals(SearchResults(emptyList()), it) }
        // A filter asks for tasks.
        find(SearchFilter("cafe", status = "open")).let { assertEquals(emptyList(), it.lists + it.tags + it.trackers); assertEquals(4, it.tasks.size) }
    }

    @Test fun everyFilter() = onPhone {
        val uni = run(CreateList("Uni"))
        val a = run(CreateTask("A", listId = uni, tags = listOf("Term"), priority = "high", deadline = Deadline("2026-12-14")))
        val b = run(CreateTask("B", listId = uni, block = block(18, 30)))
        val c = run(CreateTask("C")); val d = run(CreateTask("D"))
        run(AddDependency(c, d))
        val e = run(CreateTask("E", parentId = d))
        val gym = run(CreateTask("Gym", repeatRule = RepeatRule("weekly", "2026-12-16", weekdays = listOf(4))))
        fun check(expected: Set<String>, filter: SearchFilter) = assertEquals(expected, ids(filter).toSet(), "$filter")
        check(setOf(a, b), SearchFilter(listId = uni))
        check(setOf(c, d, e, gym), SearchFilter(listId = "inbox"))
        check(setOf(a), SearchFilter(tag = "term"))
        check(setOf(a), SearchFilter(priority = "high", listId = uni))
        check(setOf(a), SearchFilter(status = "overdue"))
        check(setOf(d, e), SearchFilter(status = "blocked"))
        check(setOf(a, b, c, gym), SearchFilter(status = "ready"))
        check(setOf(c, d, e), SearchFilter(status = "unplanned"))
        check(setOf(a), SearchFilter(end = "2026-12-14"))
        check(setOf(b, gym), SearchFilter(start = "2026-12-15"))
        check(setOf(gym), SearchFilter(days = 2))
        check(setOf(b, gym), SearchFilter(days = 7))
        check(setOf(b), SearchFilter(estimated = true))
        check(setOf(a, c, d, e, gym), SearchFilter(estimated = false))
        run(CompleteTasks(listOf(c), true))
        check(setOf(c), SearchFilter(status = "done"))
        check(setOf(d, e), SearchFilter(status = "unplanned"))
        assertEquals("Choose dates or a number of days, not both.", refused(store.search("""{"days":3,"start":"2026-12-15"}""")))
        assertEquals("Choose an end date after the start date.", refused(store.search("""{"end":"2026-12-10","start":"2026-12-15"}""")))
    }

    @Test fun minutesAvailable() = onPhone {
        val short = run(CreateTask("Short")); ok(store.setEstimate(short, 20))
        val planned = run(CreateTask("Planned", block = block(18, 45)))
        val both = run(CreateTask("Both", block = block(18, 45))); ok(store.setEstimate(both, 10))
        val allDay = run(CreateTask("All day", block = block(18, 30, null)))
        val unknown = run(CreateTask("Unknown"))
        val waiting = run(CreateTask("Waiting")); ok(store.setEstimate(waiting, 5)); run(AddDependency(unknown, waiting))
        val project = run(CreateTask("Project")); val step = run(CreateTask("Step", parentId = project))
        val done = run(CreateTask("Done")); ok(store.setEstimate(done, 5)); run(CompleteTasks(listOf(done), true))
        find(SearchFilter(minutes = 30)).let {
            assertEquals(setOf(short, both), it.tasks.map { hit -> hit.id }.toSet(), "what the person said comes before the planned length")
            assertEquals(setOf(allDay, unknown, step), it.unestimated.map { hit -> hit.id }.toSet(), "a project is not one piece of work")
        }
        assertEquals(setOf(short, both, planned), ids(SearchFilter(minutes = 45)).toSet())
        assertEquals("Enter up to 24 hours.", refused(store.search("""{"minutes":0}""")))
    }

    @Test fun resultsFollowTheTree() = onPhone {
        val second = run(CreateList("B")); val first = run(CreateList("A")); run(EditList(first, index = 0))
        val x = run(CreateTask("item x", listId = second)); val y = run(CreateTask("item y", listId = first))
        val z = run(CreateTask("item z", listId = first)); val y1 = run(CreateTask("item y1", parentId = y))
        val inbox = run(CreateTask("item inbox"))
        assertEquals(listOf(inbox, y, y1, z, x), ids(SearchFilter("item")))
    }

    @Test fun lockedPrivateIsNowhere() = onPhone {
        unlock(true)
        val hidden = run(CreateList("Personal secret", isPrivate = true))
        val task = run(CreateTask("secret diary", listId = hidden, tags = listOf("secret-tag"))); ok(store.setEstimate(task, 5))
        val plain = run(CreateTask("plain secret"))
        run(SaveTracker(TrackStarters.all("2026-12-15").first { it.starterKind == "water" }.copy(name = "secret tracker", isPrivate = true)))
        ok(saveList(SmartListInput(name = "Secrets", filter = SearchFilter("secret"))))
        ok(saveList(SmartListInput(name = "Personal", filter = SearchFilter(listId = hidden))))
        assertFalse(remember("task", task, "diary"), "nothing about Private is remembered, locked or not")
        assertFalse(remember("list", hidden)); assertFalse(remember("tag", "secret-tag"))
        assertTrue(remember("task", plain, "secret"))
        find(SearchFilter("secret")).let { assertEquals(2, it.tasks.size); assertEquals(1, it.lists.size); assertEquals(1, it.tags.size); assertEquals(1, it.trackers.size) }
        assertEquals(listOf(2, 1), smart().map { it.count })
        unlock(false)
        find(SearchFilter("secret")).let { assertEquals(listOf(plain), it.tasks.map { hit -> hit.id }); assertEquals(emptyList(), it.lists + it.tags + it.trackers) }
        assertEquals(emptyList(), ids(SearchFilter(listId = hidden)))
        assertEquals(emptyList(), ids(SearchFilter(minutes = 10)))
        assertEquals(listOf("Secrets" to 1), smart().map { it.name to it.count })
        assertEquals("Unlock Private first", refused(saveList(SmartListInput(name = "P", filter = SearchFilter(listId = hidden)))))
        // Moved into Private afterwards: gone from the recent items as well.
        unlock(true); run(MoveTasks(listOf(plain), listId = hidden))
        assertEquals(emptyList(), recent())
        assertFalse("secret" in store.recentSearches())
    }

    @Test fun recentItems() = onPhone {
        val ids = (1..12).map { run(CreateTask("Task $it", tags = listOf("t"))) }
        for (id in ids) assertTrue(remember("task", id, "ta"))
        assertTrue(remember("task", ids[5], "task 6"))
        val before = store.lastChange()
        assertEquals(10, recent().size)
        assertEquals(RecentView("task", ids[5], "task 6", "Task 6"), recent().first())
        assertEquals(1, recent().count { it.id == ids[5] })
        assertTrue(remember("tag", "t")); assertFalse(remember("tag", "nothing")); assertFalse(remember("list", "nothing"))
        run(DeleteTasks(listOf(ids[5])))
        assertFalse(recent().any { it.id == ids[5] })
        run(Undo)
        assertTrue(recent().any { it.id == ids[5] })
        restart()
        assertEquals("t", recent().first().name)
        ok(store.clearRecentSearches())
        assertEquals(emptyList(), recent())
        assertEquals(before, store.lastChange(), "looking something up is no undo step")
        remember("task", ids[0])
        val file = json(store.exportBackup(false, "1.3")).text("data")!!
        ok(store.restoreBackup(file, true))
        assertEquals(emptyList(), recent(), "they belong to this phone and the library before")
    }

    @Test fun smartListsAreOneUndoEach() = onPhone {
        val uni = run(CreateList("Uni"))
        run(CreateTask("Essay", listId = uni, tags = listOf("term"))); run(CreateTask("Call"))
        val a = ok(saveList(SmartListInput(name = " Term ", filter = SearchFilter(tag = "term")))).text("id")!!
        val b = ok(saveList(SmartListInput(name = "Uni", filter = SearchFilter(listId = uni)))).text("id")!!
        val c = ok(saveList(SmartListInput(name = "Open", filter = SearchFilter(status = "open")))).text("id")!!
        assertEquals(listOf("Term" to 1, "Uni" to 1, "Open" to 2), smart().map { it.name to it.count })
        fun undoes(what: String, change: () -> String) {
            val now = smart()
            ok(change())
            assertNotEquals(now, smart(), what)
            run(Undo); assertEquals(now, smart(), what); run(Redo)
        }
        undoes("rename") { store.saveSmartList("""{"id":"$a","name":"This term"}""") }
        undoes("filter") { store.saveSmartList("""{"id":"$c","filter":{"status":"done"}}""") }
        undoes("pin") { store.pinSmartList(b, true) }
        undoes("order") { store.orderSmartLists("""["$c","$a","$b"]""") }
        assertEquals(listOf(c, a, b), smart().map { it.id })
        undoes("delete") { store.deleteSmartList(c) }
        assertEquals(listOf("This term", "Uni"), smart().map { it.name })
        assertTrue(smart().last().pinned)
        assertEquals("Give the Smart List a name.", refused(saveList(SmartListInput(name = " ", filter = SearchFilter("x")))))
        assertEquals("Choose at least one filter or word.", refused(saveList(SmartListInput(name = "All", filter = SearchFilter(" ")))))
        assertEquals("Unknown Smart List", refused(store.deleteSmartList("nothing")))
        // They are read with smartLists() only.
        assertFalse("smartLists" in store.snapshot())
        run(RenameTag("term", "semester"))
        assertEquals("semester", smart().first().filter.tag)
        val file = json(store.exportBackup(false, "1.3")).text("data")!!
        run(DeleteList(uni))
        assertEquals(listOf(a), smart().map { it.id })
        run(DeleteNow(uni, true))
        assertFalse(uni in store.readRows().getValue("settings"))
        ok(store.restoreBackup(file, true))
        assertEquals(listOf("This term", "Uni"), smart().map { it.name })
    }

    @Test fun privateSmartListsStayOutOfAPublicBackup() = onPhone {
        unlock(true)
        val hidden = run(CreateList("Personal", isPrivate = true)); run(CreateTask("Diary", listId = hidden))
        ok(saveList(SmartListInput(name = "Mine", filter = SearchFilter(listId = hidden))))
        ok(saveList(SmartListInput(name = "Inbox", filter = SearchFilter(listId = "inbox"))))
        val file = json(store.exportBackup(false, "1.3")).text("data")!!
        ok(store.restoreBackup(file, true))
        assertEquals(listOf("Inbox"), smart().map { it.name })
    }

    @Test fun oneUndoForManyResults() = onPhone {
        val tasks = (1..3).map { run(CreateTask("Lab $it", tags = listOf("old", "keep"))) }
        val found = ids(SearchFilter("lab"))
        ok(store.editTasks(codec.encodeToString(TaskEdits(found, "high", listOf("new", "Keep"), listOf("OLD")))))
        assertEquals(setOf("high"), snapshot().tasks.map { it.priority }.toSet())
        assertEquals(setOf(listOf("keep", "new")), snapshot().tasks.map { it.tags }.toSet())
        run(Undo)
        assertEquals(setOf("none"), snapshot().tasks.map { it.priority }.toSet())
        assertEquals(setOf(listOf("old", "keep")), snapshot().tasks.map { it.tags }.toSet())
        run(CompleteTasks(found, true)); run(Undo)
        assertTrue(snapshot().tasks.none { it.done })
        assertEquals("Choose at least one task.", refused(store.editTasks("""{"ids":[],"priority":"low"}""")))
        ok(store.editTasks(codec.encodeToString(TaskEdits(tasks.take(1), removeTags = listOf("keep")))))
        assertEquals(listOf("old"), task(tasks[0]).tags)
    }

    @Test fun olderLibrariesSaveSmartLists() {
        for (version in 5L..7L) onUpgradedPhone(version, mapOf("settings" to """{"appearance":"dark"}""", "task:a" to codec.encodeToString(Task("a", "Essay")))) {
            assertEquals(emptyList(), smart(), "version $version")
            ok(saveList(SmartListInput(name = "Essays", filter = SearchFilter("essay"))))
            restart()
            assertEquals(1, smart().single().count)
            assertEquals("dark", snapshot().settings.appearance)
        }
    }

    /** The limit is far above what it takes, so a busy machine does not fail the build; read the printed times. */
    @Test fun fiveThousandTasks() = onPhone {
        db.transaction {
            repeat(8) { db.recordsQueries.putRecord("list:l$it", codec.encodeToString(TaskList("l$it", "List $it", "moss", "", order = it))) }
            repeat(5_000) { i -> db.recordsQueries.putRecord("task:t$i", codec.encodeToString(Task("t$i", "Task $i " + if (i % 7 == 0) "review" else "draft",
                notes = "Some words about résumé number $i and what to bring", listId = "l${i % 8}", order = i, tags = listOf("tag-${i % 12}"),
                repeatRule = if (i < 100) RepeatRule("daily", "2026-09-01") else null, blocks = if (i % 3 == 0) listOf(block(18, 45)) else emptyList()))) }
        }
        repeat(8) { ok(saveList(SmartListInput(name = "$it", filter = SearchFilter(tag = "tag-$it", status = "ready")))) }
        fun time(name: String, work: () -> Unit) {
            val median = List(9) { measureTime(work).inWholeMilliseconds }.sorted()[4]
            println("search $name median=${median}ms, reading the library alone=${measureTime { State(store.readRows()) }.inWholeMilliseconds}ms")
            assertTrue(median < 2_000, "$name took $median ms")
        }
        time("one letter") { find(SearchFilter("r")) }
        time("words") { find(SearchFilter("resume review")) }
        time("minutes") { find(SearchFilter(minutes = 60)) }
        time("eight Smart Lists") { smart() }
        time("recent") { recent() }
    }
}
