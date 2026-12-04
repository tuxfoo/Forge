// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.workout

import android.util.Log
import dev.tuxfoo.forge.calc.CalorieEngine
import dev.tuxfoo.forge.calc.Timeline
import dev.tuxfoo.forge.data.Store
import dev.tuxfoo.forge.health.HealthRepo
import dev.tuxfoo.forge.model.*
import dev.tuxfoo.forge.pebble.Protocol
import dev.tuxfoo.forge.pebble.WatchLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * Records sessions from watch events and turns finished ones into Health Connect entries.
 * All state goes through [Store] immediately so a killed process can pick up where it left off.
 */
class SessionRecorder(
    private val store: Store,
    private val health: HealthRepo,
    private val watch: WatchLink,
    private val scope: CoroutineScope,
) {
    private val finalizeLock = Mutex()
    private var lastLiveSentMs = 0L

    fun person(): CalorieEngine.Person {
        val s = store.settings.value
        val p = store.profile.value
        return CalorieEngine.Person(
            sex = s.sex,
            ageYears = (LocalDate.now().year - s.birthYear).coerceIn(12, 100),
            weightKg = p.weightKg ?: s.fallbackWeightKg,
            heightCm = p.heightCm ?: s.fallbackHeightCm,
            bodyFatPct = p.bodyFatPct,
            restingHr = p.restingHr,
            bmrKcalPerDay = p.bmrKcalPerDay,
            vo2Max = p.vo2Max,
        )
    }

    private fun titleFor(classId: Int, type: ActivityType): String =
        store.findClass(classId)?.name ?: type.label

    /** Called from the PebbleKit2 listener. Must be quick: persist, then hand off async work. */
    fun onWatchMessage(cmd: Int, sessionId: Long, ev: WatchEvent, classId: Int, actType: Int, hr: List<HrSample>) {
        when (cmd) {
            Protocol.CMD_HELLO -> scope.launch { onHello() }

            Protocol.CMD_START -> {
                if (store.history.value.any { it.sessionId == sessionId }) return
                val type = ActivityType.fromCode(actType)
                store.updateActive(sessionId) { cur ->
                    cur?.copy(classId = classId, type = type, title = titleFor(classId, type))
                        ?: ActiveSession(sessionId, classId, type, titleFor(classId, type), events = listOf(ev))
                }
            }

            Protocol.CMD_PAUSE, Protocol.CMD_RESUME -> {
                if (store.history.value.any { it.sessionId == sessionId }) return
                store.updateActive(sessionId) { cur ->
                    val base = cur ?: ActiveSession(sessionId, 0, ActivityType.OTHER, ActivityType.OTHER.label)
                    if (base.events.any { it.cmd == ev.cmd && it.ts == ev.ts }) base
                    else base.copy(events = base.events + ev)
                }
            }

            Protocol.CMD_HR -> {
                // Live slices during the class and the full log before FINISH use the same message;
                // newer values for a slot replace older ones. Watch data is never dropped: the watch
                // deletes its copy once the phone has acked FINISH.
                if (hr.isEmpty()) return
                if (store.history.value.any { it.sessionId == sessionId }) {
                    scope.launch { mergeLateHr(sessionId, hr) }
                    return
                }
                store.updateActive(sessionId) { cur ->
                    val base = cur ?: placeholder(sessionId, classId, actType)
                    base.copy(hr = (hr + base.hr).distinctBy { it.ts }.sortedBy { it.ts })
                }
                scope.launch { sendLive(sessionId) }
            }

            Protocol.CMD_FINISH -> {
                if (store.history.value.any { it.sessionId == sessionId }) {
                    scope.launch { finalize(sessionId, ev.ts) }
                    return
                }
                store.updateActive(sessionId) { cur ->
                    // Rebuild a session the phone lost (e.g. discarded here, or START never seen).
                    val base = cur ?: placeholder(sessionId, classId, actType)
                    val typed = if (base.classId == 0 && classId != 0) {
                        val type = ActivityType.fromCode(actType)
                        base.copy(classId = classId, type = type, title = titleFor(classId, type))
                    } else base
                    typed.copy(events = typed.events + ev)
                }
                scope.launch { finalize(sessionId, ev.ts) }
            }

            Protocol.CMD_DISCARD -> store.updateActive(sessionId) { null }
        }
    }

    private fun placeholder(sessionId: Long, classId: Int, actType: Int): ActiveSession {
        val type = if (classId != 0) ActivityType.fromCode(actType) else ActivityType.OTHER
        return ActiveSession(sessionId, classId, type, if (classId != 0) titleFor(classId, type) else type.label)
    }

    /** HR for a class that was already saved (e.g. "Save now" on the phone, then the watch finished). */
    private suspend fun mergeLateHr(sessionId: Long, hr: List<HrSample>) = finalizeLock.withLock {
        val c = store.history.value.firstOrNull { it.sessionId == sessionId } ?: return@withLock
        val old = store.hrLog(sessionId)
        val merged = (hr + old).distinctBy { it.ts }.sortedBy { it.ts }
        if (merged.size == old.size) return@withLock
        store.saveHrLog(sessionId, merged)
        val updated = c.copy(calories = CalorieEngine.calculate(person(), c.type, c.segments, merged, c.type.metForEffort(c.rpe)))
        store.upsertCompleted(updated)
        if (updated.syncState == SyncState.SYNCED) syncToHealth(updated)
    }

    private suspend fun onHello() {
        watch.pushClasses(store.classes.value)
        // Re-sync live numbers if the watch app was reopened mid-workout.
        store.active.value.forEach { sendLive(it.sessionId, force = true) }
    }

    fun liveCalories(a: ActiveSession, nowS: Long = System.currentTimeMillis() / 1000): CalorieResult {
        val segments = Timeline.build(a.sessionId, nowS, a.events)
        return CalorieEngine.calculate(person(), a.type, segments, a.hr, a.type.metForEffort(null))
    }

    private suspend fun sendLive(sessionId: Long, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastLiveSentMs < 10_000) return
        val a = store.active.value.firstOrNull { it.sessionId == sessionId } ?: return
        val r = liveCalories(a)
        lastLiveSentMs = now
        store.updateActive(sessionId) { it?.copy(lastLiveKcal = r.activeKcal.roundToInt()) }
        watch.sendLive(sessionId, r.activeKcal.roundToInt(), r.avgHr)
    }

    private suspend fun finalize(sessionId: Long, endTs: Long) = finalizeLock.withLock {
        // Already saved: a retried FINISH, or the class was saved early with "Save now" on the
        // phone. Extend it to the watch's real end time if needed, then repeat the result.
        store.history.value.firstOrNull { it.sessionId == sessionId }?.let { done ->
            var c = done
            if (endTs > done.end && done.recorded == null) {   // the user's edited times win
                val pauses = done.segments.filter { it.paused }.flatMap {
                    listOf(WatchEvent(Protocol.CMD_PAUSE, it.start), WatchEvent(Protocol.CMD_RESUME, it.end))
                }
                val segments = Timeline.build(done.start, endTs, pauses)
                c = done.copy(
                    end = endTs,
                    segments = segments,
                    activeSeconds = Timeline.activeSeconds(segments),
                    calories = CalorieEngine.calculate(person(), done.type, segments, store.hrLog(sessionId), done.type.metForEffort(done.rpe)),
                )
                store.upsertCompleted(c)
                if (c.syncState == SyncState.SYNCED) c = syncToHealth(c)
            }
            watch.sendResult(sessionId, c.calories.activeKcal.roundToInt(), resultMessage(c))
            return@withLock
        }
        val a = store.active.value.firstOrNull { it.sessionId == sessionId } ?: return@withLock

        refreshProfileQuietly()
        val segments = Timeline.build(a.sessionId, endTs, a.events)
        val calories = CalorieEngine.calculate(person(), a.type, segments, a.hr, a.type.metForEffort(null))

        var completed = CompletedSession(
            sessionId = sessionId,
            title = a.title,
            type = a.type,
            start = a.sessionId,
            end = endTs,
            activeSeconds = Timeline.activeSeconds(segments),
            segments = segments,
            calories = calories,
            // Never written automatically: the user writes it from the home screen or History.
            syncState = SyncState.LOCAL,
        )
        store.saveHrLog(sessionId, a.hr)   // log first: a saved summary always has its log
        store.upsertCompleted(completed)
        store.updateActive(sessionId) { null }

        watch.sendResult(sessionId, calories.activeKcal.roundToInt(), resultMessage(completed))
    }

    private fun resultMessage(c: CompletedSession) = when (c.syncState) {
        SyncState.SYNCED -> "Saved in Forge + Health Connect"
        else -> "Saved in Forge"
    }

    suspend fun refreshProfileQuietly() {
        try {
            if (health.isAvailable()) {
                val p = health.readProfile()
                // Keep previously known values if this read returned less (e.g. permission revoked).
                val old = store.profile.value
                store.setProfile(
                    HealthProfile(
                        weightKg = p.weightKg ?: old.weightKg,
                        heightCm = p.heightCm ?: old.heightCm,
                        bodyFatPct = p.bodyFatPct ?: old.bodyFatPct,
                        restingHr = p.restingHr ?: old.restingHr,
                        bmrKcalPerDay = p.bmrKcalPerDay ?: old.bmrKcalPerDay,
                        vo2Max = p.vo2Max ?: old.vo2Max,
                        readAtEpochMs = p.readAtEpochMs,
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "profile refresh failed: ${e.message}")
        }
    }

    /** Writes (or updates) one session in Health Connect. Only ever triggered by the user. */
    suspend fun syncToHealth(c: CompletedSession): CompletedSession {
        val updated = try {
            val what = health.writeSession(c, store.hrLog(c.sessionId), store.settings.value)
            c.copy(syncState = SyncState.SYNCED, syncMessage = "Wrote $what", reviewed = true)
        } catch (e: SecurityException) {
            c.copy(syncState = SyncState.FAILED, syncMessage = "Health Connect write permission not granted")
        } catch (e: Exception) {
            Log.w(TAG, "HC write failed", e)
            c.copy(syncState = SyncState.FAILED, syncMessage = e.message ?: e.javaClass.simpleName)
        }
        store.upsertCompleted(updated)
        return updated
    }

    /**
     * Re-run the calorie maths with the latest body metrics. Updates Health Connect only if the
     * workout is already there (an explicit "Sync" is needed for workouts kept local).
     */
    suspend fun recalculate(sessionId: Long): CompletedSession? {
        val c = store.history.value.firstOrNull { it.sessionId == sessionId } ?: return null
        refreshProfileQuietly()
        val updated = c.copy(calories = CalorieEngine.calculate(person(), c.type, c.segments, store.hrLog(sessionId), c.type.metForEffort(c.rpe)))
        store.upsertCompleted(updated)
        return if (c.syncState == SyncState.SYNCED) syncToHealth(updated) else updated
    }

    /**
     * Set (or clear) the class's intensity rating (1-10 relative to its type). Recalculates calories
     * and, if the class is already in Health Connect, updates its calories there.
     */
    suspend fun rate(sessionId: Long, rpe: Int?): CompletedSession? = finalizeLock.withLock {
        val c = store.history.value.firstOrNull { it.sessionId == sessionId } ?: return@withLock null
        val r = rpe?.coerceIn(ActivityType.EFFORT_MIN, ActivityType.EFFORT_MAX)
        val updated = c.copy(
            rpe = r,
            calories = CalorieEngine.calculate(person(), c.type, c.segments, store.hrLog(sessionId), c.type.metForEffort(r)),
        )
        store.upsertCompleted(updated)
        if (updated.syncState == SyncState.SYNCED) syncToHealth(updated) else updated
    }

    /**
     * The user corrected a class: name, type, start and end (e.g. forgot to stop it on the watch).
     * The watch's own times are kept in [CompletedSession.recorded] so this can be undone, and the
     * HR log is never trimmed: calories and Health Connect only use the part inside start..end.
     * Recalculates, and updates Health Connect if the class is already there.
     */
    suspend fun edit(sessionId: Long, title: String, type: ActivityType, start: Long, end: Long): CompletedSession? =
        finalizeLock.withLock {
            val c = store.history.value.firstOrNull { it.sessionId == sessionId } ?: return@withLock null
            require(end > start) { "End must be after start" }
            val original = c.recorded ?: RecordedTimes(c.start, c.end, c.segments)
            val backToRecorded = start == original.start && end == original.end
            val segments = if (backToRecorded) original.segments else Timeline.retime(original.segments, start, end)
            val updated = c.copy(
                title = title.trim().ifEmpty { type.label },
                type = type,
                start = start,
                end = end,
                segments = segments,
                activeSeconds = Timeline.activeSeconds(segments),
                recorded = if (backToRecorded) null else original,
                calories = CalorieEngine.calculate(person(), type, segments, store.hrLog(sessionId), type.metForEffort(c.rpe)),
            )
            store.upsertCompleted(updated)
            if (updated.syncState == SyncState.SYNCED) syncToHealth(updated) else updated
        }

    /** Explicit user action: write this workout to Health Connect. */
    suspend fun sync(sessionId: Long): CompletedSession? {
        val c = store.history.value.firstOrNull { it.sessionId == sessionId } ?: return null
        return syncToHealth(c)
    }

    /** "Keep in Forge only": take it off the home screen's Finished list without writing it. */
    fun markReviewed(sessionId: Long) {
        val c = store.history.value.firstOrNull { it.sessionId == sessionId } ?: return
        store.upsertCompleted(c.copy(reviewed = true))
    }

    /** Remove a workout's entries from Health Connect but keep it in Forge. */
    suspend fun unsync(sessionId: Long) {
        val c = store.history.value.firstOrNull { it.sessionId == sessionId } ?: return
        runCatching { health.deleteSession(sessionId) }
        store.upsertCompleted(c.copy(syncState = SyncState.LOCAL, syncMessage = "Removed from Health Connect"))
    }

    /**
     * Deletes the class from Forge and anything Forge wrote for it to Health Connect (by its
     * forge_* record ids, whatever the recorded state - a failed write may have left something).
     */
    suspend fun delete(sessionId: Long) {
        runCatching { health.deleteSession(sessionId) }
        store.deleteCompleted(sessionId)
    }

    /** Abandon a session that the watch never finished (e.g. watch app data wiped). */
    suspend fun forceFinish(sessionId: Long) {
        val a = store.active.value.firstOrNull { it.sessionId == sessionId } ?: return
        val lastTs = (a.events.map { it.ts } + a.hr.map { it.ts }).maxOrNull() ?: a.sessionId
        finalize(sessionId, lastTs)
    }

    companion object {
        private const val TAG = "ForgeRecorder"
    }
}
