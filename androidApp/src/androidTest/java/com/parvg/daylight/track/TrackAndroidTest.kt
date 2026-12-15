package com.parvg.daylight.track

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.parvg.daylight.MainActivity
import daylight.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackAndroidTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()

    @Test fun starterQuickLogDetailAndExcuses() {
        val name="Water "+System.nanoTime()
        val model=ui.activity.model
        ui.runOnIdle {model.open("track")}
        ui.onNodeWithContentDescription("Tracker options").performClick()
        ui.onNode(hasText("New tracker") and hasAnyAncestor(isPopup())).performClick()
        ui.onNode(hasText("Water") and isSelected()).assertExists()
        ui.onNodeWithText("Continue").performClick()
        ui.onNodeWithText("Tracker name").performTextReplacement(name)
        ui.onNodeWithText("Done").performClick()
        ui.waitForIdle()
        val id=ui.runOnIdle {model.state.tracking!!.trackers.single {it.name==name}.id}
        try {
            ui.onNodeWithTag("tracker-grid").performScrollToNode(hasTestTag("tracker-tile/"+id))
            ui.onNodeWithTag("tracker-tile/"+id).performClick()
            ui.runOnIdle {assertEquals(1,model.state.tracking!!.stats(id).todayCount)}
            ui.onNodeWithContentDescription("View $name details").performClick()
            ui.onNodeWithText("Month").performClick()
            ui.onNodeWithContentDescription("Previous Month").performClick()
            ui.onNodeWithText("Year").performClick()
            ui.onNodeWithContentDescription("Tracker options").performClick()
            ui.onNode(hasText("Excused days") and hasAnyAncestor(isPopup())).performClick()
            ui.onNodeWithText("Add excused days").performScrollTo().performClick()
            ui.onNodeWithText("Save range").performScrollTo().performClick()
            ui.runOnIdle {assertTrue(model.state.tracking!!.excuses.any {it.trackerId==id})}
            ui.onNodeWithText("Remove").performScrollTo().performClick()
            ui.runOnIdle {assertFalse(model.state.tracking!!.excuses.any {it.trackerId==id})}
        } finally {
            ui.runOnIdle {model.dismiss();model.send(DeleteTracker(id));model.send(DeleteNow(id,true))}
        }
    }

    @Test fun scheduledDoseWithoutAnAlertStillLogsOnce() {
        val model=ui.activity.model
        ui.runOnIdle {
            val starter=model.state.tracking!!.starters.single {it.starterKind=="medication"}.copy(isPrivate=false)
            assertTrue(model.send(SaveTracker(starter)))
            val id=requireNotNull(model.lastId)
            try {
                val saved=model.state.tracking!!.trackers.single {it.id==id}
                assertTrue(model.send(SaveTracker(saved.copy(alerts=emptyList()))))
                val dose=model.state.tracking!!.stats(id).doses.single()
                assertEquals("",dose.alertId)
                val values=listOf(TrackValue("dose","1"),TrackValue("taken","true"),TrackValue("time",dose.time))
                val command=LogEntry(id,values,occurrenceId=dose.occurrenceId,alertId=dose.alertId)
                assertTrue(model.send(command))
                assertTrue(model.send(command))
                assertEquals(1,model.state.tracking!!.entries.count {it.trackerId==id})
                assertEquals(true,model.state.tracking!!.stats(id).doses.single().taken)
                assertFalse(model.send(command.copy(alertId="unknown")))
                model.error=null
            } finally {
                model.send(DeleteTracker(id))
                model.send(DeleteNow(id,true))
            }
        }
    }

    @Test fun chartSummariesUseLocalClockAndChoiceIds() {
        fun entry(value:String,choices:List<String> = emptyList()) = TrackEntry(value,"id",0,"UTC","2026-04-19",
            listOf(TrackValue("f",value,choices)))
        val time=TrackField("f","Time","time")
        val midnight=chartTotal(listOf(entry("23:45"),entry("00:15")),time,"")!!
        assertTrue(midnight<.01 || midnight>1439.99)
        val choices=listOf(entry("",listOf("a","b")),entry("",listOf("b")))
        assertEquals(1.0,chartTotal(choices,time.copy(type="multi"),"a")!!,.001)
        assertEquals(2.0,chartTotal(choices,null,"")!!,.001)
        assertNull(chartTotal(emptyList(),time,""))
    }
}
