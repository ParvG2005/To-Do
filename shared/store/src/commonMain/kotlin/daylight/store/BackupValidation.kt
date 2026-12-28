package daylight.store

import daylight.core.*
import kotlinx.datetime.*

/** Include Trash in structural checks, since restoring a branch must remain safe. */
internal fun validateForest(tasks: Map<String, Task>, links: Collection<Dependency>) {
    val finished = hashSetOf<String>()
    for (task in tasks.values) {
        if (task.id in finished) continue
        val visiting = hashSetOf<String>()
        var next: Task? = task
        while (next != null && next.id !in finished) {
            require(visiting.add(next.id))
            next = next.parentId?.let { tasks.getValue(it) }
        }
        finished.addAll(visiting)
    }
    val tree = Tree(tasks)
    val degree = mutableMapOf<String,Int>()
    val edges = links.groupBy { it.from }
    for (link in links) {
        require(link.from in tasks && link.to in tasks && !tree.related(link.from, link.to))
        degree[link.to] = (degree[link.to] ?: 0) + 1
    }
    val ready = ArrayDeque(edges.keys.filter { it !in degree })
    while (ready.isNotEmpty()) {
        for (link in edges[ready.removeFirst()].orEmpty()) {
            val n = degree.getValue(link.to) - 1
            if (n == 0) { degree.remove(link.to); ready.addLast(link.to) } else degree[link.to] = n
        }
    }
    require(degree.isEmpty())
}

private fun date(text: String) = LocalDate.parse(text).also { require(it.year in 1..9999) }

private fun validateDeadline(value: Deadline?, zone: TimeZone) {
    if (value == null) return
    date(value.date)
    value.resolved(zone)
    if (value.time == null) require(value.epochMillis == null)
}

private fun validateBlocks(blocks: List<WorkBlock>, zone: TimeZone) {
    require(blocks.map { it.id }.distinct().size == blocks.size)
    blocks.forEach {
        require(it.id.isNotBlank())
        date(it.date)
        it.resolved(zone)
    }
}

private fun checkAlerts(values: List<Alert>) {
    require(values.map { it.id }.distinct().size == values.size)
    values.forEach {
        require(it.id.isNotBlank())
        if (it.kind == "ready-to-start") require(it.anchor == "none") else it.validateDefinition()
    }
}

internal fun checkTask(task: Task, zone: TimeZone) {
    require(task.id.isNotBlank() && task.title.isNotBlank() && task.priority in setOf("none","low","medium","high"))
    require(!task.trashRoot || task.deletedAt != null)
    require(task.estimateMin == null || task.estimateMin in 1..1440)
    require(task.readyToStart == task.alerts.any { it.kind == "ready-to-start" })
    validateDeadline(task.deadline, zone)
    for (moves in listOf(task.deadlineMoves, task.otherDeadlineMoves)) checkDeadlineMoves(moves, zone)
    validateBlocks(task.blocks, zone)
    checkMoves(task.blockMoves, zone)
    checkAlerts(task.alerts)
    task.history.forEach { it.zone?.let(TimeZone::of) }
    task.repeatRule?.let { it.validate(); date(it.startDate) }
    require(task.earlierRules.size <= 20)
    checkVersions(task.versions + task.earlierRules.flatMap {
        it.versions + RuleVersion(it.rule, it.rule.startDate, it.blocks, it.deadline)
    }, zone)
}

private fun checkDeadlineMoves(moves: List<DeadlineMove>, zone: TimeZone) {
    require(moves.size <= 20)
    moves.forEach {
        validateDeadline(it.from, zone); validateDeadline(it.to, zone)
        require(it.scope in setOf(null, "future", "all"))
    }
}

private fun checkMoves(moves: List<BlockMove>, zone: TimeZone) {
    require(moves.size <= 20)
    moves.forEach { validateBlocks(listOfNotNull(it.from), zone); validateBlocks(listOfNotNull(it.to), zone) }
}

private fun checkVersions(versions: List<RuleVersion>, zone: TimeZone) {
    versions.forEach {
        it.rule.validate()
        date(it.rule.startDate)
        date(it.through)
        validateDeadline(it.deadline, zone)
        validateBlocks(it.blocks, zone)
    }
}

private fun validateSetup(value: Preset, zone: TimeZone) {
    require(value.id.isNotBlank() && value.name.isNotBlank())
    require(value.weekdays.all { it in 1..7 })
    value.timeOfDay?.let { LocalTime.parse(it) }
    value.repeatRule?.validate()
    value.block?.resolved(zone)
    validateDeadline(value.deadline, zone)
    value.alerts.forEach { it.validateDefinition() }
}

private fun validateValues(tracker: Tracker, values: List<TrackValue>) {
    require(values.map { it.fieldId }.distinct().size == values.size)
    for (v in values) {
        val field = tracker.fields.single { it.id == v.fieldId }
        when (field.type) {
            "number", "duration", "derived", "count" -> require(v.value.toDouble().isFinite())
            "time" -> LocalTime.parse(v.value)
            "scale" -> require(v.value.toInt() in 1..5)
            "yesNo" -> require(v.value == "true" || v.value == "false")
            "single", "multi" -> require(v.choices.all { id -> field.options.any { it.id == id } })
        }
    }
}

private fun State.checkTracker(t: Tracker, env: Environment) {
    require(t.name.isNotBlank() && t.checkIn in setOf("auto", "pinned", "hidden"))
    require(t.fields.isNotEmpty() && t.fields.distinctBy { it.id }.size == t.fields.size)
    require(!(t.healthRead || t.healthWrite) || t.starterKind in setOf("fitness","water","period","sleep"))
    for (field in t.fields) {
        require(field.name.isNotBlank() && field.id.isNotBlank() && field.type in
            setOf("count","number","duration","time","scale","yesNo","single","multi","text","derived"))
        require(field.options.distinctBy { it.id }.size == field.options.size)
        TrackMath.convert(1.0, field.unit, field.displayUnit)
        if (field.type == "derived" && !field.hidden) {
            val inputs = field.inputs.map { id -> t.fields.single { it.id == id }.type }
            require((field.formula == "elapsed" && inputs == listOf("time","time")) ||
                (field.formula == "sum" && inputs.size >= 2 && inputs.all { it == "number" }))
        }
    }
    t.repeatRule?.let { it.validate(); date(it.startDate) }
    checkAlerts(t.alerts)
    t.revisions.forEach { date(it.since) }
    for (goal in listOfNotNull(t.goal) + t.revisions.mapNotNull { it.goal }) {
        require(goal.period in setOf("day","week","month","custom"))
        require(goal.target.isFinite() && (goal.target > 0 || goal.atMost && goal.target == 0.0))
        require(goal.fieldId == null || t.fields.any { it.id == goal.fieldId })
        if (goal.period == "custom") {
            require(goal.rangeId == null || goal.rangeId in ranges)
            val window = goal.window(env.today(), preferences.firstWeekday) { trackWindow(it, env.today()) }
            require(window.start.daysUntil(window.end) in 0..36600)
        }
    }
}

internal fun State.validateBackup(env: Environment) {
    val zone = env.zone()
    val ids = hashSetOf<String>()
    for (map in listOf(lists,tasks,trackers,trackEntries,templates,ranges,excuses,focusTimes)) {
        for (id in map.keys) require(id.isNotBlank() && ids.add(id))
    }
    lists.values.forEach { require(it.name.isNotBlank()) }
    validateForest(tasks, edges.values)
    for (task in tasks.values) {
        checkTask(task, zone)
        require(task.listId == null || task.listId in lists)
        task.parentId?.let {
            val parent = tasks.getValue(it)
            if (task.deletedAt == null) require(parent.listId == task.listId && parent.deletedAt == null)
        }
        if (task.deletedAt == null) require(lists[task.listId]?.deletedAt == null)
    }
    for (template in templates.values) {
        require(template.tasks.isNotEmpty() && template.name.isNotBlank())
        date(template.anchor)
        val root = template.tasks.first()
        val branch = template.tasks.associateBy { it.id }.toMutableMap()
        require(branch.size == template.tasks.size)
        branch[root.id] = root.copy(parentId = null)
        validateForest(branch, template.dependencies)
        template.tasks.forEach { checkTask(it, zone) }
    }
    ranges.values.forEach { it.dates(env.today()) }
    for (occ in exceptions.values) {
        require(occ.taskId in tasks && occ.id.startsWith(occ.taskId + "@"))
        require(occ.status in setOf("open","postponed","done","skipped","canceled"))
        validateDeadline(occ.original, zone)
        validateDeadline(occ.start, zone)
        validateDeadline(occ.deadline, zone)
        validateBlocks(occ.blocks, zone)
        checkMoves(occ.blockMoves, zone)
        for (moves in listOf(occ.startMoves, occ.deadlineMoves, occ.otherDeadlineMoves)) checkDeadlineMoves(moves, zone)
        occ.completedZone?.let(TimeZone::of)
    }
    focusTimes.values.forEach { it.validate(); require(it.taskId in tasks) }
    presets.values.forEach { validateSetup(it, zone) }
    memory.values.forEach { m ->
        validateSetup(m.value, zone)
        m.samples.forEach { validateSetup(it.setup, zone) }
    }
    trackers.values.forEach { checkTracker(it, env) }
    val sources = hashSetOf<Triple<String,String,String>>()
    for (entry in trackEntries.values) {
        val t = trackers.getValue(entry.trackerId)
        date(entry.day)
        TimeZone.of(entry.zone)
        validateValues(t, entry.values)
        require(entry.source in setOf("manual","reminder","task","health"))
        if (entry.source != "manual") require(sources.add(Triple(t.id,entry.source,requireNotNull(entry.sourceId))))
        entry.history.forEach {
            date(it.day)
            TimeZone.of(it.zone)
            validateValues(t,it.values)
        }
    }
    trackLinks.values.forEach {
        require(it.taskId in tasks)
        validateValues(trackers.getValue(it.trackerId), it.values)
    }
    excuses.values.forEach { require(date(it.start) <= date(it.end) && (it.trackerId == null || it.trackerId in trackers)) }
    with(preferences) {
        Settings(appearance, firstWeekday, timeFormat, lockDelay, capacity, pauseLearning).validate()
        workHours?.validate()
        require(goals.distinctBy { it.id }.size == goals.size)
        for (goal in goals) {
            goal.validate()
            require((goal.trackerId == null || goal.trackerId in trackers) && goal.versions.all { it.rule.listId == null || it.rule.listId in lists })
        }
        require(smartLists.distinctBy { it.id }.size == smartLists.size)
        for (smart in smartLists) { smart.validate(); require(smart.filter.listId.let { it == null || it == SearchFilter.INBOX || it in lists }) }
        require(trackerChoices.keys.all { it in trackers })
        require(noCapacity.all { it in 1..7 } && noCapacity.distinct() == noCapacity)
        capacityChanges.forEach { date(it.since); require(it.from.size == 7 && it.to.size == 7) }
        with(alertDefaults) {
            SetAlertDefaults(timedMin,dateTime,blockMin,allDayTime,urgent,quiet,quietFrom,quietTo,banner,recurringMin).validated()
        }
    }
}
