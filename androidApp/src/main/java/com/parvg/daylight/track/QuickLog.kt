@file:OptIn(ExperimentalLayoutApi::class)
package com.parvg.daylight.track

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.parvg.daylight.*
import com.parvg.daylight.R
import daylight.core.*
import daylight.store.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/** How every tracker is logged with one tap, by its id. Read away from the main thread, null until the first answer. */
@Composable internal fun Planner.quickLogs():Map<String,QuickLogView>? = kept("quickLogs") { store.quickViews() }
internal fun DaylightStore.quickViews():Map<String,QuickLogView> =
    codec.decodeFromJsonElement<List<QuickLogView>>(codec.parseToJsonElement(quickLogs()).jsonObject.getValue("trackers")).associateBy { it.trackerId }

/** "250 ml", "1.5 L", "30m", or the number alone when it has no unit. */
internal fun amountText(amount:Double,unit:String)=when {
    unit=="min" -> amount.duration()
    unit=="ml" && amount>=1000 -> "${(amount/1000).short(2)} L"
    unit.isEmpty() -> amount.short(2)
    else -> "${amount.short(2)} $unit"
}
/** A number as people type it, or null when it is not above 0. */
internal fun amountOf(text:String)=text.trim().replace(',','.').toDoubleOrNull()?.takeIf { it.isFinite() && it>0 }

/** What the message says: "Water · 250 ml added". A Private tracker never says what was logged. */
internal fun Tracker.quickLogged(logged:QuickAmount?=null):String {
    val field=if(logged==null) quickField else QuickLog.field(this)
    return when {
        isPrivate || field==null -> "Entry logged"
        field.type=="yesNo" -> "$name · logged"
        logged==null -> "$name · ${field.pretty(1.0)} added"
        else -> "$name · ${amountText(logged.shown,QuickLog.unit(field))} added"
    }
}

/** Logs one amount. Medication and Private are asked about first, in the store's own words; [said] is the amount in that question. */
internal fun Planner.logQuick(t:Tracker,request:QuickLogRequest,said:String?) {
    val answer=store.quickLog(codec.encodeToString(request))
    val reply=codec.parseToJsonElement(answer).jsonObject
    if(reply["confirm"]?.jsonPrimitive?.booleanOrNull==true) {
        val again=reply["again"] is JsonObject
        return ask(listOfNotNull(t.name,said).joinToString(" · "),reply["error"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            if(again) "Log again" else "Log") { logQuick(t,request.copy(confirmed=true),said) }
    }
    accept(answer,reply["logged"]?.let { t.quickLogged(codec.decodeFromJsonElement<QuickAmount>(it)) },command=LogEntry(t.id))
}
/** One unit with a tap on the tile or in Today's strip. A tracker that needs more than that opens its log sheet. */
internal fun Planner.openLog(t:Tracker,quick:Boolean=false) {
    val field=QuickLog.field(t)
    when {
        t.locked -> unlock { sheet("trackLog/${t.id}") }
        quick && t.quickIncrement && field?.id==t.quickField?.id && !QuickLog.sheet(t,field) -> {
            val value=if(field!!.type=="count") "1" else "true"
            logQuick(t,QuickLogRequest(t.id,value),value.toDoubleOrNull()?.let { amountText(QuickLog.shown(field,it),QuickLog.unit(field)) })
        }
        else -> sheet("trackLog/${t.id}")
    }
}

/** A log of the same few minutes that [input] would repeat: a dose that was also taken, or the same values of a Private
 * tracker. An answer to the same [occurrence] is a correction, not a repeat. */
internal fun TrackData.repeated(t:Tracker,input:List<TrackValue>,at:Long,occurrence:String?):TrackEntry? {
    if(!QuickLog.confirm(t)) return null
    val taken=t.fields.find { it.role=="medicationTaken" }?.id
    fun List<TrackValue>.same()=filter { t.field(it.fieldId)?.type!="time" }.toSet()
    return entries.lastOrNull { e ->
        e.trackerId==t.id && e.deletedAt==null && kotlin.math.abs(e.at-at)<=QuickLog.AGAIN && (occurrence==null || e.sourceId!=occurrence) &&
            if(taken!=null) e.value(taken)=="true" && input.any { it.fieldId==taken && it.value=="true" } else e.values.same()==input.same()
    }
}

/** The amounts of [view] as buttons, with one for any other amount. [columns] lays them out as a grid of equal cells. */
@Composable internal fun LogButtons(model:Planner,t:Tracker,view:QuickLogView,modifier:Modifier=Modifier,columns:Int?=null) {
    var asking by rememberSaveable(t.id) { mutableStateOf(false) }
    val log=stringResource(R.string.track_log,t.name)
    val buttons=when {
        view.sheet -> listOf(LogChoice("Log",log) { model.openLog(t) })
        view.type=="yesNo" -> listOf(LogChoice("Done",log) { model.logQuick(t,QuickLogRequest(t.id,"true"),null) })
        else -> view.amounts.map { amount ->
            val text=amountText(amount.shown,view.unit)
            LogChoice(if(view.unit.isEmpty()) "+$text" else text,"Log $text to ${t.name}") { model.logQuick(t,QuickLogRequest(t.id,amount.value),text) }
        }+LogChoice("Other","Log another amount to ${t.name}",quiet=true) { asking=true }
    }
    val gap=Arrangement.spacedBy(6.dp)
    if(columns==null) FlowRow(modifier,horizontalArrangement=gap) { buttons.forEach { LogButton(it) } }
    else Column(modifier) {
        buttons.chunked(columns).forEach { row ->
            Row(horizontalArrangement=gap) {
                row.forEach { LogButton(it,Modifier.weight(1f)) }
                // One button alone takes the whole width; otherwise the cells stay in line.
                if(buttons.size>1) repeat(columns-row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
    if(asking) AmountDialog(t.name,view.unit,{asking=false}) { model.logQuick(t,QuickLogRequest(t.id,amount=it),amountText(it,view.unit)) }
}
private class LogChoice(val text:String,val said:String,val quiet:Boolean=false,val act:()->Unit)
/** The pill is drawn inside a 48 dp target. */
@Composable private fun LogButton(choice:LogChoice,modifier:Modifier=Modifier) {
    Box(modifier.clip(CircleShape).clickable(role=Role.Button,onClick=choice.act).heightIn(min=48.dp).widthIn(min=48.dp).semantics { contentDescription=choice.said },
        propagateMinConstraints=true,contentAlignment=Alignment.Center) {
        Box(Modifier.padding(vertical=5.dp).background(if(choice.quiet) palette.surfaceVariant else palette.primaryContainer,CircleShape)
            .padding(horizontal=10.dp,vertical=6.dp),contentAlignment=Alignment.Center) {
            Text(choice.text,color=if(choice.quiet) palette.onSurface else palette.primary,style=fonts.labelLarge,textAlign=TextAlign.Center)
        }
    }
}

@Composable private fun AmountField(value:String,unit:String,modifier:Modifier=Modifier,done:()->Unit,change:(String)->Unit)=
    OutlinedTextField(value,change,modifier,label={Text(if(unit.isEmpty()) "Amount" else "Amount in $unit")},singleLine=true,shape=panelShape,
        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal,imeAction=ImeAction.Done),keyboardActions=KeyboardActions { done() })

@Composable private fun AmountDialog(name:String,unit:String,close:()->Unit,log:(Double)->Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    fun done() { amountOf(text)?.let { close();log(it) } }
    AlertDialog(onDismissRequest=close,title={Text(name)},text={ AmountField(text,unit,Modifier.fillMaxWidth(),::done) {text=it} },
        confirmButton={TextButton(::done,enabled=amountOf(text)!=null) {Text("Log")}},
        dismissButton={TextButton(close) {Text(stringResource(R.string.track_cancel))}})
}

/** What the person chooses for this tracker's own screens. */
@Composable internal fun ChoiceRows(model:Planner,t:Tracker,view:QuickLogView) {
    var choosing by rememberSaveable(t.id) { mutableStateOf(false) }
    // The switches answer at once; [view] is read again in the background.
    var favorite by remember(view) { mutableStateOf(view.favorite) }
    var milestones by remember(view) { mutableStateOf(view.milestones) }
    fun save(input:TrackerChoicesInput,message:String)=model.save(message) { it.saveTrackerChoices(codec.encodeToString(input)) }
    Toggle("Favourite","Comes first in Track",favorite) { on ->
        if(save(TrackerChoicesInput(t.id,favorite=on),if(on) "Added to favourites" else "Removed from favourites")) favorite=on
    }
    if(!view.sheet && view.type!="yesNo") {
        HorizontalDivider(color=palette.outlineVariant)
        TrackLine("Quick amounts",view.amounts.joinToString { amountText(it.shown,view.unit) }.ifEmpty { "None yet" },Modifier.clickable {choosing=true}) {
            Icon(Icons.Rounded.ChevronRight,null,Modifier.iconSize(),tint=palette.secondary)
        }
    }
    HorizontalDivider(color=palette.outlineVariant)
    Toggle("Milestones","Marks for 7, 30, 100 days and more",milestones) { on ->
        if(save(TrackerChoicesInput(t.id,milestones=on),if(on) "Milestones on" else "Milestones off")) milestones=on
    }
    HorizontalDivider(color=palette.outlineVariant)
    if(choosing) AmountsSheet(view,{choosing=false}) {
        if(save(TrackerChoicesInput(t.id,amounts=it),if(it.isEmpty()) "Usual amounts back" else "Quick amounts saved")) choosing=false
    }
}

private const val MOST=4
@Composable private fun AmountsSheet(view:QuickLogView,close:()->Unit,save:(List<Double>)->Unit) {
    val start=remember { view.amounts.map { it.shown } }
    var amounts by rememberSaveable { mutableStateOf(ArrayList(start)) }
    var text by rememberSaveable { mutableStateOf("") }
    val next=amountOf(text)?.takeIf { it !in amounts && amounts.size<MOST }
    fun add() { next?.let { amounts=ArrayList((amounts+it).sorted());text="" } }
    PlanSheet(close,foot={
        TrackAction("Save",amounts.isNotEmpty() && amounts!=start) { save(amounts) }
        if(view.from=="chosen") TextButton({save(emptyList())},Modifier.fillMaxWidth().heightIn(min=48.dp)) { Text("Use the usual amounts") }
    }) {
        SheetTop("Quick amounts",close)
        Hint("Up to four. Until you choose, Daylight offers what you log most.")
        if(amounts.isNotEmpty()) TrackBox {
            amounts.forEachIndexed { index,amount ->
                if(index>0) HorizontalDivider(color=palette.outlineVariant)
                val shown=amountText(amount,view.unit)
                TrackLine(shown) { Action(Icons.Rounded.Close,"Remove $shown") {amounts=ArrayList(amounts-amount)} }
            }
        }
        if(amounts.size<MOST) Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            AmountField(text,view.unit,Modifier.weight(1f),::add) {text=it}
            TextButton(::add,enabled=next!=null) {Text("Add")}
        }
    }
}
/** The title of a sheet that only has to be closed. */
@Composable internal fun SheetTop(title:String,close:()->Unit) {
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text(title,Modifier.weight(1f).semantics { heading() },style=fonts.headlineSmall)
        Action(Icons.Rounded.Close,"Close",close)
    }
}
