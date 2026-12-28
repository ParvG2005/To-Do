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

import java.util.UUID
import java.time.temporal.ChronoUnit

private fun TrackField.displayEntry(v:TrackValue):TrackValue {
    if (unit==displayUnit) return v
    val value=v.value.toDoubleOrNull() ?: return v
    return v.copy(value=shown(value).short(if(displayUnit=="ml") 0 else 1))
}
internal fun TrackField.stored(v:TrackValue,original:TrackValue?):TrackValue {
    if(type !in setOf("number","duration","count")) return v
    if(original!=null && displayEntry(original)==v) return original
    val n = v.value.replace(',','.').toDoubleOrNull() ?: return v
    if(displayUnit==unit) return v.copy(value=v.value.replace(',','.'))
    return v.copy(value=TrackMath.stored(this,n,displayUnit).toString())
}

@Composable internal fun ColumnScope.EntrySheet(model:Planner,original:Tracker,parts:List<String>,close:()->Unit) {
    val data=model.state.tracking ?: return
    val editing=parts[0]=="trackEntry"
    val entry=if(editing) data.entries.find { it.id==parts.getOrNull(2) && it.trackerId==original.id } ?: return else null
    val taskId=parts.getOrNull(2)?.takeIf { parts[0]=="trackLink" }
    val link=data.links.firstOrNull {it.taskId==taskId && it.trackerId==original.id}
    val occurrence=parts.getOrNull(2)?.takeIf { parts[0]=="trackLog" }
    val alert=parts.getOrNull(3)
    val onDay=parts.getOrNull(2)?.takeIf { parts[0]=="trackDay" }?.let { LocalDate.parse(it) }
    var t by draft(original.id) { original }
    val oldValues=entry?.values ?: link?.values.orEmpty()
    val current=model.now
    var stamp by rememberSaveable { mutableLongStateOf(entry?.at ?: (onDay?.atTime(current.toLocalTime())?.atZone(current.zone) ?: current).toInstant().toEpochMilli()) }
    val local=Instant.ofEpochMilli(stamp).atZone(if(entry!=null && stamp==entry.at) ZoneId.of(entry.zone) else current.zone)
    var values by draft<List<TrackValue>>(original.id) {
        original.fields.filterNot { it.hidden || it.type=="derived" }.mapNotNull { f ->
            oldValues.firstOrNull { it.fieldId==f.id }?.let { return@mapNotNull f.displayEntry(it) }
            val value=when {
                f.role=="medicationTaken" && occurrence!=null -> parts.getOrNull(4)
                f.role=="scheduledTime" && occurrence!=null -> occurrence.takeLast(5)
                f.type=="time" && (f.required || f.defaultValue!=null) -> when(f.id) {
                    "bed" -> "23:00"; "wake" -> "07:00"; else -> f.defaultValue ?: current.toLocalTime().truncatedTo(ChronoUnit.MINUTES).toString()
                }
                else -> f.defaultValue
            }
            value?.let { TrackValue(f.id,it) }
        }
    }
    val startStamp by rememberSaveable { mutableLongStateOf(stamp) }
    val startValues by draft(original.id) { values }
    HoldDraft(model,{t!=original || stamp!=startStamp || values.toSet()!=startValues.toSet()}) {original.isPrivate}
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf<String?>(null) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    fun set(id:String,value:TrackValue?) {
        error=null
        values=values.filterNot { it.fieldId==id }+listOfNotNull(value)
    }
    fun select(f:TrackField,id:String) {
        val selected=values.find { it.fieldId==f.id }?.choices.orEmpty()
        val updated=when {
            f.type=="single" -> listOf(id)
            id in selected -> selected-id
            else -> selected+id
        }
        set(f.id,updated.takeIf { it.isNotEmpty() }?.let { TrackValue(f.id,choices=it) })
    }
    fun stored()=values.mapNotNull { v ->
        t.field(v.fieldId)?.stored(v,oldValues.firstOrNull { it.fieldId==v.fieldId })
    }
    fun save(confirmed:Boolean=false) {
        if (taskId==null && stamp>model.now.toInstant().toEpochMilli()) {error="Choose a time that has already passed."; return}
        val input=stored()
        val validation=runCatching { TrackMath.values(t,input) }
        if(validation.isFailure) {error=validation.exceptionOrNull()?.message ?: "Check the values";return}
        if(!confirmed && taskId==null && !editing) data.repeated(t,input,stamp,occurrence)?.let {
            model.ask(t.name,if(t.starterKind=="medication") "You logged a dose a few minutes ago. Log another?" else "You logged the same a few minutes ago. Log it again?","Log again") {save(true)}
            return
        }
        if(t.fields!=original.fields && !model.send(SaveTracker(original.copy(fields=t.fields)))) { error="Couldn’t save field changes.";return }
        val success=if(taskId!=null) model.send(LinkTracker(taskId,t.id,input),"Tracker linked")
            else model.send(LogEntry(t.id,input,id=entry?.id,at=stamp,occurrenceId=occurrence,alertId=alert),
                if(editing) "Entry updated" else "Entry logged")
        if(success) model.dismiss() else error="Check the entry and try again."
    }
    SheetTitle(model,when {
        taskId!=null -> "Link ${t.name}"
        editing -> stringResource(R.string.track_edit_entry)
        else -> stringResource(R.string.track_log,t.name)
    },stringResource(R.string.track_save),close) { save() }
    error?.let { Text(it,style=fonts.bodySmall,color=palette.error) }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        if(taskId!=null) Hint(stringResource(R.string.track_link_explanation))
        else FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.Center) {
            TrackDate(model,local.toLocalDate()) { day ->
                stamp=day.atTime(local.toLocalTime()).atZone(current.zone).toInstant().toEpochMilli()
            }
            TrackTime(model,local.toLocalTime().truncatedTo(ChronoUnit.MINUTES).toString()) { time ->
                stamp=local.toLocalDate().atTime(LocalTime.parse(time)).atZone(current.zone).toInstant().toEpochMilli()
            }
        }
        t.fields.filterNot {it.hidden}.forEach { f ->
            val v=values.find { it.fieldId==f.id }
            TrackBox {
                Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(f.name,Modifier.weight(1f),style=fonts.titleMedium)
                        if(f.type=="derived") Hint("Calculated")
                        else if(!f.required) {
                            if(v!=null) TextButton({set(f.id,null)}) { Text(stringResource(R.string.track_clear)) }
                            else Hint(stringResource(R.string.track_optional))
                        }
                    }
                    val fixedDose=f.role=="scheduledTime" && (occurrence!=null || entry?.source=="reminder")
                    if(fixedDose) Hint(model.clock(v?.value.orEmpty()))
                    else if(f.type=="derived") {
                        val computed=runCatching { TrackMath.values(t,stored(),health=true) }
                            .getOrNull()?.find { it.fieldId==f.id }?.value?.toDoubleOrNull()
                        Text(computed?.let { f.pretty(it) } ?: "—",style=fonts.headlineSmall)
                    } else FieldInput(model,f,v,{select(f,it)},{adding=f.id}) { set(f.id,it) }
                }
            }
        }
        t.field("calories")?.takeIf { it.hidden }?.let { f ->
            TextButton({ t=t.replacing(f.copy(hidden=false)) }) { Text("Add calories") }
        }
        if(entry!=null) {
            if(entry.history.isNotEmpty()) TrackBox {
                TrackLine(stringResource(R.string.track_history),modifier=Modifier.clickable {showHistory=!showHistory}) {
                    Icon(if(showHistory) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,null,Modifier.iconSize())
                }
                if(showHistory) entry.history.asReversed().forEach { version ->
                    HorizontalDivider(color=palette.outlineVariant)
                    val date=Instant.ofEpochMilli(version.editedAt).atZone(current.zone)
                    TrackLine(t.summary(model,version.values),"${version.day} · Edited ${date.toLocalDate().label()} ${model.clock(date.toLocalTime().toString())}")
                }
            }
            TextButton({deleting=true}) { Text("Delete entry",color=palette.error) }
        }
        Spacer(Modifier.height(16.dp))
    }
    TrackAction(stringResource(if(taskId==null) R.string.track_save_entry else R.string.track_link)) {save()}
    Spacer(Modifier.height(14.dp))
    if(deleting && entry!=null) ConfirmDelete("Delete entry?","It will stay in Recently Deleted for 30 days.",{deleting=false}) {
        if(model.send(DeleteEntry(entry.id),"Entry deleted")) model.dismiss()
    }
    adding?.let { fieldId ->
        var name by rememberSaveable(fieldId) { mutableStateOf("") }
        AlertDialog(onDismissRequest={adding=null},title={Text(stringResource(R.string.track_add_option))},
            text={ TrackInput("Option name",name){ name=it } },
            confirmButton={ TextButton({
                val f=t.field(fieldId) ?: return@TextButton
                val option=TrackOption(UUID.randomUUID().toString(),name.trim())
                t=t.replacing(f.copy(options=f.options+option)); select(f,option.id);adding=null
            },enabled=name.isNotBlank()) { Text("Add") } },
            dismissButton={TextButton({adding=null}) { Text(stringResource(R.string.track_cancel)) }})
    }
}

/** The control for one value of a tracker. [more] adds an option where that is possible. */
@Composable private fun FieldInput(model:Planner,f:TrackField,v:TrackValue?,select:(String)->Unit,more:(()->Unit)?,set:(TrackValue?)->Unit) {
    when(f.type) {
        "single","multi" -> FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            f.options.forEach { o -> TrackChip(o.name,v?.choices?.contains(o.id)==true) { select(o.id) } }
            if(more!=null) TextButton(more) { Icon(Icons.Rounded.Add,null);Text(stringResource(R.string.track_add_option)) }
        }
        "time" -> TrackTime(model,v?.value ?: model.now.toLocalTime().truncatedTo(ChronoUnit.MINUTES).toString()) {
            set(TrackValue(f.id,it))
        }
        "scale" -> FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            for(i in 1..5) TrackChip(i.toString(),v?.value==i.toString()) {set(TrackValue(f.id,i.toString()))}
        }
        "yesNo" -> FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            val labels=if(f.role=="medicationTaken") listOf("Taken","Skipped") else listOf("Yes","No")
            labels.forEachIndexed { i,name->
                val value=(i==0).toString()
                TrackChip(name,v?.value==value) {set(TrackValue(f.id,value))}
            }
        }
        else -> TrackInput(f.displayUnit.ifEmpty { f.name },v?.value.orEmpty(),number=f.type!="text",multiline=f.type=="text") {
            set(it.takeIf(String::isNotBlank)?.let { raw->TrackValue(f.id,raw) })
        }
    }
}

/** What finishing a task logs to [t], as part of another form. [values] and [change] use the units the tracker stores. */
@Composable internal fun LinkValues(model:Planner,t:Tracker,values:List<TrackValue>,change:(List<TrackValue>)->Unit) {
    val fields=t.fields.filterNot { it.hidden || it.type=="derived" }
    // As typed: converting back and forth would change the text under the cursor.
    var shown by draft<List<TrackValue>>(t.id) {
        fields.mapNotNull { f -> values.find { it.fieldId==f.id }?.let(f::displayEntry) ?: f.defaultValue?.let { TrackValue(f.id,it) } }
    }
    fields.forEach { f ->
        val v=shown.find { it.fieldId==f.id }
        fun set(value:TrackValue?) {
            shown=shown.filterNot { it.fieldId==f.id }+listOfNotNull(value)
            change(shown.mapNotNull { t.field(it.fieldId)?.stored(it,null) })
        }
        Hint(if(f.required) f.name else f.name+" · "+stringResource(R.string.track_optional))
        FieldInput(model,f,v,{ id ->
            val now=v?.choices.orEmpty()
            val next=if(f.type=="single") listOf(id) else if(id in now) now-id else now+id
            set(next.takeIf { it.isNotEmpty() }?.let { TrackValue(f.id,choices=it) })
        },null,::set)
    }
}
