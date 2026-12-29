package com.parvg.daylight.surfaces

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.parvg.daylight.*
import com.parvg.daylight.alerts.AlertStatus
import com.parvg.daylight.alerts.Explain
import com.parvg.daylight.alerts.ExplanationSheet
import com.parvg.daylight.alerts.NotificationSettingsScreen
import com.parvg.daylight.track.*
import com.github.takahirom.roborazzi.InternalRoborazziApi
import com.github.takahirom.roborazzi.runWithRoborazziComposeActivity
import com.github.takahirom.roborazzi.setRoborazziContent
import com.github.takahirom.roborazzi.fetchRobolectricWindowRoots
import androidx.compose.runtime.Composable
import android.graphics.Bitmap
import android.graphics.Canvas
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import daylight.core.*
import daylight.store.*
import kotlinx.serialization.json.*
import java.time.ZonedDateTime
import java.util.TimeZone
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Run with DAYLIGHT_SNAPSHOT_MATRIX=1 and :androidApp:recordRoborazziDebug, then
 * :androidApp:verifyRoborazziDebug, both with --tests '*DaylightSnapshotTest*'. In one process with other tests,
 * Compose's shared dispatcher can still wait for a message that Robolectric dropped between them, and pages stop loading.
 * DAYLIGHT_SNAPSHOT_PROFILE optionally shards by device.
 * Filenames omit database identifiers. Layout sizes are the AVD display bounds converted to dp.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-mdpi")
class DaylightSnapshotTest {
    private data class Profile(val name: String, val width: Int, val height: Int)
    private val devices = listOf(Profile("phone", 448, 997), Profile("fold-closed", 443, 994),
        Profile("fold-open", 852, 883), Profile("tablet-landscape", 1280, 800))

    @Test @OptIn(ExperimentalRoborazziApi::class)
    fun screensAndSheets() {
        val full = System.getenv("DAYLIGHT_SNAPSHOT_MATRIX") == "1"
        val profile = System.getenv("DAYLIGHT_SNAPSHOT_PROFILE")
        val previousZone = TimeZone.getDefault()
        val previousEnvironment = SurfaceServices.environment
        SurfaceServices.environment = SurfaceEnvironment(health = { null })
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        try {
            val fixed = ZonedDateTime.parse("2026-12-15T10:29:00Z")
            val app = RuntimeEnvironment.getApplication() as Application
            val env = Environment(now = { kotlinx.datetime.Instant.fromEpochMilliseconds(fixed.toInstant().toEpochMilli()) },
                zone = { kotlinx.datetime.TimeZone.UTC }, systemFirstWeekday = { 2 })
            val model = Planner(app, openTestStore(app, env))
            fun save(command: Command): String {
                val response = model.store.command(command)
                assertTrue(response.toString(), response.succeeded)
                return response.resultId.orEmpty()
            }
            val day = fixed.toLocalDate().toString()
            fun block(time: String, duration: Int) = WorkBlock(date = day, time = time, durationMin = duration)
            val list = save(CreateList("Weekend trip", color = "moss"))
            val errands = save(CreateList("Errands", color = "blue"))
            save(CreateTask("Renew passport photos", listId = errands, deadline = Deadline("2026-12-14")))
            val plants = save(CreateTask("Water plants", block = block("09:00", 45)))
            save(CompleteTasks(listOf(plants), true))
            val task = save(CreateTask("Draft slides", listId = list, block = block("10:00", 60),
                deadline = Deadline(day, "16:00"), steps = listOf("Review brief", "Choose photos", "Cover slide", "Results chart"),
                tags = listOf("planning"), priority = "high"))
            val steps = model.store.readSnapshot().tasks.filter { it.parentId == task }.sortedBy { it.order }
            save(CompleteTasks(steps.take(2).map { it.id }, true))
            save(CreateTask("Call with Priya", listId = list, block = block("10:30", 40)))
            save(CreateTask("Book train tickets", listId = list, block = block("13:00", 35), tags = listOf("travel")))
            save(CreateTask("Pay rent", listId = errands, block = block("15:00", 40)))
            val birthday = save(CreateTask("Mum’s birthday", repeatRule = RepeatRule("yearly", day)))
            val lab = save(CreateTask("Lab record", listId = list, deadline = Deadline("2026-12-18", "17:00"),
                repeatRule = RepeatRule("weekly", "2026-12-18", weekdays = listOf(6))))
            save(CreateTask("Call mum"))
            save(CreateTask("Pick a gift idea"))
            save(CreateTask("Send for review", prerequisites = listOf("Draft slides")))
            save(SaveTemplate(task, "Weekly check-in"))
            val archived = save(CreateList("Old projects", color = "slate"))
            save(EditList(archived, archived = true))
            val trashed = save(CreateTask("Return library books"))
            save(DeleteTasks(listOf(trashed)))
            val starters = TrackStarters.all(day)
            val water = save(SaveTracker(starters.first { it.starterKind == "water" }.copy(checkIn = "pinned")))
            save(SaveTracker(starters.first { it.starterKind == "mood" }.copy(checkIn = "pinned", isPrivate = false)))
            save(SaveTracker(starters.first { it.starterKind == "medication" }.copy(
                name = "Meds", isPrivate = false, checkIn = "pinned", repeatRule = RepeatRule("daily", day, times = listOf("21:00")))))
            save(LogEntry(water, listOf(TrackValue("amount", "5")), at = fixed.toInstant().toEpochMilli()))
            model.refresh()
            model.now = fixed
            model.selectedDate = fixed.toLocalDate()
            model.secure = true
            assertEquals(4, model.children(task).size)
            assertEquals(listOf(task), model.state.tasks.single { it.title == "Send for review" }.blockedBy)
            assertTrue(model.state.tracking!!.trackers.any { it.id == water })
            val fixedDay = model.schedule(model.today)
            assertTrue(fixedDay.overdue.isNotEmpty())
            val events = fixedDay.days.single().events
            assertTrue(events.any { it.done && it.kind == "block" })
            assertTrue(events.any { it.kind == "deadline" })
            assertTrue(events.any { it.start.time == null })
            assertTrue(events.count { it.overlap } >= 2)
            val monday = planWeek(model.today, 2)
            val month = model.today.withDayOfMonth(1)
            // As the page itself reads it: past days and the count of Month come from the shared calculation.
            fun shown(from: java.time.LocalDate, to: java.time.LocalDate) = model.schedule(from, to).recorded(
                model.store.progressAnswer(ProgressRequest("custom", start = from.toString(), end = to.toString())).view!!.current, model.today)
            val calendar = mapOf(
                "plan-day" to (0 to fixedDay),
                "plan-week" to (1 to shown(monday, monday.plusDays(6))),
                "plan-month" to (2 to shown(month, month.plusMonths(1).minusDays(1))),
                "plan-custom" to (3 to model.schedule(model.today, model.today.plusDays(13)))
            )
            // Profile, goals and My progress need two weeks of history, so they have a library of their own.
            val sample = SampleLibrary(app)
            val student = sample.planner(app)
            val goals = student.store.goalList()
            val week = student.store.progressAnswer(ProgressRequest("week")).view
            val ownDay = student.store.progressAnswer(ProgressRequest()).view?.current
            // A project of five levels, Smart Lists and a session have a library of their own too, so the others stay as they are.
            val deep = SampleLibrary(app).apply { deep(); session("running") }
            val planned = deep.planner(app)
            val plan = deep.tasks.getValue("Campus placement plan")
            val smart = planned.store.smartListViews()
            val left = smart.first { it.name == "Quick wins" }
            val found = SearchFilter("practice")
            val project: ProjectView = codec.decodeFromJsonElement(codec.parseToJsonElement(planned.store.project(plan, false)).jsonObject.getValue("project"))
            val own = mapOf<String, @Composable () -> Unit>(
                "results" to { SearchScreen(planned, provided = planned.store.found(found), start = found) },
                "smartLists" to { ListsScreen(planned, smart) },
                "smart" to { SmartListScreen(planned, left.id, left, planned.store.found(left.filter)) },
                "project" to { ProjectScreen(planned, plan, project) },
                "ready" to { ReadyScreen(planned, listOf(deep.tasks.getValue("Percentages"), deep.tasks.getValue("Resume"))) },
                "focus" to { FocusScreen(planned) },
                "welcome" to { WelcomeScreen(student) },
                "profile" to { ProfileScreen(student, goals, ownDay) },
                "editProfile" to { EditProfileScreen(student) },
                "goals" to { GoalsScreen(student, goals) },
                "goal" to { GoalScreen(student, goals.first().id, goals.first()) },
                "editGoal" to { GoalEditorScreen(student, goals.first().id, goals) },
                "newGoal" to { GoalEditorScreen(student, NEW_GOAL, goals) },
                "progress" to { ProgressScreen(student, provided = week) },
                "progressTasks" to { ProgressTasksScreen(student, tasksRoute("planned", ProgressRequest("week")).substringAfter('/'), week) })
            // Read here, because these pages load in the background.
            val library = model.templateShelf("", null)
            val quick = model.store.quickViews()
            val opened = model.store.recentItems()
            val waterMonth = model.store.monthOf(water, java.time.YearMonth.of(2026, 12))
            val template = model.templateView(TemplateUse("placement-preparation"))
            val pages = calendar.keys + listOf("today", "inbox", "lists", "track", "settings", "preferences", "search", "archive",
                "trash", "backup", "memory", "health", "notifications", "templates", "template/placement-preparation", "editTemplate/placement-preparation", "tags", "capacity",
                "list/$list", "task/$task", "tracker/$water", "lock", "picker") + own.keys
            val sheets = listOf("exact-alerts", "allow-notifications", "capture", "newList", "editList/$list", "move", "bulkTags", "addStep/$task", "trackLog/$water", "trackNew", "trackEdit/$water",
                "trackExcuse/$water", "schedule/$task", "deadline/$task", "deadline/$lab", "capture-filled", "capture-more", "capture-fewer", "repeat/$birthday", "alerts/$task", "edit/$task")
            val chosen = System.getenv("DAYLIGHT_SNAPSHOT_ROUTES")?.split(',')
            val names = mapOf("deadline/$lab" to "deadline-repeat")
            fun name(route: String) = names[route] ?: route.substringBefore('/')
            val routes = if (full) (pages + sheets).filter { chosen == null || name(it) in chosen } else listOf("today", "health", "picker")
            val selected = if (!full) devices.take(1) else devices.filter { profile == null || it.name == profile }
            assertTrue("Unknown DAYLIGHT_SNAPSHOT_PROFILE", selected.isNotEmpty())
            for (device in selected) for (theme in listOf("light", "dark")) {
                for (scale in if (full) listOf(1f, 2f) else listOf(1f)) {
                    val options = RoborazziComposeOptions {
                        size(device.width, device.height)
                        fontScale(scale)
                    }
                    for (route in routes) {
                        val sheet = route in sheets
                        val explanation = when (route) {
                            "exact-alerts" -> Explain.Exact
                            "allow-notifications" -> Explain.Notifications
                            else -> null
                        }
                        val page = if (explanation != null) "notifications" else if (sheet) "today" else route
                        model.route = page
                        val modalRoute = when (route) { "bulkTags" -> "tags"; "capture-filled", "capture-more", "capture-fewer" -> "capture"; else -> route }
                        model.selection = if (route == "move" || route == "bulkTags") setOf(task) else emptySet()
                        model.modal = modalRoute.takeIf { sheet }
                        model.creating = null
                        if (route.startsWith("capture-")) model.creation("capture").apply {
                            type("Operating systems assignment friday 5pm")
                            parsed = codec.decodeFromString<ParsedCapture>(model.store.parseInList(this.task.input, list))
                            this.task = this.task.copy(listId = list, priority = "high", work = block("18:00", 90),
                                alerts = listOf(Alert(zone = "UTC", epochMillis = fixed.plusDays(1).withHour(9).withMinute(0).toInstant().toEpochMilli())))
                            if (route == "capture-fewer") allFields = false
                            if (route == "capture-more") this.task = this.task.copy(work = null, open = listOf("Subtasks", "Waits on / Blocks"),
                                waitsOn = listOf(plants), steps = listOf(NewStep("a", "Numericals"), NewStep("b", "CPU scheduling", 1),
                                    NewStep("c", "Round robin", 2), NewStep("d", "Write up")))
                        }
                        val name = name(route)
                        val base = System.getenv("DAYLIGHT_SNAPSHOT_DIR") ?: "src/test/snapshots"
                        val folder = "$base/${device.name}/$theme-${(scale * 100).toInt()}"
                        captureFrame("$folder/$name.png", options, sheet) {
                            DaylightTheme(theme) {
                                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                                        Column(Modifier.widthIn(max = 600.dp).fillMaxSize()) {
                                            key(route) {
                                                if (page in own) own.getValue(page)()
                                                else if (page == "picker") TrackerPicker(model.state.tracking!!.choices(), water) {}
                                                else if (page == "today") TodayScreen(model, fixedDay)
                                                else if (page == "track") TrackScreen(model, quick)
                                                else if (page == "tracker/$water") TrackerDetail(model, water, quick, waterMonth)
                                                else if (page == "notifications") NotificationSettingsScreen({}, model.state.settings,
                                                    AlertStatus(loaded = true, allowed = true, exact = false, hasAlerts = true, coverage = "2027-01-31"))
                                                else if (page == "search") SearchScreen(model, opened = opened)
                                                else if (page == "templates") TemplatesScreen(model, library)
                                                else if (page.startsWith("template/")) TemplateScreen(model, page.substringAfter('/'), template)
                                                else if (page.startsWith("editTemplate/")) TemplateEditorScreen(model, page.substringAfter('/'),
                                                    TemplateLibrary.find(page.substringAfter('/'))!!.template to false)
                                                else if (page in calendar) PlanScreen(model, calendar.getValue(page).first, calendar.getValue(page).second)
                                                else Route(model, page)
                                            }
                                        }
                                    }
                                }
                                if (explanation != null) ExplanationSheet(explanation, {}, {})
                                else if (sheet) SheetContent(model, modalRoute)
                            }
                        }
                    }
                }
            }
        } finally {
            TimeZone.setDefault(previousZone)
            SurfaceServices.environment = previousEnvironment
        }
    }

    /** API 37 PixelCopy can return a transparent buffer for a newly attached static screen.
     * Draw settled native view roots in z order. This also captures the scrim and bottom sheet. */
    @OptIn(ExperimentalRoborazziApi::class, InternalRoborazziApi::class)
    private fun captureFrame(path: String, options: RoborazziComposeOptions, sheet: Boolean,
                             content: @Composable () -> Unit) {
        runWithRoborazziComposeActivity(options, content) { scenario, configured ->
            scenario.setRoborazziContent(configured)
            ShadowLooper.shadowMainLooper().idleFor(900, TimeUnit.MILLISECONDS)
            val roots = fetchRobolectricWindowRoots().map { it.decorView }
            check(roots.isNotEmpty() && (!sheet || roots.size > 1)) { "Window missing in $path" }
            val width = roots.first().width
            val height = roots.first().height
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                for (view in roots) {
                    val at = IntArray(2)
                    view.getLocationOnScreen(at)
                    canvas.save()
                    canvas.translate(at[0].toFloat(), at[1].toFloat())
                    view.draw(canvas)
                    canvas.restore()
                }
                val colors = hashSetOf<Int>()
                for (y in 0 until height step 8) for (x in 0 until width step 8) colors += bitmap.getPixel(x, y)
                check(colors.size > 5) { "Empty capture at $path" }
                bitmap.captureRoboImage(path)
            } finally { bitmap.recycle() }
        }
    }
}
