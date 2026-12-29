package com.parvg.daylight

import android.app.Application
import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import daylight.core.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*

/** What a walkthrough of the whole app found on 29 Dec 2026. Now is Tuesday 15 Dec 2026, 10:29. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w411dp-h1200dp-mdpi")
class WalkthroughScreenTest : ScreenTest("2026-12-15T10:29:00Z") {
    private val day = "2026-12-15"
    private fun named(title: String) = planner.state.tasks.single { it.title == title && it.deletedAt == null }
    private fun block(time: String?, minutes: Int = 60, date: String = day) = WorkBlock(date = date, time = time, durationMin = minutes)
    private fun type(text: String) = ui.onNodeWithTag("capture-title").performTextInput(text)

    // ---- Add another

    private fun another(text: String) { type(text); tap("Add another") }

    @Test fun aDayTypedInOneTitleIsNotCarriedToTheNext() {
        show("today")
        ui.runOnIdle { planner.sheet("capture") }
        another("Dentist friday 5pm-6pm")
        another("Client call tomorrow 3-4pm")
        another("Buy milk")
        assertEquals(listOf("2026-12-18 17:00 60", "2026-12-16 15:00 60"), listOf("Dentist", "Client call").map { named(it).blocks.single().run { "$date $time $durationMin" } })
        assertTrue(named("Buy milk").run { blocks.isEmpty() && deadline == null })
    }

    @Test fun aChosenDayIsCarriedAndGivesWayToATypedOne() {
        show("today")
        ui.runOnIdle { planner.sheet("capture") }
        tap(WORK_ON_IT); tap("Tomorrow")
        another("Read paper")
        another("Lab 3-4pm")
        another("Client call friday 3-4pm")
        another("Notes")
        assertEquals(listOf("2026-12-16 11:00", "2026-12-16 15:00", "2026-12-18 15:00", "2026-12-16 null"),
            listOf("Read paper", "Lab", "Client call", "Notes").map { named(it).blocks.single().run { "$date $time" } })
    }

    @Test fun theOpenedDayIsCarriedWithoutItsHour() {
        ui.runOnUiThread { planner.selectedDate = java.time.LocalDate.parse("2026-12-17"); planner.selectedTime = "09:00"; planner.sheet("captureDate") }
        show("plan")
        another("Lab")
        another("Report")
        assertEquals(listOf("2026-12-17 09:00", "2026-12-17 null"), listOf("Lab", "Report").map { named(it).blocks.single().run { "$date $time" } })
    }
}
