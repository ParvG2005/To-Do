@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.parvg.daylight

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.parvg.daylight.alerts.DaylightAlerts
import com.parvg.daylight.alerts.TASK
import com.parvg.daylight.alerts.URGENT
import com.parvg.daylight.track.Hint
import com.parvg.daylight.track.label
import daylight.core.*
import java.time.*
import java.time.temporal.ChronoUnit
import kotlin.math.abs

private fun Planner.alertLabel(alert:Alert,owner:Task):String {
    val anchor=when(alert.anchor) {
        "deadline" -> "Deadline"
        "occurrence" -> "Occurrence start"
        "block" -> owner.blocks.find {it.id==alert.blockId}?.let {"Block · "+due(it.start())} ?: "Block"
        else -> {
            val instant=alert.epochMillis?.let {Instant.ofEpochMilli(it)} ?: return "Specific date and time"
            val stamp=instant.atZone(ZoneId.of(alert.zone ?: now.zone.id))
            val zone=if(stamp.zone!=now.zone) " · ${stamp.zone}" else ""
            return "${stamp.toLocalDate().label()} · ${time(stamp.toLocalTime().toString())}$zone"
        }
    }
    val whenText=when {
        alert.daysBefore>0 -> "${alert.daysBefore} "+if(alert.daysBefore==1) "day before" else "days before"
        alert.time!=null -> "On the day"
        alert.offsetMin<0 -> "${-alert.offsetMin} min before"
        alert.offsetMin>0 -> "${alert.offsetMin} min after"
        else -> "At time"
    }
    return "$anchor · $whenText"+(alert.time?.let {" · "+time(it)} ?: "")
}

@Composable fun AlertsEditor(model:Planner,task:Task) {
    val owner=generateSequence(task) {model.item(it.parentId)}.firstOrNull {it.repeatRule!=null} ?: task
    val archived=model.folder(task.listId)?.archived==true
    var editing by rememberSaveable(task.id) {mutableStateOf<String?>(null)}
    val status by DaylightAlerts.state.collectAsState()
    val urgent=model.state.settings.alertDefaults.urgent
    val reasons=remember(task,status,urgent) { task.alerts.associate {alert ->
        val channel=if(alert.anchor=="deadline" && urgent) URGENT else TASK
        alert.id to DaylightAlerts.reason(model.app,task.id,alert.id,channel)
    }}
    Section("Alerts")
    // With notifications off nothing is scheduled; each alert row already says "Notifications are off".
    val enabled=remember(status) { androidx.core.app.NotificationManagerCompat.from(model.app).areNotificationsEnabled() }
    if(enabled && !status.beyond[task.id].isNullOrEmpty()) {
        Hint("Some alerts can’t be scheduled yet. Daylight keeps the next 60. Open Daylight regularly to refresh.")
    }
    Panel {
        task.alerts.filter { it.kind=="normal" }.forEach {alert ->
            val issue=reasons[alert.id]
            Row(Modifier.fillMaxWidth().clickable(enabled=!archived) {editing=alert.id}
                .heightIn(min=52.dp).padding(horizontal=14.dp,vertical=10.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Icon(if(issue==null) Icons.Rounded.Notifications else Icons.Rounded.NotificationsOff,null,
                    Modifier.iconSize(),tint=if(issue==null) colors.secondary else plum)
                Column(Modifier.weight(1f)) {
                    Text(model.alertLabel(alert,owner),style=type.bodyLarge)
                    if(issue!=null) Text(issue,style=type.bodySmall,color=plum)
                    else if(alert.isDefault) Hint("Default alert")
                }
            }
            HorizontalDivider(color=colors.outlineVariant)
        }
        if(!archived) Line("Add alert",icon=Icons.Rounded.Add) { editing="" }
        else if(task.alerts.none {it.kind=="normal"}) Hint("No alerts",Modifier.padding(14.dp))
    }
    if(reasons.values.any {it!=null}) {
        TextButton({model.dismiss();model.open("notifications")}) {Text("View notification settings")}
    }
    Panel {
        Row(Modifier.fillMaxWidth().padding(14.dp),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end=10.dp)) {
                Text("Ready to start",style=type.titleMedium)
                Hint("Notify me when the last prerequisite is done.")
                task.alerts.find {it.kind=="ready-to-start"}?.let { alert -> reasons[alert.id]?.let { Hint(it) } }
            }
            Switch(task.readyToStart,{model.send(SetReady(task.id,it))},enabled=!archived)
        }
    }
    editing?.let { id ->
        val alert=if(id.isEmpty()) Alert() else task.alerts.find {it.id==id}
        if(alert!=null && !archived) key(task.id,id) { TaskAlertDialog(model,task,owner,alert) {editing=null} }
    }
}

@Composable private fun TaskAlertDialog(model:Planner,task:Task,owner:Task,original:Alert,close:()->Unit) {
    val series=owner.repeatRule!=null
    val options=buildList {
        if(owner.deadline!=null) add("deadline" to "Deadline")
        owner.blocks.forEach { add(it.id to "Block · ${model.due(it.start())}") }
        add(if(series) "occurrence" to "Occurrence start" else "none" to "Specific date and time")
    }
    val new=original.id.isEmpty()
    val legacy=series && !new && original.anchor=="none"
    val initial=when {
        new -> options.first().first
        legacy -> "occurrence"
        else -> original.blockId ?: original.anchor
    }
    var anchor by rememberSaveable {mutableStateOf(initial)}
    var mode by rememberSaveable {mutableStateOf(when {
        original.time!=null || original.daysBefore>0 || legacy -> "Day and time"
        original.offsetMin<0 -> "Before"
        original.offsetMin>0 -> "After"
        else -> "At time"
    })}
    var minutes by rememberSaveable {mutableStateOf((abs(original.offsetMin).takeIf {it>0} ?: 10).toString())}
    var days by rememberSaveable {mutableStateOf(original.daysBefore.toString())}
    var zone by rememberSaveable {mutableStateOf(original.zone ?: model.now.zone.id)}
    val event=remember {original.epochMillis?.let {Instant.ofEpochMilli(it).atZone(ZoneId.of(zone))} ?: model.now.plusHours(1)}
    var date by rememberSaveable {mutableStateOf(event.toLocalDate().toString())}
    var time by rememberSaveable {mutableStateOf(event.toLocalTime().truncatedTo(ChronoUnit.MINUTES).toString())}
    var dayTime by rememberSaveable {mutableStateOf(original.time ?: if(legacy) time else "09:00")}
    val block=owner.blocks.find {it.id==anchor}
    val dateOnly=when(anchor) {
        "none" -> false
        "deadline" -> owner.deadline?.time==null
        "occurrence" -> owner.repeatRule?.times.isNullOrEmpty()
        else -> block?.time==null
    }
    val dayMode=dateOnly || mode=="Day and time"
    val moment=LocalDate.parse(date).atTime(LocalTime.parse(time)).atZone(ZoneId.of(zone))
    val valid=when {
        anchor=="none" -> moment.toInstant()>model.now.toInstant()
        dayMode -> days.toIntOrNull() in 0..3650
        mode!="At time" -> minutes.toIntOrNull() in 1..525600
        else -> true
    }
    fun save() {
        val offset=if(dayMode || mode=="At time") 0 else minutes.toInt()*(if(mode=="Before") -1 else 1)
        val definition=if(anchor=="none") Alert(id=original.id,zone=zone,epochMillis=moment.toInstant().toEpochMilli()) else
            Alert(id=original.id,anchor=if(block!=null) "block" else anchor,blockId=block?.id,offsetMin=offset,
                daysBefore=if(dayMode) days.toInt() else 0,time=if(dayMode) dayTime else null)
        if(model.send(SaveAlert(task.id,definition),if(new) "Alert added" else "Alert updated")) close()
    }
    AlertDialog(onDismissRequest=close,title={Text(if(new) "Add alert" else "Edit alert")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Hint("Relative to")
            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                options.forEach {(key,name) -> Chip(name,anchor==key) {anchor=key}}
            }
            if(anchor=="none") {
                PickDate("Date",date,model) {date=it}
                PickTime("Time",time,model) {time=it}
                ZoneChoice(zone) {zone=it}
                if(!valid) Text("Choose a future date and time.",color=colors.error)
            } else {
                if(!dateOnly) {
                    Hint("When")
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        for(label in listOf("At time","Before","After","Day and time")) Chip(label,mode==label) {mode=label}
                    }
                }
                if(dayMode) {
                    NumberField("Days before",days) {days=it}
                    Hint("0 means on the day. Choose up to 3,650 days before.")
                    PickTime("Time",dayTime,model) {dayTime=it}
                } else if(mode!="At time") {
                    NumberField("Minutes",minutes) {minutes=it}
                    if(!valid) Hint("Enter 1 to 525,600 minutes.")
                }
            }
            if(series) Hint(if(owner.id!=task.id) "This step’s reminder follows each occurrence of its parent."
                else "Alerts on a repeating task follow each occurrence.")
            if(!new) TextButton({if(model.send(DeleteAlert(task.id,original.id),"Alert deleted")) close()}) {
                Text("Delete alert",color=colors.error)
            }
        }
    },dismissButton={TextButton(close) {Text("Cancel")}},
        confirmButton={TextButton({save()},enabled=valid) {Text("Save")}})
}
