package daylight.store

import daylight.core.*
import kotlinx.datetime.*
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalUuidApi::class)
private fun freshId() = Uuid.random().toString()

internal fun List<String>.clean() = map { it.trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }

internal class Editor(private val state: State, private val env: Environment, private val unlocked: Boolean) {
    private val tasks = state.tasks
    private val lists = state.lists
    private val edges = state.edges
    private val series = SeriesChanges(state, env)
    private val now = env.now().toEpochMilliseconds()
    private val tracking = TrackEditor(state, env, ::requireUnlocked)
    private val goals = GoalEditor(state, env, ::requireUnlocked, { list(it, true) }, tracking)
    private val smartLists = SmartListEditor(state) { list(it, true) }
    val purged = mutableSetOf<String>()
    var privateAccess = false
        private set

    fun requireUnlocked() {
        require(unlocked) { "Unlock Private first" }
        privateAccess = true
    }

    fun list(id: String, allowArchived: Boolean = false): TaskList {
        val list = requireNotNull(lists[id]) { "Unknown list" }
        if (list.isPrivate) requireUnlocked()
        require(list.deletedAt == null && (allowArchived || !list.archived)) { "List unavailable" }
        return list
    }

    fun task(id: String): Task {
        val item = requireNotNull(tasks[id]) { "Unknown task" }
        require(item.deletedAt == null) { "Task was deleted" }
        item.listId?.let { list(it) }
        return item
    }

    private fun template(id: String): Template {
        val entry = requireNotNull(state.templates[id]) { "Unknown template" }
        if (entry.privateListId != null) requireUnlocked()
        return entry
    }

    private fun destination(parentId: String?, listId: String?): String? {
        if (parentId != null) {
            val owner = task(parentId).listId
            require(listId == null || listId == owner) { "The parent belongs to a different list" }
            return owner
        }
        listId?.let { list(it) }
        return listId
    }

    fun insert(items: List<Task>, parent: String?, listId: String?, index: Int?) {
        val movingIds = items.mapTo(mutableSetOf()) { it.id }
        val siblings = tasks.values.filter {
            it.parentId == parent && it.listId == listId && it.deletedAt == null && it.id !in movingIds
        }.sortedBy { it.order }.toMutableList()
        // Give newly captured Inbox items lower order values. A single capture should
        // never rewrite every prior task or make its undo depend on unrelated rows.
        if (index == null) {
            val first = if (listId == null && parent == null)
                (siblings.firstOrNull()?.order ?: items.size) - items.size
            else (siblings.lastOrNull()?.order ?: -1) + 1
            items.forEachIndexed { i, t ->
                tasks[t.id] = t.copy(parentId = parent, listId = listId, order = first + i)
            }
            return
        }
        val position = index
        require(position in 0..siblings.size) { "Invalid position" }
        siblings.addAll(position, items.map { it.copy(parentId = parent, listId = listId) })
        siblings.forEachIndexed { i, t -> tasks[t.id] = t.copy(order = i) }
    }

    private fun create(c: CreateTask, blocks: List<WorkBlock> = listOfNotNull(c.block)): String {
        val owner = destination(c.parentId, c.listId)
        // Saved presets and the original capture form use titles. Assistant v5
        // sends IDs, which must resolve exactly or the entire capture fails.
        require(c.prerequisites.isEmpty() || c.prerequisiteIds.isEmpty()) { "Choose one prerequisite format" }
        require(c.prerequisiteIds.distinct().size == c.prerequisiteIds.size) { "Duplicate prerequisite" }
        val id = freshId()
        val root = Task(id, c.title.trim(), c.notes, c.links.clean(), c.tags.clean(),
            c.priority, owner, c.parentId, deadline = c.deadline?.resolved(env.zone()))
        c.repeatRule?.validate()
        val placed = blocks.map { it.copy(id = freshId()).resolved(env.zone()) }
        insert(listOf(root.copy(blocks = placed, repeatRule = c.repeatRule, createdAt = now)), c.parentId, owner, null)
        if (c.prerequisiteIds.isNotEmpty()) {
            val tree = Tree(tasks)
            for (source in c.prerequisiteIds) {
                val prerequisite = task(source)
                require(lists[prerequisite.listId]?.isPrivate != true) { "Unavailable prerequisite" }
                tree.checkDependency(source, id, edges.values)
                edges["$source/$id"] = Dependency(source, id, now)
            }
        }
        c.prerequisites.forEach { name ->
            val previous = tasks.values.filter { it.title.equals(name, true) && it.id != id && !it.done &&
                it.deletedAt == null && lists[it.listId]?.let { l -> l.archived || l.isPrivate } != true }.maxByOrNull { it.createdAt }
            if (previous != null && !Tree(tasks).related(previous.id, id)) {
                edges[previous.id + "/" + id] = Dependency(previous.id, id, now)
            }
        }
        c.steps.forEachIndexed { index, title ->
            val step = Task(freshId(), title.trim(), listId = owner, parentId = id, order = index)
            tasks[step.id] = step
        }
        return id
    }

    private fun link(from: String, to: String) {
        task(from); task(to)
        Tree(tasks).checkDependency(from, to, edges.values)
        val key = "$from/$to"
        require(key !in edges) { "These tasks are already linked" }
        edges[key] = Dependency(from, to, now)
    }

    /** What a new task teaches: its suggestion's tracker, and the pattern for next time. */
    private fun captured(id: String, suggestionId: String?) {
        val captured = tasks.getValue(id)
        suggestionId?.let { chosen ->
            val link = state.memoryItems(env).firstOrNull { it.value.id == chosen }?.value?.trackerLink
            if (link != null) state.trackLinks.getOrPut(captured.id) { link.copy(taskId = captured.id) }
        }
        state.learn(captured, suggestionId, env)
        captured.parentId?.let { state.learn(tasks.getValue(it), null, env, true) }
    }

    fun createDetailed(wanted: DetailedTask): String {
        val before = tasks.toMap()
        val made = mutableListOf<Pair<DetailedTask, String>>()
        val keys = mutableMapOf<String, String>()
        val chosen = mutableMapOf<String, List<Alert>>()
        fun add(item: DetailedTask, parentId: String?): String {
            val command = item.command(parentId)
            command.validate()
            val id = create(command, item.blocks)
            made += item to id
            item.key?.let { require(keys.put(it, id) == null) { "Two tasks here share the key “${it.short()}”." } }
            val blockIds = item.blocks.zip(tasks.getValue(id).blocks).associate { (asked, saved) -> asked.id to saved.id }
            item.alerts?.let { alerts -> chosen[id] = alerts.map { it.copy(blockId = blockIds[it.blockId] ?: it.blockId) } }
            for (step in item.steps) {
                require(step.listId == null && step.parentId == null && step.suggestionId == null) { "A step is filed with its task. Remove its own list." }
                add(step, id)
            }
            return id
        }
        val root = add(wanted, wanted.parentId)
        for ((item, id) in made) {
            item.waitsOn.forEach { link(keys[it] ?: it, id) }
            item.holdsUp.forEach { link(id, keys[it] ?: it) }
        }
        settle(before, null, chosen)
        for ((item, id) in made) item.tracker?.let { tracking.apply(LinkTracker(id, it.trackerId, it.values)) }
        captured(root, wanted.suggestionId)
        tracking.finish()
        return root
    }

    private fun changeTask(c: EditTask) {
        val t = task(c.id)
        val edited = t.copy(
            title = c.title?.trim() ?: t.title, notes = c.notes ?: t.notes, links = c.links?.clean() ?: t.links,
            priority = c.priority ?: t.priority, tags = c.tags?.clean() ?: t.tags
        )
        series.moveDeadline(edited, if (c.clearDeadline) null else c.deadline?.let { series.deadline(t, it) } ?: t.deadline)
    }

    private fun editList(c: EditList) {
        val item = list(c.id, true)
        if (c.isPrivate == true) requireUnlocked()
        require(!item.archived || c.archived == false) { "That list is archived. Unarchive it first." }
        lists[c.id] = item.copy(name = c.name?.trim() ?: item.name, icon = c.icon ?: item.icon,
            color = c.color ?: item.color, isPrivate = c.isPrivate ?: item.isPrivate, archived = c.archived ?: item.archived)
        c.index?.let { index ->
            val edited = lists.getValue(c.id)
            require(!edited.archived) { "Cannot reorder an archived list" }
            // The index counts active peers of the same privacy, even while unlocked.
            // Rotate their existing slots so unrelated records never enter this undo.
            val (peers, fixed) = lists.values.partition {
                it.deletedAt == null && !it.archived && it.isPrivate == edited.isPrivate
            }
            val ordered = peers.sortedBy { it.order }
            require(index in ordered.indices) { "Invalid position" }
            val from = ordered.indexOfFirst { it.id == c.id }
            if (from == index) return
            val moved = ordered.toMutableList()
            moved.add(index, moved.removeAt(from))
            val used = fixed.mapTo(mutableSetOf()) { it.order }
            moved.forEachIndexed { i, row ->
                var slot = ordered[i].order
                // Older libraries can contain tied ranks after a permanent deletion.
                while (!used.add(slot)) {
                    require(slot < Int.MAX_VALUE) { "Invalid list order" }
                    slot++
                }
                if (slot != row.order) lists[row.id] = row.copy(order = slot)
            }
        }
    }

    private fun roots(ids: List<String>, tree: Tree): List<Task> {
        val selected = ids.toSet()
        return ids.map(::task).filter { tree.ancestors(it.id).none { id -> id in selected } }
    }

    private fun move(c: MoveTasks) {
        val tree = Tree(tasks)
        val owner = destination(c.parentId, c.listId)
        val selected = roots(c.ids, tree)
        for (root in selected) {
            val branch = tree.branch(root.id)
            require(branch.none { it.id == c.parentId }) { "A task can’t be moved inside itself." }
            branch.forEach { tasks[it.id] = it.copy(listId = owner) }
        }
        insert(selected, c.parentId, owner, c.index)
        val updated = Tree(tasks)
        edges.entries.removeAll { updated.related(it.value.from, it.value.to) }
    }

    private fun deleteTasks(ids: List<String>) {
        val tree = Tree(tasks)
        for (root in roots(ids, tree)) {
            for (t in tree.branch(root.id)) {
                tasks[t.id] = t.copy(deletedAt = now, trashRoot = root.id == t.id, deletedBy = root.id)
            }
        }
    }

    private fun deleteList(id: String) {
        val l = list(id, true)
        lists[id] = l.copy(deletedAt = now)
        tasks.values.filter { it.listId == id && it.deletedAt == null }.forEach {
            tasks[it.id] = it.copy(deletedAt = now, deletedBy = id)
        }
    }

    private fun restore(id: String) {
        if (tracking.trash(id, false)) return
        val l = lists[id]
        val root = tasks[id]
        if (l != null) {
            require(l.deletedAt != null) { "List is not in trash" }
            if (l.isPrivate) requireUnlocked()
            lists[id] = l.copy(deletedAt = null)
        } else {
            require(root != null && root.trashRoot) { "Task is not in trash" }
            root.listId?.let { id ->
                val home = requireNotNull(lists[id]) { "Unknown list" }
                if (home.isPrivate) requireUnlocked()
                require(home.deletedAt == null) { "Restore the list “${home.name.short()}” first" }
            }
            root.parentId?.let { tasks[it] }?.let { parent ->
                require(parent.deletedAt == null) { "Restore “${parent.title.short()}” first" }
            }
        }
        tasks.values.filter { it.deletedBy == id }.forEach {
            tasks[it.id] = it.copy(deletedAt = null, deletedBy = null, trashRoot = false)
        }
        if (root != null) {
            val siblings = tasks.values.filter { it.id != root.id && it.parentId == root.parentId &&
                it.listId == root.listId && it.deletedAt == null }
            if (siblings.any { it.order == root.order }) {
                insert(listOf(tasks.getValue(id)), root.parentId, root.listId, siblings.count { it.order < root.order })
            }
        }
    }

    fun purge(id: String) {
        if (tracking.trash(id, true)) { purged.add(id); state.dropLostGoals(); state.dropLostChoices(); return }
        val l = lists[id]
        val root = tasks[id]
        require(l?.deletedAt != null || root?.trashRoot == true) { "Item is not in trash" }
        if (l?.isPrivate == true || lists[root?.listId]?.isPrivate == true) requireUnlocked()
        val removed = tasks.values.filter { it.deletedBy == id || it.listId == id }.mapTo(mutableSetOf()) { it.id }
        purged.addAll(removed)
        purged.add(id)
        lists.remove(id)
        removed.forEach(tasks::remove)
        tasks.values.filter { it.parentId in removed }.forEach { tasks[it.id] = it.copy(parentId = null) }
        edges.entries.removeAll { it.value.from in removed || it.value.to in removed }
        state.presets.entries.removeAll { it.value.listId == id }
        state.exceptions.entries.removeAll { it.value.taskId in removed }
        state.focusTimes.entries.removeAll { it.value.taskId in removed }
        state.ranges.entries.removeAll { it.value.listId == id }
        state.templates.entries.removeAll { it.value.privateListId == id }
        if (l != null) { state.dropLostGoals(); state.dropLostSmartLists() }
    }

    private fun saveTemplate(c: SaveTemplate): String {
        val root = task(c.id)
        val branch = Tree(tasks).branch(root.id)
        val ids = branch.mapTo(mutableSetOf()) { it.id }
        val id = freshId()
        val anchor = root.deadline?.date ?: root.repeatRule?.startDate ?: env.today().toString()
        val saved = branch.map { it.copy(history = emptyList(), done = false, completed = 0, deadlineMoves = emptyList(),
            otherDeadlineMoves = emptyList(), blockMoves = emptyList(), earlierRules = emptyList(), sourceTemplate = null) }
        state.templates[id] = Template(id, c.name?.trim() ?: root.title, saved,
            edges.values.filter { it.from in ids && it.to in ids }, anchor, root.listId?.takeIf { lists[it]?.isPrivate == true })
        return id
    }

    private fun applyTemplate(c: ApplyTemplate): String {
        val template = template(c.id)
        val owner = destination(null, c.listId)
        val anchor = c.anchor?.let { LocalDate.parse(it) } ?: env.today()
        val oldAnchor = LocalDate.parse(template.anchor)
        val mapping = template.tasks.associate { it.id to freshId() }
        for (t in template.tasks) {
            val deadline = t.deadline?.let {
                val day = anchor.plus(oldAnchor.daysUntil(LocalDate.parse(it.date)), DateTimeUnit.DAY)
                Deadline(day.toString(), it.time).resolved(env.zone())
            }
            val shift = oldAnchor.daysUntil(anchor)
            val copyBlocks = t.blocks.map { it.shifted(shift, env.zone()).copy(id = freshId()) }
            val copyRule = t.repeatRule?.let { rule ->
                rule.copy(startDate = LocalDate.parse(rule.startDate).shift(shift).toString(),
                    until = rule.until?.let { LocalDate.parse(it).shift(shift).toString() }, pauses = emptyList())
            }
            val copy = t.copy(id = mapping.getValue(t.id), listId = owner,
                parentId = mapping[t.parentId], deadline = deadline, blocks = copyBlocks,
                repeatRule = copyRule, versions = emptyList(), createdAt = now, deadlineMoves = emptyList(),
                sourceTemplate = template.id.takeIf { t.parentId == null })
            val fresh = copy.copyAlertIds(t, oldAnchor.daysUntil(anchor), env.zone())
            if (fresh.parentId == null) insert(listOf(fresh), null, owner, null)
            else tasks[fresh.id] = fresh
        }
        template.dependencies.forEach { link ->
            val edge = Dependency(mapping.getValue(link.from), mapping.getValue(link.to), now)
            edges[edge.from + "/" + edge.to] = edge
        }
        state.templates[template.id] = template.copy(lastUsedAt = now)
        return mapping.getValue(template.tasks.first().id)
    }

    private fun savePreset(c: SavePreset): String {
        val t = task(c.id)
        require(lists[t.listId]?.isPrivate != true) { "Private tasks cannot be suggested" }
        val key = normalizedWords(t.title).joinToString(" ")
        require(key.isNotBlank()) { "Choose a more descriptive task name" }
        require(c.confirmed || (builtInPresets + state.presets.values).none {
            normalizedWords(it.name).joinToString(" ") == key
        }) { "Confirm replacement" }
        val id = state.presets.values.firstOrNull { normalizedWords(it.name).joinToString(" ") == key }?.id ?: freshId()
        state.presets[id] = state.setup(t).copy(id = id, source = "user")
        state.memory.remove(id)
        state.forgotten.remove(id)
        return id
    }

    private fun replaceTag(old: String, new: String?) {
        tasks.values.filter { t -> t.tags.any { it.equals(old, true) } }.forEach { t ->
            if (lists[t.listId]?.isPrivate == true) requireUnlocked()
            val tags = t.tags.mapNotNull { if (it.equals(old, true)) new else it }.clean()
            tasks[t.id] = t.copy(tags = tags)
        }
        if (new != null) { state.renameGoalTag(old, new); state.renameSmartTag(old, new) }
    }

    /** Reminders and progress that follow from any change to tasks. */
    private fun settle(before: Map<String, Task>, command: Command? = null, chosen: Map<String, List<Alert>> = emptyMap()) {
        state.updateAlertAnchors(before, command, chosen)
        // Tree snapshots task values, so roll up progress only after anchors have updated the parent.
        val tree = Tree(tasks)
        val planner by lazy { state.planner(env) }
        tree.recompute(tasks, now, env.zone().id) { planner.ended(it) }
        for (item in tasks.values.filter { it.deletedAt == null && it.parentId != null &&
            (it.deadline != null || it.repeatRule != null || it.blocks.isNotEmpty()) }) {
            require(tree.ancestors(item.id).none { tasks[it]?.repeatRule != null }) {
                "Steps of a repeating task can’t have their own dates. Remove the date from “${item.title.short()}” first."
            }
        }
    }

    fun finish(ids: List<String>, overrideBlocked: Boolean) {
        val before = tasks.toMap()
        series.finish(roots(ids, Tree(tasks)), overrideBlocked)
        settle(before)
        tracking.finish()
    }

    // The settings command always sends seven numbers, so a day without a capacity keeps none until its number changes.
    private fun Preferences.setCapacity(minutes: List<Int>?) = if (minutes == null) this else withCapacity(
        minutes.mapIndexed { i, value -> value.takeIf { it != capacity[i] || capacities[i] != null } }, env.today().toString())

    fun saveCapacity(minutes: List<Int?>) {
        require(minutes.size == 7 && minutes.all { it == null || it in 0..1440 }) { "Enter up to 24 hours for each of the seven days." }
        state.preferences = state.preferences.withCapacity(minutes, env.today().toString())
    }

    fun saveWorkHours(hours: WorkHours?) {
        hours?.validate()
        state.preferences = state.preferences.copy(workHours = hours)
    }

    fun saveGoal(input: GoalInput) = goals.save(input)
    fun changeGoal(id: String, change: (Goal) -> Goal) = goals.change(id, change)
    fun orderGoals(ids: List<String>) = goals.order(ids)

    fun setEstimate(id: String, minutes: Int?) {
        require(minutes == null || minutes in 1..1440) { "Choose between 1 minute and 24 hours." }
        tasks[id] = task(id).copy(estimateMin = minutes)
    }

    /** Ending a session shows nothing, so it is allowed while Private is locked. Its undo step still belongs to Private. */
    fun saveFocus(time: FocusTime) {
        val task = tasks[time.taskId] ?: return
        if (time.runs.isEmpty()) return
        if (lists[task.listId]?.isPrivate == true) privateAccess = true
        state.focusTimes[time.id] = time
    }

    fun saveSmartList(input: SmartListInput) = smartLists.save(input)
    fun changeSmartList(id: String, change: (SmartList) -> SmartList?) = smartLists.change(id, change)
    fun orderSmartLists(ids: List<String>) = smartLists.order(ids)

    /** [change] gets the tracker and what was chosen for it. */
    fun chooseTracker(id: String, change: (Tracker, TrackerChoices) -> TrackerChoices) {
        val tracker = tracking.read(id)
        val all = state.preferences.trackerChoices
        val choices = change(tracker, all[id] ?: TrackerChoices())
        state.preferences = state.preferences.copy(trackerChoices = if (choices == TrackerChoices()) all - id else all + (id to choices))
    }

    fun saveScreen(change: (ScreenPreferences) -> ScreenPreferences) {
        state.preferences = state.preferences.copy(screen = change(state.preferences.screen))
    }

    fun editTasks(edits: TaskEdits) {
        require(edits.ids.isNotEmpty()) { "Choose at least one task." }
        require(edits.priority in setOf(null, "none", "low", "medium", "high"))
        for (id in edits.ids.distinct()) task(id).let { t ->
            tasks[id] = t.copy(priority = edits.priority ?: t.priority,
                tags = (t.tags.filter { tag -> edits.removeTags.none { it.trim().equals(tag, true) } } + edits.addTags).clean())
        }
    }

    /** Works out the place and moves everything there at once. */
    fun moveSteps(m: StepMove) {
        require(m.ids.isNotEmpty()) { "Choose at least one task." }
        val moving = m.ids.toSet()
        val tree = Tree(tasks)
        val chosen = m.ids.map(::task)
        val target = if (m.where == "out") {
            val parents = chosen.map { it.parentId }.distinct()
            require(parents.size == 1) { "These steps are in different tasks. Move them one at a time." }
            task(requireNotNull(parents.single()) { "This task isn’t inside another one." })
        } else task(requireNotNull(m.target) { "Choose where to move it." })
        require(target.id !in moving && tree.ancestors(target.id).none { it in moving }) { "A task can’t be moved inside itself." }
        if (m.where == "into") { applyCommand(MoveTasks(m.ids, parentId = target.id)); return }
        require(m.where in setOf("before", "after", "out"))
        val place = tasks.values.filter { it.parentId == target.parentId && it.listId == target.listId && it.deletedAt == null && it.id !in moving }
            .sortedBy { it.order }.indexOfFirst { it.id == target.id }
        applyCommand(MoveTasks(m.ids, target.listId, target.parentId, if (m.where == "before") place else place + 1))
    }

    fun setDeadline(change: DeadlineChange) {
        val before = tasks.toMap()
        series.setDeadline(task(change.id), change)
        settle(before)
    }

    fun catchUp(request: CatchUp): CaughtUp {
        val before = tasks.toMap()
        val result = CatchUpPlan(state, env, request, now, ::task).move()
        settle(before)
        return result
    }

    /** Copies keep exactly the reminders their template shows, so they settle like [ApplyTemplate]. */
    fun <T> templates(block: (TemplateEditor) -> T): T {
        val before = tasks.toMap()
        val result = block(TemplateEditor(state, env, unlocked, this))
        settle(before, ApplyTemplate(""))
        return result
    }

    fun applyCommand(c: Command): String? {
        val alertBefore = tasks.toMap()
        var result: String? = null
        when (c) {
            is CreateTask -> result = create(c)
            is EditTask -> changeTask(c)
            is MoveTasks -> move(c)
            is CompleteTasks -> series.complete(c, roots(c.ids, Tree(tasks)))
            is ScheduleBlocks -> c.ids.map(::task).forEach {
                val block = series.block(it, c.block.copy(id = freshId()))
                tasks[it.id] = it.moveBlocks(it.blocks + block, now)
            }
            is EditBlock -> series.block(task(c.id), c.block.id, c.block, c.occurrenceId, c.scope)
            is DeleteBlock -> series.block(task(c.id), c.blockId, null, c.occurrenceId, c.scope)
            is SetRepeat -> series.setRule(task(c.id), c)
            is PauseSeries -> series.pause(task(c.id), c.paused)
            is EditOccurrence -> series.edit(task(c.id), c)
            is SaveRange -> {
                c.listId?.let { list(it) }
                val id = c.id ?: freshId()
                val saved = SavedRange(id, c.name.trim(), c.start, c.end, c.rollingDays, c.listId, c.tag,
                    c.order ?: state.ranges[id]?.order ?: state.ranges.size)
                saved.dates(env.today())
                state.ranges[id] = saved
                result = id
            }
            is DeleteRange -> {
                val range = requireNotNull(state.ranges[c.id])
                if (lists[range.listId]?.isPrivate == true) requireUnlocked()
                state.ranges.remove(c.id)
            }
            is EditMemory, is DismissSuggestion, is ForgetMemory -> {
                state.editMemory(c, env)
                if (c is ForgetMemory) purged.add("memory:" + c.id)
            }
            is ForgetAll -> {
                state.memory.clear()
                state.presets.clear()
                state.forgotten.clear()
                purged.add("memory:")
            }
            is ScheduleTasks -> c.ids.map(::task).forEach { series.moveDeadline(it, series.deadline(it, c.deadline)) }
            is TagTasks -> c.ids.map(::task).forEach { tasks[it.id] = it.copy(tags = (it.tags + c.tags).clean()) }
            is DeleteTasks -> deleteTasks(c.ids)
            is CreateList -> {
                if (c.isPrivate) requireUnlocked()
                val id = freshId()
                lists[id] = TaskList(id, c.name.trim(), c.color, c.icon, c.isPrivate, order = lists.size)
                result = id
            }
            is EditList -> editList(c)
            is DeleteList -> deleteList(c.id)
            is SaveTracker, is DeleteTracker, is LogEntry, is DeleteEntry, is LinkTracker, is ExcuseDays,
            is RemoveExcuse, is ImportHealth -> result = tracking.apply(c)
            is Restore -> {
                val tree = Tree(tasks)
                (listOf(c.id) + c.moreIds).distinct()
                    .sortedBy { if (it in lists) -1 else tree.ancestors(it).count() }.forEach(::restore)
            }
            is DeleteNow -> (listOf(c.id) + c.moreIds).distinct().sortedBy { it in lists }.forEach(::purge)
            is DeleteAll -> {
                state.trackingTrash().forEach(::purge)
                tasks.values.filter { it.trashRoot }.map { it.id }.forEach(::purge)
                lists.values.filter { it.deletedAt != null }.map { it.id }.forEach(::purge)
            }
            is SaveTemplate -> result = saveTemplate(c)
            is ApplyTemplate -> result = applyTemplate(c)
            is RenameTemplate -> state.templates[c.id] = template(c.id).copy(name = c.name.trim())
            is DeleteTemplate -> state.templates.remove(template(c.id).id)
            is SavePreset -> result = savePreset(c)
            is RenameTag -> replaceTag(c.name, c.newName)
            is DeleteTag -> replaceTag(c.name, null)
            is AddDependency -> link(c.from, c.to)
            is RemoveDependency -> {
                task(c.from); task(c.to)
                require(edges.remove(c.from + "/" + c.to) != null) { "Unknown dependency" }
            }
            is Settings -> state.preferences = state.preferences.let {
                it.copy(appearance = c.appearance ?: it.appearance, firstWeekday = c.firstWeekday ?: it.firstWeekday,
                    timeFormat = c.timeFormat ?: it.timeFormat, lockDelay = c.lockDelay ?: it.lockDelay,
                    pauseLearning = c.pauseLearning ?: it.pauseLearning).setCapacity(c.capacity)
            }
            is SaveAlert -> state.setAlert(task(c.id), c.alert)
            is DeleteAlert -> state.deleteAlert(task(c.id), c.alertId)
            is SetReady -> state.setReady(task(c.id), c.enabled)
            is SetAlertDefaults -> state.preferences = state.preferences.copy(alertDefaults = c.validated())
            Undo, Redo -> error("Handled by journal")
        }
        settle(alertBefore, c, if (c is CreateTask && c.alerts != null) mapOf(result!! to c.alerts!!) else emptyMap())
        when (c) {
            is CreateTask -> captured(requireNotNull(result), c.suggestionId)
            is LinkTracker -> state.learn(task(c.taskId), null, env, true)
            is EditTask -> state.learn(task(c.id), null, env, true)
            is SaveAlert -> state.learn(task(c.id), null, env, true)
            is DeleteAlert -> state.learn(task(c.id), null, env, true)
            is ScheduleBlocks -> c.ids.forEach { state.learn(task(it), null, env, true) }
            is MoveTasks -> c.ids.forEach { state.learn(task(it), null, env, true) }
            is SetRepeat -> state.learn(task(c.id), null, env, true)
            is AddDependency -> state.learn(task(c.to), null, env, true)
            else -> Unit
        }
        tracking.finish()
        return result
    }
}
