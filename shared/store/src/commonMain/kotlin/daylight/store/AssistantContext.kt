package daylight.store

import daylight.core.*
import kotlinx.datetime.*
import kotlinx.serialization.json.*

private const val MAX_MATCHES = 12
internal const val DUE_SHOWN = 10
/** Field types whose values add up. */
private val summed = setOf("number", "count", "duration", "derived")
private val word = Regex("[\\p{L}\\p{N}]+")
/** Informal and Hinglish ways of saying a task is finished; matched on [words] output, so on whole lowercase words. */
internal val completionPhrase = Regex(
    "\\b(completed|finished|finish|ticked|tick|checked off|check it off|hogaya|hogya|ho (gaya|gya|gayi|gyi)|" +
        "(kar|kr) (liya|li|diya|di)|nipat (gaya|gya|gayi|diya)|nipta (diya|liya)|khatam)\\b"
)
private const val ACCENTED = "àáâãäåçèéêëìíîïñòóôõöùúûüýÿ"
private const val PLAIN = "aaaaaaceeeeiiiinooooouuuuyy"
/** Lowercase without accents: people type "cafe" for a tracker called "Café hours". */
internal fun plain(text: String) = text.lowercase()
    .map { c -> ACCENTED.indexOf(c).let { if (it < 0) c else PLAIN[it] } }.joinToString("")
internal fun words(text: String) = word.findAll(plain(text)).map { it.value }.joinToString(" ")
internal fun named(request: String, name: String): Boolean {
    val key = words(name)
    return key.isNotBlank() && " ${words(request)} ".contains(" $key ")
}

// Weekday names, English and Hinglish, for picking the occurrence a request names. "sun" and "sat" are left out:
// "sun na" means "listen" and SAT is an exam.
private val weekdayNames = mapOf(
    DayOfWeek.MONDAY to listOf("monday", "mon", "somvar", "somvaar"),
    DayOfWeek.TUESDAY to listOf("tuesday", "tue", "tues", "mangalvar", "mangalvaar"),
    DayOfWeek.WEDNESDAY to listOf("wednesday", "wed", "budhvar", "budhvaar"),
    DayOfWeek.THURSDAY to listOf("thursday", "thu", "thurs", "guruvar", "guruvaar", "veervar"),
    DayOfWeek.FRIDAY to listOf("friday", "fri", "shukravar", "shukravaar"),
    DayOfWeek.SATURDAY to listOf("saturday", "shanivar", "shanivaar"),
    DayOfWeek.SUNDAY to listOf("sunday", "ravivar", "ravivaar", "itvaar"),
)

internal fun Deadline.publicDate() = buildJsonObject {
    put("date", date)
    time?.let { put("time", it) }
    zone?.let { put("zone", it) }
}

/** A bounded retrieval projection. It never uses the UI's unlock status or a redacted snapshot. */
internal class AssistantContext(
    val state: State, val env: Environment, val request: String, val turns: List<AssistantTurn> = emptyList()
) {
    private val query = words(request)
    private val queryWords = normalizedWords(plain(request)).toSet()
    private val restoring = Regex("\\b(restore|recover|undelete|bring .{1,100} back)\\b").containsMatchIn(query)
    private val ordering = Regex("\\b(first|last|front|back|end|start|top|bottom|reorder|position|rank|ahead|above|below|before|after|earlier|later|second|third|fourth|fifth|move up|move down)\\b").containsMatchIn(query)
    // "Move", "push" and "shift" are how most people say postpone ("move gym on Saturday to Sunday",
    // "saturday wala aage badha do"), so they bring a repeating task's occurrences in too.
    private val occurrenceRequested by lazy {
        !Regex("\\b(pause|resume|unpause|suspend)\\b").containsMatchIn(saidWords) &&
        (Regex("\\b(skip|skipped|postpone|needs to move|clashes|move the occurrence|occurrences?|instance|next|cancel|this time|reopen|complete|done|check off|tick off|missed|reschedule|mark|move|moved|push|pushed|shift|shifted|delay|delayed|prepone|bump|aage|khisak\\w*)\\b")
            .containsMatchIn(saidWords) || completionPhrase.containsMatchIn(saidWords))
    }
    private val alertDefaultsRelevant by lazy {
        Regex("\\b(due|deadline|remind|alert|alerts|reminder|reminders|notification|notifications|notify|repeat|every|block|schedule|reschedule)\\b")
            .containsMatchIn(saidWords)
    }
    private fun score(name: String, text: String = query, textWords: Set<String> = queryWords): Int {
        val key = words(name)
        if (key.isNotEmpty() && " $text ".contains(" $key ")) return 1000 + key.length
        return normalizedWords(plain(name)).count { it in textWords }
    }
    private fun <T> ranked(source: Collection<T>, text: String = query, textWords: Set<String> = queryWords,
                           name: (T) -> String): List<T> =
        source.map { it to score(name(it), text, textWords) }.filter { it.second > 0 }
            .sortedByDescending { it.second }.take(MAX_MATCHES).map { it.first }

    private fun visible(id: String?) = id == null || state.lists[id]?.isPrivate == false
    private val publicLists = state.lists.values.filterNot { it.isPrivate }.sortedBy { it.order }
    private val listOrder = publicLists.filter { !it.archived && it.deletedAt == null }
    private val namedLists = publicLists.filter { named(request, it.name) && (it.deletedAt == null || restoring) }
    private val pool = state.tasks.values.filter { t ->
        visible(t.listId) && (t.deletedAt == null && state.lists[t.listId]?.archived != true || restoring && t.trashRoot)
    }
    private val groups = pool.filter { it.deletedAt == null }.groupBy { it.listId to it.parentId }
    private val direct = ranked(pool) { it.title }
    private val exact = direct.filter { named(request, it.title) }
    // "The Braid Studio one", "make it 4 instead": a reply names nothing by itself. The questions still open,
    // or else the proposal still on screen, say what it is about, so what they named is shown again.
    private val open = turns.takeLastWhile { it.outcome == "clarify" }
    private val pointing = Regex("\\b(it|that|this|those|them|these|instead|one|ones|same|both|first|second|usko|isko|wahi|wala|wali|wale|dono)\\b")
        .containsMatchIn(query)
    private val fresh = Regex("^(please )?(add|create|new|remind|log|what|whats|which|how|open|show|make an? )\\b(?! (it|that|this|them|those|these)\\b)")
        .containsMatchIn(query)
    private fun namedIn(from: List<AssistantTurn>): List<Task> {
        val text = from.joinToString(" . ") { (listOf(it.request, it.message) + it.changes).joinToString(" . ") }
        return if (from.isEmpty()) emptyList() else pool.filter { it.deletedAt == null && named(text, it.title) }
            .sortedWith(compareBy({ t -> namedLists.none { it.id == t.listId } }, { it.done }))
    }
    private val openTasks = namedIn(open)
    /** The request answers the assistant's last question, rather than starting something new. */
    private val answering = open.isNotEmpty() && !fresh && query.split(" ").size <= 12 &&
        exact.all { t -> openTasks.any { it.id == t.id } }
    // "Actually saturday", "no, 6pm" or just "tomorrow" after a proposal changes it without saying "it". While the
    // proposal is still on screen, any short message that names no task is about it ("wednesday better hai").
    private val amending = query.split(" ").size <= 6 &&
        (turns.lastOrNull()?.status.let { it == "proposed" || it == "notApplied" } ||
            Regex("\\b(i meant|better|reopen|wapas|galti|matlab)\\b").containsMatchIn(query) ||
            Regex("^(no|nope|nah|nahi|actually|sorry|wait|oops|not|rather|hmm|arre)\\b|\\d not \\d|\\b(aur|another|plus) \\d+|\\d+ (more|aur)\\b").containsMatchIn(query) ||
            DateParser(env).parse(AssistantDates.english("Task $request", env.today())).let { it.title == "Task" && it.deadline != null })
    private val correcting = !answering && !fresh && (pointing || amending) && exact.isEmpty() && turns.lastOrNull()?.outcome == "propose"
    private val last = turns.lastOrNull()
    // "And bring passbook too" adds to the proposal on screen, so what that proposal is about has to stay in view.
    private val adding = !answering && last?.outcome == "propose" && last.status != "applied" && query.split(" ").size <= 12 &&
        Regex("^(and|also|aur|plus|oh and)\\b|\\b(too|also|as well|bhi)\\b").containsMatchIn(query)
    // "Tick the first two", "move those to monday" after a list of tasks.
    private val picking = !answering && !fresh && exact.isEmpty() && last?.outcome == "answer" && (pointing ||
        Regex("\\b(third|last|all of|sab|saare|rest|others?|two|three|teeno|pehle|pehla|dusra)\\b").containsMatchIn(query))
    // "What about sunday?", "and last week?" after an answer asks the same question about something else.
    private val carried = last?.takeIf { it.outcome == "answer" && exact.isEmpty() && query.split(" ").size <= 7 &&
        Regex("^(what about|how about|and|aur|or|ok and|same for)\\b").containsMatchIn(query) }?.let { words(it.request) }
    private val followed = when {
        answering -> openTasks
        correcting || adding || picking -> namedIn(turns.takeLast(1))
        else -> emptyList()
    }.take(6)
    /** The user's own words behind this request: a reply carries on from the requests it answers, so "delete
     * captions", "the Braid Studio one" is still a delete, and an "except X" in the first still holds. */
    val said: List<String> = if (answering) open.map { it.request } + request else listOf(request)
    private val saidWords = words(said.joinToString(" . "))
    // "Move everything in Groceries except Milk": every task of the list, however many, so none is left out unseen.
    private val wholeLists = if (!AssistantWholeList.asked(said)) emptyList() else
        publicLists.filter { l -> l.deletedAt == null && said.any { named(it, l.name) } }
    private val whole: List<Task> = if (wholeLists.isEmpty()) emptyList() else {
        val finished = AssistantWholeList.finished(said)
        pool.filter { t -> t.deletedAt == null && t.done == finished && wholeLists.any { it.id == t.listId } }.sortedBy { it.order }
    }
    // A request can identify one side of a dependency, or a series by
    // frequency alone. Include public alternatives so the model can ask which.
    private val alternatives = when {
        Regex("""\b(blockers?|prerequisites?|dependenc(?:y|ies)|depends on)\b""").containsMatchIn(query) -> {
            val ids = exact.ifEmpty { direct }.map { it.id }.toSet()
            val adjacent = state.edges.values.filter { it.from in ids || it.to in ids }
                .flatMap { listOf(it.from, it.to) }.toSet()
            pool.filter { it.id in adjacent }
        }
        Regex("""\b(pause|resume|hold|unpause|suspend|repeat|repeats|series)\b""").containsMatchIn(query) &&
            direct.none { it.repeatRule != null } -> {
            val frequency = Regex("""\b(daily|weekly|monthly|yearly)\b""").find(query)?.value
            pool.filter { it.repeatRule != null && (frequency == null || it.repeatRule?.frequency == frequency) }
                .take(4)
        }
        else -> emptyList()
    }
    // "Rent claim's stuck, what can I do" names the blocked task, not what blocks it. Bring in its
    // prerequisites (two levels up) and what it holds up, so the model can see the actual blocker.
    private val stuckAsked = Regex("""\b(stuck|blocked|blocking|blockers?|waiting|wait on|waiting (for|on)|held up|holding( up)?|hold up|prerequisites?|depends?( on)?|dependenc(y|ies)|why can t|why cant|what can i|can i (do|start) (this|it|that)( yet)?|yet|hasn t moved|hasnt moved|not moving|kya scene|scene kya|kiske wajah|kis wajah|kiski wajah|pending kyu\w*|kab hoga|atk\w*|ruk\w*|on me)\b""")
        .containsMatchIn(query)
    private val questionWords = Regex("""^(what|why|how|which|when|where|who|is|are|can|could|should|do|does|did|was|were|have|has|kya|kyu|kyun|kaise|kab|kitna|kitne|kitni|maine)\b""")
    // Any question about a named open task brings its open prerequisites, without "blocker" being said.
    private val chain: List<Task> = if (!stuckAsked && !('?' in request || questionWords.containsMatchIn(query)) ||
        !stuckAsked && exact.none { !it.done }) emptyList() else {
        val seeds = exact.ifEmpty { direct.take(3) }.mapTo(hashSetOf()) { it.id }
        val ids = linkedSetOf<String>()
        var frontier: Set<String> = seeds
        repeat(2) {
            frontier = state.edges.values.filter { it.to in frontier }.map { it.from }.filterTo(linkedSetOf()) { it !in seeds && it !in ids }
            ids += frontier
        }
        state.edges.values.filter { it.from in seeds }.mapTo(ids) { it.to }
        ids.mapNotNull { id -> pool.firstOrNull { it.id == id && it.deletedAt == null } }
    }
    private val chainIds = chain.mapTo(hashSetOf()) { it.id }
    private val exactIds = exact.mapTo(hashSetOf()) { it.id }
    // A question about a named task ("why is X stuck", "kya hua X ka") can turn on its note.
    private val asking = stuckAsked || '?' in request || questionWords.containsMatchIn(query) ||
        Regex("""\b(kya|kyu|kyun|kaise|kitni baar|hua tha|ho gaya tha|tell me|show me)\b""").containsMatchIn(query)
    private val related = pool.filter { t ->
        namedLists.any { it.id == t.listId } || t.parentId != null && direct.any { it.id == t.parentId } ||
            direct.any { it.parentId == t.id }
    }
    // "Check off everything left on X except Y" needs X's other items, which share no words with the
    // request. Loose word matches would otherwise fill the cap first, so an exactly named task's open
    // items rank right after the exact matches. They decide what fits, not the order tasks are shown in.
    private val exactItems = pool.filter { t -> t.deletedAt == null && exact.any { it.id == t.parentId } }
        .sortedWith(compareBy({ it.done }, { it.order }))
    // "What's left today", "kya overdue hai", "what's due this week": a lookup names a time, not a title,
    // so word matching finds nothing. Bring in the open tasks due then (and the overdue ones when asked
    // what's left or pending), soonest first. Recurring tasks are found through their occurrences instead.
    private class Due(val days: List<Pair<LocalDate, LocalDate>>, val overdue: Boolean, val asked: Boolean)
    private val dueAsked: Due? = run {
        val today = env.today()
        // A question about state, not an edit: "add X due Friday" must not pull in everything due Friday.
        val question = Regex("""\b(what|whats|which|show|list|any|anything|how many|kya|kaun|kitne|kitna|tell me)\b""")
        val status = Regex("""\b(left|pending|remaining|due|overdue|agenda|on|todo|to do|planned|scheduled|upcoming|baaki|baki|bacha|bachi|bache|karna|karne|kya kya|do i have|have i got)\b""")
        // "Move all my overdue errands to Monday" names its tasks by state, whether or not it is a question.
        // "Add pay the overdue bill" does not: it starts something new.
        fun asks(text: String) = question.containsMatchIn(text) && status.containsMatchIn(text)
        val again = carried?.takeIf(::asks)
        val asked = asks(query) || again != null
        if ((fresh || !named(query, "overdue")) && !asked) return@run null
        fun daysIn(query: String, said: List<String>) = buildList {
            if (Regex("""\b(today|tonight|aaj)\b""").containsMatchIn(query)) add(today to today)
            if (named(query, "tomorrow")) add(today.shift(1) to today.shift(1))
            // "Kal" and "parso" run both ways in Hindi. What is due looks ahead unless the verb is past.
            if (!Regex("""\b(tha|thi|kiya|kiye|hua|hui|gaya|gayi)\b""").containsMatchIn(query)) {
                if (named(query, "kal")) add(today.shift(1) to today.shift(1))
                if (Regex("""\b(parso|parson)\b""").containsMatchIn(query)) add(today.shift(2) to today.shift(2))
            }
            if (named(query, "weekend")) {
                val sunday = today.shift((7 - today.dayOfWeek.isoDayNumber) + if (named(query, "next weekend")) 7 else 0)
                add(sunday.shift(-1) to sunday)
            }
            if (Regex("""\b(next week|agle hafte|agle week)\b""").containsMatchIn(query)) {
                val first = state.preferences.firstWeekday.takeIf { it > 0 } ?: env.systemFirstWeekday()
                val start = today.shift(7 - (today.dayOfWeek.isoDayNumber % 7 - (first - 1) + 7) % 7)
                add(start to start.shift(6))
            } else if (Regex("""\b(this|next 7|coming) (week|days)\b|\b(week|hafte|hafta)\b""").containsMatchIn(query)) add(today to today.shift(6))
            requestedDates(today, said).forEach { add(it to it) }
        }
        // "And in paperwork?" keeps the time that was asked about.
        val own = daysIn(query, said)
        val time = if (again != null && own.isEmpty()) again else query
        val days = if (time == query) own else daysIn(again!!, listOf(last!!.request))
        val overdue = Regex("""\b(overdue|late|missed|left|pending|remaining|baaki|baki|bacha|bachi|bache)\b""").containsMatchIn(time)
        if (days.isEmpty() && !overdue) null else Due(days, overdue, asked)
    }
    private val datedPool = if (dueAsked == null) emptyList() else
        pool.filter { t -> t.deletedAt == null && !t.done && t.repeatRule == null && t.deadline != null }
            .map { it to it.deadline!!.localDate(env.zone()) }
    private val dated: List<Task> = dueAsked?.let { due ->
        datedPool.filter { (_, day) -> due.days.any { (from, to) -> day in from..to } || due.overdue && day < env.today() }
            .sortedWith(compareBy({ (t, _) -> namedLists.none { it.id == t.listId } }, { it.second })).map { it.first }
    }.orEmpty()

    /** "What's due this weekend", "kya overdue hai": the app finds and counts what is due, repeating tasks included,
     * so the answer is complete even when only a few of those tasks fit in the prompt. */
    fun due(): JsonObject? {
        val due = dueAsked?.takeIf { it.asked && exact.isEmpty() && !historyIntent } ?: return null
        val zone = env.zone()
        fun inLists(t: Task) = namedLists.isEmpty() || namedLists.any { it.id == t.listId }
        fun line(title: String, day: LocalDate, time: String?) =
            Triple(day, time ?: "24:00", "$title · $day" + (time?.let { " $it" } ?: ""))
        fun time(d: Deadline) = d.epochMillis?.let {
            Instant.fromEpochMilliseconds(it).toLocalDateTime(zone).time.toString().take(5)
        } ?: d.time
        val oneOff = datedPool.filter { inLists(it.first) }
        val then = oneOff.filter { (_, day) -> due.days.any { (from, to) -> day in from..to } }
            .map { (t, day) -> line(t.title, day, time(t.deadline!!)) } +
            pool.filter { it.deletedAt == null && !it.done && it.repeatRule != null && inLists(it) }.flatMap { t ->
                due.days.flatMap { (from, to) -> recurring.between(t, from, to) }.distinctBy { it.id }
                    .filter { it.status == "open" || it.status == "postponed" }
                    .map { o -> (o.deadline ?: o.start).let { line(t.title, it.localDate(zone), time(it)) } }
                    .filter { (day, _, _) -> due.days.any { (from, to) -> day in from..to } }
            }
        val late = if (!due.overdue) emptyList() else
            oneOff.filter { (t, day) -> t.deadline!!.isOverdue(env.now(), zone) && due.days.none { (from, to) -> day in from..to } }
                .map { (t, day) -> line(t.title, day, time(t.deadline!!)) }
        fun JsonObjectBuilder.group(key: String, lines: List<Triple<LocalDate, String, String>>) = putJsonObject(key) {
            put("count", lines.size)
            if (lines.isNotEmpty()) putJsonArray("tasks") {
                lines.sortedWith(compareBy({ it.first }, { it.second })).take(DUE_SHOWN).forEach { add(it.third) }
            }
        }
        return buildJsonObject {
            if (due.days.isNotEmpty()) {
                put("from", due.days.minOf { it.first }.toString()); put("to", due.days.maxOf { it.second }.toString())
                group("open", then)
            }
            if (due.overdue) group("overdue", late)
        }
    }
    // "What should I do first", "kya priority hai aaj", "what have I been avoiding": a priority question names
    // no task either. Bring in, in order: anything timed in the next 3 hours, soonest first (an interview beats
    // old laundry); what has slipped (overdue, even by minutes, or pushed later or dropped twice or more;
    // oldest original goal first); high-priority tasks due by the end of the day after tomorrow; repeating
    // obligations with an open occurrence today (shifts, classes); then the rest of today. An open
    // prerequisite follows the task it blocks, so the model can see why it can't start yet.
    private val focus: List<Task> = run {
        val question = Regex("""\b(what|whats|which|show|list|any|kya|kaun|tell me|where)\b""")
        val ask = Regex("""\b(priorit\w*|first|focus|important|urgent|avoid\w*|delay\w*|postpon\w*|moving|pushing|pehle|zaroori)\b""")
        if (!question.containsMatchIn(query) || !ask.containsMatchIn(query)) return@run emptyList()
        val today = env.today()
        val zone = env.zone()
        val instant = env.now()
        val now = instant.toEpochMilliseconds()
        val series = SeriesEngine(env, state.exceptions)
        val open = pool.filter { t -> t.deletedAt == null && !t.done }
        val ranked = open.mapNotNull { t ->
            val due = t.deadline
            if (t.repeatRule != null) {
                val todays = series.between(t, today, today).filter { it.status == "open" || it.status == "postponed" }
                // A shift is pressing when it starts or falls due soon. Times may not be resolved to instants yet,
                // so resolve them in the user's zone. The earliest upcoming one counts.
                val start = todays.firstOrNull()?.let { o -> listOfNotNull(o.start, o.deadline) }.orEmpty()
                    .mapNotNull { d -> d.epochMillis ?: d.time?.let { runCatching { d.resolved(zone).epochMillis }.getOrNull() } }
                    .filter { it >= now }.minOrNull()
                // A shift starting within 3 hours is as pressing as any other imminent task.
                return@mapNotNull when {
                    todays.isEmpty() -> null
                    start != null && start in now..now + 3 * 3_600_000L -> Triple(t, 0, start)
                    else -> Triple(t, 3, start ?: 0L)
                }
            }
            val goal = (t.deadlineMoves.firstOrNull()?.from ?: due)?.let { it.epochMillis ?: it.localDate(zone).toEpochDays() * 86_400_000L }
            if (due == null) {
                // A goal dropped after slipping is still being avoided.
                return@mapNotNull if (t.slips.size >= 2 && goal != null) Triple(t, 1, goal) else null
            }
            val day = due.localDate(zone)
            when {
                due.epochMillis?.let { it in now..now + 3 * 3_600_000L } == true -> Triple(t, 0, due.epochMillis)
                due.isOverdue(instant, zone) || t.slips.size >= 2 -> Triple(t, 1, goal!!)
                t.priority == "high" && day <= today.shift(2) -> Triple(t, 2, goal!!)
                day == today -> Triple(t, 4, goal!!)
                else -> null
            }
        }.sortedWith(compareBy({ it.second }, { it.third })).map { it.first }
        val waitingOn = state.edges.values.groupBy({ it.to }, { it.from })
        ranked.flatMap { t -> listOf(t) + waitingOn[t.id].orEmpty().mapNotNull { state.tasks[it] }.filter { !it.done && it in open } }
            .distinctBy { it.id }
    }
    private val focusIds = focus.mapTo(hashSetOf()) { it.id }

    // A review question ("how was my week", "kitna kiya") gets counts the app computes, so the model explains
    // numbers instead of counting history. Weeks start on the user's first weekday (Monday by default, as in
    // tracker goals); this week runs up to now. A repeating task's
    // occurrence counts once its day has passed or it is done, so today's open shift is not yet "missed".
    private val reviewWords = Regex("""\b(review|summary|summari[sz]e|recap|progress|how (am|was|did|is|has|have) (i|my)|this week|last week|my week|kaisa|kaisi|kitna|kitne|stats|patterns?|habits?|consisten\w*|productive|keep (pushing|delaying|missing|skipping|postponing))\b""")
    // Moving a whole list "this week" asks for no counts or history.
    private val reviewing = wholeLists.isEmpty() && reviewWords.containsMatchIn(query)
    fun review(): JsonObject? {
        if (!reviewing) return null
        val zone = env.zone()
        val today = env.today()
        val now = env.now()
        val first = state.preferences.firstWeekday.takeIf { it > 0 } ?: 2
        val monday = today.minus((today.dayOfWeek.isoDayNumber % 7 + 1 - first + 7) % 7, DateTimeUnit.DAY)
        fun start(day: LocalDate) = day.atStartOfDayIn(zone).toEpochMilliseconds()
        val live = pool.filter { it.deletedAt == null }
        val oneOff = live.filter { it.repeatRule == null }
        fun week(from: LocalDate, until: Long) = buildJsonObject {
            val range = start(from) until until
            put("from", from.toString())
            put("done", oneOff.count { t -> t.done && t.history.lastOrNull { it.done }?.let { it.at in range } == true })
            put("added", oneOff.count { it.createdAt in range })
            put("slipped", oneOff.count { t -> t.deadlineMoves.any { it.isSlip && it.at in range } })
            var due = 0
            var done = 0
            for (t in live) if (t.repeatRule != null) for (o in recurring.between(t, from, minOf(from.shift(6), today))) {
                if (!o.visible || (o.start.date >= today.toString() && o.status != "done")) continue
                due++
                if (o.status == "done") done++
            }
            if (due > 0) { put("routinesDone", done); put("routinesDue", due) }
        }
        return buildJsonObject {
            if (longRange) putJsonArray("months") {
                val first = LocalDate(today.year, today.monthNumber, 1)
                for (back in 6 downTo 0) addJsonObject {
                    val from = first.minus(back, DateTimeUnit.MONTH)
                    val range = start(from) until (if (back == 0) now.toEpochMilliseconds() + 1 else start(from.plus(1, DateTimeUnit.MONTH)))
                    put("month", from.toString().take(7))
                    put("done", oneOff.count { t -> t.done && t.history.lastOrNull { it.done }?.let { it.at in range } == true })
                    put("added", oneOff.count { it.createdAt in range })
                    put("slipped", oneOff.count { t -> t.deadlineMoves.any { it.isSlip && it.at in range } })
                }
            }
            put("thisWeek", week(monday, now.toEpochMilliseconds() + 1))
            put("lastWeek", week(monday.shift(-7), start(monday)))
            put("overdueNow", oneOff.count { t -> !t.done && t.deadline?.isOverdue(now, zone) == true })
        }
    }
    // "How packed is today", "kitna busy hu is hafte": the planner's own minutes against the user's daily
    // capacity, today first, then the rest of the week. Loose word matches ("packed" -> packing chores) stay
    // out: the planned events carry the tasks that matter.
    private val workloadAsked = Regex("""\b(packed|busy|workload|load|capacity|overbooked|overloaded|too much|free time|free hu|bandwidth|how much (time|work)|kitna (kaam|busy|time)|time hai|schedule look\w*)\b""")
        .containsMatchIn(query)
    private val alertWords = Regex("""\b(alert\w*|remind\w*|notif\w*|ping|heads up)\b""").containsMatchIn(query)
    fun workload(): JsonObject? {
        if (!workloadAsked) return null
        val today = env.today()
        val plan = planner.plan(today, today.shift(6), null, null, false)
        return buildJsonObject {
            putJsonArray("days") {
                for (d in plan.days) addJsonObject {
                    put("date", d.date); put("minutes", d.minutes); put("capacity", d.capacity)
                    // Over or left against the day's capacity, so "am I overbooked" needs no arithmetic.
                    if (d.minutes > d.capacity) put("overCapacity", d.minutes - d.capacity) else put("remaining", d.capacity - d.minutes)
                    if (d.recurringMinutes > 0) put("recurringMinutes", d.recurringMinutes)
                    if (d.due > 0) put("due", d.due)
                    if (d.closed) put("closed", true)
                }
            }
            // Busy and free time on today and any day named in the next week. A Private task's time counts as busy
            // with no name, as the calendar draws it. Free gaps run from now to the day's last timed item.
            val named = requestedDates(today).filter { it > today && it <= today.shift(6) }.take(1)
            val timeline = buildJsonArray {
                for (d in plan.days.filter { LocalDate.parse(it.date) == today || LocalDate.parse(it.date) in named }) {
                    val spans = d.events.mapNotNull { e -> e.segmentStart?.let { s -> s to e.segmentEnd!! } }.sortedBy { it.first }
                    if (spans.isEmpty()) continue
                    val merged = mutableListOf<LongArray>()
                    var overlap = 0L
                    for ((s, e) in spans) {
                        val last = merged.lastOrNull()
                        if (last != null && s < last[1]) { overlap += minOf(e, last[1]) - s; last[1] = maxOf(last[1], e) }
                        else merged += longArrayOf(s, e)
                    }
                    val from = if (LocalDate.parse(d.date) == today) env.now().toEpochMilliseconds() else 0L
                    fun clock(ms: Long) = Instant.fromEpochMilliseconds(ms).toLocalDateTime(env.zone()).time.toString().take(5)
                    addJsonObject {
                        put("date", d.date)
                        putJsonArray("busy") { for (m in merged) addJsonObject { put("from", clock(m[0])); put("to", clock(m[1])) } }
                        if (overlap > 0) put("overlapMinutes", overlap / 60_000)
                        putJsonArray("free") {
                            var cursor = if (from > 0) from else merged.first()[0]
                            for (m in merged) {
                                if (m[0] - cursor >= 30 * 60_000) addJsonObject { put("from", clock(cursor)); put("to", clock(m[0])) }
                                cursor = maxOf(cursor, m[1])
                            }
                        }
                    }
                }
            }
            if (timeline.isNotEmpty()) put("timeline", timeline)
            // Today's biggest items, so "what's eating my day" has names to point at.
            putJsonArray("today") {
                for (e in plan.days.first().events.filter { !it.locked && it.minutes > 0 && !it.done }
                    .sortedByDescending { it.minutes }.take(5)) addJsonObject {
                    put("taskId", e.taskId); put("minutes", e.minutes)
                    e.start.time?.let { put("time", it) }
                    if (e.overlap) put("overlap", true)
                }
            }
            if (plan.unscheduled.isNotEmpty()) put("unscheduled", plan.unscheduled.size)
            if (plan.overdue.isNotEmpty()) put("overdue", plan.overdue.size)
        }
    }
    // Tracker history comes from the same goal math as the tracker screen, so "what's my streak" or "which
    // days did I miss gym" is read, not counted from a handful of entries. Days run back two weeks;
    // met and missed exist only under a daily goal. Health-app entries stay out, as they do from entries.
    private val historyWords = Regex("""\b(streak|missed|miss|skip\w*|history|logged|goal|met|break|broke|kitne din|kitni baar|kab kab|chhoot\w*|chhut\w*|how many (days|times)|which days|how long have i|kept (it|this|that)? ?up|keep(ing)? (it|this|that) up|best stretch|longest (run|stretch|streak)|how often|fall(en)? off|fell off|falling off|consisten\w*|regular\w*|kitne din se|pehle se better|better than before|on track|slipping)\b""")
    private val historyAsked = wholeLists.isEmpty() && historyWords.containsMatchIn(query)
    private val longRange = Regex("""\b(january|february|march|april|may|june|july|august|september|october|november|december|jan|feb|mar|apr|jun|jul|aug|sep|sept|oct|nov|dec|last month|this month|months?|this year|last year|since|ago|back to|before|pehle|mahine?)\b""")
        .containsMatchIn(query)
    fun trackerHistory(): JsonArray? {
        if (trackers.isEmpty() || !(historyAsked || reviewing)) return null
        val today = env.today()
        val firstWeekday = state.preferences.firstWeekday.takeIf { it > 0 } ?: env.systemFirstWeekday()
        val logs = state.trackEntries.values.filter { it.source != "health" }
        return buildJsonArray {
            for (t in trackers.values.filter { it.deletedAt == null && !it.archived }.take(3)) addJsonObject {
                val history = GoalHistory(t, logs, state.excuses.values.toList(), firstWeekday) { state.trackWindow(it, today) }
                val p = history.progress(today, false)
                put("trackerId", t.id)
                if (t.goal != null) {
                    put("streak", p.streak); put("best", p.best)
                    put("metPeriods", p.completed); put("missedPeriods", p.missed)
                    if (p.start != null) putJsonObject("current") {
                        put("from", p.start); put("to", p.end); put("total", p.total); put("met", p.met)
                    }
                }
                // Days before the tracker existed are neither met nor missed.
                val from = maxOf(today.shift(-13), t.revisions.firstOrNull()?.since?.let(LocalDate::parse) ?: today.shift(-13))
                val days = history.days(from, from.daysUntil(today) + 1, today)
                putJsonObject("days") {
                    put("from", from.toString())
                    fun list(key: String, pick: (TrackDay) -> Boolean) {
                        val picked = days.filter(pick)
                        if (picked.isNotEmpty()) putJsonArray(key) { picked.forEach { add(it.day) } }
                    }
                    list("logged") { it.logged }
                    list("met") { it.met == true }
                    list("missed") { it.met == false && !it.excused && it.day < today.toString() }
                    list("excused") { it.excused }
                }
                // "Did my June break kill it", "back to pre-release levels": month-by-month counts back to
                // the start of the month six months ago, from the tracker's first day.
                if (longRange) putJsonArray("months") {
                    val start = maxOf(LocalDate(today.year, today.monthNumber, 1).minus(6, DateTimeUnit.MONTH),
                        t.revisions.firstOrNull()?.since?.let(LocalDate::parse) ?: today)
                    val all = history.days(start, start.daysUntil(today) + 1, today)
                    for ((month, group) in all.groupBy { it.day.take(7) }) addJsonObject {
                        put("month", month)
                        put("logged", group.count { it.logged })
                        if (group.any { it.met != null }) {
                            put("met", group.count { it.met == true })
                            put("missed", group.count { it.met == false && !it.excused && it.day < today.toString() })
                        }
                        group.count { it.excused }.takeIf { it > 0 }?.let { put("excused", it) }
                    }
                }
            }
        }
    }
    /** Totals for the period named, or today. A tracker with Health data in the period gives none: those entries are
     * never shown to the model, and a total without them would be wrong. */
    fun trackerTotals(): JsonArray? {
        if (!totalsAsked) return null
        val period = requestedPeriod(query, env.today(), firstWeekday, past = true)
            ?: requestedPeriod(totalsText, env.today(), firstWeekday, past = true) ?: Period(env.today(), env.today(), true)
        val days = period.from.toString()..period.to.toString()
        val dayByDay = weekdayNames.count { (_, names) -> names.any { named(totalsText, it) } } > 1
        fun number(n: Double) = JsonPrimitive(kotlin.math.round(n * 100).let { if (it % 100 == 0.0) (it / 100).toLong() else it / 100 })
        return buildJsonArray {
            for (t in trackers.values.filter { it.deletedAt == null }.take(3)) {
                val all = state.trackEntries.values.filter { it.trackerId == t.id && it.deletedAt == null && it.day in days }
                if (all.any { it.source == "health" }) continue
                // "On food" counts only the entries with that option.
                val option = t.fields.filter { !it.hidden }.flatMap { f -> f.options.map { f.id to it } }.filter { named(totalsText, it.second.name) }.singleOrNull()
                val rows = if (option == null) all else all.filter { e -> e.values.any { it.fieldId == option.first && option.second.id in it.choices } }
                addJsonObject {
                    put("trackerId", t.id); put("from", period.from.toString()); put("to", period.to.toString())
                    option?.let { put("only", it.second.name) }
                    put("entries", rows.size); put("daysLogged", rows.map { it.day }.distinct().size)
                    // "On Monday and Tuesday" asks for each day, which one total can't answer.
                    if (dayByDay && period.days in 2..7) putJsonObject("days") {
                        val f = t.fields.firstOrNull { !it.hidden && it.type in summed && it.unit !in setOf("kg", "lb") }
                        for ((day, group) in rows.groupBy { it.day }.toList().sortedBy { it.first }) put(
                            LocalDate.parse(day).dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() } + " " + day,
                            if (f == null) JsonPrimitive(group.size) else number(group.sumOf { it.value(f.id)?.toDoubleOrNull() ?: 0.0 }))
                    }
                    for (f in t.fields.filter { !it.hidden && it.type in summed && it.unit !in setOf("kg", "lb") }) {
                        val values = rows.mapNotNull { it.value(f.id)?.toDoubleOrNull() }
                        if (values.isEmpty()) continue
                        val sum = values.sum()
                        put(f.name, buildJsonObject {
                            put("total", number(sum))
                            if (f.unit.isNotEmpty()) put("unit", f.unit)
                            // No unit arithmetic for the model: 135 min is given as 2 h 15 min too.
                            if (f.unit == "min" && sum >= 60) put("said", "${sum.toInt() / 60} h" + (sum.toInt() % 60).let { if (it > 0) " $it min" else "" })
                        })
                    }
                }
            }
        }.takeIf { it.isNotEmpty() }
    }
    // Priority order beats date order: in "what's overdue and what should I do first", the ranked list leads.
    // "Did I finish that on time", "maine kitni baar postpone kiya", "what did I keep pushing last week": a question
    // about what happened. Tasks that moved, finished or were made in the named period come in (6 at most), most
    // slipped first, so a finished task is found even when today's list no longer shows it.
    private val taskHistoryWords = Regex("""\b(push\w*|mov(e|ed|ing)|postpon\w*|delay\w*|slip\w*|avoid\w*|late|on time|time pe|time par|early|earlier|forward|finish\w*|finally|got done|get done|done|complete\w*|drop\w*|sacrific\w*|kept|keep|again|kitni baar|how many times|hua|ho gaya|kiya|productive)\b""")
    // "What's due this week" and "anything overdue" look ahead; only a past marker turns such a lookup into history.
    private val lookAhead = Regex("""\b(due|left|bacha|baaki|upcoming|coming up|next|overdue|aane wala)\b""")
    private val pastMarker = Regex("""\b(did|was|were|had|have i|kiya|kiye|hua|hue|tha|thi|the|last|pichle|pichhle|yesterday|ago|so far|ab tak|\w+ed)\b""")
    private val historyIntent by lazy {
        wholeLists.isEmpty() && (asking && taskHistoryWords.containsMatchIn(query) || reviewing) &&
            (!lookAhead.containsMatchIn(query) || pastMarker.containsMatchIn(query))
    }
    private val moveDetail by lazy {
        Regex("""\b(how many times|kitni baar|which|when|kab|why|again|forward|earlier|bring|brought|pull\w*|move history|moves)\b""").containsMatchIn(query)
    }
    private val comparing by lazy { Regex("""\b(more|less|better|worse|than|compared?|vs|versus|improv\w*|pehle se)\b""").containsMatchIn(query) }
    private val firstWeekday by lazy { state.preferences.firstWeekday.takeIf { it > 0 } ?: env.systemFirstWeekday() }
    val period: Period? by lazy {
        if (!historyIntent && !historyAsked && !occurrenceRequested) null
        else requestedPeriod(query, env.today(), firstWeekday, past = historyIntent)
    }
    private val oneOffPublic by lazy { pool.filter { it.deletedAt == null && it.repeatRule == null } }
    private val historyTasks: List<Task> by lazy {
        // A priority question ("what have I been avoiding") is answered by the focus ranking unless it names a period.
        if (!historyIntent || focus.isNotEmpty() && period == null) return@lazy emptyList()
        val zone = env.zone()
        val window = period ?: Period(env.today().shift(-14), env.today(), false)
        val start = window.from.atStartOfDayIn(zone).toEpochMilliseconds()
        val range = start until window.to.shift(1).atStartOfDayIn(zone).toEpochMilliseconds()
        fun active(t: Task) = t.completedAt?.let { it in range } == true || t.createdAt in range ||
            t.deadlineMoves.any { it.at in range } || t.deadline?.let { it.localDate(zone) in window.from..window.to } == true
        val dropping = Regex("""\b(drop\w*|clear\w*|remove\w*|gave up|chhod\w*)\b""").containsMatchIn(query)
        oneOffPublic.filter(::active).sortedWith(compareByDescending<Task> { t -> t.deadlineMoves.count { it.at in range && it.isSlip } }
            .thenByDescending { t -> dropping && t.deadline == null && t.deadlineMoves.isNotEmpty() }
            .thenByDescending { maxOf(it.completedAt ?: 0, it.deadlineMoves.lastOrNull()?.at ?: 0, it.createdAt) })
            .take(6)
    }
    private val historyIds by lazy { historyTasks.mapTo(hashSetOf()) { it.id } }
    /** Counts for the period a history question names, and the one before it when the question compares. */
    fun periodSummary(): JsonObject? {
        val p = period ?: return null
        if (!historyIntent) return null
        val which = Regex("""\b(which|what|list|konse|kaunse|kya kya)\b""").containsMatchIn(query)
        val zone = env.zone()
        val now = env.now().toEpochMilliseconds()
        fun shown(review: JsonObject) = JsonObject(review.mapValues { (key, value) ->
            if (!key.endsWith("Ids")) value else JsonArray(value.jsonArray.filter { it.jsonPrimitive.content in tasks })
        }.filterValues { it !is JsonArray || it.isNotEmpty() })
        return buildJsonObject {
            put("period", shown(periodReview(oneOffPublic, p, zone, now, which)))
            if (comparing) put("previous", periodReview(oneOffPublic, p.previous(), zone, now, false))
        }
    }
    /** What happened to the named repeating tasks' occurrences in the named period ("how many classes did I skip"). */
    fun occurrenceSummary(): JsonArray? {
        val p = period ?: return null
        if (wholeLists.isNotEmpty() || !historyIntent && !occurrenceRequested && !historyAsked) return null
        val today = env.today()
        // Only series the request names or matches; a loose word match is not a question about its history.
        val series = (exact + direct).distinctBy { it.id }.filter { it.repeatRule != null && it.deletedAt == null }.take(3)
        if (series.isEmpty() || p.from > today) return null
        return buildJsonArray {
            for (t in series) add(occurrenceHistory(t, recurring.between(t, p.from, p.to), env.zone(), env.now(), today, p.days <= 14))
        }
    }
    private val workloadTasks by lazy {
        if (!workloadAsked) emptyList() else state.planner(env).plan(env.today(), env.today(), null, null, false).days.first().events
            .filter { !it.locked && !it.done }.sortedByDescending { it.minutes }.mapNotNull { e -> pool.firstOrNull { it.id == e.taskId } }
            .distinctBy { it.id }.take(5)
    }
    // The few words of a reply match other tasks only by accident ("one" in "One frame every station").
    private val brief = followed.isNotEmpty() && (pointing || query.split(" ").size <= 4)
    private val loose = if (workloadAsked || brief) exact else direct
    private val nearby = if (brief) emptyList() else related.filter { t -> wholeLists.none { it.id == t.listId } }
    // Tasks the last proposals created or changed, so "make that one high priority" can find them.
    private val recent = turns.flatMap { it.taskIds }.distinct().mapNotNull { id -> pool.firstOrNull { it.id == id && it.deletedAt == null } }
        .takeLast(AssistantTurn.CHANGES)
    private val kept = (exact + recent + followed + chain + exactItems + workloadTasks + focus + historyTasks + dated + alternatives + loose + nearby).distinctBy { it.id }
        .take(MAX_MATCHES).mapTo(hashSetOf()) { it.id }.apply { whole.mapTo(this) { it.id } }
    private val selected = (exact + recent + followed + chain + workloadTasks + focus + historyTasks + dated + alternatives + loose + nearby + exactItems + whole).distinctBy { it.id }
        .filter { it.id in kept }
    val tasks = selected.associateBy { it.id }
    val lists = (namedLists + wholeLists + publicLists.filter { l -> selected.any { it.listId == l.id } } + listOrder)
        .distinctBy { it.id }.take(MAX_MATCHES * 2).associateBy { it.id }
    private val privacy = AssistantPrivacy(state)
    // Trackers match only the words outside exactly named task titles. "Complete Water the plants" names a
    // task; its first word must not also pull in a tracker called Water with its recent entries, which can
    // fill the prompt on their own. "Log 2 glasses of water" and "... and log water" still match.
    // A list named as the target ("everything in Deutsch B1") is not the tracker Deutsch either.
    private val besideTasks = (exact.map { it.title } + wholeLists.map { it.name })
        .fold(" $query ") { text, name -> text.replace(" ${words(name)} ", " ") }.trim()
    private val publicTrackers = state.trackers.values.filter { !it.isPrivate && (it.deletedAt == null || restoring) }
    private fun trackersIn(text: String) = ranked(publicTrackers, text, normalizedWords(text).toSet()) { it.name }
    // People log what happened, not the tracker's name: "slept at 2, up at 9", "do glass paani pi liya",
    // "spent 240 on food", "ran 5 km". An amount is needed for money, so "paid the rent" stays about the task.
    private val spoken = mapOf(
        "sleep" to Regex("""\b(slept|woke|soya|soyi|neend|so gay[ai])\b"""),
        "water" to Regex("""\b(paani|pani)\b"""),
        "spending" to Regex("""^(?=.*\d).*\b(spent|spend|paid|kharch\w*|cost me)\b"""),
        "food" to Regex("""\b(ate|khaya|khayi)\b|\b(had|log\w*)\b.*\b(breakfast|lunch|dinner|snacks?|nashta|meal)\b"""),
        "fitness" to Regex("""\b(ran|walked|jogged|cycled|swam|worked out|walk kiy?a)\b"""),
        "reading" to Regex("""\b(read|padh\w*)\b.*\bpages?\b|\bpages?\b.*\b(read|padh\w*)\b"""),
        "meditation" to Regex("""\bmeditated\b"""),
    )
    private val moneyName = Regex("""\b(cost|costs|spend|spends|spending|expenses?|money|budget|kharch\w*)\b""")
    private val logging = Regex("""\blog(ged)?\b|\b(did|done|kiya|ki|studied|practi[cs]ed|padha|padhi)\b""")
    private val amount = Regex("""\b\d+ ?(min|mins|minutes?|h|hr|hrs|hours?|ghant[ae])\b""")
    /** Trackers a log is about: by name, by what happened, or by one of its options ("log 45 min of vocab"). */
    private fun logged(text: String): List<Tracker> {
        val kinds = spoken.filterValues { it.containsMatchIn(text) }.keys
        val byOption = logging.containsMatchIn(text) && (amount.containsMatchIn(text) || Regex("""\blog(ged)?\b""").containsMatchIn(text))
        return trackersIn(text) + publicTrackers.filter { t -> !t.archived && (t.starterKind in kinds ||
            "spending" in kinds && moneyName.containsMatchIn(words(t.name)) ||
            byOption && t.fields.any { f -> !f.hidden && f.options.any { it.name.length > 2 && it.name != "Other" && named(text, it.name) } }) }
    }
    private val followedTrackers = when {
        answering -> open.flatMap { logged(words(it.request)) }
        // Only a proposed log can be corrected to another amount; other proposals changed tasks.
        (correcting || adding) && followed.isEmpty() -> logged(words(turns.last().request))
        else -> emptyList()
    }
    // "How much did I spend on food this week", "kitna paani piya aaj": the app adds up the entries, so the answer is
    // read, not worked out from the few entries shown. The question may name an option ("food") or a field ("steps").
    private val totalWords = Regex("""\b(how much|how many|how long|total|sum|average|avg|kitna|kitne|kitni|kul|count for)\b""")
    private val totalsText = listOfNotNull(query, carried?.let { "$it $query" }).firstOrNull { totalWords.containsMatchIn(it) }.orEmpty()
    private val totalsAsked = wholeLists.isEmpty() && exact.isEmpty() && totalsText.isNotEmpty()
    private val spending = Regex("""\b(spen[dt]\w*|kharch\w*|cost me)\b""").containsMatchIn(totalsText)
    private val totalled = if (!totalsAsked) emptyList() else (if (totalsText == query) emptyList() else trackersIn(totalsText)) + publicTrackers.filter { t -> !t.archived && (
        t.fields.any { f -> !f.hidden && (f.name.length > 3 && f.type in summed && named(totalsText, f.name) || f.options.any { named(totalsText, it.name) }) } ||
            spending && moneyName.containsMatchIn(words(t.name))) }
    val trackers = (logged(besideTasks) + followedTrackers + totalled)
        .distinctBy { it.id }.take(MAX_MATCHES).associateBy { it.id }
    /** What the request is about besides the tasks it names exactly: the proposal or answer it follows, and trackers
     * for a log said alongside ("bring passbook is done, and I ran 5 km"). Trimming keeps these. */
    val alongside: Set<String> = (followed.map { it.id } + followedTrackers.map { it.id } +
        (if (logging.containsMatchIn(besideTasks) || spoken.values.any { it.containsMatchIn(besideTasks) }) trackers.keys else emptySet())).toSet()
    val templates = ranked(state.templates.values.filter {
        it.privateListId == null && it.tasks.all { t -> visible(t.listId) } && privacy.permits(listOf("template:${it.id}"))
    }) { it.name }.associateBy { it.id }
    val ranges = ranked(state.ranges.values.filter { visible(it.listId) }) { it.name }.associateBy { it.id }
    private val publicSuggestions = state.memoryItems(env).map { it.value }.filter {
        visible(it.listId) && privacy.permits(listOf("memory:${it.id}", "preset:${it.id}")) &&
            it.trackerLink?.let { link -> state.trackers[link.trackerId]?.isPrivate != false } != true
    }
    // A suggestion learned from a task shares the task's title. Unless the request is about the
    // suggestion itself ("dismiss the X suggestion", "pass on X this time", "default 10 minutes for X"),
    // showing both lets the model act on the memory entry when the user meant the task.
    private val aboutMemory = Regex("""\b(sug+est\w*|memory|memories|remember\w*|forget\w*|(un)?pin\w*|(un)?mute\w*|dismiss\w*|presets?|setups?|default\w*|saved|durations?|pass on|not now for)\b""")
        .containsMatchIn(query)
    private val selectedTitles = selected.mapTo(hashSetOf()) { words(it.title) }
    val suggestions = ranked(publicSuggestions.filter { aboutMemory || words(it.name) !in selectedTitles }) { it.name }.ifEmpty {
        if (Regex("""\bsuggestions?\b""").containsMatchIn(query))
            publicSuggestions.filter { it.source == "user" }.take(4)
        else emptyList()
    }.associateBy { it.id }
    // A history question reads trackerHistory; only an edit to entries ("delete yesterday's log") needs many rows.
    private val entryEdit = Regex("""\b(log|delete|remove|edit|change|fix|undo|restore|entry|entries)\b""").containsMatchIn(query)
    private val historyOnly by lazy { !entryEdit && (historyAsked || reviewing) }
    val entries = state.trackEntries.values.filter { it.trackerId in trackers && it.source != "health" &&
        (it.deletedAt == null || restoring) }.sortedByDescending { it.at }.take(if (historyOnly) 3 else MAX_MATCHES).associateBy { it.id }
    val excuses = state.excuses.values.filter { it.trackerId in trackers }.take(MAX_MATCHES).associateBy { it.id }
    private val planner by lazy { state.planner(env) }
    private val recurring by lazy { SeriesEngine(env, state.exceptions) }
    // Include explicitly named dates before nearby occurrences. A past check-in
    // and a future exception can refer to the same recurring task.
    /** The one of these same-named tasks that the user pointed out by its date, or as the overdue one. */
    fun byDate(tasks: List<Task>): Task? {
        val dates = requestedDates(env.today())
        fun day(t: Task) = t.deadline?.localDate(env.zone())
        return tasks.singleOrNull { day(it) in dates }
            ?: if (named(saidWords, "overdue")) tasks.singleOrNull { it.deadline?.isOverdue(env.now(), env.zone()) == true } else null
    }

    private fun requestedDates(today: LocalDate, said: List<String> = this.said): Set<LocalDate> {
        val dates = mutableSetOf<LocalDate>()
        val request = said.joinToString(" . ")
        val query = words(request)
        Regex("""\b\d{4}-\d\d-\d\d\b""").findAll(request).take(8).forEach {
            runCatching { LocalDate.parse(it.value) }.getOrNull()?.let(dates::add)
        }
        if (named(query, "today") || named(query, "aaj")) dates.add(today)
        if (named(query, "tomorrow")) dates.add(today.shift(1))
        // A weekday name means the next one after today, as in deadlines ("move yoga on Saturday").
        for ((day, names) in weekdayNames) if (names.any { named(query, it) }) {
            dates.add(today.shift((day.isoDayNumber - today.dayOfWeek.isoDayNumber + 6) % 7 + 1))
        }
        if (named(query, "yesterday")) dates.add(today.shift(-1))
        Regex("""\bin (\d{1,3}) days?\b""").findAll(query).take(8).forEach {
            dates.add(today.shift(it.groupValues[1].toInt()))
        }
        Regex("""\b(?:on )?the (\d{1,2})(?:st|nd|rd|th)\b""").findAll(query).take(8).forEach {
            val day = it.groupValues[1].toInt()
            val month = if (day >= today.dayOfMonth) today else today.plus(1, DateTimeUnit.MONTH)
            runCatching { LocalDate(month.year, month.month, day) }.getOrNull()?.let(dates::add)
        }
        for (month in Month.entries) {
            val name = month.name.lowercase()
            if (!query.contains(name.take(3))) continue
            val label = "(?:$name|" + name.take(3) + ")"
            val pattern = Regex("""\b(?:([0-3]?\d) $label|$label ([0-3]?\d))(?: (\d{4}))?\b""")
            for (match in pattern.findAll(query).take(8)) {
                val day = (match.groups[1] ?: match.groups[2]!!).value.toInt()
                // Without a year it is the nearest one: "6 Jan" said in December is next month, not last January.
                val years = match.groups[3]?.value?.toInt()?.let { listOf(it) } ?: listOf(today.year, today.year + 1, today.year - 1)
                years.mapNotNull { runCatching { LocalDate(it, month, day) }.getOrNull() }
                    .minByOrNull { kotlin.math.abs(today.daysUntil(it)) }?.let(dates::add)
            }
        }
        return dates.take(8).toSet()
    }
    val occurrences by lazy {
        if (!occurrenceRequested) return@lazy emptyMap<String, Occurrence>()
        val day = env.today()
        val requested = requestedDates(day)
        selected.filter { it.repeatRule != null }.flatMap { task ->
            val (due, _) = recurring.due(task)
            val named = requested.flatMap { date -> recurring.between(task, date, date) }
            (named + listOfNotNull(due) + recurring.between(task, day.shift(-1), day.shift(7)))
                .distinctBy { it.id }.take(4)
        }.take(MAX_MATCHES).associateBy { it.id }
    }

    /** The day of [task] a tick is for when the reply gives none: the one named, else today's or the one due. */
    fun dayToTick(task: Task): Occurrence? {
        val named = requestedDates(env.today()).flatMap { recurring.between(task, it, it) }.distinctBy { it.id }
        val today = env.today()
        return named.singleOrNull() ?: if (named.size > 1) null else
            recurring.between(task, today, today).singleOrNull() ?: recurring.due(task).first
    }

    private fun taskMetadata(t: Task): JsonObject = buildJsonObject {
        val task = planner.project(t)
        put("id", t.id); put("title", t.title); put("listId", t.listId)
        if (t.parentId in tasks) put("parentId", t.parentId)
        put("done", task.done); put("deadline", task.deadline?.publicDate() ?: JsonNull)
        if (t.trashRoot) put("deleted", true)
        // A question compares tasks, so a neutral priority is stated rather than left out.
        if (t.priority != "none" || asking) put("priority", t.priority)
        if (t.tags.isNotEmpty()) put("tags", codec.encodeToJsonElement(t.tags))
        if (ordering && t.deletedAt == null) {
            val siblings = groups.getValue(t.listId to t.parentId).sortedBy { it.order }
            put("rank", siblings.indexOf(t)); put("siblingCount", siblings.size)
        }
        if (t.readyToStart) put("readyToStart", true)
        // A history question gets the task's full record, zeros included; otherwise just how often an open
        // task's deadline was pushed later or dropped, and the first goal it was set for.
        if (historyIntent && t.repeatRule == null) {
            for ((k, v) in t.historyFacts(env.zone(), env.today(), moveDetail || t.id in exactIds)) put(k, v)
        } else if (!task.done && t.slips.isNotEmpty()) {
            put("slipped", t.slips.size)
            t.deadlineMoves.first().from?.let { put("firstDue", it.publicDate()) }
        }
        // For a priority question, a short note can say why a task is waiting ("waiting for client approval").
        // A named or blocking task's note is shown even when empty, so "no note" differs from "not shown".
        if (asking && (t.id in exactIds || t.id in chainIds)) put("notes", t.notes.trim().take(120))
        else if (t.notes.isNotBlank() && (t.id in focusIds || asking && t.id in historyIds && t.slips.isNotEmpty()))
            put("notes", t.notes.trim().take(120))
        // "Will it show up again tomorrow?" needs to know a one-off from a series.
        if (asking && t.repeatRule == null) put("repeatRule", JsonNull)
        t.repeatRule?.let { rule ->
            put("paused", rule.pauses.any { it.start <= env.today().toString() && (it.end ?: "9999-12-31") >= env.today().toString() })
            put("frequency", rule.frequency)
        }
    }

    fun json(canUndo: Boolean, canRedo: Boolean): String {
        val zone = env.zone()
        return buildJsonObject {
            put("request", request)
            // Recent exchanges, oldest first, for follow-ups such as "yes, add the rest".
            if (turns.isNotEmpty()) putJsonArray("conversation") { turns.forEach { add(it.json(detail = true)) } }
            val now = env.now().toLocalDateTime(zone)
            put("clock", "${now.date}T${now.time.toString().take(5)}:${now.second.toString().padStart(2, '0')}")
            // Today and the next 7 days with weekday names, so "Saturday" or "next Fri" is a lookup, not date arithmetic.
            putJsonArray("calendar") {
                for (i in 0..7) {
                    val day = now.date.plus(i, DateTimeUnit.DAY)
                    add("${day.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() }} $day")
                }
            }
            put("timeZone", zone.id)
            putJsonObject("context") {
                putJsonArray("lists") {
                    for (list in lists.values) addJsonObject {
                        put("id", list.id); put("name", list.name)
                        if (list.archived) put("archived", true)
                        if (list.deletedAt != null) put("deleted", true)
                        if (ordering && list in listOrder) {
                            put("rank", listOrder.indexOf(list)); put("siblingCount", listOrder.size)
                        }
                    }
                }
                put("tasks", JsonArray(selected.map(::taskMetadata)))
                putJsonArray("trackers") {
                    for (t in trackers.values) addJsonObject {
                        put("id", t.id); put("name", t.name)
                        putJsonArray("fields") {
                            for (f in t.fields.filterNot { it.hidden }) addJsonObject {
                                put("id", f.id); put("name", f.name); put("type", f.type)
                                put("required", f.required)
                                if (f.unit.isNotEmpty()) put("unit", f.unit)
                                if (f.options.isNotEmpty()) put("options", codec.encodeToJsonElement(f.options))
                            }
                        }
                    }
                }
                fun names(key: String, pairs: Map<String, String>) {
                    if (pairs.isNotEmpty()) putJsonArray(key) {
                        for ((id, name) in pairs) addJsonObject { put("id", id); put("name", name) }
                    }
                }
                names("templates", templates.mapValues { it.value.name })
                names("ranges", ranges.mapValues { it.value.name })
                names("memory", suggestions.mapValues { it.value.name })
                if (entries.isNotEmpty()) putJsonArray("entries") {
                    for (e in entries.values) addJsonObject {
                        put("id", e.id); put("trackerId", e.trackerId); put("day", e.day)
                    }
                }
                if (excuses.isNotEmpty()) putJsonArray("excuses") {
                    for (e in excuses.values) addJsonObject {
                        put("id", e.id); put("trackerId", e.trackerId); put("start", e.start); put("end", e.end)
                    }
                }
                if (occurrences.isNotEmpty()) putJsonArray("occurrences") {
                    for (o in occurrences.values) addJsonObject {
                        put("id", o.id); put("taskId", o.taskId); put("status", o.status)
                        put("start", o.start.publicDate())
                    }
                }
                if (selected.any { it.blocks.isNotEmpty() }) putJsonArray("blocks") {
                    for (t in selected) for (b in t.blocks.take(4)) addJsonObject {
                        put("id", b.id); put("taskId", t.id); put("date", b.date)
                        put("time", b.time); put("durationMin", b.durationMin)
                    }
                }
                // A workload question reads minutes, not reminder settings.
                if (selected.any { it.alerts.isNotEmpty() } && !(workloadAsked && !alertWords)) putJsonArray("alerts") {
                    for (t in selected) for (a in t.alerts.take(4)) addJsonObject {
                        put("id", a.id); put("taskId", t.id); put("anchor", a.anchor); put("offsetMin", a.offsetMin)
                    }
                }
                val links = state.edges.values.filter { it.from in tasks && it.to in tasks }
                if (links.isNotEmpty()) putJsonArray("dependencies") {
                    for (link in links) addJsonObject { put("from", link.from); put("to", link.to) }
                }
                if (Regex("\\b(undo|redo|revert)\\b").containsMatchIn(query)) putJsonObject("history") {
                    put("canUndo", canUndo); put("canRedo", canRedo)
                }
            }
            if (alertDefaultsRelevant) putJsonObject("observations") {
                put("alertDefaults", codec.encodeToJsonElement(state.preferences.alertDefaults))
            }
        }.toString()
    }
}
