package daylight.store

import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.*
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64

@Serializable
internal data class BackupManifest(
    val appVersion: String,
    val schemaVersion: Int,
    val exportDate: String,
    val includesPrivate: Boolean = false
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class BackupResult(
    val ok: Boolean, val error: String? = null, val data: String? = null,
    val appVersion: String? = null, val schemaVersion: Int? = null, val exportDate: String? = null,
    val includesPrivate: Boolean? = null, val tasks: Int? = null, val lists: Int? = null,
    val trackers: Int? = null, val entries: Int? = null,
    /** True when the file holds a name from Profile. */
    @EncodeDefault(NEVER) val includesProfile: Boolean? = null
)

private class BackupError(message: String) : Exception(message)
// Match the document picker limit before passing the archive across the Swift bridge.
private const val MAX_ARCHIVE_BYTES = 128 * 1024 * 1024
private const val MAX_BASE64_CHARS = ((MAX_ARCHIVE_BYTES + 2) / 3) * 4
private const val SIZE_ERROR = "This file is larger than the 128 MB Daylight backup limit."
@Serializable private data class VersionProbe(val schemaVersion: Int)
private val manifestProbe = Json { ignoreUnknownKeys = true }

private fun backupResponse(block: () -> BackupResult): String = try {
    codec.encodeToString(block())
} catch (error: BackupError) {
    codec.encodeToString(BackupResult(false, error.message))
} catch (_: Exception) {
    // Do not include raw decoder diagnostics, filenames or private payloads in messages.
    codec.encodeToString(BackupResult(false, "Couldn’t read or save this Daylight file. Your data hasn’t changed."))
}

private val backupVersion get() = DaylightDatabase.Schema.version.toInt()
private val members = setOf("manifest.json", "tasks.json", "lists.json", "templates.json", "presets.json",
    "dependencies.json", "ranges.json", "occurrences.json", "memory.json", "forgotten.json",
    "trackers.json", "entries.json", "trackerLinks.json", "excuses.json", "settings.json")
/** Only in a backup that was asked to include the name. */
private const val PROFILE = "profile.json"
/** Only in a backup that has any. */
private const val FOCUS_TIMES = "focus.json"
private val optional = setOf(PROFILE, FOCUS_TIMES)

private inline fun <reified T> json(value: T) = codec.encodeToString(value).encodeToByteArray()

/** Serialize domain records, never the SQL journal, health cursors or device scheduling state. */
private class Backup(val manifest: BackupManifest, val state: State, val profile: Profile? = null) {
    fun report(data: String? = null) = with(manifest) {
        BackupResult(true, data = data, appVersion = appVersion, schemaVersion = schemaVersion,
            exportDate = exportDate, includesPrivate = includesPrivate,
            // Counts describe what the person will see; items in Recently Deleted travel in the file but aren't counted.
            tasks = state.tasks.values.count { it.deletedAt == null },
            lists = state.lists.values.count { it.deletedAt == null },
            trackers = state.trackers.values.count { it.deletedAt == null },
            entries = state.trackEntries.values.count { it.deletedAt == null }, includesProfile = true.takeIf { profile != null })
    }

    fun encode(): String = with(state) {
        val files = linkedMapOf(
            "manifest.json" to json(manifest), "lists.json" to json(lists.values.toList()),
            "tasks.json" to json(tasks.values.toList()), "templates.json" to json(templates.values.toList()),
            "presets.json" to json(presets.values.toList()), "dependencies.json" to json(edges.values.toList()),
            "ranges.json" to json(ranges.values.toList()), "occurrences.json" to json(exceptions.values.toList()),
            "memory.json" to json(memory.values.toList()), "forgotten.json" to json(forgotten.toList()),
            "trackers.json" to json(trackers.values.toList()), "entries.json" to json(trackEntries.values.toList()),
            "trackerLinks.json" to json(trackLinks.values.toList()), "excuses.json" to json(excuses.values.toList()),
            "settings.json" to json(preferences)
        )
        check(files.keys == members)
        profile?.let { files[PROFILE] = json(it) }
        if (focusTimes.isNotEmpty()) files[FOCUS_TIMES] = json(focusTimes.values.toList())
        if (DaylightZip.encodedSize(files) > MAX_ARCHIVE_BYTES) throw BackupError(SIZE_ERROR)
        Base64.encode(DaylightZip.write(files))
    }
}

/** Project the whole relational closure, not just the main lists and tracker arrays. */
private fun State.excludePrivate(env: Environment) {
    val privateLists = lists.values.filter { it.isPrivate }.mapTo(hashSetOf()) { it.id }
    val privateTasks = tasks.values.filter { it.listId in privateLists }.mapTo(hashSetOf()) { it.id }
    val privateTrackers = trackers.values.filter { it.isPrivate }.mapTo(hashSetOf()) { it.id }
    if (privateLists.isEmpty() && privateTrackers.isEmpty()) return
    val privateTitles = privateTasks.mapNotNull { tasks[it]?.title }.toSet()
    val privatePatterns = privateTitles.mapTo(hashSetOf()) { "pattern/" + keyFor(it) }
    val hiddenRanges = ranges.values.filter { it.listId in privateLists }.associateBy { it.id }
    fun scrubGoal(goal: TrackGoal?): TrackGoal? {
        val removed = hiddenRanges[goal?.rangeId] ?: return goal
        val (start, end) = removed.dates(env.today())
        return goal?.copy(rangeId = null, start = start.toString(), end = end.toString())
    }
    fun scrubPreset(p: Preset): Preset = p.copy(
        trackerLink = p.trackerLink?.takeUnless { it.trackerId in privateTrackers || it.taskId in privateTasks },
        prerequisites = p.prerequisites.filterNot { it in privateTitles },
        steps = p.steps.filterNot { it in privateTitles }
    )
    preferences = preferences.copy(goals = preferences.goals.filterNot(::isPrivate),
        smartLists = preferences.smartLists.filterNot { it.filter.listId in privateLists },
        trackerChoices = preferences.trackerChoices.filterKeys { it !in privateTrackers })
    lists.keys.removeAll(privateLists)
    tasks.keys.removeAll(privateTasks)
    tasks.replaceAllValues(::withoutPrivateSource)
    fun scrubTask(task: Task) = task.copy(
        parentId = task.parentId?.takeUnless(privateTasks::contains),
        blockedBy = task.blockedBy.filterNot(privateTasks::contains)
    )
    tasks.replaceAllValues(::scrubTask)
    templates.entries.removeAll { (_, t) -> t.privateListId in privateLists ||
        t.tasks.any { it.listId in privateLists || it.id in privateTasks || it.parentId in privateTasks } }
    templates.replaceAllValues { it.copy(tasks = it.tasks.map(::scrubTask)) }
    edges.entries.removeAll { it.value.from in privateTasks || it.value.to in privateTasks }
    ranges.keys.removeAll(hiddenRanges.keys)
    exceptions.entries.removeAll { it.value.taskId in privateTasks }
    focusTimes.entries.removeAll { it.value.taskId in privateTasks }
    exceptions.replaceAllValues { it.copy(completedSteps = it.completedSteps.filterNot(privateTasks::contains)) }
    trackers.keys.removeAll(privateTrackers)
    trackers.replaceAllValues { t -> t.copy(goal = scrubGoal(t.goal),
        revisions = t.revisions.map { it.copy(goal = scrubGoal(it.goal)) }) }
    trackEntries.entries.removeAll { it.value.trackerId in privateTrackers }
    trackEntries.replaceAllValues { e ->
        if (e.source == "task" && e.sourceId?.substringBefore('@') in privateTasks)
            e.copy(source = "manual", sourceId = null) else e
    }
    trackLinks.entries.removeAll { it.key in privateTasks || it.value.trackerId in privateTrackers }
    excuses.entries.removeAll { it.value.trackerId in privateTrackers }
    presets.entries.removeAll { it.value.listId in privateLists || it.value.trackerLink?.taskId in privateTasks }
    presets.replaceAllValues(::scrubPreset)
    memory.entries.removeAll { (_, record) ->
        record.value.listId in privateLists || record.value.id in privatePatterns ||
            record.samples.isNotEmpty() && record.samples.all { it.taskId in privateTasks || it.setup.listId in privateLists }
    }
    memory.replaceAllValues { r ->
        val samples = r.samples.filterNot { it.taskId in privateTasks || it.setup.listId in privateLists }
            .map { it.copy(setup = scrubPreset(it.setup)) }
        r.copy(value = scrubPreset(r.value), samples = samples)
    }
    forgotten.removeAll(privatePatterns)
}

private inline fun <T> MutableMap<String,T>.replaceAllValues(transform: (T) -> T) {
    entries.forEach { it.setValue(transform(it.value)) }
}

internal fun DaylightStore.makeBackup(includePrivate: Boolean, includeProfile: Boolean, unlocked: Boolean, version: String): String = backupResponse {
    if (includePrivate && !unlocked) throw BackupError("Unlock Private before exporting Private items.")
    require(version.isNotBlank())
    val (state, profile) = db.transactionWithResult { State(readRows()) to if (includeProfile) db.loadProfile() else null }
    if (!includePrivate) state.excludePrivate(env)
    val backup = Backup(BackupManifest(version, backupVersion, env.now().toString(), includePrivate), state, profile)
    backup.report(backup.encode())
}

private fun ByteArray.utf8() = decodeToString(throwOnInvalidSequence = true)

private inline fun <reified T> Map<String,ByteArray>.load(
    name: String, destination: MutableMap<String,T>, key: (T) -> String
) {
    val file = get(name) ?: return
    for (record in codec.decodeFromString<List<T>>(file.utf8())) {
        val id = key(record)
        require(id.isNotBlank() && id !in destination)
        destination[id] = record
    }
}

private fun decodeBackup(data: String, env: Environment): Backup {
    if (data.length > MAX_BASE64_CHARS) throw BackupError(SIZE_ERROR)
    val bytes = Base64.decode(data)
    if (bytes.size > MAX_ARCHIVE_BYTES) throw BackupError(SIZE_ERROR)
    val files = DaylightZip.read(bytes)
    val rawManifest = files.getValue("manifest.json").utf8()
    // Read the version first so a newer manifest may introduce additional fields
    // without changing an actionable update message into a corruption warning.
    if (manifestProbe.decodeFromString<VersionProbe>(rawManifest).schemaVersion > backupVersion)
        throw BackupError("This backup was made with a newer version of Daylight. Update Daylight to restore it.")
    val manifest = codec.decodeFromString<BackupManifest>(rawManifest)
    require(manifest.schemaVersion in 1..backupVersion && manifest.appVersion.isNotBlank())
    Instant.parse(manifest.exportDate)
    require(files.keys.all { it in members || it in optional } && "tasks.json" in files)
    if (manifest.schemaVersion == backupVersion) require(files.keys - optional == members)
    val state = State(emptyMap())
    with(state) {
        files.load("lists.json", lists) { it.id }
        files.load("tasks.json", tasks) { it.id }
        files.load("templates.json", templates) { it.id }
        files.load("presets.json", presets) { it.id }
        files.load("dependencies.json", edges) { it.from + "/" + it.to }
        files.load("ranges.json", ranges) { it.id }
        files.load("occurrences.json", exceptions) { it.id }
        files.load("memory.json", memory) { it.value.id }
        files.load("trackers.json", trackers) { it.id }
        files.load("entries.json", trackEntries) { it.id }
        files.load("trackerLinks.json", trackLinks) { it.taskId }
        files.load("excuses.json", excuses) { it.id }
        files.load(FOCUS_TIMES, focusTimes) { it.id }
        files["forgotten.json"]?.let { forgotten.addAll(codec.decodeFromString<List<String>>(it.utf8())) }
        files["settings.json"]?.let { preferences = codec.decodeFromString(it.utf8()) }
        if (!manifest.includesPrivate) require(lists.values.none { it.isPrivate } && trackers.values.none { it.isPrivate })
        // Older domain records are additive. Missing fields use the defaults of
        // the same serializers as SQL migrations. Version one had no roll-ups.
        if (manifest.schemaVersion == 1) {
            validateForest(tasks, edges.values)
            Tree(tasks).recompute(tasks, env.now().toEpochMilliseconds())
        }
        validateBackup(env)
    }
    return Backup(manifest, state, files[PROFILE]?.let { codec.decodeFromString<Profile>(it.utf8()).checked() })
}

internal fun DaylightStore.readBackup(data: String, replace: Boolean, confirmed: Boolean): String = backupResponse {
    if (replace && !confirmed) throw BackupError("Confirm that the backup will replace all your data.")
    val backup = decodeBackup(data, env)
    if (replace) {
        val state = backup.state
        val now = env.now().toEpochMilliseconds()
        val expired = state.trackingTrash(now - 30 * DAY) +
            state.tasks.values.filter { it.trashRoot && requireNotNull(it.deletedAt) <= now - 30 * DAY }.map { it.id } +
            state.lists.values.filter { it.deletedAt != null && requireNotNull(it.deletedAt) <= now - 30 * DAY }.map { it.id }
        if (expired.isNotEmpty()) {
            val editor = Editor(state, env, true)
            expired.forEach { editor.purge(it) }
            state.trackLinks.keys.retainAll(state.tasks.keys)
        }
        val rows = state.records()
        writeTransaction {
            // A failed write rolls back the old library, undo stack, search index,
            // health import state and alert queue together. A crash after commit
            // leaves a single durable reconcile operation for the next launch.
            val previousRevision = ledger().revision
            db.recordsQueries.clearUndo()
            db.recordsQueries.clearTagIndex()
            db.recordsQueries.clearLibrary()
            db.draftQueries.clear()
            db.forgetFocus()
            db.forgetRecent()
            backup.profile?.let(db::storeProfile)
            db.markHistory(state, env, again = true)
            db.healthQueries.clearCursors()
            db.notificationsQueries.clearDeviceRequests()
            rows.forEach { (key, value) -> db.recordsQueries.putRecord(key, value) }
            state.tasks.values.forEach { task -> task.tags.distinct().forEach { db.recordsQueries.addTag(task.id, it) } }
            db.notificationsQueries.store("alerts", codec.encodeToString(AlertLedger(revision = previousRevision)))
            invalidateAlerts(emptyMap(), rows)
            // Never let a pre-restore unlock expose another library to a query
            // observer. The platform lock is reset independently by the caller.
            setUnlocked(false)
        }
    }
    backup.report()
}
