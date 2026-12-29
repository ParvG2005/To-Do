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
import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.os.*
import android.speech.*
import android.view.WindowManager
import androidx.activity.*
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager.Authenticators.*
import androidx.biometric.BiometricPrompt
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewModelScope
import androidx.navigation.compose.*
import com.parvg.daylight.alerts.*
import com.parvg.daylight.surfaces.*
import com.parvg.daylight.track.*
import kotlinx.coroutines.*
import android.net.Uri
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.onSizeChanged

// A share target stays in the sending app's task and finishes when capture closes.
class ShareActivity:MainActivity()

open class MainActivity:FragmentActivity() {
    val model:Planner by viewModels()
    private var speech:SpeechRecognizer?=null
    private val permission=registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        when {
            granted -> startSpeech()
            shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) -> model.error="Allow microphone access to dictate a task."
            // Android won’t show its prompt again, so only its settings can turn the microphone on.
            else -> model.ask("Microphone is off","Allow microphone access in Android settings to dictate a task.","Open settings") {
                model.app.startActivity(model.app.appDetails().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        if(this !is ShareActivity) installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Built here, not on demand: BiometricPrompt reattaches its callback after rotation or fold only when
        // it is constructed in onCreate. The action it unlocks stays in the ViewModel.
        val prompt=BiometricPrompt(this,object:BiometricPrompt.AuthenticationCallback(){
            override fun onAuthenticationSucceeded(result:BiometricPrompt.AuthenticationResult){ model.unlockSucceeded() }
            override fun onAuthenticationError(errorCode:Int,errString:CharSequence){ model.pendingUnlock=null }
        })
        val info=BiometricPrompt.PromptInfo.Builder().setTitle(getString(R.string.private_title))
            .setSubtitle(getString(R.string.private_reason)).setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL).build()
        model.authenticate={ prompt.authenticate(info) }
        model.listen=if(SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {{
            if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)startSpeech()
            else permission.launch(Manifest.permission.RECORD_AUDIO)
        }} else null
        if(savedInstanceState==null)model.start(intent)
        setContent {
            DaylightTheme(model.state.settings.appearance) {
                val light=colors.background==Color(0xfff5f3ee)
                val view=LocalView.current
                val unlocked=model.state.unlocked
                val secure=model.showsPrivate
                SideEffect {
                    setRecentsScreenshotEnabled(!unlocked)
                    if(secure)window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    WindowCompat.getInsetsController(window,view).apply {
                        isAppearanceLightStatusBars=light
                        isAppearanceLightNavigationBars=light
                    }
                }
                if(this@MainActivity is ShareActivity) {
                    if(model.modal==null) LaunchedEffect(Unit){
                        if(model.notice!=null) android.widget.Toast.makeText(this@MainActivity,model.notice,android.widget.Toast.LENGTH_SHORT).show()
                        finish()
                    }
                    Dialogs(model)
                } else AppShell(model)
            }
        }
    }
    override fun onKeyShortcut(keyCode:Int,event:android.view.KeyEvent):Boolean {
        if((!event.isCtrlPressed && !event.isMetaPressed) || model.modal!=null || model.confirmation!=null || model.error!=null)
            return super.onKeyShortcut(keyCode,event)
        when(keyCode) {
            android.view.KeyEvent.KEYCODE_N -> model.sheet("capture")
            android.view.KeyEvent.KEYCODE_F -> model.open("search")
            android.view.KeyEvent.KEYCODE_Z -> {
                if(event.isShiftPressed && model.state.canRedo)model.send(Redo)
                else if(!event.isShiftPressed && model.state.canUndo)model.send(Undo)
            }
            android.view.KeyEvent.KEYCODE_ENTER -> {
                val task=model.item(model.route.takeIf{it.startsWith("task/")}?.substringAfter('/'))
                if(model.selection.isNotEmpty())model.toggle(model.selection.toList(),true)
                else if(task!=null)model.toggle(listOf(task.id),true,task.nextOccurrenceId)
                else return super.onKeyShortcut(keyCode,event)
            }
            in android.view.KeyEvent.KEYCODE_1..android.view.KeyEvent.KEYCODE_5 ->
                model.open(tabs[keyCode-android.view.KeyEvent.KEYCODE_1])
            else -> return super.onKeyShortcut(keyCode,event)
        }
        return true
    }
    override fun onNewIntent(intent:Intent){ super.onNewIntent(intent); setIntent(intent); model.receive(intent) }
    override fun onStart(){
        super.onStart()
        model.secure=getSystemService(android.app.KeyguardManager::class.java).isDeviceSecure
        model.unlockJob?.cancel()
        if(!model.secure || (model.lockAt?:Long.MAX_VALUE)<=SystemClock.elapsedRealtime())model.lock()
        model.lockAt=null
        model.foreground()
        SurfaceServices.onForeground(this)
        DaylightAlerts.refresh(this)
    }
    override fun onResume(){
        super.onResume()
        // A screen lock set from the shade or Settings while Daylight was only paused enables Private at once.
        model.secure=getSystemService(android.app.KeyguardManager::class.java).isDeviceSecure
    }
    override fun onStop(){
        model.creating?.keep()
        if(!isChangingConfigurations && model.state.unlocked){
            val timeout=model.state.settings.lockDelay*1000L
            model.lockAt=SystemClock.elapsedRealtime()+timeout
            if(timeout==0L)model.lock() else model.unlockJob=model.viewModelScope.launch { delay(timeout);model.lock() }
        }
        speech?.cancel()
        super.onStop()
    }
    override fun onDestroy(){speech?.destroy();model.listen=null;model.authenticate=null;super.onDestroy()}
    private fun startSpeech(){
        speech?.destroy()
        speech=SpeechRecognizer.createOnDeviceSpeechRecognizer(this).apply {
            setRecognitionListener(object:RecognitionListener {
                override fun onResults(results:Bundle) { model.talking=false;model.dictated=results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() }
                override fun onError(code:Int){ model.talking=false;model.error="Couldn’t hear that. Try again or type the title." }
                override fun onReadyForSpeech(params:Bundle?) {model.talking=true}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB:Float) {}
                override fun onBufferReceived(buffer:ByteArray?) {}
                override fun onEndOfSpeech(){model.talking=false}
                override fun onPartialResults(partialResults:Bundle?){}
                override fun onEvent(eventType:Int,params:Bundle?){}
            })
            startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,true)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
        }
    }
}
private val tabs=listOf("today","inbox","lists","plan","track")
@Composable fun AppShell(model:Planner){
    SyncAppearance(model)
    val nav=rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val current=entry?.let{it.arguments?.getString("page")?:it.destination.route}?:"today"
    val root=current in tabs
    val icons=listOf(Icons.Rounded.Today,Icons.Rounded.Inbox,Icons.Rounded.Checklist,Icons.Rounded.CalendarMonth,Icons.Rounded.ShowChart)
    LaunchedEffect(current){model.route=current;model.selection=emptySet()}
    LaunchedEffect(nav) {
        for(route in model.destinations) when(route){
            // Never pop the Today start destination (a double-tapped back arrow did), or the
            // Today tab has nothing to return to and system Back leaves the app from a tab.
            // Pages of a task that is gone, as after Undo, are passed over.
            "back"->do {
                if(nav.previousBackStackEntry==null || !nav.popBackStack())break
            } while(nav.currentBackStackEntry?.arguments?.getString("page")?.let(model::gone)==true)
            in tabs->{
                // Screens pushed on a tab close first, so a tab always opens at its own page. Each tab
                // is a destination of its own: leaving one keeps its scroll position for the way back.
                while(nav.currentDestination?.route !in tabs && nav.popBackStack())Unit
                when {
                    nav.currentDestination?.route==route->Unit
                    route!="today"->nav.navigate(route){popUpTo("today"){saveState=true};launchSingleTop=true;restoreState=true}
                    !nav.popBackStack("today",inclusive=false,saveState=true)->
                        nav.navigate("today"){popUpTo(nav.graph.id){inclusive=true};launchSingleTop=true}
                }
            }
            // All pushed screens share the page/{page} destination. Single-top would
            // replace the previous page even when its argument differs.
            // The page already on top is not opened again: that was a quick double tap.
            else->if(nav.currentBackStackEntry?.arguments?.getString("page")!=route)nav.navigate("page/"+Uri.encode(route))
        }
    }
    LaunchedEffect(Unit){
        while(true){
            delay(30000)
            val currentTime=ZonedDateTime.now()
            if(currentTime.toLocalDate()!=model.today || currentTime.zone!=model.now.zone)model.refresh()
            else model.now=currentTime
        }
    }
    Box(Modifier.fillMaxSize().background(colors.background).windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),contentAlignment=Alignment.TopCenter){
        // Under the name question nothing can be reached, but every page keeps its place.
        Column(Modifier.widthIn(max=600.dp).fillMaxSize().then(if(model.welcoming)Modifier.clearAndSetSemantics{} else Modifier)){
            // Hidden on Private lists: the assistant never reads them, and the orb would only cover their rows.
            val privateList = current.startsWith("list/") && model.folder(current.substringAfter('/'))?.isPrivate == true
            val orb = (root || current.startsWith("list/") && !privateList) && model.modal == null && model.error == null &&
                model.confirmation == null && !model.selecting && model.pro.assistantEnabled && !model.pro.hideOrb
            var pageHeight by remember { mutableIntStateOf(0) }
            // The orb layer spans the page and the capture bar, so a docked orb can rest beside the bar.
            Box(Modifier.weight(1f)){
                Column(Modifier.fillMaxSize()){
                    Box(Modifier.weight(1f).onSizeChanged{pageHeight=it.height}){
                        NavHost(nav,startDestination="today"){
                            for(tab in tabs)composable(tab){ Route(model,tab) }
                            composable("page/{page}") { Route(model,it.arguments?.getString("page").orEmpty()) }
                        }
                    }
                    model.session?.takeIf{current!="focus" && !model.selecting}?.let { FocusBar(model,it) }
                    model.message?.let { MessageBar(model,it) }
                    if(model.selecting) BulkBar(model)
                    else if(root || current.startsWith("list/") && model.folder(current.substringAfter('/'))?.let{!it.archived && (!it.isPrivate || model.state.unlocked)}==true) {
                        val slot=orbUsesSlot(model,orb)
                        val left=slot && model.pro.orbPosition.x<.5f
                        Row(Modifier.padding(horizontal=20.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
                            if(left)OrbSlot(model,Modifier.padding(end=10.dp))
                            Panel(Modifier.weight(1f).clip(CircleShape).border(1.dp,colors.outlineVariant,CircleShape)) {
                                Row(Modifier.fillMaxWidth().heightIn(min=54.dp).clickable { model.sheet("capture") }.padding(horizontal=18.dp),verticalAlignment=Alignment.CenterVertically) {
                                    Text("Capture…",Modifier.weight(1f),color=colors.secondary)
                                    if(model.listen!=null)Action(Icons.Rounded.Mic,"Dictate task"){model.sheet("dictate")}
                                }
                            }
                            if(slot && !left)OrbSlot(model,Modifier.padding(start=10.dp))
                        }
                    }
                }
                if(orb) AssistantOrb(model,pageHeight)
            }
            if(root){
                HorizontalDivider(color=colors.outlineVariant)
                NavigationBar(containerColor=colors.background,tonalElevation=0.dp,windowInsets=WindowInsets(0,0,0,0)){
                    tabs.forEachIndexed { i,tab ->
                        NavigationBarItem(modifier=Modifier.testTag("tab-"+tab),selected=current==tab,onClick={
                            // A second tap on Plan is the way back to today.
                            if(tab=="plan" && current==tab)model.selectedDate=model.today
                            model.open(tab)
                        },icon={
                            val count=if(i==1)model.state.tasks.count{it.deletedAt==null && it.listId==null && it.parentId==null && !it.done} else 0
                            BadgedBox(badge={if(count>0)Badge(containerColor=fillBlue,contentColor=Color.White){Text(count.toString())}}){Icon(icons[i],null)}
                        },label={Text(tab.replaceFirstChar {it.uppercase()},style=type.labelMedium)},
                            colors=NavigationBarItemDefaults.colors(selectedIconColor=colors.primary,selectedTextColor=colors.primary,indicatorColor=colors.primaryContainer,
                                unselectedIconColor=colors.secondary,unselectedTextColor=colors.secondary))
                    }
                }
            }
        }
        AlertPermissionHost(anotherSheetOpen=model.modal!=null || model.confirmation!=null || model.error!=null || model.welcoming)
        if(model.welcoming)WelcomeScreen(model)
    }
    BackHandler(enabled=model.selecting){model.selection=emptySet()}
    Dialogs(model)
}

/** What just happened, read aloud by screen readers. Undo reverses only that change. */
@Composable internal fun MessageBar(model:Planner,message:Notice) {
    val actions=listOfNotNull(message.open?.let{(label,route)->label to {model.notice=null;model.open(route)}},message.view?.let{id->"View" to {model.notice=null;model.open("task/"+id)}},
        message.change?.let{change->"Undo" to {model.undo(change)}})
    Snackbar(Modifier.padding(horizontal=20.dp,vertical=4.dp).semantics{liveRegion=LiveRegionMode.Polite},shape=RoundedCornerShape(24.dp),
        containerColor=if(colors.background==Color(0xff141518))colors.surfaceVariant else colors.onBackground,contentColor=Color.White,
        // Large text needs the whole width for the sentence.
        actionOnNewLine=LocalDensity.current.fontScale>1.3f && actions.isNotEmpty(),
        action=if(actions.isEmpty())null else {{
            Row { actions.forEach{(label,run)->TextButton(run){Text(label,color=Color(0xffaeb9ff))}} }
        }}){ Text(message.text,maxLines=4,overflow=TextOverflow.Ellipsis) }
}
@Composable internal fun Dialogs(model:Planner) {
    model.modal?.let { route -> key(route) {
        if (route == "assistant") {
            if (model.pro.assistantEnabled) AssistantWindow(model)
            else LaunchedEffect(Unit) { model.dismiss() }
        } else SheetContent(model, route)
    } }
    model.starting?.let { StartFocus(model,it) }
    model.confirmation?.let { request->Ask(request.title,request.message,request.positive,other=request.other,next=request.next,close={model.confirmation=null},action=request.action) }
    model.error?.let { text->AlertDialog(onDismissRequest={model.error=null},title={Text("Daylight")},text={Text(text)},confirmButton={TextButton({model.error=null}){Text("OK")}}) }
}

@Composable fun Route(model:Planner,route:String)=CompositionLocalProvider(LocalCompact provides (model.prefs.density=="compact")) {
    val id=route.substringAfter('/',"")
    when(route.substringBefore('/')){
        "today" -> TodayScreen(model)
        "track" -> TrackScreen(model)
        "tracker" -> TrackerDetail(model,id)
        "health" -> HealthAccessScreen(model::back)
        "notifications" -> NotificationSettingsScreen(model::back)
        "pro" -> ProScreen(model)
        "plan" -> PlanScreen(model)
        "task" -> DetailScreen(model,id)
        "list" -> LibraryScreen(model,id)
        "inbox" -> LibraryScreen(model,null)
        "lists" -> ListsScreen(model)
        "search" -> SearchScreen(model)
        "smart" -> SmartListScreen(model,id)
        "editSmart" -> SmartFilterScreen(model,id)
        "project" -> ProjectScreen(model,id)
        "ready" -> ReadyScreen(model,id.split(','))
        "focus" -> FocusScreen(model)
        "templates" -> TemplatesScreen(model)
        "template" -> TemplateScreen(model,id)
        "editTemplate" -> TemplateEditorScreen(model,id)
        "lock" -> PrivateScreen(model)
        "profile" -> ProfileScreen(model)
        "editProfile" -> EditProfileScreen(model)
        "goals" -> GoalsScreen(model)
        "goal" -> GoalScreen(model,id)
        "progress" -> ProgressScreen(model,id)
        "progressTasks" -> ProgressTasksScreen(model,id)
        "editGoal" -> GoalEditorScreen(model,id)
        "preferences" -> PreferencesScreen(model)
        else -> SettingsScreen(model,route)
    }
}
@Composable fun PrivateScreen(model:Planner) {
    Column{Header("Private",model::back);Spacer(Modifier.height(70.dp))
        Panel(Modifier.padding(20.dp)){Column(Modifier.padding(22.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(16.dp)){
            Icon(Icons.Rounded.Lock,null,tint=colors.primary)
            Text("Private",style=type.headlineMedium)
            if(!model.secure)Text("Set a screen lock to use Private.")
            Primary("Unlock",model.secure){model.unlock()}
        }}
    }
}
