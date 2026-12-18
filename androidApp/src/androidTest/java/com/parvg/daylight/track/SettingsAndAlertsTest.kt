package com.parvg.daylight.track

import com.parvg.daylight.keepPhrases

import android.content.ContentValues
import android.content.Intent
import android.provider.MediaStore
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.parvg.daylight.MainActivity
import daylight.core.*
import kotlinx.serialization.json.*
import java.util.Base64
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsAndAlertsTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()

    @Test fun preferencesAndMemoryScreensUseCurrentSettings() {
        val model=ui.activity.model
        ui.runOnIdle {model.open("settings")}
        ui.onNodeWithText("Daily capacity").performScrollTo().performClick()
        ui.waitUntil(10000L) {model.route=="capacity"}
        ui.onNodeWithText("Save capacity").performScrollTo().assertIsEnabled()
        ui.runOnIdle {model.back()}
        ui.waitUntil(10000L) {model.route=="settings"}
        ui.onNodeWithText("Memory").performScrollTo().performClick()
        ui.waitUntil(10000L) {model.route=="memory"}
        ui.onNodeWithText("Pause learning").assertExists()
        ui.onNodeWithText("Forget all").performScrollTo().performClick()
        ui.onNodeWithText("Forget all?").assertExists()
        ui.onNodeWithText("Cancel").performClick()
    }

    @Test fun changedDefaultsOnlyAffectNewAnchorsAndSurviveExport() {
        val model=ui.activity.model
        val defaults=model.state.settings.alertDefaults
        fun setOffset(offset:Int?)=SetAlertDefaults(offset,defaults.dateTime,defaults.blockMin,defaults.allDayTime,
            defaults.urgent,defaults.quiet,defaults.quietFrom,defaults.quietTo,defaults.banner,defaults.recurringMin)
        val ids=mutableListOf<String>()
        fun create():Task {
            val date=model.today.plusDays(3).toString()
            assertTrue(model.send(CreateTask("Default offset",deadline=Deadline(date,"18:00"))))
            val id=requireNotNull(model.lastId)
            ids.add(id)
            return requireNotNull(model.item(id))
        }
        try {
            ui.runOnIdle {
                assertTrue(model.send(setOffset(-5)))
                create()
                model.open("notifications")
            }
            ui.waitUntil(10000L) {ui.onAllNodesWithText("Timed deadline · 5 min before".keepPhrases()).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithText("Timed deadline · 5 min before".keepPhrases()).performScrollTo().performClick()
            ui.onNodeWithText("15 min before").performClick()
            ui.waitUntil(10000L) {model.state.settings.alertDefaults.timedMin == -15}
            ui.runOnIdle {
                assertEquals(-15,create().alerts.single().offsetMin)
                assertEquals(-5,model.item(ids.first())!!.alerts.single().offsetMin)
            }
            val exported=codec.parseToJsonElement(model.store.exportBackup(false,"test")).jsonObject
            val raw=Base64.getDecoder().decode(exported.getValue("data").jsonPrimitive.content)
            java.util.zip.ZipInputStream(raw.inputStream()).use {zip ->
                while(true) {
                    val file=zip.nextEntry ?: error("Settings are missing from the export")
                    if(file.name!="settings.json") continue
                    val settings=codec.decodeFromString<Preferences>(zip.readBytes().decodeToString())
                    assertEquals(-15,settings.alertDefaults.timedMin)
                    break
                }
            }
        } finally {
            ui.runOnIdle {
                model.send(setOffset(defaults.timedMin))
                if(ids.isNotEmpty()) {
                    model.send(DeleteTasks(ids))
                    ids.forEach {model.send(DeleteNow(it,true))}
                }
            }
        }
    }

    @Test fun openingDaylightFileInspectsBeforeReplacingAnything() {
        val model=ui.activity.model
        val resolver=model.app.contentResolver
        val backup=codec.parseToJsonElement(model.store.exportBackup(false,"test")).jsonObject
        val data=Base64.getDecoder().decode(backup.getValue("data").jsonPrimitive.content)
        val marker="Restore guard "+System.nanoTime()
        val item=ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME,"Daylight-test-${System.nanoTime()}.daylight")
            put(MediaStore.Downloads.MIME_TYPE,"application/vnd.parvg.daylight")
            put(MediaStore.Downloads.IS_PENDING,1)
        }
        val uri=requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,item))
        var created:String?=null
        try {
            requireNotNull(resolver.openOutputStream(uri)).use {it.write(data)}
            ui.runOnIdle {
                assertTrue(model.send(CreateTask(marker)))
                created=model.lastId
                model.receive(Intent(Intent.ACTION_VIEW,uri))
            }
            ui.waitUntil(15000L) {
                ui.onAllNodesWithText("Replace all Daylight data?").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText("Cancel").performClick()
            ui.runOnIdle { assertEquals(marker,model.item(created)?.title) }
        } finally {
            resolver.delete(uri,null,null)
            ui.runOnIdle {
                created?.let {id ->
                    model.send(DeleteTasks(listOf(id)))
                    model.send(DeleteNow(id,true))
                }
            }
        }
    }

    @Test fun explicitDeadlineAlertReplacesDefault() {
        val model=ui.activity.model
        val id=ui.runOnIdle {
            assertTrue(model.send(CreateTask("Alert test",deadline=Deadline(model.today.plusDays(2).toString(),"12:00"))))
            requireNotNull(model.lastId).also {model.sheet("alerts/$it")}
        }
        try {
            ui.onNodeWithText("Add alert").performClick()
            ui.onNodeWithText("Before").performClick()
            ui.onNodeWithText("Save").performClick()
            ui.runOnIdle {
                val alert=model.item(id)!!.alerts.single {it.kind=="normal"}
                assertEquals("deadline",alert.anchor)
                assertFalse(alert.isDefault)
                assertEquals(-10,alert.offsetMin)
            }
        } finally {
            ui.runOnIdle {
                model.dismiss()
                model.send(DeleteTasks(listOf(id)))
                model.send(DeleteNow(id,true))
            }
        }
    }
}
