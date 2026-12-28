package daylight.core

import kotlinx.datetime.*

/** One shared local-calendar expansion for tasks and tracker schedules. */
object Recurrence {
    fun expand(id: String, rule: RepeatRule, start: LocalDate, end: LocalDate, zone: TimeZone): List<Occurrence> {
        rule.validate()
        val first = LocalDate.parse(rule.startDate)
        val last = minOf(end, rule.until?.let { LocalDate.parse(it) } ?: end)
        val location = rule.zone?.let { TimeZone.of(it) } ?: zone
        val result = mutableListOf<Occurrence>()
        var current = if (rule.count == null) maxOf(start, first) else first
        val times = rule.times.sorted().ifEmpty { listOf(null) }
        var emitted = 0
        while (current <= last) {
            val day = current.toString()
            val paused = rule.pauses.firstOrNull { day >= it.start && (it.end == null || day <= it.end) }
            if (paused != null) {
                val resumeAfter = paused.end ?: break
                current = LocalDate.parse(resumeAfter).shift(1)
                continue
            }
            if ((!rule.skipWeekends || current.weekday() in 2..6) && matches(rule, first, current)) {
                for (time in times) {
                    if (rule.count != null && emitted >= rule.count) return result
                    emitted++
                    if (current < start) continue
                    val original = Deadline(day, time, if (time == null) null else location.id)
                    val effective = original.validStart(location)
                    val key = id + "@" + day + (time?.let { "T" + it } ?: "")
                    result.add(Occurrence(key, id, original, effective))
                }
            }
            // Jump sparse rules over inactive months and years.
            current = when (rule.frequency) {
                "yearly" -> {
                    val year = current.year + if (current.monthNumber * 100 + current.dayOfMonth <
                        first.monthNumber * 100 + first.dayOfMonth) 0 else 1
                    val distance = (rule.interval - (year - first.year) % rule.interval) % rule.interval
                    val target = year + distance
                    if (target > last.year) break
                    runCatching { LocalDate(target, first.month, first.dayOfMonth) }.getOrNull()
                        ?: LocalDate(target, 3, 1)
                }
                "monthly" -> {
                    val months = (current.year - first.year) * 12 + current.monthNumber - first.monthNumber
                    val distance = (rule.interval - months % rule.interval) % rule.interval
                    if (distance > 0) LocalDate(current.year, current.month, 1).plus(distance, DateTimeUnit.MONTH)
                    else current.shift(1)
                }
                "daily" -> current.shift(rule.interval - first.daysUntil(current) % rule.interval)
                "weekly" -> {
                    val weeks = (first.daysUntil(current) + first.dayOfWeek.ordinal) / 7
                    val distance = (rule.interval - weeks % rule.interval) % rule.interval
                    current.shift(if (distance > 0) distance * 7 - current.dayOfWeek.ordinal else 1)
                }
                else -> current.shift(1)
            }
        }
        return result
    }

    private fun matches(rule: RepeatRule, first: LocalDate, day: LocalDate): Boolean = when (rule.frequency) {
        "daily" -> first.daysUntil(day) % rule.interval == 0
        "weekly" -> {
            val week = (first.daysUntil(day) + first.dayOfWeek.ordinal) / 7
            week % rule.interval == 0 && day.weekday() in rule.weekdays.ifEmpty { listOf(first.weekday()) }
        }
        "monthly" -> {
            val months = (day.year - first.year) * 12 + day.monthNumber - first.monthNumber
            months % rule.interval == 0 && when (rule.nth) {
                null -> day.dayOfMonth == (rule.monthDay ?: first.dayOfMonth)
                -1 -> day.weekday() == rule.weekdays.first() && day.shift(7).month != day.month
                else -> day.weekday() == rule.weekdays.first() && (day.dayOfMonth - 1) / 7 + 1 == rule.nth
            }
        }
        else -> (day.year - first.year) % rule.interval == 0 && first.month == day.month && first.dayOfMonth == day.dayOfMonth
    }
}

// A nonexistent wall time advances to the first real minute of the day.
// kotlinx-datetime chooses the first instant for a repeated local time.
fun Deadline.validStart(zone: TimeZone): Deadline {
    if (time == null) return resolved(zone)
    val target = LocalDate.parse(date).atTime(LocalTime.parse(time))
    var actual = target.toInstant(zone)
    if (actual.toLocalDateTime(zone) != target) {
        while (Instant.fromEpochMilliseconds(actual.toEpochMilliseconds() - 60000).toLocalDateTime(zone) > target) {
            actual = Instant.fromEpochMilliseconds(actual.toEpochMilliseconds() - 60000)
        }
    }
    val local = actual.toLocalDateTime(zone)
    return Deadline(local.date.toString(), local.time.toString().take(5), zone.id, actual.toEpochMilliseconds())
}

fun WorkBlock.shifted(days: Int, zone: TimeZone): WorkBlock {
    val target = start().copy(date = LocalDate.parse(date).shift(days).toString()).validStart(zone)
    return copy(date = target.date, time = target.time, zone = target.zone, epochMillis = target.epochMillis)
}

class SeriesEngine(val env: Environment, val exceptions: Map<String, Occurrence>) {
    private val byTask = exceptions.values.groupBy { it.taskId }
    private fun base(task: Task, start: LocalDate, end: LocalDate): List<Occurrence> {
        val values = mutableListOf<Occurrence>()
        fun append(rule: RepeatRule, blocks: List<WorkBlock>, due: Deadline?, through: LocalDate) {
            val location = rule.zone?.let { TimeZone.of(it) } ?: env.zone()
            val origin = LocalDate.parse(rule.startDate)
            for (occ in Recurrence.expand(task.id, rule, start, minOf(end, through), location)) {
                val offset = origin.daysUntil(LocalDate.parse(occ.original.date))
                val deadline = due?.let { it.copy(date = LocalDate.parse(it.date).shift(offset).toString()).validStart(location) }
                values.add(occ.copy(deadline = deadline, blocks = blocks.map { it.shifted(offset, location) }))
            }
        }
        for (version in task.versions) append(version.rule, version.blocks, version.deadline, LocalDate.parse(version.through))
        task.repeatRule?.let { append(it, task.blocks, task.deadline, end) }
        return values
    }

    fun between(task: Task, start: LocalDate, end: LocalDate): List<Occurrence> {
        val zone = env.zone()
        val generated = base(task, start.shift(-2), end.shift(2)).filterNot { it.id in exceptions }
        return (generated + byTask[task.id].orEmpty()).filter { it.start.localDate(zone) in start..end }
            .distinctBy { it.id }.sortedBy { it.start.moment(zone) }
    }

    fun find(task: Task, id: String): Occurrence {
        require(id.startsWith(task.id + "@")) { "Occurrence belongs to a different task" }
        exceptions[id]?.let { return it }
        return requireNotNull(planned(task, id)) { "Unknown occurrence" }
    }

    /** That date as the series alone gives it, before any change to it; null once the rule no longer has it. */
    fun planned(task: Task, id: String): Occurrence? {
        val date = LocalDate.parse(id.substringAfter('@').take(10))
        return base(task, date, date).firstOrNull { it.id == id }
    }

    fun firstDay(task: Task): LocalDate {
        val ruleStart = task.versions.firstOrNull()?.rule?.startDate ?: task.repeatRule?.startDate
        return minOf(ruleStart?.let { LocalDate.parse(it) } ?: env.today(),
            byTask[task.id]?.minOfOrNull { it.start.localDate(env.zone()) } ?: LocalDate(9999, 12, 31))
    }

    private fun open(task: Task): List<Occurrence> {
        val first = firstDay(task)
        val lead = task.deadline?.let { d -> task.repeatRule?.let { LocalDate.parse(d.date).daysUntil(LocalDate.parse(it.startDate)) } } ?: 0
        return between(task, first.shift(-1), env.today().shift(maxOf(0, lead))).filter { it.active }
    }

    private fun missed(past: List<Occurrence>): List<Occurrence> {
        val zone = env.zone()
        return past.filter { it.deadline?.isOverdue(env.now(), zone) == true }.sortedBy { it.deadline!!.moment(zone) }
    }

    /** Every open occurrence whose deadline has passed, oldest deadline first. */
    fun missed(task: Task): List<Occurrence> = missed(open(task))

    fun due(task: Task): Pair<Occurrence?, Int> {
        val today = env.today()
        val zone = env.zone()
        val past = open(task)
        val missed = missed(past)
        if (missed.isNotEmpty()) return missed.first() to missed.size
        past.firstOrNull { it.start.localDate(zone) == today || it.deadline?.localDate(zone) == today }?.let { return it to 0 }
        val rule = task.repeatRule ?: return null to 0
        val next = maxOf(today.shift(1), LocalDate.parse(rule.startDate))
        val span = when (rule.frequency) {
            "daily" -> 1
            "weekly" -> 7
            // A fifth weekday or a 31st can be several months away.
            "monthly" -> if (rule.nth == 5 || (rule.monthDay ?: LocalDate.parse(rule.startDate).dayOfMonth) > 28) 400 else 62
            else -> 1461
        }
        val horizon = next.shift(maxOf(32, span * rule.interval + 7))
        val upcoming = between(task, next, horizon).firstOrNull { it.active }
        return upcoming to 0
    }
}

fun Deadline.moment(zone: TimeZone): Long = epochMillis ?: LocalDate.parse(date).atStartOfDayIn(zone).toEpochMilliseconds()
