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
    val form=if(capture)remember(route){model.creation(route)} else null
    var discard by rememberSaveable { mutableStateOf(false) }
    fun requestClose():Boolean {
        if(form?.started==true){discard=true;return false}
        form?.keep()
        return true
    }
    val state=rememberModalBottomSheetState(skipPartiallyExpanded=true,confirmValueChange={it!=SheetValue.Hidden || requestClose()})
    ModalBottomSheet(onDismissRequest={if(requestClose())model.dismiss()},sheetState=state,
        sheetMaxWidth=600.dp,containerColor=colors.surface,contentColor=colors.onSurface,
        shape=RoundedCornerShape(topStart=12.dp,topEnd=12.dp)){
        if(form!=null)CreationForm(model,form){if(requestClose())model.dismiss()}
        else Column(Modifier.fillMaxWidth().imePadding().testTag("sheet-content")
            // Catch up scrolls its own list, with the buttons below it.
            .then(if(kind=="catchUp")Modifier else Modifier.verticalScroll(rememberScrollState())).padding(start=20.dp,end=20.dp,bottom=22.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)) {
            when {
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
        if(discard)Ask("Discard draft?","This task hasn’t been added yet.","Discard","Keep editing",{discard=false},
            // The one draft can wait for the next time the sheet opens.
            if(form?.keeps==true)"Keep for later" to {form.keep();model.dismiss()} else null){if(form?.keeps==true)model.forget();model.dismiss()}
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

// Chip labels match iOS (PlanningModels.swift RepeatRule.description, ReminderService.swift Alert.label).
internal fun Planner.captureRule(rule:RepeatRule):String {
    val unit=when(rule.frequency){"weekly"->"week";"monthly"->"month";"yearly"->"year";else->"day"}
    var text=if(rule.interval==1)"Every $unit" else "Every ${rule.interval} ${unit}s"
    val days=rule.weekdays.filter{it in 1..7}.map{DayOfWeek.of(if(it==1)7 else it-1).getDisplayName(java.time.format.TextStyle.SHORT,Locale.getDefault())}
    if(days.isNotEmpty())text+=" · "+days.joinToString(", ")
    rule.monthDay?.let{text+=" · day $it"}
    if(rule.times.isNotEmpty())text+=" · "+rule.times.joinToString(", "){time(it)}
    return text
}
private fun interval(min:Int)=if(min%60==0)(if(min==60)"1 hour" else "${min/60} hours") else "$min min"
internal fun Planner.captureAlert(alert:Alert):String {
    if(alert.kind=="ready-to-start")return "Ready to start"
    alert.epochMillis?.let{val at=Instant.ofEpochMilli(it).atZone(now.zone);return at.format(DateTimeFormatter.ofPattern("d MMM"))+" "+time(at.toLocalTime().toString())}
    if(alert.daysBefore!=0)return (if(alert.daysBefore==1)"1 day before" else "${alert.daysBefore} days before")+(alert.time?.let{" · "+time(it)}?:"")
    alert.time?.let{return "On the day · "+time(it)}
    val target=when(alert.anchor){"deadline"->"deadline";"block"->"block start";else->"occurrence start"}
    if(alert.offsetMin==0)return "At $target"
    return "${interval(kotlin.math.abs(alert.offsetMin))} ${if(alert.offsetMin<0)"before" else "after"} $target"
}
