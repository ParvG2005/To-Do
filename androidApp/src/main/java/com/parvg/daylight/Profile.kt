package com.parvg.daylight

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import com.parvg.daylight.track.*
import daylight.core.*
import daylight.store.*
import java.time.LocalTime

internal fun DaylightStore.profileView(): ProfileView = codec.decodeFromString(profile())

/** "Good morning, Asha", or without the name when there is none or it is hidden. */
internal fun Planner.greeting() = when (now.hour) {
    in 5..11 -> "Good morning"
    in 12..16 -> "Good afternoon"
    else -> "Good evening"
} + profile.greetingName?.let { ", $it" }.orEmpty()

// ---- The avatar and the bar it stands in

/** The initials in a circle, or a figure while there is no name to show. */
@Composable private fun Initials(model: Planner, size: Dp) {
    val scale = LocalDensity.current.fontScale
    Box(Modifier.iconSize(size).background(colors.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
        val initials = model.profile.initials
        if (initials == null) Icon(Icons.Rounded.Person, null, Modifier.iconSize(size * .6f), tint = colors.primary)
        // The letters grow as far as the circle does.
        else Text(initials, Modifier.semantics { hideFromAccessibility() }, style = type.labelLarge, maxLines = 1, softWrap = false,
            fontSize = (size.value * .4f * scale.coerceAtMost(1.5f) / scale).sp, color = colors.primary)
    }
}

/** Opens Profile. The assistant's button keeps clear of it. */
@Composable internal fun Avatar(model: Planner, modifier: Modifier = Modifier) =
    IconButton({ model.open("profile") }, modifier.keepClearOfOrb(model).semantics { contentDescription = "Profile" }) { Initials(model, 32.dp) }

/** The top of a main screen: a title, its buttons, and the avatar at the right. The title gives way first and wraps
 * between words. When its longest word has no room beside the buttons, they take a line of their own under it. */
@Composable internal fun TitleBar(model: Planner, modifier: Modifier = Modifier, avatar: Boolean = true, actions: @Composable RowScope.() -> Unit = {},
                                  title: @Composable ColumnScope.() -> Unit) {
    Layout(listOf({ Column(content = title) }, { Row(verticalAlignment = Alignment.CenterVertically, content = actions) }, { Box { if (avatar) Avatar(model) } }),
        modifier.fillMaxWidth()) { (titles, buttons, ends), constraints ->
        val loose = Constraints(maxWidth = constraints.maxWidth)
        val end = ends.first().measure(loose)
        val row = buttons.first().measure(loose)
        val whole = constraints.maxWidth - end.width
        val beside = titles.first().minIntrinsicWidth(Constraints.Infinity) <= whole - row.width
        val text = titles.first().measure(Constraints(maxWidth = (if (beside) whole - row.width else whole).coerceAtLeast(0)))
        val top = maxOf(text.height, end.height, if (beside) row.height else 0)
        layout(constraints.maxWidth, if (beside) top else top + row.height) {
            text.placeRelative(0, (top - text.height) / 2)
            if (beside) row.placeRelative(whole - row.width, (top - row.height) / 2)
            else row.placeRelative(constraints.maxWidth - row.width, top)
            end.placeRelative(whole, (top - end.height) / 2)
        }
    }
}

/** Reaches [by] past the padding at the right of a list. */
internal fun Modifier.reachRight(by: Dp) = layout { content, constraints ->
    val placed = content.measure(constraints.copy(minWidth = 0, maxWidth = constraints.maxWidth + by.roundToPx()))
    layout(constraints.maxWidth, placed.height) { placed.placeRelative(0, 0) }
}

// ---- Rows shared by Profile and goals

/** A switch with its name, read and tapped as one. */
@Composable internal fun Toggle(title: String, note: String?, on: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) =
    TrackLine(title, note, Modifier.toggleable(on, enabled, Role.Switch, onValueChange = change)) { Switch(on, null, enabled = enabled) }

/** A row that opens another page. */
@Composable internal fun PageLink(title: String, note: String? = null, icon: ImageVector? = null, said: String? = null, open: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(onClick = open).heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, said, Modifier.iconSize(20.dp), tint = colors.secondary)
        Column(Modifier.weight(1f)) {
            Text(title, style = type.bodyLarge)
            if (note != null) Hint(note)
        }
        Icon(Icons.Rounded.ChevronRight, null, Modifier.iconSize(18.dp), tint = colors.secondary)
    }

// ---- Profile

private class Step(val id: String, val title: String, val icon: ImageVector, val open: (Planner) -> Unit)
private val firstSteps = listOf(
    Step("template", "Try a starter template", Icons.Rounded.ContentCopy) { it.open("templates") },
    Step("task", "Add a task", Icons.Rounded.AddTask) { it.sheet("capture") },
    Step("block", "Reserve time for a task", Icons.Rounded.CalendarMonth) {
        it.selectedDate = it.today
        it.selectedTime = LocalTime.of((it.now.hour + 1).coerceAtMost(23), 0).toString()
        it.sheet("captureDate")
    },
    Step("tracker", "Start a tracker", Icons.Rounded.ShowChart) { it.sheet("trackNew") },
    Step("goal", "Set a goal", Icons.Rounded.Flag) { it.open("editGoal/$NEW_GOAL") })

@Composable internal fun ProfileScreen(model: Planner, provided: List<GoalView>? = null, today: PeriodProgress? = null) {
    val goals = provided ?: model.goals()
    val day = if (provided == null) model.progress(ProgressRequest())?.view?.current else today
    val steps = remember(model.revision) {
        val open = codec.decodeFromString<List<FirstStep>>(model.store.firstSteps()).filter { !it.done && !it.dismissed }.map { it.id }
        firstSteps.filter { it.id in open }
    }
    val profile = model.profile
    Column(Modifier.fillMaxSize()) {
        Header("Profile", model::back) { if (profile.name != null) TextButton({ model.open("editProfile") }) { Text("Edit") } }
        LazyColumn(Modifier.fillMaxSize().testTag("profile"), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Initials(model, 56.dp)
                    when {
                        profile.name == null -> TextButton({ model.open("editProfile") }) { Text("Add your name") }
                        profile.greetingName == null -> Text("Your name is hidden", style = type.bodyLarge, color = colors.secondary)
                        else -> Text(profile.name.orEmpty(), Modifier.weight(1f), style = type.headlineMedium)
                    }
                }
            }
            item {
                Panel {
                    PageLink("My progress", day?.let { if (it.planned.isEmpty() && it.added.isEmpty()) "Nothing planned today" else if (it.planned.isEmpty()) "${it.added.size} added today" else "${it.done.size} of ${it.planned.size} done today" }) { model.open("progress") }
                    HorizontalDivider(color = colors.outlineVariant)
                    PageLink("Goals", goals?.let(::goalsNote)) { model.open("goals") }
                    HorizontalDivider(color = colors.outlineVariant)
                    PageLink("Settings") { model.open("settings") }
                }
            }
            val pinned = goals.orEmpty().filter { it.pinned && !it.archived }
            if (pinned.isNotEmpty()) {
                item { SectionLabel("Pinned goals", Modifier.padding(top = 10.dp)) }
                item {
                    Panel { pinned.forEachIndexed { i, goal ->
                        if (i > 0) HorizontalDivider(color = colors.outlineVariant)
                        GoalSummary(model, goal, Modifier.clickable { model.open("goal/${goal.id}") }.padding(14.dp))
                    } }
                }
            }
            if (steps.isNotEmpty()) {
                item {
                    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        SectionLabel("First steps", Modifier.weight(1f))
                        TextButton({ steps.forEach { model.store.dismissFirstStep(it.id) }; model.refresh() }) { Text("Hide all") }
                    }
                }
                item {
                    Panel { steps.forEachIndexed { i, step ->
                        if (i > 0) HorizontalDivider(color = colors.outlineVariant)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).clickable(role = Role.Button) { step.open(model) }.heightIn(min = 52.dp).padding(start = 14.dp, top = 8.dp, bottom = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(step.icon, null, Modifier.iconSize(20.dp), tint = colors.secondary)
                                Text(step.title, style = type.bodyLarge)
                            }
                            Action(Icons.Rounded.Close, "Hide: ${step.title}") { model.store.dismissFirstStep(step.id); model.refresh() }
                        }
                    } }
                }
            }
        }
    }
}

@Composable internal fun EditProfileScreen(model: Planner) {
    var name by rememberSaveable { mutableStateOf(model.profile.name.orEmpty()) }
    var show by rememberSaveable { mutableStateOf(model.profile.showName) }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    val known = model.profile.name != null
    fun save() {
        // The question offers "Not now"; here the way out has another name.
        problem = model.saveName(name, show)?.let { if (known) it.replace("Not now", "Remove profile") else it.substringBefore(",") + "." }
        if (problem == null) { model.toast("Profile saved"); model.back() }
    }
    Column(Modifier.fillMaxSize()) {
        Header("Edit profile", model::back) { TextButton(::save) { Text("Save") } }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(Modifier.padding(top = 8.dp)) {
                NameField(name, problem, "Your name stays on this device.", ::save) { name = it; problem = null }
            }
            Panel { Toggle("Show my name", "Turn this off on a shared device. The greeting then has no name.", show) { show = it } }
            if (known) TextButton({
                model.ask("Remove profile?", "Your name is forgotten. Your tasks, trackers, goals and history stay.", "Remove") {
                    if (model.accept(model.store.removeProfile(), "Profile removed")) model.back()
                }
            }) { Text("Remove profile", color = colors.error) }
        }
    }
}
