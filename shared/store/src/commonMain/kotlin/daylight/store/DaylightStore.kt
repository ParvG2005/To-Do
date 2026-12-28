package daylight.store

import app.cash.sqldelight.coroutines.asFlow
import daylight.core.*
import daylight.db.DaylightDatabase
import daylight.db.Operation
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.coroutines.flow.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.jvm.JvmOverloads

internal const val DAY = 86400000L

@Serializable private data class Response(val ok: Boolean, val id: String? = null, val error: String? = null)
/** A refusal the app can act on, with what it needs to ask. */
internal class Refused(message: String, val more: Map<String, JsonElement>) : IllegalArgumentException(message)

/** A task whose last open prerequisite was resolved by the command that produced this result. */
@Serializable data class ReadyTask(val id: String, val title: String, val readyToStart: Boolean = false)

class DaylightStore @JvmOverloads internal constructor(
    internal val db: DaylightDatabase,
    internal val env: Environment = Environment(),
    private val permanentlyLocked: Boolean = false,
    private val projectionSource: (() -> State)? = null,
    private val reserveWriter: () -> Unit = {}
) {
    private val queries = db.recordsQueries
    private val unlocked = MutableStateFlow(false)
    private val parser = DateParser(env, ranges = true)
    private val assistant = AssistantSession(this)

    /** Reserve the writer before reading the state a mutation depends on. Read-only
     * projections keep their ordinary transactions and can run alongside a writer. */
    internal fun <T> writeTransaction(block: () -> T): T = db.transactionWithResult {
        reserveWriter()
        block()
    }

    /** The hosted model this app talks to. Set it from the server's channel before the first request; it decides
     * the request limit, prompt window and reply reserve. Until then the app plans for the small model. */
    @kotlin.concurrent.Volatile var assistantModel: AssistantModel = AssistantModel.SMALL

    fun assistantContext(request: String): String = assistant.context(request)
    /** Count the fully rendered, non-thinking chat prompt, including its generation prefix.
     * An empty array means the request must stay out of inference. */
    fun assistantModelMessages(request: String, responseTokens: Int, countPromptTokens: (String) -> Int): String {
        // Rich libraries can retrieve more candidates than the input allowance holds. Trim the weakest
        // ones until the prompt fits; the answer is later checked against the same trimmed input.
        for (level in 0..AssistantFit.MAX_LEVEL) {
            val input = assistant.context(request, level)
            if (input == "{}" || "<|" in input) return "[]"
            val messages = AssistantPrompt.messages(AssistantIds.of(input).prompt, responseTokens, assistantModel.window,
                countPromptTokens)
            if (messages != "[]") return messages.also { assistant.rememberFit(request, level) }
        }
        assistant.rememberFit(request, 0)
        return "[]"
    }

    /** What to say when [assistantModelMessages] can't fit [request]: a long list is not a long message. */
    fun assistantTooLong(request: String): String =
        if (assistantRequestLength(request) <= assistantModel.requestLimit && AssistantWholeList.asked(listOf(request)))
            "That list has more tasks than I can read at once. Name the ones you mean, or change them in the list."
        else assistantModel.tooLong

    /** The constrained-decoding grammar for [messages] from [assistantModelMessages]: "gbnf" for llama.cpp,
     * "regex" for llguidance. It allows only the trained reply shape and the IDs those messages showed. */
    fun assistantModelGrammar(messages: String, format: String): String {
        require(format == "gbnf" || format == "regex") { "Unknown grammar format" }
        val grammar = AssistantGrammar.of(messages)
        return if (format == "gbnf") grammar.gbnf else grammar.regex
    }

    fun assistantPreview(request: String): String = assistant.preview(request)
    fun assistantModelPreview(request: String, response: String, schemaVersion: Int): String =
        assistant.preview(request, response, schemaVersion)
    fun assistantDrop(proposal: String, index: Int): String = assistant.drop(proposal, index)
    fun assistantApply(proposal: String): String = assistant.apply(proposal)
    fun assistantCancel() = assistant.cancel()
    /** Starts a new conversation, so the next request no longer sees the earlier exchanges. */
    fun assistantForget() = assistant.forget()

    init {
        db.transaction {
            val now = env.now().toEpochMilliseconds()
            queries.compact(now - 90 * DAY)
            val rows = readRows()
            val state = State(rows)
            val expired = state.trackingTrash(now - 30 * DAY) + state.tasks.values.filter { it.trashRoot && it.deletedAt!! <= now - 30 * DAY }.map { it.id } +
                state.lists.values.filter { it.deletedAt?.let { d -> d <= now - 30 * DAY } == true }.map { it.id }
            if (expired.isNotEmpty()) {
                val editor = Editor(state, env, true)
                expired.forEach { editor.purge(it) }
                commit(rows, state.records(), editor, "purge")
            }
            db.markHistory(state, env)
            keepFocus()
        }
    }

    fun setUnlocked(unlocked: Boolean) { this.unlocked.value = unlocked && !permanentlyLocked }

    // Only identifiers and opted-in Health types are available to the background importer.
    fun healthImports(): String = db.transactionWithResult {
        val cursors = db.healthQueries.cursors().executeAsList().associate { it.trackerId to it.throughMillis }
        val imports = State(readRows()).trackers.values.filter { it.healthRead && !it.archived && it.deletedAt == null }
            .map { HealthImport(it.id, requireNotNull(it.starterKind), cursors[it.id]) }
        codec.encodeToString(imports)
    }

    /** Same local occurrence identities as reminders. A future or unscheduled log is never a due dose. */
    fun adherence(trackerId: String, start: String, end: String): String = db.transactionWithResult {
        val state = State(readRows())
        val tracker = state.trackers[trackerId]
        val rule = tracker?.repeatRule
        val first = LocalDate.parse(start)
        val last = LocalDate.parse(end)
        if (tracker == null || rule == null || tracker.starterKind != "medication" ||
            tracker.isPrivate && !unlocked.value || tracker.deletedAt != null || first.daysUntil(last) !in 0..366)
            return@transactionWithResult "[0,0]"
        val takenId = tracker.fields.firstOrNull { it.role == "medicationTaken" }?.id
        val recorded = state.trackEntries.values.filter { it.trackerId == trackerId &&
            it.deletedAt == null && takenId != null && it.value(takenId) == "true" }.mapNotNull { it.sourceId }.toSet()
        val zone = env.zone()
        val now = env.now().toEpochMilliseconds()
        val due = Recurrence.expand(tracker.id, rule, first.shift(-1), last.shift(1), zone)
            .filter { it.start.localDate(zone) in first..last && it.start.moment(zone) <= now }
        codec.encodeToString(listOf(due.count { it.id in recorded }, due.size))
    }

    fun exportBackup(includePrivate: Boolean, appVersion: String): String =
        exportBackup(includePrivate, false, appVersion)

    /** With [includeProfile] the file also holds the name from Profile; without it, the name stays on this phone. */
    fun exportBackup(includePrivate: Boolean, includeProfile: Boolean, appVersion: String): String =
        makeBackup(includePrivate, includeProfile, unlocked.value, appVersion)

    fun inspectBackup(data: String): String = readBackup(data, replace = false, confirmed = false)

    fun restoreBackup(data: String, confirmed: Boolean): String = readBackup(data, replace = true, confirmed = confirmed)

    fun snapshot(): String = codec.encodeToString(snapshotValue())

    // Only read projections may share this source. Editors always start from new,
    // transaction-local records and apply the privacy policy at the point of use.
    internal fun projectionState() = projectionSource?.invoke() ?: State(readRows())

    internal fun snapshotValue(): Snapshot = db.transactionWithResult {
        val history = queries.historyFlags(env.now().toEpochMilliseconds() - 30 * DAY).executeAsList()
        projectionState().snapshot(env, unlocked.value, 0L in history, 1L in history)
    }

    internal fun invalidations(): Flow<Unit> = combine(queries.allRecords().asFlow(), unlocked) { _, _ -> Unit }
    fun observe(): Flow<String> = invalidations().map { snapshot() }.distinctUntilChanged()

    internal fun planValue(start: String, end: String, listId: String?, tag: String?): Plan =
        projectionState().planner(env).plan(LocalDate.parse(start), LocalDate.parse(end), listId, tag, unlocked.value)

    fun plan(start: String, end: String, listId: String?, tag: String?): String = try {
        codec.encodeToString(planValue(start, end, listId, tag))
    } catch (e: IllegalArgumentException) {
        codec.encodeToString(Response(false, error = e.message))
    }

    /** Resolve the occurrence a calendar row opened, which can differ from the next checkbox target. */
    fun occurrence(id: String, occurrenceId: String): Occurrence? = db.transactionWithResult {
        val state = State(readRows())
        val task = state.tasks[id] ?: return@transactionWithResult null
        if (task.deletedAt != null || (!unlocked.value && state.lists[task.listId]?.isPrivate == true))
            return@transactionWithResult null
        runCatching { SeriesEngine(env, state.exceptions).find(task, occurrenceId) }.getOrNull()
    }

    fun preview(rule: String): String = runCatching {
        val schedule = codec.decodeFromString<RepeatRule>(rule)
        val first = maxOf(env.today(), LocalDate.parse(schedule.startDate))
        val result = Recurrence.expand("preview", schedule, first, first.shift(12 * 366), env.zone())
        codec.encodeToString(result.map { it.start.date }.distinct().take(3))
    }.getOrDefault("[]")

    fun parse(text: String): String = parseInList(text, null)

    fun parseInList(text: String, listId: String?): String {
        val capture = parser.parse(text)
        val inputs = queries.presetInputs().executeAsList().associate { it.key to it.payload }
        val suggestions = State(inputs).suggestions(capture.title, listId, env)
        return codec.encodeToString(capture.copy(suggestions = suggestions))
    }

    /** Returns {"ok","id","error"}, plus "change" when something was saved: pass it to [undoChange] to reverse exactly
     * this. When the command left dependent tasks with no open prerequisite, the result also carries
     * "unblocked":[{"id","title","readyToStart"}]; the key is absent otherwise. Locked Private tasks are never listed.
     * When it was refused with "Complete anyway?", "waitingOn" names the open tasks in the way. */
    fun execute(command: String): String = respond {
        val json = codec.parseToJsonElement(command).jsonObject
        val typed = codec.decodeFromJsonElement(Command.serializer(), json)
        typed.validate()
        if (typed == Undo || typed == Redo) { rewind(typed == Redo); Saved() }
        else edit(json.getValue("op").jsonPrimitive.content) { editor ->
            val id = editor.applyCommand(typed)
            if (typed is ImportHealth && typed.samples.isNotEmpty()) {
                db.healthQueries.record(typed.trackerId, env.now().toEpochMilliseconds())
            }
            if (typed is SaveTracker && !typed.tracker.healthRead) db.healthQueries.clear(typed.tracker.id)
            Saved(id)
        }
    }

    // The calls below save like a command but are not one: every command is part of the assistant's trained schema.

    /** Completes these tasks and ends the repeating steps inside them, as one change. Answers like [execute]. */
    fun finish(ids: List<String>, overrideBlocked: Boolean): String = respond {
        edit("finish") { it.finish(ids, overrideBlocked); Saved() }
    }

    /** Saves a [DetailedTask] with everything under it as one change, or nothing at all. Answers like [execute]. */
    fun createDetailed(task: String): String = respond {
        val wanted = codec.decodeFromString<DetailedTask>(task)
        edit("createDetailed") { Saved(it.createDetailed(wanted)) }
    }

    /** Moves what fell behind to one date. [request] is a [CatchUp]; the answer also has "moved", "late" and "left". */
    fun catchUp(request: String): String = respond {
        val wanted = codec.decodeFromString<CatchUp>(request)
        edit("catchUp") { Saved(more = codec.encodeToJsonElement(it.catchUp(wanted)).jsonObject) }
    }

    /** Sets or removes a deadline for one task, or for one, later or all dates of a repeating task: see
     * [DeadlineChange]. Answers like [execute]. */
    fun setDeadline(change: String): String = respond {
        val wanted = codec.decodeFromString<DeadlineChange>(change)
        edit("setDeadline") { it.setDeadline(wanted); Saved() }
    }

    /** A [DeadlineState] as JSON: the one place to read the deadline of a task or of one date of a repeating task.
     * Without [occurrenceId] a repeating task answers for its next open date. Null when it can't be shown. */
    fun deadline(id: String, occurrenceId: String?): String? {
        val state = projectionState()
        val task = state.tasks[id] ?: return null
        if (task.deletedAt != null || !unlocked.value && state.lists[task.listId]?.isPrivate == true) return null
        val engine = SeriesEngine(env, state.exceptions)
        val occ = if (occurrenceId != null) runCatching { engine.find(task, occurrenceId) }.getOrNull() ?: return null
            else if (task.repeatRule != null) engine.due(task).first else null
        val due = if (occ != null) occ.deadline else task.deadline
        val open = if (occ != null) occ.active else !task.done
        return codec.encodeToString(DeadlineState(occ?.id, due, open && due?.isOverdue(env.now(), env.zone()) == true,
            open && due?.isDueSoon(env.now(), env.zone()) == true,
            open && due != null && (occ?.blocks ?: task.blocks).any { it.endsAfter(due, env.zone()) }))
    }

    /** Reverses the change a result reported, and nothing else. Once a newer change is on top it does nothing. */
    fun undoChange(change: Long): String = respond {
        require(lastChange() == change) { "Something changed after that. Use Undo in the menu." }
        rewind(false)
        Saved()
    }

    /** The change Undo would reverse now, or null. */
    fun lastChange(): Long? =
        queries.lastChange(env.now().toEpochMilliseconds() - 30 * DAY).executeAsOneOrNull()

    /** The [TodayFocus] as JSON: now, next and missed work. */
    fun focus(): String = codec.encodeToString(focusValue())
    internal fun focusValue(): TodayFocus = projectionState().planner(env).focus(unlocked.value)

    /** A [Deadline] as JSON: when to start [minutes] of work so it fits before [deadline]. */
    fun suggestWork(deadline: String?, minutes: Int): String =
        codec.encodeToString(suggestWork(deadline?.let { codec.decodeFromString<Deadline>(it) }, minutes, env, projectionState().preferences.workHours))

    /** A [MovePreview] with "ok" for a [MoveRequest], for use while a block is dragged. It saves nothing. */
    fun previewMove(request: String): String = answer {
        val wanted = codec.decodeFromString<MoveRequest>(request)
        Saved(more = codec.encodeToJsonElement(projectionState().previewMove(wanted, env, unlocked.value)).jsonObject)
    }

    /** Sets or, with two nulls, turns off working hours. Times are "HH:mm". Answers like [execute]. */
    fun saveWorkHours(start: String?, end: String?): String = respond {
        require((start == null) == (end == null)) { "Choose both a start and an end time." }
        edit("saveWorkHours") { it.saveWorkHours(if (start == null) null else WorkHours(start, end!!)); Saved() }
    }

    /** Sets the planned minutes for the week, Sunday first, as a JSON array: 0 is a closed day and null a day without
     * a capacity. Answers like [execute]. */
    fun saveCapacity(minutes: String): String = respond {
        val wanted = codec.decodeFromString<List<Int?>>(minutes)
        edit("saveCapacity") { it.saveCapacity(wanted); Saved() }
    }

    private val unfinished = Draft(db)

    /** Keeps [draft], any JSON object, as the one unfinished task. "saved" is false when it was left out because it
     * belongs to Private: keep that one in memory only. */
    fun saveDraft(draft: String): String = respond { Saved(more = mapOf("saved" to JsonPrimitive(unfinished.save(draft)))) }

    /** The unfinished task as it was saved, or null. */
    fun draft(): String? {
        val text = unfinished.load() ?: return null
        if (!unfinished.namesPrivate(codec.parseToJsonElement(text))) return text
        // Its list became Private after it was saved.
        writeTransaction { unfinished.clear() }
        return text.takeIf { unlocked.value }
    }

    fun clearDraft(): String = respond { unfinished.clear(); Saved() }

    internal class Saved(val id: String? = null, val more: Map<String, JsonElement> = emptyMap())

    /** Runs one edit, saves it as one undo step and adds what became ready and the change number. */
    internal fun edit(label: String, block: (Editor) -> Saved): Saved {
        val rows = readRows()
        val state = State(rows)
        val editor = Editor(state, env, unlocked.value)
        val waiting = state.blockedDependents()
        val saved = block(editor)
        val ready = state.readyAfter(waiting, unlocked.value)
        val change = commit(rows, state.records(), editor, label)
        return Saved(saved.id, saved.more + buildMap {
            if (ready.isNotEmpty()) put("unblocked", codec.encodeToJsonElement(ready))
            if (change != null) put("change", JsonPrimitive(change))
        })
    }

    internal val isUnlocked get() = unlocked.value

    internal fun respond(block: () -> Saved): String = answer { writeTransaction(block) }

    /** The result or the refusal as JSON. Alone it is for calls that only read, so they never hold up a writer. */
    internal fun answer(block: () -> Saved): String = try {
        val saved = block()
        JsonObject(codec.encodeToJsonElement(Response(true, saved.id)).jsonObject + saved.more).toString()
    } catch (e: WaitingTasks) {
        JsonObject(codec.encodeToJsonElement(Response(false, error = e.message)).jsonObject +
            ("waitingOn" to codec.encodeToJsonElement(waitingNames(e.ids)))).toString()
    } catch (e: Refused) {
        JsonObject(codec.encodeToJsonElement(Response(false, error = e.message)).jsonObject + e.more).toString()
    } catch (e: Exception) {
        codec.encodeToString(Response(false, error = plainError(e)))
    }

    private fun waitingNames(ids: List<String>): List<String> {
        val state = State(readRows())
        return ids.mapNotNull { state.tasks[it] }.map {
            if (state.lists[it.listId]?.isPrivate == true && !unlocked.value) "Private task" else it.title
        }
    }

    // Rules without their own words, and text from the date and number parsers, mean nothing to a user.
    private fun plainError(e: Exception): String {
        if (e !is IllegalArgumentException) return "Unable to save changes"
        val text = e.message?.take(160)
        return if (text == null || e::class != IllegalArgumentException::class || text == "Failed requirement." ||
            text == "Required value was null.") "Something here isn’t valid. Check it and try again." else text
    }

    /** Up to three lists to file a task into, best first, as [{"id","name"}]. Deterministic and offline:
     * see [State.suggestLists]. Empty for an unknown, deleted or locked Private task. */
    fun suggestLists(taskId: String): String = db.transactionWithResult {
        codec.encodeToString(State(readRows()).suggestLists(taskId, unlocked.value))
    }

    private fun State.blockedDependents(): Set<String> {
        val targets = edges.values.mapTo(mutableSetOf()) { it.to }
        if (targets.isEmpty()) return emptySet()
        val planner = planner(env)
        return targets.filterTo(mutableSetOf()) { id ->
            tasks[id]?.takeIf { it.deletedAt == null }?.let(planner::project)?.let { !it.done && it.blockedBy.isNotEmpty() } == true
        }
    }

    private fun State.readyAfter(waiting: Set<String>, unlocked: Boolean): List<ReadyTask> {
        if (waiting.isEmpty()) return emptyList()
        val planner = planner(env)
        return waiting.mapNotNull { tasks[it] }.filter { t ->
            val list = lists[t.listId]
            t.deletedAt == null && list?.deletedAt == null && list?.archived != true && (unlocked || list?.isPrivate != true) &&
                planner.project(t).let { !it.done && it.blockedBy.isEmpty() }
        }.sortedWith(compareBy({ it.listId.orEmpty() }, { it.order }, { it.id }))
            .map { ReadyTask(it.id, it.title, it.readyToStart) }
    }

    fun alertWork(): AlertWork = currentWork()
    fun alertZone() = env.zone()
    fun prepareChanges(changes: AlertChanges) = enqueueChanges(changes)
    fun acknowledgeChanges(revision: Long, failures: Map<String, String>) = finishChanges(revision, failures)
    fun respondToAlert(request: Delivery, action: String, authenticated: Boolean) =
        performAlertAction(request, action, authenticated)

    internal fun readRows() = queries.allRecords().executeAsList().associate { it.key to it.payload }
    private fun operations() = queries.history(env.now().toEpochMilliseconds() - 30 * DAY).executeAsList()

    internal fun rewind(redo: Boolean) {
        val history = operations()
        val op: Operation = requireNotNull(if (redo) history.lastOrNull { it.undone == 1L }
            else history.firstOrNull { it.undone == 0L }) { "No history available" }
        val journal = codec.decodeFromString<Journal>(op.changes)
        require(!journal.privateAccess || unlocked.value) { "Unlock Private first" }
        val previous = readRows()
        journal.changes.forEach { write(it.key, if (redo) it.after else it.before) }
        invalidateAlerts(previous, readRows())
        queries.toggleOperation(if (redo) 0L else 1L, op.seq)
    }

    private fun write(key: String, value: String?) {
        if (value == null) queries.removeRecord(key) else queries.putRecord(key, value)
        if (key.startsWith("tracker:") && value == null) db.healthQueries.clear(key.substringAfter(':'))
        if (key.startsWith("task:")) {
            val id = key.substringAfter(':')
            queries.deleteTags(id)
            val task = value?.let { codec.decodeFromString<Task>(it) }
            task?.tags?.forEach { queries.addTag(id, it) }
            if (task?.deletedAt != null || task == null) focusLost(id)
        }
    }

    /** Saves what differs and returns its number for [undoChange]: null when nothing changed or it can't be undone. */
    internal fun commit(before: Map<String, String>, after: Map<String, String>, editor: Editor, label: String): Long? {
        val changed = (before.keys + after.keys).filter { before[it] != after[it] }
        if (changed.isEmpty()) return null
        val changes = changed.map { Change(it, before[it], after[it]) }
        changes.forEach { write(it.key, it.after) }
        invalidateAlerts(before, after)
        if (editor.purged.isNotEmpty()) {
            for (op in queries.allOperations().executeAsList()) {
                val journal = codec.decodeFromString<Journal>(op.changes)
                if (journal.changes.any { change ->
                    change.key in changed || editor.purged.any { id ->
                        change.before?.contains(id) == true || change.after?.contains(id) == true
                    }
                }) queries.discard(op.seq)
            }
            return null
        }
        queries.discardRedo()
        queries.appendOperation(env.now().toEpochMilliseconds(), label,
            codec.encodeToString(Journal(changes, editor.privateAccess)))
        return lastChange()
    }
}
