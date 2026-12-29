@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.parvg.daylight

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import daylight.core.*
import daylight.store.*
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import com.parvg.daylight.track.weekStart
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

// ---- What the store answers

private inline fun <reified T> DaylightStore.part(answer: String, name: String): T =
    codec.decodeFromJsonElement(codec.parseToJsonElement(answer).jsonObject.getValue(name))
internal fun DaylightStore.found(filter: SearchFilter): SearchResults = part(search(codec.encodeToString(filter)), "results")
internal fun DaylightStore.recentItems(): List<RecentView> = part(recentSearches(), "recent")

/** One change with one Undo, however many tasks there are. */
internal fun Planner.setPriority(ids: List<String>, priority: String) =
    save(if (ids.size == 1) "1 task changed" else "${ids.size} tasks changed") { it.editTasks(codec.encodeToString(TaskEdits(ids, priority))) }
internal fun Planner.setLength(id: String, minutes: Int?) =
    save(if (minutes == null) "Length removed" else "Length set to ${duration(minutes)}") { it.setEstimate(id, minutes) }

// One search at a time, so quick typing never fills the processor with answers nobody waits for.
@OptIn(ExperimentalCoroutinesApi::class) private val lane = Dispatchers.Default.limitedParallelism(1)

/** What [filter] finds. It is worked out away from the main thread, and the last answer stays until the next one is
 * there. A search that a newer one has replaced says nothing. A lock or unlock starts with nothing. */
@Composable internal fun Planner.found(place: String, filter: SearchFilter): SearchResults? {
    val unlocked = state.unlocked
    val minute = now.toEpochSecond() / 60
    return key(unlocked) {
        var answer by remember { mutableStateOf(book.last<Pair<SearchFilter, SearchResults>>(place, unlocked)?.takeIf { it.first == filter }) }
        LaunchedEffect(filter, revision, minute) {
            if (filter.isEmpty) { answer = null; return@LaunchedEffect }
            if (answer != null) delay(60)
            val found = filter to withContext(lane) { finder(filter) }
            answer = found
            if (unlocked == state.unlocked) book.put(place, unlocked, revision, found)
        }
        answer?.second?.takeIf { !filter.isEmpty }
    }
}

// ---- Words

private val statuses = listOf("open" to "Open", "done" to "Done", "blocked" to "Blocked", "ready" to "Ready", "overdue" to "Overdue", "unplanned" to "Unplanned")
private val priorities = listOf("high" to "High", "medium" to "Medium", "low" to "Low", "none" to "None")
private fun Int.nextDays() = if (this == 1) "Today" else "Next $this days"
private fun SearchFilter.dates(): String? = when {
    days != null -> days!!.nextDays()
    start != null && end != null -> span(start!!, end!!)
    start != null -> "From " + LocalDate.parse(start).let { it.dayOfMonth.toString() + " " + it.month.name.take(3).lowercase().replaceFirstChar(Char::uppercase) }
    end != null -> "Until " + LocalDate.parse(end).let { it.dayOfMonth.toString() + " " + it.month.name.take(3).lowercase().replaceFirstChar(Char::uppercase) }
    else -> null
}
private fun SearchFilter.length(): String? = when {
    minutes != null -> duration(minutes!!) + " available"
    estimated == true -> "Length is set"
    estimated == false -> "No length yet"
    else -> null
}
private fun Planner.listName(id: String?) = if (id == null || id == SearchFilter.INBOX) "Inbox" else folder(id)?.name ?: "Private list"
/** The filter in one line: "“mock” · High priority · Next 7 days". */
internal fun Planner.words(filter: SearchFilter): String = listOfNotNull(
    filter.query.takeIf(String::isNotBlank)?.let { "“${it.trim()}”" }, statuses.find { it.first == filter.status }?.second,
    filter.listId?.let(::listName), filter.tag?.let { "#$it" }, filter.dates(),
    filter.priority?.let { p -> if (p == "none") "No priority" else p.replaceFirstChar(Char::uppercase) + " priority" }, filter.length()).joinToString(" · ")

internal fun words(query: String) = folded(query).split(' ').filter(String::isNotEmpty)
/** Where the first of [words] is in this text, as it is written. */
private fun String.at(words: List<String>): Int = folded(this).let { plain -> if (plain.length != length) -1 else words.map(plain::indexOf).filter { it >= 0 }.minOrNull() ?: -1 }
/** The part of a long text around the first word that was found. */
internal fun excerpt(text: String, words: List<String>): String? {
    val line = text.replace('\n', ' ')
    val at = line.at(words).takeIf { it >= 0 } ?: return null
    val from = if (at <= 40) 0 else line.indexOf(' ', at - 40).takeIf { it in 0 until at }?.plus(1) ?: at
    return (if (from > 0) "…" else "") + line.substring(from)
}
/** The places of every one of [words] in [text]. */
internal fun marks(text: String, words: List<String>): List<IntRange> = folded(text).let { plain ->
    if (plain.length != text.length) emptyList() else words.flatMap { word -> Regex(Regex.escape(word)).findAll(plain).map { it.range }.toList() } }

// ---- Filters

@Composable private fun FilterChoice(label: String, chosen: String?, options: List<Pair<String, () -> Unit>>, clear: () -> Unit) {
    var shown by remember { mutableStateOf(false) }
    Box {
        Chip(if (chosen != null) "$chosen ×" else "$label ▾", chosen != null) { if (chosen != null) clear() else shown = true }
        DropdownMenu(shown, { shown = false }, containerColor = colors.surface) {
            if (options.isEmpty()) DropdownMenuItem({ Text("None yet") }, {}, enabled = false)
            options.forEach { (name, choose) -> DropdownMenuItem({ Text(name, Modifier.spoken(name)) }, { shown = false; choose() }) }
        }
    }
}

@Composable private fun Filters(model: Planner, filter: SearchFilter, change: (SearchFilter) -> Unit) {
    var dates by rememberSaveable { mutableStateOf(false) }
    var other by rememberSaveable { mutableStateOf(false) }
    val lists = model.lists.filter { !it.isPrivate || model.state.unlocked }
    val tags = remember(model.state) { model.visible.flatMap { it.tags }.distinct().sorted() }
    Strip {
        FilterChoice("Status", filter.status?.let { s -> "Status: " + statuses.first { it.first == s }.second },
            statuses.map { (id, name) -> name to { change(filter.copy(status = id)) } }) { change(filter.copy(status = null)) }
        FilterChoice("List", filter.listId?.let { "List: " + model.listName(it) },
            (listOf(SearchFilter.INBOX to "Inbox") + lists.map { it.id to it.name }).map { (id, name) -> name to { change(filter.copy(listId = id)) } }) { change(filter.copy(listId = null)) }
        FilterChoice("Tag", filter.tag?.let { "Tag: #$it" }, tags.map { "#$it" to { change(filter.copy(tag = it)) } }) { change(filter.copy(tag = null)) }
        FilterChoice("Date", filter.dates(), listOf(1, 7, 30).map { it.nextDays() to { change(filter.copy(days = it, start = null, end = null)) } } + ("Choose dates…" to { dates = true })) {
            change(filter.copy(days = null, start = null, end = null)) }
        FilterChoice("Priority", filter.priority?.let { p -> "Priority: " + priorities.first { it.first == p }.second },
            priorities.map { (id, name) -> name to { change(filter.copy(priority = id)) } }) { change(filter.copy(priority = null)) }
        fun length(minutes: Int? = null, estimated: Boolean? = null) = change(filter.copy(minutes = minutes, estimated = estimated))
        FilterChoice("Length", filter.length(), listOf(15, 30, 45, 60, 120).map { duration(it) + " available" to { length(it) } } +
            listOf("Other time…" to { other = true }, "Length is set" to { length(estimated = true) }, "No length yet" to { length(estimated = false) })) { length() }
    }
    if (other) MinutesDialog("How much time do you have?", "Show", { other = false }) { change(filter.copy(minutes = it, estimated = null)) }
    if (dates) DatesDialog(model, { dates = false }) { first, last -> change(filter.copy(start = first, end = last, days = null)) }
}

@Composable private fun DatesDialog(model: Planner, close: () -> Unit, pick: (String, String) -> Unit) {
    val picker = rangeState(null, null, model.today, model.weekStart())
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = colors.background) {
            Column(Modifier.safeDrawingPadding()) {
                Header("Filter dates", close) {
                    TextButton({
                        fun date(millis: Long) = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate().toString()
                        picker.selectedStartDateMillis?.let { pick(date(it), date(picker.selectedEndDateMillis ?: it)) }
                        close()
                    }, enabled = picker.selectedStartDateMillis != null) { Text("Apply") }
                }
                DateRangePicker(picker, Modifier.weight(1f), title = null, headline = null)
            }
        }
    }
}

/** Asks for a length: one tap for the usual [choices], or any other number of minutes. */
@Composable internal fun MinutesDialog(title: String, submit: String, close: () -> Unit, choices: List<Int> = emptyList(), clear: Pair<String, () -> Unit>? = null, initial: Int? = null, pick: (Int) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial?.toString().orEmpty()) }
    val minutes = text.toIntOrNull()?.takeIf { it in 1..1440 }
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (choices.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { choices.forEach { n -> Chip(duration(n)) { close(); pick(n) } } }
            NumberField("Minutes", text) { text = it }
            if (text.isNotEmpty() && minutes == null) Text("Enter 1 to 1440 minutes.", style = type.bodySmall, color = colors.error)
        }
    }, confirmButton = { TextButton({ close(); pick(minutes!!) }, enabled = minutes != null) { Text(submit) } },
        dismissButton = {
            clear?.let { (name, run) -> TextButton({ close(); run() }) { Text(name) } }
            TextButton(close) { Text("Cancel") }
        })
}
internal val usualLengths = listOf(15, 30, 45, 60, 90, 120)
@Composable internal fun LengthDialog(model: Planner, task: Task, close: () -> Unit) =
    MinutesDialog("How long will it take?", "Set", close, usualLengths, task.estimateMin?.let { "Remove" to { model.setLength(task.id, null); Unit } }) { model.setLength(task.id, it) }

// ---- Search

private val filterSaver = Saver<SearchFilter, String>({ codec.encodeToString(it) }, { codec.decodeFromString<SearchFilter>(it) })

/** One search over tasks, lists, tags, templates and trackers. With [smart] it changes the filter of that Smart List. */
@Composable fun SearchScreen(model: Planner, smart: SmartListView? = null, provided: SearchResults? = null, start: SearchFilter = smart?.filter ?: SearchFilter(), opened: List<RecentView>? = null) {
    var filter by rememberSaveable(stateSaver = filterSaver) { mutableStateOf(start) }
    OnRelock(model) { filter = filter.copy(query = "", tag = null, listId = filter.listId?.takeIf { it == SearchFilter.INBOX || model.folder(it)?.isPrivate == false }) }
    // Opening Search puts the cursor (and keyboard) in the field once; coming back from a result does not.
    val field = remember { FocusRequester() }
    var focused by rememberSaveable { mutableStateOf(smart != null || !start.isEmpty) }
    LaunchedEffect(Unit) { if (!focused) { focused = true; runCatching { field.requestFocus() } } }
    var naming by rememberSaveable { mutableStateOf(false) }
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    fun change(to: SearchFilter) { filter = to; model.selection = emptySet(); scope.launch { scroll.scrollToItem(0) } }
    val results = provided ?: model.found("search", filter)
    Column(Modifier.fillMaxSize()) {
        if (smart != null) Header("Change filter", model::back, smart.name) {
            TextButton({
                if (model.save("Filter changed") { it.saveSmartList(codec.encodeToString(SmartListInput(smart.id, filter = filter))) }) model.back()
            }, enabled = !filter.isEmpty) { Text("Save") }
        }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(filter.query, { change(filter.copy(query = it)) }, singleLine = true, shape = CircleShape,
                    modifier = Modifier.weight(1f).focusRequester(field),
                    placeholder = { Text("Search tasks and notes", maxLines = 1) },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    trailingIcon = { if (filter.query.isNotEmpty()) Action(Icons.Rounded.Close, "Clear search") { change(filter.copy(query = "")) } })
                if (smart == null) TextButton(model::back) { Text("Cancel") }
            }
            Filters(model, filter, ::change)
        }
        if (filter.isEmpty) Recent(model, opened) { change(SearchFilter(tag = it)) }
        else Results(model, filter, results, scroll, { change(SearchFilter(tag = it)) }, save = if (smart == null) ({ naming = true }) else null) { change(SearchFilter()) }
    }
    if (naming) Prompt("Save as Smart List", close = { naming = false }) { name ->
        model.save("Smart List saved") { it.saveSmartList(codec.encodeToString(SmartListInput(name = name, filter = filter))) }
    }
}

private fun Planner.privateHidden() = if (state.unlocked) 0 else lists.count { it.isPrivate }
@Composable private fun HiddenLists(model: Planner) {
    val hidden = model.privateHidden()
    if (hidden > 0) Line(counted(hidden, "private list") + " hidden", "Unlock", Icons.Rounded.Lock) { model.unlock() }
}

private val kinds = mapOf("task" to Icons.Rounded.TaskAlt, "list" to Icons.Rounded.Folder, "tag" to Icons.Rounded.Tag,
    "template" to Icons.Rounded.ContentCopy, "tracker" to Icons.Rounded.ShowChart)

/** What was opened from here last. */
@Composable private fun Recent(model: Planner, provided: List<RecentView>?, tag: (String) -> Unit) {
    var cleared by remember { mutableIntStateOf(0) }
    val recent = key(model.state.unlocked) { produceState(provided, cleared, model.revision) { value = withContext(Dispatchers.Default) { model.store.recentItems() } }.value } ?: return
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
        if (recent.isEmpty()) item { Text("Find tasks, lists, tags, templates and trackers by their words, or choose a filter.", Modifier.padding(vertical = 12.dp), color = colors.secondary) }
        else {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("Recent", Modifier.weight(1f))
                    TextButton({ model.store.clearRecentSearches(); cleared++ }) { Text("Clear") }
                }
            }
            itemsIndexed(recent, { _, it -> it.kind + it.id }) { i, it ->
                PanelRow(i, recent.size) {
                    Line(if (it.kind == "tag") "#" + it.name else it.name, icon = kinds[it.kind]) { if (it.kind == "tag") tag(it.id) else model.open(it.kind + "/" + it.id) }
                }
            }
        }
        item { HiddenLists(model) }
    }
}

/** What was found, by kind. Tasks keep the order of the answer; those with the same way to them stand under it once. */
@Composable internal fun Results(model: Planner, filter: SearchFilter, results: SearchResults?, scroll: LazyListState, tag: (String) -> Unit, save: (() -> Unit)?, clear: (() -> Unit)?) {
    if (results == null) {
        Text("Searching…", Modifier.padding(horizontal = 20.dp, vertical = 12.dp), style = type.bodySmall, color = colors.secondary)
        return
    }
    var measuring by rememberSaveable { mutableStateOf<String?>(null) }
    val index = remember(model.state) { model.state.tasks.filter { it.deletedAt == null }.associateBy { it.id } }
    fun shown(hits: List<SearchHit>) = hits.mapNotNull { hit -> index[hit.id]?.let { it to hit } }
    val tasks = remember(results, index) { shown(results.tasks) }
    val unknown = remember(results, index) { shown(results.unestimated) }
    val total = tasks.size + unknown.size + results.lists.size + results.tags.size + results.templates.size + results.trackers.size
    fun open(kind: String, id: String) {
        model.store.rememberSearch(codec.encodeToString(RecentItem(kind, id, filter.query.trim())))
        if (kind == "tag") tag(id) else model.open("$kind/$id")
    }
    if (model.selecting) SelectionHeading(model, (tasks + unknown).map { it.first.id })
    LazyColumn(Modifier.fillMaxSize().testTag("results"), scroll, PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        item("total") {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                if (total > 0) Text(counted(total, "result"), Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = type.bodySmall, color = colors.secondary)
                if (total > 0 && save != null) TextButton(save) { Text("Save as Smart List") }
                if (tasks.isNotEmpty() && !model.selecting) TextButton({ model.startSelecting() }) { Text("Select") }
            }
        }
        if (total == 0) item("none") {
            Column(Modifier.padding(vertical = 12.dp)) {
                Text("Nothing found", style = type.titleMedium)
                Text(if (save == null) "Tasks appear here when they fit: ${model.words(filter)}." else "Try fewer words or filters.", style = type.bodyMedium, color = colors.secondary)
                if (clear != null) TextButton(clear, contentPadding = PaddingValues(vertical = 8.dp)) { Text("Clear search") }
                if (save != null && filter != SearchFilter(filter.query)) TextButton(save, contentPadding = PaddingValues(vertical = 8.dp)) { Text("Save as Smart List") }
            }
        }
        fun rows(title: String, found: List<Pair<Task, SearchHit>>, end: (@Composable (Task) -> Unit)? = null) {
            if (found.isEmpty()) return
            item(title) { Section(title, found.size.toString()) }
            itemsIndexed(found, { _, (task, _) -> title + task.id }) { i, (task, hit) ->
                fun way(at: Int) = found.getOrNull(at)?.let { (t, h) -> (listOf(model.listName(t.listId)) + h.parents.mapNotNull { index[it]?.title }).joinToString(" › ") }
                val way = way(i)!!
                if (way != way(i - 1)) Text(way, Modifier.padding(start = 2.dp, top = if (i == 0) 0.dp else 10.dp, bottom = 4.dp).semantics { heading() }, style = type.bodySmall, color = colors.secondary)
                TaskLine(model, BranchRow(task, 0, false), query = filter.query, open = { open("task", task.id) }, end = end?.let { { it(task) } })
            }
        }
        rows(filter.minutes?.let { "Fits in ${duration(it)}" } ?: "Tasks", tasks)
        rows("No length yet", unknown) { task -> Action(Icons.Rounded.HourglassEmpty, "Set the length of ${task.title}") { measuring = task.id } }
        fun lines(title: String, kind: String, found: List<Pair<String, String>>) {
            if (found.isEmpty()) return
            item(title) { Section(title, found.size.toString()) }
            item("$title rows") { Panel { found.forEachIndexed { i, (id, name) ->
                if (i > 0) HorizontalDivider(color = colors.outlineVariant)
                Line(name, icon = kinds[kind]) { open(kind, id) }
            } } }
        }
        lines("Lists", "list", results.lists.map { it to model.listName(it) })
        lines("Tags", "tag", results.tags.map { it to "#$it" })
        lines("Templates", "template", results.templates.map { it.id to it.name })
        lines("Trackers", "tracker", results.trackers.map { id -> id to model.state.tracking?.trackers?.find { it.id == id }?.name.orEmpty() })
        item("hidden") { HiddenLists(model) }
    }
    index[measuring]?.let { task -> LengthDialog(model, task) { measuring = null } }
}
