package com.parvg.daylight

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import daylight.core.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import com.parvg.daylight.alerts.DaylightAlerts
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextAlign
import com.parvg.daylight.track.TrackerCheckIns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable fun TodayScreen(model:Planner,provided:Plan?=null) {
    val date=model.today
    val plan by produceState<Plan?>(provided,date,model.state,model.now.toEpochSecond()/60,provided) {
        if(provided!=null){value=provided;return@produceState}
        value=withContext(Dispatchers.Default){model.schedule(date)}
    }
    // Same summary as iOS and the Plan › Day header: "3h 40m planned · 2 due". Plan.due is the shared
    // definition: every deadline plus date-only occurrences, so it matches the All day list.
    val summary=plan?.let{" · ${duration(it.minutes)} planned · ${it.due} due"}.orEmpty()
    Column {
        Box(Modifier.keepClearOfOrb(model)) {
            Header("Today",subtitle=date.format(DateTimeFormatter.ofPattern("EEE d MMM"))+summary) {
                Action(Icons.Rounded.Settings,"Settings"){model.open("settings")}
                Menu(options=listOf<Pair<String,()->Unit>>("Search" to {model.open("search")})+
                    (if(model.state.templates.isNotEmpty())listOf<Pair<String,()->Unit>>("Start from template" to {model.open("templates")}) else emptyList())+model.history())
            }
        }
        plan?.let { DayAgenda(model,date,it,true) }
    }
}

/** A saved choice wins. Otherwise a short overdue list is shown and a long one (more than 3) starts collapsed. */
internal fun overdueExpanded(saved:Boolean?,count:Int)=saved ?: (count<=3)

@Composable fun DayAgenda(model:Planner,date:LocalDate,plan:Plan,today:Boolean=false) {
    val day=plan.days.firstOrNull{it.date==date.toString()}?:return
    val all=day.events.filter { !it.locked && (it.start.time==null || it.kind=="deadline") }
    // Overdue starts collapsed once it would push today's items down; the user's own choice sticks.
    val prefs=remember(model){model.app.getSharedPreferences("today",0)}
    var overdueChoice by remember{mutableStateOf(if(prefs.contains("overdueExpanded"))prefs.getBoolean("overdueExpanded",true) else null)}
    val expanded=overdueExpanded(overdueChoice,plan.overdue.size)
    // While locked, only Private work blocks are drawn (untitled); locked deadlines count only in Month density (DESIGN).
    val timed=day.events.filter { it.start.time!=null && !(it.locked && it.kind=="deadline") }
    val unscheduled=plan.unscheduled.mapNotNull(model::item)
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(start=20.dp,end=20.dp,bottom=16.dp+orbClearance(model))){
        if(today && plan.overdue.isNotEmpty()){
            item {
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable {
                    overdueChoice=!expanded
                    prefs.edit().putBoolean("overdueExpanded",!expanded).apply()
                },verticalAlignment=Alignment.CenterVertically) {
                    Text("OVERDUE · ",style=type.labelMedium,color=colors.secondary)
                    Text(plan.overdue.size.toString(),style=type.labelMedium,color=colors.error)
                    Spacer(Modifier.weight(1f))
                    Icon(if(expanded)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,if(expanded)"Collapse overdue" else "Expand overdue",tint=colors.secondary)
                }
            }
            if(expanded)items(plan.overdue) { event-> EventCard(model,event,true) }
        }
        if(all.isNotEmpty())item {
            Section("All day")
            LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
                items(all) { e->
                val title=model.item(e.taskId)?.title?:"Private"
                val d=if(e.kind=="deadline")title+" due"+(e.start.time?.let{" "+model.time(localStart(e,model,date).toString())}?:"") else title
                EventPill(model,e,title,colors.surfaceVariant,if(e.done)colors.tertiary else colors.secondary) {
                    if(e.kind=="deadline" || e.occurrenceId!=null)Icon(if(e.kind=="deadline")Icons.Rounded.Flag else Icons.Rounded.Repeat,
                        null,Modifier.padding(end=6.dp).size(16.dp),tint=if(e.kind=="deadline")colors.onSurface else plum)
                    Text(d,style=type.labelLarge,textDecoration=if(e.done)TextDecoration.LineThrough else null)
                }
            } }
        }
        if(today)item { TrackerCheckIns(model) }
        if(plan.privateCount>0 && !model.state.unlocked) item {
            Line(if(plan.privateCount==1)"1 private task" else plan.privateCount.toString()+" private tasks",null,Icons.Rounded.Lock){model.unlock()}
        }
        if(today && day.events.isEmpty() && plan.overdue.isEmpty()) item {
            ClearDay(model,unscheduled.isEmpty())
        } else item { Rail(model,date,timed) }
        if(unscheduled.isNotEmpty()){
            item { Section("Unscheduled · "+unscheduled.size) }
            items(unscheduled,key={it.id}) { task->
                Row(Modifier.fillMaxWidth().background(colors.surfaceVariant),verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.weight(1f)){TaskRow(model,task,includeChildren=false)}
                    Box(Modifier.keepClearOfOrb(model)) {
                        Action(Icons.Rounded.MoreTime,"Schedule "+task.title){model.selectedDate=date;model.sheet("schedule/"+task.id)}
                    }
                }
            }
        }
    }
}
// Keep the clock inside this hour, even with large type. Where cards occupy the
// lane the tick stops at its edge, so it never strikes through event text.
@Composable private fun BoxScope.RailClock(
    model:Planner, hour:Int, now:LocalTime?, labelWidth:Dp, occupied:Boolean
) {
    @Composable fun Hour() {
        Text(model.time(LocalTime.of(hour,0).toString()),Modifier.width(labelWidth),
            textAlign=TextAlign.End,style=type.labelMedium,color=colors.secondary,
            maxLines=1,softWrap=false,autoSize=TextAutoSize.StepBased(minFontSize=6.sp,maxFontSize=type.labelMedium.fontSize))
    }
    if (now?.hour != hour) {
        Hour()
        return
    }
    Layout(modifier=Modifier.matchParentSize(), content={
        Hour()
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text(model.time(now.toString()),
                Modifier.widthIn(max=labelWidth+15.dp).background(fillBlue,CircleShape).padding(horizontal=6.dp,vertical=2.dp),
                color=Color.White,style=type.labelSmall,maxLines=1,softWrap=false,
                autoSize=TextAutoSize.StepBased(minFontSize=6.sp,maxFontSize=type.labelSmall.fontSize))
            HorizontalDivider(color=colors.primary)
        }
    }) { children, bounds ->
        val loose = bounds.copy(minWidth=0,minHeight=0)
        val label = children[0].measure(loose)
        val tickWidth = if (occupied) (labelWidth+20.dp).roundToPx().coerceAtMost(bounds.maxWidth) else bounds.maxWidth
        val tick = children[1].measure(loose.copy(maxWidth=tickWidth))
        val top = (bounds.maxHeight*now.minute/60-tick.height/2).coerceIn(0,bounds.maxHeight-tick.height)
        layout(bounds.maxWidth,bounds.maxHeight) {
            // Large text can draw past its line box: leave clear room, or drop the hour label under the pill.
            if (top >= label.height + 8.dp.roundToPx()) label.placeRelative(0,0)
            tick.placeRelative(0,top)
        }
    }
}

@Composable private fun ClearDay(model:Planner,first:Boolean){
    val rail=Brush.verticalGradient(listOf(Color(0xff8295ff).copy(.28f),plum.copy(.18f)))
    val labelWidth=(44*LocalDensity.current.fontScale.coerceIn(1f,1.7f)).dp
    Box(Modifier.padding(top=16.dp,bottom=10.dp).fillMaxWidth(),contentAlignment=Alignment.Center){
        Box {
            Box(Modifier.matchParentSize().padding(start=labelWidth+5.dp,top=7.dp,bottom=22.dp)){
                Spacer(Modifier.fillMaxHeight().width(7.dp).clip(CircleShape).background(rail))
            }
            Column(Modifier.fillMaxWidth()){
                for(hour in 8..18)Box(Modifier.fillMaxWidth().height(43.dp)){
                    HorizontalDivider(Modifier.padding(start=labelWidth+21.dp,top=7.dp),color=colors.outlineVariant)
                    RailClock(model,hour,model.now.toLocalTime(),labelWidth,occupied=false)
                }
            }
        }
        Panel(Modifier.padding(start=labelWidth+21.dp,top=32.dp).keepClearOfOrb(model)){
            Column(Modifier.fillMaxWidth().padding(horizontal=18.dp,vertical=24.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)){
                Icon(Icons.Rounded.WbTwilight,null,Modifier.background(colors.primaryContainer,CircleShape).padding(15.dp).size(32.dp),tint=colors.primary)
                Text("A clear day",style=type.headlineMedium,textAlign=TextAlign.Center)
                Text(if(first)"Capture anything. It stays on this device — no account, no sign-up." else
                    "Choose something from Unscheduled to plan your day.",style=type.bodyLarge,color=colors.secondary,textAlign=TextAlign.Center)
                Primary(if(first)"Capture your first task" else "New task"){model.sheet("capture")}
                // Only offered once a template exists, so first launch never opens an empty list.
                if(model.state.templates.isNotEmpty())TextButton({model.open("templates")}){Text("Start from template")}
            }
        }
    }
}
private fun Planner.visit(event:PlanEvent) {
    if(event.locked)unlock() else {nextId=event.occurrenceId;open("task/"+event.taskId)}
}
private fun Planner.skip(event:PlanEvent) {
    event.occurrenceId?.let{send(EditOccurrence(event.taskId,it,"skipped"),"Occurrence skipped")}
}
@Composable private fun DoneButton(model:Planner,e:PlanEvent,label:String,tint:Color) {
    IconButton({model.toggle(listOf(e.taskId),!e.done,e.occurrenceId)}) {
        Icon(when {e.done->Icons.Rounded.CheckCircle; e.blockedBy.isNotEmpty()->Icons.Rounded.Link;else->Icons.Rounded.RadioButtonUnchecked},
            if(e.done)"Reopen $label" else "Complete $label",tint=tint)
    }
}
/** The long-press actions of every Today and Plan › Day item: timed rows, all-day items and deadline flags. */
@Composable private fun EventMenu(model:Planner,e:PlanEvent,shown:Boolean,close:()->Unit) {
    val occ=e.occurrenceId
    DropdownMenu(shown,close,containerColor=colors.surface){
        DropdownMenuItem({Text(if(e.done)"Reopen" else "Complete")},{close();model.toggle(listOf(e.taskId),!e.done,occ)})
        e.block?.let{block->DropdownMenuItem({Text("Edit time block")},{close();model.sheet("schedule/"+e.taskId+"/"+block.id+"/"+occ.orEmpty())})}
        if(occ==null && e.kind=="deadline" && !e.done)DropdownMenuItem({Text("Change deadline")},{close();model.sheet("deadline/"+e.taskId)})
        if(occ!=null && !e.done){
            DropdownMenuItem({Text("Skip this occurrence")},{close();model.skip(e)})
            DropdownMenuItem({Text("Postpone")},{close();model.sheet("postpone/"+e.taskId+"/"+occ)})
        }
    }
}
/** An all-day item or a timed deadline. The pill is drawn inside a 48 dp row so its circle keeps a full touch target. */
@Composable private fun EventPill(model:Planner,e:PlanEvent,label:String,fill:Color,tint:Color,content:@Composable RowScope.()->Unit) {
    var menu by remember(e){mutableStateOf(false)}
    Box {
        Box(Modifier.clip(CircleShape).combinedClickable(onClick={model.visit(e)},onLongClick={menu=true})) {
            Spacer(Modifier.matchParentSize().padding(vertical=6.dp).background(fill,CircleShape))
            Row(Modifier.heightIn(min=48.dp).padding(end=14.dp),verticalAlignment=Alignment.CenterVertically) {
                DoneButton(model,e,label,tint)
                content()
            }
        }
        EventMenu(model,e,menu){menu=false}
    }
}

@Composable private fun EventCard(model:Planner,e:PlanEvent,late:Boolean=false,compact:Boolean=false){
    val t=model.item(e.taskId)
    val accent=when {late->colors.error;e.done->colors.tertiary;e.locked->colors.secondary;e.kind=="occurrence"->plum;else->colors.primary}
    val label=if(e.locked)"Private" else t?.title?:return
    var menu by remember(e){mutableStateOf(false)}
    val delivery by DaylightAlerts.state.collectAsState()
    val off=delivery.loaded && (!delivery.allowed || t?.alerts?.any { a->
        val channel=if(a.anchor=="deadline" && model.state.settings.alertDefaults.urgent)"urgent" else "task"
        channel in delivery.blocked || a.id in delivery.beyond[t.id].orEmpty()
    }==true)
    val span=blockSpan(e)?.let { s->
        val from=Instant.ofEpochMilli(s.from).atZone(model.now.zone)
        val to=Instant.ofEpochMilli(s.to).atZone(model.now.zone)
        (if(s.continued)"Continues from "+from.format(DateTimeFormatter.ofPattern("EEE"))+" · " else "")+
            model.time(from.toLocalTime().toString())+"–"+model.time(to.toLocalTime().toString())
    }
    val detail=when{
        late->listOfNotNull(model.folder(t?.listId)?.name,"due "+model.due(e.start),if(e.missed>0)e.missed.toString()+" missed" else null).joinToString(" · ").keepPhrases()
        span!=null->listOfNotNull(span,if(e.overlap)"Overlap" else null).joinToString(" · ").keepPhrases()
        e.overlap->listOfNotNull(e.start.time?.let{model.time(localStart(e,model,LocalDate.MIN).toString())},"Overlap").joinToString(" · ").keepPhrases()
        off && !t?.alerts.isNullOrEmpty()->"Alerts off"
        e.blockedBy.isNotEmpty()->"Blocked"
        e.missed>0->e.missed.toString()+" missed"
        (t?.total?:1)>1->t?.completed.toString()+" of "+t?.total
        else->null
    }
    val swipe=if(e.occurrenceId!=null && !e.done)Modifier.pointerInput(e){
        var travel=0f
        detectHorizontalDragGestures(onDragStart={travel=0f},onDragEnd={if(travel < -72.dp.toPx())model.skip(e)}){change,amount->travel+=amount;change.consume()}
    } else Modifier
    Box {
    Row(Modifier.fillMaxWidth().then(swipe).padding(vertical=2.dp).clip(shape).background(colors.surface)
        .border(1.dp,colors.outlineVariant,shape).combinedClickable(onClick={model.visit(e)},onLongClick={
            if(e.locked)model.unlock() else menu=true
        }).height(IntrinsicSize.Min),verticalAlignment=Alignment.CenterVertically) {
        if(!late)Spacer(Modifier.fillMaxHeight().width(4.dp).background(accent))
        if(e.locked)Icon(Icons.Rounded.Lock,null,Modifier.padding(12.dp),tint=accent)
        else if(!compact)DoneButton(model,e,label,if(e.done)accent else colors.secondary)
        Column(Modifier.weight(1f).padding(start=if(compact)8.dp else 0.dp,top=10.dp,bottom=10.dp,end=4.dp)) {
            Text(label,style=if(compact)type.titleSmall else type.titleMedium,textDecoration=if(e.done)TextDecoration.LineThrough else null,maxLines=2,overflow=TextOverflow.Ellipsis)
            if(detail!=null)Text(detail,style=type.bodySmall,color=if(late||e.overlap)accent else colors.secondary)
            if(t!=null && t.total>1)LinearProgressIndicator(progress={t.completed.toFloat()/t.total},modifier=Modifier.padding(top=5.dp).fillMaxWidth())
        }
        if(!compact && !late && (t?.repeatRule!=null || !t?.alerts.isNullOrEmpty()))Icon(if(t?.repeatRule!=null)Icons.Rounded.Repeat else if(off)Icons.Rounded.NotificationsOff else Icons.Rounded.Notifications,
            null,Modifier.padding(end=10.dp).size(17.dp),tint=if(t?.repeatRule!=null)plum else colors.secondary)
    }
    EventMenu(model,e,menu){menu=false}
    }
}
/** A timed block that crosses midnight: its whole range, and whether this day's part continues it from an earlier day. */
internal data class BlockSpan(val from:Long,val to:Long,val continued:Boolean)
internal fun blockSpan(e:PlanEvent):BlockSpan? {
    val block=e.block?.takeIf{it.time!=null}?:return null
    val part=e.segmentStart?:return null
    val partEnd=e.segmentEnd?:return null
    val from=e.start.epochMillis?:return null
    val to=from+block.durationMin*60000L
    if(part<=from && partEnd>=to) return null
    return BlockSpan(from,to,part>from)
}
private fun localStart(e:PlanEvent,model:Planner,date:LocalDate):LocalTime {
    // A timed block that crosses midnight is drawn from this day's segment, not from the block's start.
    val local=(e.segmentStart?:e.start.epochMillis)?.let{Instant.ofEpochMilli(it).atZone(model.now.zone)}
    return if(local!=null && local.toLocalDate()<date) LocalTime.MIDNIGHT else local?.toLocalTime()?:LocalTime.parse(e.start.time!!)
}

@Composable private fun Rail(model:Planner,date:LocalDate,events:List<PlanEvent>) {
    fun clock(e:PlanEvent)=localStart(e,model,date)
    val now=model.now.takeIf{date==model.today}
    val byHour=events.sortedBy(::clock).groupBy{clock(it).hour}
    val first=minOf(8,byHour.keys.minOrNull()?:8,now?.hour?:8)
    val last=maxOf(17,byHour.keys.maxOrNull()?:17,now?.hour?:17)
    // Hour labels widen with the font scale so "10 AM" stays on one line at large text sizes.
    val labelWidth=(44*LocalDensity.current.fontScale.coerceIn(1f,1.7f)).dp
    Box(Modifier.padding(vertical=14.dp)){
        Box(Modifier.matchParentSize().padding(start=labelWidth+4.dp)){
            Spacer(Modifier.width(7.dp).fillMaxHeight().clip(CircleShape).background(Brush.verticalGradient(
                listOf(Color(0xff8194ff).copy(.30f),Color(0xff7388f6).copy(.16f),plum.copy(.23f)))))
        }
        Column {
            for(hour in first..last) {
                val hourTime=LocalTime.of(hour,0)
                val group=byHour[hour].orEmpty()
                Box(Modifier.fillMaxWidth()){
                Row(Modifier.fillMaxWidth().heightIn(min=54.dp)){
                    Spacer(Modifier.width(labelWidth+20.dp))
                    Column(Modifier.weight(1f).heightIn(min=54.dp).combinedClickable(onClick={
                        model.selectedDate=date;model.selectedTime=hourTime.toString();model.sheet("captureDate")
                    },onLongClick={model.selectedDate=date;model.selectedTime=hourTime.toString();model.sheet("captureDate")})) {
                        HorizontalDivider(color=colors.outlineVariant)
                        val sideBySide=group.size==2 && group.all{it.overlap && it.kind=="block"} && LocalDensity.current.fontScale<=1.3f
                        if(sideBySide){
                            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                group.forEach { e-> Box(Modifier.weight(1f).padding(top=(clock(e).minute*.45f).dp)){EventCard(model,e,compact=true)} }
                            }
                        } else group.forEach{e->
                            if(group.size==1 && clock(e).minute>0)Spacer(Modifier.height((clock(e).minute*.9f).dp))
                            if(clock(e).minute!=0 && e.kind!="deadline")Text(model.time(clock(e).toString()),style=type.labelSmall,color=colors.secondary)
                            if(e.kind=="deadline") {
                                val title=model.item(e.taskId)?.title?:"Private"
                                EventPill(model,e,title,colors.onSurface,colors.surface) {
                                    Icon(Icons.Rounded.Flag,null,Modifier.size(14.dp),tint=colors.surface)
                                    Text(" "+title+" · "+model.time(clock(e).toString()),color=colors.surface,style=type.labelMedium,
                                        textDecoration=if(e.done)TextDecoration.LineThrough else null)
                                }
                            } else EventCard(model,e)
                        }
                    }
                }
                RailClock(model,hour,now?.toLocalTime(),labelWidth,occupied=group.isNotEmpty())
                }
            }
        }
    }
}
