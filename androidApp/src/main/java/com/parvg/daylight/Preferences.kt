package com.parvg.daylight

import android.content.Intent
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.parvg.daylight.track.*
import daylight.core.*
import daylight.store.*
import kotlin.math.abs
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/** How the person arranged the app, with the defaults filled in. */
internal fun DaylightStore.preferences(): AppPreferences = codec.decodeFromJsonElement(codec.parseToJsonElement(appPreferences()).jsonObject.getValue("preferences"))
/** Saves what is given and leaves the rest; null goes back to the default. */
internal fun Planner.prefer(message: String, vararg changes: Pair<String, JsonElement>) = save(message) { it.saveAppPreferences(JsonObject(changes.toMap()).toString()) }

/** Rows with less room around them, on the pages of the app. Their targets stay 48 dp. */
internal val LocalCompact = staticCompositionLocalOf { false }

// ---- Starting

/** What the app opens with. An ordinary start goes to the chosen tab; anything that asks for a page of its own gets that. */
internal fun Planner.start(intent: Intent?) {
    receive(intent)
    val tab = prefs.openingTab
    if (tab != "today" && intent?.data == null && intent?.action in setOf(null, Intent.ACTION_MAIN) && com.parvg.daylight.alerts.DaylightAlerts.route(intent ?: Intent()) == null) open(tab)
}

// ---- Folded sections of Today

private val oldFolds = mapOf("overdue" to "overdueExpanded", "missed" to "missedExpanded")
private val Planner.before get() = app.getSharedPreferences("today", 0)
/** Whether the person folded this section of Today, or null while they left that to the app. */
internal fun Planner.folded(section: String): Boolean? = prefs.sections.find { it.id == section }?.collapsed
    ?: oldFolds[section]?.takeIf { before.contains(it) }?.let { !before.getBoolean(it, true) }
/** Belongs to this phone, so it is no change to undo. */
internal fun Planner.fold(section: String, folded: Boolean?) {
    val answer = store.saveAppPreferences(buildJsonObject { putJsonObject("collapsed") { put(section, folded) } }.toString())
    if (!codec.parseToJsonElement(answer).jsonObject.getValue("ok").jsonPrimitive.boolean) { error = "Unable to save changes."; return }
    oldFolds[section]?.let { before.edit().remove(it).apply() }
    prefs = store.preferences()
}

/** The routines were once a setting of the phone, for every day. They move over the first time this version opens. */
internal fun Planner.moveRoutines() {
    val old = before
    if (!old.contains(MORNING) && !old.contains(EVENING)) return
    val was = Routine(old.getBoolean(MORNING, false), old.getBoolean(EVENING, false))
    fun Routine.with() = codec.encodeToJsonElement(Routine(morning || was.morning, evening || was.evening))
    val saved = was == Routine() || codec.parseToJsonElement(store.saveAppPreferences(
        buildJsonObject { put("weekday", prefs.weekday.with()); put("weekend", prefs.weekend.with()) }.toString())).jsonObject.getValue("ok").jsonPrimitive.boolean
    if (!saved) return
    old.edit().remove(MORNING).remove(EVENING).apply()
    prefs = store.preferences()
}

// ---- Swipes

internal val swipeNames = mapOf("complete" to "Complete", "file" to "File", "schedule" to "Schedule", "delete" to "Delete", "none" to "Nothing")
private val swipeNotes = mapOf("complete" to "Completes the task, or reopens it.", "file" to "Opens the lists, to choose where the task belongs.",
    "schedule" to "Opens the day, to choose a time for the task.", "delete" to "Moves the task to Recently Deleted. You can undo it.", "none" to "The row stays where it is.")
/** "Swipe right to file · left to schedule", or null when neither does anything. */
internal fun AppPreferences.swipeHint(): String? = listOf("right" to swipeRight, "left" to swipeLeft).filter { it.second != "none" }
    .joinToString(" · ") { (way, what) -> "$way to ${swipeNames.getValue(what).lowercase()}" }.takeIf { it.isNotEmpty() }?.let { "Swipe $it" }

// ---- The page

private val tabNames = AppPreferences.tabs.map { it to it.replaceFirstChar(Char::uppercase) }
internal val sectionNames = mapOf("next" to "Now and next", "routine" to "Routines", "overdue" to "Overdue", "missed" to "Missed work",
    "allDay" to "All day", "timeline" to "Timeline", "unscheduled" to "Unscheduled")

@Composable internal fun PreferencesScreen(model: Planner) {
    val prefs = model.prefs
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Header("Preferences", model::back)
        TrackSection("Opening and rows")
        TrackBox {
            ChooseSetting("Open Daylight on", prefs.openingTab, tabNames) { model.prefer("Opening tab saved", "openingTab" to JsonPrimitive(it)) }
            HorizontalDivider(color = colors.outlineVariant)
            ChooseSetting("Rows", prefs.density, listOf("comfortable" to "Comfortable", "compact" to "Compact")) { model.prefer("Rows are $it", "density" to JsonPrimitive(it)) }
            HorizontalDivider(color = colors.outlineVariant)
            SettingsLink(model, "lists", "List icons and colours", "Under Edit list, in each list")
        }
        Hint("A reminder, a widget or a link still opens its own page.")
        TrackSection("Today")
        SectionOrder(model)
        TrackSection("Hours")
        TrackBox {
            WorkingHours(model)
            HorizontalDivider(color = colors.outlineVariant)
            val sleep = prefs.sleepHours
            fun save(start: String, end: String) = model.prefer("Sleeping hours saved", "sleepHours" to codec.encodeToJsonElement(SleepHours(start.take(5), end.take(5))))
            Toggle("Sleeping hours", "The timeline shows the hours you are up", sleep != null) { if (it) save("23:00", "07:00") else model.prefer("Sleeping hours off", "sleepHours" to JsonNull) }
            if (sleep != null) {
                HorizontalDivider(color = colors.outlineVariant)
                PickTime("Go to sleep", sleep.start, model) { save(it, sleep.end) }
                HorizontalDivider(color = colors.outlineVariant)
                PickTime("Get up", sleep.end, model) { save(sleep.start, it) }
            }
        }
        TrackSection("Daily routines")
        TrackBox {
            for ((i, part) in listOf("weekday" to prefs.weekday, "weekend" to prefs.weekend).withIndex()) {
                val (key, routine) = part
                val name = key.replaceFirstChar(Char::uppercase)
                fun save(new: Routine) = model.prefer("$name routine saved", key to codec.encodeToJsonElement(new))
                if (i > 0) HorizontalDivider(color = colors.outlineVariant)
                Toggle("$name mornings", "Choose up to three tasks for the day", routine.morning) { save(routine.copy(morning = it)) }
                HorizontalDivider(color = colors.outlineVariant)
                Toggle("$name evenings", "See what is left and move what you choose", routine.evening) { save(routine.copy(evening = it)) }
            }
        }
        TrackSection("Swipes")
        TrackBox {
            val choices = AppPreferences.swipes.map { it to swipeNames.getValue(it) }
            SwipePreview(prefs)
            HorizontalDivider(color = colors.outlineVariant)
            ChooseSetting("Swipe right", prefs.swipeRight, choices) { model.prefer("Swipe right saved", "swipeRight" to JsonPrimitive(it)) }
            Hint(swipeNotes.getValue(prefs.swipeRight) + if (prefs.swipeRight == "file") " A longer swipe right completes it, except in Inbox." else "", Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp))
            HorizontalDivider(color = colors.outlineVariant)
            ChooseSetting("Swipe left", prefs.swipeLeft, choices) { model.prefer("Swipe left saved", "swipeLeft" to JsonPrimitive(it)) }
            Hint(swipeNotes.getValue(prefs.swipeLeft) + " A longer swipe left skips a repeat.", Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp))
        }
        Hint("Everything a swipe does is also in the menu of a row. Touch and hold to open it.")
        Spacer(Modifier.height(30.dp))
    }
}

/** A row between what shows when it is pulled aside. */
@Composable private fun SwipePreview(prefs: AppPreferences) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).heightIn(min = 56.dp).testTag("swipe-preview").clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically) {
        @Composable fun Side(what: String, right: Boolean) {
            if (what != "none") Box(Modifier.fillMaxHeight().background(swipeColor(what, right)).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text(swipeNames.getValue(what), color = swipeInk(what, right), style = type.labelLarge)
            }
        }
        Side(prefs.swipeRight, true)
        Text("Your task", Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 8.dp), style = type.bodyLarge)
        Side(prefs.swipeLeft, false)
    }
}
@Composable internal fun swipeColor(what: String, right: Boolean) = if (what == "delete") colors.error else if (right) fillBlue else colors.tertiary
@Composable internal fun swipeInk(what: String, right: Boolean) = if (right && what != "delete") androidx.compose.ui.graphics.Color.White else colors.surface

/** The order of Today and what is folded there. */
@Composable private fun SectionOrder(model: Planner) {
    val all = model.prefs.sections
    var held by remember { mutableStateOf<String?>(null) }
    var over by remember { mutableStateOf<String?>(null) }
    val middle = remember { mutableStateMapOf<String, Float>() }
    fun move(from: Int, to: Int) {
        if (from == to || to !in all.indices) return
        val ids = all.map { it.id }.toMutableList()
        ids.add(to, ids.removeAt(from))
        model.prefer("Order of Today saved", "sections" to codec.encodeToJsonElement(ids))
    }
    TrackBox { all.forEachIndexed { i, section -> key(section.id) {
        val name = sectionNames.getValue(section.id)
        // Only the late sections fold by themselves, when they are long.
        val auto = section.id == "overdue" || section.id == "missed"
        val choices = (if (auto) listOf<Pair<Boolean?, String>>(null to "Folds when long", false to "Open") else listOf<Pair<Boolean?, String>>(null to "Open")) + (true to "Collapsed")
        val folded = model.folded(section.id).let { if (auto || it == true) it else null }
        var menu by remember { mutableStateOf(false) }
        Column(Modifier.onGloballyPositioned { middle[section.id] = it.positionInParent().y + it.size.height / 2f }
            .background(if (over == section.id && held != section.id) colors.primaryContainer else if (held == section.id) colors.surfaceVariant else colors.surface)) {
            if (i > 0) HorizontalDivider(color = colors.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    TrackLine(name, choices.first { it.first == folded }.second, Modifier.clickable(onClickLabel = "Choose") { menu = true })
                    DropdownMenu(menu, { menu = false }, containerColor = colors.surface) {
                        choices.forEach { (value, label) -> DropdownMenuItem({ Text(label) }, { menu = false; model.fold(section.id, value) },
                            trailingIcon = { if (folded == value) Icon(Icons.Rounded.Check, null, tint = colors.primary) }) }
                    }
                }
                IconButton({ move(i, i - 1) }, enabled = i > 0) { Icon(Icons.Rounded.KeyboardArrowUp, "Move $name up", Modifier.iconSize()) }
                IconButton({ move(i, i + 1) }, enabled = i < all.lastIndex) { Icon(Icons.Rounded.KeyboardArrowDown, "Move $name down", Modifier.iconSize()) }
                // Screen readers use the buttons.
                Box(Modifier.size(48.dp).clearAndSetSemantics { testTag = "section-grip-${section.id}" }.pointerInput(all) {
                    var y = 0f
                    fun drop() { held = null; over = null }
                    detectDragGesturesAfterLongPress(onDragStart = { y = middle[section.id] ?: 0f; held = section.id }, onDragCancel = ::drop, onDragEnd = {
                        val to = all.indexOfFirst { it.id == over }
                        drop()
                        if (to >= 0) move(i, to)
                    }) { change, by ->
                        change.consume()
                        y += by.y
                        over = all.minByOrNull { abs((middle[it.id] ?: 0f) - y) }?.id
                    }
                }, contentAlignment = Alignment.Center) { Grip("Drag to reorder") }
            }
        }
    } } }
    if (all.map { it.id } != AppPreferences.sections) TextButton({ model.prefer("Usual order of Today", "sections" to JsonNull) }) { Text("Usual order") }
}
