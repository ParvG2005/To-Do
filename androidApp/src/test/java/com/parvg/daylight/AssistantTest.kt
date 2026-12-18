package com.parvg.daylight

import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssistantTest {
    @Test fun demoNeverGrantsReleaseAccessAndLapseCannotBeRestored() {
        val app = RuntimeEnvironment.getApplication()
        val demo = ProPreview(app)
        // Daylight Local is a tester build: the assistant is on without the demo, which stays a separate state.
        assertEquals(BuildConfig.ASSISTANT_FOR_TESTERS, demo.assistantEnabled)
        assertFalse(demo.active)
        demo.activate(ProPlan.MONTH)
        if (!BuildConfig.DEBUG) {
            assertFalse(demo.active)
            return
        }
        assertEquals(ProPlan.MONTH, demo.plan)
        demo.setHidden(true)
        val restarted = ProPreview(app)
        assertTrue(restarted.active)
        assertTrue(restarted.hideOrb)
        restarted.deactivate(lapsed = false)
        assertFalse(restarted.active)
        restarted.restore()
        assertEquals(ProPlan.MONTH, restarted.plan)
        restarted.deactivate(lapsed = true)
        restarted.restore()
        assertFalse(restarted.active)
        assertFalse(ProPreview(app).active)
    }

    @Test fun orbKeepsRelativePositionAndStaysInBounds() {
        assertEquals(Offset(0f, 1f), dragOrb(Offset(.2f, .8f), Offset(-500f, 300f), 100f, 220f))
        assertEquals(Offset(.75f, .25f), dragOrb(Offset(.5f, .5f), Offset(25f, -100f), 100f, 400f))
        assertEquals(Offset.Zero, dragOrb(Offset(.5f, .5f), Offset(20f, -200f), 0f, 0f))
        val action = Rect(80f, 200f, 360f, 500f)
        assertEquals(Offset(300f, 500f), freeOrbPosition(Offset(300f, 480f), 300f, 580f, 56f, listOf(action)))
        assertEquals(Offset(24f, 360f), freeOrbPosition(Offset(75f, 360f), 300f, 580f, 56f, listOf(action)))
    }

    @Test fun destructiveCardCountsItemsAndKeepsTheExactPreviewToken() {
        val json = """{"request":"Clear completed","outcome":"propose","token":"opaque","cards":[{"title":"Delete · 2 completed tasks","destructive":true,"items":["Check figures","Check appendix"]}]}"""
        val preview = proposal(json)
        assertEquals(json, preview.raw)
        assertEquals("Delete 2 tasks", preview.confirmLabel)
        assertTrue(preview.destructive)
    }

    @Test fun malformedAndRefusedAnswersCannotBecomeProposals() {
        assertTrue(runCatching { proposal("""{"outcome":"propose","cards":[{"title":"Test"}]}""") }.isFailure)
        assertTrue(runCatching { proposal("""{"outcome":"refuse","cards":[{"title":"Test"}]}""") }.isFailure)
        assertTrue(proposal("""{"outcome":"clarify","message":"Which list?"}""").cards.isEmpty())
    }
}
