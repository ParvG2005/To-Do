@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.parvg.daylight.track

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.parvg.daylight.Planner
import com.parvg.daylight.R
import com.parvg.daylight.OnRelock
import com.parvg.daylight.iconSize
import com.parvg.daylight.kept
import com.parvg.daylight.spoken
import daylight.core.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.ui.platform.LocalContext
import com.parvg.daylight.alerts.DaylightAlerts
import com.parvg.daylight.surfaces.HealthImportStatus
import kotlin.math.roundToInt

@Composable fun TrackerDetail(model:Planner,id:String) = TrackerDetail(model,id,null,null)
@Composable internal fun TrackerDetail(model:Planner,id:String,provided:Map<String,QuickLogView>?,providedMonth:TrackerMonth?) {
    val data=model.state.tracking
    val t=data?.trackers?.firstOrNull { it.id==id && it.deletedAt==null }
    var menu by remember { mutableStateOf(false) }
    var deleting by rememberSaveable(id) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
            IconButton({model.back()}) { Icon(Icons.AutoMirrored.Rounded.ArrowBack,"Back to Track",Modifier.iconSize(),tint=palette.primary) }
            Spacer(Modifier.weight(1f))
            if(t!=null && !t.locked) {
                if(t.isPrivate) {
                    Icon(Icons.Rounded.Lock,null,Modifier.iconSize(15.dp),tint=palette.secondary)
                    Hint(stringResource(R.string.track_private),Modifier.padding(horizontal=6.dp))
                }
                if(!t.archived) TextButton({model.sheet("trackEdit/$id")}) { Text("Edit") }
                Box {
                    IconButton({menu=true}) { Icon(Icons.Rounded.MoreVert,stringResource(R.string.track_options),Modifier.iconSize()) }
                    DropdownMenu(menu,{menu=false}) {
                        if(t.active) {
                            DropdownMenuItem({Text(stringResource(R.string.track_edited))},{menu=false;model.sheet("trackEdit/$id")})
                            DropdownMenuItem({Text(stringResource(R.string.track_excuses))},{menu=false;model.sheet("trackExcuse/$id")})
                        }
                        DropdownMenuItem({Text(if(t.archived) "Unarchive" else "Archive")},{
                            menu=false
                            if(model.send(SaveTracker(t.copy(archived=!t.archived)),if(t.archived) "Tracker unarchived" else "Tracker archived")) model.back()
                        })
                        DropdownMenuItem({Text(stringResource(R.string.track_delete),color=palette.error)},{menu=false;deleting=true})
                    }
                }
            }
        }
        if(t==null) { Hint(stringResource(R.string.track_unavailable),Modifier.padding(20.dp));return@Column }
        if(t.locked) {
            Column(Modifier.padding(20.dp)) {
                Text("Private tracker",style=fonts.headlineMedium)
                TrackAction(stringResource(R.string.track_unlock)) {model.unlock()}
            }
            return@Column
        }
        val entries=remember(data.entries,id) {
            data.entries.filter { it.trackerId==id && it.deletedAt==null }.sortedByDescending { it.at }
        }
        val p=data.stats(id)
        val excuses=remember(data.excuses,id) {data.excuses.filter { it.trackerId==null || it.trackerId==id }}
        val quick=(provided ?: model.quickLogs() ?: return@Column)[id]
        var month by rememberSaveable(id) { mutableStateOf(YearMonth.from(model.today)) }
        var day by rememberSaveable(id) { mutableStateOf<LocalDate?>(null) }
        val view=providedMonth ?: model.kept("trackerMonth" to (id to month)) { model.store.monthOf(id,month) ?: TrackerMonth(id,month.toString(),"",emptyList(),null) }
        OnRelock(model) {day=null}
        day?.let { DaySheet(model,t,it) {day=null} }
        Box(Modifier.fillMaxSize()) {
            LazyColumn(modifier=Modifier.fillMaxSize(),contentPadding=PaddingValues(start=20.dp,end=20.dp,top=8.dp,bottom=96.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)) {
                item {
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        val color=trackerColor(t.color)
                        Box(Modifier.size(42.dp).background(color.copy(alpha=.14f),CircleShape),contentAlignment=Alignment.Center) {
                            Icon(t.glyph,null,tint=color)
                        }
                        Text(t.name,style=fonts.headlineLarge)
                    }
                }
                if(t.goal!=null) item { GoalSummary(t,p) }
                if(quick!=null && t.active && !quick.sheet) item { LogButtons(model,t,quick) }
                if(t.starterKind=="period") item { CycleSummary(model,t,p,entries) }
                if(t.starterKind=="medication") item { DoseRows(model,t,p) }
                item { HistoryChart(model,t,entries,excuses) { date,year -> if(year) month=YearMonth.from(date) else day=date } }
                item { MonthHistory(model,t,month,view,{month=it}) {day=it} }
                if(t.active) item { DetailSettings(model,t,excuses,quick) }
                item {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        TrackSection(stringResource(R.string.track_recent))
                        Spacer(Modifier.weight(1f))
                        Hint(entries.size.toString())
                    }
                }
                if(entries.isEmpty()) item { Hint(stringResource(R.string.track_empty_chart)) }
                items(entries,key={it.id}) { entry -> EntryRow(model,t,entry) }
            }
            if(t.active) ExtendedFloatingActionButton(onClick={model.openLog(t)},
                modifier=Modifier.align(Alignment.BottomEnd).padding(16.dp),shape=CircleShape,
                containerColor=palette.primary,contentColor=palette.onPrimary,
                icon={Icon(Icons.Rounded.Add,null)},text={Text(if(t.starterKind=="fitness") "Log workout" else "Log")})
        }
        if(deleting) ConfirmDelete("Move ${t.name} to Trash?","Its entries can be restored with the tracker.",{deleting=false}) {
            if(model.send(DeleteTracker(id),"Tracker moved to Trash")) model.back()
        }
    }
}

@Composable private fun GoalSummary(t:Tracker,p:TrackProgress) {
    val g=t.goal ?: return
    val period=when(g.period) { "week" -> "This week"; "month" -> "This month"; "custom" -> "${p.start} – ${p.end}"; else -> "Today" }
    val ended=p.missed+p.completed
    val rate=if(ended==0) "—" else "${(p.completed*100.0/ended).roundToInt()}%"
    val suffix=when {
        g.fieldId!=null -> ""
        t.starterKind=="fitness" -> " workouts"
        else -> " entries"
    }
    val label=(if(g.atMost) "At most " else "")+t.amount(g.target)+suffix+if(g.period=="custom") "" else " / ${g.period}"
    Text(label,Modifier.spoken(label).background(palette.primaryContainer,CircleShape).padding(horizontal=12.dp,vertical=4.dp),
        style=fonts.labelMedium,color=palette.primary)
    Spacer(Modifier.height(12.dp))
    TrackBox {
        Row(Modifier.padding(16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)) {
            ProgressRing(t,p,70)
            Column(Modifier.weight(1f)) {
                Hint(period)
                Text(t.ratio(p),Modifier.spoken(t.ratio(p)),style=fonts.headlineSmall)
                if(g.period!="custom") {
                    val noun=if(p.streak==1) g.period else g.period+"s"
                    Hint("Current streak ${p.streak} $noun · Best ${p.best}")
                    Hint("$rate completed · ${p.missed} missed")
                } else if(ended>0) Hint(if(p.completed>0) "Goal met" else "Goal missed")
            }
        }
    }
}

@Composable private fun DetailSettings(model:Planner,t:Tracker,excuses:List<Excuse>,quick:QuickLogView?) {
    val context=LocalContext.current
    val alertState by DaylightAlerts.state.collectAsState()
    val reasons=remember(alertState,t) { t.alerts.mapNotNull { DaylightAlerts.reason(context,t.id,it.id,"tracker") }.distinct() }
    TrackBox {
        if(quick!=null) ChoiceRows(model,t,quick)
        TrackLine(stringResource(R.string.track_excuses),modifier=Modifier.clickable {model.sheet("trackExcuse/${t.id}")}) {
            Hint(if(excuses.isEmpty()) "None" else "${excuses.size} saved")
            Icon(Icons.Rounded.ChevronRight,null,Modifier.iconSize(),tint=palette.secondary)
        }
        HorizontalDivider(color=palette.outlineVariant)
        TrackLine(stringResource(R.string.track_notifications),reasons.takeIf { it.isNotEmpty() }?.joinToString(" · "),
            Modifier.clickable { model.sheet("trackEdit/${t.id}") }) {
            Hint(if(t.alerts.isEmpty()) "Off" else t.repeatRule?.times.orEmpty().joinToString { model.clock(it) },
                Modifier.widthIn(max=158.dp))
            Icon(Icons.Rounded.ChevronRight,null,Modifier.iconSize(),tint=palette.secondary)
        }
        if(t.starterKind in setOf("fitness","sleep","water","period")) {
            HorizontalDivider(color=palette.outlineVariant)
            TrackLine("Health Connect",modifier=Modifier.clickable {model.sheet("trackEdit/${t.id}")}) {
                Hint(if(t.healthRead || t.healthWrite) "On" else "Off")
                Icon(Icons.Rounded.ChevronRight,null,Modifier.iconSize(),tint=palette.secondary)
            }
            HealthImportStatus(t)
        }
    }
}

@Composable private fun EntryRow(model:Planner,t:Tracker,e:TrackEntry) {
    val local=Instant.ofEpochMilli(e.at).atZone(ZoneId.of(e.zone))
    val day=LocalDate.parse(e.day)
    val date=if(day==model.now.toLocalDate()) "Today" else day.label(if(day.year==model.now.year) "EEE d MMM" else "d MMM yyyy")
    val summary=t.summary(model,e.values)
    val linked=if(e.source=="task") model.state.tasks.find { it.id==e.sourceId?.substringBefore("@") }?.title else null
    TrackBox(Modifier.clip(panelShape).clickable(enabled=t.active) {model.sheet("trackEntry/${t.id}/${e.id}")}) {
        Row(Modifier.padding(14.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            Icon(t.glyph,null,Modifier.iconSize(19.dp),tint=trackerColor(t.color))
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Text(summary,style=fonts.titleMedium)
                Hint("$date · ${model.clock(local.toLocalTime().toString())}")
                if(e.source=="task") Hint(linked?.let { "Logged from task “$it”" } ?: "Logged from a task")
                if(e.source=="health") Hint("Health Connect")
                if(e.history.isNotEmpty()) Hint("Edited · View history")
            }
            if(t.active) Icon(Icons.Rounded.ChevronRight,null,Modifier.iconSize(19.dp),tint=palette.secondary)
        }
    }
}
