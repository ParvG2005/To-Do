@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.parvg.daylight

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
import com.parvg.daylight.track.*
import daylight.core.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.parvg.daylight.alerts.DaylightAlerts
import com.parvg.daylight.surfaces.SurfaceServices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.io.ByteArrayOutputStream
import java.text.DateFormatSymbols


private val sections=mapOf("settings" to "Settings","memory" to "Memory","capacity" to "Daily capacity",
    "templates" to "Templates","tags" to "Tags","archive" to "Archived","trash" to "Recently Deleted","backup" to "Export and restore")

@Composable fun SettingsScreen(model:Planner,route:String) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=20.dp).imePadding(),
        verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Header(sections[route] ?: "Settings",model::back)
        when(route) {
            "capacity" -> CapacityEditor(model)
            "archive" -> Archive(model)
            "backup" -> BackupSettings(model)
            "trash" -> TrashSettings(model)
            "tags" -> TagsSettings(model)
            "templates" -> TemplatesSettings(model)
            "memory" -> MemorySettings(model)
            else -> PreferencesHome(model)
        }
        Spacer(Modifier.height(30.dp))
    }
}

@Composable private fun SettingsLink(model:Planner,route:String,title:String,note:String?=null) {
    TrackLine(title,note,Modifier.clickable {model.open(route)}) {
        Icon(Icons.Rounded.ChevronRight,null,Modifier.iconSize(),tint=colors.secondary)
    }
}

@Composable private fun <T> ChooseSetting(title:String,current:T,choices:List<Pair<T,String>>,change:(T)->Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().clickable {menu=true}.heightIn(min=52.dp).padding(horizontal=14.dp,vertical=6.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            // With large text, or a long name, the value goes under the title instead of breaking inside a word.
            FlowRow(Modifier.weight(1f),horizontalArrangement=Arrangement.SpaceBetween,itemVerticalAlignment=Alignment.CenterVertically,
                maxItemsInEachRow=if(LocalDensity.current.fontScale>1.3f)1 else 2) {
                Text(title,Modifier.padding(end=10.dp),style=type.titleMedium)
                Text(choices.firstOrNull {it.first==current}?.second.orEmpty(),color=colors.primary)
            }
            Icon(Icons.Rounded.UnfoldMore,null,Modifier.iconSize(),tint=colors.secondary)
        }
        DropdownMenu(menu,{menu=false}) {
            choices.forEach { (value,label) -> DropdownMenuItem({Text(label)},{menu=false;change(value)},
                trailingIcon={ if(current==value) Icon(Icons.Rounded.Check,null,tint=colors.primary) }) }
        }
    }
}

private val weekdays get()=DateFormatSymbols.getInstance().weekdays.drop(1)
private fun Planner.version():String {
    val info=app.packageManager.getPackageInfo(app.packageName,0)
    return "${info.versionName} (${info.longVersionCode})"
}

@Composable private fun PreferencesHome(model:Planner) {
    val prefs=model.state.settings
    val alerts by DaylightAlerts.state.collectAsState()
    TrackSection("General")
    TrackBox {
        SettingsLink(model, "pro", "Daylight Pro", if (model.pro.active) "Subscribed" else "Plan by asking")
        if (model.pro.assistantEnabled) {
            HorizontalDivider(color = colors.outlineVariant)
            TrackLine("Show Assistant orb") {
                Switch(!model.pro.hideOrb, { model.pro.setHidden(!it) }, Modifier.semantics { contentDescription = "Show Assistant orb" })
            }
        }
        HorizontalDivider(color=colors.outlineVariant)
        SettingsLink(model,"notifications","Notifications",when {
            !model.app.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled() -> "Notifications are off"
            !model.app.getSystemService(android.app.AlarmManager::class.java).canScheduleExactAlarms() -> "Alerts may be a few minutes late"
            alerts.coverage!=null -> "Scheduled through ${runCatching{LocalDate.parse(alerts.coverage).format(DateTimeFormatter.ofPattern("EEE d MMM"))}.getOrDefault(alerts.coverage)}"
            else -> "Default alerts and delivery"
        })
        HorizontalDivider(color=colors.outlineVariant)
        ChooseSetting("Appearance",prefs.appearance,listOf("system" to "System","light" to "Light","dark" to "Dark")) {
            model.send(Settings(appearance=it))
        }
        HorizontalDivider(color=colors.outlineVariant)
        ChooseSetting("First day of week",prefs.firstWeekday,listOf(0 to "System")+weekdays.mapIndexed {i,s -> i+1 to s}) {
            model.send(Settings(firstWeekday=it))
        }
        HorizontalDivider(color=colors.outlineVariant)
        ChooseSetting("Time format",prefs.timeFormat,listOf("system" to "System","12" to "12-hour","24" to "24-hour")) {
            model.send(Settings(timeFormat=it))
        }
    }
    TrackSection("Planning and privacy")
    TrackBox {
        SettingsLink(model,"capacity","Daily capacity",prefs.workHours?.let{"Working hours ${model.time(it.start)}–${model.time(it.end)}"})
        HorizontalDivider(color=colors.outlineVariant)
        RoutineSwitch(model,MORNING,"Morning priorities","Choose up to three tasks for the day")
        HorizontalDivider(color=colors.outlineVariant)
        RoutineSwitch(model,EVENING,"Evening wrap-up","See what is left and move what you choose")
        HorizontalDivider(color=colors.outlineVariant)
        SettingsLink(model,"memory","Memory",if(prefs.pauseLearning) "Learning paused" else null)
        HorizontalDivider(color=colors.outlineVariant)
        ChooseSetting("Private lock delay",prefs.lockDelay,listOf(0 to "Immediately",60 to "1 minute",300 to "5 minutes")) {
            model.send(Settings(lockDelay=it))
        }
        if(!model.secure) Hint("Set a screen lock to use Private.",Modifier.padding(14.dp))
        if(model.state.unlocked) TextButton({model.lock()}) { Text("Lock now") }
    }
    TrackSection("Data and about")
    TrackBox {
        SettingsLink(model,"health","Health Connect")
        HorizontalDivider(color=colors.outlineVariant)
        SettingsLink(model,"backup","Export and restore")
        HorizontalDivider(color=colors.outlineVariant)
        SettingsLink(model,"trash","Recently Deleted","Kept for 30 days")
        HorizontalDivider(color=colors.outlineVariant)
        TrackLine("Works offline · No account")
        HorizontalDivider(color=colors.outlineVariant)
        TrackLine("Version") {Hint(remember { model.version() })}
    }
}

@Composable private fun RoutineSwitch(model:Planner,name:String,title:String,note:String) {
    var on by remember { mutableStateOf(model.routine(name)) }
    TrackLine(title,note) {
        Switch(on,{on=it;model.setRoutine(name,it)},Modifier.semantics { contentDescription=title })
    }
}

@Composable private fun CapacityEditor(model:Planner) {
    val prefs=model.state.settings
    val hours=prefs.workHours
    fun saveHours(start:String?,end:String?) { model.save(if(start==null)"Working hours off" else "Working hours saved") {it.saveWorkHours(start,end)} }
    TrackSection("Working hours")
    TrackBox {
        TrackLine("Suggest times only in working hours") {
            Switch(hours!=null,{saveHours(if(it)"09:00" else null,if(it)"18:00" else null)},Modifier.semantics { contentDescription="Working hours" })
        }
        if(hours!=null) {
            HorizontalDivider(color=colors.outlineVariant)
            PickTime("Start",hours.start,model) {saveHours(it.take(5),hours.end)}
            HorizontalDivider(color=colors.outlineVariant)
            PickTime("End",hours.end,model) {saveHours(hours.start,it.take(5))}
        }
    }
    TrackSection("Time for planned work")
    val first=model.weekStart().value%7
    var minutes by rememberSaveable {mutableStateOf(ArrayList(prefs.capacities.map {it?.toString().orEmpty()}))}
    Hint("Enter minutes for each day. Use 0 for a day off, or leave it empty for no limit.")
    TrackBox {
        repeat(7) { offset ->
            val i=(first+offset)%7
            Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(weekdays[i],style=MaterialTheme.typography.titleMedium)
                    Hint(when(val time=minutes[i].toIntOrNull()) {null->"Not set";0->"Day off";else->duration(time)})
                }
                TrackInput("Minutes",minutes[i],Modifier.width(120.dp),number=true) {value ->
                    if(value.length<=4 && value.all {it.isDigit()}) minutes=ArrayList(minutes).apply {set(i,value)}
                }
            }
        }
    }
    val valid=minutes.all {it.isEmpty() || it.toIntOrNull() in 0..1440}
    if(!valid) Text("Enter 0 to 1,440 minutes per day.",color=colors.error)
    TrackAction("Save capacity",valid) {
        if(model.save("Capacity updated") {it.saveCapacity(codec.encodeToString(minutes.map {day->day.toIntOrNull()}))}) model.back()
    }
}

@Composable private fun Archive(model:Planner) {
    val lists=model.state.lists.filter {it.archived && it.deletedAt==null}
    val hasTrackers=model.state.tracking?.trackers.orEmpty().any {it.archived && it.deletedAt==null}
    if(lists.isEmpty() && !hasTrackers) Hint("Archived lists and trackers will appear here.")
    if(lists.isNotEmpty()) {
        TrackSection("Lists")
        TrackBox {
            lists.forEach { list ->
                val locked=list.isPrivate && !model.state.unlocked
                TrackLine(list.name,if(locked) "Private" else "Read only",Modifier.clickable {
                    if(locked) model.unlock { model.open("list/${list.id}") } else model.open("list/${list.id}")
                }) {
                    if(locked) IconButton({model.unlock()}) { Icon(Icons.Rounded.Lock,"Unlock",Modifier.iconSize()) }
                    else TextButton({model.send(EditList(list.id,archived=false),"List unarchived")}) {Text("Unarchive")}
                }
            }
        }
    }
    ArchivedTrackers(model)
}


private class BackupProblem(message:String):Exception(message)
private fun checkedReceipt(raw:String):JsonObject {
    val result=codec.parseToJsonElement(raw).jsonObject
    if(result["ok"]?.jsonPrimitive?.booleanOrNull!=true)
        throw BackupProblem(result["error"]?.jsonPrimitive?.contentOrNull ?: "Couldn’t read the Daylight file.")
    return result
}

private fun readDocument(model:Planner,uri:Uri):String {
    if(uri.scheme!="content") throw BackupProblem("Choose a Daylight file from Files.")
    val limit=128*1024*1024
    val encoded=ByteArrayOutputStream()
    val buffer=ByteArray(64*1024)
    val descriptor=requireNotNull(model.app.contentResolver.openAssetFileDescriptor(uri,"r"))
    descriptor.use { file ->
        fun tooLarge():Nothing=throw BackupProblem("This file is larger than the 128 MB Daylight backup limit.")
        if(file.length>limit) tooLarge()
        file.createInputStream().use { input ->
            Base64.getEncoder().wrap(encoded).use { output ->
                var total=0
                while(true) {
                    val count=input.read(buffer)
                    if(count<0) break
                    total+=count
                    if(total>limit) tooLarge()
                    output.write(buffer,0,count)
                }
            }
        }
    }
    return encoded.toString("US-ASCII")
}

// Keep the inspected bytes in memory across a rotation, never in SavedState or a
// temporary file. Confirmation must replace with the exact archive we inspected.
internal class BackupSession:ViewModel() {
    var busy by mutableStateOf(false)
    var pending by mutableStateOf<Pair<String,JsonObject>?>(null)
    var status by mutableStateOf<String?>(null)
    var restored by mutableStateOf(false)
    // The finished export, waiting for the file picker.
    var export:ByteArray?=null
    var choosing by mutableStateOf(false)
}

@Composable private fun BackupSettings(model:Planner,session:BackupSession=viewModel()) {
    val preferences=remember {model.app.getSharedPreferences("daylight-export",0)}
    var last by remember {mutableStateOf(preferences.getString("last",null))}
    var includePrivate by rememberSaveable {mutableStateOf(false)}
    var privateRequest by rememberSaveable {mutableStateOf(false)}
    val busy=session.busy
    val status=session.status
    fun execute(operation:suspend ()->Unit) {
        if(session.busy) return
        session.busy=true
        session.status=null
        session.viewModelScope.launch {
            try { operation() }
            catch(cancelled:kotlinx.coroutines.CancellationException) { throw cancelled }
            catch(error:Exception) {
                model.error=(error as? BackupProblem)?.message ?: "Couldn’t open or save this Daylight file. Check access and try again."
            } finally {session.busy=false}
        }
    }
    fun build(include:Boolean):ByteArray {
        val result=checkedReceipt(model.store.exportBackup(include,model.version()))
        return Base64.getDecoder().decode(result.getValue("data").jsonPrimitive.content)
    }
    fun inspect(uri:Uri) = execute {
        session.pending=null
        session.pending=withContext(Dispatchers.IO) {
            val data=readDocument(model,uri)
            data to checkedReceipt(model.store.inspectBackup(data))
        }
    }
    val restore=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri ->
        if(uri!=null) inspect(uri)
    }
    val create=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.parvg.daylight")) {uri ->
        val prepared=session.export
        session.export=null
        if(uri!=null) execute {
            withContext(Dispatchers.IO) {
                // Rebuilt only if Android restarted Daylight while the picker was open.
                val payload=prepared ?: build(privateRequest)
                requireNotNull(model.app.contentResolver.openOutputStream(uri,"wt")).use {it.write(payload)}
            }
            last=model.today.label()
            preferences.edit().putString("last",last).apply()
            session.status="Export saved."
        }
    }
    // Private is unlocked and the export is built before the picker creates a file, so canceling leaves nothing behind.
    fun export() {
        val include=includePrivate
        privateRequest=include
        val prepare={
            execute {
                session.export=withContext(Dispatchers.IO) {build(include)}
                session.choosing=true
            }
        }
        if(include) model.unlock(prepare) else prepare()
    }
    LaunchedEffect(session.choosing) {
        if(session.choosing) {
            session.choosing=false
            create.launch("Daylight ${model.today}.daylight")
        }
    }
    val incoming=model.sharedFile
    LaunchedEffect(incoming,busy) {
        if(incoming!=null && !busy) {
            model.sharedFile=null
            inspect(incoming)
        }
    }
    LaunchedEffect(model.state.unlocked) {
        if(!model.state.unlocked) includePrivate=false
    }
    TrackSection("Export")
    TrackBox {
        TrackSwitch("Include private items",includePrivate,model.secure && !busy) {includePrivate=it}
        if(!model.secure) Hint("Set a screen lock to include Private items.",Modifier.padding(horizontal=14.dp))
        Column(Modifier.padding(14.dp)) {
            TrackAction("Export all data",!busy) {export()}
            last?.let {Hint("Last export · $it",Modifier.padding(top=12.dp))}
        }
    }
    Hint("Save your .daylight file somewhere private. The file is unencrypted and includes your settings and history.")
    TrackSection("Restore")
    TrackBox {
        Column(Modifier.padding(14.dp)) {
            Hint("Restoring a backup replaces all current data on this device, including private items and undo history.")
            OutlinedButton({restore.launch(arrayOf("*/*"))},modifier=Modifier.fillMaxWidth().padding(top=12.dp),
                enabled=!busy,shape=panelShape) {Text("Restore from file")}
        }
    }
    if(busy) AlertDialog(onDismissRequest={},title={Text("Working with your backup…")},
        text={LinearProgressIndicator(Modifier.fillMaxWidth())},confirmButton={})
    status?.let {Text(it,color=colors.tertiary)}
    TrackBox {SettingsLink(model,"trash","Recently Deleted","Items stay for 30 days.")}
    session.pending?.let { (payload,report) ->
        fun count(key:String,one:String,many:String):String {
            val value=report[key].toString()
            return value+" "+if(value=="1")one else many
        }
        val summary="This backup contains "+count("tasks","task","tasks")+", "+
            count("trackers","tracker","trackers")+" and "+count("entries","entry","entries")+"."
        AlertDialog(onDismissRequest={session.pending=null},title={Text("Replace all Daylight data?")},text={
            Text("$summary All current data, including private items and undo history, will be replaced. This cannot be undone.")
        },dismissButton={TextButton({session.pending=null}) {Text("Cancel")}},confirmButton={
            TextButton({
                session.pending=null
                execute {
                    // Once confirmed, navigation must never interrupt the commit-to-
                    // reconciliation sequence, even if Android recreates the activity.
                    withContext(NonCancellable) {
                        withContext(Dispatchers.IO) {
                            SurfaceServices.replaceLibrary(model.app) {
                                checkedReceipt(model.store.restoreBackup(payload,true))
                            }
                        }
                        model.notice=null
                        model.selection=emptySet()
                        model.refresh()
                        DaylightAlerts.refresh(model.app)
                        session.restored=true
                    }
                }
            }) {Text("Replace all data",color=colors.error)}
        })
    }
    if(session.restored) {
        fun finish() { session.restored=false;model.open("today") }
        AlertDialog(onDismissRequest={finish()},title={Text("Restore complete")},
            text={Text("Future reminders will be scheduled when notifications are allowed. Reconnect Health Connect to resume imports.")},
            confirmButton={TextButton({finish()}) {Text("Done")}})
    }
}


private data class DeletedItem(val id:String,val title:String,val kind:String,val removed:Long,val locked:Boolean)

private fun Planner.recentlyDeleted():List<DeletedItem> {
    val listsById=state.lists.associateBy {it.id}
    val trackers=state.tracking?.trackers.orEmpty().associateBy {it.id}
    return buildList {
        state.lists.forEach { list ->
            list.deletedAt?.let { add(DeletedItem(list.id,list.name,"List",it,list.isPrivate && !state.unlocked)) }
        }
        state.tasks.filter { it.trashRoot }.forEach {task ->
            task.deletedAt?.let { add(DeletedItem(task.id,task.title,"Task",it,listsById[task.listId]?.isPrivate==true && !state.unlocked)) }
        }
        trackers.values.forEach { tracker ->
            tracker.deletedAt?.let {add(DeletedItem(tracker.id,tracker.name,"Tracker",it,tracker.locked))}
        }
        state.tracking?.entries.orEmpty().forEach {entry ->
            val tracker=trackers[entry.trackerId] ?: return@forEach
            if(tracker.deletedAt==null) entry.deletedAt?.let {
                add(DeletedItem(entry.id,tracker.name+" · "+entry.day,"Entry",it,tracker.locked))
            }
        }
    }.sortedByDescending {it.removed}
}

@Composable private fun TrashSettings(model:Planner) {
    val records=remember(model.state) {model.recentlyDeleted()}
    var selection by remember {mutableStateOf(setOf<String>())}
    var choosing by remember {mutableStateOf(false)}
    val selected=records.filter {it.id in selection}
    fun finish() { selection=emptySet();choosing=false }
    fun authorized(group:List<DeletedItem>,action:()->Unit) {
        if(group.any {it.locked}) model.unlock(action) else action()
    }
    fun restore(group:List<DeletedItem>)=authorized(group) {
        if(model.send(Restore(group.first().id,group.drop(1).map {it.id}),"Restored")) finish()
    }
    fun purge(group:List<DeletedItem>,all:Boolean=false)=authorized(group) {
        val action=if(all) "Delete all" else "Delete now"
        val what=if(all) "everything in Recently Deleted" else if(group.size==1) "this item" else "${group.size} items"
        model.ask("Permanently delete $what?","This can’t be undone.",action) {
            val command=if(all) DeleteAll(true) else DeleteNow(group.first().id,true,group.drop(1).map {it.id})
            if(model.send(command)) finish()
        }
    }
    if(records.isEmpty()) {
        Hint("Nothing in Recently Deleted. Deleted items stay here for 30 days.")
        return
    }
    Row(verticalAlignment=Alignment.CenterVertically) {
        Hint("${records.size} ${if(records.size==1)"item" else "items"} · Kept for 30 days",Modifier.weight(1f))
        TextButton({if(choosing) finish() else choosing=true}) {Text(if(choosing) "Done" else "Select")}
    }
    if(choosing) Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Button({restore(selected)},enabled=selected.isNotEmpty()) {Text("Restore")}
        TextButton({purge(selected)},enabled=selected.isNotEmpty()) {Text("Delete now")}
    }
    records.forEach {item ->
        val days=(30-ChronoUnit.DAYS.between(Instant.ofEpochMilli(item.removed),model.now.toInstant())).coerceIn(0,30)
        fun select(){ selection=if(item.id in selection) selection-item.id else selection+item.id }
        TrackBox {
            TrackLine(if(item.locked) "Private" else item.title,"${item.kind} · $days "+if(days==1L) "day left" else "days left",
                if(choosing) Modifier.clickable {select()} else Modifier) {
                if(choosing) Checkbox(item.id in selection,{select()})
                else if(item.locked) IconButton({model.unlock()}) { Icon(Icons.Rounded.Lock,"Unlock",Modifier.iconSize()) }
                else {
                    TextButton({restore(listOf(item))}) {Text("Restore")}
                    IconButton({purge(listOf(item))}) {Icon(Icons.Rounded.DeleteForever,"Delete now",Modifier.iconSize(),tint=colors.error)}
                }
            }
        }
    }
    if(!choosing) TextButton({purge(records,true)},Modifier.fillMaxWidth()) {Text("Delete all",color=colors.error)}
}


@Composable private fun RenameItem(kind:String,current:String,close:()->Unit,save:(String)->Boolean) {
    var name by rememberSaveable(current) {mutableStateOf(current)}
    AlertDialog(onDismissRequest=close,title={Text("Rename $kind")},
        text={TrackInput("Name",name) {name=it}},
        confirmButton={TextButton({if(save(name.trim())) close()},enabled=name.isNotBlank()) {Text("Rename")}},
        dismissButton={TextButton(close) { Text("Cancel") }})
}

@Composable private fun TagsSettings(model:Planner) {
    val tags=remember(model.state.tasks) {
        model.state.tasks.filter { it.deletedAt==null }.flatMap {task -> task.tags.distinctBy {it.lowercase()}}
            .groupBy {it.lowercase()}.toSortedMap()
    }
    var rename by rememberSaveable {mutableStateOf<String?>(null)}
    OnRelock(model) {rename=null}
    if(tags.isEmpty()) TrackBox {TrackLine("No tags yet","Add tags in Quick capture or Task details.")}
    else {
        TrackSection("Tags · ${tags.size}")
        TrackBox {
            tags.values.forEachIndexed {index,items ->
                val label=items.first()
                if(index>0) HorizontalDivider(color=colors.outlineVariant)
                TrackLine("#$label","${items.size} "+if(items.size==1) "task" else "tasks") {
                    Menu("Options for $label",listOf(
                        "Rename" to {rename=label},
                        "Delete" to {model.send(DeleteTag(label),"Tag removed");Unit}
                    ))
                }
            }
        }
        Hint("Deleting a tag removes it from its tasks. The tasks stay.")
    }
    if(!model.state.unlocked && model.state.lists.any {it.deletedAt==null && it.isPrivate}) {
        TrackLine("Tags in private lists are hidden") {TextButton({model.unlock()}) {Text("Unlock")}}
    }
    rename?.let { old -> RenameItem("tag",old,{rename=null}) {model.send(RenameTag(old,it),"Tag renamed")} }
}


@Composable private fun TemplatesSettings(model:Planner) {
    val templates=model.state.templates.sortedByDescending {it.lastUsedAt}
    var rename by remember { mutableStateOf<TemplateSummary?>(null) }
    var using by remember { mutableStateOf<TemplateSummary?>(null) }
    OnRelock(model) {rename=null;using=null}
    if(templates.isEmpty()) TrackBox {TrackLine("No templates yet","Open a task’s menu to save it and its steps as a template.") {
        TextButton({model.open("lists")}) {Text("Go to Lists")}
    }}
    templates.forEach { item ->
        TrackBox {
            TrackLine(item.name,listOf("${item.count} "+if(item.count==1) "task" else "tasks").plus(item.sections).joinToString(" · "),
                Modifier.clickable { using=item }) {
                TextButton({using=item}) {Text("Use")}
                Menu("Options for ${item.name}",listOf(
                    "Rename" to {rename=item},
                    "Delete" to {model.send(DeleteTemplate(item.id),"Template deleted");Unit}
                ))
            }
        }
    }
    if(!model.state.unlocked && model.state.lists.any {it.isPrivate}) {
        TextButton({model.unlock()}) {Text("Unlock private templates")}
    }
    rename?.let { item -> RenameItem("template",item.name,{rename=null}) {model.send(RenameTemplate(item.id,it),"Template renamed")} }
    using?.let { item -> UseTemplate(model,item) {using=null} }
}

@Composable internal fun UseTemplate(model:Planner,item:TemplateSummary,close:()->Unit) {
    var anchor by rememberSaveable(item.id) {mutableStateOf(model.today)}
    var listId by rememberSaveable(item.id) {mutableStateOf("")}
    val target=model.folder(listId)
    AlertDialog(onDismissRequest=close,title={Text("Use ${item.name}")},
        text={Column(Modifier.verticalScroll(rememberScrollState())) {
            Hint("Dates and alerts move with the anchor date.")
            TrackDate(model,anchor,"Anchor") {anchor=it}
            ChooseSetting("List",listId,listOf("" to "Inbox")+model.lists.map {it.id to it.name}) {listId=it}
        }},confirmButton={
            TextButton({
                val create={
                    if(model.send(ApplyTemplate(item.id,target?.id,anchor.toString()),"Template applied")) {
                        close()
                        model.lastId?.let {model.open("task/$it")}
                    }
                }
                if(target?.isPrivate==true) model.unlock(create) else create()
            }) { Text("Create copy") }
        },dismissButton={TextButton(close) {Text("Cancel")}})
}


@Composable private fun MemorySettings(model:Planner) {
    var editor by rememberSaveable {mutableStateOf<String?>(null)}
    val memory=model.state.memory
    val selected=memory.find { it.id==editor }
    if(selected!=null) {
        androidx.activity.compose.BackHandler {editor=null}
        MemoryForm(model,selected) { editor=null }
        return
    }
    Hint("Daylight remembers how you set up repeat tasks on this device. Private tasks are never learned.")
    TrackBox {TrackSwitch("Pause learning",model.state.settings.pauseLearning) {model.send(Settings(pauseLearning=it))}}
    val groups=linkedMapOf(
        "Pinned" to memory.filter {it.pinned},
        "Learned" to memory.filter {!it.pinned && it.source=="pattern"},
        "Saved presets" to memory.filter {!it.pinned && it.source=="user"},
        "Starter presets" to memory.filter {!it.pinned && it.source=="built-in"})
    groups.forEach { (title,group) ->
        if(group.isNotEmpty()) {
            TrackSection("$title · ${group.size}")
            TrackBox {
                group.forEachIndexed {index,p ->
                    if(index>0) HorizontalDivider(color=colors.outlineVariant)
                    val info=if(p.muted) "Muted · Dismissed ${p.dismissed}×" else listOfNotNull(
                        model.folder(p.listId)?.name ?: p.tags.firstOrNull(),p.durationMin?.toDouble()?.duration(),
                        p.timeOfDay?.let {model.time(it)},p.repeatRule?.frequency
                    ).joinToString(" · ")
                    TrackLine(p.name,info.ifEmpty {null},Modifier.clickable { editor=p.id }) {
                        if(p.muted) TextButton({model.send(EditMemory(p.id,muted=false))}) {Text("Unmute")}
                        IconButton({model.send(EditMemory(p.id,pinned=!p.pinned))}) {
                            Icon(Icons.Rounded.PushPin,(if(p.pinned) "Unpin " else "Pin ")+p.name,Modifier.iconSize(),
                                tint=if(p.pinned) colors.primary else colors.secondary)
                        }
                    }
                }
            }
        }
    }
    TextButton({
        model.ask("Forget all?","This clears learned patterns and feedback, deletes your saved presets and resets starter presets. This can’t be undone.","Forget all") {
            model.send(ForgetAll(true))
        }
    }) {Text("Forget all",color=colors.error)}
    Hint("Clears learned patterns, feedback and saved presets. Starter presets return to their defaults.")
}

@Composable private fun MemoryForm(model:Planner,initial:Preset,close:()->Unit) {
    var p by draft(initial.id) {initial}
    var duration by rememberSaveable(initial.id) {mutableStateOf(initial.durationMin?.toString().orEmpty())}
    var tags by rememberSaveable(initial.id) {mutableStateOf(initial.tags.joinToString(", "))}
    var steps by rememberSaveable(initial.id) {mutableStateOf(initial.steps.joinToString("\n"))}
    var menu by remember {mutableStateOf(false)}
    val valid=duration.isEmpty() || duration.toIntOrNull() in 1..1440
    Row(verticalAlignment=Alignment.CenterVertically) {
        TextButton(close) {Text("Cancel")}
        Spacer(Modifier.weight(1f))
        TextButton({
            val clear=listOfNotNull(if(p.listId==null) "listId" else null,if(duration.isEmpty()) "durationMin" else null,
                if(p.timeOfDay==null) "timeOfDay" else null,if(p.repeatRule==null) "repeatRule" else null)
            val command=EditMemory(p.id,p.pinned,p.muted,p.name.trim(),p.listId,p.priority,
                tags.split(",").map {it.trim().removePrefix("#")}.filter {it.isNotBlank()}.distinct(),
                steps.lines().map {it.trim()}.filter {it.isNotEmpty()},duration.toIntOrNull(),p.timeOfDay,p.weekdays,p.repeatRule,
                clear,p.alerts)
            if(model.send(command,"Suggestion saved")) close()
        },enabled=p.name.isNotBlank() && valid) {Text("Save")}
    }
    TrackInput("Title",p.name) {p=p.copy(name=it)}
    TrackBox {
        TrackSwitch("Pinned",p.pinned) {p=p.copy(pinned=it,muted=if(it)false else p.muted)}
        TrackSwitch("Muted",p.muted,!p.pinned) {p=p.copy(muted=it)}
    }
    TrackSection("Setup")
    TrackBox {
        ChooseSetting("List",p.listId.orEmpty(),listOf("" to "Inbox")+model.lists.filterNot {it.isPrivate}.map {it.id to it.name}) {
            p=p.copy(listId=it.ifBlank {null})
        }
        ChooseSetting("Priority",p.priority,listOf("none" to "None","low" to "Low","medium" to "Medium","high" to "High")) {
            p=p.copy(priority=it)
        }
    }
    TrackInput("Tags, separated by commas",tags) {tags=it}
    TrackInput("Steps, one per line",steps,multiline=true) {steps=it}
    TrackSection("Schedule")
    TrackBox {
        TrackSwitch("Time",p.timeOfDay!=null) {
            p=p.copy(timeOfDay=if(it) model.now.toLocalTime().truncatedTo(ChronoUnit.MINUTES).toString() else null)
        }
        p.timeOfDay?.let {time -> TrackLine("At") {TrackTime(model,time) {p=p.copy(timeOfDay=it)}}}
        TrackInput("Duration in minutes",duration,Modifier.padding(12.dp),number=true) {duration=it}
        if(!valid) Hint("Enter 1 to 1,440 minutes or clear the field.",Modifier.padding(12.dp))
        FlowRow(Modifier.padding(horizontal=10.dp),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            weekdays.forEachIndexed {index,label ->
                val day=index+1
                TrackChip(label.take(3),day in p.weekdays) {
                    p=p.copy(weekdays=if(day in p.weekdays) p.weekdays-day else (p.weekdays+day).sorted())
                }
            }
        }
        RuleEditor(p.repeatRule,model) {p=p.copy(repeatRule=it)}
    }
    TrackSection("Alerts")
    TrackBox {
        p.alerts.forEach {alert ->
            val label=when {
                alert.time!=null -> "${alert.daysBefore} day before · ${model.time(alert.time.orEmpty())}"
                alert.offsetMin==0 -> "At time"
                else -> "${-alert.offsetMin} min before"
            }
            TrackLine(label) {IconButton({p=p.copy(alerts=p.alerts-alert)}) {Icon(Icons.Rounded.RemoveCircle,"Remove $label",Modifier.iconSize())}}
        }
        Box {
            TextButton({menu=true}) {Text("Add alert")}
            DropdownMenu(menu,{menu=false}) {
                val options=listOf(0,5,10,15,30,60).map {n ->
                    (if(n==0) "At time" else "$n min before") to Alert(anchor="deadline",offsetMin=-n)
                } + ("Day before at 9 AM" to Alert(anchor="deadline",daysBefore=1,time="09:00"))
                options.forEach { (label,alert) ->
                    DropdownMenuItem({Text(label)},{
                        if(p.alerts.none { it.offsetMin==alert.offsetMin && it.time==alert.time && it.daysBefore==alert.daysBefore })
                            p=p.copy(alerts=p.alerts+alert)
                        menu=false
                    })
                }
            }
        }
    }
    TextButton({
        model.ask("Forget this suggestion?","This can’t be undone.","Forget") {
            if(model.send(ForgetMemory(initial.id,true))) close()
        }
    }) {Text("Forget",color=colors.error)}
}

@Composable fun SyncAppearance(model:Planner) {
    val appearance=model.state.settings.appearance
    LaunchedEffect(appearance) {
        val mode=when(appearance) {
            "light" -> android.app.UiModeManager.MODE_NIGHT_NO
            "dark" -> android.app.UiModeManager.MODE_NIGHT_YES
            else -> android.app.UiModeManager.MODE_NIGHT_AUTO
        }
        model.app.getSystemService(android.app.UiModeManager::class.java).setApplicationNightMode(mode)
    }
}
