@file:OptIn(ExperimentalLayoutApi::class)
package com.parvg.daylight.track

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.parvg.daylight.*
import daylight.core.*
import daylight.store.*
import kotlinx.serialization.json.*
import java.time.*
import java.time.temporal.ChronoUnit

/** The states of a day with their words, in the order of the legend. Each has a sign of its own beside its colour. */
private val states=linkedMapOf("met" to "Goal met","logged" to "Logged","missed" to "Goal missed","over" to "Over the goal","excused" to "Excused","none" to "Nothing logged")
internal fun stateWords(state:String)=states[state] ?: states.getValue("none")

internal fun DaylightStore.monthOf(trackerId:String,month:YearMonth):TrackerMonth? = codec.parseToJsonElement(trackerMonth(trackerId,month.toString())).jsonObject["month"]
    ?.let { codec.decodeFromJsonElement(it) }
internal class DayAnswer(val day:TrackerDay,val entries:List<TrackEntry>)
private fun DaylightStore.dayOf(trackerId:String,date:String):DayAnswer? = codec.parseToJsonElement(trackerDay(trackerId,date)).jsonObject.let { reply ->
    DayAnswer(codec.decodeFromJsonElement(reply["day"] ?: return null),codec.decodeFromJsonElement(reply.getValue("entries")))
}

/** What was logged on a day, in the unit of its tracker: "1.25 L", "20 Pages" or "3 entries". */
private fun Tracker.dayAmount(day:TrackerDay):String {
    val field=field(goal?.fieldId) ?: if(goal==null) QuickLog.field(this)?.takeIf { it.type!="yesNo" } else null
    if(field==null) return if(day.entries==1) "1 entry" else "${day.entries} entries"
    val unit=QuickLog.unit(field)
    return amountText(day.amount,unit)+if(unit.isEmpty()) " ${field.name}" else ""
}
private fun Tracker.dayWords(day:TrackerDay)=listOfNotNull(stateWords(day.state),if(day.entries>0) dayAmount(day) else null)

/** One month as a heatmap. Tapping a date opens its entries. Null while the month is read. */
@Composable internal fun MonthHistory(model:Planner,t:Tracker,month:YearMonth,view:TrackerMonth?,move:(YearMonth)->Unit,choose:(LocalDate)->Unit) {
    val today=model.now.toLocalDate()
    val first=month.atDay(1)
    val start=first.beginningOfWeek(model)
    val weeks=(ChronoUnit.DAYS.between(start,first).toInt()+month.lengthOfMonth()+6)/7
    val days=remember(view) { view?.days.orEmpty().associateBy { it.day } }
    TrackBox {
        Column(Modifier.padding(horizontal=10.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(2.dp)) {
            Row(Modifier.padding(start=4.dp),verticalAlignment=Alignment.CenterVertically) {
                Text(first.label("MMMM yyyy"),Modifier.weight(1f).semantics { heading();liveRegion=LiveRegionMode.Polite },style=fonts.titleMedium)
                IconButton({move(month.minusMonths(1))}) { Icon(Icons.Rounded.ChevronLeft,"Previous month",Modifier.iconSize()) }
                IconButton({move(month.plusMonths(1))},enabled=month<YearMonth.from(today)) { Icon(Icons.Rounded.ChevronRight,"Next month",Modifier.iconSize()) }
            }
            Row {
                repeat(7) { Text(start.plusDays(it.toLong()).label("EEEEE"),Modifier.weight(1f).clearAndSetSemantics {},textAlign=TextAlign.Center,color=palette.secondary,style=fonts.labelMedium) }
            }
            repeat(weeks) { week ->
                Row(Modifier.height(IntrinsicSize.Min)) {
                    repeat(7) { column ->
                        val date=start.plusDays(week*7L+column)
                        if(YearMonth.from(date)!=month) Spacer(Modifier.weight(1f))
                        else DayCell(t,date,days[date.toString()],today,Modifier.weight(1f).fillMaxHeight()) {choose(date)}
                    }
                }
            }
            val shown=states.keys.filter { state -> state!="none" && days.values.any { it.state==state } }
            if(shown.isNotEmpty()) FlowRow(Modifier.padding(start=4.dp,top=8.dp),horizontalArrangement=Arrangement.spacedBy(14.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                shown.forEach { state ->
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.iconSize(20.dp).stateFill(state,.2f,trackerColor(t.color)),contentAlignment=Alignment.Center) { StateSign(state) }
                        Hint(stateWords(state))
                    }
                }
            }
            view?.milestones?.let { all ->
                HorizontalDivider(Modifier.padding(vertical=8.dp),color=palette.outlineVariant)
                val reached=all.reached.lastOrNull()?.let { "${it.days} reached on ${LocalDate.parse(it.on).label(if(it.on.startsWith("${today.year}")) "d MMM" else "d MMM yyyy")}" }
                Column(Modifier.padding(horizontal=4.dp)) {
                    Text(if(all.days==1) "1 day with a log" else "${all.days} days with a log",style=fonts.titleSmall)
                    Hint(listOfNotNull(reached,"Next at ${all.next}").joinToString(" · "))
                }
            }
        }
    }
}

@Composable private fun Modifier.stateFill(state:String,strength:Float,tint:Color):Modifier {
    val lines=palette.secondary.copy(alpha=.3f)
    return clip(RoundedCornerShape(6.dp)).drawBehind {
        if(state=="excused") hatch(lines) else if(state!="none") drawRect(tint.copy(alpha=strength))
    }
}
/** A check, a bar, an arrow or a dot. Excused days have stripes instead, and days without a log nothing. */
@Composable private fun StateSign(state:String) {
    val icon=when(state) { "met" -> Icons.Rounded.Check;"missed" -> Icons.Rounded.Remove;"over" -> Icons.Rounded.ArrowUpward;else -> null }
    if(icon!=null) Icon(icon,null,Modifier.iconSize(14.dp),tint=palette.onSurface)
    else if(state=="logged") Box(Modifier.iconSize(14.dp),contentAlignment=Alignment.Center) { Box(Modifier.size(5.dp).background(palette.onSurface,CircleShape)) }
}

@Composable private fun DayCell(t:Tracker,date:LocalDate,day:TrackerDay?,today:LocalDate,modifier:Modifier,choose:()->Unit) {
    val future=date>today
    val state=day?.state ?: "none"
    // Stronger with more of the goal; without one a log is a log.
    val strength=day?.share?.let { .08f+.27f*it.coerceIn(0,100)/100 } ?: .2f
    val words=listOfNotNull(date.label("EEEE d MMMM"),if(date==today) "Today" else null)+if(future || day==null) emptyList() else t.dayWords(day)
    Column(modifier.heightIn(min=48.dp).padding(1.5.dp).stateFill(state,strength,trackerColor(t.color))
        .then(if(date==today) Modifier.border(1.5.dp,palette.primary,RoundedCornerShape(6.dp)) else Modifier)
        .clickable(enabled=!future,onClickLabel="Open entries",role=Role.Button,onClick=choose)
        .clearAndSetSemantics { contentDescription=inWords(words.joinToString(", ")) }.padding(vertical=4.dp),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
        Text(date.dayOfMonth.toString(),style=fonts.labelLarge,color=if(future) palette.secondary.copy(alpha=.6f) else palette.onSurface,maxLines=1,softWrap=false)
        StateSign(state)
    }
}

/** The entries of one date, where one can be opened, changed or deleted. */
@Composable internal fun DaySheet(model:Planner,t:Tracker,date:LocalDate,close:()->Unit) {
    val answer=model.kept("trackerDay" to (t.id to date)) { model.store.dayOf(t.id,date.toString()) ?: DayAnswer(TrackerDay(date.toString(),"none",0,0.0,null),emptyList()) }
    // The message about a change is on the page below, so the sheet makes room for it.
    fun open(route:String) { close();model.sheet(route) }
    PlanSheet(close,foot={ if(t.active) TrackAction("Log for this day") {open("trackDay/${t.id}/$date")} }) {
        SheetTop(date.label(if(date.year==model.now.year) "EEEE d MMMM" else "EEEE d MMMM yyyy"),close)
        if(answer==null) return@PlanSheet
        Hint(t.dayWords(answer.day).joinToString(" · "))
        if(answer.entries.isNotEmpty()) TrackBox {
            answer.entries.forEachIndexed { index,e ->
                if(index>0) HorizontalDivider(color=palette.outlineVariant)
                val time=model.clock(Instant.ofEpochMilli(e.at).atZone(ZoneId.of(e.zone)).toLocalTime().toString())
                TrackLine(t.summary(model,e.values).ifEmpty { "Entry" },listOfNotNull(time,if(e.history.isNotEmpty()) "Edited" else null).joinToString(" · "),
                    Modifier.clickable(enabled=t.active) {open("trackEntry/${t.id}/${e.id}")}) {
                    if(t.active) Icon(Icons.Rounded.ChevronRight,null,Modifier.iconSize(),tint=palette.secondary)
                }
            }
        }
    }
}
