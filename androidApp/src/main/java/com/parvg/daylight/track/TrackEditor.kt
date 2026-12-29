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
import com.parvg.daylight.Ask
import com.parvg.daylight.HoldDraft
import com.parvg.daylight.Planner
import com.parvg.daylight.R
import com.parvg.daylight.iconSize
import com.parvg.daylight.expander
import daylight.core.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.SecureFlagPolicy
import com.parvg.daylight.RuleEditor
import com.parvg.daylight.surfaces.HealthLinkControls
import java.util.Currency
import java.util.UUID

@Composable fun TrackSheet(model:Planner,route:String) {
    val data = model.state.tracking ?: return
    val parts = route.split('/')
    val id = parts.getOrNull(1)
    val t = data.trackers.find { it.id==id }
    var discard by rememberSaveable { mutableStateOf(false) }
    fun requestClose():Boolean {
        if(model.draft?.changed?.invoke()==true) { discard=true;return false }
        return true
    }
    fun close() { if(requestClose()) model.dismiss() }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded=true,confirmValueChange={it!=SheetValue.Hidden || requestClose()})
    ModalBottomSheet(onDismissRequest=::close,sheetState=sheet,
        shape=RoundedCornerShape(topStart=12.dp,topEnd=12.dp),containerColor=palette.surface,
        sheetMaxWidth=600.dp,properties=ModalBottomSheetProperties(securePolicy=if(t?.isPrivate==true || model.state.unlocked)
            SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit)) {
        key(route) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(.96f).imePadding().padding(horizontal=20.dp)) {
                when {
                    parts[0]=="trackNew" -> ChooseStarter(model,data,::requestClose,::close)
                    t?.locked==true -> {
                        Icon(Icons.Rounded.Lock,null,Modifier.align(Alignment.CenterHorizontally).size(38.dp))
                        TrackAction(stringResource(R.string.track_unlock)) { model.unlock() }
                    }
                    parts[0]=="trackExcuse" -> ExcusedDays(model,t,::close)
                    t==null || !t.active -> Text(stringResource(R.string.track_unavailable))
                    parts[0]=="trackEdit" -> EditTracker(model,t,::close)
                    parts[0]=="trackCycle" -> CycleCalendar(model,t)
                    else -> EntrySheet(model,t,parts,::close)
                }
            }
        }
        if(discard) Ask("Discard draft?","Your changes haven’t been saved.","Discard","Keep editing",{discard=false}) {model.dismiss()}
    }
}

@Composable internal fun SheetTitle(model:Planner,title:String,action:String?=null,cancel:()->Unit={model.dismiss()},onAction:()->Unit={}) {
    Row(Modifier.fillMaxWidth().heightIn(min=52.dp),verticalAlignment=Alignment.CenterVertically) {
        TextButton(cancel) { Text(stringResource(R.string.track_cancel)) }
        Text(title,Modifier.weight(1f),style=fonts.headlineSmall,textAlign=TextAlign.Center)
        if(action!=null) TextButton(onAction) { Text(action) }
        else Spacer(Modifier.width(64.dp))
    }
}

private val types = linkedMapOf("number" to "Number + unit","duration" to "Duration","time" to "Time of day",
    "yesNo" to "Yes / No","scale" to "1–5 scale","single" to "Single choice","multi" to "Multiple choice",
    "text" to "Short text","count" to "Count","derived" to "Calculated")
/** What a template records, from the tracker itself. The same rule as on iPhone. */
private val Tracker.caption get() = if(isPrivate) "Private" else fields.firstOrNull()?.let { it.unit.ifEmpty { it.name } } ?: "Your fields"

private fun starterCopy(model:Planner,original:Tracker):Tracker {
    val currency = runCatching { Currency.getInstance(Locale.getDefault()).currencyCode }.getOrNull() ?: "USD"
    val us = Locale.getDefault().country in listOf("US","LR","MM")
    val fields = original.fields.map { f ->
        val unit = when {
            original.starterKind=="spending" && f.id=="amount" -> currency
            us && f.unit=="kg" -> "lb"
            us && f.unit=="cm" -> "in"
            else -> f.unit
        }
        f.copy(unit=unit,displayUnit=unit)
    }
    val medication = original.starterKind=="medication"
    val alert = model.state.settings.alertDefaults.recurringMin
    return original.copy(
        name=if(medication || original.starterKind==null) "" else original.name,
        isPrivate=original.isPrivate && model.secure,fields=fields,
        alerts=if(medication) listOfNotNull(alert?.let { Alert("dose","occurrence",offsetMin=it,isDefault=true) }) else original.alerts)
}

@Composable private fun Modifier.choice(chosen:Boolean,choose:()->Unit)=clip(panelShape)
    .background(if(chosen) palette.primaryContainer else palette.surface)
    .border(1.dp,if(chosen) palette.primary else palette.outlineVariant,panelShape)
    .clickable(onClick=choose).semantics { this.selected=chosen }
@Composable private fun StarterTile(t:Tracker,chosen:Boolean,modifier:Modifier,choose:()->Unit) {
    Column(modifier.fillMaxHeight().heightIn(min=99.dp).choice(chosen,choose).padding(horizontal=4.dp,vertical=10.dp),
        verticalArrangement=Arrangement.spacedBy(4.dp,Alignment.CenterVertically),horizontalAlignment=Alignment.CenterHorizontally) {
        Icon(t.glyph,null,Modifier.iconSize(),tint=if(chosen) palette.primary else palette.secondary)
        Text(t.name,textAlign=TextAlign.Center,style=fonts.labelLarge)
        Hint(t.caption)
    }
}
/** A group of templates: its name and a few of the trackers inside, and the tiles when it is open. */
@Composable private fun StarterGroupBox(group:StarterGroup,starters:List<Tracker>,open:Boolean,holdsChoice:Boolean,toggle:()->Unit,
                                        tile:@Composable (Tracker,Modifier)->Unit) {
    if(starters.isEmpty()) return
    TrackBox {
        Row(Modifier.fillMaxWidth().expander(open,toggle).heightIn(min=56.dp).padding(horizontal=14.dp,vertical=8.dp),
            horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
            Icon(glyphs[group.icon] ?: Icons.Rounded.Star,null,Modifier.iconSize(),tint=if(holdsChoice) palette.primary else palette.secondary)
            Column(Modifier.weight(1f)) {
                Text(group.name,style=fonts.titleMedium)
                Hint(starters.take(3).joinToString { it.name }+if(starters.size>3) "…" else "")
            }
            Icon(if(open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,null,Modifier.iconSize(),tint=palette.secondary)
        }
        if(open) {
            val columns = if(LocalDensity.current.fontScale > 1.35f) 2 else 3
            Column(Modifier.padding(start=10.dp,end=10.dp,bottom=10.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                starters.chunked(columns).forEach { row ->
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        row.forEach { tile(it,Modifier.weight(1f)) }
                        repeat(columns-row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable private fun ColumnScope.ChooseStarter(model:Planner,data:TrackData,requestClose:()->Boolean,close:()->Unit) {
    var selected by rememberSaveable { mutableStateOf(data.starters.indexOfFirst { it.starterKind=="water" }.coerceAtLeast(0)) }
    var editing by rememberSaveable { mutableStateOf(false) }
    val starter = data.starters.getOrNull(selected) ?: return
    // One group is open at a time; the chosen template's group opens first.
    var open by rememberSaveable { mutableStateOf(data.starterGroups.firstOrNull { starter.starterKind in it.kinds }?.name.orEmpty()) }
    if(editing) {
        androidx.activity.compose.BackHandler { if(requestClose()) editing=false }
        EditTracker(model,starterCopy(model,starter),close)
        return
    }
    HoldDraft(model) {false}
    SheetTitle(model,stringResource(R.string.track_new))
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.track_templates),style=fonts.headlineMedium)
        Hint(stringResource(R.string.track_customise))
        data.starterGroups.forEach { group ->
            val starters = group.kinds.mapNotNull { kind -> data.starters.firstOrNull { it.starterKind==kind } }
            StarterGroupBox(group,starters,open==group.name,starter in starters,{ open=if(open==group.name) "" else group.name }) { t,modifier ->
                val index=data.starters.indexOf(t)
                StarterTile(t,selected==index,modifier) { selected=index }
            }
        }
        data.starters.indexOfFirst { it.starterKind==null }.takeIf { it>=0 }?.let { own ->
            val chosen=selected==own
            Row(Modifier.fillMaxWidth().choice(chosen) { selected=own }.heightIn(min=56.dp).padding(horizontal=14.dp,vertical=8.dp),
                horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
                Icon(data.starters[own].glyph,null,Modifier.iconSize(),tint=if(chosen) palette.primary else palette.secondary)
                Column { Text("Build your own",style=fonts.titleMedium); Hint(data.starters[own].caption) }
            }
        }
        TrackSection("Fields")
        TrackBox {
            if(starter.fields.isEmpty()) TrackLine("Build your own",types.values.joinToString(" · "))
            starter.fields.filterNot { it.hidden }.forEach { field -> TrackLine(field.name,types[field.type]) }
        }
        starter.goal?.let { goal -> Hint("Goal · ${starter.amount(goal.target)} per ${goal.period}") }
    }
    Spacer(Modifier.height(12.dp))
    TrackAction(stringResource(R.string.track_continue)) { editing=true }
    Spacer(Modifier.height(14.dp))
}

@Composable private fun ColumnScope.EditTracker(model:Planner,original:Tracker,close:()->Unit) {
    var t by draft(original.id+original.starterKind) { original }
    var fieldId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val create = original.id.isEmpty()
    HoldDraft(model,{t!=original}) {t.isPrivate || original.isPrivate}
    fun store(archive:Boolean=false) {
        val candidate = if(archive) t.copy(archived=true) else t
        val dose = candidate.field("dose")
        error = when {
            archive && t==original -> null
            candidate.name.isBlank() || candidate.fields.none { !it.hidden && it.type!="derived" } -> "Add a name and at least one visible field."
            candidate.starterKind=="medication" && (dose?.defaultValue?.toDoubleOrNull()?.let {it>0 && it.isFinite()}!=true || dose.unit.isBlank()) -> "Enter your prescribed dose and its unit."
            candidate.starterKind=="medication" && candidate.repeatRule?.times.isNullOrEmpty() -> "Choose at least one dose time."
            candidate.repeatRule!=null && candidate.repeatRule?.times.isNullOrEmpty() -> "Choose a reminder time."
            candidate.goal?.let { !it.target.isFinite() || it.target<0 || (it.target==0.0 && !it.atMost) }==true -> "Check the goal amount."
            else -> null
        }
        if (error!=null) return
        val finish = {
            if (model.send(SaveTracker(candidate),if(archive) "Tracker archived" else if(create) "Tracker added" else "Tracker saved")) {
                model.dismiss()
                if(archive) model.back()
            }
            else error = "Check your fields, goal dates and reminders."
        }
        if(candidate.isPrivate && !model.state.unlocked) model.unlock { finish() } else finish()
    }
    SheetTitle(model,stringResource(if(create) R.string.track_new else R.string.track_edited),stringResource(R.string.track_done),close) { store() }
    error?.let { Text(it,color=palette.error,style=fonts.bodySmall) }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        TrackInput(if(t.starterKind=="medication") "Medicine name" else "Tracker name",t.name) { t=t.copy(name=it) }
        if(t.starterKind=="medication") {
            t.field("dose")?.let { dose ->
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    TrackInput("Default dose",dose.defaultValue.orEmpty(),Modifier.weight(1f),true) { value ->
                        t=t.replacing(dose.copy(defaultValue=value.replace(',','.')))
                    }
                    if(create) TrackInput("Unit",dose.unit,Modifier.weight(1f)) { unit -> t=t.replacing(dose.copy(unit=unit,displayUnit=unit)) }
                    else Text(dose.unit)
                }
            }
        }
        TrackSection("Colour")
        FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            tokens.keys.forEach { name ->
                IconButton({ t=t.copy(color=name) },modifier=Modifier.semantics { contentDescription=name; selected=t.color==name }) {
                    Box(Modifier.size(32.dp).background(trackerColor(name),CircleShape),contentAlignment=Alignment.Center) {
                        if(t.color==name) Icon(Icons.Rounded.Check,null,tint=if(dark) Color.Black else Color.White)
                    }
                }
            }
        }
        TrackSection("Glyph")
        // A renamed starter (Hobby → Guitar practice) keeps the starter's glyph unless the user picks one.
        model.state.tracking?.starters?.find { it.starterKind!=null && it.starterKind==t.starterKind }?.let { starter ->
            if (t.icon==starter.icon && t.name.isNotBlank() && !t.name.equals(starter.name,ignoreCase=true))
                Hint("Pick a glyph that fits “${t.name.trim()}”.")
        }
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            glyphs.filterKeys { it!="lock" }.forEach { (icon,vector) ->
                IconButton({ t=t.copy(icon=icon) },modifier=Modifier.semantics { selected=t.icon==icon }.background(if(t.icon==icon) palette.primaryContainer else palette.surfaceVariant,panelShape)) {
                    Icon(vector,glyphNames[icon],tint=if(t.icon==icon) palette.primary else palette.secondary)
                }
            }
        }
        TrackSection("Fields")
        TrackBox {
            t.fields.forEachIndexed { i,f ->
                TrackLine(f.name,types[f.type]+if(f.hidden) " · Hidden" else "",Modifier.clickable { fieldId=f.id }) {
                    if(i>0) IconButton({
                        val fields=t.fields.toMutableList()
                        fields.add(i-1,fields.removeAt(i))
                        t=t.copy(fields=fields)
                    }) { Icon(Icons.Rounded.KeyboardArrowUp,"Move ${f.name} up",Modifier.iconSize()) }
                    Switch(!f.hidden,{ t=t.replacing(f.copy(hidden=!it)) })
                }
            }
            TextButton({fieldId=""}) { Icon(Icons.Rounded.Add,null); Text(stringResource(R.string.track_add_field)) }
        }
        if(t.starterKind=="water" && create) {
            TrackSection("Water unit")
            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                listOf("glasses" to 8.0,"ml" to 2000.0,"oz" to 64.0).forEach { (unit,target) ->
                    val field=t.field("amount") ?: return@forEach
                    TrackChip(unit,field.unit==unit) {
                        t=t.replacing(field.copy(unit=unit,displayUnit=unit,type=if(unit=="glasses") "count" else "number"))
                            .copy(goal=TrackGoal("day",target,"amount"))
                    }
                }
            }
        }
        TrackSection("Goal")
        GoalPanel(model,t) { t=t.copy(goal=it) }
        TrackSection(stringResource(R.string.track_notifications))
        ReminderPanel(model,t) { t=it }
        TrackSection(stringResource(R.string.track_checkins))
        FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            listOf("auto","pinned","hidden").forEach { mode ->
                TrackChip(mode.replaceFirstChar(Char::uppercase),mode==t.checkIn) { t=t.copy(checkIn=mode) }
            }
        }
        TrackSection("Privacy")
        TrackSwitch(stringResource(R.string.track_private),t.isPrivate,model.secure) { value->
            if (value && !model.state.unlocked) model.unlock { t=t.copy(isPrivate=true) }
            else t=t.copy(isPrivate=value)
        }
        Hint(if(model.secure) "Hidden in widgets, search and notification text. Opens with your screen lock."
            else stringResource(R.string.track_nolock))
        HealthLinkControls(t) { t=it }
        if(!create) {
            TrackBox {
                TrackLine("Archive tracker","Keep entries and stop reminders",Modifier.clickable { store(archive=true) }) { Icon(Icons.Rounded.Archive,null,Modifier.iconSize()) }
            }
            TextButton({deleting=true}) { Text("Delete tracker",color=palette.error) }
        }
        Spacer(Modifier.height(28.dp))
    }
    fieldId?.let { id ->
        FieldEditor(t,t.field(id),{fieldId=null}) { f -> t=t.replacing(f); fieldId=null }
    }
    if(deleting) ConfirmDelete("Delete tracker?","Entries stay in Recently Deleted for 30 days.",{deleting=false}) {
        if(model.send(DeleteTracker(t.id),"Tracker deleted")) { model.dismiss();model.back() }
    }
}

internal fun Tracker.replacing(field:TrackField):Tracker =
    copy(fields=if(fields.any { it.id==field.id }) fields.map { if(it.id==field.id) field else it } else fields+field)

@Composable private fun GoalPanel(model:Planner,t:Tracker,change:(TrackGoal?)->Unit) {
    TrackBox {
        TrackSwitch("Set a goal",t.goal!=null) { on -> change(if(on) TrackGoal("day",1.0,atMost=t.starterKind=="spending") else null) }
        t.goal?.let { goal ->
            val field=t.field(goal.fieldId)
            var target by rememberSaveable(goal.fieldId,field?.displayUnit) {
                mutableStateOf((field?.shown(goal.target) ?: goal.target).short(3))
            }
            Column(Modifier.padding(horizontal=14.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    TrackChip("At least",!goal.atMost) { change(goal.copy(atMost=false)) }
                    TrackChip("At most",goal.atMost) { change(goal.copy(atMost=true)) }
                }
                TrackInput("Value"+field?.displayUnit?.takeIf(String::isNotBlank)?.let { " · $it" }.orEmpty(),target,number=true) {
                    target=it
                    val n=it.replace(',','.').toDoubleOrNull() ?: -1.0
                    change(goal.copy(target=if(field==null) n else TrackMath.convert(n,field.displayUnit,field.unit)))
                }
                Hint("Target")
                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    TrackChip("Entries",goal.fieldId==null) { change(goal.copy(fieldId=null)) }
                    t.fields.filter { !it.hidden && it.type in setOf("count","duration","number","derived") }.forEach { f ->
                        TrackChip("${f.name} total",goal.fieldId==f.id) { change(goal.copy(fieldId=f.id)) }
                    }
                }
                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    listOf("day","week","month","custom").forEach { period ->
                        TrackChip(period.replaceFirstChar(Char::uppercase),period==goal.period) {
                            val today=model.now.toLocalDate()
                            change(goal.copy(period=period,start=if(period=="custom") today.toString() else null,
                                end=if(period=="custom") today.plusDays(29).toString() else null,rangeId=null))
                        }
                    }
                }
                if(goal.period=="custom") {
                    val today=model.now.toLocalDate()
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        TrackChip("Fixed dates",goal.rangeId==null) {
                            change(goal.copy(rangeId=null,start=today.toString(),end=today.plusDays(29).toString()))
                        }
                        model.state.ranges.forEach { r -> TrackChip(r.name,goal.rangeId==r.id) {
                            change(goal.copy(rangeId=r.id,start=null,end=null))
                        } }
                    }
                    if(goal.rangeId==null) {
                        TrackDate(model,goal.start?.let {LocalDate.parse(it)} ?: today,"Start") { change(goal.copy(start=it.toString())) }
                        TrackDate(model,goal.end?.let {LocalDate.parse(it)} ?: today,"End") { change(goal.copy(end=it.toString())) }
                    }
                }
                Hint(stringResource(R.string.track_select_goal))
            }
        }
    }
}

@Composable private fun ReminderPanel(model:Planner,t:Tracker,change:(Tracker)->Unit) {
    var adding by rememberSaveable { mutableStateOf(false) }
    var offset by rememberSaveable { mutableStateOf("10") }
    RuleEditor(t.repeatRule,model,listOf("09:00")) { rule ->
        val defaults = model.state.settings.alertDefaults.recurringMin
        change(t.copy(repeatRule=rule, alerts=when {
            rule==null -> emptyList()
            t.repeatRule==null -> listOfNotNull(defaults?.let { Alert(anchor="occurrence",offsetMin=it,isDefault=true) })
            else -> t.alerts
        }))
    }
    if(t.repeatRule==null) return
    TrackBox {
        t.alerts.forEach { a ->
            val minutes=a.offsetMin
            TrackLine(if(minutes==0) "At the scheduled time" else "${kotlin.math.abs(minutes)} min " + if(minutes<0) "before" else "after") {
                IconButton({change(t.copy(alerts=t.alerts-a))}) { Icon(Icons.Rounded.RemoveCircleOutline,"Remove alert",Modifier.iconSize()) }
            }
        }
        TextButton({adding=true}) { Icon(Icons.Rounded.Add,null);Text("Add reminder") }
    }
    if(adding) AlertDialog(onDismissRequest={adding=false},title={Text("Reminder offset")},
        text={TrackInput("Minutes from start · negative for before",offset) { offset=it }},
        confirmButton={TextButton({
            val n = offset.toIntOrNull() ?: return@TextButton
            change(t.copy(alerts=t.alerts.filterNot { it.offsetMin==n }+Alert(anchor="occurrence",offsetMin=n)));adding=false
        },enabled=offset.toIntOrNull()?.let { it in -525600..525600 }==true) {Text("Add")}},
        dismissButton={TextButton({adding=false}) { Text(stringResource(R.string.track_cancel)) }})
}

@Composable private fun FieldEditor(t:Tracker,initial:TrackField?,close:()->Unit,save:(TrackField)->Unit) {
    var f by draft(initial?.id.orEmpty()) { initial ?: TrackField(UUID.randomUUID().toString(),"","number") }
    val fixed = initial!=null && (t.id.isNotEmpty() || t.starterKind!=null)
    var addOption by rememberSaveable { mutableStateOf("") }
    fun valid() = f.name.isNotBlank() && f.options.none { it.name.isBlank() } &&
        (f.type!="derived" || if(f.formula=="elapsed") f.inputs.size==2 else f.inputs.size>=2)
    AlertDialog(onDismissRequest=close,title={Text(if(initial==null) "Add field" else "Edit field")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            TrackInput("Field name",f.name) { f=f.copy(name=it) }
            if(!fixed) FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                types.forEach { (type,label) ->
                    if(type!="derived" || t.fields.none { it.id!=f.id && it.type=="derived" && !it.hidden }) {
                        TrackChip(label,f.type==type) {
                            val unit=if(type=="duration" || type=="derived") "min" else ""
                            f=TrackField(f.id,f.name,type,unit=unit,formula=if(type=="derived") "elapsed" else null)
                        }
                    }
                }
            } else Hint(types[f.type].orEmpty())
            if(f.type in setOf("count","number")) {
                if(!fixed) TrackInput("Unit",f.unit) { f=f.copy(unit=it,displayUnit=it) }
                val units = listOf(listOf("kg","lb"),listOf("cm","in"),listOf("glasses","ml","oz")).find { f.unit in it }
                if(units!=null) {
                    Hint("Display unit")
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        units.forEach { u -> TrackChip(u,u==f.displayUnit) { f=f.copy(displayUnit=u) } }
                    }
                }
            }
            if(f.type in setOf("single","multi")) {
                f.options.forEach { option ->
                    TrackInput("Option",option.name) { name ->
                        f=f.copy(options=f.options.map { if(it.id==option.id) it.copy(name=name) else it })
                    }
                }
                TrackInput("New option",addOption) { addOption=it }
                TextButton({ f=f.copy(options=f.options+TrackOption(UUID.randomUUID().toString(),addOption.trim()));addOption="" },
                    enabled=addOption.isNotBlank()) { Text(stringResource(R.string.track_add_option)) }
            }
            if(f.type=="derived") {
                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    TrackChip("Elapsed time",f.formula=="elapsed") { f=f.copy(formula="elapsed",unit="min",displayUnit="min",inputs=emptyList()) }
                    TrackChip("Sum",f.formula=="sum") { f=f.copy(formula="sum",unit="",displayUnit="",inputs=emptyList()) }
                }
                Hint(if(f.formula=="elapsed") "Choose the start time, then the end time." else "Choose two or more number fields.")
                val type=if(f.formula=="elapsed") "time" else "number"
                t.fields.filter { it.id!=f.id && !it.hidden && it.type==type }.forEach { input ->
                    val i=f.inputs.indexOf(input.id)
                    TrackChip(if(i<0) input.name else "${i+1} · ${input.name}",i>=0) {
                        f=f.copy(inputs=if(i>=0) f.inputs-input.id else f.inputs+input.id)
                    }
                }
            }
            TrackSwitch("Required",f.required) { f=f.copy(required=it) }
            if(initial!=null) TrackSwitch("Visible on new entries",!f.hidden) {f=f.copy(hidden=!it)}
        }
    },confirmButton={ TextButton({save(f.copy(name=f.name.trim()))},enabled=valid()) { Text(stringResource(R.string.track_done)) } },
        dismissButton={TextButton(close) { Text(stringResource(R.string.track_cancel)) }})
}
