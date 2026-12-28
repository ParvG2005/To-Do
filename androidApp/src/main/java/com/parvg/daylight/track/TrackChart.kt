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
import com.parvg.daylight.Planner
import com.parvg.daylight.R
import com.parvg.daylight.iconSize
import daylight.core.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.style.TextAlign
import kotlin.math.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun chartTotal(logs:List<TrackEntry>,field:TrackField?,option:String):Double? {
    if(logs.isEmpty()) return null
    if(field==null) return logs.size.toDouble()
    val values=logs.mapNotNull { entry -> entry.values.find { it.fieldId==field.id } }
    if(values.isEmpty()) return null
    return when(field.type) {
        "text" -> values.size.toDouble()
        "yesNo" -> values.count { it.value=="true" }.toDouble()
        "single","multi" -> values.count { option.isEmpty() || option in it.choices }.toDouble()
        "time" -> {
            // A time of day is circular. The average of 23:45 and 00:15 is midnight.
            val angles=values.map { LocalTime.parse(it.value).toSecondOfDay()*PI/43200 }
            val angle=atan2(angles.sumOf {sin(it)},angles.sumOf {cos(it)})
            ((angle+PI*2)%(PI*2))*720/PI
        }
        "scale" -> values.map {it.value.toDouble()}.average()
        else -> values.sumOf {it.value.toDoubleOrNull() ?: 0.0}
    }
}

internal fun DrawScope.hatch(color:Color) {
    clipRect {
        var x=-size.height
        while(x<size.width) {
            drawLine(color,Offset(x,size.height),Offset(x+size.height,0f),1.5.dp.toPx())
            x+=6.dp.toPx()
        }
    }
}

private data class Bar(val date:LocalDate,val value:Double?,val excused:Boolean)

@Composable internal fun HistoryChart(model:Planner,t:Tracker,entries:List<TrackEntry>,excuses:List<Excuse>,
    /** Called with the date of a bar, or the first of its month. */ open:(LocalDate,Boolean)->Unit) {
    val today=model.now.toLocalDate()
    var span by rememberSaveable(t.id) { mutableStateOf("Week") }
    var shift by rememberSaveable(t.id) { mutableIntStateOf(0) }
    var fieldId by rememberSaveable(t.id) {
        mutableStateOf(if(t.goal!=null) t.goal?.fieldId else t.fields.firstOrNull {
            !it.hidden && it.type in listOf("number","count","scale","derived","duration")
        }?.id)
    }
    var option by rememberSaveable(t.id) { mutableStateOf("") }
    val field=t.field(fieldId)
    val year=span=="Year"
    val month=span=="Month"
    val start=when {
        year -> today.withDayOfYear(1).plusYears(shift.toLong())
        month -> today.withDayOfMonth(1).plusMonths(shift.toLong())
        else -> today.beginningOfWeek(model).plusWeeks(shift.toLong())
    }
    val end=when {
        year -> start.plusYears(1).minusDays(1)
        month -> start.plusMonths(1).minusDays(1)
        else -> start.plusDays(6)
    }
    val title=when {
        year -> start.year.toString()
        month -> start.label("MMMM yyyy")
        else -> start.label("d MMM")+" – "+end.label("d MMM yyyy")
    }
    var focus by rememberSaveable(start,span,fieldId,option) { mutableIntStateOf(-1) }
    val goal=t.goal?.takeIf { it.fieldId==field?.id && it.period==if(year) "month" else "day" }?.target
    fun format(value:Double) = when(field?.type) {
        "time" -> model.clock(LocalTime.ofSecondOfDay((value.roundToLong()%1440)*60).toString())
        null -> value.short()
        else -> field.pretty(value)
    }
    val bars=remember(entries,excuses,span,start,field,option) {
        val first=start.toString()
        val last=end.toString()
        val length=if(year) 7 else 10
        val groups=entries.filter {it.day in first..last}.groupBy {it.day.take(length)}
        List(if(year) 12 else if(month) start.lengthOfMonth() else 7) { index ->
            val date=if(year) start.plusMonths(index.toLong()) else start.plusDays(index.toLong())
            val key=date.toString()
            val until=if(year) date.withDayOfMonth(date.lengthOfMonth()).toString() else key
            Bar(date,chartTotal(groups[key.take(length)].orEmpty(),field,option),
                excuses.any { it.start<=until && key<=it.end })
        }
    }
    TrackBox {
        Column(Modifier.padding(horizontal=14.dp,vertical=10.dp)) {
            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                for(choice in listOf("Week","Month","Year")) TrackChip(choice,choice==span) {span=choice;shift=0}
            }
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(title,Modifier.weight(1f).clickable {shift=0},style=fonts.titleMedium)
                IconButton({shift--}) { Icon(Icons.Rounded.ChevronLeft,"Previous $span",Modifier.iconSize()) }
                IconButton({shift++},enabled=shift<0) { Icon(Icons.Rounded.ChevronRight,"Next $span",Modifier.iconSize()) }
            }
            if(t.starterKind=="medication") {
                val adherence by produceState<List<Int>?>(null,t,entries,start to end) {
                    value=null
                    value=withContext(Dispatchers.IO) {
                        codec.decodeFromString<List<Int>>(model.store.adherence(t.id,start.toString(),end.toString()))
                    }
                }
                adherence?.let { Text("Adherence · ${it[0]} of ${it[1]} scheduled doses",style=fonts.titleSmall) }
            }
            var menu by remember { mutableStateOf(false) }
            Box {
                TextButton({menu=true}) {
                    Text(field?.name ?: "Entries")
                    Icon(Icons.Rounded.ArrowDropDown,"Choose chart field",Modifier.iconSize())
                }
                DropdownMenu(menu,{menu=false}) {
                    DropdownMenuItem({Text("Entries")},{fieldId=null;option="";menu=false})
                    t.fields.forEach { f ->
                        DropdownMenuItem({ Text(f.name+if(f.hidden) " (hidden)" else "") },{fieldId=f.id;option="";menu=false})
                    }
                }
            }
            if(field!=null && field.options.isNotEmpty()) {
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    TrackChip("All",option=="") {option=""}
                    field.options.forEach { item -> TrackChip(item.name,option==item.id) {option=item.id} }
                }
            }
            val tint=trackerColor(t.color)
            val muted=palette.secondary
            val axis=palette.outlineVariant
            val line=field?.type=="scale" || field?.type=="number" && t.goal?.fieldId!=field.id
            val low=min(0.0,bars.minOf {it.value ?: 0.0})
            val high=max(goal ?: 0.0,bars.maxOf {it.value ?: 0.0}).let { if(it==low) it+1 else it }
            val values=bars.map { b ->
                b.date.label(if(year) "MMMM yyyy" else "d MMM")+" · "+(b.value?.let {format(it)} ?: "No entry")+
                    if(b.excused) " · Excused" else ""
            }
            Row(Modifier.fillMaxWidth()) {
                bars.forEachIndexed { index,b ->
                    Column(Modifier.weight(1f).semantics(mergeDescendants=true) {
                        contentDescription=values[index]; selected=focus==index
                    }.clickable(onClickLabel=if(year) "Show this month" else "Open entries") {focus=index;if(b.date<=today) open(b.date,year)},horizontalAlignment=Alignment.CenterHorizontally) {
                        Canvas(Modifier.fillMaxWidth().height(132.dp).padding(top=8.dp)) {
                            val inset=if(line) 4.dp.toPx() else 0f
                            fun y(amount:Double) = inset+(size.height-2*inset)*((high-amount)/(high-low)).toFloat()
                            if(b.excused) hatch(muted.copy(alpha=.18f))
                            val base=y(0.0)
                            val amount=b.value
                            if(amount!=null) {
                                val top=y(amount)
                                val color=when {
                                    focus==index -> tint
                                    focus>=0 -> tint.copy(alpha=.4f)
                                    goal!=null && amount<goal -> tint.copy(alpha=.55f)
                                    else -> tint
                                }
                                if(line) {
                                    val point=Offset(size.width/2,top)
                                    // Join at the column boundary. Missing observations leave a gap.
                                    for(step in listOf(-1,1)) {
                                        val adjacent=bars.getOrNull(index+step)?.value ?: continue
                                        val edge=Offset(if(step<0) 0f else size.width,(top+y(adjacent))/2)
                                        drawLine(tint,point,edge,2.dp.toPx())
                                    }
                                    drawCircle(color,if(focus==index) 4.dp.toPx() else 3.dp.toPx(),point)
                                } else drawRoundRect(color,Offset(size.width*.14f,min(base,top)),
                                    Size(size.width*.72f,max(1.5.dp.toPx(),abs(base-top))),CornerRadius(2.dp.toPx()))
                            }
                            drawLine(axis,Offset(0f,base),Offset(size.width,base),1.dp.toPx())
                            if(goal!=null) drawLine(muted,Offset(0f,y(goal)),Offset(size.width,y(goal)),1.dp.toPx(),
                                pathEffect=PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(),3.dp.toPx())))
                        }
                        if(!month) Text(b.date.label(if(year) "MMMMM" else "EEEEE"),textAlign=TextAlign.Center,
                            color=muted,style=fonts.labelSmall,maxLines=1)
                    }
                }
            }
            if(month) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                for(d in listOf(1,8,15,22,end.dayOfMonth)) Hint(d.toString())
            }
            val kind=when(field?.type) {
                "time","scale" -> "Average"
                "yesNo" -> if(field.role=="medicationTaken") "Taken" else "Yes responses"
                "text" -> "Entries with text"
                "single","multi" -> "Selections"
                else -> "Total"
            }
            Spacer(Modifier.height(10.dp))
            Hint(values.getOrNull(focus) ?: listOfNotNull(kind,goal?.let { "Goal "+format(it) },
                if(bars.any {it.excused}) "Striped days are excused" else null).joinToString(" · "))
        }
    }
}
