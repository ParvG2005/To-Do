@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.parvg.daylight.track

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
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
import com.parvg.daylight.keepPhrases
import com.parvg.daylight.R
import daylight.core.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.serialization.encodeToString
import java.text.NumberFormat
import java.time.temporal.WeekFields

internal val palette @Composable get() = MaterialTheme.colorScheme
internal val fonts @Composable get() = MaterialTheme.typography
internal val panelShape = RoundedCornerShape(12.dp)
internal val dark @Composable get() = palette.background.luminance() < .4
internal val Tracker.active get() = deletedAt == null && !archived
internal val Tracker.locked get() = isPrivate && fields.isEmpty()
internal val TrackData.activeItems get() = trackers.filter { it.active }
/**
 * One tap logs one unit. A count goal of 100 or more (8,000 steps) makes "+1" meaningless,
 * so those trackers open the log sheet instead.
 */
internal val Tracker.quickIncrement get() = quickField != null &&
    !(quickField?.type == "count" && (goal?.target ?: 0.0) >= 100)

/** A day in the Track tab's week row: nothing logged, excused, logged without a met daily goal, or goal met. */
internal enum class WeekDot { None, Excused, Logged, Met }

/** The shared per-day status (TrackProgress.week): met follows the streak's goal rules and is null without a daily goal. */
internal fun TrackDay.dot():WeekDot = when {
    met == true -> WeekDot.Met
    logged -> WeekDot.Logged
    excused -> WeekDot.Excused
    else -> WeekDot.None
}

/**
 * Fallback for progress without week data: a daily goal is judged from that day's logs; any other
 * logged day (no goal, or a weekly or monthly goal) is only "logged", as in the shared rules.
 */
internal fun Tracker.weekDot(logs:List<TrackEntry>):WeekDot {
    if (logs.isEmpty()) return WeekDot.None
    val g = goal?.takeIf { it.period == "day" } ?: return WeekDot.Logged
    val amount = g.fieldId?.let { id -> logs.sumOf { it.value(id)?.toDoubleOrNull() ?: 0.0 } } ?: logs.size.toDouble()
    return if (if (g.atMost) amount <= g.target else amount >= g.target) WeekDot.Met else WeekDot.Logged
}

/** Seven dots from the first weekday: the shared week when present, else computed from local entries. */
internal fun Tracker.weekDots(p:TrackProgress,start:java.time.LocalDate,byDay:Map<String,List<TrackEntry>>):List<WeekDot> =
    if (p.week.size == 7) p.week.map { it.dot() }
    else List(7) { i -> weekDot(byDay[start.plusDays(i.toLong()).toString()].orEmpty()) }

internal fun TrackData.stats(id:String) = progress.firstOrNull { it.trackerId == id } ?: TrackProgress(id)
internal fun Tracker.field(id:String?) = fields.firstOrNull { it.id == id }
internal fun Planner.weekStart() = state.settings.firstWeekday.takeIf { it in 1..7 }?.let {
    DayOfWeek.of(if (it == 1) 7 else it - 1)
} ?: WeekFields.of(Locale.getDefault()).firstDayOfWeek
internal fun LocalDate.beginningOfWeek(model:Planner) = minusDays(((dayOfWeek.value - model.weekStart().value + 7) % 7).toLong())
internal fun LocalDate.label(pattern:String = "d MMM yyyy") = format(DateTimeFormatter.ofPattern(pattern))
internal fun Planner.clock(value:String)=time(value)
internal fun Double.short(decimals:Int = 1) = NumberFormat.getNumberInstance().apply {
    maximumFractionDigits = decimals
    isGroupingUsed = false
}.format(this)
internal fun Double.duration():String {
    val minutes = toInt()
    return listOfNotNull(if (minutes >= 60) "${minutes / 60}h" else null,
        if (minutes % 60 > 0 || minutes == 0) "${minutes % 60}m" else null).joinToString(" ")
}
internal fun TrackField.shown(amount:Double) = TrackMath.convert(amount,unit,displayUnit)
internal fun TrackField.pretty(amount:Double) = if (unit == "min") amount.duration()
    else (shown(amount).short(if (displayUnit == "ml") 0 else 1) + " " +
        (if (displayUnit == "glasses" && shown(amount) == 1.0) "glass" else displayUnit)).trim()
internal fun Tracker.amount(amount:Double) = field(goal?.fieldId)?.pretty(amount) ?: amount.short()
internal fun Tracker.ratio(p:TrackProgress):String {
    val goal = goal ?: return "${p.todayCount} today"
    val f = field(goal.fieldId)
    return if (f?.unit == "min") "${p.total.duration()} / ${goal.target.duration()}"
        else "${f?.shown(p.total)?.short() ?: p.total.short()} of ${amount(goal.target)}"
}
internal fun Tracker.summary(model:Planner,values:List<TrackValue>):String = fields.mapNotNull { field ->
    val v = values.firstOrNull { it.fieldId == field.id } ?: return@mapNotNull null
    when (field.type) {
        "time" -> model.clock(v.value)
        "yesNo" -> if (field.role == "medicationTaken") { if (v.value == "true") "Taken" else "Skipped" }
                    else "${field.name} " + if (v.value == "true") "Yes" else "No"
        "multi","single" -> v.choices.mapNotNull { id -> field.options.find { it.id == id }?.name }.joinToString()
        "scale" -> "${field.name} ${v.value}/5"
        "text" -> v.value
        // A unitless count reads as label and value ("Problems 1"), as on iOS, so a single entry
        // never shows a plural noun ("1 Problems") and no English plural rules are guessed.
        else -> v.value.toDoubleOrNull()?.let { (if (field.unit.isEmpty()) "${field.name} " else "") + field.pretty(it) }
    }
}.joinToString(" · ").keepPhrases()

internal val tokens = linkedMapOf(
    "blue" to (0xFF2740E8 to 0xFF8C9BFF), "moss" to (0xFF2A7353 to 0xFF6BC69B),
    "purple" to (0xFF7A4FB5 to 0xFFC3A2F2), "rose" to (0xFFB0577F to 0xFFE7A3C2),
    "teal" to (0xFF1F7A86 to 0xFF6CC7D3), "slate" to (0xFF4F5868 to 0xFFA4ADBD),
    "olive" to (0xFF6E7A2A to 0xFFB9C66A))
@Composable internal fun trackerColor(value:String):Color {
    val pair = tokens[value] ?: tokens.getValue("blue")
    return Color(if (dark) pair.second else pair.first)
}
internal val glyphs: Map<String,ImageVector> = with(Icons.Rounded) { linkedMapOf(
    "paintpalette" to Palette, "figure.run" to FitnessCenter, "drop" to WaterDrop, "fork.knife" to Restaurant,
    "waterbottle" to LocalDrink, "bed.double" to Bedtime, "face.smiling" to Mood, "pills" to Medication,
    "scalemass" to MonitorWeight, "book" to Icons.AutoMirrored.Rounded.MenuBook, "brain.head.profile" to SelfImprovement,
    "creditcard" to Payments, "square.grid.2x2" to GridView, "lock" to Lock, "music.note" to MusicNote,
    "sun.max" to WbSunny, "clock" to Schedule, "heart" to FavoriteBorder, "leaf" to Eco
) }
internal val Tracker.glyph get() = glyphs[icon] ?: Icons.Rounded.GridView

@Composable internal inline fun <reified T:Any> draft(key:String, crossinline initial:()->T): MutableState<T> =
    rememberSaveable(key, stateSaver = Saver<T,String>(
        save = { codec.encodeToString(it) }, restore = { codec.decodeFromString<T>(it) }
    )) { mutableStateOf(initial()) }

@Composable internal fun TrackBox(modifier:Modifier=Modifier, content:@Composable ColumnScope.()->Unit) {
    Surface(modifier.fillMaxWidth(),shape=panelShape, color=palette.surface,contentColor=palette.onSurface,
        border=BorderStroke(1.dp,palette.outlineVariant)) { Column(content=content) }
}
@Composable internal fun TrackSection(title:String) {
    Text(title.uppercase(),style=fonts.labelMedium,color=palette.secondary, modifier=Modifier.padding(top=8.dp))
}
@Composable internal fun Hint(text:String, modifier:Modifier=Modifier) {
    Text(text.keepPhrases(),modifier,color=palette.secondary,style=fonts.bodySmall)
}
@Composable internal fun TrackLine(title:String, note:String?=null, modifier:Modifier=Modifier, trailing:@Composable ()->Unit={}) {
    Row(modifier.fillMaxWidth().heightIn(min=52.dp).padding(horizontal=14.dp,vertical=6.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title.keepPhrases(),style=fonts.titleMedium)
            note?.let { Hint(it) }
        }
        trailing()
    }
}
@Composable internal fun TrackSwitch(label:String, checked:Boolean, enabled:Boolean=true, change:(Boolean)->Unit) {
    TrackLine(label) { Switch(checked,change,enabled=enabled) }
}
@Composable internal fun TrackInput(label:String,value:String,modifier:Modifier=Modifier,number:Boolean=false,
    multiline:Boolean=false,onChange:(String)->Unit) {
    OutlinedTextField(value,onChange,modifier.fillMaxWidth(),label={Text(label)},singleLine=!multiline,
        shape=panelShape,keyboardOptions=KeyboardOptions(keyboardType=if(number) KeyboardType.Decimal else KeyboardType.Text))
}
@Composable internal fun TrackChip(label:String, selected:Boolean, onClick:()->Unit) {
    FilterChip(selected,onClick,label={ Text(label) },shape=CircleShape,
        colors=FilterChipDefaults.filterChipColors(containerColor=palette.surfaceVariant,selectedContainerColor=palette.primaryContainer,
            selectedLabelColor=palette.primary),border=null)
}
@Composable internal fun TrackAction(label:String, enabled:Boolean=true, action:()->Unit) {
    Button(action,Modifier.fillMaxWidth().heightIn(min=48.dp),enabled=enabled,shape=panelShape,
        colors=ButtonDefaults.buttonColors(containerColor=Color(if(dark) 0xFF3D55F0 else 0xFF2740E8),contentColor=Color.White)) { Text(label) }
}
@Composable internal fun ConfirmDelete(title:String,message:String,onClose:()->Unit,action:()->Unit) {
    AlertDialog(onDismissRequest=onClose,title={Text(title)},text={Text(message)},
        confirmButton={ TextButton({ onClose(); action() }) { Text(stringResource(R.string.track_delete), color=palette.error) } },
        dismissButton={ TextButton(onClose) { Text(stringResource(R.string.track_cancel)) } })
}

@Composable internal fun ProgressRing(t:Tracker,p:TrackProgress,size:Int=46,withCount:Boolean=true) {
    val target = t.goal?.target ?: return
    val base = palette.outlineVariant
    val accent = trackerColor(t.color)
    val fraction by androidx.compose.animation.core.animateFloatAsState(
        if (target <= 0) 0f else (p.total / target).toFloat().coerceIn(0f,1f),label="Tracker progress")
    val label = t.ratio(p)
    Box(Modifier.size(size.dp).semantics { contentDescription = label },contentAlignment=Alignment.Center) {
        Canvas(Modifier.fillMaxSize().padding(2.dp)) {
            val width = if (withCount) 3.5.dp.toPx() else 2.dp.toPx()
            drawCircle(base,style=Stroke(width))
            if (fraction > 0) drawArc(accent,-90f,fraction*360,false,style=Stroke(width,cap=StrokeCap.Round))
        }
        if (withCount && p.met) Icon(Icons.Rounded.Check,null,tint=accent,modifier=Modifier.size(18.dp))
        else if (withCount && target < 100 && p.total < 100 && LocalDensity.current.fontScale <= 1.3f) {
            Text("${p.total.short()}/${target.short()}",style=fonts.labelSmall,textAlign=TextAlign.Center,maxLines=1)
        }
    }
}
@Composable internal fun TrackDate(day:LocalDate,label:String?=null,onChoose:(LocalDate)->Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton({ open=true }) {
        Icon(Icons.Rounded.CalendarToday,null,Modifier.size(17.dp))
        Spacer(Modifier.width(6.dp))
        Text(listOfNotNull(label,day.label("EEE d MMM yyyy")).joinToString(" · ").keepPhrases())
    }
    if (open) {
        val picker = rememberDatePickerState(initialSelectedDateMillis=day.toEpochDay()*86400000)
        DatePickerDialog(onDismissRequest={ open=false },confirmButton={
            TextButton({ picker.selectedDateMillis?.let { onChoose(LocalDate.ofEpochDay(it/86400000)) }; open=false }) { Text("OK") }
        },dismissButton={ TextButton({open=false}) { Text(stringResource(R.string.track_cancel)) } }) {
            DatePicker(picker)
        }
    }
}
@Composable internal fun TrackTime(model:Planner,value:String,onChoose:(String)->Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton({ open=true }) { Text(model.clock(value)) }
    if (open) {
        val time = LocalTime.parse(value)
        val picker = rememberTimePickerState(initialHour=time.hour,initialMinute=time.minute,
            is24Hour=model.state.settings.timeFormat.let { it=="24" || (it=="system" && android.text.format.DateFormat.is24HourFormat(androidx.compose.ui.platform.LocalContext.current)) })
        AlertDialog(onDismissRequest={open=false},title={Text(stringResource(R.string.track_choose_time))},
            text={ Column(Modifier.verticalScroll(rememberScrollState())) { TimePicker(picker) } },
            confirmButton={ TextButton({onChoose(LocalTime.of(picker.hour,picker.minute).toString());open=false}) { Text("OK") } },
            dismissButton={TextButton({open=false}) { Text(stringResource(R.string.track_cancel)) }})
    }
}
