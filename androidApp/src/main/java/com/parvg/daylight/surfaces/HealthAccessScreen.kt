package com.parvg.daylight.surfaces

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.parvg.daylight.DaylightTheme
import com.parvg.daylight.R
import daylight.core.Tracker
import daylight.store.openLockedStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class HealthRationaleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Daylight)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { DaylightTheme { HealthAccessScreen { finish() } } }
    }
}

internal fun openHealthSettings(context: Context) {
    if (safely { context.startActivity(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)); true } != true)
        Toast.makeText(context, R.string.surface_unavailable, Toast.LENGTH_LONG).show()
}

@Composable
fun HealthAccessScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var policy by rememberSaveable { mutableStateOf(false) }
    val back = { if (policy) policy = false else onBack() }
    BackHandler(onBack = back)
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Surface(modifier = Modifier.fillMaxSize(), color = colors.background) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp).padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(15.dp)
            ) {
                IconButton(onClick = back) {
                    Icon(painterResource(R.drawable.surface_back), stringResource(R.string.surface_back))
                }
                Text(stringResource(if (policy) R.string.surface_privacy else R.string.surface_health_title), style = type.headlineMedium)
                if (policy) {
                    Text(stringResource(R.string.surface_offline_policy), style = type.bodyLarge)
                } else {
                    Text(stringResource(R.string.surface_health_body), color = colors.onSurfaceVariant, style = type.bodyLarge)
                    Text(stringResource(R.string.surface_types), Modifier.padding(top = 12.dp),
                        color = colors.onSurfaceVariant, style = type.labelMedium)
                    val rows = rememberHealthRows()
                    Surface(
                        color = colors.surface, shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, colors.outlineVariant)
                    ) {
                        Column {
                            rows.forEachIndexed { index, (type, direction) ->
                                if (index != 0) HorizontalDivider(color = colors.outlineVariant)
                                Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                    Icon(painterResource(type.icon), null, tint = colors.onSurfaceVariant)
                                    Column {
                                        Text(stringResource(type.label), style = MaterialTheme.typography.bodyMedium)
                                        direction?.let { Text(stringResource(it), color = colors.onSurfaceVariant,
                                            style = MaterialTheme.typography.bodySmall) }
                                    }
                                }
                            }
                        }
                    }
                    Text(stringResource(R.string.surface_disconnect), Modifier.padding(top = 12.dp),
                        color = colors.onSurfaceVariant, style = type.labelMedium)
                    Text(stringResource(R.string.surface_disconnect_body), color = colors.onSurfaceVariant)
                    OutlinedButton(onClick = { openHealthSettings(context) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary)) {
                        Text(stringResource(R.string.surface_open_health))
                    }
                    TextButton(onClick = {
                        val url = Uri.parse(context.getString(R.string.surface_privacy_url))
                        if (url.scheme != "https" || url.host.isNullOrBlank() ||
                            safely { context.startActivity(Intent(Intent.ACTION_VIEW, url)); true } != true) policy = true
                    }) { Text(stringResource(R.string.surface_privacy)) }
                }
            }
        }
    }
}

private val HealthType.icon get() = when (this) {
    HealthType.Sleep -> R.drawable.surface_sleep
    HealthType.Fitness -> R.drawable.surface_fitness
    HealthType.Water -> R.drawable.surface_water
    HealthType.Period -> R.drawable.surface_period
}

private val HealthType.label get() = when (this) {
    HealthType.Sleep -> R.string.surface_sleep
    HealthType.Fitness -> R.string.surface_fitness
    HealthType.Water -> R.string.surface_water
    HealthType.Period -> R.string.surface_period
}

/**
 * What each tracker with health sync actually uses (type and direction). Private trackers are left out
 * because this screen opens without the Private lock. With no linked tracker, or no readable library,
 * the four supported types are listed with no direction.
 */
// Display order of the rationale (matches the original design list).
private val rationaleOrder = listOf(HealthType.Sleep, HealthType.Fitness, HealthType.Water, HealthType.Period)

@Composable
private fun rememberHealthRows(): List<Pair<HealthType, Int?>> {
    val context = LocalContext.current
    val linked by produceState<List<Tracker>?>(null) {
        value = withContext(Dispatchers.IO) {
            safely { openLockedStore(context).readSnapshot().tracking?.trackers.orEmpty() }
        }?.filter { (it.healthRead || it.healthWrite) && !it.archived && it.deletedAt == null && !it.isPrivate }.orEmpty()
    }
    // Show the general list until trackers load, so the heading never sits over an empty card.
    val trackers = linked ?: return rationaleOrder.map { it to null }
    val used = trackers.mapNotNull { t -> HealthType.forKind(t.starterKind)?.let { it to t } }
        .groupBy({ it.first }, { it.second })
    if (used.isEmpty()) return rationaleOrder.map { it to null }
    return rationaleOrder.mapNotNull { type ->
        val list = used[type] ?: return@mapNotNull null
        val read = list.any { it.healthRead }
        val write = list.any { it.healthWrite }
        type to if (read && write) R.string.surface_dir_both else if (read) R.string.surface_dir_read else R.string.surface_dir_write
    }
}

internal data class LinkStatus(val access: Access?, val read: Boolean, val write: Boolean)

@Composable
private fun rememberLink(tracker: Tracker, type: HealthType, revision: Int): LinkStatus? {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    var status by remember(tracker.id, type) { mutableStateOf<LinkStatus?>(null) }
    LaunchedEffect(refresh, revision, tracker.healthRead, tracker.healthWrite, tracker.id) {
        status = withContext(Dispatchers.IO) {
            val access = safely { SurfaceServices.environment.health(context)?.access() }
            fun allowed(direction: Char) = tracker.id.isEmpty() || HealthConsent.has(context, tracker.id, direction)
            LinkStatus(access, access != null && type.read in access.granted && allowed('r'),
                access != null && type.write in access.granted && allowed('w'))
        }
    }
    return status
}

@Composable
fun HealthImportStatus(tracker: Tracker) {
    val type = HealthType.forKind(tracker.starterKind) ?: return
    if (!tracker.healthRead && !tracker.healthWrite) return
    val status = rememberLink(tracker, type, 0) ?: return
    HealthStatusText(tracker, status)
}

@Composable
private fun HealthStatusText(tracker: Tracker, status: LinkStatus) {
    val reports by SurfaceServices.imports.collectAsState()
    val strings = buildList {
        if (status.access == null) add(R.string.surface_unavailable)
        else {
            if (tracker.healthRead && !status.read || tracker.healthWrite && !status.write) add(R.string.surface_grant_needed)
            if (tracker.healthRead && status.read) {
                if (HISTORY !in status.access.granted) add(if (reports[tracker.id] == false)
                    R.string.surface_history else R.string.surface_history_limit)
                if (BACKGROUND !in status.access.granted) add(R.string.surface_background)
            }
        }
    }
    strings.forEach { Text(stringResource(it), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Composable
fun HealthLinkControls(tracker: Tracker, onChange: (Tracker) -> Unit) {
    val type = HealthType.forKind(tracker.starterKind) ?: return
    val context = LocalContext.current
    var revision by remember { mutableIntStateOf(0) }
    val status = rememberLink(tracker, type, revision)
    var wantsRead by rememberSaveable { mutableStateOf(false) }
    var wantsWrite by rememberSaveable { mutableStateOf(false) }
    var denied by rememberSaveable { mutableStateOf(false) }
    fun granted(permissions: Set<String>) {
        val read = wantsRead && type.read in permissions
        val write = wantsWrite && type.write in permissions
        denied = (wantsRead && !read) || (wantsWrite && !write)
        if (tracker.id.isNotBlank()) {
            // A pending switch-off has no effect until Save. Keep existing consent on cancellation.
            HealthConsent.set(context, tracker.id, read || status?.read == true, write || status?.write == true)
        }
        onChange(tracker.copy(healthRead = read, healthWrite = write))
        revision++
    }
    val launcher = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) {
        granted(it + status?.access?.granted.orEmpty())
    }
    fun request(read: Boolean, write: Boolean) {
        val access = status?.access ?: return
        wantsRead = read
        wantsWrite = write
        val permissions = access.request(type, read, write)
        if (access.granted.containsAll(permissions)) granted(access.granted)
        else if (safely { launcher.launch(permissions); true } != true) denied = true
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.surface_health), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.surface_health_note), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        listOf(true, false).forEach { read ->
            val selected = if (read) tracker.healthRead else tracker.healthWrite
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(if (read) R.string.surface_read else R.string.surface_write),
                    Modifier.weight(1f).padding(end = 12.dp))
                Switch(checked = selected, enabled = selected || status?.access != null,
                    onCheckedChange = { enabled ->
                        if (enabled) request(read || tracker.healthRead, !read || tracker.healthWrite)
                        else onChange(if (read) tracker.copy(healthRead = false) else tracker.copy(healthWrite = false))
                    })
            }
        }
        if (status != null) {
            HealthStatusText(tracker, status)
            if (status.access != null && ((tracker.healthRead && !status.read) || (tracker.healthWrite && !status.write))) {
                TextButton(onClick = { request(tracker.healthRead, tracker.healthWrite) }) {
                    Text(stringResource(R.string.surface_reconnect))
                }
            }
        }
        if (denied) Text(stringResource(R.string.surface_grant_needed), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { openHealthSettings(context) }) { Text(stringResource(R.string.surface_open_health)) }
    }
}
