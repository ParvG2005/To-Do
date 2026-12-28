package com.parvg.daylight

import android.app.NotificationManager
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.parvg.daylight.alerts.*
import daylight.core.*
import daylight.store.*
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE

/** What was asked for, before its length is chosen. [minutes] is a guess at it. */
internal data class FocusStart(val taskId: String, val occurrenceId: String? = null, val blockId: String? = null, val minutes: Int? = null)

/** "Focused for 9m". Only whole minutes, as everywhere; less than one is told in seconds. */
internal fun measuredText(ms: Long) = when {
    ms <= 0 -> "Nothing was measured"
    ms < MINUTE -> "Focused for ${counted(maxOf(1, ms / 1000).toInt(), "second")}"
    else -> "Focused for ${duration((ms / MINUTE).toInt())}"
}
/** "6:05", "1:02:05". */
internal fun clockText(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(java.util.Locale.ROOT, s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(java.util.Locale.ROOT, s / 60, s % 60)
}

// ---- The session

private fun Planner.focus(call: (DaylightStore) -> String): JsonObject {
    val reply = codec.parseToJsonElement(call(store)).jsonObject
    if (reply["ok"]?.jsonPrimitive?.boolean == true) { readFocus(); FocusNotification.refresh(app) }
    return reply
}
private val JsonObject.refusal get() = this["error"]?.jsonPrimitive?.contentOrNull

/** Asks how long, or opens the session when it is about this already. */
internal fun Planner.focusOn(start: FocusStart) {
    if (session?.let { it.state != "over" && it.taskId == start.taskId && (start.occurrenceId == null || it.occurrenceId == start.occurrenceId) } == true) open("focus")
    else starting = start
}
internal fun Planner.focusOn(task: Task) = focusOn(FocusStart(task.id, minutes = task.estimateMin))

internal fun Planner.startFocus(start: FocusStart, minutes: Int?, replace: Boolean = false) {
    val reply = focus { it.startFocus(codec.encodeToString(FocusRequest(start.taskId, start.occurrenceId, start.blockId, minutes, replace))) }
    val running = reply["running"]?.takeIf { it !is JsonNull }?.let { codec.decodeFromJsonElement<FocusView>(it) }
    when {
        running != null -> ask("End the other session?", "You’re still focusing on ${running.title?.let { "“$it”" } ?: "a Private task"}. Its time is kept.", "End it and start") { startFocus(start, minutes, true) }
        reply.refusal != null -> error = reply.refusal
        // The time of the other session is a change in the library.
        else -> { if (replace) refresh(); open("focus") }
    }
}
internal fun Planner.changeFocus(call: (DaylightStore) -> String) { focus(call).refusal?.let { error = it } }
/** Reports what a finished session measured, with Undo when there is something to take back. */
internal fun Planner.focusFinished(answer: String) {
    val measured = codec.parseToJsonElement(answer).jsonObject["measured"]?.jsonPrimitive?.longOrNull ?: 0
    accept(answer, measuredText(measured))
}
internal fun Planner.finishFocus() { session?.let { focusFinished(store.finishFocus(it.id)) } }
/** A timer on screen reached its end. */
private fun Planner.focusEnded() { readFocus(); FocusNotification.refresh(app) }

/** Milliseconds that were measured by now. It comes from the moments in [view], so nothing drifts while the app sleeps. */
@Composable private fun measured(model: Planner, view: FocusView): Long {
    fun now() = model.clock().toInstant().toEpochMilli()
    var at by remember(view) { mutableLongStateOf(now()) }
    val from = view.countFrom.takeIf { view.state == "running" } ?: return view.elapsed
    LaunchedEffect(view) {
        while (true) {
            at = now()
            if (view.endsAt != null && at >= view.endsAt!!) { model.focusEnded(); delay(250) }
            else delay(1000 - (at - from).mod(1000L))
        }
    }
    return (at - from).coerceIn(0, view.length ?: Long.MAX_VALUE)
}
/** What a clock shows: the seconds left of a timer, or those of a stopwatch. */
private fun FocusView.face(measured: Long) = clockText(length?.let { it - measured + 999 } ?: measured)
private fun FocusView.inWords(measured: Long): String {
    val done = (measured / MINUTE).toInt()
    return length?.let { "${counted(done, "minute")} done, ${((it - measured) / MINUTE).toInt()} left" } ?: "${counted(done, "minute")} done"
}
private fun Planner.called(view: FocusView) = view.title ?: "Private task"

// ---- Starting one

@Composable internal fun StartFocus(model: Planner, start: FocusStart) {
    val task = model.item(start.taskId)
    fun close() { model.starting = null }
    if (task == null) return LaunchedEffect(start) { close() }
    MinutesDialog("Focus on “${task.title}”", "Start timer", ::close, listOf(15, 25, 45, 60), "Stopwatch" to { model.startFocus(start, null) }, initial = start.minutes ?: 25) { model.startFocus(start, it) }
}

// ---- The way back from other screens

@Composable internal fun FocusBar(model: Planner, view: FocusView) {
    val over = view.state == "over"
    val title = model.called(view)
    Row(Modifier.padding(horizontal = 20.dp).padding(top = 6.dp).fillMaxWidth().testTag("focus-bar").clip(CircleShape).background(colors.primaryContainer)
        .clickable(onClickLabel = "Open the session", role = Role.Button) { model.open("focus") }.heightIn(min = 48.dp).padding(start = 18.dp, end = if (over) 18.dp else 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = type.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (over) Text("Time is up", style = type.labelLarge, color = colors.primary)
        else {
            BarClock(model, view)
            if (view.state == "paused") IconButton({ model.changeFocus { it.resumeFocus() } }) { Icon(Icons.Rounded.PlayArrow, "Resume", Modifier.iconSize(), tint = colors.primary) }
            else IconButton({ model.changeFocus { it.pauseFocus() } }) { Icon(Icons.Rounded.Pause, "Pause", Modifier.iconSize(), tint = colors.primary) }
        }
    }
}
@Composable private fun BarClock(model: Planner, view: FocusView) {
    val measured = measured(model, view)
    Text(view.face(measured), Modifier.semantics { contentDescription = (if (view.state == "paused") "Paused, " else "") + view.inWords(measured) }, style = type.titleSmall, color = colors.primary)
}

// ---- The page

@Composable internal fun FocusScreen(model: Planner) {
    // Finished here, in the shade, or gone with its task: there is nothing left to show.
    val view = model.session ?: return LaunchedEffect(Unit) { model.back() }
    val task = model.item(view.taskId)
    var adding by rememberSaveable { mutableStateOf(false) }
    val steps = remember(model.state, view.taskId, view.occurrenceId) { task?.let { model.stepsOf(it, view.occurrenceId) }.orEmpty() }
    @Composable fun Head() {
        val place = task?.let { model.parents(it).lastOrNull()?.title ?: model.folder(it.listId)?.name ?: "Inbox" }
        Column(Modifier.fillMaxWidth().then(if (task == null) Modifier else Modifier.clip(shape).clickable(onClickLabel = "Open the task") { model.open("task/${task.id}") }).padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(model.called(view), Modifier.semantics { heading() }, style = type.headlineMedium, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (place != null) Text(place, style = type.bodyMedium, color = colors.secondary, textAlign = TextAlign.Center)
            else TextButton({ model.unlock() }) { Text("Unlock to see it") }
        }
        FocusTime(model, view)
    }
    @Composable fun Foot() {
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            NotToldNote(model, view)
            FocusButtons(model, view) { adding = true }
            Text(if (view.done) "This is done. Finish to keep the time." else "Finishing keeps the task open.", style = type.bodySmall, color = colors.secondary, textAlign = TextAlign.Center)
        }
    }
    Column(Modifier.fillMaxSize()) {
        TextButton(model::back, Modifier.padding(start = 6.dp, top = 4.dp)) {
            Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.iconSize(), tint = colors.secondary)
            Text("Minimise", Modifier.padding(start = 6.dp), style = type.bodyLarge, color = colors.secondary)
        }
        BoxWithConstraints(Modifier.weight(1f).padding(horizontal = 20.dp)) {
            val low = maxHeight < 460.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.4f)
            when {
                // On its side the steps stand beside the time.
                low && maxWidth > maxHeight -> Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) { Head(); Foot() }
                    if (steps.isNotEmpty()) FocusSteps(model, steps, view.occurrenceId, Modifier.weight(1f).padding(bottom = 12.dp))
                }
                // No room for a list of its own: the page scrolls.
                low -> LazyColumn(Modifier.fillMaxSize().testTag("focus-steps")) {
                    item { Head(); Foot() }
                    if (steps.isNotEmpty()) stepRows(model, steps, view.occurrenceId)
                }
                else -> Column(Modifier.fillMaxSize()) {
                    if (steps.isEmpty()) Spacer(Modifier.weight(1f))
                    Head()
                    if (steps.isEmpty()) Spacer(Modifier.weight(1.4f)) else FocusSteps(model, steps, view.occurrenceId, Modifier.weight(1f).padding(top = 16.dp))
                    Foot()
                }
            }
        }
    }
    if (adding) MinutesDialog("Add time", "Add", { adding = false }, listOf(5, 10, 15, 30)) { more -> model.changeFocus { it.extendFocus(more) } }
}

@Composable private fun FocusTime(model: Planner, view: FocusView) {
    val measured = measured(model, view)
    val over = view.state == "over"
    fun at(millis: Long) = model.time(Instant.ofEpochMilli(millis).atZone(model.now.zone).toLocalTime().withSecond(0).withNano(0).toString())
    val whole = view.length?.let { duration((it / MINUTE).toInt()) }
    val note = when {
        over -> "${duration((view.elapsed / MINUTE).toInt())} measured" + view.endsAt?.let { " · ended ${at(it)}" }.orEmpty()
        view.state == "paused" -> if (whole == null) "Stopwatch" else "of $whole"
        whole != null -> "of $whole · ends ${at(view.endsAt!!)}"
        else -> "since ${at(view.startedAt)}"
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (over) Text("Time is up", Modifier.padding(vertical = 16.dp).semantics { liveRegion = LiveRegionMode.Polite; heading() }, style = type.headlineLarge)
        else {
            val face = view.face(measured)
            // Already large: with large text it grows only as far as the screen is wide.
            val size = with(LocalDensity.current) { ((if (face.length > 5) 52 else 68) * fontScale.coerceIn(1f, 1.2f)).dp.toSp() }
            Text(face, Modifier.padding(top = 12.dp).testTag("focus-time").semantics { contentDescription = view.inWords(measured) },
                style = type.headlineSmall.copy(fontSize = size, lineHeight = size * 1.15f, fontWeight = FontWeight.Bold), maxLines = 1)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (view.state == "paused") Text("Paused", style = type.labelLarge)
            Text(note, Modifier.spoken(note), style = type.bodyMedium, color = colors.secondary, textAlign = TextAlign.Center)
        }
        view.length?.let { FocusRail(measured.toFloat() / it) }
    }
}

/** The length of the timer as a day from dawn to dusk, with a tick at now. The time above it says the same in words. */
@Composable private fun FocusRail(part: Float) {
    val dark = colors.background == Color(0xff141518)
    val day = if (dark) listOf(Color(0xff23324a), Color(0xff3a3b41), Color(0xff33284a)) else listOf(Color(0xffdce6f7), Color(0xfffbfaf6), Color(0xffe7ddf2))
    val ink = colors.onBackground
    val line = colors.outlineVariant
    Canvas(Modifier.padding(top = 14.dp).fillMaxWidth().height(16.dp)) {
        val band = 8.dp.toPx(); val top = (size.height - band) / 2; val tick = 2.dp.toPx()
        drawRoundRect(Brush.horizontalGradient(day), Offset(0f, top), Size(size.width, band), CornerRadius(band / 2))
        drawRoundRect(line, Offset(0f, top), Size(size.width, band), CornerRadius(band / 2), androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
        val x = part.coerceIn(0f, 1f) * (size.width - tick)
        drawRoundRect(ink, Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - tick - x else x, 0f), Size(tick, size.height), CornerRadius(tick / 2))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun FocusButtons(model: Planner, view: FocusView, add: () -> Unit) {
    val over = view.state == "over"
    @Composable fun Quiet(name: String, run: () -> Unit) = FilledTonalButton(run, Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.filledTonalButtonColors(containerColor = colors.surfaceVariant, contentColor = colors.onSurface)) { Text(name) }
    @Composable fun Main(name: String, run: () -> Unit) = Button(run, Modifier.heightIn(min = 48.dp).widthIn(min = 120.dp), colors = ButtonDefaults.buttonColors(containerColor = fillBlue, contentColor = Color.White)) { Text(name) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (over) Quiet("Add time", add)
        else if (view.length != null) Quiet("Add $MORE min") { model.changeFocus { it.extendFocus(MORE) } }
        when (view.state) {
            "running" -> Main("Pause") { model.changeFocus { it.pauseFocus() } }
            "paused" -> Main("Resume") { model.changeFocus { it.resumeFocus() } }
        }
        if (over) Main("Finish", model::finishFocus) else Quiet("Finish", model::finishFocus)
    }
}

/** What the person misses without a permission, in the place where it matters. */
@Composable private fun NotToldNote(model: Planner, view: FocusView) {
    val context = LocalContext.current
    val status by DaylightAlerts.state.collectAsStateWithLifecycle()
    val allowed = remember(status, view) { context.service<NotificationManager>().areNotificationsEnabled() }
    val timer = view.length != null && view.state != "over"
    val (text, button, run) = when {
        !allowed -> Triple(if (timer) "Notifications are off, so nothing tells you when the time is up while Daylight is closed." else "Notifications are off, so the time only shows in Daylight.", "Turn on") { requestedStep.value = Explain.Notifications }
        timer && FOCUS_END in status.blocked -> Triple("The alert for the end of a timer is turned off in Android settings.", "Open settings") { context.alertSettings(channel = FOCUS_END) }
        timer && status.loaded && !status.exact -> Triple("Android may tell you a few minutes late that the time is up.", "Allow exact times") { context.alertSettings(exact = true) }
        else -> return
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, style = type.bodySmall, color = colors.secondary, textAlign = TextAlign.Center)
        TextButton(run) { Text(button) }
    }
}

// ---- Its steps

/** [parts] are the steps with nothing below them that belong to it, itself when it has none; [ready] of them are done. */
private data class FocusStep(val task: Task, val depth: Int, val done: Boolean, val ready: Int, val parts: Int)

/** Every step below [task], in order. For a date of a repeating task the ticks are those of that date. */
private fun Planner.stepsOf(task: Task, occurrenceId: String?): List<FocusStep> {
    val ticked = occurrenceId?.let { store.occurrence(it.substringBefore('@'), it)?.completedSteps }
    val below = state.tasks.filter { it.deletedAt == null && it.parentId != null }.groupBy { it.parentId }
    val seen = hashSetOf(task.id)
    val rows = mutableListOf<FocusStep>()
    fun add(id: String, depth: Int) {
        for (step in below[id].orEmpty().sortedBy { it.order }) if (seen.add(step.id)) {
            val at = rows.size
            val done = ticked?.contains(step.id) ?: step.done
            rows += FocusStep(step, depth, done, if (done) 1 else 0, 1)
            add(step.id, depth + 1)
            val inside = rows.drop(at + 1).filter { it.depth == depth + 1 }
            if (inside.isNotEmpty()) rows[at] = rows[at].copy(ready = inside.sumOf { it.ready }, parts = inside.sumOf { it.parts })
        }
    }
    add(task.id, 0)
    return rows
}
@Composable private fun FocusSteps(model: Planner, steps: List<FocusStep>, occurrenceId: String?, modifier: Modifier) =
    LazyColumn(modifier.fillMaxWidth().testTag("focus-steps")) { stepRows(model, steps, occurrenceId) }
private fun LazyListScope.stepRows(model: Planner, steps: List<FocusStep>, occurrenceId: String?) {
    item("steps") { Section("Steps", steps.filter { it.depth == 0 }.let { top -> "${top.sumOf { it.ready }} of ${top.sumOf { it.parts }}" }) }
    itemsIndexed(steps, { _, step -> step.task.id }) { i, step -> PanelRow(i, steps.size) {
        Row(Modifier.fillMaxWidth().toggleRow(step) { model.toggle(listOf(step.task.id), !step.done, occurrenceId) }.heightIn(min = 52.dp)
            .padding(start = 14.dp + 16.dp * step.depth.coerceAtMost(4), end = 14.dp, top = 8.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (step.done) Icons.Rounded.CheckCircle else if (step.ready > 0) Icons.Rounded.RemoveCircleOutline else Icons.Rounded.RadioButtonUnchecked, null, Modifier.iconSize(), tint = if (step.ready > 0) colors.tertiary else colors.secondary)
            Text(step.task.title, style = type.bodyLarge, color = if (step.done) colors.secondary else colors.onSurface, textDecoration = if (step.done) TextDecoration.LineThrough else null)
        }
    } }
}
/** The whole row ticks the step; it is one checkbox for a screen reader. */
private fun Modifier.toggleRow(step: FocusStep, tick: () -> Unit) =
    clickable(onClickLabel = if (step.done) "Reopen" else "Complete", role = Role.Checkbox, onClick = tick)
        .semantics { toggleableState = if (step.done) ToggleableState.On else if (step.ready > 0) ToggleableState.Indeterminate else ToggleableState.Off; contentDescription = (if (step.done) "Reopen " else "Complete ") + step.task.title }
