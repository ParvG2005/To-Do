package com.parvg.daylight

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.parvg.daylight.track.TrackChip
import daylight.core.*
import daylight.store.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.time.Instant
import java.time.format.DateTimeFormatter

// The template library. It reads and saves through TemplateStore.kt; the older template commands belong to the assistant.

/** The shared library names its symbols as on iPhone. */
private val symbols: Map<String, ImageVector> = with(Icons.Rounded) { mapOf(
    // Categories
    "graduationcap" to School, "bed.double" to Bed, "briefcase" to WorkOutline, "indianrupeesign.circle" to CurrencyRupee,
    "house" to Home, "lightbulb" to Lightbulb, "figure.run" to Icons.AutoMirrored.Rounded.DirectionsRun, "airplane" to Flight,
    "gift" to CardGiftcard, "person.2" to Group, "folder" to Folder, "chart.bar" to BarChart, "person.crop.circle" to AccountCircle,
    // Templates
    "list.bullet" to Icons.AutoMirrored.Rounded.FormatListBulleted, "calendar" to CalendarMonth, "calendar.badge.clock" to Icons.AutoMirrored.Rounded.EventNote,
    "book" to Icons.AutoMirrored.Rounded.MenuBook, "book.closed" to AutoStories, "doc.text" to Icons.AutoMirrored.Rounded.Article,
    "doc.plaintext" to Description, "sparkles" to CleaningServices, "washer" to LocalLaundryService, "banknote" to Payments,
    "takeoutbag.and.cup.and.straw" to TakeoutDining, "shippingbox" to Inventory2, "shippingbox.fill" to Warehouse,
    "person.badge.plus" to PersonAdd, "phone" to Phone, "creditcard" to CreditCard, "repeat" to Autorenew, "cart" to ShoppingCart,
    "wrench.and.screwdriver" to Build, "backpack" to Backpack, "stethoscope" to MedicalServices, "box.truck" to LocalShipping,
    "person.text.rectangle" to Icons.Rounded.Badge, "car" to DirectionsCar, "checkmark.seal" to Verified, "dumbbell" to FitnessCenter,
    "fork.knife" to Restaurant, "leaf" to Spa, "suitcase" to Luggage, "map" to Map, "heart" to FavoriteBorder, "party.popper" to Celebration
) }
internal fun templateSymbol(name: String): ImageVector? = symbols[name]
internal val TemplateEntry.symbol get() = templateSymbol(icon) ?: Icons.AutoMirrored.Rounded.FormatListBulleted

private const val MINE = "My templates"
/** The steps under the main task. The library counts the main task too. */
internal fun stepCount(tasks: Int) = (tasks - 1).let { if (it == 1) "1 step" else "$it steps" }
internal fun dayMonth(at: Long, model: Planner): String =
    Instant.ofEpochMilli(at).atZone(model.now.zone).format(DateTimeFormatter.ofPattern("d MMM"))
private fun TemplateEntry.facts(model: Planner, place: Boolean) = listOfNotNull(
    category.takeIf { place }, stepCount(steps), if (days == 1) "1 day" else "$days days".takeIf { days > 1 },
    addedAt?.let { "Added ${dayMonth(it, model)}" }).joinToString(" · ")

internal fun Planner.templateShelf(query: String, category: String?): TemplateShelf = codec.decodeFromString(store.templateLibrary(query, category))
/** Whether the template belongs to Private. One that can't be read counts as Private. */
internal fun Planner.templateIsPrivate(id: String): Boolean = runCatching {
    codec.parseToJsonElement(store.readTemplate(id)).jsonObject.getValue("entry").jsonObject.getValue("isPrivate").jsonPrimitive.boolean
}.getOrDefault(true)

internal fun Planner.taskToTemplate(id: String, name: String? = null) = save("Template saved") { it.templateFromTask(id, name) }
internal fun Planner.listToTemplate(id: String) = save("Template saved") { it.templateFromList(id, null) }

/** What can be done with a template besides adding it. [gone] runs after it was deleted. */
internal fun templateOptions(model: Planner, entry: TemplateEntry, rename: () -> Unit, gone: () -> Unit = {}) = buildList<Pair<String, () -> Unit>> {
    add("Edit" to { model.open("editTemplate/" + entry.id) })
    add("Rename" to rename)
    add("Duplicate" to { model.save("“${entry.name} copy” is in $MINE") { it.duplicateTemplate(entry.id) }; Unit })
    if (entry.customised) add("Reset to original" to { model.save("Template reset") { it.resetTemplate(entry.id) }; Unit })
    if (!entry.builtIn) add("Delete" to { if (model.save("Template deleted") { it.deleteTemplate(entry.id) }) gone() })
}
@Composable internal fun TemplateNamePrompt(model: Planner, entry: TemplateEntry, close: () -> Unit) =
    Prompt("Rename template", entry.name, "Rename", close = close) { name -> model.save("Template renamed") { it.renameTemplate(entry.id, name) } }

@Composable internal fun ChangedMark() = Fact(Icons.Rounded.Edit, "Changed by you", colors.primary)

@Composable internal fun TemplatesScreen(model: Planner, provided: TemplateShelf? = null) {
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<TemplateEntry?>(null) }
    OnRelock(model) { query = ""; picking = null; renaming = null }
    val shelf by produceState(provided, query, category, model.state) {
        if (provided == null) value = withContext(Dispatchers.Default) { model.templateShelf(query, category) }
    }
    val scroll = rememberLazyListState()
    // The last template of one's own can go while its category is open.
    LaunchedEffect(shelf) { if (shelf?.categories?.none { it.name == category } == true) category = null }
    fun narrow(change: () -> Unit) { change(); scroll.requestScrollToItem(0) }
    Column(Modifier.fillMaxSize()) {
        Header("Templates", model::back) { NewTemplate { if (it == "empty") model.open("editTemplate/$NEW_TEMPLATE") else picking = it } }
        OutlinedTextField(query, { narrow { query = it } }, Modifier.fillMaxWidth().padding(horizontal = 20.dp), singleLine = true, shape = CircleShape,
            placeholder = { Text("Search templates", maxLines = 1) }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) Action(Icons.Rounded.Close, "Clear search") { narrow { query = "" } } })
        val library = shelf ?: return@Column
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TrackChip("All", category == null) { narrow { category = null } }
            for ((name) in library.categories) TrackChip(name, category == name) { narrow { category = name.takeIf { it != category } } }
        }
        // A shelf that was read before Private locked is replaced a moment later; its Private rows go at once.
        val shown = library.templates.filter { !it.isPrivate || model.state.unlocked }
        val searching = query.isNotBlank()
        LazyColumn(Modifier.fillMaxSize(), scroll, PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
            // The best match comes first in a search, so those rows are not split up and name their category instead.
            val groups = if (searching) listOf(null to shown) else shown.groupBy { it.category }.toList()
            for ((title, entries) in groups) {
                if (title != null) item("section/$title", "section") { Section(title, entries.size.toString()) }
                else item("results", "section") { Section(if (entries.size == 1) "1 result" else "${entries.size} results") }
                itemsIndexed(entries, { _, it -> it.id }, { _, _ -> "template" }) { i, entry ->
                    PanelRow(i, entries.size) { LibraryRow(model, entry, searching) { renaming = entry } }
                }
            }
            if (shown.isEmpty()) item("none") {
                Text("No templates match “${query.trim()}”", Modifier.padding(vertical = 8.dp), style = type.bodyLarge, color = colors.secondary)
            }
            if (!model.state.unlocked && model.lists.any { it.isPrivate }) item("private") {
                TextButton({ model.unlock() }, Modifier.padding(top = 8.dp)) { Text("Unlock private templates") }
            }
        }
    }
    renaming?.let { TemplateNamePrompt(model, it) { renaming = null } }
    picking?.let { SourcePicker(model, it == "list") { picking = null } }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun LibraryRow(model: Planner, entry: TemplateEntry, place: Boolean, rename: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().combinedClickable(onClickLabel = "Preview", onLongClickLabel = "Template options", onLongClick = { menu = true }) {
            model.open("template/" + entry.id)
        }.heightIn(min = 60.dp).padding(horizontal = 14.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(entry.symbol, null, Modifier.iconSize(22.dp), tint = colors.secondary)
            Column(Modifier.weight(1f)) {
                Text(entry.name, style = type.titleMedium)
                Text(entry.facts(model, place), style = type.bodySmall, color = colors.secondary)
                if (entry.customised) ChangedMark()
            }
            if (entry.isPrivate) Icon(Icons.Rounded.Lock, "Private", Modifier.iconSize(18.dp), tint = colors.secondary)
            Icon(Icons.Rounded.ChevronRight, null, Modifier.iconSize(18.dp), tint = colors.secondary)
        }
        DropdownMenu(menu, { menu = false }, containerColor = colors.surface) {
            templateOptions(model, entry, rename).forEach { (label, run) -> DropdownMenuItem({ Text(label) }, { menu = false; run() }) }
        }
    }
}

/** A new template, empty or from something that exists. [pick] gets "task", "list" or "empty". */
@Composable private fun NewTemplate(pick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Action(Icons.Rounded.Add, "New template") { open = true }
        DropdownMenu(open, { open = false }, containerColor = colors.surface) {
            listOf("task" to "From a task", "list" to "From a list", "empty" to "Start empty").forEach { (kind, label) ->
                DropdownMenuItem({ Text(label) }, { open = false; pick(kind) })
            }
        }
    }
}

@Composable private fun SourcePicker(model: Planner, lists: Boolean, close: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val found = remember(model.state, lists, query) {
        fun open(listId: String?) = listId == null || model.state.unlocked || model.folder(listId)?.isPrivate == false
        val all = if (lists) model.lists.filter { open(it.id) }.map { Triple(it.id, it.name, "") }
            else model.visible.filter { it.parentId == null && open(it.listId) }.sortedByDescending { it.createdAt }
                .map { Triple(it.id, it.title, model.folder(it.listId)?.name ?: "Inbox") }
        all.filter { it.second.contains(query.trim(), true) }
    }
    AlertDialog(close, title = { Text(if (lists) "Save a list as a template" else "Save a task as a template") }, text = {
        Column {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text(if (lists) "Search lists" else "Search tasks") }, singleLine = true)
            if (found.isEmpty()) Text(when { query.isNotBlank() -> "Nothing matches"; lists -> "No lists yet"; else -> "No tasks yet" },
                Modifier.padding(vertical = 14.dp), color = colors.secondary)
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(found, key = { it.first }) { (id, name, place) ->
                    Line(name, place) { if (if (lists) model.listToTemplate(id) else model.taskToTemplate(id)) close() }
                }
            }
        }
    }, confirmButton = { TextButton(close) { Text("Cancel") } })
}
