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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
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
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.launch
import androidx.compose.ui.semantics.*
import com.parvg.daylight.alerts.DaylightAlerts
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextAlign
import com.parvg.daylight.track.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The day and what matters right now, read together so the page does not jump. */
private class TodayView(val plan:Plan,val focus:TodayFocus)
@Composable fun TodayScreen(model:Planner,provided:Plan?=null) {
    val date=model.today
    val view by produceState(provided?.let{TodayView(it,model.focus())},date,model.state,model.now.toEpochSecond()/60,provided) {
        value=if(provided!=null)TodayView(provided,model.focus())
            else withContext(Dispatchers.Default){TodayView(model.schedule(date),model.focus())}
    }
    val plan=view?.plan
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
        view?.let { DayAgenda(model,date,it.plan,it.focus) }
    }
}

/** A saved choice wins. Otherwise a short overdue list is shown and a long one (more than 3) starts collapsed. */
internal fun overdueExpanded(saved:Boolean?,count:Int)=saved ?: (count<=3)

@Composable fun DayAgenda(model:Planner,date:LocalDate,plan:Plan,focus:TodayFocus?=null) {
    val today=focus!=null
    val day=plan.days.firstOrNull{it.date==date.toString()}?:return
    val all=day.events.filter { !it.locked && (it.start.time==null || it.kind=="deadline") }
    // Overdue starts collapsed once it would push today's items down; the user's own choice sticks.
    val prefs=remember(model){model.app.getSharedPreferences("today",0)}
    @Composable fun expansion(key:String)=remember{mutableStateOf(if(prefs.contains(key))prefs.getBoolean(key,true) else null)}
    val overdueChoice=expansion("overdueExpanded")
    val missedChoice=expansion("missedExpanded")
    val missed=focus?.missed.orEmpty()
    // While locked, only Private work blocks are drawn (untitled); locked deadlines count only in Month density (DESIGN).
    val timed=day.events.filter { it.start.time!=null && !(it.locked && it.kind=="deadline") }
    // Missed work already lists these on Today; the Plan tab passes no focus and keeps every one.
    val unscheduled=(plan.unscheduled-missed.map{it.taskId}.toSet()).mapNotNull(model::item)
    val checkIns=remember(model.state.tracking,today){if(today)model.checkIns() else emptyList()}
    val clear=today && day.events.isEmpty() && plan.overdue.isEmpty() && missed.isEmpty()
    val scroll=rememberLazyListState()
    val scope=rememberCoroutineScope()
    val nowLine=remember{NowLine()}
    fun jump() { scope.launch {
        // The first scroll lays the timeline out, so the second knows where the line is.
        if(scroll.layoutInfo.visibleItemsInfo.none{it.key==TIMELINE}){scroll.scrollToItem(nowLine.index);withFrameNanos{}}
        val above=scroll.layoutInfo.viewportSize.height/3
        scroll.animateScrollToItem(nowLine.index,(nowLine.y-above).coerceAtLeast(0))
    } }
    LazyColumn(Modifier.fillMaxSize().testTag("day-agenda"),scroll,contentPadding=PaddingValues(start=20.dp,end=20.dp,bottom=16.dp+orbClearance(model))){
        var count=0
        fun one(key:Any?=null,content:@Composable LazyItemScope.()->Unit) { count++;item(key,content=content) }
        fun late(title:String,events:List<PlanEvent>,choice:MutableState<Boolean?>,key:String,color:@Composable ()->Color,catchUp:Boolean) {
            if(events.isEmpty())return
            val open=overdueExpanded(choice.value,events.size)
            one { LateHeading(title,events.size,open,color(),if(catchUp){{model.sheet("catchUp")}} else null) {
                choice.value=!open
                prefs.edit().putBoolean(key,!open).apply()
            } }
            if(open){count+=events.size;itemsIndexed(events) { i,event-> PanelRow(i,events.size){EventCard(model,event,true)} }}
        }
        if(focus!=null) {
            if(focus.current!=null || focus.next!=null)one { NowCard(model,focus) }
            if(!clear)one { Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.CenterEnd){TextButton(::jump,Modifier.keepClearOfOrb(model)){Text("Jump to now")}} }
            late("Overdue",plan.overdue,overdueChoice,"overdueExpanded",{colors.error},true)
            late("Missed work",missed,missedChoice,"missedExpanded",{colors.secondary},plan.overdue.isEmpty())
        }
        if(all.isNotEmpty() || checkIns.isNotEmpty())one {
            // The count says that more may wait past the edge of the strip.
            Section((if(checkIns.isEmpty())"All day" else if(all.isEmpty())"Check-ins" else "All day and check-ins")+" · "+(all.size+checkIns.size))
            LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
                items(all) { e->
                    val title=model.item(e.taskId)?.title?:"Private"
                    val d=if(e.kind=="deadline")title+" due"+(e.start.time?.let{" "+model.time(localStart(e,model,date).toString())}?:"") else title
                    EventPill(model,e,title,colors.surfaceVariant,if(e.done)colors.tertiary else colors.secondary) {
                        if(e.kind=="deadline" || e.occurrenceId!=null)Icon(if(e.kind=="deadline")Icons.Rounded.Flag else Icons.Rounded.Repeat,
                            null,Modifier.padding(end=6.dp).iconSize(16.dp),tint=if(e.kind=="deadline")colors.onSurface else plum)
                        Text(d,style=type.labelLarge,textDecoration=if(e.done)TextDecoration.LineThrough else null)
                    }
                }
                items(checkIns) { CheckInPill(model,it) }
            }
        }
        for(t in model.dosesDue(checkIns))one { Box(Modifier.padding(top=8.dp)){model.state.tracking?.let{DoseRows(model,t,it.stats(t.id))}} }
        if(plan.privateCount>0 && !model.state.unlocked) one {
            Line(if(plan.privateCount==1)"1 private task" else plan.privateCount.toString()+" private tasks",null,Icons.Rounded.Lock){model.unlock()}
        }
        nowLine.index=count
        if(clear) one { ClearDay(model,unscheduled.isEmpty()) } else one(TIMELINE) { Rail(model,date,timed,nowLine) }
        if(unscheduled.isNotEmpty()){
            item { Section("Unscheduled · "+unscheduled.size) }
            itemsIndexed(unscheduled,key={_,task->task.id}) { i,task->
                PanelRow(i,unscheduled.size) { Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.weight(1f)){TaskRow(model,task,includeChildren=false)}
                    Box(Modifier.keepClearOfOrb(model)) {
                        Action(Icons.Rounded.MoreTime,"Schedule "+task.title){model.selectedDate=date;model.sheet("schedule/"+task.id)}
                    }
                } }
            }
        }
    }
}
private const val TIMELINE="timeline"
/** Where the current time is drawn: the timeline's place in the list, and the line's distance from its top in pixels. */
private class NowLine{var index=0;var y=0}
@Composable private fun LateHeading(title:String,count:Int,open:Boolean,color:Color,catchUp:(()->Unit)?,toggle:()->Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).expander(open,toggle).heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
            SectionLabel("$title · ",Modifier.weight(1f,fill=false))
            Text(count.toString(),style=type.labelLarge,color=color)
            Icon(if(open)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,null,Modifier.padding(start=4.dp).iconSize(),tint=colors.secondary)
        }
        if(catchUp!=null)TextButton(catchUp){Text("Catch up")}
    }
}
/** What is on now and what comes next. Only a Next shows Next alone. */
@Composable private fun NowCard(model:Planner,focus:TodayFocus) {
    Panel(Modifier.padding(bottom=6.dp).keepClearOfOrb(model).testTag("now-next")) {
        focus.current?.let{NowRow(model,"Now",it,model.nowDetail(it)){DoneButton(model,it,model.name(it),colors.secondary)}}
        if(focus.current!=null && focus.next!=null)HorizontalDivider(color=colors.outlineVariant)
        focus.next?.let{NowRow(model,"Next",it,model.nextDetail(it)){
            val waiting=it.blockedBy.isNotEmpty()
            Icon(when{waiting->Icons.Rounded.Link;it.kind=="deadline"->Icons.Rounded.Flag;else->Icons.Rounded.Schedule},
                if(waiting)"Waiting on another task" else null,Modifier.iconSize(20.dp),tint=colors.secondary)
        }}
    }
}
@Composable private fun NowRow(model:Planner,label:String,e:PlanEvent,detail:String,mark:@Composable ()->Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClickLabel=if(e.locked)"Unlock" else "Open"){model.visit(e)}.heightIn(min=56.dp).padding(end=8.dp),verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.size(48.dp),contentAlignment=Alignment.Center){
            if(e.locked)Icon(Icons.Rounded.Lock,null,Modifier.iconSize(20.dp),tint=colors.secondary) else mark()
        }
        Column(Modifier.weight(1f).padding(vertical=8.dp)) {
            Text(model.name(e),style=type.titleMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
            Text("$label · $detail",Modifier.spoken("$label · $detail"),style=type.bodySmall,color=colors.secondary)
        }
    }
}
private fun Planner.name(e:PlanEvent)=if(e.locked)"Private" else item(e.taskId)?.title?:"Task"
/** Whole minutes from now to [at], counting a started minute. */
private fun Planner.minutesTo(at:Long)=((at-now.toInstant().toEpochMilli()+59_999)/60_000).coerceAtLeast(0).toInt()
private fun Planner.nowDetail(e:PlanEvent):String {
    val end=(e.start.epochMillis?:return "")+(e.block?.durationMin?:0)*60_000L
    return "until ${time(Instant.ofEpochMilli(end).atZone(now.zone).toLocalTime().toString())} · ${duration(minutesTo(end))} left"
}
private fun Planner.nextDetail(e:PlanEvent):String {
    val at=e.start.epochMillis?:return due(e.start)
    val start=Instant.ofEpochMilli(at).atZone(now.zone)
    val clock=time(start.toLocalTime().toString())
    val tomorrow=start.toLocalDate()!=today
    return when {
        e.kind=="deadline"->if(tomorrow)"Due tomorrow $clock" else "Due $clock"
        tomorrow->"Tomorrow $clock"
        else->"$clock · in ${duration(minutesTo(at))}"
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
            if (top >= label.height + 2.dp.roundToPx()) label.placeRelative(0,0)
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
            if(e.done)"Reopen $label" else "Complete $label",Modifier.iconSize(),tint=tint)
    }
}
/** The long-press actions of every Today and Plan › Day item: timed rows, all-day items and deadline flags. */
@Composable private fun EventMenu(model:Planner,e:PlanEvent,shown:Boolean,close:()->Unit) {
    val occ=e.occurrenceId
    DropdownMenu(shown,close,containerColor=colors.surface){
        DropdownMenuItem({Text(if(e.done)"Reopen" else "Complete")},{close();model.toggle(listOf(e.taskId),!e.done,occ)})
        e.block?.let{block->DropdownMenuItem({Text("Change work time")},{close();model.sheet("schedule/"+e.taskId+"/"+block.id+"/"+occ.orEmpty())})}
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
    val accent=when {late->if(e.kind=="deadline")colors.error else colors.secondary;e.done->colors.tertiary;e.locked->colors.secondary;e.kind=="occurrence"->plum;else->colors.primary}
    val label=if(e.locked)"Private" else t?.title?:return
    var menu by remember(e){mutableStateOf(false)}
    val delivery by DaylightAlerts.state.collectAsState()
    val off=delivery.loaded && (!delivery.allowed || t?.alerts?.any { a->
        val channel=if(a.anchor=="deadline" && model.state.settings.alertDefaults.urgent)"urgent" else "task"
        channel in delivery.blocked || a.id in delivery.beyond[t.id].orEmpty()
    }==true)
    // The whole range, and its start alone for a card with no room for both.
    val span=(blockSpan(e)?:overlapSpan(e))?.let { s->
        fun at(millis:Long)=Instant.ofEpochMilli(millis).atZone(model.now.zone)
        val from=model.time(at(s.from).toLocalTime().toString())
        val since=at(s.from).format(DateTimeFormatter.ofPattern("EEE"))
        (if(s.continued)"Continues from $since · " else "")+from+"–"+model.time(at(s.to).toLocalTime().toString()) to
            if(s.continued)"$since $from" else from
    }
    val clash=e.overlap && !late
    val detail=when{
        late->listOfNotNull(model.folder(t?.listId)?.name,(if(e.kind=="deadline")"due " else "planned ")+model.due(e.start,true),if(e.missed>0)e.missed.toString()+" missed" else null).joinToString(" · ")
        span!=null->span.first
        off && !t?.alerts.isNullOrEmpty()->"Alerts off"
        e.blockedBy.isNotEmpty()->"Blocked"
        e.missed>0->e.missed.toString()+" missed"
        (t?.total?:1)>1->t?.completed.toString()+" of "+t?.total
        else->null
    }
    // Only sideways movement counts, so scrolling the page that starts on a row still scrolls.
    val limit=with(LocalDensity.current){72.dp.toPx()}
    var offset by remember(e){mutableFloatStateOf(0f)}
    val swipe=if(e.occurrenceId!=null && !e.done && !e.locked)Modifier.pointerInput(e,limit){
        detectHorizontalDragGestures(onDragCancel={offset=0f},onDragEnd={if(offset < -limit)model.skip(e);offset=0f}){change,amount->
            change.consume()
            offset=(offset+amount).coerceIn(-limit*1.3f,0f)
        }
    } else Modifier
    // Late rows share one panel; on the timeline each block is a card.
    val card=if(late)Modifier else Modifier.padding(vertical=2.dp).clip(shape)
    Box(swipe) {
    // The colour turns once letting go would skip it.
    if(offset!=0f)Box(Modifier.matchParentSize().then(card).background(if(offset < -limit)colors.tertiary else colors.surfaceVariant)
        .padding(horizontal=12.dp),contentAlignment=Alignment.CenterEnd){
        Text("Skip",style=type.labelLarge,color=if(offset < -limit)colors.surface else colors.secondary)
    }
    Row(Modifier.fillMaxWidth().offset{IntOffset(offset.toInt(),0)}.then(card).background(colors.surface)
        .then(if(late)Modifier else Modifier.border(1.dp,colors.outlineVariant,shape)).combinedClickable(onClick={model.visit(e)},onLongClick={
            if(e.locked)model.unlock() else menu=true
        }).height(IntrinsicSize.Min),verticalAlignment=Alignment.CenterVertically) {
        if(!late)Spacer(Modifier.fillMaxHeight().width(4.dp).background(accent))
        if(e.locked)Box(Modifier.size(48.dp),contentAlignment=Alignment.Center){Icon(Icons.Rounded.Lock,null,Modifier.iconSize(),tint=accent)}
        else DoneButton(model,e,label,if(e.done)accent else colors.secondary)
        Column(Modifier.weight(1f).padding(top=10.dp,bottom=10.dp,end=4.dp)) {
            Text(label,style=if(compact)type.titleSmall else type.titleMedium,textDecoration=if(e.done)TextDecoration.LineThrough else null,maxLines=2,overflow=TextOverflow.Ellipsis)
            if(compact && span!=null)FitText(span.first,span.second)
            else if(detail!=null)Text(detail,style=type.bodySmall,color=if(late)accent else colors.secondary)
            if(clash)Row(horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.CenterVertically) {
                Icon(Icons.Rounded.FilterNone,null,Modifier.iconSize(12.dp),tint=colors.secondary)
                Text("Overlap",style=type.bodySmall,color=colors.secondary)
            }
            if(t!=null && t.total>1)LinearProgressIndicator({t.completed.toFloat()/t.total},Modifier.padding(top=5.dp).fillMaxWidth(),
                color=colors.tertiary,trackColor=colors.outlineVariant,gapSize=0.dp,drawStopIndicator={})
        }
        if(!compact && !late && (t?.repeatRule!=null || !t?.alerts.isNullOrEmpty()))Icon(if(t?.repeatRule!=null)Icons.Rounded.Repeat else if(off)Icons.Rounded.NotificationsOff else Icons.Rounded.Notifications,
            null,Modifier.padding(end=10.dp).iconSize(17.dp),tint=if(t?.repeatRule!=null)plum else colors.secondary)
    }
    EventMenu(model,e,menu){menu=false}
    }
}
/** [full] on one line, or [short] where that does not fit. Screen readers always hear [full]. */
@Composable private fun FitText(full:String,short:String) {
    Layout({
        Text(full,style=type.bodySmall,color=colors.secondary,maxLines=1,softWrap=false)
        Text(short,Modifier.spoken(short,full),style=type.bodySmall,color=colors.secondary)
    }) { (whole,start),bounds->
        val shown=(if(whole.maxIntrinsicWidth(Constraints.Infinity)<=bounds.maxWidth)whole else start).measure(bounds.copy(minWidth=0,minHeight=0))
        layout(shown.width,shown.height){shown.placeRelative(0,0)}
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
/** The range of a block that shares its time with another one. */
private fun overlapSpan(e:PlanEvent):BlockSpan? {
    if(!e.overlap)return null
    return BlockSpan(e.segmentStart?:return null,e.segmentEnd?:return null,false)
}
internal fun localStart(e:PlanEvent,model:Planner,date:LocalDate):LocalTime {
    // A timed block that crosses midnight is drawn from this day's segment, not from the block's start.
    val local=(e.segmentStart?:e.start.epochMillis)?.let{Instant.ofEpochMilli(it).atZone(model.now.zone)}
    return if(local!=null && local.toLocalDate()<date) LocalTime.MIDNIGHT else local?.toLocalTime()?:LocalTime.parse(e.start.time!!)
}

@Composable private fun Rail(model:Planner,date:LocalDate,events:List<PlanEvent>,nowLine:NowLine) {
    fun clock(e:PlanEvent)=localStart(e,model,date)
    val now=model.now.takeIf{date==model.today}
    val byHour=events.sortedBy(::clock).groupBy{clock(it).hour}
    val first=minOf(8,byHour.keys.minOrNull()?:8,now?.hour?:8)
    val last=maxOf(17,byHour.keys.maxOrNull()?:17,now?.hour?:17)
    // Hour labels widen with the font scale so "10 AM" stays on one line at large text sizes.
    val labelWidth=(44*LocalDensity.current.fontScale.coerceIn(1f,1.7f)).dp
    var top by remember{mutableStateOf<LayoutCoordinates?>(null)}
    Box(Modifier.onPlaced{top=it}.padding(vertical=14.dp)){
        Box(Modifier.matchParentSize().padding(start=labelWidth+4.dp)){
            Spacer(Modifier.width(7.dp).fillMaxHeight().clip(CircleShape).background(Brush.verticalGradient(
                listOf(Color(0xff8194ff).copy(.30f),Color(0xff7388f6).copy(.16f),plum.copy(.23f)))))
        }
        Column {
            for(hour in first..last) {
                val hourTime=LocalTime.of(hour,0)
                val group=byHour[hour].orEmpty()
                Box(if(now?.hour!=hour)Modifier.fillMaxWidth() else Modifier.fillMaxWidth().testTag("now").onGloballyPositioned{row->
                    top?.takeIf{it.isAttached}?.let{nowLine.y=(it.localPositionOf(row,Offset.Zero).y+row.size.height*now.minute/60f).toInt()}
                }){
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
                                // A deadline is a moment, not a block of work: a flag and ink on the page, with no box.
                                EventPill(model,e,title,Color.Transparent,if(e.done)colors.tertiary else colors.secondary) {
                                    Icon(Icons.Rounded.Flag,null,Modifier.iconSize(14.dp),tint=colors.onSurface)
                                    Text(" "+title+" · "+model.time(clock(e).toString()),color=colors.onSurface,style=type.labelMedium,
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
