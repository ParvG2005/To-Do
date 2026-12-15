package com.parvg.daylight.surfaces

import android.app.Application
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasContentDescription
import androidx.glance.testing.unit.hasTextEqualTo
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "en-rUS")
class WidgetLayoutTest {
    private val context get() = RuntimeEnvironment.getApplication() as Application
    private val day = WidgetDay((1..7).map { WidgetTask("$it", null, "Task $it", "$it PM") }, 3, 0)

    @Test fun mediumTodayUsesThreeRowsAndForcedLight() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(300.dp, 154.dp))
        provideComposable { WidgetContent(context, WidgetKind.TODAY, WidgetData("light", day), 12) }
        onNode(hasTextEqualTo("Today · 7 left")).assertExists()
        onNode(hasContentDescription("Complete Task 3")).assertExists()
        onNode(hasTextEqualTo("Task 4")).assertDoesNotExist()
        onNode(hasTextEqualTo("Capture")).assertExists()
        assertFalse(widgetDark("light", true))
    }

    @Test fun largeTodayUsesSixRowsAndForcedDark() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(300.dp, 320.dp))
        provideComposable { WidgetContent(context, WidgetKind.TODAY, WidgetData("dark", day), 12) }
        onNode(hasTextEqualTo("3 of 10 done")).assertExists()
        onNode(hasContentDescription("Complete Task 6")).assertExists()
        onNode(hasTextEqualTo("Task 7")).assertDoesNotExist()
        assertTrue(widgetDark("dark", false))
    }

    @Test fun privateTrackerIsJustALock() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(146.dp, 146.dp))
        provideComposable { WidgetContent(context, WidgetKind.TRACKER, WidgetData("dark", tracker = WidgetTracker.Locked), 13) }
        onNode(hasTextEqualTo("Private")).assertExists()
        onNode(hasTextEqualTo("Water")).assertDoesNotExist()
        onNode(hasTextEqualTo("Choose a tracker")).assertDoesNotExist()
    }

    @Test fun publicTrackerReportsProgress() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(146.dp, 146.dp))
        val water = WidgetTracker.Public("water", "Water", "water", "moss", 5.0, 8.0, true)
        provideComposable { WidgetContent(context, WidgetKind.TRACKER, WidgetData("light", tracker = water), 13) }
        onNode(hasTextEqualTo("Water")).assertExists()
        onNode(hasTextEqualTo("5 of 8")).assertExists()
    }

    @Test fun captureIsOneTap() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(146.dp, 62.dp))
        provideComposable { WidgetContent(context, WidgetKind.CAPTURE, WidgetData("dark"), 14) }
        onNode(hasTextEqualTo("Capture…")).assertExists()
    }
}
