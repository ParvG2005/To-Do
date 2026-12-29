package com.parvg.daylight

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import daylight.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val PlanEvent.key get()=occurrenceId?:taskId

/**
 * Moves overdue and missed work to a new date in one change. The rows always come from the current snapshot,
 * so when Private locks while this is open its tasks leave the list and are not moved.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ColumnScope.CatchUpSheet(model:Planner) {
    val late by produceState<Pair<List<PlanEvent>,List<PlanEvent>>?>(null,model.state,model.today) {
        value=withContext(Dispatchers.Default){model.schedule(model.today).overdue to model.focus().missed}
    }
    var skipped by rememberSaveable{mutableStateOf(arrayListOf<String>())}
    var choosing by rememberSaveable{mutableStateOf(false)}
    var date by rememberSaveable{mutableStateOf(model.today.plusDays(2).toString())}
    var time by rememberSaveable{mutableStateOf<String?>(null)}
    val rows=late?.let{(overdue,missed)->overdue+missed}.orEmpty().filter{!it.locked && model.item(it.taskId)!=null}
    Row(Modifier.fillMaxWidth(),Arrangement.SpaceBetween,Alignment.CenterVertically) {
        Text("Catch up",Modifier.weight(1f),style=type.headlineMedium)
        if(rows.isNotEmpty()) {
            val all=rows.none{it.key in skipped}
            TextButton({skipped=if(all)ArrayList(rows.map{it.key}) else arrayListOf()}){Text(if(all)"Clear" else "Select all")}
        }
    }
    Text("Work moves to the new date. A deadline changes only if it has passed.",style=type.bodyMedium,color=colors.secondary)
    val (overdue,missed)=late?:return
    // A locked snapshot replaces this one a moment later; never show or move a row it no longer has.
    fun shown(events:List<PlanEvent>)=events.filter{!it.locked && model.item(it.taskId)!=null}
    val groups=listOf("Overdue" to shown(overdue),"Missed work" to shown(missed)).filter{it.second.isNotEmpty()}
    val chosen=groups.flatMap{it.second}.filter{it.key !in skipped}
    fun move(to:LocalDate,at:String?=null) {
        if(model.catchUp(chosen.map{CatchUpItem(it.taskId,it.occurrenceId)},to,at))model.dismiss()
    }
    if(groups.isEmpty()) {
        Text("Nothing to catch up on.",style=type.bodyLarge)
        Primary("Done",action=model::dismiss)
        return
    }
    @Composable fun Actions()=Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text(if(chosen.isEmpty())"Nothing selected" else "${chosen.size} selected",style=type.titleMedium)
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            listOf<Pair<String,()->Unit>>("Later today" to {move(model.today)},"Tomorrow" to {move(model.today.plusDays(1))},
                "Choose date" to {choosing=!choosing}).forEach{(title,run)->
                Button(run,Modifier.heightIn(min=48.dp),enabled=chosen.isNotEmpty(),shape=shape,contentPadding=PaddingValues(horizontal=14.dp),
                    colors=ButtonDefaults.buttonColors(containerColor=colors.primaryContainer,contentColor=colors.primary)){Text(title)}
            }
        }
        if(choosing && chosen.isNotEmpty()) {
            Panel {
                PickDate("Date",date,model){date=it}
                Option("Set time",time!=null){time=if(it)"09:00" else null}
                time?.let{PickTime("Time",it,model){value->time=value}}
            }
            Primary("Move to "+LocalDate.parse(date).format(DateTimeFormatter.ofPattern("EEE d MMM"))){move(LocalDate.parse(date),time)}
        }
    }
    // The buttons stay in view. When a small window or large text needs that room, they scroll away with the start of the list.
    val pinned=LocalConfiguration.current.screenHeightDp>=600 && LocalDensity.current.fontScale<=1.3f
    LazyColumn(Modifier.weight(1f,fill=false)) {
        if(!pinned)item("actions"){Box(Modifier.padding(bottom=10.dp)){Actions()}}
        for((title,events) in groups) {
            item(title){Section(title,events.size.toString())}
            items(events,key={title+it.key}){event->
                val ticked=event.key !in skipped
                Row(Modifier.fillMaxWidth().toggleable(ticked,role=Role.Checkbox){
                    skipped=ArrayList(if(ticked)skipped+event.key else skipped-event.key)
                }.heightIn(min=52.dp),verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(ticked,null,Modifier.padding(horizontal=12.dp))
                    Column(Modifier.weight(1f).padding(vertical=6.dp)) {
                        Text(model.item(event.taskId)?.title.orEmpty(),style=type.bodyLarge)
                        Text(when {
                            event.missed>1->"Latest of ${event.missed} missed · "+model.due(event.start)
                            event.kind=="deadline"->"due "+model.due(event.start,true)
                            else->"planned "+model.due(event.start,true)
                        },style=type.bodySmall,color=colors.secondary)
                    }
                }
            }
        }
    }
    if(pinned)Actions()
}
