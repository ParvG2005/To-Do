package com.parvg.daylight

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import daylight.core.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

import com.parvg.daylight.track.TrackSheet
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun SheetContent(model:Planner,route:String) {
    if(route.startsWith("track")){TrackSheet(model,route);return}
    val kind=route.substringBefore('/')
    val task=model.item(route.substringAfter('/').substringBefore('/'))
    val capture=kind in listOf("capture","captureDate","dictate","addStep")
    var title by rememberSaveable(stateSaver=TextFieldValue.Saver) {
        mutableStateOf(titleAtEnd(model.sharedTitle))
    }
    var discard by rememberSaveable { mutableStateOf(false) }
    fun requestClose():Boolean {
        if(capture && title.text.isNotBlank()){discard=true;return false}
        return true
    }
    val state=rememberModalBottomSheetState(skipPartiallyExpanded=true,confirmValueChange={it!=SheetValue.Hidden || requestClose()})
    ModalBottomSheet(onDismissRequest={if(requestClose())model.dismiss()},sheetState=state,
        sheetMaxWidth=600.dp,containerColor=colors.surface,contentColor=colors.onSurface,
        shape=RoundedCornerShape(topStart=12.dp,topEnd=12.dp)){
        Column(Modifier.fillMaxWidth().imePadding().testTag("sheet-content")
            // Catch up scrolls its own list, with the buttons below it.
            .then(if(kind=="catchUp")Modifier else Modifier.verticalScroll(rememberScrollState())).padding(start=20.dp,end=20.dp,bottom=22.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)) {
            when {
                capture -> CaptureForm(model,kind,task,title,{title=it}){if(requestClose())model.dismiss()}
                kind in listOf("schedule","deadline","repeat","postpone")->TimingSheet(model,route)
                kind=="catchUp"->CatchUpSheet(model)
                kind=="alerts" && task!=null->AlertsEditor(model,task)
                kind=="edit" && task!=null->{
                    var name by rememberSaveable {mutableStateOf(task.title)}
                    var notes by rememberSaveable {mutableStateOf(task.notes)}
                    Text("Edit task",style=type.headlineMedium)
                    OutlinedTextField(name,{name=it},Modifier.fillMaxWidth(),label={Text("Title")})
                    OutlinedTextField(notes,{notes=it},Modifier.fillMaxWidth(),label={Text("Notes")},minLines=3)
                    Primary("Save",name.isNotBlank()){if(model.send(EditTask(task.id,name,notes),"Task updated"))model.dismiss()}
                }
                else->LibrarySheet(model,route)
            }
        }
        if(discard)Ask("Discard draft?","This task hasn’t been added yet.","Discard","Keep editing",{discard=false}){model.dismiss()}
    }
}

/** Tells the model what the open form holds, so closing it or relocking Private can treat it correctly. */
@Composable internal fun HoldDraft(model:Planner,changed:()->Boolean={false},isPrivate:()->Boolean) {
    SideEffect{model.draft=FormDraft(changed,isPrivate)}
    DisposableEffect(model){onDispose{model.draft=null}}
}
/** Runs [clear] when Private has relocked since this screen was last shown, also after a return through Back. */
@Composable internal fun OnRelock(model:Planner,clear:()->Unit) {
    var open by rememberSaveable{mutableStateOf(false)}
    if(model.state.unlocked)open=true else if(open){open=false;clear()}
}

private val hashTag=Regex("""(?<!\S)#([\p{L}\p{N}_-]+)""")
private fun titleAtEnd(text:String)=TextFieldValue(text, TextRange(text.length))
internal fun withDictation(title:String,spoken:String)=if(title.isBlank())spoken else title.trimEnd()+" "+spoken
@Composable private fun CaptureForm(model:Planner,kind:String,parent:Task?,draft:TextFieldValue,change:(TextFieldValue)->Unit,cancel:()->Unit) {
    val title=draft.text
    val focus=remember{FocusRequester()}
    val initialList=if(parent!=null)parent.listId else model.route.takeIf{it.startsWith("list/")}?.substringAfter('/')
    var list by rememberSaveable{mutableStateOf(initialList)}
    var advanced by rememberSaveable{mutableStateOf(false)}
    var priority by rememberSaveable{mutableStateOf("none")}
    var steps by rememberSaveable{mutableStateOf("")}
    var tags by rememberSaveable{mutableStateOf("")}
    var notes by rememberSaveable{mutableStateOf(model.sharedLink)}
    var menu by rememberSaveable{mutableStateOf("")}
    var dates by rememberSaveable{mutableStateOf("")} // the date row that is open
    var choice by rememberSaveable{mutableStateOf<String?>(null)}
    val preset=choice?.let{codec.decodeFromString<Preset>(it)}
    var ignore by rememberSaveable{mutableStateOf(false)}
    // Per-part removal of parsed chips, as on iOS: each chip drops only its own part.
    var dropDue by rememberSaveable{mutableStateOf(false)}
    var dropBlock by rememberSaveable{mutableStateOf(false)}
    var droppedAlerts by rememberSaveable{mutableStateOf(listOf<Int>())}
    // Dates set by hand, which win over typed ones. A tapped hour starts as work time and a tapped day as a deadline.
    val tapped=model.selectedDate.toString().takeIf{kind=="captureDate"}
    var tappedDue by rememberSaveable{mutableStateOf(tapped!=null && model.selectedTime==null)}
    var tappedWork by rememberSaveable{mutableStateOf(tapped!=null && model.selectedTime!=null)}
    var dueText by rememberSaveable{mutableStateOf<String?>(null)}
    var workText by rememberSaveable{mutableStateOf<String?>(null)}
    var removeRule by rememberSaveable{mutableStateOf(false)}
    var ruleText by rememberSaveable{mutableStateOf<String?>(null)}
    var offset by rememberSaveable{mutableStateOf<Int?>(null)}
    var reminder by rememberSaveable{mutableStateOf(true)}
    val manualRule=ruleText?.let{codec.decodeFromString<RepeatRule>(it)}
    val input=title.replace(hashTag,"").trim()
    val hashtags=hashTag.findAll(title).map{it.groupValues[1]}.toList()
    var parsed by remember{mutableStateOf(ParsedCapture(""))}
    // Text with only a time parses as today; on a tapped day it means that day.
    fun onTappedDay(date:String)=if(tapped!=null && date==model.today.toString())tapped else date
    fun dueOf(p:ParsedCapture)=dueText?.let{codec.decodeFromString<Deadline>(it)}
        ?:p.deadline?.takeUnless{dropDue}?.let{if(it.time==null)it else it.copy(date=onTappedDay(it.date),epochMillis=null)}
        ?:tapped?.takeIf{tappedDue}?.let{Deadline(it)}?:preset?.deadline?.takeUnless{dropDue}
    fun workOf(p:ParsedCapture)=workText?.let{codec.decodeFromString<WorkBlock>(it)}
        ?:p.block?.takeUnless{dropBlock}?.let{it.copy(date=onTappedDay(it.date),epochMillis=null)}
        ?:tapped?.takeIf{tappedWork}?.let{WorkBlock(date=it,time=model.selectedTime)}?:preset?.block?.takeUnless{dropBlock}
    fun setDue(value:Deadline?){dueText=value?.let{codec.encodeToString(Deadline.serializer(),it)};if(value==null){dropDue=true;tappedDue=false}}
    fun setWork(value:WorkBlock?){workText=value?.let{codec.encodeToString(WorkBlock.serializer(),it)};if(value==null){dropBlock=true;tappedWork=false}}
    val due=dueOf(if(ignore)ParsedCapture("") else parsed)
    val work=workOf(if(ignore)ParsedCapture("") else parsed)
    HoldDraft(model){list!=null && model.folder(list)?.isPrivate!=false}
    val store=model.store
    LaunchedEffect(input,list,model.state.settings.pauseLearning){
        if(input.isBlank()){parsed=ParsedCapture("");return@LaunchedEffect}
        delay(85)
        parsed=withContext(Dispatchers.Default){codec.decodeFromString<ParsedCapture>(store.parseInList(input,list))}
    }
    LaunchedEffect(Unit){focus.requestFocus();if(kind=="dictate")model.listen?.invoke()}
    LaunchedEffect(model.dictated){model.dictated?.let{change(titleAtEnd(withDictation(title,it)));model.dictated=null}}
    var added by remember{mutableStateOf(false)} // Enter can report twice, and Add can be tapped twice, before the sheet is gone
    fun add(){
        if(added)return
        val raw=if(ignore)ParsedCapture(input) else codec.decodeFromString<ParsedCapture>(store.parseInList(input,list))
        val p=raw.copy(alerts=raw.alerts.filterIndexed{i,_->i !in droppedAlerts})
        val due=dueOf(raw)
        val work=workOf(raw)
        val rule=if(removeRule)null else manualRule?:p.repeatRule?:preset?.repeatRule
        val anchor=when {work!=null->"block";due!=null->"deadline";rule!=null->"occurrence";else->null}
        val selected=offset
        if(selected!=null && anchor==null){model.error="Choose a date or repeat schedule for this alert.";return}
        val alerts=when{
            !reminder->emptyList()
            selected!=null->listOf(Alert(anchor=requireNotNull(anchor),offsetMin=selected))
            p.alerts.isNotEmpty()->p.alerts
            else->preset?.alerts?.takeIf{it.isNotEmpty()}
        }
        val cmd=CreateTask(title=p.title,listId=list,parentId=parent?.id,notes=notes.trim(),
            tags=(tags.split(",").map{it.trim().removePrefix("#")}.filter{it.isNotBlank()}+hashtags).distinct(),
            priority=priority,deadline=due,steps=steps.lines().map{it.trim()}.filter{it.isNotEmpty()},block=work,repeatRule=rule,
            suggestionId=preset?.id,prerequisites=preset?.prerequisites.orEmpty(),alerts=alerts)
        if(model.send(cmd,if(parent==null)"Task added" else "Step added")){added=true;model.dismiss()}
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
        TextButton(cancel){Text("Cancel")}
        Text(if(parent==null)"New task" else "Add step",style=type.titleLarge)
        Button(onClick=::add,enabled=input.isNotBlank(),colors=ButtonDefaults.buttonColors(containerColor=fillBlue,contentColor=Color.White)){Text("Add")}
    }
    androidx.compose.foundation.text.BasicTextField(draft,{ next ->
        if('\n' in next.text && '\n' !in title){if(input.isNotBlank())add();return@BasicTextField} // hardware Enter submits, like the IME Done key
        change(next)
        if(next.text!=title){
            ignore=false;removeRule=false;dropDue=false;dropBlock=false;droppedAlerts=emptyList()
        }
    },Modifier.fillMaxWidth().testTag("capture-title").focusRequester(focus).padding(vertical=8.dp),
        textStyle=type.titleLarge.copy(color=colors.onSurface),maxLines=4,
        keyboardOptions=KeyboardOptions(imeAction=ImeAction.Done),keyboardActions=KeyboardActions(onDone={if(input.isNotBlank())add()}),
        cursorBrush=androidx.compose.ui.graphics.SolidColor(colors.primary),decorationBox={inner->
            if(title.isEmpty())Text(if(model.talking)"Listening…" else "What do you need to do?",color=colors.secondary,style=type.titleLarge)
            inner()
        })
    if(!ignore && (parsed.repeatRule!=null || parsed.alerts.isNotEmpty()) || hashtags.isNotEmpty() || preset!=null || manualRule!=null)Strip {
        if(!ignore) {
            if(manualRule==null)parsed.repeatRule?.takeUnless{removeRule}?.let{Chip(captureRule(it)+"  ×",true){removeRule=true}}
            parsed.alerts.forEachIndexed{i,a->
                if(i !in droppedAlerts)Chip(model.captureAlert(a)+"  ×",true){droppedAlerts=droppedAlerts+i}
            }
        }
        if(manualRule!=null)Chip(manualRule.frequency+"  ×",true){ruleText=null}
        hashtags.forEach { tag->Chip("#$tag  ×"){change(titleAtEnd(title.replace("#$tag","").trim()))} }
        preset?.let{Chip(it.name+"  ×",true){choice=null;steps="";tags="";priority="none";list=initialList}}
    }
    if(choice==null && parsed.suggestions.isNotEmpty())Strip {
        parsed.suggestions.take(3).forEach { suggestion->
            Row(Modifier.clip(shape).background(colors.surfaceVariant),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.clickable {
                    choice=codec.encodeToString(Preset.serializer(),suggestion)
                    list=initialList?:suggestion.listId
                    steps=suggestion.steps.joinToString("\n");tags=suggestion.tags.joinToString(", ");priority=suggestion.priority
                    // The usual length becomes work time. It never touches the deadline.
                    suggestion.durationMin?.takeIf{suggestion.block==null}?.let{minutes->
                        setWork(work?.copy(durationMin=minutes)?:suggestion.timeOfDay?.let{at->
                            WorkBlock(date=due?.date?:model.today.toString(),time=at,durationMin=minutes)
                        }?:model.newWork(due,minutes))
                    }
                }.padding(start=12.dp,top=8.dp,bottom=8.dp)){
                    Text(suggestion.name,style=type.titleMedium)
                    val setup=listOfNotNull(model.folder(suggestion.listId)?.name?:"Inbox",suggestion.durationMin?.let(::duration),suggestion.timeOfDay?.let(model::time)).joinToString(" · ")
                    Text(setup,Modifier.spoken(setup),style=type.bodySmall)
                }
                Action(Icons.Rounded.Close,"Dismiss "+suggestion.name){if(model.send(DismissSuggestion(suggestion.id)))parsed=parsed.copy(suggestions=parsed.suggestions-suggestion)}
            }
        }
    }
    Panel {
        DateRow(Icons.Rounded.Flag,"Deadline",due?.let(model::deadlineLabel),dates=="Deadline",{
            if(due==null)setDue(Deadline(model.today.toString()))
            dates=if(dates=="Deadline")"" else "Deadline"
        }){setDue(null);if(dates=="Deadline")dates=""}
        if(dates=="Deadline" && due!=null)DateFields{DeadlineFields(model,due,::setDue)}
        HorizontalDivider(color=colors.outlineVariant)
        DateRow(Icons.Rounded.Schedule,WORK_ON_IT,work?.let(model::workLabel),dates==WORK_ON_IT,{
            if(work==null)setWork(model.newWork(due))
            dates=if(dates==WORK_ON_IT)"" else WORK_ON_IT
        }){setWork(null);if(dates==WORK_ON_IT)dates=""}
        val late=ENDS_LATE.takeIf{work!=null && model.endsLate(work,due)}
        if(dates==WORK_ON_IT && work!=null)DateFields{WorkFields(model,work,late,::setWork)}
        else if(late!=null)Text(late,Modifier.padding(start=44.dp,end=14.dp,bottom=10.dp),style=type.bodySmall,color=colors.secondary)
    }
    Strip {
        fun toggle(which:String){menu=if(menu==which)"" else which}
        if(parent==null)Chip(model.folder(list)?.name?:"Inbox",list!=null){toggle("List")}
        Chip(if(priority=="none")"Priority" else priority.replaceFirstChar{it.uppercase()},priority!="none"){toggle("Priority")}
        Chip("Alert",offset!=null || parsed.alerts.isNotEmpty()){toggle("Alert")}
        Chip("Repeat",!removeRule && (manualRule!=null || parsed.repeatRule!=null)){toggle("Repeat")}
        Chip("Details",advanced){advanced=!advanced}
        if(model.listen!=null)Action(Icons.Rounded.Mic,"Dictate task"){model.listen?.invoke()}
    }
    when(menu) {
        "List"->{
            Line("Inbox",icon=Icons.Rounded.Inbox){list=null;menu=""}
            model.lists.forEach { l->Line(if(l.isPrivate && !model.state.unlocked)"Private" else l.name,icon=if(l.isPrivate)Icons.Rounded.Lock else Icons.Rounded.List){
                val choose={list=l.id;menu=""}
                if(l.isPrivate)model.unlock(choose) else choose()
            }}
            var naming by rememberSaveable{mutableStateOf(false)}
            Line("New list",icon=Icons.Rounded.Add){naming=true}
            if(naming)Prompt("New list",submit="Create",close={naming=false}){
                if(model.send(CreateList(it,"blue"),"List created")){list=model.lastId;menu=""}
            }
        }
        "Priority"->Strip {listOf("none","low","medium","high").forEach{p->Chip(p.replaceFirstChar{it.uppercase()},priority==p){priority=p;menu=""}}}
        "Repeat"->RuleDialog(manualRule?:parsed.repeatRule?:preset?.repeatRule,{menu=""},model){r->
            removeRule=r==null;ruleText=r?.let{codec.encodeToString(RepeatRule.serializer(),it)};menu=""
        }
        "Alert"->Strip {
            Chip("None",!reminder){reminder=false;offset=null;menu=""}
            listOf(0,5,10,15,30,60).forEach{m->Chip(if(m==0)"At start" else "$m min before",offset==-m){reminder=true;offset=-m;menu=""}}
        }
    }
    if(advanced || notes.isNotBlank() || steps.isNotBlank() || tags.isNotBlank()){
        OutlinedTextField(steps,{steps=it},Modifier.fillMaxWidth(),label={Text("Steps, one per line")})
        OutlinedTextField(tags,{tags=it},Modifier.fillMaxWidth(),label={Text("Tags, separated by commas")})
        OutlinedTextField(notes,{notes=it},Modifier.fillMaxWidth(),label={Text("Notes")})
    }
    if(menu.isEmpty()) Text("Try “every Tue 7:30am” or “tomorrow 1pm for 20 min”",style=type.bodySmall,color=colors.secondary)
}

// Chip labels match iOS (PlanningModels.swift RepeatRule.description, ReminderService.swift Alert.label).
internal fun captureRule(rule:RepeatRule):String {
    val unit=when(rule.frequency){"weekly"->"week";"monthly"->"month";"yearly"->"year";else->"day"}
    var text=if(rule.interval==1)"Every $unit" else "Every ${rule.interval} ${unit}s"
    val days=rule.weekdays.filter{it in 1..7}.map{DayOfWeek.of(if(it==1)7 else it-1).getDisplayName(java.time.format.TextStyle.SHORT,Locale.getDefault())}
    if(days.isNotEmpty())text+=" · "+days.joinToString(", ")
    rule.monthDay?.let{text+=" · day $it"}
    return text
}
private fun interval(min:Int)=if(min%60==0)(if(min==60)"1 hour" else "${min/60} hours") else "$min min"
private fun Planner.captureAlert(alert:Alert):String {
    if(alert.kind=="ready-to-start")return "Ready to start"
    alert.epochMillis?.let{val at=Instant.ofEpochMilli(it).atZone(now.zone);return at.format(DateTimeFormatter.ofPattern("d MMM"))+" "+time(at.toLocalTime().toString())}
    if(alert.daysBefore!=0)return (if(alert.daysBefore==1)"1 day before" else "${alert.daysBefore} days before")+(alert.time?.let{" · "+time(it)}?:"")
    alert.time?.let{return "On the day · "+time(it)}
    val target=when(alert.anchor){"deadline"->"deadline";"block"->"block start";else->"occurrence start"}
    if(alert.offsetMin==0)return "At $target"
    return "${interval(kotlin.math.abs(alert.offsetMin))} ${if(alert.offsetMin<0)"before" else "after"} $target"
}
