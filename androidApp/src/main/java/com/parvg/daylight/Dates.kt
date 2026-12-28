package com.parvg.daylight

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import daylight.core.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter

// A task has two separate dates. The deadline is when it must be finished; "Work on it" is when you do it.
// Changing one never changes the other.

internal const val END_OF_DAY="End of day"
internal const val WORK_ON_IT="Work on it"
internal const val ENDS_LATE="Ends after the deadline"
internal fun Planner.deadlineLabel(value:Deadline,named:(Deadline,Boolean)->String=::due)=named(value,false)+if(value.time==null)" · $END_OF_DAY" else ""
internal fun Planner.workLabel(block:WorkBlock,named:(Deadline,Boolean)->String=::due)=named(block.start(),false)+" · "+when {
    block.time!=null->duration(block.durationMin)
    block.days>1->"${block.days} days"
    else->"All day"
}
/** Whether [block] ends after [deadline]. A deadline without a time lasts until the day is over. */
internal fun Planner.endsLate(block:WorkBlock,deadline:Deadline?):Boolean {
    val zone=kotlinx.datetime.TimeZone.of(now.zone.id)
    return deadline!=null && runCatching{block.resolved(zone).endsAfter(deadline.resolved(zone),zone)}.getOrDefault(false)
}
/** The quiet line for work that is planned past [deadline]: it names the date, and never stops a save. */
internal fun Planner.lateNote(deadline:Deadline?,named:(Deadline,Boolean)->String=::due)=ENDS_LATE+deadline?.let{", "+named(it,true)}.orEmpty()
/** "Due Fri 18 Dec 5 PM", so a deadline never looks like planned work. [soon] is within a day of it. */
internal fun Planner.dueLabel(value:Deadline,soon:Boolean)=(if(soon)"Due soon, " else "Due ")+due(value,true)
/** A suggested start for new work, before [deadline] when there is one. */
internal fun Planner.newWork(deadline:Deadline?,minutes:Int=30)=
    suggestWork(deadline,minutes).let{WorkBlock(date=it.date,time=it.time,zone=it.zone,durationMin=minutes)}

/** One row: what is set, or [unset] in a quiet tone, a tap to set or change it, and × to clear it where that means something. */
@Composable internal fun DateRow(icon:ImageVector,title:String,value:String?,open:Boolean,toggle:()->Unit,unset:String="None",clear:(()->Unit)?) {
    val stack=LocalDensity.current.fontScale>1.3f
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).expander(open,toggle).heightIn(min=52.dp).padding(start=14.dp,top=8.dp,bottom=8.dp,end=if(value==null || clear==null)14.dp else 0.dp),
            horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically) {
            Icon(icon,null,Modifier.iconSize(20.dp),tint=colors.secondary)
            @Composable fun Value()=Text(value?:unset,Modifier.spoken(value.orEmpty()),style=if(value==null)type.bodySmall else type.labelLarge,
                color=if(value==null)colors.secondary else colors.primary)
            Column(Modifier.weight(1f)) {
                Text(title,style=type.bodyLarge)
                if(stack)Value()
            }
            if(!stack)Value()
        }
        if(value!=null && clear!=null)Action(Icons.Rounded.Close,"Remove "+title.lowercase(),clear)
    }
}
/** The controls under an open [DateRow]. */
@Composable internal fun DateFields(content:@Composable ColumnScope.()->Unit)=
    Column(Modifier.fillMaxWidth().padding(start=14.dp,end=14.dp,bottom=14.dp),verticalArrangement=Arrangement.spacedBy(10.dp),content=content)
@Composable internal fun DateBox(label:String,value:String,modifier:Modifier,choose:()->Unit) {
    Column(modifier.clip(shape).background(colors.surfaceVariant).clickable(role=Role.Button,onClick=choose)
        .heightIn(min=56.dp).padding(horizontal=12.dp,vertical=8.dp),verticalArrangement=Arrangement.Center) {
        Text(label,style=type.bodySmall,color=colors.secondary)
        Text(value,style=type.titleMedium)
    }
}
/** Two boxes side by side, or one above the other with large text. */
@Composable internal fun DatePair(first:@Composable (Modifier)->Unit,second:@Composable (Modifier)->Unit) {
    if(LocalDensity.current.fontScale>1.3f)Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        first(Modifier.fillMaxWidth());second(Modifier.fillMaxWidth())
    } else Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) { first(Modifier.weight(1f));second(Modifier.weight(1f)) }
}
private fun day(date:String)=LocalDate.parse(date).format(DateTimeFormatter.ofPattern("EEE d MMM"))
@Composable private fun Days(model:Planner,date:String,pick:(String)->Unit) {
    listOf("Today","Tomorrow").forEachIndexed{i,label->
        val value=model.today.plusDays(i.toLong()).toString()
        Chip(label,date==value){pick(value)}
    }
}

/** Date and time of a deadline. No time means the end of that day, which is where it starts. */
@Composable internal fun DeadlineFields(model:Planner,value:Deadline,change:(Deadline)->Unit) {
    fun set(date:String=value.date,time:String?=value.time)=
        change(Deadline(date,time,if(time==null)null else value.zone))
    val pickDate=datePicker(model,value.date){set(date=it)}
    val pickTime=timePicker(model,value.time?:"17:00"){set(time=it)}
    Strip { Days(model,value.date){set(date=it)} }
    DatePair({DateBox("Date",day(value.date),it,pickDate)},
        {DateBox("Time",value.time?.let(model::time)?:END_OF_DAY,it,pickTime)})
    if(value.time!=null)TextButton({set(time=null)}){Text(END_OF_DAY+" instead")}
}
/** Date, start and length of work. [late] is the quiet line under it; it never stops a save. */
@Composable internal fun WorkFields(model:Planner,value:WorkBlock,late:String?,change:(WorkBlock)->Unit) {
    fun move(date:String=value.date,time:String?=value.time)=
        change(value.copy(date=date,time=time,zone=if(time==null)null else value.zone,epochMillis=null))
    val pickDate=datePicker(model,value.date){move(date=it)}
    val pickTime=timePicker(model,value.time?:"09:00"){move(time=it)}
    Strip { Days(model,value.date){move(date=it)} }
    DatePair({DateBox("Date",day(value.date),it,pickDate)},
        {DateBox("Starts",value.time?.let(model::time)?:"All day",it,pickTime)})
    Option("All day",value.time==null){move(time=if(it)null else "09:00")}
    if(value.time!=null) {
        Strip { listOf(15,30,45,60,90).forEach{m->Chip(duration(m),value.durationMin==m){change(value.copy(durationMin=m))}} }
        Amount("Minutes",value.durationMin){change(value.copy(durationMin=it))}
    } else Amount("Days",value.days){change(value.copy(days=it))}
    if(late!=null)Text(late,style=type.bodySmall,color=colors.secondary)
}
/** A number that may be empty while it is typed; empty counts as 0, which the store refuses with a sentence. */
@Composable internal fun Amount(label:String,value:Int,change:(Int)->Unit) {
    var text by rememberSaveable(label){mutableStateOf(value.toString())}
    if((text.toIntOrNull()?:0)!=value)text=value.toString()
    NumberField(label,text){text=it;change(it.toIntOrNull()?:0)}
}
