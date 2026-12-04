// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.health

import android.content.Context
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Energy
import dev.tuxfoo.forge.model.*
import java.time.Instant
import java.time.ZoneId
import kotlin.reflect.KClass

class HealthRepo(private val context: Context) {

    private val client by lazy { HealthConnectClient.getOrCreate(context) }

    fun sdkStatus(): Int = HealthConnectClient.getSdkStatus(context)
    fun isAvailable(): Boolean = sdkStatus() == HealthConnectClient.SDK_AVAILABLE

    val writePermissions = setOf(
        HealthPermission.getWritePermission(ExerciseSessionRecord::class),
        HealthPermission.getWritePermission(ActiveCaloriesBurnedRecord::class),
        HealthPermission.getWritePermission(TotalCaloriesBurnedRecord::class),
        HealthPermission.getWritePermission(HeartRateRecord::class),
    )

    val readPermissions = setOf(
        HealthPermission.getReadPermission(WeightRecord::class),
        HealthPermission.getReadPermission(HeightRecord::class),
        HealthPermission.getReadPermission(BodyFatRecord::class),
        HealthPermission.getReadPermission(RestingHeartRateRecord::class),
        HealthPermission.getReadPermission(BasalMetabolicRateRecord::class),
        HealthPermission.getReadPermission(Vo2MaxRecord::class),
        // Weight / VO2max can be older than the default 30-day read window.
        HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY,
    )

    /** Reading body metrics only; asked for whenever the user taps "Grant". */
    fun readOnlyPermissions(): Set<String> = readPermissions

    /** Reads + writes; asked for when the user turns on Health Connect sync. */
    fun allPermissions(): Set<String> = writePermissions + readPermissions

    suspend fun grantedPermissions(): Set<String> = try {
        if (isAvailable()) client.permissionController.getGrantedPermissions() else emptySet()
    } catch (e: Exception) {
        Log.w(TAG, "getGrantedPermissions failed", e)
        emptySet()
    }

    // ---------------- reads ----------------

    private suspend fun <T : Record> latest(type: KClass<T>, granted: Set<String>): T? {
        if (HealthPermission.getReadPermission(type) !in granted) return null
        return try {
            client.readRecords(
                ReadRecordsRequest(
                    recordType = type,
                    timeRangeFilter = TimeRangeFilter.before(Instant.now()),
                    ascendingOrder = false,
                    pageSize = 1,
                )
            ).records.firstOrNull()
        } catch (e: Exception) {
            Log.w(TAG, "read latest ${type.simpleName} failed", e)
            null
        }
    }

    /** Reads the body metrics used for calorie maths. Missing values stay null. */
    suspend fun readProfile(): HealthProfile {
        if (!isAvailable()) return HealthProfile()
        val g = grantedPermissions()
        return HealthProfile(
            weightKg = latest(WeightRecord::class, g)?.weight?.inKilograms,
            heightCm = latest(HeightRecord::class, g)?.height?.inMeters?.times(100),
            bodyFatPct = latest(BodyFatRecord::class, g)?.percentage?.value,
            restingHr = latest(RestingHeartRateRecord::class, g)?.beatsPerMinute?.toInt(),
            bmrKcalPerDay = latest(BasalMetabolicRateRecord::class, g)?.basalMetabolicRate?.inKilocaloriesPerDay,
            vo2Max = latest(Vo2MaxRecord::class, g)?.vo2MillilitersPerMinuteKilogram,
            readAtEpochMs = System.currentTimeMillis(),
        )
    }

    // ---------------- writes ----------------

    private fun ids(sessionId: Long) = mapOf(
        "session" to "forge_session_$sessionId",
        "active" to "forge_active_$sessionId",
        "total" to "forge_total_$sessionId",
        "hr" to "forge_hr_$sessionId",
    )

    private val device = Device(type = Device.TYPE_WATCH, manufacturer = "Core Devices", model = "Pebble")

    /**
     * Writes (or updates, via clientRecordId upsert) the session and its calories / HR.
     * Returns a short human-readable result.
     */
    suspend fun writeSession(s: CompletedSession, hr: List<HrSample>, settings: Settings): String {
        check(isAvailable()) { "Health Connect not available" }
        val granted = client.permissionController.getGrantedPermissions()
        // HR must be written by Forge together with the session: apps such as Everfit only treat
        // heart rate as part of an activity when it comes from the same app as the session.
        val required = listOf(
            HealthPermission.getWritePermission(ExerciseSessionRecord::class),
            HealthPermission.getWritePermission(HeartRateRecord::class),
        )
        if (!granted.containsAll(required)) throw SecurityException("Exercise / heart rate write permission not granted")

        val ids = ids(s.sessionId)
        val version = System.currentTimeMillis()
        fun meta(key: String) = Metadata.activelyRecorded(device = device, clientRecordId = ids.getValue(key), clientRecordVersion = version)

        val start = Instant.ofEpochSecond(s.start)
        val end = Instant.ofEpochSecond(maxOf(s.end, s.start + 1))
        val zone = ZoneId.systemDefault().rules.getOffset(start)

        fun session(withSegments: Boolean) = ExerciseSessionRecord(
            startTime = start, startZoneOffset = zone,
            endTime = end, endZoneOffset = zone,
            metadata = meta("session"),
            exerciseType = exerciseType(s.type),
            title = s.title,
            notes = "Forge for Pebble · ${s.calories.method}",
            segments = if (withSegments) hcSegments(s) else emptyList(),
            // Only a rating the user actually gave; an unrated class leaves the field empty.
            rateOfPerceivedExertion = s.rpe?.toFloat(),
        )

        val extra = mutableListOf<Record>()
        val written = mutableListOf("session")
        if (HealthPermission.getWritePermission(ActiveCaloriesBurnedRecord::class) in granted && s.calories.activeKcal > 0.5) {
            extra += ActiveCaloriesBurnedRecord(
                startTime = start, startZoneOffset = zone, endTime = end, endZoneOffset = zone,
                energy = Energy.kilocalories(s.calories.activeKcal), metadata = meta("active"),
            )
            written += "${s.calories.activeKcal.toInt()} kcal"
        }
        if (settings.writeTotalCalories &&
            HealthPermission.getWritePermission(TotalCaloriesBurnedRecord::class) in granted && s.calories.totalKcal > 0.5
        ) {
            extra += TotalCaloriesBurnedRecord(
                startTime = start, startZoneOffset = zone, endTime = end, endZoneOffset = zone,
                energy = Energy.kilocalories(s.calories.totalKcal), metadata = meta("total"),
            )
        }
        val hrSamples = hr.filter { it.ts in s.start..s.end }.distinctBy { it.ts }.sortedBy { it.ts }
        if (hrSamples.isNotEmpty()) {
            extra += HeartRateRecord(
                startTime = start, startZoneOffset = zone, endTime = end, endZoneOffset = zone,
                samples = hrSamples.map { HeartRateRecord.Sample(Instant.ofEpochSecond(it.ts), it.bpm.toLong()) },
                metadata = meta("hr"),
            )
            written += "HR"
        }

        try {
            client.insertRecords(listOf(session(true)) + extra)
        } catch (e: IllegalArgumentException) {
            // Segment types are validated against the exercise type; fall back to a plain session.
            Log.w(TAG, "insert with segments rejected, retrying without", e)
            client.insertRecords(listOf(session(false)) + extra)
        }
        return written.joinToString(" + ")
    }

    suspend fun deleteSession(sessionId: Long) {
        if (!isAvailable()) return
        val ids = ids(sessionId)
        val types = mapOf(
            ExerciseSessionRecord::class to "session",
            ActiveCaloriesBurnedRecord::class to "active",
            TotalCaloriesBurnedRecord::class to "total",
            HeartRateRecord::class to "hr",
        )
        types.forEach { (type, key) ->
            try {
                client.deleteRecords(type, recordIdsList = emptyList(), clientRecordIdsList = listOf(ids.getValue(key)))
            } catch (e: Exception) {
                Log.w(TAG, "delete ${type.simpleName} failed", e)
            }
        }
    }

    private fun exerciseType(t: ActivityType) = when (t) {
        ActivityType.HIIT -> ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING
        ActivityType.STRENGTH -> ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING
        ActivityType.YOGA -> ExerciseSessionRecord.EXERCISE_TYPE_YOGA
        ActivityType.PILATES -> ExerciseSessionRecord.EXERCISE_TYPE_PILATES
        ActivityType.CALISTHENICS -> ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS
        ActivityType.STRETCHING -> ExerciseSessionRecord.EXERCISE_TYPE_STRETCHING
        ActivityType.OTHER -> ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT
        ActivityType.SPIN -> ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY
        ActivityType.DANCE -> ExerciseSessionRecord.EXERCISE_TYPE_DANCING
    }

    private fun workSegmentType(t: ActivityType) = when (t) {
        ActivityType.HIIT -> ExerciseSegment.EXERCISE_SEGMENT_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING
        ActivityType.YOGA -> ExerciseSegment.EXERCISE_SEGMENT_TYPE_YOGA
        ActivityType.PILATES -> ExerciseSegment.EXERCISE_SEGMENT_TYPE_PILATES
        ActivityType.STRETCHING -> ExerciseSegment.EXERCISE_SEGMENT_TYPE_STRETCHING
        ActivityType.SPIN -> ExerciseSegment.EXERCISE_SEGMENT_TYPE_BIKING_STATIONARY
        else -> ExerciseSegment.EXERCISE_SEGMENT_TYPE_OTHER_WORKOUT
    }

    /** Only meaningful when the workout was paused: active stretches plus PAUSE segments. */
    private fun hcSegments(s: CompletedSession): List<ExerciseSegment> {
        if (s.segments.none { it.paused }) return emptyList()
        return s.segments.filter { it.end > it.start }.map { seg ->
            ExerciseSegment(
                startTime = Instant.ofEpochSecond(seg.start),
                endTime = Instant.ofEpochSecond(seg.end),
                segmentType = if (seg.paused) ExerciseSegment.EXERCISE_SEGMENT_TYPE_PAUSE else workSegmentType(s.type),
            )
        }
    }

    companion object {
        private const val TAG = "ForgeHealth"
    }
}
