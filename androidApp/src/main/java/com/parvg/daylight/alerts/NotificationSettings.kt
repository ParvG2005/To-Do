package com.parvg.daylight.alerts

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.parvg.daylight.Header
import com.parvg.daylight.Panel
import com.parvg.daylight.Section
import com.parvg.daylight.colors
import com.parvg.daylight.surfaces.SurfaceServices
import com.parvg.daylight.type
import daylight.core.*
import daylight.store.openStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@Composable
fun NotificationSettingsScreen(onBack: () -> Unit, provided: Preferences? = null, providedStatus: AlertStatus? = null) {
    val context = LocalContext.current
    val app = context.applicationContext
    val status = providedStatus ?: DaylightAlerts.state.collectAsStateWithLifecycle().value
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    val settingsFlow = remember(app) {
        flow { emitAll(openStore(app).observe()) }.map { codec.decodeFromString<Snapshot>(it).settings }
            .distinctUntilChanged().flowOn(Dispatchers.IO)
    }
    val settings = provided ?: settingsFlow.collectAsStateWithLifecycle(initialValue = null).value
    if (providedStatus == null) LaunchedEffect(Unit) { DaylightAlerts.refresh(app) }
    Column(Modifier.fillMaxSize()) {
        Header("Notifications", onBack)
        if (error != null) Text(error.orEmpty(), Modifier.padding(horizontal = 20.dp), color = colors.error)
        if (settings == null) CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).padding(24.dp))
        settings?.let { current ->
            NotificationRows(status, current) { next ->
                val command = SetAlertDefaults(next.timedMin, next.dateTime, next.blockMin, next.allDayTime,
                    next.urgent, next.quiet, next.quietFrom, next.quietTo, next.banner, next.recurringMin)
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        val response = openStore(app).execute(codec.encodeToString<Command>(command))
                        codec.parseToJsonElement(response).jsonObject
                    }
                    error = result["error"]?.jsonPrimitive?.contentOrNull
                    if (error == null) {
                        DaylightAlerts.refresh(app)
                        SurfaceServices.afterCommit(app)
                    }
                }
            }
        }
    }
}

@Composable
internal fun NotificationRows(status: AlertStatus, settings: Preferences, save: (AlertDefaults) -> Unit) {
    val context = LocalContext.current
    val defaults = settings.alertDefaults
    val use24 = when (settings.timeFormat) {
        "12" -> false
        "24" -> true
        else -> DateFormat.is24HourFormat(context)
    }
    fun time(value: String?) = value?.let {
        val parsed = LocalTime.parse(it)
        val pattern = if (use24) "HH:mm" else if (parsed.minute == 0) "h a" else "h:mm a"
        parsed.format(DateTimeFormatter.ofPattern(pattern))
    } ?: "Off"
    fun offset(minutes: Int?) = when {
        minutes == null -> "Off"
        minutes == 0 -> "At the time"
        minutes > 0 -> "$minutes min after"
        else -> "${-minutes} min before"
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Spacer(Modifier.height(1.dp))
        if (status.loaded && !status.allowed) {
            StatusCard(false, "Notifications are off", "Open settings") { context.alertSettings() }
        } else if (status.loaded && !status.exact) {
            StatusCard(true, "Alerts may be a few minutes late", "Allow exact times") {
                context.alertSettings(exact = true)
            }
        }
        Panel {
            SettingRow(when {
                !status.loaded -> "Checking notifications…"
                status.allowed -> "Notifications · On"
                else -> "Notifications · Off"
            }) {
                if (status.allowed) context.alertSettings()
                else requestedStep.value = Explain.Notifications
            }
            if (status.allowed) {
                DividerLine()
                val coverage = status.coverage?.let {
                    LocalDate.parse(it).format(DateTimeFormatter.ofPattern("EEE d MMM"))
                }
                SettingRow(when {
                    status.failures.isNotEmpty() -> "Some alerts need to be rescheduled"
                    coverage != null -> "Alerts scheduled through $coverage"
                    !status.hasAlerts -> "No upcoming alerts"
                    else -> "All upcoming alerts scheduled"
                })
            }
            for (id in status.blocked) {
                val label = channels[id] ?: continue
                DividerLine()
                SettingRow("$label · Turned off in Android settings") { context.alertSettings(channel = id) }
            }
        }
        if (status.loaded && !status.allowed && !status.exact) {
            StatusCard(true, "Alerts may be a few minutes late", "Allow exact times") { context.alertSettings(exact = true) }
        }
        Column {
            Section("Default alerts")
            Panel {
                OffsetRow("Timed deadline", offset(defaults.timedMin)) { save(defaults.copy(timedMin = it)) }
                DividerLine()
                TimeRow("Date-only deadline", defaults.dateTime, use24, time(defaults.dateTime)) {
                    save(defaults.copy(dateTime = it))
                }
                DividerLine()
                OffsetRow("Timed work block", offset(defaults.blockMin)) { save(defaults.copy(blockMin = it)) }
                DividerLine()
                TimeRow("All-day work block", defaults.allDayTime, use24, time(defaults.allDayTime)) {
                    save(defaults.copy(allDayTime = it))
                }
                DividerLine()
                OffsetRow("Recurring time", offset(defaults.recurringMin)) { save(defaults.copy(recurringMin = it)) }
            }
            Text("Applies to new dates, blocks and schedules.", Modifier.padding(top = 8.dp, start = 4.dp),
                style = type.bodySmall, color = colors.secondary)
        }
        Column {
            Section("Delivery")
            Panel {
                ToggleRow("Urgent deadlines", defaults.urgent) { save(defaults.copy(urgent = it)) }
                DividerLine()
                ToggleRow("In-app banners", defaults.banner) { save(defaults.copy(banner = it)) }
                DividerLine()
                ToggleRow("Quiet hours", defaults.quiet) { save(defaults.copy(quiet = it)) }
                if (defaults.quiet) {
                    DividerLine()
                    TimeRow("From", defaults.quietFrom, use24, time(defaults.quietFrom), false) {
                        save(defaults.copy(quietFrom = requireNotNull(it)))
                    }
                    DividerLine()
                    TimeRow("Until", defaults.quietTo, use24, time(defaults.quietTo), false) {
                        save(defaults.copy(quietTo = requireNotNull(it)))
                    }
                }
            }
        }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun DividerLine() = HorizontalDivider(color = colors.outlineVariant)

@Composable
private fun SettingRow(text: String, action: (() -> Unit)? = null) {
    val modifier = if (action == null) Modifier else Modifier.clickable(onClick = action)
    Box(modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart) { Text(text, style = type.bodyLarge) }
}

@Composable
private fun StatusCard(exact: Boolean, label: String, action: String, onClick: () -> Unit) {
    Panel {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(if (exact) Icons.Rounded.Schedule else Icons.Rounded.NotificationsOff, null,
                Modifier.background(colors.surfaceVariant, CircleShape).padding(8.dp).size(20.dp), tint = colors.secondary)
            Column(Modifier.weight(1f)) {
                Text(label, style = type.bodyLarge)
                TextButton(onClick, contentPadding = PaddingValues(0.dp)) { Text(action, style = type.labelLarge) }
            }
        }
    }
}

@Composable
private fun ToggleRow(title: String, value: Boolean, update: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value, role = Role.Switch, onValueChange = update)
        .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = type.bodyLarge)
        Switch(value, onCheckedChange = null)
    }
}

@Composable
private fun OffsetRow(label: String, display: String, update: (Int?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Box {
        SettingRow("$label · $display") { open = true }
        DropdownMenu(open, onDismissRequest = { open = false }, containerColor = colors.surface) {
            for ((value, name) in listOf(null to "Off", 0 to "At the time", -5 to "5 min before",
                -10 to "10 min before", -15 to "15 min before", -30 to "30 min before",
                -60 to "1 hour before", -1440 to "1 day before")) {
                DropdownMenuItem(text = { Text(name) }, onClick = { open = false; update(value) })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeRow(label: String, value: String?, use24: Boolean, display: String, allowOff: Boolean = true,
                    update: (String?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    SettingRow("$label · $display") { open = true }
    if (open) {
        val time = LocalTime.parse(value ?: "09:00")
        val state = rememberTimePickerState(time.hour, time.minute, use24)
        AlertDialog(onDismissRequest = { open = false }, title = { Text(label) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { TimeInput(state) } },
            confirmButton = {
                TextButton(onClick = { open = false; update(LocalTime.of(state.hour, state.minute).toString()) }) {
                    Text("Save")
                }
            },
            dismissButton = {
                Row {
                    if (allowOff) TextButton(onClick = { open = false; update(null) }) { Text("Off") }
                    TextButton(onClick = { open = false }) { Text("Cancel") }
                }
            })
    }
}
