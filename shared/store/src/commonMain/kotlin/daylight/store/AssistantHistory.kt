package daylight.store

import daylight.core.*
import kotlinx.datetime.*
import kotlinx.serialization.json.*

/** A date range a request names: "last week", "pichle hafte", "earlier this month", "first week of November".
 * [calendar] says whether it follows calendar weeks or months rather than a rolling count of days. */
internal data class Period(val from: LocalDate, val to: LocalDate, val calendar: Boolean) {
    val days get() = from.daysUntil(to) + 1
    fun json() = buildJsonObject { put("from", from.toString()); put("to", to.toString()) }
    /** The period of the same length just before this one, for "was I better than last week". */
    fun previous() = if (calendar && from.dayOfMonth == 1 && to.plus(1, DateTimeUnit.DAY).dayOfMonth == 1) {
        val start = from.minus(1, DateTimeUnit.MONTH)
        Period(start, from.minus(1, DateTimeUnit.DAY), true)
    } else Period(from.minus(days, DateTimeUnit.DAY), from.minus(1, DateTimeUnit.DAY), calendar)
}

private val months = listOf("january", "february", "march", "april", "may", "june", "july", "august", "september",
    "october", "november", "december")
private val shortMonths = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
private val numbers = mapOf("one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
    "ten" to 10, "fourteen" to 14, "thirty" to 30, "ek" to 1, "do" to 2, "teen" to 3, "char" to 4, "paanch" to 5, "saat" to 7)

/** Reads the period a history question names, from [query] as [words], with the user's clock and first weekday.
 * [past] lets "kal" mean yesterday, as it does in a question about what happened. Nothing named gives null. */
internal fun requestedPeriod(query: String, today: LocalDate, firstWeekday: Int, past: Boolean): Period? {
    val q = " $query "
    fun has(vararg phrases: String) = phrases.any { " $it " in q }
    val weekStart = today.minus((today.dayOfWeek.isoDayNumber % 7 + 1 - firstWeekday + 7) % 7, DateTimeUnit.DAY)
    val monthStart = LocalDate(today.year, today.monthNumber, 1)
    fun day(offset: Int) = today.minus(offset, DateTimeUnit.DAY)
    fun monthOf(index: Int): Period {
        var start = LocalDate(today.year, index + 1, 1)
        if (start > today) start = start.minus(1, DateTimeUnit.YEAR)
        return Period(start, minOf(start.plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY), today), true)
    }
    Regex("""\b(\d{4}-\d\d-\d\d)\b""").findAll(query).map { LocalDate.parse(it.value) }.toList().let { dates ->
        if (dates.size >= 2) return Period(dates.min(), minOf(dates.max(), today), false)
    }
    Regex("""\b(?:last|past|previous|pichle|pichhle) (\d{1,2}|\w+) (days?|din|weeks?|hafte|hafton)\b""").find(query)?.let {
        val n = it.groupValues[1].toIntOrNull() ?: numbers[it.groupValues[1]]
        if (n != null && n in 1..92) {
            val span = if (it.groupValues[2].startsWith("w") || it.groupValues[2].startsWith("haft")) n * 7 else n
            if (span <= 92) return Period(day(span), day(1), false)
        }
    }
    Regex("""\bfirst week of (\w+)\b""").find(query)?.let { m ->
        val index = months.indexOf(m.groupValues[1]).takeIf { it >= 0 } ?: shortMonths.indexOf(m.groupValues[1])
        if (index >= 0) monthOf(index).let { return Period(it.from, minOf(it.from.plus(6, DateTimeUnit.DAY), today), true) }
    }
    return when {
        has("day before yesterday", "parso") -> Period(day(2), day(2), true)
        has("yesterday") || past && has("kal") -> Period(day(1), day(1), true)
        has("week before last", "pichle se pichle hafte") -> Period(weekStart.minus(14, DateTimeUnit.DAY), weekStart.minus(8, DateTimeUnit.DAY), true)
        has("last week", "previous week", "pichle hafte", "pichhle hafte", "pichla hafta", "pichle week", "last wk") ->
            Period(weekStart.minus(7, DateTimeUnit.DAY), weekStart.minus(1, DateTimeUnit.DAY), true)
        has("past week") -> Period(day(7), day(1), false)
        has("this week", "is hafte", "iss hafte", "is week", "this wk") -> Period(weekStart, today, true)
        has("earlier this month") -> Period(monthStart, maxOf(monthStart, day(1)), true)
        has("this month", "is mahine", "iss mahine") -> Period(monthStart, today, true)
        has("last month", "previous month", "pichle mahine", "pichhle mahine", "pichla mahina") -> {
            val start = monthStart.minus(1, DateTimeUnit.MONTH)
            Period(start, monthStart.minus(1, DateTimeUnit.DAY), true)
        }
        has("today", "aaj") -> Period(today, today, true)
        else -> {
            // A month by name: "in November", "during june", "october mein". "May" alone is usually a verb.
            val named = months.indexOfFirst { it != "may" && has(it) }.takeIf { it >= 0 }
                ?: if (has("in may", "during may", "may mein", "may me")) 4 else null
            named?.let(::monthOf)
        }
    }
}

private fun Long.local(zone: TimeZone) = Instant.fromEpochMilliseconds(this).toLocalDateTime(zone).toString().take(16)

/** The instant a deadline falls due: its time, or the end of an untimed day. */
internal fun Deadline.dueAt(zone: TimeZone): Long = epochMillis ?: if (time != null) resolved(zone).epochMillis!!
    else LocalDate.parse(date).plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone).toEpochMilliseconds()

/** How a recorded deadline change moved the goal. A first deadline is never recorded, so it is never a slip. */
internal fun DeadlineMove.kind(zone: TimeZone): String {
    val before = from
    val after = to
    return when {
        before == null -> "set"
        after == null -> "cleared"
        isSlip -> "later"
        before.dueAt(zone) == after.dueAt(zone) -> "same" // A time zone change at the same instant.
        else -> "earlier"
    }
}

/** When a one-off task was last finished, if it is done now. */
internal val Task.completedAt: Long? get() = if (!done) null else history.lastOrNull { it.done }?.at

/** A one-off task's history as app facts, for "did I finish it on time" and "how many times did I move it".
 * Counts are explicit, zeros included, so "never moved" differs from "not shown". The app keeps the first
 * move (the original goal) and the latest 19; with 20 kept, earlier moves may be missing from the list. */
internal fun Task.historyFacts(zone: TimeZone, today: LocalDate, withMoves: Boolean): JsonObject = buildJsonObject {
    put("createdAt", createdAt.local(zone))
    completedAt?.let { done ->
        put("completedAt", done.local(zone))
        deadline?.let { put("completedOnTime", done <= it.dueAt(zone)) }
    }
    if (history.zipWithNext().any { (a, b) -> a.done && !b.done }) put("reopened", true)
    val original = deadlineMoves.firstOrNull()?.from ?: deadline
    put("firstDue", original?.publicDate() ?: JsonNull)
    original?.let { it.localDate(zone).daysUntil(today).takeIf { days -> days >= 0 }?.let { days -> put("daysSinceOriginalDue", days) } }
    val kinds = deadlineMoves.map { it.kind(zone) }
    put("moveCount", deadlineMoves.size)
    put("slipped", deadlineMoves.count { it.isSlip })
    put("earlierMoves", kinds.count { it == "earlier" })
    put("deadlineCleared", deadline == null && kinds.lastOrNull() == "cleared")
    if (deadline != null && kinds.lastOrNull() == "cleared") put("restoredAfterClear", true)
    if (deadlineMoves.size >= 20) put("movesMayBeIncomplete", true)
    if (withMoves && deadlineMoves.isNotEmpty()) putJsonArray("deadlineMoves") {
        for ((move, kind) in deadlineMoves.zip(kinds).takeLast(6)) addJsonObject {
            put("at", move.at.local(zone))
            put("from", move.from?.publicDate() ?: JsonNull)
            put("to", move.to?.publicDate() ?: JsonNull)
            put("kind", kind)
        }
    }
}

/** Counts for one period over public one-off tasks. created: made in the period. completed: last finished in the
 * period, split into onTime and late against the deadline they have now (tasks with no deadline are neither).
 * tasksSlipped: tasks with at least one later or cleared move in the period. deadlinesCleared and
 * deadlinesPulledEarlier count moves. stillOpen: due in the period and not done now. */
internal fun periodReview(tasks: List<Task>, period: Period, zone: TimeZone, now: Long, ids: Boolean): JsonObject {
    val start = period.from.atStartOfDayIn(zone).toEpochMilliseconds()
    val end = minOf(now + 1, period.to.plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone).toEpochMilliseconds())
    val range = start until end
    val completed = tasks.filter { t -> t.completedAt?.let { it in range } == true }
    val late = completed.filter { t -> t.deadline?.let { t.completedAt!! > it.dueAt(zone) } == true }
    val onTime = completed.filter { t -> t.deadline?.let { t.completedAt!! <= it.dueAt(zone) } == true }
    val moves = tasks.flatMap { t -> t.deadlineMoves.filter { it.at in range }.map { t to it } }
    val slipped = moves.filter { it.second.isSlip }.map { it.first }.distinctBy { it.id }
    val open = tasks.filter { t -> !t.done && t.deadline?.let { it.localDate(zone) in period.from..period.to } == true }
    return buildJsonObject {
        put("from", period.from.toString()); put("to", period.to.toString())
        put("created", tasks.count { it.createdAt in range })
        put("completed", completed.size); put("completedOnTime", onTime.size); put("completedLate", late.size)
        put("tasksSlipped", slipped.size)
        put("deadlinesCleared", moves.count { it.second.kind(zone) == "cleared" })
        put("deadlinesPulledEarlier", moves.count { it.second.kind(zone) == "earlier" })
        put("stillOpen", open.size)
        // Which tasks make up a count, when asked; only tasks the prompt also shows are listed.
        if (ids) {
            fun list(key: String, items: List<Task>) {
                if (items.isNotEmpty()) putJsonArray(key) { items.take(8).forEach { add(it.id) } }
            }
            list("completedIds", completed); list("lateIds", late); list("slippedIds", slipped); list("stillOpenIds", open)
        }
    }
}

/** What happened to a repeating task's occurrences in a period. missed: still open after its deadline or, with no
 * deadline, after its day ended; today's and future open occurrences are never missed. postponed: moved off
 * their original start. */
internal fun occurrenceHistory(task: Task, occurrences: List<Occurrence>, zone: TimeZone, now: Instant, today: LocalDate,
                               items: Boolean): JsonObject = buildJsonObject {
    fun missed(o: Occurrence) = o.status == "open" && (o.deadline?.isOverdue(now, zone) ?: (o.start.localDate(zone) < today))
    fun postponed(o: Occurrence) = o.start.dueAt(zone) != o.original.dueAt(zone)
    put("taskId", task.id)
    put("done", occurrences.count { it.status == "done" })
    put("skipped", occurrences.count { it.status == "skipped" })
    put("canceled", occurrences.count { it.status == "canceled" })
    put("missed", occurrences.count(::missed))
    put("postponed", occurrences.count(::postponed))
    put("upcoming", occurrences.count { it.status == "open" && !missed(it) })
    if (items) putJsonArray("occurrences") {
        for (o in occurrences.takeLast(14)) addJsonObject {
            put("id", o.id); put("start", o.start.publicDate())
            if (postponed(o)) put("originalStart", o.original.publicDate())
            put("status", if (missed(o)) "missed" else o.status)
            o.completedAt?.let { put("completedAt", it.local(zone)) }
        }
    }
}
