package daylight.store

import daylight.core.*
import kotlinx.serialization.encodeToString
import kotlin.io.encoding.Base64
import kotlin.test.*

internal fun backupResult(response: String, expected: Boolean = true): BackupResult {
    val result = codec.decodeFromString<BackupResult>(response)
    assertEquals(expected, result.ok, result.error)
    return result
}

private fun Rig.archive(privateItems: Boolean = false) = requireNotNull(
    backupResult(store.exportBackup(privateItems, "1.0")).data)

private fun String.files() = DaylightZip.read(Base64.decode(this))
private fun Map<String, ByteArray>.archive() = Base64.encode(DaylightZip.write(this))

internal fun Rig.checkBackupRoundTrip() {
    val list = run(CreateList("Trips"))
    val trip = run(CreateTask("Pack 🧳",list,tags = listOf("旅行","home"),notes = "Two\nlines"))
    val a = run(CreateTask("Books",parentId = trip))
    val b = run(CreateTask("Bag",parentId = trip))
    val c = run(CreateTask("Novel",parentId = a))
    run(MoveTasks(listOf(b),parentId = trip,index = 0))
    run(AddDependency(b,c))
    run(CompleteTasks(listOf(b),true))
    run(CompleteTasks(listOf(c),true))
    run(SaveTemplate(trip))
    run(SavePreset(trip,confirmed = true))
    val weekly = run(CreateTask("Practice",list,repeatRule = RepeatRule("weekly","2026-12-15",times = listOf("16:00")),
        alerts = listOf(Alert(anchor = "occurrence"))))
    run(EditOccurrence(weekly,"$weekly@2026-12-15T16:00","postponed",Deadline("2026-12-16","17:00")))
    val trash = run(CreateTask("Remember later"))
    run(DeleteTasks(listOf(trash)))
    run(Settings(appearance = "dark",firstWeekday = 3,timeFormat = "24",lockDelay = 300,
        capacity = List(7) { 120 + it },pauseLearning = true))
    val range = run(SaveRange("Next month",rollingDays = 30))
    val water = requireNotNull(snapshot().tracking).starters.single { it.starterKind == "water" }
    val tracker = run(SaveTracker(water.copy(goal = TrackGoal("custom",16.0,fieldId = "amount",rangeId = range))))
    run(LinkTracker(weekly,tracker,listOf(TrackValue("amount","1"))))
    run(ExcuseDays("2026-12-16","2026-12-20",tracker,"Break"))
    val log = run(LogEntry(tracker,quick = true))
    run(LogEntry(tracker,listOf(TrackValue("amount","3")),id = log))
    val deleted = run(LogEntry(tracker,quick = true))
    run(DeleteEntry(deleted))
    val expected = store.readRows()
    val data = archive()
    val preview = backupResult(store.inspectBackup(data))
    assertEquals(1,preview.trackers)
    assertEquals(1,preview.entries) // the deleted entry still travels in the file but isn't counted
    assertEquals("1.0",preview.appVersion)
    assertEquals(false,preview.includesPrivate)
    assertEquals("2026-12-15T04:30:00Z",preview.exportDate)
    val files = data.files()
    assertTrue("manifest.json" in files)
    assertFalse(files.keys.any { it.contains("operation") || it.contains("snooze") || it.contains("cursor") })
    assertEquals(expected,store.readRows())
    assertTrue(snapshot().canUndo)
    val stale = run(CreateTask("Doomed",deadline = Deadline("2026-12-20","15:00")))
    db.healthQueries.record("obsolete", 77L)
    val request = store.alertWork().candidates.first { it.ownerId == stale }
    assertTrue(store.respondToAlert(request,"snooze10",false))
    val previousRevision = store.ledger().revision
    backupResult(store.restoreBackup(data,false),false)
    assertTrue(stale in snapshot().tasks.map { it.id })
    backupResult(store.restoreBackup(data,true))
    assertEquals(expected,store.readRows())
    assertFalse(snapshot().canUndo || snapshot().canRedo)
    assertTrue(db.healthQueries.cursors().executeAsList().isEmpty())
    assertTrue(store.ledger().snoozes.isEmpty())
    assertEquals(previousRevision + 1,store.ledger().revision)
    assertEquals("reconcile",store.ledger().operations.single().action)
    assertEquals(0,task(b).order)
    assertEquals(1,task(a).order)
    assertTrue(task(trip).done)
    assertEquals(1,requireNotNull(snapshot().tracking).entries.single { it.id == log }.history.size)
    val restoredAlerts = store.alertWork().candidates
    assertTrue(restoredAlerts.isNotEmpty() && restoredAlerts.none { it.ownerId == stale })
    assertEquals(restoredAlerts.size,restoredAlerts.distinctBy { it.key }.size)
    restart(); restart()
    assertEquals(expected,store.readRows())
    assertEquals(restoredAlerts,store.alertWork().candidates)
    assertEquals(1,store.ledger().operations.size)
    run(Undo,false)
    run(Restore(trash))
    run(Restore(deleted))
}

internal fun Rig.checkBackupPrivacy() {
    unlock(true)
    val personal = run(CreateList("HIDDEN_LIST",isPrivate = true))
    val hidden = run(CreateTask("HIDDEN_TASK",personal,steps = listOf("HIDDEN_STEP"),notes = "HIDDEN_NOTE"))
    run(SaveTemplate(hidden,"HIDDEN_TEMPLATE"))
    val visible = run(CreateTask("Public work"))
    run(AddDependency(hidden,visible))
    val range = run(SaveRange("HIDDEN_RANGE",rollingDays = 7,listId = personal))
    val starters = requireNotNull(snapshot().tracking).starters
    val public = run(SaveTracker(starters.single { it.starterKind == "water" }.copy(
        goal = TrackGoal("custom",8.0,rangeId = range))))
    val secret = run(SaveTracker(starters.single { it.starterKind == "mood" }.copy(name = "HIDDEN_TRACKER")))
    run(LogEntry(secret,listOf(TrackValue("rating","3"),TrackValue("note","HIDDEN_VALUE"))))
    run(LinkTracker(visible,secret,listOf(TrackValue("rating","4"),TrackValue("note","HIDDEN_PREFILL"))))
    run(LinkTracker(hidden,public,listOf(TrackValue("amount","1"))))
    run(CompleteTasks(listOf(hidden),true))
    run(ExcuseDays("2026-12-16","2026-12-16",secret,"HIDDEN_EXCUSE"))
    val privateCopy = archive(true)
    val original = store.readRows()
    val filteredWhenUnlocked = archive()
    unlock(false)
    backupResult(store.exportBackup(true,"1.0"),false)
    val filtered = archive()
    assertEquals(filteredWhenUnlocked,filtered)
    val publicJson = filtered.files().values.joinToString { it.decodeToString() }
    for (label in listOf("HIDDEN_",personal,hidden,range,secret)) assertFalse(label in publicJson,label)
    backupResult(store.restoreBackup(filtered,true))
    assertEquals(listOf(visible),snapshot().tasks.map { it.id })
    assertTrue(snapshot().dependencies.isEmpty())
    val tracking = requireNotNull(snapshot().tracking)
    assertEquals(public,tracking.trackers.single().id)
    assertEquals("2026-12-15",tracking.trackers.single().goal?.start)
    assertEquals("2026-12-21",tracking.trackers.single().goal?.end)
    assertNull(tracking.entries.single().sourceId)
    assertTrue(tracking.links.isEmpty())
    unlock(true)
    backupResult(store.restoreBackup(privateCopy,true))
    assertEquals(original,store.readRows())
    assertFalse(snapshot().unlocked)
    assertTrue(snapshot().tasks.none { it.id == hidden })
    assertTrue(requireNotNull(snapshot().tracking).entries.none { it.trackerId == secret })
    assertEquals("Private",requireNotNull(snapshot().tracking).trackers.single { it.id == secret }.name)
    unlock(true)
    assertEquals("HIDDEN_TASK",task(hidden).title)
}

internal fun Rig.checkBackupRejection() {
    val id = run(CreateTask("Keep this task"))
    val original = store.readRows()
    val undo = db.recordsQueries.allOperations().executeAsList()
    val queue = store.ledger()
    val files = archive().files()
    fun rejected(data: String): BackupResult {
        backupResult(store.inspectBackup(data),false)
        val result = backupResult(store.restoreBackup(data,true),false)
        assertEquals(original,store.readRows())
        assertEquals(undo,db.recordsQueries.allOperations().executeAsList())
        assertEquals(queue,store.ledger())
        return result
    }
    rejected("invalid!")
    rejected(Base64.encode(ByteArray(0)))
    val raw = DaylightZip.write(files)
    rejected(Base64.encode(raw.copyOf(raw.size - 5)))
    raw[47] = (raw[47].toInt() xor 1).toByte()
    rejected(Base64.encode(raw))
    rejected((files - "settings.json").archive())
    rejected((files + ("../tasks.json" to "[]".encodeToByteArray())).archive())
    rejected((files + ("tasks.json" to """[{"id":"$id","title":"T","parentId":"$id"}]""".encodeToByteArray())).archive())
    rejected((files + ("tasks.json" to """[{"id":"x","title":"X"},{"id":"x","title":"Y"}]""".encodeToByteArray())).archive())
    rejected((files + ("settings.json" to """{"firstWeekday":12}""".encodeToByteArray())).archive())
    val manifest = codec.decodeFromString<BackupManifest>(files.getValue("manifest.json").decodeToString())
    val newer = files + ("manifest.json" to codec.encodeToString(manifest.copy(schemaVersion = 100)).encodeToByteArray())
    assertTrue(rejected(newer.archive()).error.orEmpty().contains("newer"))
    val future = files + ("manifest.json" to """{"schemaVersion":99,"newField":true}""".encodeToByteArray())
    assertTrue(rejected(future.archive()).error.orEmpty().contains("newer"))
    val older = mapOf(
        "manifest.json" to codec.encodeToString(manifest.copy(schemaVersion = 1)).encodeToByteArray(),
        "tasks.json" to """[{"id":"old","title":"Old task","done":true}]""".encodeToByteArray()
    )
    backupResult(store.restoreBackup(older.archive(),true))
    assertEquals(1,task("old").completed)
    assertEquals("system",snapshot().settings.appearance)
    assertTrue(requireNotNull(snapshot().tracking).entries.isEmpty())
}
