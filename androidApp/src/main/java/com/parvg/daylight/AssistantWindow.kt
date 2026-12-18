@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.parvg.daylight

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.parvg.daylight.alerts.DaylightAlerts
import com.parvg.daylight.surfaces.SurfaceServices
import daylight.core.codec
import com.parvg.daylight.local.LocalFlash
import com.parvg.daylight.local.LocalFlashBackend
import daylight.store.AssistantClient
import daylight.store.AssistantResult
import daylight.store.AssistantTier
import daylight.store.assistantClampRequest
import daylight.store.assistantRequestLength
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

internal data class ChangeCard(
    val title: String, val meta: String, val glyph: String, val destructive: Boolean, val items: List<String>
)
internal data class Destination(val screen: String, val id: String, val period: String, val date: String)
internal data class Proposal(
    val raw: String, val request: String, val outcome: String, val message: String, val cards: List<ChangeCard>,
    val destination: Destination? = null
) {
    val destructive get() = cards.any { it.destructive }
    val deletionCount get() = cards.singleOrNull()?.takeIf {
        it.destructive && it.title.startsWith("Delete", true) && it.title.contains("task", true)
    }?.items?.size ?: 0
    val confirmLabel get() = when {
        deletionCount > 0 -> "Delete $deletionCount " + if (deletionCount == 1) "task" else "tasks"
        else -> "Confirm " + changes(cards.size)
    }
}

private fun changes(n: Int) = "$n " + if (n == 1) "change" else "changes"
private fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.contentOrNull.orEmpty()
internal fun proposal(raw: String): Proposal {
    val data = codec.parseToJsonElement(raw).jsonObject
    val outcome = data.text("outcome")
    val cards = data["cards"]?.jsonArray.orEmpty().map { entry ->
        val card = entry.jsonObject
        ChangeCard(card.text("title"), card.text("meta"), card.text("glyph"),
            card["destructive"]?.jsonPrimitive?.booleanOrNull == true,
            card["items"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content })
    }
    val destination = (data["destination"] as? JsonObject)?.let {
        Destination(it.text("screen"), it.text("id"), it.text("period"), it.text("date"))
    }?.takeIf { it.screen.isNotBlank() }
    require(outcome in setOf("propose", "clarify", "refuse", "unchanged", "answer", "navigate"))
    require(if (outcome == "propose") cards.isNotEmpty() && data.text("token").isNotBlank() else cards.isEmpty())
    return Proposal(raw, data.text("request"), outcome, data.text("message"), cards, destination)
}

/** Kept only in the activity ViewModel. Never serialize requests, recognition text or preview tokens to disk. */
internal class AssistantSession(private val model: Planner) {
    var input by mutableStateOf("")
    var pending by mutableStateOf<Proposal?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    /** Flash on this phone (Daylight Local): its setup, loading and memory. */
    val flash = LocalFlash.get(model.app)
    /** The on-device model, or null for the rule parser only. Tests swap in a fake backend. */
    var client: AssistantClient? = AssistantClient(model.store, LocalFlashBackend(flash))
    /** Always Flash here: Think needs the hosted variant. It sizes the request field. */
    val tier = AssistantTier.FLASH
    val limit get() = tier.model.requestLimit
    /** A short line shown with the last reply, e.g. "Model unavailable · simple answer instead". */
    var notice by mutableStateOf<String?>(null)
        private set
    /** The request in flight went to the model, and whether reply text has started to arrive. */
    var thinking by mutableStateOf(false)
        private set
    var streaming by mutableStateOf(false)
        private set
    // The client takes one request at a time; a cancelled call still finishes in the background before the next.
    private val calls = Mutex()
    private var job: Job? = null

    init {
        model.store.assistantTier = tier
        model.store.assistantModel = tier.model
    }

    /** Shows [preview] (the store's preview JSON) as if it had just been answered. Tests and screenshots only. */
    @androidx.annotation.VisibleForTesting
    internal fun showForTest(preview: String, notice: String? = null) {
        pending = proposal(preview)
        this.notice = notice
    }

    fun clear() {
        job?.cancel()
        job = null
        model.store.assistantCancel()
        input = ""
        pending = null
        busy = false
        problem = null
        notice = null
        thinking = false
        streaming = false
    }

    fun submit() {
        val text = input.trim()
        if (text.isEmpty() || busy || !model.pro.assistantEnabled || assistantRequestLength(text) > limit) return
        ask(text)
    }

    private fun ask(text: String) {
        pending = null
        notice = null
        val client = client
        thinking = client != null
        request(fresh = true) {
            val started = android.os.SystemClock.elapsedRealtime()
            val result = if (client == null) AssistantResult(model.store.assistantPreview(text), AssistantClient.DEVICE, null)
                else client.ask(text, tier) { if (!streaming) model.viewModelScope.launch { streaming = true } }
            // Timing and source only: never the request or the reply.
            android.util.Log.i("DaylightLLM", "request answered by ${result.source} in ${android.os.SystemClock.elapsedRealtime() - started} ms")
            result
        }
    }

    fun drop(index: Int) {
        val current = pending ?: return
        if (busy || index !in current.cards.indices) return
        thinking = false
        request(fresh = false) { AssistantResult(model.store.assistantDrop(current.raw, index), AssistantClient.DEVICE, null) }
    }

    private fun request(fresh: Boolean, create: () -> AssistantResult) {
        if (!model.pro.assistantEnabled || model.modal != "assistant") return
        busy = true
        problem = null
        streaming = false
        job = model.viewModelScope.launch {
            try {
                val result = calls.withLock { withContext(Dispatchers.IO) { create() } }
                val proposal = withContext(Dispatchers.Default) { proposal(result.preview) }
                if (model.pro.assistantEnabled && model.modal == "assistant") {
                    if (fresh) notice = result.notice.takeIf { result.source == AssistantClient.DEVICE }
                    val target = proposal.destination
                    if (proposal.outcome == "navigate" && target != null) {
                        input = ""
                        model.dismiss()
                        model.openDestination(target.screen, target.id, target.period, target.date)
                    } else {
                        pending = proposal
                        input = ""
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                problem = "Couldn’t preview that request. Try changing the wording."
            } finally {
                if (isActive) {
                    busy = false
                    thinking = false
                    streaming = false
                }
            }
        }
    }

    fun confirm() {
        val current = pending ?: return
        if (busy || !model.pro.assistantEnabled || model.modal != "assistant" || current.outcome != "propose") return
        busy = true
        val result = runCatching { codec.parseToJsonElement(model.store.assistantApply(current.raw)).jsonObject }.getOrNull()
        if (result?.get("ok")?.jsonPrimitive?.booleanOrNull != true) {
            pending = null
            input = current.request
            problem = result?.text("error")?.takeIf { it.isNotBlank() } ?: "Couldn’t apply these changes. Preview them again."
            busy = false
            return
        }
        model.dismiss()
        current.destination?.let { model.openDestination(it.screen, it.id, it.period, it.date) }
        model.refresh()
        DaylightAlerts.refresh(model.app)
        SurfaceServices.afterCommit(model.app)
        model.toast(changes(current.cards.size) + " applied")
    }
}

@Composable internal fun AssistantWindow(model: Planner) {
    val session = model.assistant
    val preview = session.pending
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scroll = rememberScrollState()
    LaunchedEffect(preview) { scroll.scrollTo(0) }
    LaunchedEffect(model.dictated) {
        model.dictated?.let { session.input = assistantClampRequest(it, session.limit); model.dictated = null }
    }
    // Flash loads while the window is open and is freed a minute after it closes.
    DisposableEffect(session.flash) {
        session.flash.windowOpened()
        onDispose { session.flash.windowClosed() }
    }
    val setup by session.flash.setup.collectAsState()
    val load by session.flash.load.collectAsState()
    val added by session.flash.added.collectAsState()
    // The model is a separate file the tester was given: they choose it once here, from Downloads or Drive.
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri -> uri?.let(session.flash::importFrom) }
    ModalBottomSheet(onDismissRequest = model::dismiss, sheetState = state, sheetMaxWidth = 600.dp,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = colors.surface, contentColor = colors.onSurface, scrimColor = colors.background.copy(alpha = .76f),
        dragHandle = null) {
        // The sheet has its own window. Clear its focus, not the underlying tab's.
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        fun send() {
            focus.clearFocus()
            keyboard?.hide()
            session.submit()
        }
        LaunchedEffect(preview) {
            if (preview != null) keyboard?.hide()
        }
        // Large text needs more room for the same reply: let the sheet grow towards the top as the font scales.
        val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
        val share = .62f + .28f * ((fontScale - 1f) / .8f).coerceIn(0f, 1f)
        Column(Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * share).dp)
            .imePadding().padding(horizontal = 20.dp).testTag("assistant-window")) {
            Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp)
                .size(36.dp, 4.dp).background(colors.outlineVariant, CircleShape))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(14.dp).background(colors.primary, CircleShape))
                Text("Assistant", Modifier.weight(1f).semantics { heading() }, style = type.headlineSmall)
                Action(Icons.Rounded.Close, "Close Assistant", model::dismiss)
            }
            // While changes are shown for review, the "add the model" prompt waits: it would push them out of view.
            FlashStatus(setup, load, added, session.busy, preview == null, { pick.launch(arrayOf("*/*")) }, Modifier.padding(bottom = 4.dp))
            Column(Modifier.weight(1f, fill = false).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (preview == null && !session.busy) {
                    Text("What can I help you plan?", style = type.headlineMedium, modifier = Modifier.padding(top = 16.dp))
                    Text("I’ll show you each change before you confirm.", style = type.bodyMedium, color = colors.secondary)
                }
                if (preview != null) {
                    if (preview.request.isNotBlank()) {
                        // A long request would push the changes out of view: show three lines, tap for the rest.
                        var whole by remember(preview.raw) { mutableStateOf(false) }
                        Text("“" + preview.request + "”", Modifier.fillMaxWidth().background(colors.surfaceVariant, shape)
                            .clickable(onClickLabel = if (whole) "Show less" else "Show the whole request") { whole = !whole }
                            .padding(horizontal = 14.dp, vertical = 10.dp).testTag("assistant-quote"), style = type.bodyMedium,
                            maxLines = if (whole) Int.MAX_VALUE else 3,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    // How this reply was made, next to the request it answers.
                    session.notice?.let { notice ->
                        Row(Modifier.testTag("assistant-notice").semantics(mergeDescendants = true) {},
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.Info, null, Modifier.padding(top = 1.dp).size(16.dp), tint = colors.secondary)
                            Text(notice.keepPhrases(), color = colors.secondary, style = type.bodySmall)
                        }
                    }
                    if (preview.cards.isNotEmpty()) {
                        Text(changes(preview.cards.size).uppercase() + if (preview.destructive) " · NEEDS YOUR OK" else "",
                            style = type.labelMedium, color = colors.secondary)
                        preview.cards.forEachIndexed { index, card ->
                            CardPreview(card, index, !session.busy) { session.drop(index) }
                        }
                        if (preview.deletionCount > 0) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Rounded.History, null, Modifier.size(18.dp), tint = colors.secondary)
                                Text(if (preview.deletionCount == 1) "It stays in Recently Deleted for 30 days."
                                    else "They stay in Recently Deleted for 30 days.", color = colors.secondary, style = type.bodySmall)
                            }
                        }
                    }
                    if (preview.message.isNotBlank()) Text(preview.message,
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = type.bodyLarge)
                }
                if (preview == null || preview.outcome == "refuse") {
                    Text("TRY", style = type.labelMedium, color = colors.secondary)
                    for (example in listOf("Remind me to drink water at 4 PM", "Log 2 glasses of water", "Block 30 min to rest today")) {
                        // "4 PM" and "30 min" stay together; a chip that wraps keeps rounded, not pill, corners.
                        SuggestionChip({ session.input = example; send() },
                            { Text(example.replace(Regex("(\\d) "), "$1\u00A0"), Modifier.padding(vertical = 6.dp)) },
                            enabled = !session.busy, shape = RoundedCornerShape(18.dp))
                    }
                }
                session.problem?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = colors.error) }
                if (session.busy) {
                    // The model takes a moment: say what is happening. Rule-parser answers are instant.
                    if (session.thinking) Text(when {
                        session.streaming -> "Preparing the changes…"
                        load == LocalFlash.Load.LOADING -> "Loading Flash…"
                        else -> "Thinking on this device…"
                    },
                        Modifier.testTag("assistant-working").semantics { liveRegion = LiveRegionMode.Polite },
                        color = colors.secondary, style = type.bodyMedium)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(4.dp))
            }
            if (preview != null && preview.cards.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(model::dismiss) { Text("Cancel", color = colors.secondary) }
                    Button(session::confirm, Modifier.weight(1f).heightIn(min = 48.dp).testTag("assistant-confirm"),
                        enabled = !session.busy && session.input.isBlank(), shape = shape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (preview.destructive) colors.onSurface else fillBlue,
                            contentColor = if (preview.destructive) colors.surface else androidx.compose.ui.graphics.Color.White
                        )) { Text(preview.confirmLabel) }
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp).background(colors.surfaceVariant, CircleShape)
                .padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(session.input, { session.input = limitedRequest(session.input, it, session.limit) }, Modifier.weight(1f).testTag("assistant-request")
                    .semantics { contentDescription = "Ask Daylight" }, maxLines = 3, enabled = !session.busy,
                    cursorBrush = SolidColor(colors.primary), textStyle = type.bodyLarge.copy(color = colors.onSurface),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }),
                    decorationBox = { inner ->
                        if (session.input.isEmpty()) Text(if (model.talking) "Listening…" else "Ask Daylight…", color = colors.secondary)
                        inner()
                    })
                model.listen?.let { listen -> Action(Icons.Rounded.Mic, "Dictate request", listen) }
                val canSend = session.input.isNotBlank() && !session.busy &&
                    assistantRequestLength(session.input) <= session.limit
                IconButton(::send, enabled = canSend) {
                    // Looks disabled until there is something to send.
                    Box(Modifier.size(36.dp).background(if (canSend) fillBlue else colors.outlineVariant, CircleShape),
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.ArrowUpward, "Send request",
                            tint = if (canSend) androidx.compose.ui.graphics.Color.White else colors.secondary)
                    }
                }
            }
            val used = assistantRequestLength(session.input)
            val limit = session.limit
            if (used >= limit - 50) {
                Text("$used/$limit", Modifier.fillMaxWidth().padding(end = 16.dp)
                    .semantics { contentDescription = "$used of $limit characters" },
                    color = if (used >= limit) colors.error else colors.secondary,
                    style = type.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
    }
}

/** Which model answers, and where it is: always Flash, on this phone. Below it, setup or loading when either is
 * under way, and a retry when setup could not finish. */
@Composable private fun FlashStatus(setup: LocalFlash.Setup, load: LocalFlash.Load, added: Boolean, busy: Boolean,
                                    prompt: Boolean, choose: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.testTag("assistant-model").semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Rounded.Smartphone, null, Modifier.size(16.dp), tint = colors.secondary)
            Text("Flash · on this device".keepPhrases(), style = type.labelLarge, color = colors.secondary)
        }
        val line: String?
        var progress: Float? = null
        var canChoose = false
        when (setup) {
            LocalFlash.Setup.NeedsFile -> {
                line = "Flash is off. Add the model file you were sent."
                canChoose = true
            }
            is LocalFlash.Setup.Copying -> { line = "Adding Flash… ${(setup.fraction * 100).toInt()}%"; progress = setup.fraction }
            is LocalFlash.Setup.NoSpace -> {
                line = "Flash needs ${gigabytes(setup.neededBytes)} free and this phone has ${gigabytes(setup.freeBytes)}. " +
                    "Free up space, then choose the file again. Until then, simple answers only."
                canChoose = true
            }
            is LocalFlash.Setup.Failed -> { line = setup.message + " Until then, simple answers only."; canChoose = true }
            LocalFlash.Setup.Ready -> line = when (load) {
                LocalFlash.Load.LOADING -> if (busy) null else "Loading Flash…"
                LocalFlash.Load.FAILED -> "Flash couldn’t load. Simple answers until it can."
                // The app keeps its own copy, so the one the tester downloaded is no longer needed.
                else -> if (added) "Flash is ready. You can delete the downloaded model file to free space." else null
            }
        }
        if (line != null && (prompt || !canChoose)) {
            // The button sits beside the line, not under it, so a missing model doesn't push the conversation down.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(line, Modifier.weight(1f).testTag("assistant-flash-status").semantics { liveRegion = LiveRegionMode.Polite },
                    style = type.bodySmall, color = colors.secondary)
                if (canChoose) TextButton(choose, Modifier.heightIn(min = 48.dp).testTag("assistant-flash-choose")) { Text("Choose file") }
            }
            when {
                progress != null -> LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
                setup == LocalFlash.Setup.Ready && load == LocalFlash.Load.LOADING -> LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}

internal fun gigabytes(bytes: Long): String = "%.1f GB".format(java.util.Locale.ROOT, bytes / 1e9)

@Composable private fun CardPreview(card: ChangeCard, index: Int, enabled: Boolean, remove: () -> Unit) {
    val icon = when (card.glyph.substringBefore('.')) {
        "delete", "trash" -> Icons.Rounded.Delete
        "add", "plus" -> Icons.Rounded.Add
        "notifications", "bell", "alarm" -> Icons.Rounded.Notifications
        "checkmark", "check" -> Icons.Rounded.Check
        "calendar" -> Icons.Rounded.CalendarMonth
        else -> Icons.Rounded.Edit
    }
    Row(Modifier.fillMaxWidth().border(1.dp, colors.outlineVariant, shape).padding(start = 12.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, Modifier.size(20.dp), tint = colors.secondary)
        Column(Modifier.weight(1f).padding(vertical = 9.dp)) {
            Text(card.title.keepPhrases(), style = type.titleMedium)
            if (card.meta.isNotBlank()) Text(card.meta.keepPhrases(), color = colors.secondary, style = type.bodySmall)
            if (card.items.isNotEmpty()) Text(card.items.joinToString(", "), style = type.bodyMedium, modifier = Modifier.padding(top = 5.dp))
        }
        IconButton(remove, Modifier.testTag("assistant-drop-$index"), enabled) {
            Icon(Icons.Rounded.Close, "Remove " + card.title, modifier = Modifier.size(18.dp), tint = colors.secondary)
        }
    }
}

/** Typing stops at the request limit; a paste keeps only what still fits. */
private fun limitedRequest(old: String, new: String, limit: Int): String = when {
    // Counted raw (spaces included) so the field never holds more than the limit.
    new.codePointCount(0, new.length) <= limit -> new
    new.length - old.length <= 2 -> old
    else -> new.substring(0, new.offsetByCodePoints(0, limit))
}
