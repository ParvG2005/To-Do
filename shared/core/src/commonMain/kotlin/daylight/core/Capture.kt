package daylight.core

import kotlinx.datetime.*
import kotlinx.serialization.Serializable
import kotlin.time.Duration.Companion.minutes

@Serializable data class ParsedCapture(
    val title: String, val deadline: Deadline? = null, val phrase: String? = null, val suggestions: List<Preset> = emptyList(),
    val block: WorkBlock? = null, val repeatRule: RepeatRule? = null,
    val alerts: List<Alert> = emptyList()
) {
    fun command(listId: String? = null) = CreateTask(title = title, deadline = deadline, listId = listId, block = block, repeatRule = repeatRule, alerts = alerts.ifEmpty { null })
}

private val weekdays = DayOfWeek.entries.flatMap { listOf(it.name, it.name.take(3)) }.joinToString("|")
private val months = Month.entries.flatMap { listOf(it.name, it.name.take(3)) }.joinToString("|")
private val weekday = Regex("(?:next\\s+)?(?:$weekdays)", RegexOption.IGNORE_CASE)
private const val nth = "(?:st|nd|rd|th)"
private val dayPart = "(?:today|tonight|(?:the\\s+)?day\\s+after\\s+tomorrow|tomorrow|tmrw|tmr|${weekday.pattern}|" +
    "(?:$months)\\s+\\d{1,2}$nth?|\\d{1,2}$nth?\\s+(?:of\\s+)?(?:$months))"
private val timePart = "(?:noon|(?:1[0-2]|0?[1-9])(?::[0-5]\\d)?\\s*[ap]m|(?:[01]?\\d|2[0-3]):[0-5]\\d)"
private val relative = "in\\s+\\d+\\s+(?:minutes?|min|hours?|days?|weeks?)"
private val grammar = Regex(
    "\\b(?:(on|by|at|due)\\s+)?(?:($relative)|($dayPart)(?:,?\\s+(?:at\\s+)?($timePart))?|($timePart)(?:\\s+(?:on\\s+)?($dayPart))?)(?![\\w:])",
    RegexOption.IGNORE_CASE
)

/** A day the parser does not know, right before a time it does: “5/1 5pm” must not become today at 5 PM. */
private val unreadDay = Regex("(?:\\d{1,2}[/.-]\\d{1,2}(?:[/.-]\\d{2,4})?|\\b\\d{1,2}$nth|\\b(?:next|this|coming)\\s+(?:week|weekend|month|year))\\s*,?$", RegexOption.IGNORE_CASE)
private val partOfDay = Regex("(?:morning|afternoon|evening|night)\\b.*", RegexOption.IGNORE_CASE)
private val dailyWord = Regex("^(.*\\S)\\s+(?:everyday|daily)((?:\\s+(?:at\\s+)?$timePart)?(?:\\s+for\\s+\\d+\\s*(?:min|m|h|hour|hours))?)$", RegexOption.IGNORE_CASE)
private val nthOfMonth = Regex("\\s+(?:on\\s+)?(?:the\\s+)?(\\d{1,2}$nth)\\s+of\\s+every\\s+month\\b", RegexOption.IGNORE_CASE)
private val timeAfterEvery = Regex("^(.*\\S)(\\s+every\\s+\\S.*?),?\\s+(?:at\\s+)?($timePart(?:\\s+for\\s+\\d+\\s*(?:min|m|h|hour|hours))?)$", RegexOption.IGNORE_CASE)
private val timeRange = Regex("(?<![\\w/.:–—-])(?:(from|at)\\s+)?($timePart|(?:1[0-2]|0?[1-9])(?::[0-5]\\d)?)\\s*(?:-|–|—|\\bto\\b|\\btill\\b|\\buntil\\b)\\s*($timePart)(?![\\w:])", RegexOption.IGNORE_CASE)
private val rangeEnd = Regex("\\d\\s*[-–—]\\s*$timePart(?![\\w:])", RegexOption.IGNORE_CASE)
private val repeatWords = Regex("\\s+(?:every\\s+\\S.*|everyday|daily)$", RegexOption.IGNORE_CASE)
/** “Move standup from 9am to 10am” names an old and a new time, not when to work on it. */
private val changesTime = Regex("^(?:move|shift|change|reschedule|push|postpone|delay)\\b", RegexOption.IGNORE_CASE)

/** With [ranges], “9am to 10am” is read as “9am for 60 min”. The assistant reads requests without it. */
class DateParser(private val env: Environment, private val ranges: Boolean = false) {
    fun parse(input: String): ParsedCapture = parseReminder(input, env, ::parseRange) ?: parseRange(input)

    private fun parseRange(input: String): ParsedCapture {
        if (!ranges) return parseBase(input)
        val typed = input.trim()
        val keep = ParsedCapture(typed)
        val range = timeRange.find(typed) ?: return if (rangeEnd.containsMatchIn(typed)) keep else parseBase(typed)
        if (changesTime.containsMatchIn(typed)) return keep
        val (connector, from, to) = range.destructured
        val (start, minutes) = span(from.lowercase(), to.lowercase()) ?: return keep
        val rest = typed.substring(range.range.last + 1)
        val repeat = repeatWords.find(rest)?.value.orEmpty()
        val time = LocalTime.fromSecondOfDay(start * 60).toString().take(5)
        val at = if (connector.isEmpty()) "" else "at "
        val read = parseBase(typed.take(range.range.first).trim() + " $at$time" + rest.removeSuffix(repeat).trimEnd() + " for $minutes min" + repeat)
        return if (read.block == null) keep else read
    }

    /** Start of day in minutes, and length. “11-1pm” leaves am or pm open, so the shorter reading wins: 11 AM. */
    private fun span(from: String, to: String): Pair<Int, Int>? {
        val end = minuteOfDay(to)
        val open = !from.endsWith("m") && from != "noon" && to.endsWith("m")
        if (!open && from != "noon" && !from.endsWith("m") && ':' !in from) return null
        return (if (open) listOf(from + "am", from + "pm") else listOf(from)).map(::minuteOfDay)
            .map { it to (end - it).mod(1440) }.filter { (start, length) -> length > 0 && (start < end || length <= 720) }
            .minByOrNull { it.second }
    }

    private fun minuteOfDay(text: String): Int {
        if (text == "noon") return 720
        val (hour, minute) = text.trimEnd('a', 'p', 'm', ' ').split(':').map { it.toInt() } + 0
        return if (text.endsWith("m")) hour % 12 * 60 + minute + (if ('p' in text) 720 else 0) else hour * 60 + minute
    }

    /** “every Tue 7:30am” is read as “7:30am every Tue”, “daily” as “every day”, “1st of every month” as “every month on
     *  the 1st”. If that does not give a repeat with everything in it, the title stays as it was typed. */
    private fun parseBase(input: String): ParsedCapture {
        val typed = input.trim()
        var text = nthOfMonth.replace(typed) { " every month on the " + it.groupValues[1] }
        dailyWord.find(text)?.let {
            if (it.groupValues[1].substringAfterLast(' ').lowercase() !in listOf("the", "a", "my", "our", "your")) text = it.groupValues[1] + " every day" + it.groupValues[2]
        }
        val moved = timeAfterEvery.find(text)
        if (moved != null) {
            val day = Regex("\\s+every\\s+(?:morning|afternoon|evening|night)$", RegexOption.IGNORE_CASE).replace(moved.groupValues[2], " every day")
            text = moved.groupValues[1] + " " + moved.groupValues[3] + day
        }
        if (text == typed) return parsePhrases(typed)
        val read = parsePhrases(text)
        val rule = read.repeatRule
        return if (rule == null || moved != null && rule.times.isEmpty() && read.block == null) ParsedCapture(typed) else read
    }

    private fun parsePhrases(input: String): ParsedCapture {
        val text = input.trim()
        val keep = ParsedCapture(text)
        if (Regex("\\bremind me\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) return keep
        val repeat = Regex("\\s+every\\s+(.+)$", RegexOption.IGNORE_CASE).find(text)
        val prefix = repeat?.let { text.take(it.range.first) } ?: text
        val duration = Regex("\\s+for\\s+(\\d+)\\s*(min|m|h|hour|hours)$", RegexOption.IGNORE_CASE).find(prefix)
        val base = parseDeadline(duration?.let { prefix.take(it.range.first) } ?: prefix)
        if (base.title.isBlank()) return keep
        val block = if (duration == null) null else {
            val start = base.deadline?.takeIf { it.time != null } ?: return keep
            val count = duration.groupValues[1].toIntOrNull()?.takeIf { it in 1..8736 } ?: return keep
            val minutes = count * if (duration.groupValues[2].lowercase().startsWith("h")) 60 else 1
            WorkBlock(date = start.date, time = start.time, durationMin = minutes).resolved(env.zone())
        }
        val rule = repeat?.let {
            val day = base.deadline?.date ?: env.today().toString()
            val phrase = it.groupValues[1].lowercase()
            val names = phrase.split(Regex("\\s*,\\s*(?:and\\s+)?|\\s+and\\s+|\\s*&\\s*"))
            val weekdays = names.mapNotNull { name ->
                DayOfWeek.entries.find { it.name.lowercase() == name || it.name.take(3).lowercase() == name }?.let { (it.ordinal + 1) % 7 + 1 }
            }
            val everyDays = Regex("(\\d+) days").matchEntire(phrase)
            val monthly = Regex("month on (?:the )?(\\d{1,2})$nth").matchEntire(phrase)
            when {
                phrase == "day" -> RepeatRule("daily", day)
                phrase == "other day" -> RepeatRule("daily", day, interval = 2)
                phrase == "other week" -> RepeatRule("weekly", day, interval = 2)
                phrase == "weekend" -> RepeatRule("weekly", day, weekdays = listOf(1, 7))
                phrase == "weekday" -> RepeatRule("weekly", day, weekdays = (2..6).toList())
                phrase == "week" -> RepeatRule("weekly", day)
                phrase == "month" -> RepeatRule("monthly", day)
                phrase == "year" -> RepeatRule("yearly", day)
                everyDays != null -> RepeatRule("daily", day, interval = everyDays.groupValues[1].toIntOrNull() ?: return keep)
                monthly != null -> RepeatRule("monthly", day, monthDay = monthly.groupValues[1].toInt())
                weekdays.isNotEmpty() && weekdays.size == names.size -> RepeatRule("weekly", day, weekdays = weekdays)
                else -> return keep
            }.also { r -> if (runCatching { r.validate() }.isFailure) return keep }
        }
        if (block == null && rule == null) return base
        val phrase = listOfNotNull(base.phrase, duration?.value?.trim(), repeat?.value?.trim()).joinToString(" ")
        var deadline = if (block == null) base.deadline else null
        var finalRule = rule
        val clock = base.deadline?.time
        if (rule != null && block == null && clock != null) {
            // With every…, a parsed time sets the rule's time of day and no deadline (01 Parser rules).
            val explicitDay = base.phrase?.let { Regex("\\b$dayPart\\b", RegexOption.IGNORE_CASE).containsMatchIn(it) } == true
            finalRule = rule.copy(times = listOf(clock), startDate = if (explicitDay) base.deadline.date else env.today().toString())
            deadline = null
        }
        return base.copy(deadline = deadline, phrase = phrase, block = block, repeatRule = finalRule)
    }

    private fun parseDeadline(input: String): ParsedCapture {
        val text = input.trim()
        val keep = ParsedCapture(text)
        if (Regex("\\b(every|remind me)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) return keep
        val hits = grammar.findAll(text).toList()
        if (hits.size != 1) return keep
        val match = hits.single()
        val (connector, offset, d1, t1, t2, d2) = match.destructured
        val rest = text.substring(match.range.last + 1).trim()
        if (rest.isNotEmpty() && connector.isEmpty()) return keep
        if (rest.startsWith("for ", ignoreCase = true) || rest.startsWith(":", ignoreCase = true)) return keep
        val day = d1.ifEmpty { d2 }
        val time = t1.ifEmpty { t2 }
        // Half a date is worse than none: the words left behind would say one day and the deadline another.
        if (partOfDay.matches(rest) || day.isEmpty() && offset.isEmpty() && unreadDay.containsMatchIn(text.take(match.range.first).trim())) return keep
        if (weekday.matches(day) && time.isEmpty() && rest.firstOrNull()?.isUpperCase() == true) return keep
        val title = listOf(text.take(match.range.first).trim(), rest).filter(String::isNotBlank).joinToString(" ")
        if (title.isBlank()) return keep
        val deadline = runCatching { resolve(day.lowercase(), time.lowercase(), offset.lowercase()) }.getOrNull() ?: return keep
        return ParsedCapture(title, deadline, match.value)
    }

    private fun resolve(day: String, time: String, offset: String): Deadline {
        val zone = env.zone()
        val now = env.now()
        val today = env.dateAt(now, zone)
        if (offset.isNotEmpty()) {
            val (_, n, unit) = offset.split(Regex("\\s+"))
            val count = n.toInt()
            require(count in 1..999999)
            if (unit.startsWith("d") || unit.startsWith("w")) {
                return Deadline(today.plus(if (unit.startsWith("w")) count * 7 else count, DateTimeUnit.DAY).toString())
            }
            val instant = now + (if (unit.startsWith("h")) count * 60 else count).minutes
            val local = instant.toLocalDateTime(zone)
            return Deadline(local.date.toString(), local.time.toString().take(5), zone.id, instant.toEpochMilliseconds())
        }
        var date = when {
            day in listOf("tomorrow", "tmrw", "tmr") -> today.plus(1, DateTimeUnit.DAY)
            day.endsWith("tomorrow") -> today.plus(2, DateTimeUnit.DAY)
            day in listOf("", "today", "tonight") -> today
            weekday.matches(day) -> {
                val index = DayOfWeek.entries.first { it.name.startsWith(day.substringAfterLast(' ').uppercase()) }.ordinal
                today.plus((index - today.dayOfWeek.ordinal + 6) % 7 + 1, DateTimeUnit.DAY)
            }
            else -> {
                val parts = day.split(Regex("\\s+"))
                val month = Month.entries.first { it.name.startsWith(parts.first { word -> word.first().isLetter() && word != "of" }.uppercase()) }
                val number = parts.first { it.first().isDigit() }.takeWhile { it.isDigit() }.toInt()
                (today.year..today.year + 8).mapNotNull { runCatching { LocalDate(it, month, number) }.getOrNull() }.first { it >= today }
            }
        }
        val clock = when {
            time == "noon" -> LocalTime(12, 0)
            time.isEmpty() && day == "tonight" -> LocalTime(20, 0)
            time.isEmpty() -> return Deadline(date.toString())
            else -> {
                val digits = time.takeWhile { it.isDigit() || it == ':' }.split(':')
                val h = digits.first().toInt()
                val hour = if (time.endsWith("m")) h % 12 + (if (time.endsWith("pm")) 12 else 0) else h
                LocalTime(hour, digits.getOrNull(1)?.toInt() ?: 0)
            }
        }
        if (day.isEmpty() && date.atTime(clock).toInstant(zone) < now) date = date.plus(1, DateTimeUnit.DAY)
        return Deadline(date.toString(), clock.toString()).resolved(zone)
    }
}
