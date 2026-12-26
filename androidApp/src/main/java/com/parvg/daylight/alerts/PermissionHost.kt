package com.parvg.daylight.alerts

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import daylight.core.Delivery
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

internal enum class Explain { Notifications, Exact }
internal val requestedStep = MutableStateFlow<Explain?>(null)
private const val REQUESTS = "notifications_requested"

internal fun permissionStep(allowed: Boolean, exact: Boolean, hasAlerts: Boolean, explained: Boolean,
                            exactExplained: Boolean) = when {
    !hasAlerts -> null
    !allowed && !explained -> Explain.Notifications
    allowed && !exact && !exactExplained -> Explain.Exact
    else -> null
}

internal fun Context.appDetails() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))

internal fun Context.alertSettings(exact: Boolean = false, channel: String? = null) {
    val packageUri = Uri.parse("package:$packageName")
    val intent = when {
        exact -> Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri)
        channel != null -> Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, channel)
        else -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
    }
    runCatching { startActivity(intent) }.onFailure {
        startActivity(appDetails())
    }
}

@Composable
fun AlertPermissionHost(anotherSheetOpen: Boolean = false) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val status by DaylightAlerts.state.collectAsStateWithLifecycle()
    val manual by requestedStep.collectAsState()
    val preferences = remember(context) { context.getSharedPreferences("alert-prompts", Context.MODE_PRIVATE) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) preferences.edit().putInt(REQUESTS, preferences.getInt(REQUESTS, 0) + 1).apply()
        DaylightAlerts.refresh(context)
    }
    if (lifecycleState != Lifecycle.State.RESUMED) return
    // Automatic requests belong to the currently eligible alert, not to the process.
    // Closing an editor or deleting the final alert must not leave a second sheet behind.
    var handled by remember { mutableStateOf(emptySet<Explain>()) }
    val automatic = if (status.loaded) permissionStep(status.allowed, status.exact, status.hasAlerts,
        Explain.Notifications in handled || preferences.getBoolean(Explain.Notifications.name, false),
        Explain.Exact in handled || preferences.getBoolean(Explain.Exact.name, false)) else null
    val step = if (anotherSheetOpen) null else manual ?: automatic
    step?.let { current ->
        fun dismiss() {
            preferences.edit().putBoolean(current.name, true).apply()
            handled = handled + current
            requestedStep.value = null
        }
        ExplanationSheet(current, { dismiss() }) {
            dismiss()
            when {
                current == Explain.Exact -> context.alertSettings(exact = true)
                preferences.getInt(REQUESTS, 0) >= 2 -> context.alertSettings()
                else -> request.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
    var visible by remember { mutableStateOf<Delivery?>(null) }
    LaunchedEffect(Unit) {
        DaylightAlerts.banners.collect { item ->
            visible = item
            delay(5000)
            visible = null
        }
    }
    visible?.let { item ->
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Surface(Modifier.widthIn(max = 600.dp).fillMaxWidth().statusBarsPadding().padding(16.dp),
                color = MaterialTheme.colorScheme.inverseSurface, shape = RoundedCornerShape(12.dp),
                shadowElevation = 4.dp) {
                Row(Modifier.clickable { visible = null; context.startActivity(openAlert(context, item)) }
                    .padding(start = 18.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(item.title, Modifier.weight(1f), color = MaterialTheme.colorScheme.inverseOnSurface)
                    TextButton(onClick = { visible = null }) {
                        Text("Dismiss", color = MaterialTheme.colorScheme.inversePrimary)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExplanationSheet(step: Explain, onDismiss: () -> Unit, onContinue: () -> Unit) {
    val exact = step == Explain.Exact
    ModalBottomSheet(
        onDismissRequest = onDismiss, shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp),
        sheetMaxWidth = 600.dp, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp,
        dragHandle = { BottomSheetDefaults.DragHandle(width = 32.dp) }
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text(if (exact) "Exact alert times" else "Allow notifications",
                style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(if (exact) "Allow Daylight to send alerts on the minute. Without it, Android may deliver them a few minutes late."
                else "Allow Daylight to remind you about tasks and check-ins, even when the app is closed.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
            Button(onClick = onContinue, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Continue")
            }
            Spacer(Modifier.height(6.dp))
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Not now", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
