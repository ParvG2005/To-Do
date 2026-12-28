@file:OptIn(ExperimentalLayoutApi::class)
package com.parvg.daylight

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.parvg.daylight.track.LinkValues
import com.parvg.daylight.track.active
import com.parvg.daylight.track.locked
import daylight.core.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val REMIND="Remind me"
private val PRIORITIES=listOf("none","low","medium","high")
private fun capital(text:String)=text.replaceFirstChar{it.uppercase()}

/** New task: one sheet that shows all fields or fewer, and one [form] that holds them either way. */
@Composable internal fun CreationForm(model:Planner,form:Creation,cancel:()->Unit) {
    val focus=remember{FocusRequester()}
    HoldDraft(model){form.isPrivate}
    val task=form.task
    LaunchedEffect(task.input,task.listId,model.state.settings.pauseLearning) {
        if(task.input.isBlank()){form.parsed=ParsedCapture("");return@LaunchedEffect}
        delay(85)
        form.parsed=withContext(Dispatchers.Default){codec.decodeFromString<ParsedCapture>(model.store.parseInList(task.input,task.listId))}
    }
    val isPrivate=form.isPrivate
    LaunchedEffect(task,isPrivate){if(!isPrivate)delay(400);form.keep()}
    LaunchedEffect(model.dictated){model.dictated?.let{form.type(withDictation(task.title,it));model.dictated=null}}
    Fields(model,form,focus,cancel)
}
internal fun withDictation(title:String,spoken:String)=if(title.isBlank())spoken else title.trimEnd()+" "+spoken

@Composable private fun TitleField(model:Planner,form:Creation,focus:FocusRequester,done:()->Unit) {
    // Beside the field, which is laid out later than the sheet around it.
    LaunchedEffect(Unit){focus.requestFocus();if(form.route=="dictate")model.listen?.invoke()}
    Row(verticalAlignment=Alignment.CenterVertically) {
        BasicTextField(form.field,{ next->
            // A hardware Enter does what the keyboard's Done key does.
            if('\n' in next.text && '\n' !in form.task.title)done() else form.type(next)
        },Modifier.weight(1f).testTag("capture-title").focusRequester(focus).padding(vertical=8.dp),
            textStyle=type.titleLarge.copy(color=colors.onSurface),maxLines=4,
            keyboardOptions=KeyboardOptions(imeAction=ImeAction.Done),keyboardActions=KeyboardActions(onDone={done()}),
            cursorBrush=SolidColor(colors.primary),decorationBox={inner->
                Box {
                    if(form.task.title.isEmpty())Text(if(model.talking)"Listening…" else "What do you need to do?",color=colors.secondary,style=type.titleLarge)
                    inner()
                }
            })
        if(model.listen!=null)Action(Icons.Rounded.Mic,"Dictate task"){model.listen?.invoke()}
    }
}

private fun count(n:Int,one:String)=if(n==1)"1 $one" else "$n ${one}s"
/** What is set but has no control of its own among the fewer fields: the group it is in, a glyph and a few words. */
private fun Planner.extras(task:NewTask)=buildList {
    val steps=task.steps.count{it.title.isNotBlank()}
    if(task.notes.isNotBlank())add(Triple("Description",Icons.Rounded.Notes,task.notes.trim()))
    if(task.more.isNotEmpty())add(Triple("Duration and more blocks",Icons.Rounded.MoreTime,count(task.more.size,"more time block")))
    if(steps>0)add(Triple("Subtasks",Icons.Rounded.Checklist,count(steps,"subtask")))
    if(task.tags.isNotBlank())add(Triple("Tags",Icons.Rounded.LocalOffer,task.tags.trim()))
    if(task.allLinks.isNotEmpty())add(Triple("Links",Icons.Rounded.Public,count(task.allLinks.size,"link")))
    val linked=task.waitsOn.size+task.holdsUp.size
    if(linked>0)add(Triple("Waits on / Blocks",Icons.Rounded.Link,count(linked,"linked task")))
    trackerName(task)?.let{add(Triple("Tracker",Icons.Rounded.DonutLarge,it))}
}
private fun Planner.trackerName(task:NewTask)=state.tracking?.trackers?.find{it.id==task.tracker?.trackerId}?.name

private fun Creation.clearPreset() {
    task=task.copy(preset=null,steps=emptyList(),tags="",priority="none")
}
@Composable private fun Suggestions(model:Planner,form:Creation) {
    val found=form.parsed.suggestions
    form.task.preset?.let{Strip{Chip(it.name+"  ×",true){form.clearPreset()}};return}
    if(found.isEmpty())return
    Strip {
        found.take(3).forEach { suggestion->
            Row(Modifier.clip(shape).background(colors.surfaceVariant),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.clickable{form.use(model,suggestion)}.padding(start=12.dp,top=8.dp,bottom=8.dp)) {
                    Text(suggestion.name,style=type.titleMedium)
                    val setup=listOfNotNull(model.folder(suggestion.listId)?.name?:"Inbox",suggestion.durationMin?.let(::duration),suggestion.timeOfDay?.let(model::time)).joinToString(" · ")
                    Text(setup,Modifier.spoken(setup),style=type.bodySmall)
                }
                Action(Icons.Rounded.Close,"Dismiss "+suggestion.name) {
                    if(model.send(DismissSuggestion(suggestion.id)))form.parsed=form.parsed.copy(suggestions=form.parsed.suggestions-suggestion)
                }
            }
        }
    }
}
/** Fills in a suggestion. What was already typed or chosen by hand stays. */
private fun Creation.use(model:Planner,suggestion:Preset) {
    val read=reading
    val names=task.steps.map{it.title}
    var next=task.copy(preset=suggestion,listId=task.listId?:suggestion.listId,
        steps=task.steps+suggestion.steps.filter{it !in names}.map{NewStep(UUID.randomUUID().toString(),it)},
        tags=(task.tags.split(',').map{it.trim()}.filter{it.isNotEmpty()}+suggestion.tags).distinct().joinToString(", "),
        priority=if(task.priority=="none")suggestion.priority else task.priority)
    // The usual length becomes work time. It never touches the deadline.
    suggestion.durationMin?.takeIf{suggestion.block==null}?.let{minutes->
        next=next.withWork(read.work?.copy(durationMin=minutes)?:suggestion.timeOfDay?.let{at->
            WorkBlock(date=read.due?.date?:model.today.toString(),time=at,durationMin=minutes)
        }?:model.newWork(read.due,minutes))
    }
    task=next
}

/** The two dates. Setting or clearing one never touches the other. */
@Composable private fun ColumnScope.Dates(model:Planner,form:Creation,read:Reading) {
    var open by rememberSaveable{mutableStateOf("")}
    val due=read.due
    val work=read.work
    fun setDue(value:Deadline?){form.task=form.task.withDue(value)}
    fun setWork(value:WorkBlock?){form.task=form.task.withWork(value)}
    @Composable fun DueRow() {
        DateRow(Icons.Rounded.Flag,"Deadline",due?.let{model.deadlineLabel(it,form.named)},open=="Deadline",{
            if(due==null)setDue(Deadline(model.today.toString()))
            open=if(open=="Deadline")"" else "Deadline"
        }){setDue(null);if(open=="Deadline")open=""}
        if(open=="Deadline" && due!=null)DateFields{DeadlineFields(model,due,::setDue)}
    }
    @Composable fun WorkRow() {
        DateRow(Icons.Rounded.Schedule,WORK_ON_IT,work?.let{model.workLabel(it,form.named)},open==WORK_ON_IT,{
            if(work==null)setWork(model.newWork(due))
            open=if(open==WORK_ON_IT)"" else WORK_ON_IT
        }){setWork(null);if(open==WORK_ON_IT)open=""}
        val late=model.lateNote(due,form.named).takeIf{work!=null && model.endsLate(work,due)}
        if(open==WORK_ON_IT && work!=null)DateFields{WorkFields(model,work,late,::setWork)}
        else if(late!=null)Text(late,Modifier.padding(start=44.dp,end=14.dp,bottom=10.dp),style=type.bodySmall,color=colors.secondary)
    }
    DueRow()
    if(!form.task.asWork)SwapDay(form,read)
    HorizontalDivider(color=colors.outlineVariant)
    WorkRow()
    if(form.task.asWork)SwapDay(form,read)
}
/** A typed "Friday" is a deadline. One tap makes it the day to work on it, and another turns it back. */
@Composable private fun SwapDay(form:Creation,read:Reading) {
    val day=read.day?:return
    val name=LocalDate.parse(day).format(DateTimeFormatter.ofPattern("EEE"))
    TextButton({form.task=form.task.copy(asWork=!form.task.asWork)},Modifier.padding(start=32.dp)) {
        Text(if(form.task.asWork)"Deadline $name instead" else "Work on $name instead")
    }
}
@Composable private fun ListChoice(model:Planner,form:Creation,close:()->Unit) {
    var naming by rememberSaveable{mutableStateOf(false)}
    fun choose(id:String?){form.task=form.task.copy(listId=id);close()}
    Line("Inbox",icon=Icons.Rounded.Inbox){choose(null)}
    model.lists.forEach { l->
        Line(if(l.isPrivate && !model.state.unlocked)"Private" else l.name,icon=if(l.isPrivate)Icons.Rounded.Lock else Icons.Rounded.List) {
            if(l.isPrivate)model.unlock{choose(l.id)} else choose(l.id)
        }
    }
    Line("New list",icon=Icons.Rounded.Add){naming=true}
    if(naming)Prompt("New list",submit="Create",close={naming=false}) {
        if(model.send(CreateList(it,"blue"),"List created"))choose(model.lastId)
    }
}

// ---- The sheet

@Composable private fun Fields(model:Planner,form:Creation,focus:FocusRequester,cancel:()->Unit) {
    val scroll=rememberScrollState()
    val keyboard=LocalSoftwareKeyboardController.current
    val dragged by scroll.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragged){if(dragged)keyboard?.hide()}
    // The sheet can sign up for Back after the keyboard does. Back still puts the keyboard away first.
    BackHandler(WindowInsets.isImeVisible){keyboard?.hide()}
    var again by remember{mutableIntStateOf(0)}
    // The next task starts at its title, at the top.
    LaunchedEffect(again){if(again>0){scroll.scrollTo(0);focus.requestFocus();keyboard?.show()}}
    val large=LocalDensity.current.fontScale>1.3f
    @Composable fun Next() {
        val ready=form.task.input.isNotBlank()
        HorizontalDivider(color=colors.outlineVariant)
        FlowRow(Modifier.fillMaxWidth().padding(start=20.dp,end=20.dp,top=4.dp,bottom=4.dp),horizontalArrangement=Arrangement.SpaceBetween) {
            Added(model,if(again>0)model.message else null)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
                TextButton({if(form.save(another=true))again++},enabled=ready){Text("Add another")}
                Button({form.save()},enabled=ready,colors=ButtonDefaults.buttonColors(containerColor=fillBlue,contentColor=Color.White)){Text("Add")}
            }
        }
    }
    // The full height from the start, so typing, opening a row and changing the layout never move the sheet.
    BoxWithConstraints(Modifier.fillMaxSize().imePadding().testTag("sheet-content")) {
        // With little height, as in landscape above the keyboard, the last row scrolls away so the title stays in sight.
        val short=maxHeight<(if(large)480.dp else 320.dp)
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton(cancel){Text("Cancel")}
                Text(if(form.parent==null)"New task" else "Add step",Modifier.semantics{heading()},style=type.titleLarge)
                TextButton({form.allFields=!form.allFields;model.showsAllFields=form.allFields}) {
                    Text(if(form.allFields)"Fewer fields" else "All fields")
                }
            }
            Column(Modifier.weight(1f).verticalScroll(scroll)) {
                Column(Modifier.padding(horizontal=20.dp).padding(bottom=20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    TitleField(model,form,focus){form.save()}
                    Suggestions(model,form)
                    if(form.allFields)Main(model,form) else Fewer(model,form)
                    Text("Try “every Tue 7:30am” or “tomorrow 1pm for 20 min”",style=type.bodySmall,color=colors.secondary)
                    if(form.allFields)More(model,form)
                }
                if(short)Next()
            }
            if(!short)Next()
        }
    }
}
/** What Add another just saved. Its Undo removes that task and leaves the one being typed. */
@Composable private fun Added(model:Planner,message:Notice?) {
    Row(Modifier.heightIn(min=48.dp).semantics{liveRegion=LiveRegionMode.Polite},verticalAlignment=Alignment.CenterVertically) {
        if(message==null)return@Row
        Text(message.text,Modifier.weight(1f,fill=false).widthIn(max=180.dp),style=type.bodyMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
        message.change?.let{change->TextButton({model.undo(change)}){Text("Undo")}}
    }
}
/** The two dates, and a chip for each other common field. Anything else that is set is listed, and opens among all fields. */
@Composable private fun Fewer(model:Planner,form:Creation) {
    val task=form.task
    val read=form.reading
    var menu by rememberSaveable{mutableStateOf("")}
    fun change(next:NewTask){form.task=next}
    fun toggle(which:String){menu=if(menu==which)"" else which}
    val alerts=read.alerts.orEmpty()
    if(read.rule!=null || alerts.isNotEmpty() || task.hashtags.isNotEmpty())Strip {
        read.rule?.let{Chip(model.captureRule(it)+"  ×",true){change(task.copy(rule=null,dropRule=true))}}
        alerts.forEach{alert->Chip(model.captureAlert(read.fit(alert)?:alert)+"  ×",true){change(task.copy(alerts=alerts-alert))}}
        task.hashtags.forEach{tag->Chip("#$tag  ×"){form.type(task.title.replace("#$tag","").trim())}}
    }
    Panel{Dates(model,form,read)}
    Strip {
        if(form.parent==null)Chip(model.folder(task.listId)?.name?:"Inbox",task.listId!=null){toggle("List")}
        Chip(if(task.priority=="none")"Priority" else capital(task.priority),task.priority!="none"){toggle("Priority")}
        Chip(REMIND,alerts.isNotEmpty()){toggle(REMIND)}
        Chip("Repeat",read.rule!=null){toggle("Repeat")}
    }
    when(menu) {
        "List"->ListChoice(model,form){menu=""}
        "Priority"->Strip{PRIORITIES.forEach{p->Chip(capital(p),task.priority==p){change(task.copy(priority=p));menu=""}}}
        "Repeat"->RuleDialog(read.rule,{menu=""},model){change(task.copy(rule=it,dropRule=it==null));menu=""}
        REMIND->Column(verticalArrangement=Arrangement.spacedBy(10.dp)){Reminders(model,form,read)}
    }
    val more=model.extras(task)
    if(more.isNotEmpty())Panel {
        more.forEachIndexed{i,(group,icon,text)->
            if(i>0)HorizontalDivider(color=colors.outlineVariant)
            // Looking at one field is not a choice of layout, so the next sheet still opens with fewer.
            Line(text,icon=icon){change(task.copy(open=(task.open+group).distinct()));form.allFields=true}
        }
    }
}
/** The fields people set most, labelled from the start. The first four stay above the keyboard. */
@Composable internal fun Main(model:Planner,form:Creation) {
    val task=form.task
    val read=form.reading
    var open by rememberSaveable{mutableStateOf("")}
    fun toggle(which:String){open=if(open==which)"" else which}
    Panel {
        if(form.parent==null && form.scene==null) {
            DateRow(Icons.Rounded.List,"List",model.folder(task.listId)?.name,open=="List",{toggle("List")},"Inbox",null)
            if(open=="List")ListChoice(model,form){open=""}
            HorizontalDivider(color=colors.outlineVariant)
        }
        Dates(model,form,read)
        HorizontalDivider(color=colors.outlineVariant)
        DateRow(Icons.Rounded.SignalCellularAlt,"Priority",capital(task.priority).takeIf{task.priority!="none"},open=="Priority",{toggle("Priority")},clear=null)
        if(open=="Priority")DateFields{Strip{PRIORITIES.forEach{p->Chip(capital(p),task.priority==p){form.task=form.task.copy(priority=p);open=""}}}}
        HorizontalDivider(color=colors.outlineVariant)
        val alerts=read.alerts
        DateRow(Icons.Rounded.Notifications,REMIND,when {
            alerts==null->if(read.anchor==null)null else "Usual"
            alerts.isEmpty()->null
            else->(if(alerts.size==1)model.captureAlert(read.fit(alerts[0])?:alerts[0]) else count(alerts.size,"reminder"))+
                if(form.scene!=null || model.usual(read).isEmpty())"" else " + usual"
        },open==REMIND,{toggle(REMIND)},clear=if(alerts.isNullOrEmpty())null else {{form.task=form.task.copy(alerts=emptyList())}})
        if(open==REMIND)DateFields{Reminders(model,form,read)}
        HorizontalDivider(color=colors.outlineVariant)
        DateRow(Icons.Rounded.Repeat,"Repeat",read.rule?.let(model::captureRule),open=="Repeat",{toggle("Repeat")},clear={form.task=form.task.copy(rule=null,dropRule=true)})
        if(open=="Repeat")RuleDialog(read.rule,{open=""},model,pausable=form.scene==null){open="";form.task=form.task.copy(rule=it,dropRule=it==null)}
    }
}
/** The dates that also get their usual reminder, because none of the chosen ones is for them. */
private fun Planner.usual(read:Reading):List<String> {
    val own=read.alerts?.mapNotNull{read.fit(it)?.anchor}?:return emptyList()
    val defaults=state.settings.alertDefaults
    if(own.isEmpty())return emptyList()
    return listOfNotNull(
        "work time".takeIf{read.work!=null && "block" !in own && (if(read.work.time==null)defaults.allDayTime else defaults.blockMin)!=null},
        "deadline".takeIf{read.due!=null && "deadline" !in own && (if(read.due.time==null)defaults.dateTime else defaults.timedMin)!=null})
}
private val times=listOf(0 to "At the time",10 to "10 min before",30 to "30 min before",60 to "1 hour before")
/** Reminders relative to the dates that are set, and at any date and time. Several can be on. */
@Composable private fun ColumnScope.Reminders(model:Planner,form:Creation,read:Reading) {
    val chosen=read.alerts.orEmpty().map{read.fit(it)?:it}
    fun set(value:List<Alert>?){form.task=form.task.copy(alerts=value)}
    if(chosen.isNotEmpty())FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        chosen.forEach{alert->Chip(model.captureAlert(alert)+"  ×",true){set(chosen-alert)}}
    }
    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        // A template says exactly which reminders its steps get.
        if(form.scene==null)Chip("Usual",read.alerts==null){set(null)}
        Chip("None",read.alerts?.isEmpty()==true){set(emptyList())}
    }
    val usual=if(form.scene==null)model.usual(read) else emptyList()
    if(usual.isNotEmpty())Text("The "+usual.joinToString(" and the ")+(if(usual.size==1)" keeps its" else " keep their")+" usual reminder.",
        style=type.bodySmall,color=colors.secondary)
    @Composable fun Before(title:String,anchor:String,timed:Boolean) {
        SectionLabel(title)
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            val options=if(timed)times.map{(m,label)->label to Alert(anchor=anchor,offsetMin=-m)}+("1 day before" to Alert(anchor=anchor,daysBefore=1))
                else listOf(0 to "On the day",1 to "1 day before").map{(days,label)->label+" · "+model.time("09:00") to Alert(anchor=anchor,daysBefore=days,time="09:00")}
            options.forEach{(label,alert)->Chip(label,alert in chosen){set(if(alert in chosen)chosen-alert else chosen+alert)}}
        }
    }
    read.work?.let{Before("Work","block",it.time!=null)}
    read.due?.let{Before("Deadline","deadline",it.time!=null)}
    if(read.anchor=="occurrence")Before("Each repeat","occurrence",!read.rule?.times.isNullOrEmpty())
    // A reminder of its own, tied to neither date. It is set at once, so Save never misses it.
    var at by rememberSaveable{mutableStateOf<String?>(null)}
    var past by rememberSaveable{mutableStateOf(false)}
    fun alert(moment:LocalDateTime)=Alert(zone=model.now.zone.id,epochMillis=moment.atZone(model.now.zone).toInstant().toEpochMilli())
    val moment=at?.let(LocalDateTime::parse)?.takeIf{alert(it) in chosen}
    if(moment!=null) {
        fun move(next:LocalDateTime) {
            past=next.atZone(model.now.zone)<=model.now
            if(!past){set((chosen-alert(moment)+alert(next)).distinct());at=next.toString()}
        }
        val pickDate=datePicker(model,moment.toLocalDate().toString()){move(LocalDate.parse(it).atTime(moment.toLocalTime()))}
        val pickTime=timePicker(model,moment.toLocalTime().toString()){move(moment.toLocalDate().atTime(LocalTime.parse(it)))}
        DatePair({DateBox("Date",moment.format(DateTimeFormatter.ofPattern("EEE d MMM")),it,pickDate)},
            {DateBox("Time",model.time(moment.toLocalTime().toString()),it,pickTime)})
        if(past)Text("Choose a future date and time.",style=type.bodySmall,color=colors.error)
    }
    TextButton({
        val next=generateSequence(model.today.plusDays(1).atTime(9,0)){it.plusDays(1)}.first{alert(it) !in chosen}
        set(chosen+alert(next));at=next.toString();past=false
    }){Text(if(moment==null)"Date and time" else "Another date and time")}
}

/** A group that stays closed until it is needed. Closed, it still says what it holds. */
@Composable private fun Group(form:Creation,title:String,icon:ImageVector,value:String?,content:@Composable ColumnScope.()->Unit) {
    val open=title in form.task.open
    val stack=LocalDensity.current.fontScale>1.3f
    Row(Modifier.fillMaxWidth().expander(open){form.toggle(title)}.heightIn(min=52.dp).padding(horizontal=14.dp,vertical=8.dp),
        horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically) {
        Icon(icon,null,Modifier.iconSize(20.dp),tint=colors.secondary)
        @Composable fun Value(modifier:Modifier) {
            if(!value.isNullOrBlank())Text(value,modifier,style=type.labelLarge,color=colors.primary,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        Column(Modifier.weight(1f)) {
            Text(title,style=type.bodyLarge)
            if(stack)Value(Modifier)
        }
        if(!stack)Value(Modifier.widthIn(max=140.dp))
        Icon(if(open)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,null,Modifier.iconSize(),tint=colors.secondary)
    }
    if(open)DateFields(content)
}
@Composable internal fun More(model:Planner,form:Creation) {
    val task=form.task
    val read=form.reading
    fun change(next:NewTask){form.task=next}
    Panel {
        Group(form,"Description",Icons.Rounded.Notes,task.notes.trim().lineSequence().first()) {
            Entry("Description",task.notes,3){change(task.copy(notes=it))}
        }
        HorizontalDivider(color=colors.outlineVariant)
        Group(form,"Duration and more blocks",Icons.Rounded.MoreTime,
            if(task.more.isEmpty())read.work?.takeIf{it.time!=null}?.let{duration(it.durationMin)} else count(task.more.size+(if(read.work==null)0 else 1),"block")){Blocks(model,form,read)}
        HorizontalDivider(color=colors.outlineVariant)
        if(form.scene==null) {
            Group(form,"Subtasks",Icons.Rounded.Checklist,task.steps.count{it.title.isNotBlank()}.takeIf{it>0}?.toString()){Subtasks(form)}
            HorizontalDivider(color=colors.outlineVariant)
        }
        Group(form,"Tags",Icons.Rounded.LocalOffer,task.allTags.joinToString{"#$it"}) {
            Entry("Tags, separated by commas",task.tags){change(task.copy(tags=it))}
            val used=remember(model.state.tasks){model.visible.flatMap{it.tags}.groupingBy{it}.eachCount().entries.sortedByDescending{it.value}.take(8).map{it.key}}
            val unused=used-task.allTags.toSet()
            if(unused.isNotEmpty())FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                unused.forEach{tag->Chip("#$tag"){change(task.copy(tags=(task.tags.trim().trimEnd(',').split(',').map{it.trim()}.filter{it.isNotEmpty()}+tag).joinToString(", ")))}}
            }
        }
        HorizontalDivider(color=colors.outlineVariant)
        Group(form,"Links",Icons.Rounded.Public,task.allLinks.size.takeIf{it>0}?.toString()) {
            Entry("Links, one per line",task.links,2){change(task.copy(links=it))}
        }
        HorizontalDivider(color=colors.outlineVariant)
        Group(form,"Waits on / Blocks",Icons.Rounded.Link,(task.waitsOn.size+task.holdsUp.size).takeIf{it>0}?.toString()){Links(model,form)}
        if(form.scene==null) {
            HorizontalDivider(color=colors.outlineVariant)
            Group(form,"Tracker",Icons.Rounded.DonutLarge,model.trackerName(task)){TrackerFields(model,form)}
        }
    }
}
@Composable private fun Entry(label:String,value:String,lines:Int=1,change:(String)->Unit) =
    OutlinedTextField(value,change,Modifier.fillMaxWidth(),label={Text(label)},minLines=lines)

@Composable private fun Blocks(model:Planner,form:Creation,read:Reading) {
    val task=form.task
    var open by rememberSaveable{mutableIntStateOf(-1)}
    // How long the work takes. Without a day yet, one is suggested before the deadline.
    val work=read.work
    if(work?.time!=null || work==null)Strip{listOf(15,30,45,60,90).forEach{m->
        Chip(duration(m),work?.durationMin==m){form.task=task.withWork(work?.copy(durationMin=m)?:model.newWork(read.due,m))}
    }}
    task.more.forEachIndexed { i,block->
        val late=model.lateNote(read.due,form.named).takeIf{model.endsLate(block,read.due)}
        Panel {
            DateRow(Icons.Rounded.Schedule,"Time block ${i+2}",model.workLabel(block,form.named),open==i,{open=if(open==i)-1 else i}) {
                form.task=task.copy(more=task.more.filterIndexed{j,_->j!=i});open=-1
            }
            if(open==i)DateFields{WorkFields(model,block,late){next->form.task=form.task.copy(more=form.task.more.toMutableList().apply{set(i,next)})}}
            else if(late!=null)Text(late,Modifier.padding(start=44.dp,end=14.dp,bottom=10.dp),style=type.bodySmall,color=colors.secondary)
        }
    }
    TextButton({
        // The first one goes in the row above; the next ones follow a day after the last.
        val last=task.more.lastOrNull()?:read.work
        if(last==null)form.task=task.withWork(model.newWork(read.due))
        else {
            form.task=task.copy(more=task.more+last.copy(date=LocalDate.parse(last.date).plusDays(1).toString(),epochMillis=null))
            open=task.more.size
        }
    }){Text("Add time block")}
}

@Composable private fun Subtasks(form:Creation) {
    val steps=form.task.steps
    val focus=remember{FocusRequester()}
    var newest by remember{mutableStateOf<String?>(null)}
    fun set(next:List<NewStep>){form.task=form.task.copy(steps=next)}
    fun add(at:Int,depth:Int) {
        val step=NewStep(UUID.randomUUID().toString(),depth=depth)
        set(steps.toMutableList().apply{add(at,step)})
        newest=step.key
    }
    LaunchedEffect(newest){if(newest!=null)runCatching{focus.requestFocus()}}
    steps.forEachIndexed { i,step->key(step.key) {
        Row(Modifier.fillMaxWidth().padding(start=(step.depth.coerceAtMost(5)*20).dp),verticalAlignment=Alignment.CenterVertically) {
            Icon(Icons.Rounded.RadioButtonUnchecked,null,Modifier.iconSize(20.dp),tint=colors.secondary)
            BasicTextField(step.title,{text->set(steps.map{if(it.key==step.key)it.copy(title=text.replace("\n"," ")) else it})},
                Modifier.weight(1f).then(if(step.key==newest)Modifier.focusRequester(focus) else Modifier).heightIn(min=48.dp).padding(horizontal=10.dp,vertical=12.dp)
                    .semantics{contentDescription="Subtask";stateDescription="Level ${step.depth+1}"},
                textStyle=type.bodyLarge.copy(color=colors.onSurface),cursorBrush=SolidColor(colors.primary),
                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Next),
                keyboardActions=KeyboardActions(onNext={if(step.title.isNotBlank())add(steps.branchEnd(i),step.depth)}),
                decorationBox={inner->Box{if(step.title.isEmpty())Text("Subtask",style=type.bodyLarge,color=colors.secondary);inner()}})
            val above=steps.above(i)?.let(steps::get)
            Menu("Options for "+step.title.ifBlank{"subtask"},buildList {
                if(above!=null)add("Make it a step of “${above.title.ifBlank{"Subtask"}}”" to {set(steps.nested(i,1))})
                if(step.depth>0)add("Move out one level" to {set(steps.nested(i,-1))})
                add("Remove" to {val end=steps.branchEnd(i);set(steps.filterIndexed{j,_->j !in i until end})})
            })
        }
    } }
    TextButton({add(steps.size,0)}){Text("Add subtask")}
}

@Composable private fun ColumnScope.Links(model:Planner,form:Creation) {
    val task=form.task
    var adding by rememberSaveable{mutableStateOf<String?>(null)}
    val scene=form.scene
    val others=scene?.steps?.invoke()
    @Composable fun Side(title:String,ids:List<String>,button:String,remove:(String)->Unit) {
        SectionLabel(title)
        ids.forEach { id->
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                val name=if(others==null)model.item(id)?.title?:"Private task" else others.find{it.id==id}?.title.orEmpty()
                Text(name,Modifier.weight(1f),style=type.bodyMedium)
                Action(Icons.Rounded.Close,"Remove $name"){remove(id)}
            }
        }
        TextButton({adding=title}){Text(button)}
    }
    Side("Waits on",task.waitsOn,if(scene==null)"Add a task to wait on" else "Add a step to wait on"){id->form.task=task.copy(waitsOn=task.waitsOn-id)}
    Side("Blocks",task.holdsUp,if(scene==null)"Add a task this blocks" else "Add a step this blocks"){id->form.task=task.copy(holdsUp=task.holdsUp-id)}
    adding?.let { side->
        val taken=(task.waitsOn+task.holdsUp).toSet()
        val what=if(scene==null)"task" else "step"
        TaskPicker(model,if(side=="Blocks")"Add a $what this blocks" else "Add a $what to wait on",
            {it.id !in taken && if(scene==null)!it.done && it.id!=form.parent?.id else scene.mayLink(it.id,side!="Blocks")},{adding=null},others) { id->
            form.task=if(side=="Blocks")task.copy(holdsUp=task.holdsUp+id) else task.copy(waitsOn=task.waitsOn+id)
            adding=null
        }
    }
}

@Composable private fun TrackerFields(model:Planner,form:Creation) {
    val task=form.task
    val trackers=model.state.tracking?.trackers.orEmpty().filter{it.active}
    val linked=trackers.find{it.id==task.tracker?.trackerId}
    if(trackers.isEmpty()) {
        Text("Add a tracker in Track first.",style=type.bodySmall,color=colors.secondary)
        return
    }
    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        trackers.forEach { t->
            Chip(if(t.locked)"Private" else t.name,t.id==linked?.id) {
                if(t.locked)model.unlock() else form.task=task.copy(tracker=if(t.id==linked?.id)null else TrackerChoice(t.id))
            }
        }
    }
    if(linked!=null && !linked.locked)key(linked.id) {
        Text("Logged when the task is done.",style=type.bodySmall,color=colors.secondary)
        LinkValues(model,linked,task.tracker?.values.orEmpty()){form.task=form.task.copy(tracker=TrackerChoice(linked.id,it))}
    }
}
