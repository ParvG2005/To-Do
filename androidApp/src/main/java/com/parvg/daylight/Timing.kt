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

import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.saveable.Saver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import daylight.store.openStore
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import android.content.Context

internal fun pickDate(context:Context,date:String,onChange:(String)->Unit) {
    val d=LocalDate.parse(date)
    DatePickerDialog(context,{_,y,m,day->onChange(LocalDate.of(y,m+1,day).toString())},d.year,d.monthValue-1,d.dayOfMonth).show()
}
private fun Planner?.clock24(context:Context)=when(this?.state?.settings?.timeFormat){"24"->true;"12"->false;else->android.text.format.DateFormat.is24HourFormat(context)}
internal fun pickTime(context:Context,model:Planner?,time:String,onChange:(String)->Unit) {
    val t=LocalTime.parse(time)
    TimePickerDialog(context,{_,h,m->onChange(LocalTime.of(h,m).toString())},t.hour,t.minute,model.clock24(context)).show()
}
@Composable internal fun PickDate(label:String,date:String,onChange:(String)->Unit) {
    val c=LocalContext.current
    Line(label,LocalDate.parse(date).format(DateTimeFormatter.ofPattern("EEE d MMM yyyy")),Icons.Rounded.CalendarToday){pickDate(c,date,onChange)}
}
@Composable internal fun PickTime(label:String,time:String,model:Planner?=null,onChange:(String)->Unit) {
    val c=LocalContext.current
    val t=LocalTime.parse(time)
    Line(label,model?.time(time)?:t.format(DateTimeFormatter.ofPattern(if(model.clock24(c))"HH:mm" else if(t.minute==0)"h a" else "h:mm a")),
        Icons.Rounded.Schedule){pickTime(c,model,time,onChange)}
}
@Composable internal fun NumberField(label:String,text:String,change:(String)->Unit){
    OutlinedTextField(text,{if(it.length<=6 && it.all(Char::isDigit))change(it)},label={Text(label)},
        singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),modifier=Modifier.fillMaxWidth())
}
@Composable internal fun Option(label:String,on:Boolean,change:(Boolean)->Unit){
    Row(Modifier.fillMaxWidth().clickable {change(!on)}.padding(horizontal=14.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically) {
        Text(label,Modifier.weight(1f));Switch(on,change)
    }
}
@Composable fun RuleEditor(initial:RepeatRule?,model:Planner?=null,times:List<String> = emptyList(),onSave:(RepeatRule?)->Unit) {
    var show by rememberSaveable { mutableStateOf(false) }
    Line("Repeat",initial?.frequency?.replaceFirstChar{it.uppercase()}?:"Never",Icons.Rounded.Repeat){show=true}
    if(show) RuleDialog(initial,{show=false},model,times){show=false;onSave(it)}
}

/** 09:00, or the next hour that is not in the rule yet. */
internal fun nextTime(times:List<String>):String =
    (0 until 1440).map{LocalTime.of(9,0).plusMinutes(it*60L+it/24).toString()}.first{it !in times}

/** Names the field to correct, or null when the rule can be saved. */
internal fun ruleProblem(rule:RepeatRule):String? = when {
    rule.interval !in 1..9999 -> "“Every” must be a number from 1 to 9,999."
    rule.count?.let{it<1}==true -> "“Occurrences” must be 1 or more."
    rule.until?.let{LocalDate.parse(it)<LocalDate.parse(rule.startDate)}==true -> "“Ends” can’t be before “Starts”."
    rule.times.distinct().size<rule.times.size -> "Each “Time” must be different."
    runCatching{rule.validate()}.isFailure -> "Check the dates, interval and times."
    else -> null
}

/**
 * Postpone proposes a day after the occurrence. A missed occurrence (before today) moves to
 * tomorrow instead, at the same time of day, so the default is never in the past.
 */
internal fun postponeDefault(start:Deadline,today:LocalDate):Deadline {
    val date=LocalDate.parse(start.date)
    val next=if(date<today) today.plusDays(1) else date.plusDays(1)
    return start.copy(date=next.toString(),epochMillis=null)
}

@Composable internal fun RuleDialog(initial:RepeatRule?,close:()->Unit,model:Planner?=null,times:List<String> = emptyList(),save:(RepeatRule?)->Unit){
    val context=LocalContext.current
    val today=model?.today?:LocalDate.now()
    val saver=remember { Saver<RepeatRule,String>(
        save={codec.encodeToString(RepeatRule.serializer(),it)},
        restore={codec.decodeFromString<RepeatRule>(it)}) }
    var rule by rememberSaveable(stateSaver=saver){mutableStateOf(initial?:RepeatRule("daily",today.toString(),times=times))}
    var interval by rememberSaveable {mutableStateOf(rule.interval.toString())}
    var count by rememberSaveable {mutableStateOf(rule.count?.toString()?:"")}
    var problem by rememberSaveable {mutableStateOf<String?>(null)}
    val candidate=rule.copy(interval=interval.toIntOrNull()?:0,count=if(rule.count!=null)count.toIntOrNull()?:0 else null,times=rule.times.sorted())
    val dates by produceState<List<String>>(emptyList(),candidate) {
        value=withContext(Dispatchers.Default) {
            val json=codec.encodeToString(RepeatRule.serializer(),candidate)
            codec.decodeFromString<List<String>>((model?.store?:openStore(context)).preview(json))
        }
    }
    AlertDialog(onDismissRequest=close,title={Text("Repeat")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Strip {
                listOf("daily","weekly","monthly","yearly").forEach{freq->
                    Chip(freq.replaceFirstChar{it.uppercase()},freq==rule.frequency){
                        rule=rule.copy(frequency=freq,monthDay=null,nth=null,weekdays=emptyList())
                    }
                }
            }
            PickDate("Starts",rule.startDate){rule=rule.copy(startDate=it)}
            NumberField("Every ("+rule.frequency+")",interval){interval=it}
            if(rule.frequency=="weekly" || rule.frequency=="monthly"){
                Strip {
                    listOf("Sun","Mon","Tue","Wed","Thu","Fri","Sat").forEachIndexed{i,label->
                        val day=i+1
                        Chip(label,day in rule.weekdays){
                            rule=if(rule.frequency=="monthly")rule.copy(weekdays=listOf(day),nth=rule.nth?:1,monthDay=null)
                                else rule.copy(weekdays=if(day in rule.weekdays)rule.weekdays-day else (rule.weekdays+day).sorted())
                        }
                    }
                }
            }
            if(rule.frequency=="monthly"){
                Strip {
                    Chip("Day "+LocalDate.parse(rule.startDate).dayOfMonth,rule.nth==null) {
                        rule=rule.copy(nth=null,monthDay=LocalDate.parse(rule.startDate).dayOfMonth,weekdays=emptyList())
                    }
                    listOf(1,2,3,4,5,-1).forEach { n->
                        Chip(if(n<0)"Last" else "#$n",n==rule.nth){rule=rule.copy(nth=n,monthDay=null,weekdays=listOf(rule.weekdays.firstOrNull()?: (LocalDate.parse(rule.startDate).dayOfWeek.value%7+1)))}
                    }
                }
            }
            Option("Skip weekends",rule.skipWeekends){rule=rule.copy(skipWeekends=it)}
            rule.times.forEachIndexed{i,time->
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)){PickTime("Time",time,model){value->rule=rule.copy(times=rule.times.toMutableList().apply{set(i,value)})}}
                    Action(Icons.Rounded.Close,"Remove time"){rule=rule.copy(times=rule.times.filterIndexed{j,_->i!=j})}
                }
            }
            TextButton({rule=rule.copy(times=rule.times+nextTime(rule.times))}){Text("+ Add time")}
            Option("Device local time",rule.zone==null){rule=rule.copy(zone=if(it)null else ZoneId.systemDefault().id)}
            rule.zone?.let { tz -> ZoneChoice(tz){rule=rule.copy(zone=it)} }
            Strip {
                Chip("Never ends",rule.until==null && count.isEmpty()){count="";rule=rule.copy(until=null,count=null)}
                Chip("Until",rule.until!=null){count="";rule=rule.copy(count=null,until=rule.until?:maxOf(rule.startDate,today.toString()))}
                Chip("After",count.isNotEmpty()){count="10";rule=rule.copy(until=null,count=10)}
            }
            rule.until?.let{end->PickDate("Ends",end){rule=rule.copy(until=it)}}
            if(rule.count!=null)NumberField("Occurrences",count){count=it}
            if(initial!=null){
                val pause=rule.pauses.lastOrNull { it.end==null || it.end.orEmpty()>=today.toString() }
                Option("Pause series",pause!=null){enabled->
                    rule=rule.copy(pauses=if(enabled)rule.pauses+PauseRange(today.toString()) else
                        rule.pauses.mapNotNull { p->
                            if(p!=pause)p else if(p.start<today.toString())p.copy(end=today.minusDays(1).toString()) else null
                        })
                }
                if(pause!=null)PickDate("Resume on",LocalDate.parse(pause.end?:today.toString()).plusDays(1).toString()){resume->
                    val end=LocalDate.parse(resume).minusDays(1).toString()
                    if(end>=pause.start)rule=rule.copy(pauses=rule.pauses.map{if(it==pause)it.copy(end=end)else it})
                    else problem="Choose a date after the pause begins."
                }
            }
            Text(if(dates.isEmpty())"No upcoming dates" else "Next · "+dates.joinToString(" · "){
                LocalDate.parse(it).format(DateTimeFormatter.ofPattern("EEE d MMM"))
            },style=type.bodySmall,color=colors.secondary)
            if(initial!=null)TextButton({save(null)}){Text("Stop repeating",color=colors.error)}
            problem?.let{Text(it,color=colors.error)}
        }
    },confirmButton={TextButton({
        problem=ruleProblem(candidate)
        if(problem==null)save(candidate)
    }){Text("Save")}},dismissButton={TextButton(close){Text("Cancel")}})
}

@Composable internal fun TimingSheet(model:Planner,route:String) {
    val path=route.split('/')
    val id=path[1]
    val task=model.item(id)
    val ids=if(id=="bulk")model.selection.toList() else listOf(id)
    val kind=path.first()
    val due=kind=="deadline"
    val occurrence=path.getOrNull(if(kind=="schedule")3 else 2)?.takeIf{it.isNotBlank()}
    val instance=remember(id,occurrence,model.state){occurrence?.let{model.store.occurrence(id,it)}}
    val block=(instance?.blocks?:task?.blocks)?.find{it.id==path.getOrNull(2)}
    val today=model.today.toString()
    // New work follows the deadline, unless another day was open when it was added.
    var value by timing(when(kind) {
        "deadline"->task?.deadline?:Deadline(today)
        "postpone"->instance?.start?.let{postponeDefault(it,model.today)}?:Deadline(today)
        else->block?.start()?:if(model.selectedDate==model.today)model.newWork(task?.deadline).start()
            else Deadline(model.selectedDate.toString(),"09:00",model.now.zone.id)
    })
    var length by rememberSaveable{mutableStateOf(block?.durationMin?:30)}
    var days by rememberSaveable{mutableStateOf(block?.days?:1)}
    var scope by rememberSaveable{mutableStateOf(if(occurrence==null)"all" else if(kind=="repeat")"future" else "one")}
    fun submit(command:Command,message:String) { if(model.send(command,message)){model.dismiss();model.selection=emptySet()} }
    Text(when(kind){"postpone"->"Postpone to";"deadline"->"Deadline";"repeat"->"Repeat";else->WORK_ON_IT},style=type.headlineMedium)
    if(occurrence!=null && kind!="postpone"){
        Strip { listOf("one" to "This one","future" to "This and future","all" to "All").filterNot{it.first=="one" && kind=="repeat"}.forEach{(key,title)->Chip(title,key==scope){scope=key}} }
    }
    if(kind=="repeat"){
        fun save(rule:RepeatRule?)=submit(SetRepeat(id,rule,occurrence,scope),"Repeat updated")
        // Nothing to review yet: go straight to the rule, and Cancel closes the sheet with it.
        if(task?.repeatRule==null)RuleDialog(null,model::dismiss,model){save(it)} else RuleEditor(task.repeatRule,model){save(it)}
        return
    }
    val zone=value.zone?:model.now.zone.id
    val work=WorkBlock(block?.id.orEmpty(),value.date,value.time,value.zone,length,days)
    when(kind) {
        "deadline"->DeadlineFields(model,value){value=it}
        "schedule"->{
            val late=if(id=="bulk")ids.count{model.endsLate(work,model.item(it)?.deadline)} else if(model.endsLate(work,instance?.deadline?:task?.deadline))1 else 0
            WorkFields(model,work,when{late==0->null;ids.size==1->ENDS_LATE;late==1->"1 ends after its deadline";else->"$late end after their deadlines"}) {
                value=it.start();length=it.durationMin;days=it.days
            }
        }
        else->{
            Strip {
                listOf("Today","Tomorrow").forEachIndexed{i,title->
                    val d=model.today.plusDays(i.toLong()).toString()
                    Chip(title,value.date==d){value=Deadline(d,value.time,value.zone)}
                }
            }
            Panel {
                PickDate("Date",value.date){value=Deadline(it,value.time,value.zone)}
                Option("Set time",value.time!=null){value=Deadline(value.date,if(it)"09:00" else null,if(it)zone else null)}
                value.time?.let{time->PickTime("Time",time,model){value=Deadline(value.date,it,zone)}}
            }
            // Separate work time moves on its own. A repeat with only a deadline moves that deadline.
            instance?.deadline?.let{Text(if(instance.blocks.isEmpty())"The deadline moves with it." else "The deadline stays ${model.due(it,true)}.",
                style=type.bodySmall,color=colors.secondary)}
        }
    }
    if(value.time!=null)Panel{ZoneChoice(zone){value=Deadline(value.date,value.time,it)}}
    Primary("Save"){
        val start=Deadline(value.date,value.time,zone.takeIf{value.time!=null})
        val b=work.copy(zone=start.zone,durationMin=if(start.time!=null)length else 30,days=if(start.time==null)days else 1)
        when {
            due->submit(ScheduleTasks(ids,start),"Deadline updated")
            kind=="postpone"->submit(EditOccurrence(id,requireNotNull(occurrence),"postponed",start),"Postponed")
            block!=null->submit(EditBlock(id,b,occurrence,scope),"Work time updated")
            else->submit(ScheduleBlocks(ids,b),"Work time added")
        }
    }
    if(due && (task?.deadline!=null || id=="bulk"))TextButton({submit(ScheduleTasks(ids),"Deadline removed")}){Text("Remove deadline",color=colors.error)}
    if(block!=null)TextButton({submit(DeleteBlock(id,block.id,occurrence,scope),"Work time removed")}){Text("Remove work time",color=colors.error)}
}
/** A date the form is changing, kept across rotation. */
@Composable private fun timing(initial:Deadline)=rememberSaveable(stateSaver=Saver<Deadline,String>(
    save={codec.encodeToString(Deadline.serializer(),it)},restore={codec.decodeFromString<Deadline>(it)})) {
    mutableStateOf(initial.copy(epochMillis=null))
}

@Composable internal fun ZoneChoice(zone:String,onChange:(String)->Unit) {
    var show by rememberSaveable{mutableStateOf(false)}
    Line("Time zone",zone,Icons.Rounded.Public){show=true}
    if(show){
        var query by rememberSaveable{mutableStateOf("")}
        val zones=remember(query){ZoneId.getAvailableZoneIds().sorted().filter{it.contains(query,true)}}
        AlertDialog(onDismissRequest={show=false},title={Text("Time zone")},text={
            Column {
                OutlinedTextField(query,{query=it},label={Text("Search time zones")},singleLine=true)
                LazyColumn(Modifier.heightIn(max=320.dp)){items(zones){id->TextButton({onChange(id);show=false}){Text(id)}}}
            }
        },confirmButton={TextButton({show=false}){Text("Cancel")}})
    }
}
