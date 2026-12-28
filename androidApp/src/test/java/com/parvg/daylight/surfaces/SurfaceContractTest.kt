package com.parvg.daylight.surfaces

import androidx.health.connect.client.records.ExerciseSessionRecord as Workout
import androidx.health.connect.client.records.MenstruationFlowRecord as Flow
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.HydrationRecord
import daylight.core.*
import java.time.*
import java.util.Locale
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class SurfaceContractTest {
    @Test fun midnightUsesTheNextLocalDateOnBothDstTransitions() {
        val zone = ZoneId.of("America/New_York")
        fun at(day: String) = java.time.Clock.fixed(LocalDate.parse(day).atStartOfDay(zone).toInstant(), zone)
        assertEquals(Duration.ofHours(23), midnightDelay(at("2026-03-08")))
        assertEquals(Duration.ofHours(25), midnightDelay(at("2026-11-01")))
        assertEquals(Duration.ofHours(24), midnightDelay(at("2026-07-01")))
    }

    @Test fun grantsAndOptionalFeaturesArePerTypeAndDirection() {
        val type = HealthType.Water
        val access = Access(setOf(type.read), setOf(HISTORY, BACKGROUND))
        assertEquals(setOf(type.read, HISTORY, BACKGROUND), access.request(type, read = true, write = false))
        assertEquals(setOf(type.write), access.request(type, read = false, write = true))
        assertFalse(access.canRead(HealthType.Sleep, false))
        assertFalse(access.canRead(type, true))
        assertTrue(access.canRead(type, false))
        assertNull(HealthType.forKind("weight"))
        assertNull(HealthType.forKind("steps"))
    }

    @Test fun historyRevocationBackgroundAndOriginFiltering() = runTest {
        val now = Instant.parse("2026-11-11T09:00:00Z")
        val ranges = mutableListOf<Duration>()
        val type = HealthType.Water
        val source = object : HealthGateway {
            override suspend fun access() = error("Explicit test grants")
            override suspend fun write(record: Record) = error("No writes while importing")
            override suspend fun samples(type: HealthType, start: Instant, end: Instant): List<HealthSample> {
                ranges += Duration.between(start, end)
                val water = HealthSample("other", 1, 2, "250")
                return listOf(water, water, water.copy(sampleId = "daylight", own = true))
            }
        }
        val upserts = mutableMapOf<String, HealthSample>()
        suspend fun sync(grants: Set<String>, background: Boolean = false, through: Long? = null) =
            source.importRecords(HealthLink("water", type, through), now, Access(grants, emptySet()), background) {
                assertEquals(1, it.samples.size)
                it.samples.forEach { item -> upserts[item.sampleId] = item }
                true
            }
        assertFalse(sync(emptySet()))
        assertFalse(sync(setOf(type.read), true))
        assertTrue(sync(setOf(type.read)))
        assertTrue(sync(setOf(type.read, HISTORY, BACKGROUND), true))
        assertTrue(sync(setOf(type.read), through = now.minusSeconds(86_400).toEpochMilli()))
        assertEquals(listOf(30L, 90L, 3L), ranges.map { it.toDays() })
        assertEquals(setOf("other"), upserts.keys)
    }

    @Test fun allWorkoutAliasesRoundTripToCanonicalTypes() {
        val aliases = mapOf(Workout.EXERCISE_TYPE_RUNNING_TREADMILL to "run",
            Workout.EXERCISE_TYPE_BIKING_STATIONARY to "cycle", Workout.EXERCISE_TYPE_SWIMMING_OPEN_WATER to "swim",
            Workout.EXERCISE_TYPE_WEIGHTLIFTING to "strength", Workout.EXERCISE_TYPE_WALKING to "walk",
            Workout.EXERCISE_TYPE_YOGA to "yoga", Workout.EXERCISE_TYPE_OTHER_WORKOUT to "other")
        aliases.forEach { (code, name) ->
            assertEquals(name, workoutType(code))
            assertEquals(name, workoutType(workoutCode(name)))
        }
    }

    @Test fun privateAndUnavailableTrackersCannotAppearOrQuickLog() {
        val public = Tracker("water", "Water", listOf(TrackField("amount", "Amount", "count")))
        val data = TrackData(listOf(public, public.copy(id = "hidden", isPrivate = true),
            public.copy(id = "archive", archived = true), public.copy(id = "trash", deletedAt = 1)),
            emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        assertEquals(listOf(public), data.choices())
        assertTrue((data.widgetTracker(public.id) as WidgetTracker.Public).quick)
        assertEquals(WidgetTracker.Locked, data.widgetTracker("hidden"))
        for (id in listOf("archive", "trash", "gone")) assertEquals(WidgetTracker.Missing, data.widgetTracker(id))
    }

    @Test fun privateItemsAreCountedWithoutNamesAndOccurrenceCompletionIsScoped() {
        val hidden = TaskList("secret", "Sensitive", "blue", "lock", isPrivate = true)
        val snapshot = Snapshot(listOf(hidden), listOf(Task("a", "Meeting"), Task("b", "Secret", listId = hidden.id)),
            emptyList(), emptyList(), Preferences(timeFormat = "12"), false, false, 1, false, emptyList())
        val event = PlanEvent("a", "a@2026-11-11T15:00", "deadline", null, Deadline("2026-11-11", "15:00"),
            0, false, false, listOf("blocking"), 0, "open")
        val day = DayPlan("2026-11-11", 0, 60, 0, 1, 0, 1, 1, listOf(event,
            event.copy(taskId = "b", occurrenceId = null), event.copy(locked = true, taskId = "private")))
        val plan = Plan(listOf(day), 0, 60, 0, 1, 0, 1, 1, emptyList(), listOf(event))
        val data = projectDay(snapshot, plan, ZoneOffset.UTC, true, Locale.US)
        assertEquals(1, data.hidden)
        assertEquals("3 PM", data.tasks.single().time)
        // A task that waits on others opens in the app, and the widget never overrides that.
        assertTrue(data.tasks.single().waiting)
        assertEquals(CompleteTasks(listOf("a"), true, occurrenceId = event.occurrenceId), data.tasks.single().complete())
        assertFalse(projectDay(snapshot, plan.copy(overdue = listOf(event.copy(blockedBy = emptyList()))), ZoneOffset.UTC, true, Locale.US)
            .tasks.single().waiting)
        assertFalse(data.toString().contains("Secret"))
        val military = projectDay(snapshot.copy(settings = Preferences(timeFormat = "24")), plan,
            ZoneOffset.UTC, false, Locale.US)
        assertEquals("15:00", military.tasks.single().time)
    }
}
