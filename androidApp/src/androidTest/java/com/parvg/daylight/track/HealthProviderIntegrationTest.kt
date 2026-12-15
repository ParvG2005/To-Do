package com.parvg.daylight.track

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Volume
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.parvg.daylight.MainActivity
import com.parvg.daylight.surfaces.*
import daylight.core.*
import daylight.store.openStore
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Emulator-only integration with the installed Health Connect service. Supply
 * -e healthBase <epoch-ms> -e history true|false after inserting a 250 ml
 * hydration record and a seven-hour sleep session ending at base−5, −60,
 * −96 days from a separate QA package. Hydration starts at each wake time.
 * Only these timestamped fixtures are passed to the planner.
 */
@RunWith(AndroidJUnit4::class)
class HealthProviderIntegrationTest {
    @Test fun providerHonorsHistoryDeduplicatesAndExcludesDaylight() {
        val args=InstrumentationRegistry.getArguments()
        val millis=args.getString("healthBase")?.toLongOrNull()
        assumeTrue("A synthetic second-origin Health Connect fixture is required",millis!=null)
        val base=Instant.ofEpochMilli(requireNotNull(millis))
        val history=args.getString("history").toBoolean()
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val store=openStore(context)
        val expected=if(history) setOf(5,60) else setOf(5)
        val times=listOf(5,60,96).associateBy {base.minus(it.toLong(),ChronoUnit.DAYS).toEpochMilli()}
        fun execute(c:Command):String? {
            val response=codec.parseToJsonElement(store.execute(codec.encodeToString<Command>(c))).jsonObject
            assertTrue("Command failed: "+c::class.simpleName,response.getValue("ok").jsonPrimitive.boolean)
            return response["id"]?.jsonPrimitive?.contentOrNull
        }
        fun book()=requireNotNull(codec.decodeFromString<Snapshot>(store.snapshot()).tracking)
        ActivityScenario.launch(MainActivity::class.java).use {
            runBlocking {
                val gateway=requireNotNull(platformHealth(context))
                val access=gateway.access()
                assertEquals(history,HISTORY in access.granted)
                assertTrue(HealthType.Sleep.read in access.granted)
                assertTrue(HealthType.Water.read in access.granted)
                assertTrue(HealthType.Water.write in access.granted)
                val client=HealthConnectClient.getOrCreate(context)
                val instant=base.minus(4,ChronoUnit.DAYS)
                val own=HydrationRecord(instant,ZoneOffset.UTC,instant.plusSeconds(1),ZoneOffset.UTC,
                    Volume.milliliters(375.0),Metadata.manualEntry("daylight.qa.$millis",1L))
                val ownId=client.insertRecords(listOf(own)).recordIdsList.single()
                try {
                    val origin=client.readRecord(HydrationRecord::class,ownId).record.metadata.dataOrigin.packageName
                    assertEquals(context.packageName,origin)
                    assertTrue(gateway.samples(HealthType.Water,instant.minusSeconds(1),instant.plusSeconds(2))
                        .none {it.sampleId==ownId})
                    for(type in listOf(HealthType.Water,HealthType.Sleep)) {
                        val starter=book().starters.single {it.starterKind==type.kind}
                        val id=requireNotNull(execute(SaveTracker(starter.copy(name="HC QA $millis",healthRead=true))))
                        try {
                            repeat(2) {
                                val found=mutableSetOf<Int>()
                                val ok=gateway.importRecords(HealthLink(id,type,null),base.plusSeconds(60),access,false) {command ->
                                    val fixtures=command.samples.filter {sample ->
                                        val stamp=if(type==HealthType.Water) sample.start else sample.end
                                        val age=times[stamp] ?: return@filter false
                                        found.add(age)
                                        true
                                    }
                                    if(fixtures.isNotEmpty()) execute(command.copy(samples=fixtures))
                                    true
                                }
                                assertTrue(ok)
                                assertEquals("History window for "+type.kind,expected,found)
                                val entries=book().entries.filter {e -> e.trackerId==id && e.deletedAt==null}
                                assertEquals(expected.size,entries.size)
                                assertTrue(entries.all {e -> e.source=="health"})
                                for(e in entries) {
                                    if(type==HealthType.Water) assertEquals(1.0,e.value("amount")!!.toDouble(),0.001)
                                    else assertEquals(420.0,e.value("duration")!!.toDouble(),0.001)
                                }
                            }
                        } finally {
                            execute(DeleteTracker(id))
                            execute(DeleteNow(id,true))
                        }
                    }
                } finally {
                    client.deleteRecords(HydrationRecord::class,listOf(ownId),emptyList())
                }
            }
        }
    }
}
