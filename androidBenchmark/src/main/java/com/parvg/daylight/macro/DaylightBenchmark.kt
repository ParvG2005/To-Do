package com.parvg.daylight.macro

import android.content.Intent
import androidx.benchmark.macro.*
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** On the primary AVD, interpret results as indicative and retain the Perfetto traces. */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalMetricApi::class, ExperimentalMacrobenchmarkApi::class)
class DaylightBenchmark {
    @get:Rule val benchmark = MacrobenchmarkRule()

    companion object {
        private const val APP = "com.parvg.daylight.benchmark"
        private const val HARNESS = "$APP/com.parvg.daylight.BenchmarkActivity"

        @BeforeClass @JvmStatic fun prepareLibrary() {
            val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
            device.executeShellCommand("pm grant $APP android.permission.POST_NOTIFICATIONS")
            device.executeShellCommand("am start -S -n $HARNESS --ez seed true")
            check(device.wait(Until.hasObject(By.desc("Seeded")), 45_000)) { "Fixture was not installed" }
            device.executeShellCommand("am force-stop $APP")
        }
    }

    @Test fun coldLaunch() = benchmark.measureRepeated(
        packageName = APP,
        metrics = listOf(StartupTimingMetric()),
        iterations = 3,
        startupMode = StartupMode.COLD,
        compilationMode = CompilationMode.None(),
        setupBlock = { pressHome() }
    ) {
        startActivityAndWait(Intent().setClassName(APP, "com.parvg.daylight.MainActivity"))
    }

    @Test fun populatedScreensAndAlerts() = benchmark.measureRepeated(
        packageName = APP,
        metrics = listOf("Today", "Week", "Month", "Custom92", "Track", "TrackerDetail", "Reconcile")
            .map { TraceSectionMetric("Daylight$it", TraceSectionMetric.Mode.First) },
        iterations = 3,
        compilationMode = CompilationMode.None(),
        setupBlock = {
            device.executeShellCommand("am start -n $HARNESS -f 0x10008000")
            check(device.wait(Until.hasObject(By.desc("Run measurements")), 40_000)) { "No populated fixture" }
        }
    ) {
        device.findObject(By.desc("Run measurements")).click()
        check(device.wait(Until.hasObject(By.desc("Measurements complete")), 60_000)) { "No completed draw" }
    }
}
