package com.parvg.daylight

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.parvg.daylight.track.label
import daylight.core.*
import java.time.*

// The pictures of My progress. Each is one sentence to a screen reader, and nothing in it is told by colour alone.
// A chart is only drawn when it has something to show; the page says so otherwise.

private fun String.day() = LocalDate.parse(this)

/** Everything inside is drawn for the eye; [said] is what it shows. */
private fun Modifier.picture(said: String) = clearAndSetSemantics { contentDescription = inWords(said); role = Role.Image }

/** A tap on a day opens it. A screen reader opens the same days from "Each day" under the chart. */
private fun Modifier.touch(key: Any, open: () -> Unit) = pointerInput(key) { detectTapGestures { open() } }

/** How much of what was planned is done. */
@Composable internal fun CompletionRing(percent: Int, modifier: Modifier = Modifier) {
    val tray = colors.surfaceVariant
    val fill = colors.tertiary
    Canvas(modifier.size(84.dp).clearAndSetSemantics {}) {
        val line = Stroke(10.dp.toPx(), cap = StrokeCap.Round)
        inset(line.width / 2) {
            drawCircle(tray, style = Stroke(line.width))
            if (percent > 0) drawArc(fill, -90f, 360f * percent.coerceAtMost(100) / 100, false, style = line)
        }
    }
}

/** What a mark in a chart stands for. */
@Composable private fun Key(text: String, mark: DrawScope.() -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
    Canvas(Modifier.size(12.dp), mark)
    Text(text, style = type.bodySmall, color = colors.secondary)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun Keys(content: @Composable FlowRowScope.() -> Unit) =
    FlowRow(Modifier.padding(top = 10.dp).clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(16.dp), content = content)

/** The label under a narrow bar. With large text it may be cut off rather than wrap: the sentence has it in full. */
@Composable private fun Under(text: String, now: Boolean, modifier: Modifier = Modifier) = Text(text, modifier.fillMaxWidth().padding(top = 6.dp),
    style = if (now) type.labelMedium else type.labelSmall, color = if (now) colors.primary else colors.secondary, textAlign = TextAlign.Center, maxLines = 1, softWrap = false)

/** One bar for each day, with that day's capacity as a dashed line. What goes past it is red and starts at the line. */
@Composable internal fun LoadBars(days: List<DayProgress>, today: String, filtered: Boolean, open: (String) -> Unit) {
    val top = maxOf(60, days.maxOf { it.load }, days.maxOf { it.capacity ?: 0 }) * 1.08f
    val limits = days.mapNotNull { it.capacity?.takeIf { c -> c > 0 } }.distinct()
    val blue = colors.primary
    val red = colors.error
    val quiet = colors.secondary
    val other = colors.secondary.copy(alpha = .35f)
    val said = "Planned time each day. " + days.joinToString(". ") { d ->
        d.date.day().label("EEEE d") + ", " + duration(d.load) + (if (d.closed || d.capacity == null) "" else " of ${duration(d.capacity!!)}") + if (d.over > 0) ", over by ${duration(d.over)}" else if (d.closed) ", day off" else "" } + "."
    Column(Modifier.picture(said)) {
        Row {
            days.forEach { day ->
                val now = day.date == today
                Column(Modifier.weight(1f).touch(day.date) { open(day.date) }) {
                    Canvas(Modifier.fillMaxWidth().height(128.dp)) {
                        val scale = size.height / top
                        val wide = minOf(22.dp.toPx(), size.width * .55f)
                        val x = (size.width - wide) / 2
                        val limit = day.capacity?.takeIf { it > 0 } ?: Int.MAX_VALUE
                        val mine = if (filtered) day.minutes else day.load
                        clipPath(Path().apply {
                            val r = CornerRadius(4.dp.toPx())
                            addRoundRect(RoundRect(Rect(x, size.height - day.load * scale, x + wide, size.height), r, r))
                        }) {
                            fun part(from: Int, to: Int, color: Color) { if (to > from) drawRect(color, Offset(x, size.height - to * scale), Size(wide, (to - from) * scale)) }
                            part(0, minOf(mine, limit), blue)
                            part(mine, minOf(day.load, limit), other)
                            part(limit, day.load, red)
                        }
                        if (limit != Int.MAX_VALUE) drawLine(quiet, Offset(0f, size.height - limit * scale), Offset(size.width, size.height - limit * scale), 1.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())))
                    }
                    HorizontalDivider(color = colors.outlineVariant)
                    Under(if (days.size > 7) day.date.day().dayOfMonth.toString() else day.date.day().label("EEEEE"), now)
                }
            }
        }
        Keys {
            if (limits.isNotEmpty()) Key(if (limits.size == 1) "Capacity ${duration(limits[0])}" else "Capacity of each day") {
                drawLine(quiet, Offset(0f, center.y), Offset(size.width, center.y), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())))
            }
            if (days.any { it.over > 0 }) Key("Over capacity") { drawRect(red) }
            if (filtered && days.any { it.load > it.minutes }) Key("Other work") { drawRect(other) }
        }
    }
}

/** The same for a long range: one bar for each week. */
@Composable internal fun WeekBars(weeks: List<List<DayProgress>>, filtered: Boolean) {
    fun List<DayProgress>.sum() = sumOf { if (filtered) it.minutes else it.load }
    val top = maxOf(60, weeks.maxOf { it.sum() }) * 1.04f
    val blue = colors.primary
    val most = weeks.maxBy { it.sum() }
    val said = "Planned time each week, ${weeks.size} weeks. Between ${duration(weeks.minOf { it.sum() })} and ${duration(most.sum())} a week. Most from ${span(most.first().date, most.last().date)}."
    Column(Modifier.picture(said)) {
        Canvas(Modifier.fillMaxWidth().height(128.dp)) {
            val step = size.width / weeks.size
            weeks.forEachIndexed { i, week ->
                val high = week.sum() / top * size.height
                drawRoundRect(blue, Offset(i * step + step * .15f, size.height - high), Size(step * .7f, high), CornerRadius(minOf(3.dp.toPx(), step / 5)))
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        Row(Modifier.padding(top = 6.dp)) {
            Text(weeks.first().first().date.day().label("d MMM"), Modifier.weight(1f), style = type.labelSmall, color = colors.secondary)
            Text(weeks.last().last().date.day().label("d MMM"), style = type.labelSmall, color = colors.secondary)
        }
    }
}

/** A calendar where a darker day has more planned time. A day past its capacity also has a red line under its number. */
@Composable internal fun LoadMap(days: List<DayProgress>, today: String, firstWeekday: Int, filtered: Boolean, open: (String) -> Unit) {
    fun DayProgress.much() = if (filtered) minutes else load
    val first = days.first().date.day()
    val anchor = planWeek(first, firstWeekday)
    val pad = (first.toEpochDay() - anchor.toEpochDay()).toInt()
    val most = days.maxBy { it.much() }
    val busy = days.count { it.much() > 0 }
    val over = days.filter { it.over > 0 }
    val said = "Planned time on ${counted(days.size, "day")}. ${duration(days.sumOf { it.much() })} in all, on ${counted(busy, "day")}. Most on ${most.date.day().label("EEEE d MMMM")}, ${duration(most.much())}." +
        if (over.isEmpty()) "" else " Over capacity on ${over.joinToString { it.date.day().label("d MMMM") }}."
    val blue = colors.primary
    val red = colors.error
    Column(Modifier.picture(said), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { repeat(7) { Under(anchor.plusDays(it.toLong()).label("EEEEE"), false, Modifier.weight(1f)) } }
        for (week in 0..(pad + days.size - 1) / 7) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(7) { column ->
                val day = days.getOrNull(week * 7 + column - pad)
                if (day == null) Spacer(Modifier.weight(1f)) else {
                    // Four steps, so that two days can be told apart. The number stays readable on the darkest.
                    val step = if (day.much() == 0) 0 else 1 + (day.much() * 4 / (most.much() + 1)).coerceAtMost(3)
                    Box(Modifier.weight(1f).heightIn(min = 40.dp).clip(RoundedCornerShape(6.dp)).background(if (step == 0) colors.surfaceVariant.copy(alpha = .5f) else blue.copy(alpha = .1f + step * .085f))
                        .then(if (day.date == today) Modifier.border(1.5.dp, blue, RoundedCornerShape(6.dp)) else Modifier)
                        .drawBehind { if (day.over > 0) drawLine(red, Offset(size.width * .25f, size.height - 5.dp.toPx()), Offset(size.width * .75f, size.height - 5.dp.toPx()), 2.5.dp.toPx(), StrokeCap.Round) }
                        .touch(day.date) { open(day.date) }, contentAlignment = Alignment.Center) {
                        Text(day.date.day().dayOfMonth.toString(), style = if (day.date == today) type.labelLarge else type.bodySmall, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
        Keys {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Less", style = type.bodySmall, color = colors.secondary)
                for (step in 1..4) Spacer(Modifier.size(12.dp).background(blue.copy(alpha = .1f + step * .085f), RoundedCornerShape(3.dp)))
                Text("More", style = type.bodySmall, color = colors.secondary)
            }
            if (over.isNotEmpty()) Key("Over capacity") { drawLine(red, Offset(0f, center.y), Offset(size.width, center.y), 2.5.dp.toPx(), StrokeCap.Round) }
        }
    }
}

/** Planned items as an outline with the done ones filled in, for each day or each week. */
internal class DonePart(val name: String, val short: String, val now: Boolean, val planned: Int, val done: Int)
@Composable internal fun DoneBars(parts: List<DonePart>, unit: String) {
    val top = parts.maxOf { it.planned }.coerceAtLeast(1)
    // A date is wider than a bar, so of many days or of weeks only the ends are named.
    val each = unit == "day" && parts.size <= 14
    val outline = colors.secondary
    val fill = colors.tertiary
    val said = "Planned and done each $unit. " + if (parts.size <= 14) parts.joinToString(". ") { "${it.name} ${it.done} of ${it.planned}" } + "."
        else parts.maxBy { it.done }.let { best -> "Between ${parts.minOf { it.planned }} and $top planned. Most done on ${best.name}, ${best.done} of ${best.planned}." }
    Column(Modifier.picture(said)) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            parts.forEach { part ->
                Column(Modifier.weight(1f)) {
                    Canvas(Modifier.fillMaxWidth().height(96.dp)) {
                        val scale = (size.height - 1.dp.toPx()) / top
                        val wide = minOf(22.dp.toPx(), size.width * .6f)
                        val x = (size.width - wide) / 2
                        val r = CornerRadius(minOf(4.dp.toPx(), wide / 4))
                        if (part.done > 0) drawRoundRect(fill, Offset(x, size.height - part.done * scale), Size(wide, part.done * scale), r)
                        if (part.planned > 0) drawRoundRect(outline, Offset(x, size.height - part.planned * scale), Size(wide, part.planned * scale), r, Stroke(1.dp.toPx()))
                    }
                    HorizontalDivider(color = colors.outlineVariant)
                    if (each) Under(part.short, part.now)
                }
            }
        }
        if (!each) Row(Modifier.padding(top = 6.dp)) {
            Text(parts.first().short, Modifier.weight(1f), style = type.labelSmall, color = colors.secondary)
            Text(parts.last().short, style = type.labelSmall, color = colors.secondary)
        }
        Keys {
            Key("Planned") { drawRoundRect(outline, style = Stroke(1.dp.toPx()), cornerRadius = CornerRadius(2.dp.toPx())) }
            Key("Done") { drawRoundRect(fill, cornerRadius = CornerRadius(2.dp.toPx())) }
        }
    }
}

/** The timed work of one day from left to right. What overlaps goes on a line of its own. */
@Composable internal fun DayTimeline(model: Planner, events: List<PlanEvent>, zone: ZoneId) {
    class Piece(val event: PlanEvent, val from: Float, val to: Float)
    fun hour(at: Long) = Instant.ofEpochMilli(at).atZone(zone).let { it.hour + it.minute / 60f }
    val pieces = events.map { e -> hour(e.segmentStart!!).let { from -> Piece(e, from, (from + e.minutes / 60f).coerceAtMost(24f)) } }.sortedBy { it.from }
    val lines = mutableListOf<MutableList<Piece>>()
    for (piece in pieces) (lines.find { it.last().to <= piece.from } ?: mutableListOf<Piece>().also { lines += it }) += piece
    val start = minOf(8f, kotlin.math.floor(pieces.first().from))
    val end = maxOf(20f, kotlin.math.ceil(pieces.maxOf { it.to }))
    fun clock(hour: Float) = model.time(LocalTime.of(hour.toInt() % 24, 0).toString())
    val said = "The day in order. " + pieces.joinToString(". ") { p -> "${model.time(Instant.ofEpochMilli(p.event.segmentStart!!).atZone(zone).toLocalTime().toString())} ${model.label(p.event)}, ${duration(p.event.minutes)}" +
        (if (p.event.done) ", done" else "") + if (p.event.overlap) ", overlaps" else "" } + "."
    val blue = colors.primary
    val soft = colors.primaryContainer
    val moss = colors.tertiary
    val line = colors.outlineVariant
    Column(Modifier.picture(said)) {
        Canvas(Modifier.fillMaxWidth().height((lines.size * 22 + 6).dp)) {
            val scale = size.width / (end - start)
            for (i in 0..4) (i * size.width / 4).let { drawLine(line, Offset(it, 0f), Offset(it, size.height), 1.dp.toPx()) }
            lines.forEachIndexed { row, parts -> for (p in parts) {
                val at = Offset((p.from - start) * scale + 1.dp.toPx(), (row * 22 + 4).dp.toPx())
                val box = Size(((p.to - p.from) * scale - 2.dp.toPx()).coerceAtLeast(3.dp.toPx()), 18.dp.toPx())
                val r = CornerRadius(4.dp.toPx())
                if (p.event.done) drawRoundRect(moss, at, box, r)
                else { drawRoundRect(soft, at, box, r); drawRoundRect(blue, at, box, r, Stroke(1.5.dp.toPx())) }
            } }
        }
        HorizontalDivider(color = line)
        val marks = if (LocalDensity.current.fontScale > 1.5f) 1 else 2
        Row(Modifier.padding(top = 6.dp)) {
            for (i in 0..marks) Text(clock(start + (end - start) * i / marks), Modifier.weight(1f), style = type.labelSmall, color = colors.secondary, maxLines = 1,
                textAlign = when (i) { 0 -> TextAlign.Start; marks -> TextAlign.End; else -> TextAlign.Center })
        }
        Keys {
            if (pieces.any { !it.event.done }) Key("Planned") { drawRoundRect(soft, cornerRadius = CornerRadius(2.dp.toPx())); drawRoundRect(blue, style = Stroke(1.dp.toPx()), cornerRadius = CornerRadius(2.dp.toPx())) }
            if (pieces.any { it.event.done }) Key("Done") { drawRoundRect(moss, cornerRadius = CornerRadius(2.dp.toPx())) }
        }
    }
}
