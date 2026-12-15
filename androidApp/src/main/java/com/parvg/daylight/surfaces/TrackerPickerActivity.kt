package com.parvg.daylight.surfaces

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.parvg.daylight.DaylightTheme
import com.parvg.daylight.R
import daylight.core.Snapshot
import daylight.core.Tracker
import daylight.core.codec
import daylight.store.openLockedStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TrackerPickerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Daylight)
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val manager = AppWidgetManager.getInstance(this)
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID ||
            manager.getAppWidgetInfo(id)?.provider != ComponentName(this, TrackerReceiver::class.java)) {
            finish()
            return
        }
        enableEdgeToEdge()
        lifecycleScope.launch {
            val widget = TrackerWidget()
            val key = safely { GlanceAppWidgetManager(this@TrackerPickerActivity).getGlanceIdBy(id) }
                ?: return@launch finish()
            val selectedId = widget.getAppWidgetState<Preferences>(this@TrackerPickerActivity, key)[selected]
            val store = openLockedStore(this@TrackerPickerActivity)
            val stream = store.observe().map { codec.decodeFromString<Snapshot>(it) }.flowOn(Dispatchers.IO)
            setContent {
                val snapshot by stream.collectAsStateWithLifecycle(initialValue = null)
                DaylightTheme(snapshot?.settings?.appearance ?: "system") {
                    val choices = snapshot?.tracking?.choices()
                    if (choices != null) TrackerPicker(choices, selectedId) { tracker ->
                        lifecycleScope.launch {
                            val committed = withContext(Dispatchers.IO) {
                                if (store.readSnapshot().tracking?.choices()?.none { it.id == tracker.id } != false)
                                    return@withContext false
                                updateAppWidgetState(this@TrackerPickerActivity, key) { it[selected] = tracker.id }
                                widget.update(this@TrackerPickerActivity, key)
                                scheduleMidnight(this@TrackerPickerActivity)
                                true
                            }
                            if (committed) {
                                setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
                                finish()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun TrackerPicker(choices: List<Tracker>, selectedId: String?, choose: (Tracker) -> Unit) {
    val palette = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = palette.background) {
        Box(Modifier.safeDrawingPadding().fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Text(stringResource(R.string.surface_choose), style = MaterialTheme.typography.headlineMedium)
                if (choices.isEmpty()) Text(stringResource(R.string.surface_no_trackers))
                LazyVerticalGrid(GridCells.Adaptive(142.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(choices, key = { it.id }) { tracker ->
                        val chosen = tracker.id == selectedId
                        Surface(shape = RoundedCornerShape(12.dp),
                            color = if (chosen) palette.surface else palette.surfaceVariant,
                            border = BorderStroke(1.dp, if (chosen) palette.primary else palette.outlineVariant)) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                .selectable(chosen, role = Role.RadioButton) { choose(tracker) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(tracker.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                RadioButton(selected = chosen, onClick = null)
                            }
                        }
                    }
                }
            }
        }
    }
}
