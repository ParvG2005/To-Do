package com.parvg.daylight

import androidx.compose.runtime.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import daylight.core.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** A subtask while it is typed. [depth] 0 sits directly under the task, 1 under the one above it, and so on. */
@Serializable internal data class NewStep(val key:String,val title:String="",val depth:Int=0)

/**
 * Everything the creation sheet holds. It is also the draft, so changing the layout, closing the sheet and restarting
 * the app all keep it. Dates set by hand win over typed ones, and typed ones over the [day] the sheet was opened on.
 */
@Serializable internal data class NewTask(
    val title:String="",val listId:String?=null,val notes:String="",val tags:String="",val links:String="",
    val priority:String="none",val due:Deadline?=null,val work:WorkBlock?=null,val more:List<WorkBlock> = emptyList(),
    val rule:RepeatRule?=null,
    /** Null is the usual reminders from Settings, and an empty list is none. */
    val alerts:List<Alert>?=null,
    val waitsOn:List<String> = emptyList(),val holdsUp:List<String> = emptyList(),val tracker:TrackerChoice?=null,
    val steps:List<NewStep> = emptyList(),val preset:Preset?=null,
    // The day, and the hour if one was tapped, that the sheet was opened on.
    val day:String?=null,val hour:String?=null,val dropDay:Boolean=false,
    // Typed parts taken back with their ×.
    val dropDue:Boolean=false,val dropWork:Boolean=false,val dropRule:Boolean=false,
    /** The typed day is when to work on it, not when it is due. */
    val asWork:Boolean=false,
    /** The groups that are open. */
    val open:List<String> = emptyList()
) {
    /** Something the person would miss. A list or a day filled in for them is not. */
    val started get()=title.isNotBlank() || NewTask(notes=notes.trim(),tags=tags.trim(),links=links.trim(),priority=priority,due=due,work=work,
        more=more,rule=rule,alerts=alerts,waitsOn=waitsOn,holdsUp=holdsUp,tracker=tracker,steps=steps.filter{it.title.isNotBlank()},preset=preset)!=NewTask()

    val hashtags get()=hashTag.findAll(title).map{it.groupValues[1]}.toList()
    /** The title without its #tags: what is read for dates. */
    val input get()=title.replace(hashTag,"").trim()
    val allTags get()=(tags.split(',','\n').map{it.trim().removePrefix("#").trim()}.filter{it.isNotEmpty()}+hashtags).distinct()
    val allLinks get()=links.lines().map{it.trim()}.filter{it.isNotEmpty()}.distinct()

    fun typed(text:String)=copy(title=text,dropRule=false,dropDue=false,dropWork=false)
    fun withDue(value:Deadline?)=if(value==null)copy(due=null,dropDue=true) else copy(due=value)
    fun withWork(value:WorkBlock?)=if(value==null)copy(work=null,dropWork=true,dropDay=true) else copy(work=value)

    /** The dates, repeat and reminders that a save would use, with [p] read from the title. */
    fun read(p:ParsedCapture,today:String):Reading {
        // Text with only a time is read as today, or tomorrow once that time has passed. On a chosen day it means that day.
        val named=p.phrase?.contains(namesDay)==true
        fun there(date:String)=if(named)date else day?:date
        val typed=p.deadline?.let{if(it.time==null)it else it.copy(date=there(it.date),epochMillis=null)}
        val typedWork=p.block?.let{it.copy(date=there(it.date),epochMillis=null)}
            ?:typed?.takeIf{asWork}?.let{WorkBlock(date=it.date,time=it.time,zone=it.zone)}
        val opened=day?.takeIf{!dropDay && (hour!=null || typed?.date!=it)}?.let{WorkBlock(date=it,time=hour)}
        val due=due?:typed?.takeUnless{dropDue || asWork}?:preset?.deadline?.takeUnless{dropDue}
        val work=work?:typedWork?.takeUnless{dropWork}?:opened?:preset?.block?.takeUnless{dropWork}
        val rule=if(dropRule)null else rule?:p.repeatRule?:preset?.repeatRule
        val alerts=alerts?:p.alerts.ifEmpty{preset?.alerts.orEmpty()}.ifEmpty{null}
        // "Fri" or "today" is a day that can be either; "5 PM" on a chosen day already belongs to that day.
        val day=typed?.date?.takeIf{this.due==null && if(asWork)this.work==null && !dropWork else work==null && !dropDue}
        // "every Tue" begins on its first Tuesday, not on the day it was typed or the sheet was opened on.
        val anchor=listOfNotNull(due,work?.start()).minOfOrNull{it.date}
        if(rule!=null && rule==p.repeatRule && this.due==null && this.work==null && anchor!=null) {
            val begun=rule.copy(startDate=anchor)
            firstDate(begun)?.let{first->
                val days=ChronoUnit.DAYS.between(LocalDate.parse(anchor),LocalDate.parse(first))
                fun later(date:String)=LocalDate.parse(date).plusDays(days).toString()
                return Reading(p.title,due?.copy(date=later(due.date),epochMillis=null),work?.copy(date=later(work.date),epochMillis=null),begun.copy(startDate=first),alerts,day)
            }
        }
        return Reading(p.title,due,work,rule,alerts,day)
    }
    private fun firstDate(rule:RepeatRule):String? {
        val from=kotlinx.datetime.LocalDate.parse(rule.startDate)
        return Recurrence.expand("",rule,from,kotlinx.datetime.LocalDate.fromEpochDays(from.toEpochDays()+366),kotlinx.datetime.TimeZone.UTC).firstOrNull()?.start?.date
    }
    fun tree():List<DetailedTask> {
        val rows=steps.named()
        fun under(from:Int,depth:Int):Pair<List<DetailedTask>,Int> {
            val made=mutableListOf<DetailedTask>()
            var i=from
            while(i<rows.size && rows[i].depth>=depth) {
                val (inside,next)=under(i+1,rows[i].depth+1)
                made+=DetailedTask(rows[i].title.trim(),steps=inside)
                i=next
            }
            return made to i
        }
        return under(0,0).first
    }
}
private val hashTag=Regex("""(?<!\S)#([\p{L}\p{N}_-]+)""")
private val namesDay=Regex("""\b(?:today|tonight|\w*tomorrow|tmrw|tmr|in \d+|every|everyday|daily|(?:mon|tue|wed|thu|fri|sat|sun|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*)\b""",
    RegexOption.IGNORE_CASE)

/** What the title and the fields come to. [day] is a typed day that one tap turns from a deadline into work, or back. */
internal class Reading(val title:String,val due:Deadline?,val work:WorkBlock?,val rule:RepeatRule?,val alerts:List<Alert>?,val day:String?) {
    val anchor get()=when {work!=null->"block";due!=null->"deadline";rule!=null->"occurrence";else->null}
    /** A reminder follows the date it was set for. When that date is gone it follows the one there is, or none (null). */
    fun fit(alert:Alert):Alert? = when(alert.anchor) {
        "none"->alert
        "block"->if(work!=null)alert else anchor?.let{alert.copy(anchor=it)}
        "deadline"->if(due!=null)alert else anchor?.let{alert.copy(anchor=it)}
        else->if(rule!=null)alert else anchor?.let{alert.copy(anchor=it)}
    }
}

/** Moves the row [at] and everything under it one level in or out. */
internal fun List<NewStep>.nested(at:Int,by:Int):List<NewStep> {
    val last=branchEnd(at)
    return mapIndexed{i,step->if(i in at until last)step.copy(depth=step.depth+by) else step}
}
/** Where the rows under [at] end. */
/** Without the rows that have no name. What was under them moves up. */
internal fun List<NewStep>.named():List<NewStep> =
    indices.reversed().filter{this[it].title.isBlank()}.fold(this){rows,at->rows.nested(at,-1).filterIndexed{i,_->i!=at}}
internal fun List<NewStep>.branchEnd(at:Int)=(at+1..lastIndex).firstOrNull{this[it].depth<=this[at].depth}?:size
/** The nearest row above [at] on the same level, which can take it in. */
internal fun List<NewStep>.above(at:Int)=(at-1 downTo 0).firstOrNull{this[it].depth<=this[at].depth}?.takeIf{this[it].depth==this[at].depth}

/** Set while the form edits a step of a template. Its dates are days counted from [dayOne], it is linked to the
 * template's other [steps], and [mayLink] tells whether it can wait on one of them or, with false, hold it up. */
internal class StepScene(private val model:Planner,private val dayOne:LocalDate,val steps:()->List<Task>,val mayLink:(String,Boolean)->Boolean) {
    /** "Day 4, 6 PM", or "day 4" [within] a sentence. */
    fun named(value:Deadline,within:Boolean):String {
        val n=ChronoUnit.DAYS.between(dayOne,LocalDate.parse(value.date))+1
        val day=if(n>0)"day $n" else if(n==0L)"1 day before day 1" else "${1-n} days before day 1"
        return (if(within)day else day.replaceFirstChar{it.uppercase()})+value.time?.let{", "+model.time(it)}.orEmpty()
    }
}

/** One open creation sheet. It lives in the model, so turning or folding the device changes nothing in it. */
internal class Creation(private val model:Planner,val route:String,val parent:Task?,start:NewTask,
                        /** Whether this is the one draft. A step and a shared text are not. */
                        val keeps:Boolean,val scene:StepScene?=null) {
    /** How the form writes a date. */
    val named:(Deadline,Boolean)->String=scene?.let{it::named}?:model::due
    var task by mutableStateOf(start)
    /** The title with its cursor. */
    var field by mutableStateOf(titleAtEnd(start.title))
        private set
    var parsed by mutableStateOf(ParsedCapture(""))
    /** Whether every field shows, or only the few most used. */
    var allFields by mutableStateOf(model.showsAllFields)
    val reading get()=task.read(parsed,model.today.toString())
    private var kept=start
    val started get()=task.started
    private var added=false

    fun type(next:TextFieldValue) {
        if(next.text!=task.title)task=task.typed(next.text)
        field=next
    }
    fun type(text:String)=type(titleAtEnd(text))
    fun toggle(group:String){task=task.copy(open=if(group in task.open)task.open-group else task.open+group)}
    val isPrivate get()=listOfNotNull(task.listId,parent?.listId).any{model.folder(it)?.isPrivate!=false} ||
        (task.waitsOn+task.holdsUp).any{id->model.item(id)?.let{it.listId!=null && model.folder(it.listId)?.isPrivate!=false}!=false} ||
        task.tracker?.let{choice->model.state.tracking?.trackers?.find{it.id==choice.trackerId}?.isPrivate!=false}==true

    /** Writes the draft when it changed. */
    fun keep(){if(keeps && task!==kept){kept=task;if(started)model.keep(task) else model.forget()}}
    /** Saves the task as one change. With [another] the sheet stays for the next one in the same list, on the day that was chosen. */
    fun save(another:Boolean=false):Boolean {
        // Enter can report twice, and Add can be tapped twice, before the sheet is gone.
        if(added || task.input.isBlank())return false
        val read=task.read(codec.decodeFromString<ParsedCapture>(model.store.parseInList(task.input,task.listId)),model.today.toString())
        val alerts=read.alerts?.map{read.fit(it)?:run{model.error="Choose a date or repeat schedule for this alert.";return false}}
        val preset=task.preset
        val made=DetailedTask(title=read.title,listId=task.listId,parentId=parent?.id,notes=task.notes.trim(),links=task.allLinks,tags=task.allTags,
            priority=task.priority,deadline=read.due,blocks=listOfNotNull(read.work)+task.more,repeatRule=read.rule,alerts=alerts?.distinct(),
            waitsOn=task.waitsOn,holdsUp=task.holdsUp,tracker=task.tracker,steps=task.tree(),
            suggestionId=preset?.id,prerequisites=preset?.prerequisites.orEmpty())
        if(!model.create(made,if(another)"“${read.title}” added" else if(parent==null)"Task added" else "Step added"))return false
        if(keeps)model.forget()
        if(another) {
            // A day that was only typed belongs to that task, and so does one that came with a suggestion.
            val chosen=task.work?.date?.takeIf{preset==null}
            task=NewTask(listId=task.listId,day=chosen?:task.day?.takeUnless{task.dropDay},open=task.open)
            kept=task
            field=TextFieldValue()
            parsed=ParsedCapture("")
        } else {added=true;model.dismiss()}
        return true
    }
}
internal fun titleAtEnd(text:String)=TextFieldValue(text,TextRange(text.length))

private val draftText=Json{ignoreUnknownKeys=true;encodeDefaults=false}

/** The layout the person last chose for the creation sheet: every field until they choose fewer. */
internal var Planner.showsAllFields:Boolean
    get()=app.getSharedPreferences("creation",0).getBoolean("allFields",true)
    set(value)=app.getSharedPreferences("creation",0).edit().putBoolean("allFields",value).apply()

/** The sheet for [route]: the open one, the unfinished draft, or a new one with the open list and day filled in. */
internal fun Planner.creation(route:String):Creation {
    creating?.takeIf{it.route==route}?.let{return it}
    val kind=route.substringBefore('/')
    val parent=if(kind=="addStep")item(route.substringAfter('/')) else null
    val shared=sharedTitle.isNotBlank() || sharedLink.isNotBlank()
    val keeps=parent==null && !shared
    // The day in Plan, or the day and hour that were tapped.
    val day=when {
        kind=="captureDate"->selectedDate.toString()
        keeps && this.route=="plan"->openDay?.invoke()?.days?.singleOrNull()?.date
        else->null
    }
    val list=when {
        parent!=null->parent.listId
        this.route.startsWith("list/")->this.route.substringAfter('/')
        this.route=="lists"->openList
        else->null
    }?.takeIf{id->folder(id)?.let{!it.archived && (state.unlocked || !it.isPrivate)}==true}
    val draft=if(keeps)unfinished() else null
    var start=draft?:NewTask(title=sharedTitle,notes=sharedLink,listId=list)
    if(day!=null && (kind=="captureDate" || start.day==null))start=start.copy(day=day,hour=selectedTime.takeIf{kind=="captureDate"},dropDay=false)
    return Creation(this,route,parent,start,keeps).also{creating=it}
}

/** Saves [task] with everything under it as one change, which its message can undo. */
internal fun Planner.create(task:DetailedTask,message:String):Boolean =
    accept(store.createDetailed(codec.encodeToString(DetailedTask.serializer(),task)),message,added=true)
/** Sets or removes a deadline, for one date, the later ones or all of a repeat. */
internal fun Planner.setDeadline(change:DeadlineChange,message:String):Boolean =
    accept(store.setDeadline(codec.encodeToString(DeadlineChange.serializer(),change)),message)
/** The deadline of a task, or of one date of a repeat: [occurrenceId], or else its next open one. */
internal fun Planner.deadline(id:String,occurrenceId:String?=null):DeadlineState? =
    store.deadline(id,occurrenceId)?.let{codec.decodeFromString(DeadlineState.serializer(),it)}

/** Keeps [task] as the one unfinished task. One about something Private is only ever kept in memory, until the lock. */
internal fun Planner.keep(task:NewTask) {
    val reply=codec.parseToJsonElement(store.saveDraft(draftText.encodeToString(NewTask.serializer(),task))).jsonObject
    unsaved=task.takeIf{reply["saved"]?.jsonPrimitive?.booleanOrNull!=true}
}
internal fun Planner.forget(){unsaved=null;store.clearDraft()}
/** The unfinished task, without what was deleted since. */
internal fun Planner.unfinished():NewTask? {
    val task=unsaved?:store.draft()?.let{runCatching{draftText.decodeFromString(NewTask.serializer(),it)}.getOrNull()}?:return null
    return task.copy(listId=task.listId?.takeIf{id->lists.any{it.id==id}},waitsOn=task.waitsOn.filter{item(it)!=null},
        holdsUp=task.holdsUp.filter{item(it)!=null},
        tracker=task.tracker?.takeIf{choice->state.tracking?.trackers?.any{it.id==choice.trackerId && !it.archived && it.deletedAt==null}==true})
}
