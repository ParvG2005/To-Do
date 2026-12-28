package daylight.store

import daylight.core.*
import kotlinx.datetime.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** The last copy made from a template. */
@Serializable internal data class TemplateAdded(val taskId: String, val at: Long)

private const val MINE = "My templates"

@OptIn(ExperimentalUuidApi::class)
private fun newId() = Uuid.random().toString()

/** Only what a template keeps of a task: no progress, history or bin. */
private fun Task.asStep() = Task(id, title.trim(), notes, links.clean(), tags.clean(), priority, listId, parentId, order, deadline,
    blocks = blocks, repeatRule = repeatRule?.copy(pauses = emptyList()), alerts = alerts, readyToStart = alerts.any { it.kind == "ready-to-start" })

private fun String.day() = LocalDate.parse(this)

private val Template.dates: List<LocalDate> get() = tasks.flatMap { t ->
    listOfNotNull(t.deadline?.date, t.repeatRule?.startDate, t.repeatRule?.until).map { it.day() } +
        t.blocks.flatMap { listOf(it.date.day(), it.date.day().shift(it.days - 1)) }
}
/** The day a chosen start stands for. A template can begin with a few days before its first dated step. */
private val Template.firstDay: LocalDate get() = (dates + anchor.day()).min()
/** The day a chosen deadline stands for. */
private val Template.lastDay: LocalDate get() = tasks.first().deadline?.date?.day() ?: (dates + anchor.day()).max()
/** The step whose dates this one follows: the repeating task it belongs to, or itself. */
private fun Map<String, Task>.dated(id: String): Task =
    generateSequence(get(id)) { get(it.parentId) }.firstOrNull { it.repeatRule != null } ?: getValue(id)
/** Written back from a deadline, so that is the date to ask for. */
private val Template.byDeadline: Boolean get() = tasks.first().deadline?.date == anchor && firstDay < anchor.day()

/** Lists, previews, adds and edits templates. A customised built-in is saved under the built-in's own id. */
internal class TemplateEditor(private val state: State, private val env: Environment, private val unlocked: Boolean,
                              private val editor: Editor) {
    private val zone = env.zone()
    private val now = env.now().toEpochMilliseconds()

    private fun private(t: Template) = t.privateListId != null || t.tasks.any { state.lists[it.listId]?.isPrivate == true }

    fun open(id: String): Template {
        val template = requireNotNull(state.templates[id] ?: TemplateLibrary.find(id)?.template) { "That template no longer exists." }
        if (private(template)) editor.requireUnlocked()
        return template
    }

    /** When it was last added, while that copy exists and may be seen. */
    private fun addedAt(id: String): Long? = state.templatesAdded[id]?.takeIf { added ->
        state.tasks[added.taskId]?.let { it.deletedAt == null && (unlocked || state.lists[it.listId]?.isPrivate != true) } == true
    }?.at

    fun entry(t: Template): TemplateEntry {
        val original = TemplateLibrary.find(t.id)
        val dates = t.dates
        val days = when {
            t.tasks.first().deadline != null -> t.firstDay.daysUntil(t.lastDay) + 1
            dates.isEmpty() || t.tasks.any { it.repeatRule != null && it.repeatRule!!.until == null } -> 0
            else -> dates.min().daysUntil(dates.max()) + 1
        }
        return TemplateEntry(t.id, t.name, original?.category ?: MINE, t.summary.orEmpty(), t.icon ?: "list.bullet", t.tracker, t.tasks.size,
            days, original != null, original != null && t.id in state.templates,
            original != null && (t.version ?: 0) < original.template.version!!, t.byDeadline, private(t), addedAt(t.id))
    }

    fun shelf(query: String, category: String?): TemplateShelf {
        val mine = state.templates.values.filter { TemplateLibrary.find(it.id) == null && (unlocked || !private(it)) }
            .sortedBy { it.name.lowercase() }.map { MINE to it }
        val builtIn = TemplateLibrary.all.map { it.category to (state.templates[it.template.id] ?: it.template) }
            .filter { unlocked || !private(it.second) }
        val wanted = words(query)
        val found = (mine + builtIn).filter { (place, t) ->
            (category == null || place == category) && (wanted.isEmpty() || t.answers(wanted, place))
        }
        // A match on the name comes before one inside the steps.
        val ranked = if (wanted.isEmpty()) found else found.sortedBy { (_, t) -> if (words(t.name).matches(wanted)) 0 else 1 }
        val categories = (if (mine.isEmpty()) emptyList() else listOf(TemplateCategory(MINE, "person.crop.circle"))) + TemplateLibrary.categories
        return TemplateShelf(categories, ranked.map { entry(it.second) })
    }

    private fun words(text: String) = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    private fun List<String>.matches(wanted: List<String>) = wanted.all { w -> any { it.startsWith(w) } }
    private fun Template.answers(wanted: List<String>, category: String) =
        words((listOf(name, summary.orEmpty(), category) + tasks.map { it.title }).joinToString(" ")).matches(wanted)

    // Adding

    /** A template's own Private list is where its work goes unless another list was chosen, never the Inbox. */
    private fun home(t: Template, chosen: String?): String? {
        val list = chosen ?: t.privateListId ?: return null
        if (chosen == null) require(state.lists[list]?.let { it.deletedAt == null && !it.archived } == true) { "Choose a list for this Private template." }
        editor.list(list)
        return list
    }

    private fun shift(t: Template, use: TemplateUse): Int {
        require(use.start == null || use.deadline == null) { "Choose a start date or a deadline, not both." }
        return if (use.deadline != null) t.lastDay.daysUntil(use.deadline!!.day()) else t.firstDay.daysUntil(use.start?.day() ?: env.today())
    }

    /** Every step as it would be added, by its id in the template. */
    private fun copies(t: Template, days: Int, root: String, listId: String?): Map<String, Task> {
        val ids = t.tasks.associate { it.id to newId() } + (t.tasks.first().id to root)
        val byId = t.tasks.associateBy { it.id }
        val copies = t.tasks.associate { step ->
            // A repeat with its own time zone keeps it. Everything else happens where the person is now.
            val place = step.repeatRule?.zone?.let(TimeZone::of) ?: zone
            step.id to step.asStep().copy(id = ids.getValue(step.id), listId = listId, parentId = ids[step.parentId], createdAt = now,
                deadline = step.deadline?.let { Deadline(it.date.day().shift(days).toString(), it.time).validStart(place) },
                blocks = step.blocks.map { it.shifted(days, place).copy(id = newId()) },
                repeatRule = step.repeatRule?.let { rule -> rule.copy(startDate = rule.startDate.day().shift(days).toString(),
                    until = rule.until?.day()?.shift(days)?.toString(), pauses = emptyList()) }).copyAlertIds(step, days, place)
        }
        // A step of a repeating task can be reminded by that task's block.
        return copies.mapValues { (id, copy) ->
            val owner = byId.dated(id)
            if (owner.id == id) copy else copy.copy(alerts = copy.alerts.mapIndexed { i, alert ->
                val block = byId.getValue(id).alerts[i].blockId ?: return@mapIndexed alert
                alert.copy(blockId = copies.getValue(owner.id).blocks.getOrNull(owner.blocks.indexOfFirst { it.id == block })?.id)
            })
        }
    }

    /** The ids of the ticked steps. Unticking a step takes everything under it along. */
    private fun kept(t: Template, skip: List<String>): Set<String> {
        val tree = Tree(t.tasks.associateBy { it.id })
        val gone = skip.toSet()
        require(t.tasks.first().id !in gone) { "Choose at least one step." }
        return t.tasks.map { it.id }.filterTo(mutableSetOf()) { id -> id !in gone && tree.ancestors(id).none { it in gone } }
    }

    private fun place(t: Template, copies: Map<String, Task>, kept: Set<String>) {
        for ((id, task) in copies) if (id in kept) {
            if (task.parentId == null) editor.insert(listOf(task), null, task.listId, null) else state.tasks[task.id] = task
        }
        for (link in t.dependencies) if (link.from in kept && link.to in kept) {
            val edge = Dependency(copies.getValue(link.from).id, copies.getValue(link.to).id, now)
            state.edges[edge.from + "/" + edge.to] = edge
        }
    }

    @OptIn(ExperimentalUuidApi::class)
    fun add(use: TemplateUse): String {
        val template = open(use.id)
        val listId = home(template, use.listId)
        val key = Uuid.parse(requireNotNull(use.key) { "Open the template again and try once more." }).toString()
        // The preview's key becomes the new task's id, so the second tap of a double tap finds the first copy.
        if (state.tasks[key]?.deletedAt == null && key in state.tasks) return key
        addedAt(template.id)?.takeIf { !use.again }?.let { at ->
            val day = Instant.fromEpochMilliseconds(at).toLocalDateTime(zone).date
            val month = day.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }
            throw Refused("Already added on ${day.dayOfMonth} $month. Add another copy?", mapOf("addedAt" to JsonPrimitive(at)))
        }
        val root = if (key in state.tasks) newId() else key
        place(template, copies(template, shift(template, use), root, listId), kept(template, use.skip))
        state.templates[template.id]?.let { state.templates[it.id] = it.copy(lastUsedAt = now) }
        state.templatesAdded[template.id] = TemplateAdded(root, now)
        return root
    }

    fun preview(use: TemplateUse): TemplatePreview {
        val template = open(use.id)
        val listId = home(template, use.listId)
        val days = shift(template, use)
        val key = newId()
        val copies = copies(template, days, key, listId)
        val kept = kept(template, use.skip)
        val titles = template.tasks.associate { it.id to it.title }
        val links = template.dependencies.groupBy { it.to }
        place(template, copies, kept)
        val overlaps = overlaps(copies.filterKeys { it in kept }.values)
        val series = SeriesEngine(env, state.exceptions)
        val steps = template.tasks.map { step ->
            val copy = copies.getValue(step.id)
            val waits = if (step.id in kept) links[step.id].orEmpty().map { it.from } else emptyList()
            TemplateStep(step.id, step.parentId.takeIf { it in copies }, copy.title, copy.notes, copy.priority, copy.tags, step.id in kept,
                copy.deadline, copy.blocks.zip(step.blocks) { new, old -> new.copy(id = old.id) }, copy.repeatRule, waits.filter { it in kept }, waits.filter { it !in kept }.map(titles::getValue),
                if (step.id in kept) reminders(copy, series) else emptyList(), over(copy), overlaps[copy.id].orEmpty())
        }
        return TemplatePreview(key, template.id, template.name, template.firstDay.shift(days).toString(), template.lastDay.shift(days).toString(),
            template.byDeadline, listId, listId?.let { state.lists.getValue(it).name } ?: "Inbox", addedAt(template.id), steps)
    }

    /** Some of it would be over already: the deadline, all of the work, or the first dates of a repeat. */
    private fun over(t: Task): Boolean = when {
        t.repeatRule != null -> t.repeatRule!!.startDate.day() < env.today()
        t.deadline?.isOverdue(env.now(), zone) == true -> true
        else -> t.blocks.isNotEmpty() && t.blocks.all { it.ends(zone) <= now }
    }

    private fun reminders(t: Task, series: SeriesEngine): List<Long> {
        val date = state.seriesFor(t)?.let { series.due(it).first ?: return emptyList() }
        return t.alerts.filter { it.kind == "normal" }.mapNotNull { alert ->
            alert.trigger(when (alert.anchor) {
                "deadline" -> if (date == null) t.deadline else date.deadline
                "block" -> (date?.blocks ?: t.blocks).find { it.id == alert.blockId }?.start()
                else -> date?.start
            }, zone)
        }.filter { it > now }.sorted()
    }

    /** Existing timed work that the new timed work would sit on, by new task. A repeat without an end is checked for
     * four weeks after the last fixed date. */
    private fun overlaps(added: Collection<Task>): Map<String, List<TemplateOverlap>> {
        val mine = added.mapTo(mutableSetOf()) { it.id }
        val dates = added.flatMap { t -> t.blocks.filter { it.time != null }.map { it.date.day() } + listOfNotNull(t.repeatRule?.until?.day()) }
        if (dates.isEmpty()) return emptyMap()
        val endless = added.any { it.repeatRule != null && it.repeatRule!!.until == null }
        val end = minOf(dates.max().shift(if (endless) 27 else 0), dates.min().shift(366))
        var from = maxOf(dates.min(), env.today())
        val planner = state.planner(env)
        val found = mutableMapOf<String, MutableMap<String, TemplateOverlap>>()
        while (from <= end) {
            val to = minOf(end, from.shift(91))
            for (day in planner.plan(from, to, null, null, unlocked).days) {
                val (new, old) = day.events.filter { !it.done && it.segmentStart != null }.partition { it.taskId in mine }
                for (work in new) for (other in old.filter { it.segmentStart!! < work.segmentEnd!! && work.segmentStart!! < it.segmentEnd!! }
                    .distinctBy { it.taskId }) {
                    val seen = found.getOrPut(work.taskId) { linkedMapOf() }
                    val title = if (other.locked) "Private task" else state.tasks.getValue(other.taskId).title
                    seen[other.taskId] = seen[other.taskId]?.let { it.copy(times = it.times + 1) }
                        ?: TemplateOverlap(title, other.taskId.takeIf { !other.locked }, other.start, 1)
                }
            }
            from = to.shift(1)
        }
        return found.mapValues { it.value.values.toList() }
    }

    // Editing

    /** Puts a template in order and proves that it can be added, so a saved template never fails later. */
    private fun tidy(t: Template): Template {
        require(t.name.isNotBlank()) { "Enter a name" }
        require(t.tasks.isNotEmpty()) { "Add at least one step." }
        require(t.tasks.all { it.title.isNotBlank() }) { "Every step needs a name." }
        val places = mutableMapOf<String?, Int>()
        val draft = t.tasks.mapIndexed { i, step ->
            val parent = if (i == 0) null else step.parentId
            val blocks = step.blocks.map { if (it.id.isBlank()) it.copy(id = newId()) else it }
            val alerts = step.alerts.map { it.copy(id = it.id.ifBlank { newId() },
                blockId = if (it.anchor == "block") it.blockId ?: blocks.firstOrNull()?.id else it.blockId) }
            val order = places[parent] ?: 0
            places[parent] = order + 1
            step.copy(parentId = parent, order = order, blocks = blocks, alerts = alerts).asStep()
        }
        val plan = draft.associateBy { it.id }
        require(plan.size == draft.size && draft.drop(1).all { it.parentId in plan })
        validateForest(plan, emptyList())
        // A reminder goes with the date it was counted from.
        val steps = draft.map { step ->
            val dated = plan.dated(step.id)
            step.copy(alerts = step.alerts.filter { alert -> when (alert.anchor) {
                "block" -> dated.blocks.any { it.id == alert.blockId }
                "deadline" -> dated.deadline != null
                "occurrence" -> dated.repeatRule != null
                else -> true
            } })
        }
        val byId = steps.associateBy { it.id }
        steps.forEach { checkTask(it, zone) }
        val tree = Tree(byId)
        val links = mutableListOf<Dependency>()
        for (link in t.dependencies.distinctBy { it.from to it.to }) if (link.from in byId && link.to in byId) {
            tree.checkDependency(link.from, link.to, links)
            links += link
        }
        val tidied = t.copy(name = t.name.trim(), tasks = steps, dependencies = links, anchor = t.anchor.day().toString())
        val trial = Editor(State(emptyMap()), env, true)
        trial.templates { it.place(tidied, copies(tidied, 0, newId(), null), byId.keys) }
        return tidied
    }

    private fun keep(t: Template): String {
        val tidied = tidy(t)
        val original = TemplateLibrary.find(t.id)?.template
        // Nothing left of the person's changes: go back to the original, so updates reach it again.
        if (original != null && tidied.copy(lastUsedAt = null) == original) state.templates.remove(t.id) else state.templates[t.id] = tidied
        return t.id
    }

    fun save(wanted: Template): String {
        val old = if (wanted.id.isEmpty()) null else open(wanted.id)
        val owner = old?.privateListId ?: wanted.privateListId ?: wanted.tasks.firstNotNullOfOrNull { t -> t.listId?.takeIf { state.lists[it]?.isPrivate == true } }
        if (owner != null) editor.requireUnlocked()
        return keep(wanted.copy(id = old?.id ?: newId(), privateListId = owner, version = old?.version, lastUsedAt = old?.lastUsedAt))
    }

    fun rename(id: String, name: String): String = keep(open(id).copy(name = name))

    fun duplicate(id: String): String = open(id).let { keep(it.copy(id = newId(), name = "${it.name} copy", version = null, lastUsedAt = null)) }

    fun delete(id: String): String {
        open(id)
        require(TemplateLibrary.find(id) == null) { "Built-in templates can’t be deleted. Reset it instead." }
        state.templates.remove(id)
        state.templatesAdded.remove(id)
        return id
    }

    fun reset(id: String): String {
        open(id)
        require(TemplateLibrary.find(id) != null) { "Only built-in templates can be reset." }
        state.templates.remove(id)
        return id
    }

    fun fromTask(id: String, name: String?): String {
        val root = editor.task(id)
        return create(name ?: root.title, Tree(state.tasks).branch(id), root.listId)
    }

    fun fromList(id: String, name: String?): String {
        val list = editor.list(id)
        val tree = Tree(state.tasks)
        val roots = state.tasks.values.filter { it.listId == id && it.parentId == null && it.deletedAt == null }.sortedBy { it.order }
        require(roots.isNotEmpty()) { "Add a task to that list first." }
        val main = Task(newId(), list.name, listId = id)
        return create(name ?: list.name, listOf(main) + roots.flatMap { root ->
            tree.branch(root.id).map { if (it.id == root.id) it.copy(parentId = main.id) else it }
        }, id)
    }

    private fun create(name: String, tasks: List<Task>, listId: String?): String {
        val ids = tasks.mapTo(mutableSetOf()) { it.id }
        val draft = Template(newId(), name, tasks, state.edges.values.filter { it.from in ids && it.to in ids }, env.today().toString(),
            listId?.takeIf { state.lists[it]?.isPrivate == true })
        // A main task with a deadline is counted back from it; anything else starts at its first date.
        val anchor = tasks.first().deadline?.date?.day() ?: draft.dates.minOrNull() ?: env.today()
        return keep(draft.copy(anchor = anchor.toString()))
    }
}
