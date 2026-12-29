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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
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
            Header("Today",subtitle=date.format(DateTimeFormatter.ofPattern("EEE d MMM"))+summary,profile=model,greeting=model.greeting()) {
                Action(Icons.Rounded.Settings,"Settings"){model.open("settings")}
                Menu(options=listOf<Pair<String,()->Unit>>("Search" to {model.open("search")},"Start from template" to {model.open("templates")})+model.history())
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
    val drag=remember{BlockDrag(scroll,scope)}
    // A repeating block that was dropped, until the user says which dates move with it.
    var ask by remember{mutableStateOf<Pair<PlanEvent,MovePreview>?>(null)}
    OnRelock(model){drag.cancel();ask=null}
    LaunchedEffect(day.events){if(drag.event!=null && drag.event !in day.events)drag.cancel()}
    drag.AutoScroll()
    fun drop(e:PlanEvent,minutes:Int?,length:Int?) {
        val move=model.previewMove(model.moveOf(e,minutes?.let{model.startOf(e).plusMinutes(it.toLong())},length))
        if(move==null)model.error="This work can’t be moved. Open the task to change it."
        else if(e.occurrenceId!=null)ask=e to move else model.saveMove(e,move,"all")
    }
    fun jump() { scope.launch {
        // The first scroll lays the timeline out, so the second knows where the line is.
        if(scroll.layoutInfo.visibleItemsInfo.none{it.key==TIMELINE}){scroll.scrollToItem(nowLine.index);withFrameNanos{}}
        val above=scroll.layoutInfo.viewportSize.height/3
        scroll.animateScrollToItem(nowLine.index,(nowLine.y-above).coerceAtLeast(0))
    } }
    Box(Modifier.fillMaxSize().onPlaced{drag.list=it}) {
    LazyColumn(Modifier.fillMaxSize().testTag("day-agenda"),scroll,contentPadding=PaddingValues(start=20.dp,end=20.dp,bottom=16.dp+orbClearance(model))){
        var count=0
        fun one(key:Any?=null,content:@Composable LazyItemScope.()->Unit) { count++;item(key,content=content) }
        // Folding is for Today. Until someone folds a section, only the late ones say that it can be done.
        fun fold(id:String,title:String,shown:Boolean=true):Boolean {
            val choice=if(today)model.folded(id) else null
            if(shown || choice!=null)one {
                if(today)FoldHeading(title,choice!=true,choice!=null){model.fold(id,choice!=true)} else Section(title)
            }
            return choice!=true
        }
        fun late(id:String,events:List<PlanEvent>,color:@Composable ()->Color,catchUp:Boolean) {
            if(events.isEmpty())return
            // A long overdue list would push today's items down, so it starts collapsed.
            val open=overdueExpanded(model.folded(id)?.not(),events.size)
            one { LateHeading(sectionNames.getValue(id),events.size,open,color(),if(catchUp){{model.sheet("catchUp")}} else null) {model.fold(id,open)} }
            if(open){count+=events.size;itemsIndexed(events) { i,event-> PanelRow(i,events.size){EventCard(model,event,true)} }}
        }
        fun allDay() {
            val doses=model.dosesDue(checkIns)
            if(all.isEmpty() && checkIns.isEmpty())return
            // The count says that more may wait past the edge of the strip.
            val title=(if(checkIns.isEmpty())"All day" else if(all.isEmpty())"Check-ins" else "All day and check-ins")+" · "+(all.size+checkIns.size)
            if(!fold("allDay",title))return
            one {
                LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
                    items(all) { e->
                        val name=model.item(e.taskId)?.title?:"Private"
                        val d=if(e.kind=="deadline")name+" due"+(e.start.time?.let{" "+model.time(localStart(e,model,date).toString())}?:"") else name
                        EventPill(model,e,name,colors.surfaceVariant,if(e.done)colors.tertiary else colors.secondary) {
                            if(e.kind=="deadline" || e.occurrenceId!=null)Icon(if(e.kind=="deadline")Icons.Rounded.Flag else Icons.Rounded.Repeat,
                                null,Modifier.padding(end=6.dp).iconSize(16.dp),tint=if(e.kind=="deadline")colors.onSurface else plum)
                            Text(d,style=type.labelLarge,textDecoration=if(e.done)TextDecoration.LineThrough else null)
                        }
                    }
                    items(checkIns) { CheckInPill(model,it) }
                }
            }
            for(t in doses)one { Box(Modifier.padding(top=8.dp)){model.state.tracking?.let{DoseRows(model,t,it.stats(t.id))}} }
        }
        fun timeline() {
            if(plan.privateCount>0 && !model.state.unlocked) one {
                Line(if(plan.privateCount==1)"1 private task" else plan.privateCount.toString()+" private tasks",null,Icons.Rounded.Lock){model.unlock()}
            }
            if(day.over>0 || clashes(day).isNotEmpty())one { DayWarnings(model,day,Modifier.padding(top=10.dp).keepClearOfOrb(model)) }
            if(!fold("timeline","Timeline",shown=false))return
            nowLine.index=count
            if(clear) one { ClearDay(model,unscheduled.isNotEmpty()) } else one(TIMELINE) { Rail(model,date,timed,nowLine,drag,::drop) }
        }
        fun later() {
            if(unscheduled.isEmpty() || !fold("unscheduled","Unscheduled · "+unscheduled.size))return
            count+=unscheduled.size
            itemsIndexed(unscheduled,key={_,task->task.id}) { i,task->
                PanelRow(i,unscheduled.size) { Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.weight(1f)){TaskRow(model,task,includeChildren=false)}
                    Box(Modifier.keepClearOfOrb(model)) {
                        Action(Icons.Rounded.MoreTime,"Schedule "+task.title){model.selectedDate=date;model.sheet("schedule/"+task.id)}
                    }
                } }
            }
        }
        var before=""
        var toNow=today && !clear && model.folded("timeline")!=true
        for(id in if(today)model.prefs.sections.map{it.id} else AppPreferences.sections) {
            if(toNow && id!="next" && id!="routine") {
                toNow=false
                one { Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.CenterEnd){TextButton(::jump,Modifier.keepClearOfOrb(model)){Text("Jump to now")}} }
            }
            // These two have no heading, so below another section they keep their own distance.
            val apart=if(count==0 || before=="next" || before=="routine")0.dp else 8.dp
            before=id
            when(id) {
                "next"->if(focus!=null && (focus.current!=null || focus.next!=null) && fold(id,"Now and next",shown=false))one { Box(Modifier.padding(top=apart)){NowCard(model,focus)} }
                "routine"->if(focus!=null && (model.routine(MORNING) || model.routine(EVENING)) && fold(id,"Routines",shown=false))
                    one { Column(Modifier.padding(top=apart).keepClearOfOrb(model)){Routines(model,day,plan.overdue,unscheduled)} }
                "overdue"->if(today)late(id,plan.overdue,{colors.error},true)
                "missed"->if(today)late(id,missed,{colors.secondary},plan.overdue.isEmpty())
                "allDay"->allDay()
                "timeline"->timeline()
                "unscheduled"->later()
            }
        }
    }
    DragPreview(model,drag,Modifier.align(Alignment.BottomCenter).padding(horizontal=20.dp,vertical=10.dp))
    }
    ask?.let{(e,move)->ScopeSheet({ask=null}){scope->model.saveMove(e,move,scope)}}
}
private const val TIMELINE="timeline"
/** Where the current time is drawn: the timeline's place in the list, and the line's distance from its top in pixels. */
private class NowLine{var index=0;var y=0}
/** The heading of a section of Today. It folds with a tap, and has an arrow once the person used that. */
@Composable private fun FoldHeading(title:String,open:Boolean,arrow:Boolean,toggle:()->Unit) {
    Row(Modifier.fillMaxWidth().expander(open,toggle).padding(vertical=if(LocalCompact.current)6.dp else 10.dp),verticalAlignment=Alignment.CenterVertically) {
        SectionLabel(title,Modifier.weight(1f,fill=false))
        if(arrow)Icon(if(open)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,null,Modifier.padding(start=4.dp).iconSize(),tint=colors.secondary)
    }
}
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

@Composable private fun ClearDay(model:Planner,waiting:Boolean){
    val first=model.state.tasks.isEmpty()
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
                Text(when {
                    first->"Capture anything. It stays on this device — no account, no sign-up."
                    waiting->"Choose something from Unscheduled to plan your day."
                    else->"Nothing is planned for this day."
                },style=type.bodyLarge,color=colors.secondary,textAlign=TextAlign.Center)
                Primary(if(first)"Capture your first task" else "New task"){model.sheet("capture")}
                TextButton({model.open("templates")}){Text("Start from template")}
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
    var moving by rememberSaveable{mutableStateOf(false)}
    if(moving && !e.done)MoveSheet(model,e){moving=false}
    DropdownMenu(shown,close,containerColor=colors.surface){
        DropdownMenuItem({Text(if(e.done)"Reopen" else "Complete")},{close();model.toggle(listOf(e.taskId),!e.done,occ)})
        if(!e.done && !e.locked)DropdownMenuItem({Text("Start focus")},{close();model.focusOn(FocusStart(e.taskId,occ,e.block?.id,e.block?.durationMin?.takeIf{it<=1440}?:model.item(e.taskId)?.estimateMin))})
        if(e.block!=null)DropdownMenuItem({Text(if(e.done)"Change work time" else MOVE)},{close();if(e.done)model.sheet(workSheet(e)) else moving=true})
        if(e.kind=="deadline" && !e.done)DropdownMenuItem({Text("Change deadline")},{close();model.sheet("deadline/"+e.taskId+occ?.let{"/"+it}.orEmpty())})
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

@Composable private fun EventCard(model:Planner,e:PlanEvent,late:Boolean=false,compact:Boolean=false,hold:(Modifier.(()->Unit)->Modifier)?=null,preview:String?=null){
    val t=model.item(e.taskId)
    val accent=when {late->if(e.kind=="deadline")colors.error else colors.secondary;e.done->colors.tertiary;e.locked->colors.secondary;e.kind=="occurrence"->plum;else->colors.primary}
    val label=if(e.locked)"Private" else t?.title?:return
    var menu by remember(e){mutableStateOf(false)}
    val delivery by DaylightAlerts.state.collectAsState()
    val off=delivery.loaded && (!delivery.allowed || t?.alerts?.any { a->
        val channel=if(a.anchor=="deadline" && model.state.settings.alertDefaults.urgent)"urgent" else "task"
        channel in delivery.blocked || delivery.misses(t.id,a.id,e.start.date.takeIf{e.occurrenceId!=null})
    }==true)
    // The whole range, and its start alone for a card with no room for both.
    val span=preview?.let{it to it}?:(if(late)null else blockSpan(e)?:dayPart(e))?.let { s->
        fun at(millis:Long)=Instant.ofEpochMilli(millis).atZone(model.now.zone)
        val from=model.time(at(s.from).toLocalTime().toString())
        val since=at(s.from).format(DateTimeFormatter.ofPattern("EEE"))
        (if(s.continued)"Continues from $since · " else "")+from+"–"+model.time(at(s.to).toLocalTime().toString()) to
            if(s.continued)"$since $from" else from
    }
    val clash=e.overlap && !late
    val room=if(LocalCompact.current)5.dp else 10.dp
    val detail=when{
        late->listOfNotNull(model.folder(t?.listId)?.name,(if(e.kind=="deadline")"due " else "planned ")+model.due(e.start,true),if(e.missed>0)e.missed.toString()+" missed" else null).joinToString(" · ")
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
    } else if(hold!=null)Modifier.pointerInput(e){detectHorizontalDragGestures{change,_->change.consume()}} // A sideways slip is not a tap.
    else Modifier
    // Late rows share one panel; on the timeline each block is a card.
    val card=if(late)Modifier else Modifier.padding(vertical=2.dp).clip(shape)
    val actions=if(late)emptyList() else moveActions(model,e)
    // A held block is lifted by its own gesture, which opens the menu when it did not move.
    val open=if(hold==null)Modifier.combinedClickable(onClick={model.visit(e)},onLongClick={if(e.locked)model.unlock() else menu=true})
        else Modifier.clickable{model.visit(e)}.semantics{onLongClick("More actions"){menu=true;true}}
    Box(swipe,propagateMinConstraints=true) {
    // The colour turns once letting go would skip it.
    if(offset!=0f)Box(Modifier.matchParentSize().then(card).background(if(offset < -limit)colors.tertiary else colors.surfaceVariant)
        .padding(horizontal=12.dp),contentAlignment=Alignment.CenterEnd){
        Text("Skip",style=type.labelLarge,color=if(offset < -limit)colors.surface else colors.secondary)
    }
    Row(Modifier.fillMaxWidth().offset{IntOffset(offset.toInt(),0)}.then(card).background(colors.surface)
        .then(if(late)Modifier else Modifier.border(1.dp,colors.outlineVariant,shape)).then(open).semantics{if(actions.isNotEmpty())customActions=actions}
        .height(IntrinsicSize.Min),verticalAlignment=if(hold==null)Alignment.CenterVertically else Alignment.Top) {
        if(!late)Spacer(Modifier.fillMaxHeight().width(4.dp).background(accent))
        if(e.locked)Box(Modifier.size(48.dp),contentAlignment=Alignment.Center){Icon(Icons.Rounded.Lock,null,Modifier.iconSize(),tint=accent)}
        else DoneButton(model,e,label,if(e.done)accent else colors.secondary)
        Column(Modifier.weight(1f).then(if(hold==null)Modifier else Modifier.fillMaxHeight().hold{menu=true}).padding(top=room,bottom=room,end=4.dp)) {
            Text(label,style=if(compact)type.titleSmall else type.titleMedium,textDecoration=if(e.done)TextDecoration.LineThrough else null,maxLines=2,overflow=TextOverflow.Ellipsis)
            if(compact && span!=null)FitText(span.first,span.second)
            else listOfNotNull(span?.first,detail).joinToString(" · ").takeIf{it.isNotEmpty()}?.let{Text(it,style=type.bodySmall,color=if(late)accent else colors.secondary)}
            // While the work still fits, its deadline is a quiet flag. Work that ends too late says so instead.
            // A deadline on this same day has its own flag on the page.
            if(!late && !compact && !e.done && !e.locked)remember(e,model.state){model.deadlineOf(e)}?.takeIf{e.endsLate || model.dayOf(it)!=model.dayOf(e.start)}?.let{
                if(e.endsLate)Fact(Icons.Rounded.Flag,model.endsLateText(it),colors.onSurface) else DueMark(model,it)
            }
            // On the move the note about the old place steps back, and keeps its room so the card does not jump.
            if(clash)Row((if(preview!=null)Modifier.alpha(0f).clearAndSetSemantics{} else Modifier),horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.CenterVertically) {
                Icon(Icons.Rounded.FilterNone,null,Modifier.iconSize(12.dp),tint=colors.secondary)
                Text("Overlap",style=type.bodySmall,color=colors.secondary)
            }
            if(t!=null && t.total>1)LinearProgressIndicator({t.completed.toFloat()/t.total},Modifier.padding(top=5.dp).fillMaxWidth(),
                color=colors.tertiary,trackColor=colors.outlineVariant,gapSize=0.dp,drawStopIndicator={})
        }
        if(!compact && !late && (t?.repeatRule!=null || !t?.alerts.isNullOrEmpty()))Icon(if(t?.repeatRule!=null)Icons.Rounded.Repeat else if(off)Icons.Rounded.NotificationsOff else Icons.Rounded.Notifications,
            null,Modifier.padding(end=10.dp,top=if(hold==null)0.dp else 14.dp).iconSize(17.dp),tint=if(t?.repeatRule!=null)plum else colors.secondary)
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
/** The part of a timed block that falls on this day. */
private fun dayPart(e:PlanEvent):BlockSpan? {
    if(e.block?.time==null)return null
    return BlockSpan(e.segmentStart?:return null,e.segmentEnd?:return null,false)
}
internal fun localStart(e:PlanEvent,model:Planner,date:LocalDate):LocalTime {
    // A timed block that crosses midnight is drawn from this day's segment, not from the block's start.
    val local=(e.segmentStart?:e.start.epochMillis)?.let{Instant.ofEpochMilli(it).atZone(model.now.zone)}
    return if(local!=null && local.toLocalDate()<date) LocalTime.MIDNIGHT else local?.toLocalTime()?:LocalTime.parse(e.start.time!!)
}

/** The first and last hour of a day between two nights. Whoever goes to bed after midnight, or sleeps by day, sees the day to its end. */
internal fun awake(sleep:LocalTime,up:LocalTime)=up.hour to if(sleep>up)sleep.minusMinutes(1).hour else 23

@Composable private fun Rail(model:Planner,date:LocalDate,events:List<PlanEvent>,nowLine:NowLine,drag:BlockDrag,drop:(PlanEvent,Int?,Int?)->Unit) {
    fun clock(e:PlanEvent)=localStart(e,model,date)
    val now=model.now.takeIf{date==model.today}
    val byHour=events.sortedBy(::clock).groupBy{clock(it).hour}
    // The hours awake where the person set them, and whatever is planned outside those.
    val (up,bed)=model.prefs.sleepHours?.let{awake(LocalTime.parse(it.start),LocalTime.parse(it.end))}?:(8 to 17)
    val first=minOf(up,byHour.keys.minOrNull()?:up,now?.hour?:up)
    val last=maxOf(bed,byHour.keys.maxOrNull()?:bed,now?.hour?:bed)
    // Hour labels widen with the font scale so "10 AM" stays on one line at large text sizes.
    val labelWidth=(44*LocalDensity.current.fontScale.coerceIn(1f,1.7f)).dp
    var top by remember{mutableStateOf<LayoutCoordinates?>(null)}
    drag.hour=with(LocalDensity.current){HOUR.toPx()}
    SideEffect{drag.rows.keys.retainAll((first..last).toSet())}
    fun minute(e:PlanEvent)=clock(e).hour*60+clock(e).minute
    /** The minute until which the timeline below [e] is empty: where the first item of a later hour begins. */
    fun free(e:PlanEvent)=byHour.keys.filter{it>clock(e).hour}.minOrNull()?.let{hour->hour*60+(byHour.getValue(hour).singleOrNull()?.let{clock(it).minute}?:0)}?:((last+1)*60)
    /** How long [e] goes on after the hour it begins in. */
    fun past(e:PlanEvent)=if(e.kind!="block")0 else (minOf(minute(e)+e.minutes,free(e))-(clock(e).hour+1)*60).coerceAtLeast(0)
    /** The card of a block: as tall as its time where the hours below are empty, and on the move while it is held. */
    @Composable fun Block(e:PlanEvent,compact:Boolean,whole:Boolean=true) {
        val held=drag.event==e
        val alone=byHour[clock(e).hour]?.size==1
        val beyond=if(alone || !whole)0 else past(e)
        val hold:(Modifier.(()->Unit)->Modifier)?=if(!e.movable)null else {{menu->holdToMove(e,minute(e),drag,drop,menu)}}
        Box(Modifier.zIndex(if(held)1f else 0f).toScale(if((alone || compact) && e.kind=="block")e.minutes.coerceAtMost(free(e)-minute(e)) else 0,60-clock(e).minute,beyond,HOUR){
            if(held && drag.resizing)drag.shift else 0f
        },propagateMinConstraints=true) {
            if(held)Ghost()
            Box(Modifier.graphicsLayer{
                if(held){if(!drag.resizing)translationY=drag.shift;shadowElevation=8.dp.toPx();shape=RoundedCornerShape(12.dp)}
            },propagateMinConstraints=true){EventCard(model,e,compact=compact,hold=hold,preview=if(held)model.range(e,drag) else null)}
        }
    }
    Box(Modifier.testTag("timeline").onPlaced{top=it;drag.rail=it}.padding(vertical=14.dp)){
        Box(Modifier.matchParentSize().padding(start=labelWidth+4.dp)){
            Spacer(Modifier.width(7.dp).fillMaxHeight().clip(CircleShape).background(Brush.verticalGradient(
                listOf(Color(0xff8194ff).copy(.30f),Color(0xff7388f6).copy(.16f),plum.copy(.23f)))))
        }
        Column {
            for(hour in first..last) {
                val hourTime=LocalTime.of(hour,0)
                val group=byHour[hour].orEmpty()
                // A long block reaches over the empty rows after it, and a held one over everything.
                val place=Modifier.fillMaxWidth().zIndex(if(drag.event in group && drag.event!=null)2f else if(group.isEmpty())0f else 1f+(24-hour)/100f).onPlaced{drag.rows[hour]=it}
                Box(if(now?.hour!=hour)place else place.testTag("now").onGloballyPositioned{row->
                    top?.takeIf{it.isAttached}?.let{nowLine.y=(it.localPositionOf(row,Offset.Zero).y+row.size.height*now.minute/60f).toInt()}
                }){
                Row(Modifier.fillMaxWidth().heightIn(min=HOUR)){
                    Spacer(Modifier.width(labelWidth+20.dp))
                    Column(Modifier.weight(1f).heightIn(min=HOUR).testTag("hour-$hour").semantics{if(group.isEmpty())contentDescription="Add at "+model.time(hourTime.toString())}.combinedClickable(onClick={
                        model.selectedDate=date;model.selectedTime=hourTime.toString();model.sheet("captureDate")
                    },onLongClick={model.selectedDate=date;model.selectedTime=hourTime.toString();model.sheet("captureDate")})) {
                        HorizontalDivider(color=colors.outlineVariant)
                        val sideBySide=group.size==2 && group.all{it.overlap && it.kind=="block"} && LocalDensity.current.fontScale<=1.3f
                        if(sideBySide){
                            Row(Modifier.heightIn(min=HOUR).height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                group.forEach { e-> Box(Modifier.weight(1f).fillMaxHeight().padding(top=HOUR*(clock(e).minute/120f))){Block(e,true)} }
                            }
                        } else (group.filter{past(it)>0}.maxByOrNull{past(it)}?.let{group-it+it}?:group).let{items->items.forEach{e->
                            // Whatever goes on longest comes last, so it can reach down to its end.
                            if(group.size==1 && clock(e).minute>0)Spacer(Modifier.height(HOUR*(clock(e).minute/60f)))
                            if(clock(e).minute!=0 && e.kind=="occurrence")Text(model.time(clock(e).toString()),style=type.labelSmall,color=colors.secondary)
                            if(e.kind=="deadline") {
                                val title=model.item(e.taskId)?.title?:"Private"
                                // A deadline is a moment, not a block of work: a flag and ink on the page, with no box.
                                EventPill(model,e,title,Color.Transparent,if(e.done)colors.tertiary else colors.secondary) {
                                    Icon(Icons.Rounded.Flag,null,Modifier.iconSize(14.dp),tint=colors.onSurface)
                                    Text(" "+title+" · "+model.time(clock(e).toString()),color=colors.onSurface,style=type.labelMedium,
                                        textDecoration=if(e.done)TextDecoration.LineThrough else null)
                                }
                            } else Block(e,false,e==items.last())
                        }}
                    }
                }
                RailClock(model,hour,now?.toLocalTime(),labelWidth,occupied=group.isNotEmpty())
                }
            }
        }
        // The time the block would start, or end, beside the hours.
        drag.event?.let{e->
            val at=if(drag.resizing)minute(e)+e.minutes+drag.length-(e.block?.durationMin?:0) else minute(e)+drag.minutes
            val label=model.time(LocalTime.MIDNIGHT.plusMinutes(at.toLong()).toString())
            Text(label,Modifier.zIndex(3f).offset{IntOffset(0,(drag.y(at)-14.dp.toPx()).toInt()-2.dp.roundToPx())}
                .background(colors.onSurface,RoundedCornerShape(6.dp)).padding(horizontal=6.dp,vertical=2.dp).clearAndSetSemantics{},
                style=type.labelMedium,color=colors.surface,maxLines=1,softWrap=false)
        }
    }
}

/** An hour of the timeline: room for an hour of work with its title and time. */
private val HOUR=64.dp
/** Where the held block still is until it is dropped. */
@Composable private fun BoxScope.Ghost() {
    val line=colors.secondary
    Spacer(Modifier.matchParentSize().padding(vertical=2.dp).drawBehind {
        drawRoundRect(line,cornerRadius=CornerRadius(12.dp.toPx()),style=Stroke(1.5.dp.toPx(),pathEffect=PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(),4.dp.toPx()))))
    })
}
