package com.parvg.daylight

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import daylight.core.*
import daylight.store.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.math.abs

internal fun DaylightStore.smartListViews(): List<SmartListView> = codec.decodeFromJsonElement(codec.parseToJsonElement(smartLists()).jsonObject.getValue("smartLists"))
@Composable private fun Planner.smart() = kept("smartLists") { store.smartListViews() }

/** What can be done with a Smart List, from its row and from its page. [rename] asks for the name. */
private fun Planner.smartOptions(smart: SmartListView, rename: () -> Unit, gone: () -> Unit = {}): List<Pair<String, () -> Unit>> = listOf(
    (if (smart.pinned) "Unpin" else "Pin") to { save(if (smart.pinned) "Smart List unpinned" else "Smart List pinned") { it.pinSmartList(smart.id, !smart.pinned) }; Unit },
    "Rename" to rename,
    "Change filter" to { open("editSmart/${smart.id}") },
    "Delete" to { if (save("Smart List deleted") { it.deleteSmartList(smart.id) }) gone() })
@Composable private fun Rename(model: Planner, smart: SmartListView, close: () -> Unit) = Prompt("Rename Smart List", smart.name, close = close) { name ->
    model.save("Smart List renamed") { it.saveSmartList(codec.encodeToString(SmartListInput(smart.id, name))) }
}

/** The saved filters on Lists, pinned ones first, each with how many tasks are in it now. */
@Composable internal fun SmartLists(model: Planner, provided: List<SmartListView>? = null) {
    val all = (provided ?: model.smart()).orEmpty().sortedBy { !it.pinned }
    if (all.isEmpty()) return
    var naming by rememberSaveable { mutableStateOf<String?>(null) }
    var held by remember { mutableStateOf<String?>(null) }
    var over by remember { mutableStateOf<String?>(null) }
    val middle = remember { mutableStateMapOf<String, Float>() }
    fun move(from: Int, to: Int) {
        if (from == to || to !in all.indices || all[from].pinned != all[to].pinned) return
        // Only those it stands among, so the others keep their places for when one is unpinned.
        val group = all.filter { it.pinned == all[from].pinned }
        val ids = group.map { it.id }.toMutableList()
        ids.add(group.indexOf(all[to]), ids.removeAt(group.indexOf(all[from])))
        model.save("Smart Lists reordered") { it.orderSmartLists(codec.encodeToString(ids)) }
    }
    Section("Smart Lists", all.size.toString())
    Panel { all.forEachIndexed { i, smart -> key(smart.id) {
        Column(Modifier.onGloballyPositioned { middle[smart.id] = it.positionInParent().y + it.size.height / 2f }
            .background(if (over == smart.id && held != smart.id) colors.primaryContainer else if (held == smart.id) colors.surfaceVariant else colors.surface)) {
            if (i > 0) HorizontalDivider(color = colors.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable { model.open("smart/${smart.id}") }.heightIn(min = 56.dp).padding(start = 14.dp, top = 8.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (smart.pinned) Icons.Rounded.PushPin else Icons.Rounded.FilterList, if (smart.pinned) "Pinned" else null, Modifier.iconSize(20.dp), tint = colors.secondary)
                    Column(Modifier.weight(1f)) {
                        Text(smart.name, style = type.titleMedium)
                        val what = model.words(smart.filter)
                        Text(what, Modifier.spoken(what), style = type.bodySmall, color = colors.secondary)
                    }
                    Text(smart.count.toString(), style = type.labelLarge, color = colors.secondary)
                }
                fun near(to: Int) = all.getOrNull(to)?.pinned == smart.pinned
                Menu("Options for ${smart.name}", model.smartOptions(smart, { naming = smart.id }) + listOfNotNull<Pair<String, () -> Unit>>(
                    if (near(i - 1)) "Move up" to { move(i, i - 1) } else null, if (near(i + 1)) "Move down" to { move(i, i + 1) } else null))
                // Screen readers move it from its menu.
                if (near(i - 1) || near(i + 1)) Box(Modifier.size(48.dp).clearAndSetSemantics { testTag = "smart-grip-$i" }.pointerInput(all) {
                    var y = 0f
                    fun drop() { held = null; over = null }
                    detectDragGesturesAfterLongPress(onDragStart = { y = middle[smart.id] ?: 0f; held = smart.id }, onDragCancel = ::drop, onDragEnd = {
                        val to = all.indexOfFirst { it.id == over }
                        drop()
                        if (to >= 0) move(i, to)
                    }) { change, by ->
                        change.consume()
                        y += by.y
                        over = all.filter { it.pinned == smart.pinned }.minByOrNull { abs((middle[it.id] ?: 0f) - y) }?.id
                    }
                }, contentAlignment = Alignment.Center) { Grip("Drag to reorder") }
                else if (all.size > 2) Spacer(Modifier.width(48.dp))
            }
        }
    } } }
    all.find { it.id == naming }?.let { smart -> Rename(model, smart) { naming = null } }
}

/** The tasks that fit a saved filter now. */
@Composable internal fun SmartListScreen(model: Planner, id: String, provided: SmartListView? = null, found: SearchResults? = null) {
    val all = if (provided != null) listOf(provided) else model.smart()
    val smart = all?.find { it.id == id }
    var naming by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Header(smart?.name ?: "Smart List", model::back, smart?.let { model.words(it.filter) }) { if (smart != null) Menu(options = model.smartOptions(smart, { naming = true }, model::back)) }
        if (smart == null) {
            if (all != null) Text("This Smart List isn’t available.", Modifier.padding(20.dp), color = colors.secondary)
            return
        }
        Results(model, smart.filter, found ?: model.found("smart/$id", smart.filter), rememberLazyListState(), {}, null, null)
    }
    if (naming && smart != null) Rename(model, smart) { naming = false }
}

/** Search again, with the filter of a Smart List to change. */
@Composable internal fun SmartFilterScreen(model: Planner, id: String) {
    val all = model.smart()
    val smart = all?.find { it.id == id }
    if (smart != null) SearchScreen(model, smart)
    else Column { Header("Change filter", model::back); if (all != null) Text("This Smart List isn’t available.", Modifier.padding(20.dp), color = colors.secondary) }
}

/** Its tasks follow the locked library by themselves. Only one about a Private list has to close. */
internal fun Planner.smartIsPrivate(id: String): Boolean {
    val smart = store.smartListViews().find { it.id == id } ?: return true
    return smart.filter.listId.let { it != null && it != SearchFilter.INBOX && folder(it)?.isPrivate != false }
}
