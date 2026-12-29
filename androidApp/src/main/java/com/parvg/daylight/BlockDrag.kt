package com.parvg.daylight

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.unit.*
import daylight.core.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.roundToInt

/** A planned block that can be moved by hand: it has a time, it is open and it is not locked. */
internal val PlanEvent.movable get() = kind == "block" && block?.time != null && !done && !locked

/** The block being moved or resized on the timeline. Nothing is saved until it is dropped. */
@Stable internal class BlockDrag(private val scroll: LazyListState, private val scope: CoroutineScope) {
    var event by mutableStateOf<PlanEvent?>(null); private set
    var resizing by mutableStateOf(false); private set
    /** How far the finger has moved down the timeline, in pixels. */
    var shift by mutableFloatStateOf(0f); private set
    /** The new start, as minutes away from the old one, and the new length. Both in quarter hours. */
    var minutes by mutableIntStateOf(0); private set
    var length by mutableIntStateOf(0); private set
    val changed get() = event?.let { minutes != 0 || length != it.block?.durationMin } == true

    var rail: LayoutCoordinates? = null
    var list: LayoutCoordinates? = null
    val rows = TreeMap<Int, LayoutCoordinates>()
    /** The usual height of an hour, for times above the first row and below the last. */
    var hour = 1f
    private var clock = 0
    private var origin = 0f
    private var cursor = Offset.Zero

    private fun top(row: LayoutCoordinates) = rail?.takeIf { it.isAttached && row.isAttached }?.localPositionOf(row, Offset.Zero)?.y ?: 0f
    /** An hour is taller where its work needs the room, so times are read from the rows themselves. */
    fun y(minute: Int): Float {
        if (rows.isEmpty()) return 0f
        val row = rows[minute / 60]
        if (row != null) return top(row) + row.size.height * (minute % 60) / 60f
        val first = rows.firstEntry()!!
        val last = rows.lastEntry()!!
        return if (minute / 60 < first.key) top(first.value) - (first.key * 60 - minute) * hour / 60
            else top(last.value) + last.value.size.height + (minute - (last.key + 1) * 60) * hour / 60
    }
    private fun minute(y: Float): Float {
        val first = rows.firstEntry() ?: return 0f
        val at = rows.entries.lastOrNull { top(it.value) <= y } ?: return first.key * 60 - (top(first.value) - y) * 60 / hour
        val inside = y - top(at.value)
        val height = at.value.size.height
        return at.key * 60 + if (inside <= height || at.key != rows.lastKey()) inside * 60 / height else 60 + (inside - height) * 60 / hour
    }
    private fun railY() = cursor.y - (rail?.takeIf { it.isAttached }?.positionInRoot()?.y ?: 0f)

    fun begin(e: PlanEvent, clock: Int, edge: Boolean, at: Offset) {
        this.clock = clock
        resizing = edge
        length = e.block?.durationMin ?: 0
        minutes = 0
        cursor = at
        origin = railY()
        shift = 0f
        event = e
    }
    fun track(at: Offset = cursor) {
        val e = event ?: return
        cursor = at
        shift = railY() - origin
        pull = edge()
        val from = if (resizing) clock + e.minutes else clock
        val moved = minute(y(from) + shift) - from
        // A few pixels either way are not a change, even for work that starts off the quarter hour.
        if (abs(moved) < 7.5f) { minutes = 0; length = e.block?.durationMin ?: 0 }
        else if (resizing) length = (((e.block?.durationMin ?: 0) + moved) / 15).roundToInt().times(15).coerceAtLeast(15)
        else minutes = ((clock + moved) / 15).roundToInt().times(15).coerceIn(0, 1425) - clock
    }
    fun cancel() { event = null; shift = 0f; pull = 0f }
    /** The block settles on its new place, then [save] runs. */
    fun drop(save: (PlanEvent, Int?, Int?) -> Unit) {
        val e = event ?: return
        if (!changed) return cancel()
        val from = if (resizing) clock + e.minutes else clock
        val target = y(from + if (resizing) length - (e.block?.durationMin ?: 0) else minutes) - y(from)
        val start = minutes.takeIf { !resizing }
        val size = length.takeIf { resizing }
        pull = 0f
        scope.launch {
            animate(shift, target) { value, _ -> shift = value }
            if (event !== e) return@launch
            cancel()
            save(e, start, size)
        }
    }
    /** Which way the page should scroll: up while the block is held near its top, down near its bottom. */
    private var pull by mutableFloatStateOf(0f)
    private fun edge(): Float {
        val page = list?.takeIf { it.isAttached }?.boundsInRoot() ?: return 0f
        val edge = hour * 1.2f
        return when {
            shift < 0 && cursor.y < page.top + edge -> cursor.y - page.top - edge
            shift > 0 && cursor.y > page.bottom - edge -> cursor.y - page.bottom + edge
            else -> 0f
        }
    }
    @Composable fun AutoScroll() {
        if (event == null || pull == 0f) return
        LaunchedEffect(Unit) {
            while (pull != 0f && scroll.dispatchRawDelta(pull / 6) != 0f) { withFrameNanos {}; track() }
        }
    }
}

/** Hold to pick the block up; hold near its lower edge to change its length. Letting go without moving opens the menu. */
internal fun Modifier.holdToMove(e: PlanEvent, clock: Int, drag: BlockDrag, save: (PlanEvent, Int?, Int?) -> Unit, menu: () -> Unit) = composed {
    val haptics = LocalHapticFeedback.current
    var place by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val drop by rememberUpdatedState(save)
    onGloballyPositioned { place = it }.pointerInput(e, clock, drag) {
        var travelled = Offset.Zero
        var moved = false
        fun root(point: Offset) = place?.takeIf { it.isAttached }?.localToRoot(point)
        detectDragGesturesAfterLongPress(
            onDragStart = { point ->
                travelled = Offset.Zero
                moved = false
                // Work that goes on after midnight ends on another day, so only its start can be dragged here.
                val whole = e.segmentEnd == null || e.segmentEnd == (e.start.epochMillis ?: 0) + (e.block?.durationMin ?: 0) * 60_000L
                val edge = point.y > size.height - minOf(24.dp.toPx(), size.height / 3f)
                root(point)?.let {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    drag.begin(e, clock, whole && edge, it)
                }
            },
            onDragCancel = { drag.cancel() },
            onDragEnd = { if (moved) drag.drop(drop) else { drag.cancel(); menu() } },
            onDrag = { change, amount ->
                change.consume()
                travelled += amount
                if (!moved && travelled.getDistance() > viewConfiguration.touchSlop) moved = true
                if (moved) root(change.position)?.let(drag::track)
            }
        )
    }
}

/** What the drag would do: read in the background, and the last answer stays until the next one is ready. */
@Composable internal fun rememberPreview(model: Planner, request: MoveRequest?): MovePreview? {
    var shown by remember { mutableStateOf<MovePreview?>(null) }
    LaunchedEffect(request, model.state) {
        shown = if (request == null) null else withContext(Dispatchers.Default) { model.previewMove(request) } ?: shown
    }
    return shown.takeIf { request != null }
}

/** The time the held block would take. */
internal fun Planner.range(e: PlanEvent, drag: BlockDrag): String {
    val start = startOf(e).plusMinutes(drag.minutes.toLong())
    return time(start.toLocalTime().toString()) + "–" + time(start.plusMinutes(drag.length.toLong()).toLocalTime().toString())
}

/** The new time range, that day's load, and what would be wrong with it. Shown while a finger holds the block. */
@Composable internal fun DragPreview(model: Planner, drag: BlockDrag, modifier: Modifier) {
    val e = drag.event ?: return
    val start = model.startOf(e).plusMinutes(drag.minutes.toLong())
    val move = rememberPreview(model, model.moveOf(e, start.takeIf { drag.minutes != 0 }, drag.length))
    val deadline = remember(e) { model.deadlineOf(e) }
    Panel(modifier.testTag("move-preview")) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${model.range(e, drag)} · ${duration(drag.length)}", style = type.titleMedium)
            move?.let { MoveFacts(model, it, deadline) }
        }
    }
}

/** At least as tall as the time it takes. It may reach over the empty hours below, so those rows keep their size.
 * Other items can make its own hour taller, so with them it fills that and goes on for the [beyond] minutes after it. */
internal fun Modifier.toScale(minutes: Int, room: Int, beyond: Int, hour: Dp, extra: () -> Float) = layout { item, limits ->
    val natural = item.minIntrinsicHeight(limits.maxWidth)
    val unit = hour.toPx() / 60
    if (beyond > 0) {
        val own = if (limits.hasBoundedHeight) maxOf(natural, limits.maxHeight) else natural
        val whole = item.measure(limits.copy(minHeight = (own + (beyond * unit).roundToInt() + extra().roundToInt()).coerceAtLeast(natural), maxHeight = Constraints.Infinity))
        return@layout layout(whole.width, own) { whole.place(0, 0) }
    }
    val scaled = (minutes * unit).roundToInt()
    val tall = maxOf(natural, scaled)
    val placed = item.measure(limits.copy(minHeight = (tall + extra().roundToInt()).coerceAtLeast(natural), maxHeight = Constraints.Infinity))
    // Only what its time does not cover needs more room in its own row.
    layout(placed.width, minOf(tall, (room * unit).roundToInt() + tall - scaled)) { placed.place(0, 0) }
}

/** [e] as it is saved now. The timeline is read in the background, so a second quick action can come before it shows the first. */
private fun Planner.latest(e: PlanEvent): PlanEvent? {
    val blocks = if (e.occurrenceId == null) item(e.taskId)?.blocks else store.occurrence(e.taskId, e.occurrenceId.orEmpty())?.blocks
    return blocks?.find { it.id == e.block?.id }?.let { e.copy(start = it.start(), block = it) }
}

/** Every drag as an action for screen readers. A repeating block changes on this date only. */
@Composable internal fun moveActions(model: Planner, e: PlanEvent): List<CustomAccessibilityAction> {
    if (e.block == null || e.done || e.locked) return emptyList()
    fun action(label: String, start: (LocalDateTime) -> LocalDateTime? = { null }, minutes: (Int) -> Int? = { null }) =
        CustomAccessibilityAction(label) {
            val at = model.latest(e) ?: return@CustomAccessibilityAction false
            val move = model.previewMove(model.moveOf(at, start(model.startOf(at)), minutes(at.block!!.durationMin)))
            move != null && model.saveMove(at, move, if (e.occurrenceId == null) "all" else "one")
        }
    val length = e.block!!.durationMin
    fun step(direction: Int) = { at: LocalDateTime ->
        at.toLocalDate().atStartOfDay().plusMinutes(quarterStep(at.hour * 60 + at.minute, direction).toLong()) }
    return listOfNotNull(
        action("Move 15 minutes earlier", step(-1)).takeIf { e.movable },
        action("Move 15 minutes later", step(1)).takeIf { e.movable },
        action("Make 15 minutes longer", minutes = { quarterStep(it, 1) }).takeIf { e.movable },
        action("Make 15 minutes shorter", minutes = { minutes -> quarterStep(minutes, -1).takeIf { it > 0 } ?: minutes }).takeIf { e.movable && length > 15 },
        action("Move to the previous day", { it.minusDays(1) }),
        action("Move to the next day", { it.plusDays(1) }))
}
