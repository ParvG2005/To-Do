package daylight.core

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/** What the person chose for one tracker's own screens. [amounts] are in the unit its field is stored in. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class TrackerChoices(
    @EncodeDefault(NEVER) val amounts: List<String> = emptyList(), @EncodeDefault(NEVER) val favorite: Boolean = false,
    @EncodeDefault(NEVER) val milestones: Boolean = false
)
/** Changes them. What is left out stays as it is. [amounts] are in the unit that is shown; an empty list goes back to
 * the usual ones. */
@Serializable data class TrackerChoicesInput(
    val trackerId: String, val amounts: List<Double>? = null, val favorite: Boolean? = null, val milestones: Boolean? = null
)

/** One button. [value] is what is stored, [shown] the same in the unit people read: 1 glass is 250 ml. */
@Serializable data class QuickAmount(val value: String, val shown: Double)
/** The latest log of the last few minutes. [shown] is null when it has no amount. */
@Serializable data class RecentLog(val entryId: String, val at: Long, val shown: Double?)

/** What can be logged with one tap. [from] says where the amounts come from: "chosen", "learned" or "usual". Without
 * [amounts], or when [sheet] is true, only the log sheet can fill in what is needed. [confirm]: medication or Private,
 * so ask before it is saved. */
@Serializable data class QuickLogView(
    val trackerId: String, val fieldId: String?, val type: String?, val unit: String, val amounts: List<QuickAmount>, val from: String,
    val sheet: Boolean, val confirm: Boolean, val recent: RecentLog?, val favorite: Boolean, val milestones: Boolean
)

/** Logs one amount: a [value] from a [QuickAmount], or an [amount] of one's own in the unit that is shown. [confirmed]
 * is true after the person agreed. */
@Serializable data class QuickLogRequest(
    val trackerId: String, val value: String? = null, val amount: Double? = null, val at: Long? = null, val confirmed: Boolean = false
)

/** One day of a tracker. [state] is "none" (nothing logged), "missed", "excused", "met", "over" (more than an at-most
 * goal allows), or "logged" when there is nothing to judge: no goal for each day, or today is still going. [share] is
 * the percentage of the goal. */
@Serializable data class TrackerDay(val day: String, val state: String, val entries: Int, val amount: Double, val share: Int?)
@Serializable data class TrackerMonth(
    val trackerId: String, val month: String, /** Of every amount; empty when they count logs. */ val unit: String, val days: List<TrackerDay>,
    /** Null while the person has them off. */
    val milestones: Milestones?
)
/** Days with a log in all, whether or not they were in a row. */
@Serializable data class Milestones(val days: Int, val reached: List<Milestone>, val next: Int)
@Serializable data class Milestone(val days: Int, val on: String)

/** How a tracker's amounts are logged, shown and rounded. */
object QuickLog {
    /** How long the same log counts as a likely mistake. */
    const val AGAIN = 5 * 60_000L
    private const val MAX = 3
    private val numeric = setOf("count", "number", "duration")

    /** The field a tap fills in: the one its goal counts, else the only one that must be filled, else the first number. */
    fun field(t: Tracker): TrackField? {
        val open = t.fields.filter { !it.hidden && it.type != "derived" }
        return open.find { it.id == t.goal?.fieldId && it.type in numeric }
            ?: open.singleOrNull { it.required }?.takeIf { it.type in numeric || it.type == "yesNo" }
            ?: open.firstOrNull { it.type in numeric }
    }

    /** Glasses are read as millilitres, so that a button says what is really in it. */
    fun unit(f: TrackField) = if (f.displayUnit == "glasses") "ml" else f.displayUnit
    fun shown(f: TrackField, value: Double): Double = round(TrackMath.convert(value, f.unit, unit(f)), if (unit(f) == "ml") 0 else 1)
    /** The nearest amount this field can hold. */
    fun stored(f: TrackField, shown: Double): String {
        val value = TrackMath.convert(shown, unit(f), f.unit)
        return text(round(value, when { f.unit == "glasses" -> 1; f.type == "count" || f.type == "duration" -> 0; else -> 2 }))
    }
    private fun round(value: Double, places: Int): Double = (0 until places).fold(1.0) { x, _ -> x * 10 }.let { kotlin.math.round(value * it) / it }
    private fun text(value: Double) = if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()

    fun confirm(t: Tracker) = t.isPrivate || t.starterKind == "medication"
    /** A dose has a time and a schedule, and other trackers can need a choice that no button knows. */
    fun sheet(t: Tracker, f: TrackField?) = f == null || t.starterKind == "medication" ||
        t.fields.any { it.required && !it.hidden && it.type != "derived" && it.id != f.id && it.defaultValue == null }

    /** [logs] are the entries that count, the latest last. */
    fun amounts(t: Tracker, f: TrackField, logs: List<TrackEntry>, chosen: List<String>): Pair<String, List<QuickAmount>> {
        fun amount(value: String) = QuickAmount(value, value.toDoubleOrNull()?.let { shown(f, it) } ?: 1.0)
        if (f.type == "yesNo") return "usual" to listOf(amount("true"))
        if (chosen.isNotEmpty()) return "chosen" to chosen.map(::amount)
        val values = logs.filter { it.source != "health" }.mapNotNull { it.value(f.id)?.toDoubleOrNull()?.takeIf { value -> value > 0 } }.asReversed()
        // Said twice or more it is a habit. The order of the first look keeps the latest one ahead in a tie.
        val habits = values.groupingBy { text(it) }.eachCount().filter { it.value > 1 }.entries.sortedByDescending { it.value }.map { it.key }.take(MAX)
        val usual = usual(t, f)
        val all = (habits + usual).distinctBy { it.toDouble() }.take(MAX).ifEmpty { listOfNotNull(values.firstOrNull()?.let(::text)) }
        return (if (habits.isEmpty() && usual.isNotEmpty()) "usual" else "learned") to all.map(::amount).sortedBy { it.shown }
    }

    private fun usual(t: Tracker, f: TrackField): List<String> {
        val target = t.goal?.takeIf { it.fieldId == f.id && it.period == "day" }?.target ?: 0.0
        return when {
            unit(f) == "ml" -> listOf(250.0, 500.0, 1000.0).map { stored(f, it) }
            unit(f) == "oz" -> listOf(8.0, 16.0, 32.0).map { stored(f, it) }
            f.type == "duration" -> if (target in 1.0..20.0) listOf("5", "10", "20") else listOf("15", "30", "60")
            f.type != "count" -> emptyList()
            // Steps in parts of the goal, in round numbers.
            target >= 100 -> listOf(8, 4, 2).map { part ->
                val step = generateSequence(10L) { it * 10 }.takeWhile { it * 10 <= target / part }.lastOrNull() ?: 10L
                (maxOf(1L, kotlin.math.round(target / part / step).toLong()) * step).toString()
            }
            target >= 10 -> listOf(target / 4, target / 2, target).map { text(kotlin.math.round(it)) }
            else -> listOf("1")
        }
    }

    private val marks = listOf(7, 30, 100, 200, 365)
    /** [days] with a log, in order. */
    fun milestones(days: List<String>): Milestones {
        val all = generateSequence(0) { it + 1 }.map { i -> marks.getOrNull(i) ?: (365 * (i - marks.size + 2)) }
        return Milestones(days.size, all.takeWhile { it <= days.size }.map { Milestone(it, days[it - 1]) }.toList(), all.first { it > days.size })
    }
}
