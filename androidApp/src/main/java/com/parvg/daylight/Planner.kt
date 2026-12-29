package com.parvg.daylight

import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.parvg.daylight.alerts.DaylightAlerts
import com.parvg.daylight.alerts.FocusNotification
import com.parvg.daylight.alerts.runningFocus
import com.parvg.daylight.surfaces.SurfaceServices
import daylight.store.androidSnapshot
import daylight.store.androidPlan
import daylight.store.androidChanges
import daylight.store.androidFocus
import daylight.core.*
import daylight.store.openStore
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

class DaylightApp:Application() {
    override fun onCreate() {
        super.onCreate()
        DaylightAlerts.start(this)
    }
}

class Planner @JvmOverloads constructor(val app:Application, val store:daylight.store.DaylightStore=openStore(app)):AndroidViewModel(app) {
    internal val pro = ProPreview(app)
    internal val assistant = AssistantSession(this)
    var state by mutableStateOf(store.androidSnapshot())
        private set
    /** How the person arranged the app. Folds and density are this phone's, so [refresh] reads them again. */
    internal var prefs by mutableStateOf(store.preferences())
    /** The name and how it is shown. It is not part of the library, so [refresh] reads it again. */
    internal var profile by mutableStateOf(store.profileView())
        private set
    /** The name question is on screen. Only an ordinary open asks it. */
    internal var welcoming by mutableStateOf(false)
    /** Grows with every change that was read, also with those a snapshot has no part in, such as goals. */
    internal var revision by mutableIntStateOf(0)
        private set
    /** The Focus session of this phone. The library does not report it, so it is read again after everything that may move it. */
    internal var session by mutableStateOf(store.runningFocus())
        private set
    /** The task that waits for the length of its session. */
    internal var starting by mutableStateOf<FocusStart?>(null)
    internal fun readFocus(){ session=store.runningFocus() }
    /** The last answers of the calls that read the whole library. */
    internal val book=ProgressBook()
    /** What is folded away in each project and how far it was scrolled, for when it is opened again. */
    internal val projects=mutableMapOf<String,ProjectPlace>()
    // Belongs to this phone and has only ids, so neither the library nor a backup has it.
    internal val leftAt=app.getSharedPreferences("places",0)
    /** The tasks whose steps are folded away on every other page. */
    internal var folded by mutableStateOf(leftAt.getStringSet("folded",null).orEmpty().toSet())
        private set
    internal fun fold(id:String) {
        folded=if(id in folded)folded-id else folded+id
        leftAt.edit().putStringSet("folded",folded).apply()
    }
    /** Reads what a filter finds. It is called away from the main thread; tests put their own in its place. */
    internal var finder:(SearchFilter)->SearchResults=store::found
    // Tests set a fixed clock.
    internal var clock:()->ZonedDateTime={ZonedDateTime.now()}
    var now by mutableStateOf(ZonedDateTime.now())
    val today get()=now.toLocalDate()
    var secure by mutableStateOf(app.getSystemService(KeyguardManager::class.java).isDeviceSecure)
    var modal by mutableStateOf<String?>(null)
    // Null while no one is selecting.
    private var ticked by mutableStateOf<Set<String>?>(null)
    /** The ticked tasks. Setting it to none ends the selecting. */
    var selection:Set<String>
        get()=ticked.orEmpty()
        set(value){ticked=value.ifEmpty{null}}
    val selecting get()=ticked!=null
    /** Rows can be ticked from now on, and none is yet. */
    fun startSelecting(){ticked=emptySet()}
    fun tick(id:String){ticked=if(id in selection)selection-id else selection+id}
    /** The message at the bottom of the screen. Its Undo reverses only the change it reports. */
    var message by mutableStateOf<Notice?>(null)
        private set
    var notice:String?
        get()=message?.text
        set(value) { if(value==null){noticeJob?.cancel();message=null} else toast(value) }
    var error by mutableStateOf<String?>(null)
    var confirmation by mutableStateOf<Confirmation?>(null)
    // The activity owns the BiometricPrompt (built in onCreate). The action waiting on it lives here so it survives recreation.
    var authenticate:(()->Unit)?=null
    var pendingUnlock:(()->Unit)?=null
    var selectedTime:String?=null
    var selectedDate by mutableStateOf(today)
    var sharedTitle=""
    var sharedLink=""
    var sharedFile by mutableStateOf<Uri?>(null)
    var talking by mutableStateOf(false)
    var dictated by mutableStateOf<String?>(null)
    var listen:(()->Unit)?=null
    // What the open form holds; set by HoldDraft while the form is on screen.
    var draft:FormDraft?=null
    // The open creation sheet, and an unfinished task that must not be written down because it is about something Private.
    internal var creating:Creation?=null
    internal var unsaved:NewTask?=null
    // The template that is open in the editor, so turning or folding the device keeps its changes.
    internal var editing:TemplateDraft?=null
    val destinations=Channel<String>(Channel.UNLIMITED)
    var route by mutableStateOf("today")
    var lockAt:Long?=null
    var unlockJob:Job?=null
    var noticeJob:Job?=null
    var nextId by mutableStateOf<String?>(null)
    var lastId:String?=null
    // What Plan › Day and Lists have open, so a new task that is not in sight can offer "View".
    internal var openDay:(()->Plan)?=null
    internal var openList:String?=null
    val lists get()=state.lists.filter { it.deletedAt==null && !it.archived }
    val visible get()=activeLists.let { active->state.tasks.filter { it.deletedAt==null && (it.listId==null || it.listId in active) } }
    private val activeLists get()=lists.map { it.id }.toSet()
    private val taskIndex by derivedStateOf { state.tasks.associateBy { it.id } }
    fun item(id:String?)=taskIndex[id]?.takeIf { it.deletedAt==null }
    fun folder(id:String?)=state.lists.firstOrNull { it.id==id }
    fun children(id:String)=state.tasks.filter { it.parentId==id && it.deletedAt==null }.sortedBy { it.order }
    // The constructor already acquired a snapshot before the first onStart.
    private var firstStart=true
    fun foreground(){
        if(firstStart)firstStart=false else refresh()
    }
    private var refreshVersion=0L
    fun refresh(){
        refreshVersion++
        state=store.androidSnapshot()
        prefs=store.preferences()
        profile=store.profileView()
        readFocus()
        revision++
        val before=today
        now=clock()
        // Plan does not stay on a day that is over. A day ahead that was chosen stays.
        if(today!=before && (selectedDate==before || selectedDate<today))selectedDate=today
    }
    init {
        moveRoutines()
        viewModelScope.launch {
            // Widget and alarm writes also invalidate this store. A queued emission can
            // predate an edit just committed on the main thread, so read the latest
            // snapshot and discard it if another foreground edit won the race.
            store.androidChanges().conflate().collectLatest {
                val version=refreshVersion
                val latest=withContext(Dispatchers.IO){store.androidSnapshot()}
                if(version==refreshVersion && latest.unlocked==state.unlocked && latest!=state) {state=latest;readFocus();revision++}
            }
        }
        // The notification has buttons too, and the clock can change behind the app.
        viewModelScope.launch { FocusNotification.changes.collect { finished->if(finished!=null)focusFinished(finished) else if(clock().zone!=now.zone)refresh() else readFocus() } }
    }
    fun open(route:String){ selection=emptySet(); destinations.trySend(route) }
    fun back(){ if(modal!=null)dismiss() else open("back") }
    // One-shot Plan mode (0 Day, 1 Week, 2 Month) that PlanScreen consumes after an assistant navigation.
    var planMode by mutableStateOf<Int?>(null)
    /** Opens an assistant destination through the same channel the tabs and detail links use. Unknown or id-less targets are ignored. */
    fun openDestination(screen:String,id:String="",period:String="",date:String=""){
        val route=when(screen){
            "today","inbox","lists","track","plan","search","settings","trash","archive","templates","tags","memory"->screen
            "list","task","tracker"->if(id.isBlank())return else "$screen/$id"
            else->return
        }
        if(screen=="plan"){
            runCatching{java.time.LocalDate.parse(date)}.getOrNull()?.let{selectedDate=it}
            planMode=when(period){"day"->0;"week"->1;"month"->2;else->null}
        }
        // Re-opening the screen already showing would replace it, and the outgoing copy would take planMode.
        if(route!=this.route)open(route)
    }
    fun sheet(route:String){modal=route}
    fun dismiss(){
        if (modal == "assistant") assistant.clear()
        creating=null
        modal=null;sharedTitle="";sharedLink="";dictated=null;selectedTime=null
    }
    /** Shows [text], with Undo for [change] and View for the task [view] when they are given. */
    fun toast(text:String,change:Long?=null,view:String?=null,open:Pair<String,String>?=null) {
        noticeJob?.cancel()
        message=Notice(text,change,view,open)
        noticeJob=viewModelScope.launch { delay(noticeMillis(app));message=null }
    }
    // Changes that were made as one step, the last of them first.
    private var together=emptyList<Long>()
    /** Reverses exactly the change a message reported, with everything that was saved together with it. */
    fun undo(change:Long) {
        val reply=(if(together.firstOrNull()==change)together else listOf(change)).fold(null as JsonObject?){last,each->
            if(last?.ok==false)last else codec.parseToJsonElement(store.undoChange(each)).jsonObject
        }!!
        if(reply.ok) {saved();leaveIfGone()}
        toast(if(reply.ok)"Undone" else reply.problem)
    }
    /** The page of a task that is not there any more. */
    internal fun gone(route:String)=route.substringBefore('/') in setOf("task","project") && item(route.substringAfter('/'))==null
    // Undo can take away the very task that is open.
    private fun leaveIfGone(){ if(gone(route))open("back") }
    fun ask(title:String,message:String,button:String,other:Pair<String,()->Unit>?=null,next:Pair<String,()->Unit>?=null,action:()->Unit) {
        confirmation=Confirmation(title,message,button,other,action,next)
    }
    fun unlock(then:()->Unit={}) {
        if(!secure) {error=app.getString(R.string.no_lock);return}
        if(state.unlocked)then() else {
            pendingUnlock={store.setUnlocked(true);refresh();then()}
            authenticate?.invoke()
        }
    }
    fun unlockSucceeded(){ pendingUnlock?.also{pendingUnlock=null}?.invoke() }
    // True while unlocked Private content is on screen: a Private owner's screen, or any screen that lists everything.
    val showsPrivate:Boolean get() {
        if(!state.unlocked)return false
        val id=route.substringAfter('/',"")
        fun privateList(listId:String?)=listId!=null && folder(listId)?.isPrivate==true
        fun privateTracker(trackerId:String)=state.tracking?.trackers?.any{it.id==trackerId && it.isPrivate}==true
        if(modal==null) when(route.substringBefore('/')) {
            "lock" -> return true
            "focus" -> return privateList(item(session?.taskId)?.listId)
            "list" -> return privateList(id)
            "task","project" -> return privateList(item(id)?.listId)
            "tracker" -> return privateTracker(id)
        }
        return state.lists.any{it.isPrivate && it.deletedAt==null} || state.tracking?.trackers?.any{it.isPrivate && it.deletedAt==null}==true
    }
    fun lock() {
        if(!state.unlocked)return
        // A draft that has just become Private takes its saved copy with it.
        creating?.keep()
        // Judged before the snapshot hides Private items. Anything not certainly public closes.
        val keepSheet=modal?.let{!sheetIsPrivate(it)}==true
        val keepRoute=!routeIsPrivate(route)
        store.setUnlocked(false)
        book.clear();projects.clear()
        if(!keepSheet)dismiss()
        unsaved=null
        editing=editing?.takeIf{!it.isPrivate}
        confirmation=null;notice=null;starting=null
        selection=if(keepSheet)selection.filterNot(::taskIsPrivate).toSet() else emptySet()
        refresh()
        if(!keepRoute)open("today")
    }
    // An unknown item counts as Private.
    private fun taskIsPrivate(id:String?)=item(id)?.let{task->task.listId!=null && folder(task.listId)?.isPrivate!=false}!=false
    private fun trackerIsPrivate(id:String?)=state.tracking?.trackers?.find{it.id==id}?.isPrivate!=false
    internal fun routeIsPrivate(route:String):Boolean {
        val id=route.substringAfter('/',"")
        return when(route.substringBefore('/')) {
            // These list only what the locked snapshot returns, and drop typed or picked text themselves (OnRelock).
            "today","inbox","lists","plan","track","search","settings","preferences","capacity","notifications","health","pro",
            "backup","trash","archive","templates","tags","memory","profile","editProfile","goals","goal","progress" -> false
            // Once locked the session has no name.
            "focus" -> false
            // Its filter may name a tag or a list that is Private.
            "progressTasks" -> asked(id).let{(_,ask)->ask.tag!=null || ask.listId!=null && folder(ask.listId)?.isPrivate!=false}
            "list" -> folder(id)?.isPrivate!=false
            "task","project" -> taskIsPrivate(id)
            "ready" -> id.split(',').any(::taskIsPrivate)
            "smart","editSmart" -> smartIsPrivate(id)
            "tracker" -> trackerIsPrivate(id)
            "template" -> templateIsPrivate(id)
            "editTemplate" -> id!=NEW_TEMPLATE && templateIsPrivate(id)
            else -> true
        }
    }
    internal fun sheetIsPrivate(sheet:String):Boolean {
        val parts=sheet.split('/')
        val id=parts.getOrNull(1)
        val typed=draft?.isPrivate?.invoke()!=false
        // Bulk sheets act on the selection, which only lives as long as the screen behind them.
        val selected=selection.isEmpty() || selection.any(::taskIsPrivate) || routeIsPrivate(route)
        return when(parts[0]) {
            "capture","captureDate","dictate","newList","trackNew" -> typed
            "addStep" -> typed || taskIsPrivate(id)
            "editList" -> typed || folder(id)?.isPrivate!=false
            "trackEdit" -> typed || trackerIsPrivate(id)
            // Lists only what the locked snapshot returns: Private rows drop out of the open sheet.
            "catchUp" -> false
            "schedule","deadline","repeat","postpone","alerts","edit" -> if(id=="bulk")selected else taskIsPrivate(id)
            "move","tags" -> selected
            "trackLog","trackEntry","trackDay","trackCycle","trackExcuse" -> trackerIsPrivate(id)
            "trackLink" -> trackerIsPrivate(id) || taskIsPrivate(parts.getOrNull(2))
            else -> true
        }
    }
    private val JsonObject.ok get()=this["ok"]?.jsonPrimitive?.boolean==true
    private val JsonObject.problem get()=this["error"]?.jsonPrimitive?.contentOrNull ?: "Unable to save this change."
    /** Every surface follows a saved change. */
    private fun saved(command:Command?=null) {
        refresh()
        DaylightAlerts.refresh(app)
        SurfaceServices.afterCommit(app,command,lastId)
    }
    private fun report(reply:JsonObject,text:String?,view:String?=null) {
        // A change that left dependents with no open prerequisite says so instead of the plain message.
        val shown=readyNotice(reply)?:text
        if(shown==null)notice=null else toast(shown,reply["change"]?.jsonPrimitive?.longOrNull,view,readyRoute(reply))
    }
    fun send(command:Command,message:String?=null):Boolean {
        val reply=codec.parseToJsonElement(store.execute(codec.encodeToString<Command>(command))).jsonObject
        if(!reply.ok) {
            val reason=reply.problem
            when {
                reason==WAITING && command is CompleteTasks -> askAnyway(reply,command.ids) {
                    if(send(command.copy(overrideBlocked=true),"Task completed"))selection=emptySet()
                }
                reason=="Confirm replacement" && command is SavePreset -> ask("Replace preset?","This replaces the existing preset.","Replace") { send(command.copy(confirmed=true),"Preset updated") }
                else -> error=reason
            }
            return false
        }
        lastId=reply["id"]?.jsonPrimitive?.contentOrNull
        saved(command)
        if(command==Undo || command==Redo)leaveIfGone()
        report(reply,message,lastId.takeIf{command is CreateTask && item(it)?.let(::inSight)==false})
        return true
    }
    /** Reports the [answer] of a store call that saves like a command, or like [command] when other apps must hear of it. A task it [added] can be opened when it is out of sight. */
    internal fun accept(answer:String,message:String?,added:Boolean=false,command:Command?=null):Boolean {
        val reply=codec.parseToJsonElement(answer).jsonObject
        if(!reply.ok){error=reply.problem;return false}
        lastId=reply["id"]?.jsonPrimitive?.contentOrNull
        saved(command)
        report(reply,message,lastId.takeIf{added && item(it)?.let(::inSight)==false})
        return true
    }
    /** Saves [commands] as one step with one Undo. If one of them is refused, none stays. */
    internal fun sendAll(commands:List<Command>,message:String):Boolean {
        val made=ArrayDeque<Long>()
        for(command in commands) {
            val reply=codec.parseToJsonElement(store.execute(codec.encodeToString<Command>(command))).jsonObject
            if(!reply.ok) {
                made.forEach{store.undoChange(it)}
                saved();error=reply.problem
                return false
            }
            reply["change"]?.jsonPrimitive?.longOrNull?.let(made::addFirst)
        }
        saved()
        together=made.toList()
        toast(message,made.firstOrNull())
        return made.isNotEmpty()
    }
    /** Runs a store call that answers like [send] does. */
    internal fun save(message:String?,call:(daylight.store.DaylightStore)->String)=accept(call(store),message)
    /** Whether the screen behind the message shows [task]. */
    private fun inSight(task:Task):Boolean {
        fun Plan.holds()=task.id in unscheduled || (overdue+days.flatMap{it.events}).any{it.taskId==task.id}
        val id=route.substringAfter('/',"")
        return when(route.substringBefore('/')) {
            "today" -> schedule(today).holds()
            "plan" -> openDay?.invoke()?.holds()==true
            "inbox" -> task.listId==null
            "list" -> task.listId==id
            "lists" -> task.listId!=null && task.listId==openList
            "task" -> task.parentId==id
            else -> false
        }
    }
    private fun askAnyway(reply:JsonObject,ids:List<String>,action:()->Unit) {
        val inside=branch(ids)
        val waiting=inside.flatMap{it.blockedBy}.distinct().filter{id->inside.none{it.id==id}}
        val names=waitingOn(reply).ifEmpty{waiting.map{item(it)?.title?:"Private task"}}
        // The store names the tasks; the first one it names opens when it is one we can see.
        val first=waiting.firstOrNull{item(it)?.title==names.firstOrNull()}
        ask(WAITING,if(names.isEmpty())"The unfinished prerequisites will stay open." else "Still open · "+names.joinToString(", "),
            "Complete anyway",first?.let{"View prerequisite" to {open("task/"+it)}},first?.let{"Work on prerequisite" to {selectedDate=today;sheet("schedule/"+it)}},action)
    }
    /** These tasks and every step below them. */
    private fun branch(ids:List<String>):List<Task> {
        val all=state.tasks.filter{it.deletedAt==null}
        val steps=all.groupBy{it.parentId}
        val found=LinkedHashMap<String,Task>()
        val next=ArrayDeque(all.filter{it.id in ids})
        while(next.isNotEmpty()){val task=next.removeFirst();if(found.put(task.id,task)==null)next.addAll(steps[task.id].orEmpty())}
        return found.values.toList()
    }
    fun toggle(ids:List<String>,done:Boolean,occurrence:String?=null) {
        val date=kotlinx.datetime.LocalDate.parse(today.toString())
        // Repeating steps below a ticked task that would keep coming back.
        val repeating=if(!done)emptyList() else branch(state.tasks.filter{it.parentId in ids}.map{it.id})
            .filter{step->step.repeatRule?.let{!step.done && (step.nextOccurrenceId!=null || it.pausedOn(date))}==true}
        val perform={ if(send(CompleteTasks(ids,done,occurrenceId=occurrence),if(done)"Task completed" else "Task reopened")) selection=emptySet() }
        if(repeating.isNotEmpty()) ask("Finish this project?",endsNotice(repeating.map{it.title}),"Finish"){finish(ids)}
        else if(done && ids.any { id->children(id).any{ !it.done } }) ask("Complete all unfinished steps?","You can undo this action.","Complete all",action=perform)
        else perform()
    }
    private fun finish(ids:List<String>,anyway:Boolean=false) {
        val reply=codec.parseToJsonElement(store.finish(ids,anyway)).jsonObject
        when {
            reply.ok -> {saved();report(reply,if(ids.size==1)"Project finished" else "Tasks completed");selection=emptySet()}
            reply.problem==WAITING -> askAnyway(reply,ids){finish(ids,true)}
            else -> error=reply.problem
        }
    }
    /** Moves everything in [items] to [date] as one change. */
    fun catchUp(items:List<CatchUpItem>,date:LocalDate,time:String?=null):Boolean {
        val request=codec.encodeToString(CatchUp(items,date.toString(),time))
        val reply=codec.parseToJsonElement(store.catchUp(request)).jsonObject
        if(!reply.ok){error=reply.problem;return false}
        fun count(name:String)=reply[name]?.jsonPrimitive?.intOrNull?:0
        saved()
        // The store counts older deadlines; the last date of a repeat can also leave older work behind.
        val ids=items.mapTo(hashSetOf()){it.taskId}
        val left=count("left")+focus().missed.count{it.occurrenceId!=null && it.taskId in ids}
        val over=schedule(date).days.single().over.takeIf{it>0}?.let{(if(date==today)"Today" else "That day")+" is over by "+duration(it)}
        report(reply,caughtUp(count("moved"),count("late"),left,over))
        return true
    }
    /** A start for [minutes] of work that leaves room before [deadline]. */
    fun suggestWork(deadline:Deadline?,minutes:Int):Deadline = codec.decodeFromString(
        store.suggestWork(deadline?.let{codec.encodeToString(Deadline.serializer(),it)},minutes))
    fun focus():TodayFocus=store.androidFocus()
    fun history()=buildList<Pair<String,()->Unit>> {
        if(state.canUndo)add("Undo" to {send(Undo);Unit})
        if(state.canRedo)add("Redo" to {send(Redo);Unit})
        if(isEmpty())add("Recently Deleted" to {open("trash")})
    }
    fun schedule(start:LocalDate,end:LocalDate=start,list:String?=null,tag:String?=null):Plan =
        store.androidPlan(start.toString(),end.toString(),list,tag)
    fun time(time:String):String {
        val t=runCatching { LocalTime.parse(time) }.getOrNull() ?: return time
        val military=state.settings.timeFormat=="24" || state.settings.timeFormat=="system" && android.text.format.DateFormat.is24HourFormat(app)
        return t.format(DateTimeFormatter.ofPattern(if(military)"HH:mm" else if(t.minute==0)"h a" else "h:mm a"))
    }
    /** [within] a sentence "yesterday" has no capital. Names of days and months keep theirs. */
    /** The date and time in words. With [near] false it is never "today" or "tomorrow", for text that is read again later. */
    fun due(value:Deadline,within:Boolean=false,near:Boolean=true):String {
        val date=value.epochMillis?.let { Instant.ofEpochMilli(it).atZone(now.zone) }
        val d=date?.toLocalDate()?:LocalDate.parse(value.date)
        val prefix=if(!near)d.format(DateTimeFormatter.ofPattern("EEE d MMM")) else when(d){today->"Today";today.plusDays(1)->"Tomorrow";today.minusDays(1)->"Yesterday";else->null}
            ?.let{if(within)it.lowercase() else it}?:d.format(DateTimeFormatter.ofPattern("EEE d MMM"))
        return prefix+(value.time?.let { " "+time(date?.toLocalTime()?.toString()?:it) }?:"")
    }
    private fun displayName(uri:Uri):String? = runCatching {
        app.contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
            if(it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()
    fun receive(intent:Intent?) {
        if(intent==null)return
        // A reminder, widget, share or link opens its target first. The question waits for the next ordinary open.
        welcoming=!profile.asked && intent.data==null && intent.action in setOf(null,Intent.ACTION_MAIN)
        val delivery=DaylightAlerts.route(intent)
        if(delivery!=null) {
            val visit={
                val id=delivery.ownerId
                if(delivery.category=="task" && item(id)!=null){nextId=delivery.occurrenceId;open("task/"+id)}
                else if(state.tracking?.trackers?.any{it.id==id && it.deletedAt==null}==true)
                    sheet("trackLog/"+id+"/"+delivery.occurrenceId+"/"+delivery.alertId)
                Unit
            }
            if(delivery.isPrivate || (item(delivery.ownerId)==null && delivery.category=="task") ||
                state.tracking?.trackers?.any{it.id==delivery.ownerId && it.isPrivate}==true)unlock(visit) else visit()
            return
        }
        val data=intent.data
        when {
            intent.action==Intent.ACTION_SEND -> {
                val raw=intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty().trim()
                val url=Regex("https?://[^\\s]+").find(raw)?.value.orEmpty()
                sharedLink=url
                sharedTitle=raw.replace(url,"").trim().ifBlank { intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: Uri.parse(url).host.orEmpty() }
                sheet("capture")
            }
            data?.scheme=="content" && intent.action==Intent.ACTION_VIEW -> {
                // application/zip and octet-stream match any download, so only a .daylight display name opens Restore.
                if(displayName(data)?.endsWith(".daylight",ignoreCase=true)==true){sharedFile=data;open("backup")}
            }
            data?.scheme=="daylight" -> {
                val id=data.lastPathSegment
                when(data.host){
                    "today","search" -> open(data.host!!)
                    "focus" -> if(session==null)open("today") else if(route!="focus")open("focus")
                    "capture" -> sheet(if(data.getQueryParameter("mic")=="true")"dictate" else "capture")
                    "task" -> item(id)?.takeIf { folder(it.listId)?.isPrivate!=true }?.let { nextId=data.getQueryParameter("occurrence");open("task/"+it.id) }
                    "log" -> if(state.tracking?.trackers?.any {it.id==id && !it.isPrivate && !it.archived && it.deletedAt==null}==true)sheet("trackLog/"+id)
                }
            }
        }
    }
}
/** "“Title” is ready" or "N tasks are ready" from an execute result's "unblocked" list; null when absent or empty. */
internal fun readyNotice(reply:JsonObject):String? {
    val titles=reply["unblocked"]?.let{it as? JsonArray}.orEmpty()
        .mapNotNull{(it as? JsonObject)?.get("title")?.jsonPrimitive?.contentOrNull}
    return when(titles.size) {
        0->null
        1->"“${titles.single()}” is ready"
        else->"${titles.size} tasks are ready"
    }
}
/** Where the message about ready tasks leads: the task itself, or the list of them. */
internal fun readyRoute(reply:JsonObject):Pair<String,String>? {
    val ids=(reply["unblocked"] as? JsonArray).orEmpty().mapNotNull{(it as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull}
    return when(ids.size) { 0->null;1->"Open" to "task/"+ids.single();else->"Show" to "ready/"+ids.joinToString(",") }
}
/** Names of the open tasks a refused completion waits on, from its "waitingOn" list; empty when absent or malformed. */
internal fun waitingOn(reply:JsonObject):List<String> = (reply["waitingOn"] as? JsonArray).orEmpty()
    .mapNotNull{(it as? JsonPrimitive)?.takeIf{name->name.isString && name.content.isNotBlank()}?.content}
/** An open form: whether closing it would lose changes, and whether it is about something Private. */
class FormDraft(val changed:()->Boolean,val isPrivate:()->Boolean)
/** A question with its answer and, when [other] is given, one more way out. With [next] both come before the answer. */
data class Confirmation(val title:String,val message:String,val positive:String,val other:Pair<String,()->Unit>?,val action:()->Unit,val next:Pair<String,()->Unit>?=null)
/** A message: [change] is what its Undo reverses, [view] the task its View opens, [open] another button and its page. */
data class Notice(val text:String,val change:Long?=null,val view:String?=null,val open:Pair<String,String>?=null)
private const val WAITING="Complete anyway?"
/** 8 seconds, or as long as the user's accessibility settings ask for, and at least 30 with a screen reader. */
internal fun noticeMillis(context:Context):Long {
    val manager=context.getSystemService(AccessibilityManager::class.java)?:return 8000
    val wanted=manager.getRecommendedTimeoutMillis(8000,AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS)
    return maxOf(wanted,if(manager.isTouchExplorationEnabled)30000 else 0).toLong()
}
internal fun caughtUp(moved:Int,late:Int,left:Int,over:String?=null)=if(moved==0)"Nothing to move" else listOfNotNull("$moved moved",
    when(late){0->null;1->"1 now ends after its deadline";else->"$late now end after their deadlines"},over,
    if(left>0)"older misses remain" else null).joinToString(" · ")
internal fun endsNotice(titles:List<String>)=when(titles.size) {
    1->"“${titles[0]}” repeats. Finishing ends it."
    2->"“${titles[0]}” and “${titles[1]}” repeat. Finishing ends them."
    else->"${titles.size} steps repeat. Finishing ends them."
}+" You can undo this."
