package com.parvg.daylight.track

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.parvg.daylight.MainActivity
import com.parvg.daylight.R
import daylight.core.*
import daylight.scheduler.AlarmDevice
import daylight.scheduler.AlarmReconciler
import daylight.store.AlarmLedger
import daylight.store.AlarmRow
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser
import java.util.Base64

@RunWith(AndroidJUnit4::class)
class BackupBoundaryTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val app get()=instrumentation.targetContext

    @Test fun autoBackupOnlyIncludesPlannerDatabaseForBothTransports() {
        assertTrue(app.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP!=0)
        val rules=mutableListOf<Triple<String,String,String>>()
        app.resources.getXml(R.xml.data_extraction_rules).use {xml ->
            var transport=""
            while(xml.next()!=XmlPullParser.END_DOCUMENT) {
                if(xml.eventType!=XmlPullParser.START_TAG) continue
                when(xml.name) {
                    "cloud-backup","device-transfer" -> transport=xml.name
                    "include" -> rules.add(Triple(transport,xml.getAttributeValue(null,"domain"),xml.getAttributeValue(null,"path")))
                }
            }
        }
        assertEquals(listOf(Triple("cloud-backup","database","daylight.db"),
            Triple("device-transfer","database","daylight.db")),rules)
        assertTrue(app.getDatabasePath("daylight.db").isFile)
    }

    private fun picker(action:String,uri:Uri,button:String) {
        // Exercise the system picker contract and a genuine ContentResolver stream
        // without relying on a particular OEM DocumentsUI implementation.
        val filter=IntentFilter(action).apply {addCategory(Intent.CATEGORY_OPENABLE);addDataType("*/*")}
        val result=Instrumentation.ActivityResult(Activity.RESULT_OK,Intent().setData(uri))
        val monitor=instrumentation.addMonitor(filter,result,true)
        try {
            ui.onNodeWithText(button).performScrollTo().performClick()
            ui.waitUntil(5000L) {monitor.hits==1}
        } finally {instrumentation.removeMonitor(monitor)}
    }

    @Test fun documentProvidersExportInspectAndRejectCorruptInputWithoutReplacingData() {
        val model=ui.activity.model
        val resolver=app.contentResolver
        val item=ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME,"Daylight-${System.nanoTime()}.daylight")
            put(MediaStore.Downloads.MIME_TYPE,"application/vnd.parvg.daylight")
            put(MediaStore.Downloads.IS_PENDING,1)
        }
        val uri=requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,item))
        try {
            ui.runOnIdle {model.open("backup")}
            picker(Intent.ACTION_CREATE_DOCUMENT,uri,"Export all data")
            ui.waitUntil(15000L) {ui.onAllNodesWithText("Export saved.").fetchSemanticsNodes().isNotEmpty()}
            val bytes=requireNotNull(resolver.openInputStream(uri)).use {it.readBytes()}
            val manifest=codec.parseToJsonElement(model.store.inspectBackup(Base64.getEncoder().encodeToString(bytes))).jsonObject
            assertTrue(manifest.getValue("ok").jsonPrimitive.boolean)
            assertFalse(manifest.getValue("includesPrivate").jsonPrimitive.boolean)
            picker(Intent.ACTION_OPEN_DOCUMENT,uri,"Restore from file")
            ui.waitUntil(15000L) {ui.onAllNodesWithText("Replace all Daylight data?").fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithText("Cancel").performClick()
            val before=ui.runOnIdle {model.state.tasks.map {it.id}}
            requireNotNull(resolver.openOutputStream(uri,"wt")).use {it.write("incomplete".toByteArray())}
            picker(Intent.ACTION_OPEN_DOCUMENT,uri,"Restore from file")
            ui.waitUntil(15000L) {model.error!=null}
            ui.onNodeWithText("Replace all Daylight data?").assertDoesNotExist()
            ui.runOnIdle {
                assertEquals(before,model.state.tasks.map {it.id})
                model.error=null
            }
        } finally {resolver.delete(uri,null,null)}
    }

    @Test fun restoredLedgerSkipsMissedAlertsAndRecoversFromOneFailedReschedule() {
        val now=System.currentTimeMillis()
        val old=Delivery("task","previous","a",now-60000,"Stale")
        val next=Delivery("task","next","b",now+3600000,"Future")
        val pending=mutableListOf(AlarmRow(old.key,old.fireAt,false,1),AlarmRow(next.key,next.fireAt,false,2))
        var posted=0
        var fail=true
        val ledger=object:AlarmLedger {
            override fun pending()=pending.toList()
            override fun record(row:AlarmRow){pending.add(row)}
            override fun remove(row:AlarmRow){pending.remove(row)}
            override fun clear(){pending.clear()}
            override fun deliveries(rows:List<AlarmRow>)=if(rows.any {it.key==old.key}) listOf(old) else emptyList()
        }
        val device=object:AlarmDevice {
            override fun exists(row:AlarmRow)=false
            override fun cancel(row:AlarmRow)=Unit
            override fun schedule(row:AlarmRow):Boolean {
                if(fail) throw IllegalStateException("Unavailable")
                return false
            }
            override fun post(delivery:Delivery) {posted++}
        }
        val work=AlertWork(candidates=listOf(next))
        val adapter=AlarmReconciler(ledger,device)
        val zone=ui.activity.model.store.alertZone()
        val restored=adapter.apply(work,zone,now,true,false,false)
        assertTrue(restored.rebuilt)
        assertTrue(restored.failures.containsKey(next.key))
        assertTrue(pending.isEmpty())
        fail=false
        val retry=adapter.apply(work,zone,now,true,false,true)
        assertTrue(retry.failures.isEmpty())
        assertEquals(next.key,pending.single().key)
        assertEquals(0,posted)
    }
}
