package daylight.core

import kotlinx.datetime.*
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt

object TrackMath {
    private val scales = mapOf("ml" to 1.0, "glasses" to 250.0, "oz" to 29.5735,
        "kg" to 1.0, "lb" to 0.45359237, "cm" to 1.0, "in" to 2.54)
    fun convert(value: Double, from: String, to: String): Double {
        if (from == to) return value
        require(listOf(setOf("ml", "oz", "glasses"), setOf("kg", "lb"), setOf("cm", "in")).any { from in it && to in it })
        return value * scales.getValue(from) / scales.getValue(to)
    }

    /** [value] in [unit] as [f] stores it. Glasses are kept to the millilitre, so a can of 330 ml stays 330 ml. */
    fun stored(f: TrackField, value: Double, unit: String): Double =
        convert(value, unit, f.unit).let { if (f.unit == "glasses") round(it * ML) / ML else it }
    private const val ML = 250
    /** With room for what a division leaves behind. */
    private fun wholeMl(glasses: Double) = (glasses * ML).let { abs(it - round(it)) < 1e-6 }

    fun values(t: Tracker, input: List<TrackValue>, health: Boolean = false): List<TrackValue> {
        val map = input.associateBy { it.fieldId }.toMutableMap()
        require(map.size == input.size && map.keys.all { id -> t.fields.any { it.id == id && !it.hidden && it.type != "derived" } }) { "Some of those values don’t fit the tracker’s fields." }
        for (f in t.fields.filterNot { it.hidden || it.type == "derived" }) {
            val v = map[f.id] ?: f.defaultValue?.let { TrackValue(f.id, it).also { value -> map[f.id] = value } }
            if (v == null) {
                require(!f.required || health) { "Enter " + f.name }
                continue
            }
            val raw = v.value
            val valid = when (f.type) {
                "time" -> raw.length == 5 && runCatching { LocalTime.parse(raw) }.isSuccess
                "number", "duration", "count" -> raw.toDoubleOrNull()?.let { number ->
                    number.isFinite() && (f.type == "number" || number >= 0) &&
                        (f.type != "count" || number % 1.0 == 0.0 || (f.unit == "glasses" && wholeMl(number)))
                } == true
                "scale" -> raw.toIntOrNull() in 1..5
                "yesNo" -> raw == "true" || raw == "false"
                "text" -> raw.isNotBlank() && raw.length <= 2000
                "single", "multi" -> v.choices.isNotEmpty() && (f.type != "single" || v.choices.size == 1) &&
                    v.choices.distinct().size == v.choices.size && v.choices.all { option -> f.options.any { it.id == option } }
                else -> false
            }
            require(valid) { "Check " + f.name }
        }
        for (f in t.fields.filter { !it.hidden && it.type == "derived" }) {
            val sources = f.inputs.mapNotNull { map[it]?.value }
            if (sources.size != f.inputs.size) {
                require(!f.required || health) { "Complete the fields for " + f.name }
                continue
            }
            val result = if (f.formula == "elapsed") {
                val times = sources.map { LocalTime.parse(it).toSecondOfDay() / 60 }
                ((times[1] - times[0] + 1440) % 1440).toString()
            } else sources.sumOf { it.toDouble() }.toString()
            map[f.id] = TrackValue(f.id, result)
        }
        require(map.isNotEmpty()) { "Add a value" }
        return map.values.toList()
    }

    fun cycle(t: Tracker, entries: List<TrackEntry>): CycleEstimate? {
        if (t.starterKind != "period") return null
        val field = t.fields.firstOrNull { it.role == "periodFlow" } ?: return null
        val days = entries.filter { e -> e.deletedAt == null && e.trackerId == t.id &&
            e.values.any { it.fieldId == field.id && it.choices.any { id -> id in setOf("light", "medium", "heavy") } }
        }.map { LocalDate.parse(it.day) }.distinct().sorted()
        val starts = days.filterIndexed { i, day -> i == 0 || days[i - 1].daysUntil(day) >= 3 }
        val lengths = starts.zipWithNext { a, b -> a.daysUntil(b) }.takeLast(6)
        if (lengths.size < 2) return null
        val avg = lengths.average().roundToInt()
        val variable = lengths.max() - lengths.min() > 7
        fun offset(n: Int) = starts.last().plus(n, DateTimeUnit.DAY).toString()
        return CycleEstimate(avg, offset(avg), offset(if (variable) lengths.min() else avg),
            offset(if (variable) lengths.max() else avg), offset(avg - 14), offset(avg - 19), offset(avg - 13))
    }
}

data class TrackWindow(val start: LocalDate, val end: LocalDate, val rolling: Boolean = false)
fun TrackGoal.window(day: LocalDate, firstWeekday: Int, saved: (String) -> TrackWindow?): TrackWindow {
    val start = when (period) {
        "week" -> day.minus((day.dayOfWeek.isoDayNumber % 7 + 1 - (firstWeekday.takeIf { it > 0 } ?: 2) + 7) % 7, DateTimeUnit.DAY)
        "month" -> LocalDate(day.year, day.monthNumber, 1)
        "custom" -> return rangeId?.let(saved) ?: TrackWindow(LocalDate.parse(requireNotNull(start)), LocalDate.parse(requireNotNull(end)))
        else -> day
    }
    return TrackWindow(start, when (period) {
        "week" -> start.plus(6, DateTimeUnit.DAY)
        "month" -> start.plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)
        else -> start
    })
}

class GoalHistory(private val t: Tracker, entries: List<TrackEntry>, excuses: List<Excuse>,
                  private val firstWeekday: Int, private val saved: (String) -> TrackWindow?) {
    private val logs = entries.filter { it.trackerId == t.id && it.deletedAt == null }.groupBy { LocalDate.parse(it.day) }
    private val breaks = excuses.filter { it.trackerId == null || it.trackerId == t.id }
    private fun excused(day: LocalDate) = breaks.any { day.toString() in it.start..it.end }
    fun amount(g: TrackGoal, window: TrackWindow): Double {
        var sum = 0.0
        var date = window.start
        while (date <= window.end) {
            logs[date]?.let { day ->
                val fieldId = g.fieldId
                sum += if (fieldId == null) day.size.toDouble() else day.sumOf { it.value(fieldId)?.toDoubleOrNull() ?: 0.0 }
            }
            date = date.plus(1, DateTimeUnit.DAY)
        }
        return sum
    }

    fun progress(today: LocalDate, reminder: Boolean): TrackProgress {
        val count = logs[today]?.size ?: 0
        val g = t.goal
        val current = g?.window(today, firstWeekday, saved)
        val total = if (g != null && current != null) amount(g, current) else count.toDouble()
        val met = g != null && if (g.atMost) current != null && !current.rolling && current.end < today && total <= g.target else total >= g.target
        val due = when (t.checkIn) {
            "hidden" -> false
            "pinned" -> true
            else -> reminder || (g != null && !g.atMost && current != null && today in current.start..current.end &&
                (g.period == "day" || !met))
        }
        var streak = 0
        var best = 0
        var missed = 0
        var completed = 0
        var cursor = t.revisions.firstOrNull()?.since?.let(LocalDate::parse) ?: today
        while (cursor <= today) {
            val revision = t.revisions.lastOrNull { it.since <= cursor.toString() }
            val goal = if (revision == null) g else revision.goal
            if (goal == null || goal.period == "custom") {
                streak = 0
                val next = t.revisions.firstOrNull { it.since > cursor.toString() } ?: break
                cursor = LocalDate.parse(next.since)
                continue
            }
            val window = goal.window(cursor, firstWeekday, saved)
            val next = t.revisions.firstOrNull { it.since > cursor.toString() && it.since <= window.end.toString() }
            if (next != null) { cursor = LocalDate.parse(next.since); continue }
            var d = window.start
            while (d <= window.end && excused(d)) d = d.plus(1, DateTimeUnit.DAY)
            if (d <= window.end) {
                val ended = window.end < today
                val value = amount(goal, window)
                if (if (goal.atMost) ended && value <= goal.target else value >= goal.target) {
                    streak++
                    best = maxOf(best, streak)
                    if (ended) completed++
                } else if (ended) { missed++; streak = 0 }
            }
            cursor = window.end.plus(1, DateTimeUnit.DAY)
        }
        if (g?.period == "custom" || g == null) {
            streak = 0
            best = 0
            val evaluated = current != null && !current.rolling && current.end < today
            completed = if (evaluated && met) 1 else 0
            missed = if (evaluated && !met) 1 else 0
        }
        return TrackProgress(t.id, due, count, total, met, streak, best, missed, completed,
            current?.start?.toString(), current?.end?.toString(), TrackMath.cycle(t, logs.values.flatten()), week = week(today))
    }

    /** Per-day status for the week containing [today], using the streak's goal revision and aggregation rules. */
    fun week(today: LocalDate): List<TrackDay> =
        days(TrackGoal("week", 0.0).window(today, firstWeekday) { null }.start, 7, today)

    /** Per-day status for [count] days from [first]; [TrackDay.met] is set only under a daily goal. */
    fun days(first: LocalDate, count: Int, today: LocalDate): List<TrackDay> {
        return (0 until count).map { offset ->
            val day = first.plus(offset, DateTimeUnit.DAY)
            val revision = t.revisions.lastOrNull { it.since <= day.toString() }
            val goal = if (revision == null) t.goal else revision.goal
            val met = goal?.takeIf { it.period == "day" }?.let { g ->
                val value = amount(g, TrackWindow(day, day))
                if (g.atMost) day < today && value <= g.target else value >= g.target
            }
            TrackDay(day.toString(), logs[day].orEmpty().isNotEmpty(), met, excused(day))
        }
    }
}
