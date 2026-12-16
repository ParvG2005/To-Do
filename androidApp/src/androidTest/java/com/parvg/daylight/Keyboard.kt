package com.parvg.daylight

import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat.Type
import kotlin.math.abs

/**
 * Waits until the sheet content tagged [tag] has finished moving for the soft keyboard.
 *
 * Focusing a field (a sheet's own requestFocus, performTextInput or performTextReplacement) or hiding the
 * keyboard returns before the layout moves: the window receives the keyboard's target inset at once, but the
 * sheet follows only through an insets animation that starts a few hundred milliseconds later (longer after a
 * cold boot) and that Compose idling does not track. A sheet's controls then move by the keyboard's height
 * (about 720 px on the Fold), so a click aimed at their old position lands elsewhere and does nothing.
 *
 * Settled means the IME-padded content ends at the keyboard's final top edge, or at the navigation bar when the
 * keyboard is hidden.
 */
fun ComposeTestRule.awaitKeyboardSettled(tag: String) = waitUntil(10_000) {
    val node = onAllNodesWithTag(tag).fetchSemanticsNodes().singleOrNull() ?: return@waitUntil false
    val view = (node.root as ViewRootForTest).view
    val floor = runOnUiThread {
        val insets = ViewCompat.getRootWindowInsets(view) ?: return@runOnUiThread null
        view.height - maxOf(insets.getInsets(Type.ime()).bottom, insets.getInsets(Type.navigationBars()).bottom)
    } ?: return@waitUntil false
    abs(node.boundsInWindow.bottom - floor) < 1f
}
