package com.parvg.daylight

import android.os.Bundle
import android.os.Trace
import android.widget.Button
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.lifecycleScope
import com.parvg.daylight.alerts.DaylightAlerts
import com.parvg.daylight.track.TrackScreen
import com.parvg.daylight.track.TrackerDetail
import daylight.core.*
import daylight.scheduler.AlarmEvent
import daylight.store.openStore
import daylight.store.skipName
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString

/** Only compiled into the separately installed, non-debuggable benchmark app. */
class BenchmarkActivity : ComponentActivity() {
    private val model by viewModels<Planner>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(packageName == "com.parvg.daylight.benchmark")
        marker("Preparing")
        lifecycleScope.launch {
            if (intent.getBooleanExtra("seed", false)) {
                withContext(Dispatchers.IO) { seed() }
                marker("Seeded")
            } else {
                check(model.state.tasks.size == 10_000)
                check(model.state.tasks.count { it.repeatRule != null } == 200)
                check(model.state.tracking?.entries?.size == 1826)
                // Let the initial SQL observer and application alarm registration settle.
                withContext(Dispatchers.IO) { DaylightAlerts.update(applicationContext) }
                marker("Run measurements") {
                    it.isEnabled = false
                    lifecycleScope.launch(Dispatchers.IO) { measureScreens() }
                }
            }
        }
    }

    private fun marker(label: String, action: ((Button) -> Unit)? = null) {
        setContentView(Button(this).apply {
            text = label
            contentDescription = label
            if (action != null) setOnClickListener { action(this) }
        })
    }

    private fun seed() {
        openStore(this).skipName() // Create the regular SQLDelight schema in the benchmark sandbox, past the question about a name.
        val today = LocalDate.now()
        openOrCreateDatabase("daylight.db", MODE_PRIVATE, null).use { db ->
            db.beginTransaction()
            try {
                db.compileStatement("INSERT OR REPLACE INTO entity(key,payload) VALUES (?,?)").use { stmt ->
                    fun put(key: String, value: String) {
                        stmt.bindString(1, key)
                        stmt.bindString(2, value)
                        stmt.executeInsert()
                    }
                    repeat(10_000) { i ->
                        val id = "task-$i"
                        val rule = if (i < 200) RepeatRule("weekly", today.minusDays(i % 7L).toString(),
                            times = listOf("%02d:00".format(java.util.Locale.ROOT, 7 + i % 14))) else null
                        val task = Task(id, "Task $i", order = i, repeatRule = rule,
                            alerts = if (rule == null) emptyList() else listOf(Alert("initial-$i", "occurrence")),
                            deadline = if (rule == null) Deadline(today.plusDays(i % 365L).toString()) else null)
                        put("task:$id", codec.encodeToString(task))
                    }
                    val water = TrackStarters.all(today.toString()).single { it.starterKind == "water" }
                    put("tracker:water", codec.encodeToString(water.copy(id = "water",
                        revisions = listOf(GoalRevision(today.minusDays(1825).toString(), water.goal)))))
                    repeat(1826) { i ->
                        val id = "entry-$i"
                        val date = today.minusDays(i.toLong())
                        val entry = TrackEntry(id, "water", date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
                            "UTC", date.toString(), listOf(TrackValue("amount", "8")))
                        put("entry:$id", codec.encodeToString(entry))
                    }
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }

    // A single blocking worker owns both ends of each Perfetto slice. It waits until
    // Compose has drawn the populated page, excluding the next page's setup.
    private fun measureScreens() {
        val today = model.today
        val week = planWeek(today, model.state.settings.firstWeekday)
        val month = today.withDayOfMonth(1)
        for (page in listOf("Today", "Week", "Month", "Custom92", "Track", "TrackerDetail")) {
            val drawn = CountDownLatch(1)
            Trace.beginSection("Daylight$page")
            try {
                val plan = when (page) {
                    "Today" -> model.schedule(today)
                    "Week" -> model.schedule(week, week.plusDays(6))
                    "Month" -> model.schedule(month, month.plusMonths(1).minusDays(1))
                    "Custom92" -> model.schedule(today, today.plusDays(91)).also { check(it.days.size == 92) }
                    else -> null
                }
                runOnUiThread {
                    setContentView(ComposeView(this).apply {
                        setContent {
                            DaylightTheme {
                                Box(Modifier.fillMaxSize().drawWithContent { drawContent(); drawn.countDown() }) {
                                    when (page) {
                                        "Today" -> TodayScreen(model, plan)
                                        "Week" -> PlanScreen(model, 1, plan)
                                        "Month" -> PlanScreen(model, 2, plan)
                                        "Custom92" -> PlanScreen(model, 3, plan)
                                        "Track" -> TrackScreen(model)
                                        "TrackerDetail" -> TrackerDetail(model, "water")
                                    }
                                }
                            }
                        }
                    })
                }
                check(drawn.await(20, TimeUnit.SECONDS)) { "No draw for $page" }
            } finally { Trace.endSection() }
        }
        Trace.beginSection("DaylightReconcile")
        try {
            check(runBlocking { DaylightAlerts.update(applicationContext, AlarmEvent.CLOCK) })
            check(DaylightAlerts.state.value.scheduled > 0)
        } finally { Trace.endSection() }
        runOnUiThread { marker("Measurements complete") }
    }
}
