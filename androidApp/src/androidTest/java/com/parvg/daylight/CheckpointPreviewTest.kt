package com.parvg.daylight

import android.app.UiModeManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import daylight.core.Environment
import daylight.store.openTestStore
import java.io.File
import java.util.Base64
import java.util.zip.ZipFile
import kotlinx.coroutines.cancel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CheckpointPreviewTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val ui = createAndroidComposeRule<ComponentActivity>()

    private val persona = InstrumentationRegistry.getArguments().getString("persona", "grad-student")
        .also { require(it.matches(Regex("[a-z0-9]+(-[a-z0-9]+)*"))) }
    private val world = File(instrumentation.targetContext.filesDir, "$persona-public.daylight")

    // Match the archive's theme before launching the host
    // so SyncAppearance doesn't recreate the activity after setContent.
    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        private val mode = instrumentation.targetContext.getSystemService(UiModeManager::class.java)
        override fun before() {
            org.junit.Assume.assumeTrue("Requires a local checkpoint and public persona",
                (persona == "empty" || world.isFile) &&
                (File(world.parentFile, "preview-api.key").isFile ||
                    (File(world.parentFile, "model.litertlm").isFile && File(world.parentFile, "tokenizer.json").isFile)) &&
                File(world.parentFile, "$persona-prompts.json").isFile)
            val appearance = if (persona == "empty") "system" else ZipFile(world).use { archive ->
                val settings = requireNotNull(archive.getEntry("settings.json"))
                archive.getInputStream(settings).bufferedReader().use {
                    JSONObject(it.readText()).optString("appearance", "system")
                }
            }
            mode.setApplicationNightMode(when (appearance) {
                "light" -> UiModeManager.MODE_NIGHT_NO
                "dark" -> UiModeManager.MODE_NIGHT_YES
                else -> UiModeManager.MODE_NIGHT_AUTO
            })
        }
        override fun after() = mode.setApplicationNightMode(UiModeManager.MODE_NIGHT_AUTO)
    }).around(ui)

    private fun stream(line: String) {
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "\n$line\n") })
    }

    @Test fun previewGradStudentRequests() {
        val app = ui.activity.application as CheckpointApp
        val initialInferences = app.successfulInferences
        val store = openTestStore(app, Environment())
        if (persona != "empty") {
            val receipt = JSONObject(store.restoreBackup(Base64.getEncoder().encodeToString(world.readBytes()), true))
            check(receipt.getBoolean("ok")) { receipt.optString("error") }
            check(!receipt.getBoolean("includesPrivate") && receipt.getInt("tasks") > 0) {
                "Expected a non-empty public world for $persona"
            }
        }
        val prefs = app.getSharedPreferences("assistant", 0)
        val prior = prefs.all
        val m = ui.runOnUiThread { Planner(app, store) }
        try {
            if (persona == "empty") {
                check(m.state.tasks.isEmpty() && m.state.lists.isEmpty() && m.state.tracking?.trackers.isNullOrEmpty())
            } else check(m.state.tasks.isNotEmpty()) { "No tasks restored for $persona" }
            ui.runOnUiThread {
                m.pro.activate(ProPlan.MONTH)
                m.pro.setHidden(false)
            }
            ui.setContent { DaylightTheme(m.state.settings.appearance) { AppShell(m) } }
            ui.onNodeWithTag("assistant-orb").assertIsDisplayed().performClick()
            ui.onNodeWithTag("assistant-window").assertIsDisplayed()
            val prompts = File(app.filesDir, "$persona-prompts.json")
            val rows = JSONArray(prompts.readText())
            require(rows.length() > 0) { "No prompts for $persona" }
            val requests = List(rows.length()) { i ->
                (rows.get(i) as String).also { require(it.isNotBlank()) }
            }
            stream("$persona · ${m.state.tasks.size} tasks")
            for ((index, request) in requests.withIndex()) {
                stream("${index + 1}/${requests.size} $request")
                ui.runOnIdle {
                    check(m.modal == "assistant" && m.pro.assistantEnabled)
                    m.assistant.input = request
                    m.assistant.submit()
                }
                ui.waitUntil(120_000) {
                    !m.assistant.busy && (m.assistant.pending != null || m.assistant.problem != null)
                }
                val summary = ui.runOnIdle {
                    val preview = m.assistant.pending
                    if (preview == null) {
                        check(m.assistant.input == request) { "The failed request should remain editable" }
                        m.assistant.problem.orEmpty()
                    }
                    else buildString {
                        append(preview.outcome)
                        if (preview.message.isNotBlank()) append(" · ${preview.message}")
                        for (card in preview.cards) {
                            append(" · ${card.title}")
                            if (card.meta.isNotBlank()) append(" (${card.meta})")
                            if (card.items.isNotEmpty()) append(" [${card.items.joinToString()}]")
                        }
                        if (preview.destructive) append(" · ${preview.confirmLabel}")
                    }
                }
                stream(summary)
                Thread.sleep(500) // Keep the result visible without blocking the UI thread.
                // Cancel every proposal so the next request sees the original world.
                ui.runOnIdle { m.assistant.clear() }
            }
            check(app.successfulInferences > initialInferences || (persona == "empty" && app.completedDecodes > 0)) { "No local model response for $persona" }
        } finally {
            ui.runOnUiThread {
                m.dismiss()
                m.viewModelScope.cancel()
                prefs.edit().apply {
                    for (key in listOf("hidden", "demo-active", "demo-plan")) {
                        when (val old = prior[key]) {
                            is Boolean -> putBoolean(key, old)
                            is String -> putString(key, old)
                            else -> remove(key)
                        }
                    }
                }.apply()
            }
        }
    }
}
