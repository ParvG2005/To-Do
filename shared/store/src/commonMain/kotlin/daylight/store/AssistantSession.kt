package daylight.store

import daylight.core.*
import daylight.db.Operation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@Serializable internal data class AssistantPreview(
    val request: String, val outcome: String, val message: String = "",
    val requiresConfirmation: Boolean = false, val cards: List<AssistantCard> = emptyList(), val token: String = "",
    val destination: AssistantDestination? = null
)

private data class PendingAssistant(
    val request: String, val calls: Map<Int, AssistantCall>, val version: Int, val confirmation: Boolean,
    val encoded: String, val revision: List<Pair<Long, Long>>, val expires: Long, val zone: String,
    val destination: AssistantDestination?, val message: String = "",
    /** The conversation the proposal was made in, so confirming it reads the request the same way. */
    val turns: List<AssistantTurn> = emptyList()
)

private val reasons = setOf(
    "A task can’t wait on its own steps, or a step on its own task.",
    "A task can’t wait on itself.",
    "Those tasks would end up waiting on each other.",
    "A task can’t be moved inside itself.",
    "A step repeats with its task. Set the repeat on the task instead.",
    "That list is archived. Unarchive it first.",
    "Pick a range of 2 to 92 days.",
    "That reminder is already set.",
    "Some of those values don’t fit the tracker’s fields.",
    "The end date must be after the start date",
)
/** Null for rules that are internal or about private items: those keep the general question. */
private fun assistantReason(command: Command, error: String?, privacy: AssistantPrivacy): AssistantReason? =
    (error?.takeIf { it in reasons } ?: error?.takeIf { command is LogEntry && it.startsWith("Enter ") && !privacy.mentions(it) }
        ?.let { "I also need “${it.removePrefix("Enter ")}” to log this." })?.let(::AssistantReason)

private data class StagedAssistant(
    val after: Map<String, String>, val cards: Map<Int, AssistantCard>, val historyOnly: Command?
)

private fun List<Operation>.nextOperation(redo: Boolean) =
    if (redo) lastOrNull { it.undone == 1L } else firstOrNull { it.undone == 0L }

private fun Operation.journal() = codec.decodeFromString<Journal>(changes)
private fun List<Operation>.revision() = map { it.seq to it.undone }

/** No command or proposal is accepted from the confirm button. It only redeems a one-use
 * preview produced by this store. Changes are revalidated in a single write transaction. */
internal class AssistantSession(private val store: DaylightStore) {
    private val pending = MutableStateFlow<PendingAssistant?>(null)
    private val env get() = store.env
    private fun now() = env.now().toEpochMilliseconds()
    private fun operations() = store.db.recordsQueries.history(now() - 30 * DAY).executeAsList()
    private fun context(request: String, rows: Map<String, String>, said: List<AssistantTurn>? = null): AssistantContext {
        require(request.isNotBlank() && request.length <= 2000)
        val state = State(rows)
        require(!AssistantPrivacy(state).mentions(request))
        return AssistantContext(state, env, request, if (said == null) recentTurns(state) else said.public(state))
    }

    // The conversation so far. A turn is shown again only while the conversation is active and while
    // nothing in it names something now private.
    private val turns = MutableStateFlow<List<AssistantTurn>>(emptyList())
    private fun recentTurns(state: State): List<AssistantTurn> {
        val all = turns.value
        if (all.isEmpty() || now() - all.last().at > AssistantTurn.QUIET_MS) return emptyList()
        return all.public(state).takeLast(AssistantTurn.kept(store.assistantModel))
    }
    private fun List<AssistantTurn>.public(state: State): List<AssistantTurn> {
        val privacy = AssistantPrivacy(state)
        return filterNot { t -> privacy.mentions(t.request) || privacy.mentions(t.message) || t.changes.any(privacy::mentions) }
    }
    private fun record(turn: AssistantTurn) = turns.update { (it + turn.copy(at = now())).takeLast(4) }
    private fun settle(status: String, taskIds: Set<String> = emptySet(), changes: List<String>? = null) = turns.update { list ->
        val last = list.lastOrNull()
        if (last?.status != "proposed") list
        else list.dropLast(1) + last.copy(status = status, taskIds = taskIds.ifEmpty { last.taskIds },
            changes = changes ?: last.changes, at = now())
    }
    /** Starts a new conversation: later requests no longer see earlier ones. */
    fun forget() { turns.value = emptyList() }

    // The trim level the prompt for each recent request was rendered at, so the model's answer is
    // checked against exactly the candidates it was shown. Requests without one use level 0.
    private val fitLevels = MutableStateFlow<Map<String, Int>>(emptyMap())
    fun rememberFit(request: String, level: Int) = fitLevels.update { old ->
        val rest = old - request
        if (level == 0) rest else (rest.entries.toList().takeLast(31).associate { it.toPair() } + (request to level))
    }
    private fun fitLevel(request: String) = fitLevels.value[request] ?: 0

    private fun publicInput(scope: AssistantContext, history: List<Operation>, level: Int = fitLevel(scope.request)): String {
        val policy = AssistantPrivacy(scope.state)
        fun available(redo: Boolean) = history.nextOperation(redo)?.journal()?.let(policy::permits) == true
        return AssistantFit.fit(scope.project(scope.json(available(false), available(true))), scope.request, level)
    }

    fun context(request: String, level: Int = 0): String = try {
        store.db.transactionWithResult {
            require(assistantRequestLength(request) <= store.assistantModel.requestLimit)
            val rows = store.readRows()
            require(prohibitedRequest(request, State(rows)) == null)
            publicInput(context(request, rows), operations(), level)
        }
    } catch (_: Exception) { "{}" }

    private fun simulate(
        scope: AssistantContext, before: Map<String, String>, calls: Map<Int, AssistantCall>,
        history: List<Operation>, version: Int, confirmation: Boolean, dropping: Boolean
    ): StagedAssistant {
        requirePromptTargets(publicInput(scope, history), calls.values)
        // “Don't suggest 'X'” names a memory, not a task exception. Mixed
        // proposals must still enforce task exclusions on every command.
        val memoryOnly = calls.values.all { it.tool == "editMemory" || it.tool == "dismissSuggestion" }
        val excluded = if (memoryOnly) emptySet() else scope.excludedTaskIds()
        val results = mutableMapOf<Int, String>()
        val cards = linkedMapOf<Int, AssistantCard>()
        var rows = before
        var bodyStarted = false
        var historyOnly: Command? = null
        val remaining = history.toMutableList()
        for ((index, call) in calls) {
            var command = try { call.bind(results, version, store.env.zone()) } catch (e: NoSuchElementException) {
                if (dropping) continue else throw e // A card that depended on a removed result must go too.
            }
            val working = State(rows)
            val guarded = scope.guarded(command, excluded)
            scope.checkTarget(command, results.values, working, guarded)
            // Already linked: nothing to do, and no reason to turn down the rest of the request.
            if (command is AddDependency && "${command.from}/${command.to}" in working.edges) continue
            if (command is CompleteTasks || command is ScheduleTasks) {
                val redundant = when (command) {
                    is CompleteTasks -> command.ids.map { id ->
                        val item = working.tasks.getValue(id)
                        val series = working.seriesFor(item)
                        if (series == null) {
                            val tree = Tree(working.tasks)
                            tree.branch(id).all { it.done == command.done }
                        } else {
                            val occurrence = SeriesEngine(env, working.exceptions)
                                .find(series, requireNotNull(command.occurrenceId))
                            // A day marked skipped can still turn out to be done.
                            require(occurrence.status in setOf("open", "postponed", "done") || command.done && occurrence.status == "skipped")
                            val done = if (id == series.id) occurrence.status == "done" else id in occurrence.completedSteps
                            done == command.done
                        }
                    }
                    is ScheduleTasks -> command.ids.map { id ->
                        val item = working.tasks.getValue(id)
                        SeriesChanges(working, env).deadline(item, command.deadline) == item.deadline
                    }
                    else -> emptyList()
                }
                if (redundant.all { it }) continue
                // "Tick A and B" when A is already done: only B changes.
                if (redundant.any { it }) command = when (command) {
                    is CompleteTasks -> command.copy(ids = command.ids.filterIndexed { i, _ -> !redundant[i] })
                    is ScheduleTasks -> command.copy(ids = command.ids.filterIndexed { i, _ -> !redundant[i] })
                    else -> command
                }
            }
            var card = working.assistantCard(command, env)
            // Completing a task along with its open steps loses nothing: the card lists them and still needs the OK.
            require(!card.destructive || confirmation || command is CompleteTasks)
            // Finishing a task that waits on another asks "Complete anyway?" elsewhere in the app. Here the card
            // names what is still open and needs the user's OK, whether or not the model knew the task was waiting.
            val waiting = working.waitingOn(command, env)
            if (waiting.isNotEmpty()) {
                command = when (command) {
                    is CompleteTasks -> command.copy(overrideBlocked = true)
                    is EditOccurrence -> command.copy(overrideBlocked = true)
                    else -> command
                }
                card = card.copy(meta = working.stillOpen(waiting), destructive = true)
            }
            val after = if (command == Undo || command == Redo) {
                require(!bodyStarted)
                val redo = command == Redo
                val op = requireNotNull(remaining.nextOperation(redo))
                val journal = op.journal()
                require(AssistantPrivacy(working).permits(journal))
                remaining[remaining.indexOf(op)] = op.copy(undone = if (redo) 0L else 1L)
                historyOnly = command
                rows.toMutableMap().apply {
                    for (change in journal.changes) {
                        val value = if (redo) change.after else change.before
                        if (value == null) remove(change.key) else put(change.key, value)
                    }
                }.also { card = card.copy(meta = historySummary(redo, journal.changes.map { it.key }, working, State(it))) }
            } else {
                bodyStarted = true
                val editor = Editor(working, env, false)
                try { editor.applyCommand(command)?.let { results[index] = it } }
                catch (e: IllegalArgumentException) { throw assistantReason(command, e.message, AssistantPrivacy(working)) ?: e }
                require(!editor.privateAccess && editor.purged.isEmpty())
                working.records()
            }
            val changed = (rows.keys + after.keys).filter { rows[it] != after[it] }
            if (changed.isEmpty()) continue
            // Catch cascades (parent completion, list deletion, occurrence changes)
            // even when the protected task never appears in a command argument.
            require(guarded.none { id ->
                "task:$id" in changed || changed.any { it.startsWith("occurrence:$id@") }
            })
            require(AssistantPrivacy(State(rows)).permits(changed) && AssistantPrivacy(State(after)).permits(changed))
            cards[index] = card
            rows = after
        }
        return StagedAssistant(rows, cards, historyOnly.takeIf { cards.size == 1 && !bodyStarted })
    }

    @OptIn(ExperimentalUuidApi::class)
    private fun stage(
        scope: AssistantContext, before: Map<String, String>, calls: Map<Int, AssistantCall>,
        version: Int, confirmation: Boolean, dropping: Boolean = false, destination: AssistantDestination? = null,
        message: String = ""
    ): String {
        val history = operations()
        val staged = simulate(scope, before, calls, history, version, confirmation, dropping)
        val cards = staged.cards.values.toList()
        if (cards.isEmpty() || staged.after == before) return codec.encodeToString(
            // Nothing to change, but the screen asked for can still open.
            if (destination != null && !dropping) AssistantPreview(scope.request, "navigate", destination = destination)
            else AssistantPreview(scope.request, "unchanged", if (dropping) "No changes selected." else "There’s nothing to change."))
        val preview = AssistantPreview(scope.request, "propose", message, requiresConfirmation = cards.any { it.destructive },
            cards = cards, token = Uuid.random().toString(), destination = destination)
        val encoded = codec.encodeToString(preview)
        pending.value = PendingAssistant(scope.request, calls.filterKeys { it in staged.cards }, version, confirmation,
            encoded, history.revision(), now() + 5 * 60_000L, env.zone().id, destination, message, scope.turns)
        return encoded
    }

    fun preview(request: String, response: String? = null, version: Int = 5): String {
        pending.value = null
        // A new request replaces a proposal still on screen.
        settle("notApplied")
        val encoded = previewOf(request, response, version)
        runCatching { codec.decodeFromString<AssistantPreview>(encoded) }.getOrNull()?.takeIf { it.request.isNotEmpty() }?.let { p ->
            record(AssistantTurn(p.request, p.outcome, p.message, p.cards.map { it.title },
                status = if (p.outcome == "propose") "proposed" else null))
        }
        return encoded
    }

    private fun previewOf(request: String, response: String?, version: Int): String {
        return try {
            require(version == 4 || version == 5)
            val model = store.assistantModel
            if (assistantRequestLength(request) > model.requestLimit)
                return codec.encodeToString(AssistantPreview("", "clarify", model.tooLong))
            store.db.transactionWithResult {
                val rows = store.readRows()
                prohibitedRequest(request, State(rows))?.let {
                    val quote = request.takeIf { text -> text.length <= 2000 &&
                        !AssistantPrivacy(State(rows)).mentions(text) && it.message.startsWith("I can't give medical advice") }
                    return@transactionWithResult codec.encodeToString(AssistantPreview(quote.orEmpty(), it.outcome, it.message))
                }
                val scope = context(request, rows)
                val answer = if (response == null) AssistantParser(scope).answer() else {
                    require(response.length <= 32_768)
                    require(!AssistantPrivacy(scope.state).mentions(response))
                    // The model saw short IDs; map them back to the real IDs it was shown.
                    modelAnswer(AssistantIds.of(publicInput(scope, operations())).restore(response))
                }
                if (answer.outcome == "propose") {
                    require(!medicalRecommendation.containsMatchIn(request))
                    // A large job is done in batches: the first few changes with one short line, such as
                    // "That's the first 6. Want me to add the rest?" The message is shown, never acted on.
                    require(answer.message.length <= 300 && answer.commands.size in 1..17)
                    // At most one navigate, and only last: the screen opens once the changes before it are done.
                    val last = answer.commands.last()
                    require(answer.commands.dropLast(1).none { it.tool == AssistantNavigation.TOOL })
                    val destination = if (last.tool != AssistantNavigation.TOOL) null else {
                        requirePromptTargets(publicInput(scope, operations()), listOf(last))
                        AssistantNavigation.destination(last, scope)
                    }
                    val changes = if (destination == null) answer.commands else answer.commands.dropLast(1)
                    require(changes.size <= 16)
                    if (changes.isEmpty()) codec.encodeToString(AssistantPreview(request, "navigate", destination = destination))
                    else stage(scope, rows, AssistantRepair(scope).calls(changes.withIndex().associate { it.index + 1 to it.value }), version,
                        answer.requiresConfirmation, destination = destination, message = answer.message.trim())
                } else {
                    require(answer.outcome in listOf("refuse", "clarify", "unchanged", "answer"))
                    require(answer.commands.isEmpty() && !answer.requiresConfirmation && answer.message.isNotBlank())
                    // An answer reads the user's data back to them, so it gets the longer reply the grammar allows.
                    val limit = if (answer.outcome == "answer") 600 else 300
                    val reply = AssistantReply(scope)
                    val wrong = if (answer.outcome == "unchanged") reply.correction(answer.message) else null
                    // "Already done" when it isn't: offer the change the user asked for, or say how things stand.
                    if (wrong != null) wrong.command?.let { command ->
                        runCatching { stage(scope, rows, mapOf(1 to command.assistantCall()), version, false) }.getOrNull()
                    } ?: codec.encodeToString(AssistantPreview(request, "clarify", wrong.text + " What should I change?"))
                    else codec.encodeToString(AssistantPreview(request, answer.outcome, reply.text(answer.outcome, answer.message).take(limit)))
                }
            }
        } catch (e: AssistantReason) {
            // The request was understood but can't be done as asked. It stays in the conversation, so a reply can fix it.
            codec.encodeToString(AssistantPreview(request, "clarify", e.text))
        } catch (_: Exception) {
            codec.encodeToString(AssistantPreview("", "clarify", "Which public item and change did you mean?"))
        }
    }

    private fun redeem(proposal: String): PendingAssistant {
        val prior = requireNotNull(pending.value)
        require(prior.encoded == proposal && pending.compareAndSet(prior, null))
        require(now() <= prior.expires && prior.zone == env.zone().id && prior.revision == operations().revision())
        return prior
    }

    fun drop(proposal: String, index: Int): String = try {
        store.db.transactionWithResult {
            val prior = redeem(proposal)
            val key = prior.calls.keys.elementAt(index)
            val rows = store.readRows()
            stage(context(prior.request, rows, prior.turns), rows, prior.calls - key, prior.version, prior.confirmation, dropping = true,
                destination = prior.destination, message = prior.message)
        }.also { staged ->
            val cards = runCatching { codec.decodeFromString<AssistantPreview>(staged).cards.map { it.title } }.getOrNull()
            if (cards.isNullOrEmpty()) settle("notApplied") else settle("proposed", changes = cards)
        }
    } catch (_: Exception) {
        codec.encodeToString(AssistantPreview("", "clarify", "Please review the request again. Nothing changed."))
    }

    fun apply(proposal: String): String = try {
        store.writeTransaction {
            val prior = redeem(proposal)
            val before = store.readRows()
            val scope = context(prior.request, before, prior.turns)
            val result = simulate(scope, before, prior.calls, operations(), prior.version, prior.confirmation, false)
            require(result.cards.values.toList() == codec.decodeFromString<AssistantPreview>(prior.encoded).cards)
            require(before != result.after)
            if (result.historyOnly != null) store.rewind(result.historyOnly == Redo)
            else store.commit(before, result.after, Editor(State(before), env, false), "assistant")
            val old = State(before).tasks
            settle("applied", State(result.after).tasks.filter { (id, task) -> old[id] != task }.keys)
        }
        """{"ok":true}"""
    } catch (_: Exception) {
        """{"ok":false,"error":"Please review the request again. Nothing changed."}"""
    }

    fun cancel() { pending.value = null; settle("notApplied") }
}
