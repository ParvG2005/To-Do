package daylight.core

import kotlinx.datetime.*
import kotlinx.serialization.Serializable
import kotlin.math.*

fun keyFor(value: String) = normalizedWords(value).joinToString(" ")

@Serializable data class Contribution(
    val taskId: String, val at: Long, val weekday: Int, val hour: Int, val setup: Preset, val accepted: Boolean
)
@Serializable data class Feedback(val action: String, val at: Long)
@Serializable data class MemoryRecord(
    val value: Preset, val samples: List<Contribution> = emptyList(), val feedback: List<Feedback> = emptyList()
) {
    fun weight(now: Long): Double {
        val p = value
        val frequency = min(1.0, log2(1.0 + p.seen + 2 * p.accepted) / 5.0)
        val days = p.lastUsedAt?.let { maxOf(0L, now - it) / 86400000.0 } ?: 0.0
        val decay = when { p.pinned -> 1.0; days >= 90 -> 0.0; else -> 0.5.pow(days / 30.0) }
        return maxOf(if (p.source == "pattern") 0.0 else 0.2, frequency) * decay
    }

    fun score(words: List<String>, at: LocalDateTime, listId: String?, now: Long): Double {
        if (value.muted || words.isEmpty()) return 0.0
        val tokens = normalizedWords(value.name)
        var i = 0
        var match = 0.0
        for (word in words) {
            while (i < tokens.size && !tokens[i].startsWith(word)) i++
            if (i >= tokens.size) return 0.0
            match += if (tokens[i] == word) 1.0 else if (i == 0) 0.7 else 0.4
            i++
        }
        var fit = 1.0
        if (samples.map { it.weekday }.mode() == at.date.weekday()) fit += 0.25
        samples.map { it.hour }.mode()?.let {
            if (abs(at.hour - it) in listOf(0, 1, 23)) fit += 0.25
        }
        if (samples.isNotEmpty() && samples.map { it.setup.listId }.mode() == listId) fit += 0.25
        return match / words.size * weight(now) * fit
    }
}

fun <T> List<T>.mode(): T? = groupingBy { it }.eachCount().maxByOrNull { it.value }?.key

fun Preset.prepared(env: Environment): Preset {
    val now = env.now().toLocalDateTime(env.zone())
    val time = timeOfDay?.let { LocalTime.parse(it) }
    var day = now.date
    if (time != null && time < now.time) day = day.shift(1)
    if (weekdays.isNotEmpty()) {
        require(weekdays.all { it in 1..7 })
        while (day.weekday() !in weekdays) day = day.shift(1)
    }
    val rule = when {
        repeatRule != null -> repeatRule.copy(startDate = day.toString(), pauses = emptyList())
        source != "built-in" -> null
        id == "weekly review" -> RepeatRule("weekly", day.toString(), weekdays = listOf(6))
        id == "water plants" -> RepeatRule("daily", day.toString(), interval = 3)
        id == "pay bills" -> RepeatRule("monthly", day.toString(), monthDay = day.dayOfMonth)
        else -> null
    }
    val block = if (time != null && durationMin != null)
        WorkBlock(date = day.toString(), time = timeOfDay, durationMin = durationMin).resolved(env.zone()) else null
    val due = if (time != null && durationMin == null) Deadline(day.toString(), timeOfDay).resolved(env.zone()) else null
    return copy(block = block, deadline = due, repeatRule = rule)
}
