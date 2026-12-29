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
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import daylight.core.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity

val colors: ColorScheme @Composable get() = MaterialTheme.colorScheme
val type: Typography @Composable get() = MaterialTheme.typography
val fillBlue: Color @Composable get() = if(colors.background == Color(0xff141518)) Color(0xff3d55f0) else colors.primary
val plum: Color @Composable get() = if(colors.background == Color(0xff141518)) Color(0xffc3a2f2) else Color(0xff7a4fb5)
private val RADIUS = 12.dp
val shape = RoundedCornerShape(RADIUS)

private fun family(id:Int) = FontFamily(*listOf(400,500,600,700).map { weight ->
    Font(id, FontWeight(weight), variationSettings=FontVariation.Settings(FontVariation.weight(weight)))
}.toTypedArray())
private val heading = family(R.font.bricolage)
private val body = family(R.font.atkinson)
/** [figures] keep one width, so times and counts line up. Screen and tracker names do not need it. */
private fun style(size:Int,line:Int,bold:Boolean=false,title:Boolean=false,space:Float=0f,figures:Boolean=!title) = TextStyle(
    fontFamily=if(title) heading else body,fontWeight=if(bold) FontWeight.SemiBold else FontWeight.Normal,
    fontSize=size.sp,lineHeight=line.sp,letterSpacing=space.em,fontFeatureSettings=if(figures) "tnum" else null)
private val fonts = Typography(
    headlineLarge=style(32,38,true,true,-.02f), headlineMedium=style(24,30,true,true,-.015f),headlineSmall=style(20,26,true,true,-.01f,figures=true),
    displayLarge=style(57,64), // the digits of the time picker
    titleLarge=style(18,24,true),titleMedium=style(16,22,true),titleSmall=style(14,20,true),
    bodyLarge=style(16,24),bodyMedium=style(15,22),bodySmall=style(13,18),
    labelLarge=style(14,18,true),labelMedium=style(12,16,true,space=.04f),labelSmall=style(11,14,true))

@Composable fun DaylightTheme(appearance:String="system",content:@Composable ()->Unit) {
    val dark=appearance=="dark" || (appearance!="light" && isSystemInDarkTheme())
    fun tone(light:Long,night:Long)=Color(if(dark) night else light)
    val paper=tone(0xfff5f3ee,0xff141518)
    val card=tone(0xffffffff,0xff1d1e22)
    val tray=tone(0xffece9e2,0xff26272c)
    val ink=tone(0xff16181d,0xffedebe6)
    val muted=tone(0xff5b606b,0xffa4a7af)
    val line=tone(0xffdad6cd,0xff33353b)
    val blue=tone(0xff2740e8,0xff8c9bff)
    val scheme=(if(dark) darkColorScheme() else lightColorScheme()).copy(
        background=paper,onBackground=ink,surface=card,onSurface=ink,surfaceTint=Color.Transparent,
        surfaceVariant=tray,onSurfaceVariant=muted,surfaceContainer=card,surfaceContainerHigh=card,surfaceContainerHighest=tray,
        surfaceContainerLow=paper,surfaceContainerLowest=paper,primary=blue,onPrimary=if(dark) Color.Black else Color.White,
        primaryContainer=tone(0xffe6e9fd,0xff23284a),onPrimaryContainer=blue,secondary=muted,onSecondary=card,
        secondaryContainer=tone(0xffe6e9fd,0xff23284a),onSecondaryContainer=blue,tertiary=tone(0xff2a7353,0xff6bc69b),
        tertiaryContainer=tone(0xffe2f0e8,0xff1d3329),error=tone(0xffbd2d27,0xffff8a80),errorContainer=tone(0xfffbe6e4,0xff3a1f1e),
        outline=muted,outlineVariant=line)
    MaterialTheme(colorScheme=scheme,typography=fonts) { CompositionLocalProvider(LocalContentColor provides ink,content=content) }
}

/** With [profile] this is the header of a main screen, and the avatar stands at its end. */
@Composable fun Header(title:String, back:(()->Unit)?=null, subtitle:String?=null, profile:Planner?=null, greeting:String?=null, actions:@Composable RowScope.()->Unit={}) {
    if(profile!=null) return TitleBar(profile,Modifier.padding(start=20.dp,end=8.dp,top=10.dp,bottom=10.dp),actions=actions) {
        Text(title,style=type.headlineMedium)
        for(line in listOfNotNull(greeting,subtitle)) Text(line,Modifier.spoken(line),style=type.bodySmall,color=colors.secondary)
    }
    Row(Modifier.fillMaxWidth().padding(start=if(back==null)20.dp else 6.dp,end=8.dp,top=10.dp,bottom=10.dp),verticalAlignment=Alignment.CenterVertically) {
        if(back!=null) Action(Icons.Rounded.ArrowBack,"Back",back)
        Column(Modifier.weight(1f)) {
            Text(title,style=type.headlineMedium)
            if(subtitle!=null) Text(subtitle,Modifier.spoken(subtitle),style=type.bodySmall,color=colors.secondary)
        }
        actions()
    }
}
@Composable fun Action(icon:ImageVector,description:String,onClick:()->Unit) {
    IconButton(onClick=onClick) { Icon(icon,description,Modifier.iconSize(),tint=colors.secondary) }
}
@Composable fun Menu(label:String="More",options:List<Pair<String,()->Unit>>) {
    var show by remember { mutableStateOf(false) }
    Box {
        Action(Icons.Rounded.MoreVert,label){show=true}
        DropdownMenu(show,{show=false},containerColor=colors.surface) {
            options.forEach { (text,invoke) -> DropdownMenuItem({Text(text)},onClick={show=false;invoke()}) }
        }
    }
}
/** The one style for a heading inside a screen. Write the text in sentence case; names typed by the user stay as they are. */
@Composable fun SectionLabel(title:String,modifier:Modifier=Modifier) =
    Text(title,modifier.semantics{heading()},style=type.labelLarge,color=colors.secondary)
@Composable fun Section(title:String, trailing:String?=null) {
    // Read as one heading, with its count.
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants=true){}.padding(vertical=if(LocalCompact.current)6.dp else 10.dp),verticalAlignment=Alignment.CenterVertically) {
        SectionLabel(title,Modifier.weight(1f))
        if(trailing!=null) Text(trailing,style=type.labelLarge,color=colors.secondary)
    }
}
@Composable fun Panel(modifier:Modifier=Modifier, recessed:Boolean=false,content:@Composable ColumnScope.()->Unit) {
    Column(modifier.fillMaxWidth().clip(shape).background(if(recessed) colors.surfaceVariant else colors.surface)
        .border(1.dp,colors.outlineVariant,shape),content=content)
}
@Composable fun Line(title:String,value:String?=null,icon:ImageVector?=null,alert:Boolean=false,onClick:()->Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick=onClick).heightIn(min=if(LocalCompact.current)48.dp else 52.dp).padding(horizontal=14.dp,vertical=if(LocalCompact.current)4.dp else 10.dp),
        horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically) {
        if(icon!=null) Icon(icon,null,Modifier.iconSize(20.dp),tint=colors.secondary)
        Text(title,Modifier.weight(1f),style=type.bodyLarge,color=if(alert)colors.error else colors.onSurface)
        if(!value.isNullOrEmpty()) Text(value,Modifier.widthIn(max=156.dp).spoken(value),style=type.bodySmall,color=colors.secondary)
        Icon(Icons.Rounded.ChevronRight,null,Modifier.iconSize(18.dp),tint=colors.secondary)
    }
}
@Composable fun Primary(title:String,enabled:Boolean=true,action:()->Unit) {
    Button(onClick=action,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp),shape=shape,
        colors=ButtonDefaults.buttonColors(containerColor=fillBlue,contentColor=Color.White)){Text(title)}
}
@Composable fun Chip(title:String,active:Boolean=false,onClick:()->Unit) {
    Box(Modifier.heightIn(min=48.dp).clip(CircleShape).clickable(onClick=onClick),contentAlignment=Alignment.Center) {
        Text(title,Modifier.spoken(title).background(if(active)colors.primaryContainer else colors.surfaceVariant,CircleShape).padding(horizontal=14.dp,vertical=8.dp),
            style=type.labelLarge,color=if(active)colors.primary else colors.onSurface)
    }
}
@Composable fun Strip(content:@Composable RowScope.()->Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically,content=content)
}
@Composable fun Empty(title:String,message:String,button:String,action:()->Unit) {
    Column(Modifier.fillMaxWidth().padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(14.dp)){
        Icon(Icons.Rounded.WbTwilight,null,Modifier.background(colors.primaryContainer,CircleShape).padding(18.dp).size(32.dp),tint=colors.primary)
        Text(title,style=type.headlineSmall)
        Text(message,style=type.bodyMedium,color=colors.secondary,textAlign=TextAlign.Center)
        Primary(button,action=action)
    }
}
/** Asks for one name. The field is ready to type in, after the name there is. */
@Composable fun Prompt(title:String,initial:String="",submit:String="Save",label:String="Name",close:()->Unit,action:(String)->Unit) {
    var text by rememberSaveable(stateSaver=TextFieldValue.Saver) { mutableStateOf(TextFieldValue(initial,TextRange(initial.length))) }
    val focus=remember { FocusRequester() }
    AlertDialog(onDismissRequest=close,title={Text(title)},text={
        LaunchedEffect(Unit) { focus.requestFocus() }
        OutlinedTextField(text,{text=it},Modifier.focusRequester(focus),label={Text(label)},singleLine=true)
    },
        confirmButton={TextButton({action(text.text.trim());close()},enabled=text.text.isNotBlank()){Text(submit)}},
        dismissButton={TextButton(close){Text("Cancel")}})
}
/** How far a dragged row goes sideways to change its level. Its grip is about 44 dp from the edge of the screen, and
 * the last of those belong to the back gesture. */
internal val NEST = 20.dp
/** With [next] the ways out stand above the answer, one below the other, so the answer is never the first thing at hand. */
@Composable fun Ask(title:String,body:String,positive:String,negative:String="Cancel",close:()->Unit,other:Pair<String,()->Unit>?=null,next:Pair<String,()->Unit>?=null,action:()->Unit) {
    val ways=listOfNotNull(other,next)
    if(next!=null) return AlertDialog(onDismissRequest=close,title={Text(title)},text={Text(body)},confirmButton={
        Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.End){
            (ways+listOf(positive to action,negative to {})).forEach{(label,invoke)->TextButton({close();invoke()}){Text(label)}}
        }
    })
    AlertDialog(onDismissRequest=close,title={Text(title)},text={Text(body)},confirmButton={TextButton({close();action()}){Text(positive)}},
        dismissButton={
            ways.forEach{(label,invoke)->TextButton({close();invoke()}){Text(label)}}
            TextButton(close){Text(negative)}
        })
}
/** Opens and closes a group. Screen readers hear which it is now and what a tap does. */
internal fun Modifier.expander(open:Boolean,change:()->Unit)=
    clickable(onClickLabel=if(open)"Collapse" else "Expand",role=Role.Button,onClick=change)
        .semantics{stateDescription=if(open)"Expanded" else "Collapsed"}
/** Ticks and icons beside text grow with it, up to half as large again, which still fits a 48 dp target. */
@Composable internal fun Modifier.iconSize(size:Dp=24.dp)=size(size*LocalDensity.current.fontScale.coerceIn(1f,1.5f))
/** One row of a [Panel] whose rows load as they scroll into view: corners only at its ends, a divider between rows. */
@Composable internal fun PanelRow(index:Int,count:Int,content:@Composable ()->Unit) {
    val line=colors.outlineVariant
    val top=if(index==0)RADIUS else 0.dp
    val bottom=if(index==count-1)RADIUS else 0.dp
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(top,top,bottom,bottom)).background(colors.surface).drawWithContent {
        drawContent()
        // The panel's outline, drawn past the cut edges so that only the part of this row shows.
        val r=RADIUS.toPx();val w=1.dp.toPx();val up=if(index==0)0f else r*2;val down=if(index==count-1)0f else r*2
        drawRoundRect(line,Offset(w/2,w/2-up),Size(size.width-w,size.height-w+up+down),CornerRadius(r-w/2),Stroke(w))
    }) {
        if(index>0)HorizontalDivider(color=line)
        content()
    }
}
/** The mark on something that can be dragged. Quiet, so the name beside it stands out. */
@Composable internal fun Grip(description:String,size:Dp=20.dp)=
    Icon(Icons.Rounded.DragHandle,description,Modifier.iconSize(size),tint=colors.secondary.copy(alpha=.7f))

/** The one style for a length of time: "45m", "1h", "1h 10m". Screen readers get [inWords]. */
internal fun duration(minutes:Int):String=when {
    minutes<60->"${minutes}m"
    minutes%60==0->"${minutes/60}h"
    else->"${minutes/60}h ${minutes%60}m"
}
private val lengths=Regex("""\b(?:(\d+)h(?: (\d+)m)?|(\d+)m)\b""")
/** [text] with each length of time in full words: "1h 10m left" becomes "1 hour 10 minutes left". */
internal fun inWords(text:String)=lengths.replace(text){found->
    val (hours,rest,minutes)=found.destructured
    listOf(hours to "hour",rest+minutes to "minute").filter{it.first.isNotEmpty()}
        .joinToString(" "){(n,unit)->"$n $unit"+if(n=="1")"" else "s"}
}
/** Screen readers hear [said] where [text] is shown. */
internal fun Modifier.spoken(text:String,said:String=inWords(text))=
    if(said==text)this else semantics{contentDescription=said}
