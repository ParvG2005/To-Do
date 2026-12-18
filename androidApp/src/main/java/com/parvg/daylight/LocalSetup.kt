package com.parvg.daylight

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.parvg.daylight.local.LocalFlash

/**
 * First launch of Daylight Local: Flash is joined into place once, with progress, before the app opens. "Use
 * Daylight now" (or "Not now" when there is no room) lets the person in while it finishes or waits; the assistant
 * window then shows the same progress and a retry. Never shown again once setup is done.
 */
@Composable internal fun LocalSetupGate(model: Planner, content: @Composable () -> Unit) {
    val flash = model.assistant.flash
    val setup by flash.setup.collectAsState()
    var skipped by rememberSaveable { mutableStateOf(false) }
    val pending = setup != LocalFlash.Setup.Ready && setup != LocalFlash.Setup.NotBundled
    if (pending && !skipped) LocalSetupScreen(setup, flash::startSetup) { skipped = true } else content()
}

@Composable private fun LocalSetupScreen(setup: LocalFlash.Setup, retry: () -> Unit, skip: () -> Unit) {
    Box(Modifier.fillMaxSize().background(colors.background).windowInsetsPadding(WindowInsets.safeDrawing)
        .testTag("local-setup"), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(Icons.Rounded.Smartphone, null, Modifier.size(32.dp), tint = colors.primary)
            val problem = setup is LocalFlash.Setup.NoSpace || setup is LocalFlash.Setup.Failed
            Text(if (setup is LocalFlash.Setup.NoSpace) "Not enough space for the assistant"
                else if (problem) "The assistant isn’t set up" else "Setting up the assistant…",
                Modifier.semantics { heading() }, style = type.headlineMedium)
            when (setup) {
                is LocalFlash.Setup.NoSpace -> Text("Flash runs on this phone and needs ${gigabytes(setup.neededBytes)} " +
                    "free to finish setting up. This phone has ${gigabytes(setup.freeBytes)} free. Free up space, then try again.",
                    Modifier.testTag("local-setup-space"), style = type.bodyLarge)
                is LocalFlash.Setup.Failed -> Text(setup.message, style = type.bodyLarge)
                else -> {
                    Text("Flash runs on this phone, so nothing you ask leaves it. This happens once and takes about a minute.",
                        style = type.bodyLarge)
                    val fraction = when (setup) {
                        is LocalFlash.Setup.Copying -> setup.fraction
                        is LocalFlash.Setup.Checking -> setup.fraction
                        else -> 0f
                    }
                    LinearProgressIndicator({ fraction }, Modifier.fillMaxWidth().padding(top = 8.dp).testTag("local-setup-progress"))
                    Text((if (setup is LocalFlash.Setup.Checking) "Checking… " else "Copying… ") + "${(fraction * 100).toInt()}%",
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = colors.secondary, style = type.bodyMedium)
                }
            }
            Text("Until it’s ready, the assistant gives simple answers.", color = colors.secondary, style = type.bodyMedium)
            Spacer(Modifier.height(4.dp))
            if (problem) {
                Primary("Try again", action = retry)
                TextButton(skip, Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp)) { Text("Not now") }
            } else {
                TextButton(skip, Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp).testTag("local-setup-skip")) {
                    Text("Use Daylight now", textAlign = TextAlign.Center)
                }
            }
        }
    }
}
