package com.parvg.daylight.surfaces

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ExerciseSessionRecord as Workout
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.MenstruationFlowRecord as Flow
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Volume
import daylight.core.*
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit.DAYS
import kotlin.reflect.KClass

internal const val HISTORY = HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY
internal const val BACKGROUND = HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND

internal enum class HealthType(val kind: String, val record: KClass<out Record>) {
    Fitness("fitness", Workout::class),
    Sleep("sleep", SleepSessionRecord::class),
    Period("period", Flow::class),
    Water("water", HydrationRecord::class);

    val read get() = HealthPermission.getReadPermission(record)
    val write get() = HealthPermission.getWritePermission(record)

    companion object {
        fun forKind(kind: String?) = entries.find { it.kind == kind }
    }
}

internal data class Access(val granted: Set<String>, val optional: Set<String>) {
    fun request(type: HealthType, read: Boolean, write: Boolean) = buildSet {
        if (read) { add(type.read); addAll(optional) }
        if (write) add(type.write)
    }
    fun canRead(type: HealthType, background: Boolean) =
        type.read in granted && (!background || BACKGROUND in granted)
}

internal interface HealthGateway {
    suspend fun access(): Access
    suspend fun samples(type: HealthType, start: Instant, end: Instant): List<HealthSample>
    suspend fun write(record: Record)
}

internal fun platformHealth(context: Context): HealthGateway? {
    if (HealthConnectClient.getSdkStatus(context) != HealthConnectClient.SDK_AVAILABLE) return null
    return AndroidHealth(HealthConnectClient.getOrCreate(context), context.packageName)
}

private class AndroidHealth(private val client: HealthConnectClient, private val packageName: String) : HealthGateway {
    override suspend fun access() = Access(client.permissionController.getGrantedPermissions(), buildSet {
        val features = client.features
        if (features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_HISTORY) ==
            HealthConnectFeatures.FEATURE_STATUS_AVAILABLE) add(HISTORY)
        if (features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND) ==
            HealthConnectFeatures.FEATURE_STATUS_AVAILABLE) add(BACKGROUND)
    })

    override suspend fun samples(type: HealthType, start: Instant, end: Instant) = buildList {
        val range = TimeRangeFilter.between(start, end)
        var cursor: String? = null
        do {
            val page = client.readRecords(ReadRecordsRequest(type.record, range, pageToken = cursor))
            for (record in page.records) record.sample(packageName)?.let(::add)
            cursor = page.pageToken
        } while (cursor != null)
    }

    override suspend fun write(record: Record) {
        client.insertRecords(listOf(record))
    }
}

internal fun workoutType(type: Int): String = when (type) {
    Workout.EXERCISE_TYPE_RUNNING, Workout.EXERCISE_TYPE_RUNNING_TREADMILL -> "run"
    Workout.EXERCISE_TYPE_WALKING -> "walk"
    Workout.EXERCISE_TYPE_BIKING, Workout.EXERCISE_TYPE_BIKING_STATIONARY -> "cycle"
    Workout.EXERCISE_TYPE_STRENGTH_TRAINING, Workout.EXERCISE_TYPE_WEIGHTLIFTING -> "strength"
    Workout.EXERCISE_TYPE_YOGA -> "yoga"
    Workout.EXERCISE_TYPE_SWIMMING_POOL, Workout.EXERCISE_TYPE_SWIMMING_OPEN_WATER -> "swim"
    else -> "other"
}

internal fun workoutCode(value: String?) = when (value) {
    "run" -> Workout.EXERCISE_TYPE_RUNNING
    "walk" -> Workout.EXERCISE_TYPE_WALKING
    "cycle" -> Workout.EXERCISE_TYPE_BIKING
    "strength" -> Workout.EXERCISE_TYPE_STRENGTH_TRAINING
    "yoga" -> Workout.EXERCISE_TYPE_YOGA
    "swim" -> Workout.EXERCISE_TYPE_SWIMMING_POOL
    else -> Workout.EXERCISE_TYPE_OTHER_WORKOUT
}

internal fun Record.sample(packageName: String): HealthSample? {
    if (metadata.dataOrigin.packageName == packageName) return null
    fun item(start: Instant, end: Instant, value: String) =
        HealthSample(metadata.id, start.toEpochMilli(), end.toEpochMilli(), value)
    return when (this) {
        is Workout -> item(startTime, endTime, workoutType(exerciseType))
        is SleepSessionRecord -> item(startTime, endTime, "")
        is HydrationRecord -> item(startTime, endTime, volume.inMilliliters.toString())
        is Flow -> item(time, time, when (flow) {
            Flow.FLOW_LIGHT -> "light"
            Flow.FLOW_HEAVY -> "heavy"
            else -> "medium"
        })
        else -> null
    }
}

internal fun TrackEntry.toHealthRecord(tracker: Tracker): Record? {
    if (tracker.id != trackerId || !tracker.healthWrite || tracker.archived || tracker.deletedAt != null ||
        source != "manual" || deletedAt != null) return null
    val metadata = Metadata.manualEntry("daylight.$id", history.size.toLong() + 1)
    val timestamp = Instant.ofEpochMilli(at)
    val zoneId = ZoneId.of(zone)
    fun offset(time: Instant) = zoneId.rules.getOffset(time)
    fun choice(name: String) = values.find { it.fieldId == name }?.choices?.firstOrNull()
    return when (tracker.starterKind) {
        "fitness" -> {
            val duration = value("duration")?.toDoubleOrNull()?.takeIf { it > 0 } ?: return null
            val start = timestamp.minusMillis((duration * 60_000).toLong())
            Workout(start, offset(start), timestamp, offset(timestamp), metadata, workoutCode(choice("workout")))
        }
        "period" -> {
            val flow = when (choice("flow")) {
                "light" -> Flow.FLOW_LIGHT
                "medium" -> Flow.FLOW_MEDIUM
                "heavy" -> Flow.FLOW_HEAVY
                else -> return null // None and Spotting are not menstrual flow records.
            }
            Flow(timestamp, offset(timestamp), metadata, flow)
        }
        "sleep" -> {
            val date = LocalDate.parse(day)
            val bed = LocalTime.parse(value("bed") ?: return null)
            val wake = LocalTime.parse(value("wake") ?: return null)
            val start = date.minusDays(if (bed > wake) 1 else 0).atTime(bed).atZone(zoneId).toInstant()
            val end = date.atTime(wake).atZone(zoneId).toInstant()
            if (start >= end) return null
            SleepSessionRecord(start, offset(start), end, offset(end), metadata)
        }
        "water" -> {
            val unit = tracker.fields.find { it.id == "amount" }?.unit ?: return null
            val ml = TrackMath.convert(value("amount")?.toDoubleOrNull() ?: return null, unit, "ml")
            // Health Connect requires a strictly positive interval, even for a single glass.
            val end = timestamp.plusMillis(1)
            HydrationRecord(timestamp, offset(timestamp), end, offset(end), Volume.milliliters(ml), metadata)
        }
        else -> null
    }
}

internal data class HealthLink(val id: String, val type: HealthType, val through: Long?)

internal suspend fun HealthGateway.importRecords(
    link: HealthLink, now: Instant, access: Access, background: Boolean, save: (ImportHealth) -> Boolean
): Boolean {
    if (!access.canRead(link.type, background)) return false
    val earliest = now.minus(if (HISTORY in access.granted) 90L else 30L, DAYS)
    // Re-read the boundary to merge sleep spans and daily flow, including late records.
    // The 30/90-day window only bounds the first import. Later runs resume from the last import point,
    // however long the app was away, because Health Connect keeps serving data after the first grant.
    val cursor = link.through?.let { Instant.ofEpochMilli(it).minus(2, DAYS) }
    val start = cursor?.takeIf { it < now } ?: earliest
    val records = samples(link.type, start, now).filterNot { it.own }.distinctBy { it.sampleId }
    return records.isEmpty() || save(ImportHealth(link.id, records))
}
