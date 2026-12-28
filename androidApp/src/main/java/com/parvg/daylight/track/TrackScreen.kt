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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.parvg.daylight.Planner
import com.parvg.daylight.R
import com.parvg.daylight.TitleBar
import com.parvg.daylight.iconSize
import com.parvg.daylight.reachRight
import daylight.core.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material.icons.automirrored.rounded.ShowChart

internal fun Planner.viewTracker(t:Tracker) {
    if (t.locked) unlock { open("tracker/${t.id}") }
    else open("tracker/${t.id}")
}

@Composable fun TrackScreen(model:Planner) = TrackScreen(model,null)
@Composable internal fun TrackScreen(model:Planner,provided:Map<String,QuickLogView>?) {
    val data = model.state.tracking ?: return
    val quick = provided ?: model.quickLogs()
    // Favourites first, each group in the person's own order.
    val items = data.activeItems.sortedByDescending { quick?.get(it.id)?.favorite==true }
    val recent = remember(data.entries,model.today) {
        val day=model.today.toString()
        data.entries.asSequence().filter { it.deletedAt==null && it.day==day }
            .groupBy { it.trackerId }.mapValues { (_,logs) -> logs.maxBy { it.at } }
    }
    val columns = if (LocalDensity.current.fontScale > 1.45f) 1 else 2
    var menu by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize().testTag("tracker-grid"),contentPadding=PaddingValues(start=20.dp,end=20.dp,top=8.dp,bottom=24.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item {
            // The avatar stands where it does on the other main screens, past the padding of this list.
            TitleBar(model,Modifier.reachRight(12.dp),title={Text(stringResource(R.string.track_title),style=fonts.headlineMedium)},actions={
                Box {
                    IconButton({menu=true}) { Icon(Icons.Rounded.MoreVert,stringResource(R.string.track_options),Modifier.iconSize()) }
                    DropdownMenu(menu,{menu=false}) {
                        DropdownMenuItem({Text(stringResource(R.string.track_new))},{menu=false;model.sheet("trackNew")})
                        DropdownMenuItem({Text(stringResource(R.string.track_all_excused))},{menu=false;model.sheet("trackExcuse")})
                        DropdownMenuItem({Text(stringResource(R.string.track_archive))},{menu=false;model.open("archive")})
                        DropdownMenuItem({Text(stringResource(R.string.track_settings))},{menu=false;model.open("settings")})
                        HorizontalDivider()
                        DropdownMenuItem({Text(stringResource(R.string.track_undo))},{menu=false;model.send(Undo)},enabled=model.state.canUndo)
                        DropdownMenuItem({Text(stringResource(R.string.track_redo))},{menu=false;model.send(Redo)},enabled=model.state.canRedo)
                    }
                }
            })
        }
        if (items.isEmpty()) item {
            TrackBox {
                Column(Modifier.fillMaxWidth().padding(horizontal=22.dp,vertical=36.dp),
                    horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.ShowChart,null,Modifier.size(60.dp).background(palette.primaryContainer,CircleShape)
                        .padding(15.dp),tint=palette.primary)
                    Text(stringResource(R.string.track_empty),style=fonts.headlineMedium,textAlign=TextAlign.Center)
                    Text(stringResource(R.string.track_start),color=palette.secondary,textAlign=TextAlign.Center)
                }
            }
        } else item { TrackSection(stringResource(R.string.track_today)) }
        // Locked trackers all read "Private". Number them so two tiles can be told apart before unlocking.
        val locked = items.filter { it.locked }
        // The tiles wait for their buttons and their order, so that nothing moves under a finger.
        if (quick!=null) items(items.chunked(columns),key={row-> row.first().id}) { row ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                for (tracker in row) TrackerTile(model,tracker,data.stats(tracker.id),recent[tracker.id],quick[tracker.id],Modifier.weight(1f).fillMaxHeight(),
                    if (locked.size > 1 && tracker.locked) "${tracker.name} ${locked.indexOf(tracker)+1}" else tracker.name)
                if (row.size < columns) Spacer(Modifier.weight(1f))
            }
        }
        if (items.any { !it.locked }) item { WeeklyOverview(model,data,items) }
        item {
            OutlinedButton(onClick={model.sheet("trackNew")},modifier=Modifier.fillMaxWidth().heightIn(min=54.dp),shape=panelShape,
                border=BorderStroke(1.dp,palette.outlineVariant)) {
                Icon(Icons.Rounded.Add,null)
                Text(stringResource(R.string.track_new))
            }
        }
    }
}

@Composable private fun TrackerTile(model:Planner,t:Tracker,p:TrackProgress,latest:TrackEntry?,view:QuickLogView?,modifier:Modifier,name:String=t.name) {
    val action = stringResource(R.string.track_log,name)
    val detail = "View $name details"
    TrackBox(modifier.testTag("tracker-tile/"+t.id).clip(panelShape).combinedClickable(
        onClickLabel=if(t.locked) "Unlock" else action,
        onClick={model.openLog(t,true)},onLongClickLabel=action,onLongClick={model.openLog(t)}
    )) {
        Column(Modifier.fillMaxWidth().heightIn(min=144.dp).padding(start=12.dp,end=4.dp,top=5.dp,bottom=12.dp),
            verticalArrangement=Arrangement.SpaceBetween) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Icon(t.glyph,null,Modifier.iconSize(),tint=if(t.locked) palette.secondary else trackerColor(t.color))
                if (view?.favorite==true) Icon(Icons.Rounded.Star,"Favourite",Modifier.padding(start=6.dp).iconSize(16.dp),tint=palette.secondary)
                Spacer(Modifier.weight(1f))
                if (p.met && t.goal!=null && !t.locked) {
                    Icon(Icons.Rounded.CheckCircle,"Goal met",Modifier.iconSize(18.dp),tint=palette.tertiary)
                }
                IconButton({model.viewTracker(t)}) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,detail,Modifier.iconSize(),tint=palette.secondary)
                }
            }
            val ring = t.goal!=null
            val stack = LocalDensity.current.fontScale > 1.2f
            if (stack && ring) ProgressRing(t,p,34)
            Row(Modifier.fillMaxWidth().padding(end=8.dp,top=10.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                if (!stack && ring) ProgressRing(t,p,40,bold=true)
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                    Text(name,style=fonts.titleMedium)
                    if (!t.locked) {
                        Hint(t.ratio(p))
                        if(latest!=null && t.quickField==null) {
                            Text(t.summary(model,latest.values),maxLines=2,
                                overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                color=palette.secondary,style=fonts.bodySmall)
                        }
                        if (p.streak>0 && t.goal?.period!="custom") Hint("${p.streak} ${t.goal?.period}"+if(p.streak==1) " streak" else "s in a row")
                    }
                }
            }
            if (view!=null) LogButtons(model,t,view,Modifier.padding(end=8.dp,top=8.dp),columns=2)
        }
    }
}

@Composable private fun WeeklyOverview(model:Planner,data:TrackData,items:List<Tracker>) {
    val start = model.now.toLocalDate().beginningOfWeek(model)
    val counts = remember(data.entries,start) { data.entries.filter { it.deletedAt==null && it.day>=start.toString() }
        .groupBy { it.trackerId }.mapValues { (_,entries)->entries.groupBy { it.day } } }
    TrackSection(stringResource(R.string.track_week))
    // Filled dots use the same goal rule as streaks; a ring is a logged day without a met daily goal.
    Hint("● Goal met  ○ Logged  ◌ Excused")
    Spacer(Modifier.height(10.dp))
    TrackBox {
        items.filterNot { it.locked }.forEachIndexed { index,t ->
            if(index>0) HorizontalDivider(color=palette.outlineVariant)
            val entries = counts[t.id].orEmpty()
            val p = data.stats(t.id)
            TrackLine(t.name,if(t.goal?.period=="week") t.ratio(p) else "${entries.size} of 7 days logged",Modifier.clickable { model.viewTracker(t) }) {
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    val tint = trackerColor(t.color)
                    val neutral = palette.secondary
                    for (state in t.weekDots(p,start,entries)) {
                        val dot = Modifier.size(9.dp)
                        when (state) {
                            WeekDot.Met -> Box(dot.background(tint,CircleShape))
                            WeekDot.Logged -> Box(dot.border(1.5.dp,tint,CircleShape))
                            WeekDot.Excused -> androidx.compose.foundation.Canvas(dot) {
                                drawCircle(neutral,size.minDimension/2-0.5.dp.toPx(),style=androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx(),
                                    pathEffect=androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(),2.dp.toPx()))))
                            }
                            WeekDot.None -> Box(dot.background(palette.surfaceVariant,CircleShape))
                        }
                    }
                }
            }
        }
    }
}

/** The trackers to check in on today. */
internal fun Planner.checkIns() = state.tracking?.let { data -> data.activeItems.filter { data.stats(it.id).due } }.orEmpty()
/** Of those, the ones with a dose to answer. */
internal fun Planner.dosesDue(due:List<Tracker>) = due.filter { !it.locked && it.starterKind=="medication" && state.tracking?.stats(it.id)?.doses.orEmpty().isNotEmpty() }

/** One check-in in Today's strip. As with all-day items the pill is drawn inside a 48 dp target. */
@Composable internal fun CheckInPill(model:Planner,t:Tracker) {
    val p = model.state.tracking?.stats(t.id) ?: return
    Box(Modifier.clip(CircleShape).combinedClickable(onClick={ model.openLog(t,true) },onLongClick={ model.openLog(t) })) {
        Spacer(Modifier.matchParentSize().padding(vertical=6.dp).background(palette.surface,CircleShape)
            .border(1.dp,palette.outlineVariant,CircleShape))
        Row(Modifier.heightIn(min=48.dp).padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            if(t.locked) Icon(Icons.Rounded.Lock,null,Modifier.iconSize(18.dp))
            else if(t.goal!=null) ProgressRing(t,p,21)
            Text(t.name,style=fonts.labelLarge)
            if (!t.locked) Hint(if (t.goal!=null) t.ratio(p) else p.todayCount.toString())
        }
    }
}

@Composable internal fun DoseRows(model:Planner,t:Tracker,p:TrackProgress) {
    if (p.doses.isEmpty()) return
    TrackBox {
        p.doses.forEach { dose ->
            val answers:@Composable ()->Unit={
                for (taken in listOf(true,false)) {
                    TrackChip(stringResource(if(taken) R.string.track_taken else R.string.track_skipped),dose.taken==taken) {
                        // A dose that has its answer opens it, so a correction keeps the rest of what was saved.
                        val saved=if(dose.taken==null) null else model.state.tracking?.entries?.find { it.trackerId==t.id && it.sourceId==dose.occurrenceId && it.deletedAt==null }
                        if(saved!=null) return@TrackChip model.sheet("trackEntry/${t.id}/${saved.id}")
                        val inputs=t.fields.filterNot { it.hidden || it.type=="derived" }.mapNotNull { f->
                            when(f.role) {
                                "medicationTaken" -> TrackValue(f.id,taken.toString())
                                "scheduledTime" -> TrackValue(f.id,dose.time)
                                else -> f.defaultValue?.let { TrackValue(f.id,it) }
                            }
                        }
                        if (runCatching { TrackMath.values(t,inputs) }.isFailure) {
                            model.sheet("trackLog/${t.id}/${dose.occurrenceId}/${dose.alertId}/$taken")
                        } else {
                            val what="Log the ${model.clock(dose.time)} dose as ${if(taken) "taken" else "skipped"}"
                            val again=model.state.tracking?.repeated(t,inputs,model.clock().toInstant().toEpochMilli(),dose.occurrenceId)
                            model.ask(t.name,if(again==null) "$what?" else "You logged a dose a few minutes ago. $what too?","Log dose") {
                                model.send(LogEntry(t.id,inputs,occurrenceId=dose.occurrenceId,alertId=dose.alertId),"Dose logged")
                            }
                        }
                    }
                }
            }
            // Looks like a TrackLine. The answers go below a name that has no room beside them, instead of breaking it inside a word.
            FlowRow(Modifier.fillMaxWidth().heightIn(min=52.dp).padding(horizontal=14.dp,vertical=6.dp),
                horizontalArrangement=Arrangement.SpaceBetween,itemVerticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.padding(end=10.dp)) { Text(t.name,style=fonts.titleMedium);Hint(model.clock(dose.time)) }
                Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) { answers() }
            }
        }
    }
}

@Composable fun TrackLinkEditor(model:Planner,taskId:String) {
    val book = model.state.tracking ?: return
    val link = book.links.find { it.taskId==taskId }
    val linked = book.trackers.find { it.id==link?.trackerId }
    var picking by remember { mutableStateOf(false) }
    TrackSection("Tracker")
    TrackBox {
        TrackLine(when {
            linked==null -> "Link a tracker"
            linked.locked -> "Private tracker"
            !linked.active -> "${linked.name} · Unavailable"
            else -> linked.name
        }, if(linked?.active==true && !linked.locked) linked.summary(model,link?.values.orEmpty()) else null,
            Modifier.clickable {
                when {
                    linked==null -> picking = true
                    linked.locked -> model.unlock()
                    linked.active -> model.sheet("trackLog/${linked.id}")
                    else -> picking = true
                }
            }) {
            Box {
                IconButton({picking=true}) { Icon(Icons.Rounded.MoreVert,"Linked tracker options",Modifier.iconSize()) }
                DropdownMenu(picking,{picking=false}) {
                    if(linked!=null) DropdownMenuItem({Text("Unlink")},{
                        picking=false
                        if (linked.locked) model.unlock { model.send(LinkTracker(taskId),"Tracker unlinked") }
                        else model.send(LinkTracker(taskId),"Tracker unlinked")
                    })
                    book.activeItems.forEach { t ->
                        DropdownMenuItem({Text(t.name)},{
                            picking=false
                            if(t.locked) model.unlock { model.sheet("trackLink/${t.id}/$taskId") }
                            else model.sheet("trackLink/${t.id}/$taskId")
                        })
                    }
                    if(book.activeItems.isEmpty()) DropdownMenuItem({Text(stringResource(R.string.track_new))},{
                        picking=false;model.sheet("trackNew")
                    })
                }
            }
        }
    }
}

@Composable fun ArchivedTrackers(model:Planner) {
    val trackers = model.state.tracking?.trackers.orEmpty().filter { it.archived && it.deletedAt==null }
    if(trackers.isEmpty()) return
    TrackSection("Trackers")
    TrackBox {
        trackers.forEach { t ->
            TrackLine(t.name) {
                if (t.locked) TextButton({model.unlock()}) { Text(stringResource(R.string.track_unlock)) }
                else TextButton({model.send(SaveTracker(t.copy(archived=false)),"Tracker restored")}) { Text("Unarchive") }
            }
        }
    }
}
