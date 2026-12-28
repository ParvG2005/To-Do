package com.parvg.daylight

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import daylight.core.codec
import daylight.store.*
import kotlinx.serialization.json.*

// The one question Daylight asks. It lies over the app on an ordinary open and waits when something else was opened.

/** Saves the name from [text]. Returns what is wrong with it, or null. */
internal fun Planner.saveName(text: String, show: Boolean? = null): String? {
    val answer = store.saveProfile(buildJsonObject { put("name", text); if (show != null) put("showName", show) }.toString())
    refresh()
    return codec.parseToJsonElement(answer).jsonObject.let { if (it["ok"]?.jsonPrimitive?.boolean == true) null else it["error"]?.jsonPrimitive?.contentOrNull }
}

/** The field for a name, with what is wrong under it. */
@Composable internal fun NameField(name: String, problem: String?, hint: String, done: () -> Unit, change: (String) -> Unit) {
    Text("Name", style = type.labelLarge, color = colors.secondary)
    OutlinedTextField(name, { change(it.replace("\n", " ")) }, Modifier.fillMaxWidth().padding(top = 6.dp).semantics { contentDescription = "Name" },
        singleLine = true, shape = shape, isError = problem != null,
        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = colors.surface, focusedContainerColor = colors.surface, errorContainerColor = colors.surface,
            unfocusedBorderColor = colors.outlineVariant),
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.Words, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { done() }))
    Text(problem ?: hint, Modifier.padding(top = 6.dp).semantics { if (problem != null) liveRegion = LiveRegionMode.Polite },
        style = type.bodySmall, color = if (problem == null) colors.secondary else colors.error)
}

@Composable internal fun WelcomeScreen(model: Planner) {
    var name by rememberSaveable { mutableStateOf("") }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    fun answer() {
        problem = model.saveName(name)
        if (problem == null) model.welcoming = false
    }
    fun skip() {
        model.store.skipName()
        model.refresh()
        model.welcoming = false
    }
    // Leaving the question answers it, so it is never asked twice. Profile takes a name at any time.
    BackHandler(onBack = ::skip)
    Box(Modifier.fillMaxSize().background(colors.background).pointerInput(Unit) {}, contentAlignment = Alignment.TopCenter) {
        BoxWithConstraints(Modifier.widthIn(max = 600.dp).fillMaxSize()) {
            val room = maxHeight
            Rail(model.now.let { it.hour + it.minute / 60f }, Modifier.padding(start = 12.dp, top = 16.dp, bottom = 16.dp))
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = room)
                .padding(start = 44.dp, end = 20.dp, top = if (room > 640.dp) 88.dp else 24.dp, bottom = 16.dp), verticalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("What should we call you?", Modifier.semantics { heading() }, style = type.headlineLarge)
                    Text("A first name or nickname is enough. It stays on this device.", Modifier.padding(top = 12.dp, bottom = 28.dp),
                        style = type.bodyLarge, color = colors.secondary)
                    NameField(name, problem, "You can change or remove this in Profile.", ::answer) { name = it; problem = null }
                }
                Column(Modifier.padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Primary("Continue", action = ::answer)
                    TextButton(::skip, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Not now", color = colors.secondary) }
                }
            }
        }
    }
}

/** A day from dawn to dusk with a tick at [hour]. Only a picture: nothing is said about it. */
@Composable private fun Rail(hour: Float, modifier: Modifier) {
    val ink = colors.onBackground
    Box(modifier.width(15.dp).fillMaxHeight()) {
        Spacer(Modifier.align(Alignment.TopCenter).width(7.dp).fillMaxHeight().clip(CircleShape).background(Brush.verticalGradient(
            listOf(Color(0xff8194ff).copy(.30f), Color(0xff7388f6).copy(.16f), plum.copy(.23f)))))
        Column(Modifier.fillMaxSize()) {
            // From 6 in the morning to 10 at night, kept off the round ends.
            val at = ((hour - 6) / 16).coerceIn(.03f, .97f)
            Spacer(Modifier.weight(at))
            Spacer(Modifier.fillMaxWidth().height(2.dp).background(ink, CircleShape))
            Spacer(Modifier.weight(1 - at))
        }
    }
}
