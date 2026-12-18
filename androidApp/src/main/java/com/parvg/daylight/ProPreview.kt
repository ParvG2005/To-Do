package com.parvg.daylight

import android.content.Context
import androidx.compose.runtime.*

internal enum class ProPlan(val label: String, val price: String) {
    YEAR("Yearly", "$19.99 / year"),
    MONTH("Monthly", "$1.99 / month")
}

/** Local only. Preview access can never confer an entitlement on a release build. */
internal class ProPreview(app: Context) {
    val reserved = mutableStateMapOf<Any, androidx.compose.ui.geometry.Rect>()
    private val prefs = app.getSharedPreferences("assistant", Context.MODE_PRIVATE)
    private fun savedPlan() = ProPlan.entries.find { it.name == prefs.getString("demo-plan", null) }
    var plan by mutableStateOf(if (BuildConfig.DEBUG && prefs.getBoolean("demo-active", false)) savedPlan() else null)
        private set
    val active get() = BuildConfig.DEBUG && plan != null
    /** Daylight Local is a tester build of the on-device assistant: it is on without the Pro demo. */
    val assistantEnabled get() = BuildConfig.ASSISTANT_FOR_TESTERS || active
    var hideOrb by mutableStateOf(prefs.getBoolean("hidden", false))
        private set
    var message by mutableStateOf<String?>(null)
        private set
    /** Where the orb rests, as fractions of the free page area. At the bottom it docks beside the capture bar. */
    var orbPosition by mutableStateOf(snapOrb(androidx.compose.ui.geometry.Offset(prefs.getFloat("x", 1f), prefs.getFloat("y", 1f))))
        private set
    /** Window bounds of the space the capture bar leaves for a docked orb, while that bar is on screen. */
    var dock by mutableStateOf<androidx.compose.ui.geometry.Rect?>(null)

    fun placeOrb(position: androidx.compose.ui.geometry.Offset) {
        orbPosition = position
        prefs.edit().putFloat("x", position.x).putFloat("y", position.y).apply()
    }

    fun setHidden(value: Boolean) {
        hideOrb = value
        prefs.edit().putBoolean("hidden", value).apply()
    }

    fun activate(choice: ProPlan) {
        if (!BuildConfig.DEBUG) return
        prefs.edit().putString("demo-plan", choice.name).putBoolean("demo-active", true).apply()
        plan = choice
        message = "Pro demo activated. No payment was made."
    }

    fun restore() {
        if (!BuildConfig.DEBUG) return
        plan = savedPlan()
        prefs.edit().putBoolean("demo-active", active).apply()
        message = if (active) "Pro demo restored." else "No active demo subscription on this device."
    }

    fun deactivate(lapsed: Boolean) {
        if (!BuildConfig.DEBUG) return
        plan = null
        prefs.edit().apply {
            putBoolean("demo-active", false)
            if (lapsed) remove("demo-plan")
        }.apply()
        message = if (lapsed) "Pro demo expired. Your tasks are unchanged." else "Access cleared. Restore Purchases to resume the demo."
    }
}
