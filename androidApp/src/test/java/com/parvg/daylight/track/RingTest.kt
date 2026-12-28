package com.parvg.daylight.track

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The ring of a tracker with a goal of 8. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class RingTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun itMovesByTheLoggedAmountAndASecondLogTakesOver() {
        var total by mutableStateOf(2.0)
        var share = 0f
        ui.mainClock.autoAdvance = false
        ui.setContent { share = ringShare(total, 8.0).value }
        ui.mainClock.advanceTimeBy(100)
        assertEquals("It starts where it stands", .25f, share, 0f)
        total = 4.0; Snapshot.sendApplyNotifications()
        ui.mainClock.advanceTimeBy(100)
        val between = share
        assertTrue("$between", between > .25f && between < .5f)
        // The second log comes during the first: it goes on from there and never past the end.
        total = 6.0; Snapshot.sendApplyNotifications()
        ui.mainClock.advanceTimeByFrame(); ui.mainClock.advanceTimeByFrame()
        assertTrue("$share after $between", share in between..<.75f)
        repeat(100) { ui.mainClock.advanceTimeByFrame(); assertTrue("$share", share <= .75f) }
        assertEquals(.75f, share, .001f)
        // Undo runs backwards, and more than the goal fills it once.
        total = 4.0; Snapshot.sendApplyNotifications()
        ui.mainClock.advanceTimeBy(3000)
        assertEquals(.5f, share, .001f)
        total = 12.0; Snapshot.sendApplyNotifications()
        ui.mainClock.advanceTimeBy(3000)
        assertEquals(1f, share, .001f)
    }
}

/** The same with "Remove animations" on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class StillRingTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>(object : MotionDurationScale { override val scaleFactor = 0f })

    @Test fun theEndIsThereAtOnce() {
        var total by mutableStateOf(2.0)
        var share = 0f
        ui.mainClock.autoAdvance = false
        ui.setContent { share = ringShare(total, 8.0).value }
        ui.mainClock.advanceTimeByFrame()
        total = 4.0; Snapshot.sendApplyNotifications()
        repeat(3) { ui.mainClock.advanceTimeByFrame() }
        assertEquals(.5f, share, 0f)
    }
}
