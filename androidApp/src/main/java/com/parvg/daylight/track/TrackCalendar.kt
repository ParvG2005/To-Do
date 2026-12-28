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
import com.parvg.daylight.HoldDraft
import com.parvg.daylight.Planner
import com.parvg.daylight.R
import com.parvg.daylight.iconSize
import daylight.core.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import java.time.temporal.ChronoUnit

@Composable internal fun ColumnScope.ExcusedDays(model:Planner,t:Tracker?,close:()->Unit) {
    val data=model.state.tracking ?: return
    val today=model.now.toLocalDate()
    var all by rememberSaveable {mutableStateOf(t==null)}
    var adding by rememberSaveable {mutableStateOf(false)}
    var start by rememberSaveable {mutableStateOf(today)}
    var end by rememberSaveable {mutableStateOf(today)}
    var note by rememberSaveable {mutableStateOf("")}
    val trackerId=if(all) null else t?.id
    val ranges=data.excuses.filter { it.trackerId==trackerId }.sortedByDescending {it.start}
    val effective=if(all) ranges else ranges+data.excuses.filter {it.trackerId==null}
    val logged=remember(data.entries,trackerId) {
        data.entries.filter { it.deletedAt==null && (trackerId==null || it.trackerId==trackerId) }.map { it.day }.toSet()
    }
    HoldDraft(model,{adding && note.isNotBlank()}) {t?.isPrivate==true}
    SheetTitle(model,stringResource(R.string.track_excuses),cancel=close)
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Hint(stringResource(R.string.track_excuse_note))
        if(t!=null) Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            TrackChip("This tracker",!all) {all=false}
            TrackChip("All trackers",all) {all=true}
        }
        if(adding) {
            TrackBox {
                TrackDate(model,start,"From") {start=it;if(end<start) end=start}
                TrackDate(model,end,"Through") {end=it}
                TrackInput("Note (optional)",note,Modifier.padding(horizontal=12.dp),multiline=true) {note=it}
                Row(Modifier.padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
                    TextButton({adding=false}) {Text(stringResource(R.string.track_cancel))}
                    Spacer(Modifier.weight(1f))
                    Button({
                        if(model.send(ExcuseDays(start.toString(),end.toString(),trackerId,note.trim()),"Excused days added")) {
                            adding=false;note=""
                        }
                    },enabled=end>=start,shape=panelShape) {Text("Save range")}
                }
                if(end<start) Text("The end must be on or after the start.",color=palette.error,modifier=Modifier.padding(10.dp))
            }
        }
        MonthGrid(model,logged,excuses=effective,selected=if(adding) start else null) {day ->
            start=day;end=day;adding=true
        }
        Row(verticalAlignment=Alignment.CenterVertically) {
            TrackSection("Ranges")
            Spacer(Modifier.weight(1f))
            Hint(ranges.size.toString())
        }
        if(ranges.isNotEmpty()) TrackBox {
            ranges.forEachIndexed { index,r ->
                if(index>0) HorizontalDivider(color=palette.outlineVariant)
                val first=LocalDate.parse(r.start)
                val last=LocalDate.parse(r.end)
                val count=ChronoUnit.DAYS.between(first,last)+1
                val whenText=if(count==1L) first.label()+" · 1 day" else first.label("d MMM")+" – "+last.label()+" · $count days"
                TrackLine(r.note.ifBlank { "Excused" },whenText) {
                    TextButton({model.send(RemoveExcuse(r.id),"Excuse removed")}) {Text(stringResource(R.string.track_remove))}
                }
            }
        }
        if(!adding) OutlinedButton({start=today;end=today;adding=true},
            modifier=Modifier.fillMaxWidth().heightIn(min=50.dp),shape=panelShape) {
            Icon(Icons.Rounded.Add,null)
            Text("Add excused days")
        }
        Spacer(Modifier.height(26.dp))
    }
}

private fun Tracker.flowDays(entries:List<TrackEntry>):Set<String> {
    val flow=fields.find {it.role=="periodFlow"} ?: return emptySet()
    return entries.filter {entry ->
        entry.values.any {v -> v.fieldId==flow.id && v.choices.any { it in setOf("light","medium","heavy") }}
    }.mapTo(mutableSetOf()) {it.day}
}

@Composable internal fun CycleSummary(model:Planner,t:Tracker,p:TrackProgress,entries:List<TrackEntry>) {
    val today=model.now.toLocalDate()
    val flow=remember(t,entries) { t.flowDays(entries).map {LocalDate.parse(it)}.sorted() }
    val recent=flow.filterIndexed {i,d -> i==0 || ChronoUnit.DAYS.between(flow[i-1],d)>=3}.lastOrNull()
    val estimate=p.cycle
    TrackBox {
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            if(recent!=null) {
                Text("Day ${ChronoUnit.DAYS.between(recent,today)+1}"+(estimate?.let { " · Estimate ${it.average} days" } ?: ""),style=fonts.headlineSmall)
            }
            CycleLabels(estimate)
            Hint(stringResource(R.string.track_cycle_note))
            if(t.active) TextButton({model.sheet("trackCycle/${t.id}")}) {
                Icon(Icons.Rounded.DateRange,null);Text(" Cycle calendar")
            }
        }
    }
}

@Composable private fun CycleLabels(estimate:CycleEstimate?) {
    if(estimate==null) {
        Hint("Log three period starts to see estimates.")
        return
    }
    fun date(value:String) = LocalDate.parse(value).label("d MMM")
    val next=if(estimate.earliest==estimate.latest) date(estimate.next) else date(estimate.earliest)+" – "+date(estimate.latest)
    Text("Next period · Estimate $next",style=fonts.titleMedium,color=trackerColor("rose"))
    Hint("Fertile window · Estimate ${date(estimate.fertileStart)} – ${date(estimate.fertileEnd)}")
    Hint("Ovulation · Estimate ${date(estimate.ovulation)}")
}

@Composable internal fun ColumnScope.CycleCalendar(model:Planner,t:Tracker) {
    val book=model.state.tracking ?: return
    val now=model.now.toLocalDate()
    val entries=remember(book.entries,t.id) {book.entries.filter {it.trackerId==t.id && it.deletedAt==null}}
    var day by rememberSaveable {mutableStateOf(now)}
    val estimate=book.stats(t.id).cycle
    SheetTitle(model,"Cycle calendar")
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        MonthGrid(model,entries.map {it.day}.toSet(),flow=t.flowDays(entries),cycle=estimate,selected=day) {day=it}
        CycleLabels(estimate)
        Hint(stringResource(R.string.track_cycle_note))
        TrackSection(day.label("EEE d MMM"))
        entries.filter { it.day==day.toString() }.forEach { e ->
            TrackLine(t.summary(model,e.values),modifier=Modifier.clickable {model.sheet("trackEntry/${t.id}/${e.id}")}) {
                Icon(Icons.Rounded.Edit,"Edit entry",Modifier.iconSize())
            }
        }
        TrackAction("Log ${day.label("d MMM")}",enabled=day<=now) { model.sheet("trackDay/${t.id}/$day") }
        if(t.isPrivate) Hint("Hidden from widgets · Notifications say “Daylight reminder”")
        Spacer(Modifier.height(24.dp))
    }
}

@Composable private fun MonthGrid(model:Planner,logged:Set<String>,excuses:List<Excuse> = emptyList(),
    flow:Set<String> = emptySet(),cycle:CycleEstimate?=null,selected:LocalDate?=null,choose:(LocalDate)->Unit) {
    val today=model.now.toLocalDate()
    var first by rememberSaveable {mutableStateOf((selected ?: today).withDayOfMonth(1))}
    val firstCell=first.beginningOfWeek(model)
    val weeks=(ChronoUnit.DAYS.between(firstCell,first).toInt()+first.lengthOfMonth()+6)/7
    val rose=trackerColor("rose")
    val plum=trackerColor("purple")
    val moss=palette.tertiary
    TrackBox {
        Column(Modifier.padding(horizontal=10.dp,vertical=12.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(first.label("MMMM yyyy"),Modifier.weight(1f).clickable {first=today.withDayOfMonth(1)},style=fonts.titleMedium)
                IconButton({first=first.minusMonths(1)}) {Icon(Icons.Rounded.ChevronLeft,"Previous month",Modifier.iconSize(),tint=palette.primary)}
                IconButton({first=first.plusMonths(1)}) {Icon(Icons.Rounded.ChevronRight,"Next month",Modifier.iconSize(),tint=palette.primary)}
            }
            Row {
                repeat(7) {i -> Text(firstCell.plusDays(i.toLong()).label("EEEEE"),Modifier.weight(1f),
                    textAlign=TextAlign.Center,color=palette.secondary,style=fonts.labelMedium)}
            }
            repeat(weeks) {week ->
                Row(Modifier.fillMaxWidth()) {
                    repeat(7) {column ->
                        val date=firstCell.plusDays((week*7+column).toLong())
                        if(date.month!=first.month) Spacer(Modifier.weight(1f))
                        else {
                            val raw=date.toString()
                            val excused=excuses.any {raw in it.start..it.end}
                            val loggedFlow=raw in flow
                            val fertile=cycle!=null && raw in cycle.fertileStart..cycle.fertileEnd
                            val predicted=cycle!=null && raw in cycle.earliest..cycle.latest
                            val colors=palette
                            val mark=when {
                                date==selected || date==today -> colors.primary
                                predicted -> rose
                                fertile -> plum
                                else -> Color.Transparent
                            }
                            val spoken=listOfNotNull(date.label(),if(date==today) "Today" else null,
                                if(loggedFlow) "Logged period" else if(raw in logged) "Logged" else null,
                                if(excused) "Excused" else null,if(fertile) "Fertile window estimate" else null,
                                if(predicted) "Next period estimate" else null).joinToString(", ")
                            Box(Modifier.weight(1f).heightIn(min=44.dp).padding(1.dp).clip(RoundedCornerShape(10.dp))
                                .clickable {choose(date)}.semantics {contentDescription=spoken;this.selected=date==selected}
                                .drawBehind {
                                    if(loggedFlow) drawRect(rose.copy(alpha=.35f))
                                    if(excused) hatch(moss.copy(alpha=.2f))
                                    if(mark!=Color.Transparent) drawRoundRect(mark,cornerRadius=androidx.compose.ui.geometry.CornerRadius(10.dp.toPx()),
                                        style=Stroke(width=3.dp.toPx(),pathEffect=if(date!=today && date!=selected && (predicted || fertile))
                                            PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(),4.dp.toPx())) else null))
                                    if(raw in logged && !loggedFlow) drawCircle(moss,2.dp.toPx(),androidx.compose.ui.geometry.Offset(size.width/2,size.height-5.dp.toPx()))
                                },contentAlignment=Alignment.Center) {
                                Text(date.dayOfMonth.toString(),style=fonts.labelLarge)
                            }
                        }
                    }
                }
            }
            HorizontalDivider(Modifier.padding(vertical=10.dp),color=palette.outlineVariant)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                if(flow.isNotEmpty() || cycle!=null) {
                    Text("■ Logged period",color=rose,style=fonts.labelSmall)
                    Text("□ Fertile window (estimate)",color=plum,style=fonts.labelSmall)
                    Text("□ Next period (estimate)",color=rose,style=fonts.labelSmall)
                } else {
                    Box(Modifier.size(16.dp).drawBehind {hatch(moss.copy(alpha=.4f))})
                    Hint("Excused")
                    Text("• Logged",color=moss,style=fonts.bodySmall)
                }
            }
        }
    }
}
