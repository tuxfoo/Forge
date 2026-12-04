// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.data

import dev.tuxfoo.forge.model.*
import org.json.JSONArray
import org.json.JSONObject

/** Hand-rolled JSON mapping (org.json ships with Android; avoids a serialization plugin). */
object JsonCodec {

    private inline fun <T> JSONArray.mapObjects(f: (JSONObject) -> T): List<T> =
        (0 until length()).map { f(getJSONObject(it)) }

    private fun <T> List<T>.toArray(f: (T) -> Any): JSONArray = JSONArray().also { a -> forEach { a.put(f(it)) } }

    // ---- classes ----
    fun workoutClass(c: WorkoutClass) = JSONObject().put("id", c.id).put("name", c.name).put("type", c.type.name)

    fun workoutClass(o: JSONObject) = WorkoutClass(
        id = o.getInt("id"),
        name = o.getString("name"),
        type = runCatching { ActivityType.valueOf(o.getString("type")) }.getOrDefault(ActivityType.OTHER),
    )

    fun classes(list: List<WorkoutClass>) = list.toArray { workoutClass(it) }.toString()
    fun classes(s: String) = JSONArray(s).mapObjects { workoutClass(it) }

    // ---- settings / profile ----
    fun settings(s: Settings) = JSONObject()
        .put("sex", s.sex.name).put("birthYear", s.birthYear)
        .put("weight", s.fallbackWeightKg).put("height", s.fallbackHeightCm)
        .put("askedRead", s.askedReadPermission).put("writeTotal", s.writeTotalCalories).toString()

    fun settings(str: String): Settings {
        val o = JSONObject(str)
        val d = Settings()
        return Settings(
            sex = runCatching { Sex.valueOf(o.getString("sex")) }.getOrDefault(d.sex),
            birthYear = o.optInt("birthYear", d.birthYear),
            fallbackWeightKg = o.optDouble("weight", d.fallbackWeightKg),
            fallbackHeightCm = o.optDouble("height", d.fallbackHeightCm),
            askedReadPermission = o.optBoolean("askedRead", d.askedReadPermission),
            writeTotalCalories = o.optBoolean("writeTotal", d.writeTotalCalories),
        )
    }

    private fun JSONObject.putOpt2(k: String, v: Any?): JSONObject = if (v == null) this else put(k, v)
    private fun JSONObject.optDoubleOrNull(k: String): Double? = if (has(k) && !isNull(k)) getDouble(k) else null
    private fun JSONObject.optIntOrNull(k: String): Int? = if (has(k) && !isNull(k)) getInt(k) else null

    fun profile(p: HealthProfile) = JSONObject()
        .putOpt2("weight", p.weightKg).putOpt2("height", p.heightCm).putOpt2("bodyFat", p.bodyFatPct)
        .putOpt2("restingHr", p.restingHr).putOpt2("bmr", p.bmrKcalPerDay).putOpt2("vo2", p.vo2Max)
        .put("readAt", p.readAtEpochMs).toString()

    fun profile(s: String): HealthProfile {
        val o = JSONObject(s)
        return HealthProfile(
            o.optDoubleOrNull("weight"), o.optDoubleOrNull("height"), o.optDoubleOrNull("bodyFat"),
            o.optIntOrNull("restingHr"), o.optDoubleOrNull("bmr"), o.optDoubleOrNull("vo2"), o.optLong("readAt"),
        )
    }

    // ---- sessions ----
    /** A class's heart-rate log, stored in its own file: flat [ts, bpm, ts, bpm, ...]. */
    fun hrLog(list: List<HrSample>) = hr(list).toString()
    fun hrLog(s: String) = hr(JSONArray(s))

    private fun hr(list: List<HrSample>): JSONArray {
        // Compact: flat [ts, bpm, ts, bpm, ...]
        val a = JSONArray()
        list.forEach { a.put(it.ts); a.put(it.bpm) }
        return a
    }

    private fun hr(a: JSONArray?): List<HrSample> {
        if (a == null) return emptyList()
        return (0 until a.length() / 2).map { HrSample(a.getLong(it * 2), a.getInt(it * 2 + 1)) }
    }

    private fun event(e: WatchEvent) = JSONObject().put("cmd", e.cmd).put("ts", e.ts).put("paused", e.pausedSecs)

    private fun event(o: JSONObject) = WatchEvent(o.getInt("cmd"), o.getLong("ts"), o.optInt("paused"))

    fun active(a: ActiveSession) = JSONObject()
        .put("id", a.sessionId).put("tpl", a.classId).put("type", a.type.name).put("title", a.title)
        .put("events", a.events.toArray { event(it) }).put("hr", hr(a.hr)).put("kcal", a.lastLiveKcal)

    fun active(o: JSONObject) = ActiveSession(
        sessionId = o.getLong("id"),
        classId = o.optInt("tpl"),
        type = runCatching { ActivityType.valueOf(o.getString("type")) }.getOrDefault(ActivityType.OTHER),
        title = o.optString("title", "Workout"),
        events = o.optJSONArray("events")?.mapObjects { event(it) } ?: emptyList(),
        hr = hr(o.optJSONArray("hr")),
        lastLiveKcal = o.optInt("kcal"),
    )

    fun actives(list: List<ActiveSession>) = list.toArray { active(it) }.toString()
    fun actives(s: String) = JSONArray(s).mapObjects { active(it) }

    private fun segment(s: Segment) = JSONObject().put("s", s.start).put("e", s.end).put("p", s.paused)

    private fun segment(o: JSONObject) = Segment(o.getLong("s"), o.getLong("e"), o.optBoolean("p"))

    private fun calories(c: CalorieResult) = JSONObject()
        .put("active", c.activeKcal).put("total", c.totalKcal).put("resting", c.restingKcal)
        .putOpt2("avgHr", c.avgHr).putOpt2("maxHr", c.maxHr).put("coverage", c.hrCoverage).put("method", c.method)

    private fun calories(o: JSONObject) = CalorieResult(
        o.getDouble("active"), o.getDouble("total"), o.optDouble("resting", 0.0),
        o.optIntOrNull("avgHr"), o.optIntOrNull("maxHr"), o.optDouble("coverage", 0.0), o.optString("method"),
    )

    fun completed(c: CompletedSession) = JSONObject()
        .put("id", c.sessionId).put("title", c.title).put("type", c.type.name)
        .put("start", c.start).put("end", c.end).put("active", c.activeSeconds)
        .put("segments", c.segments.toArray { segment(it) })
        .put("cal", calories(c.calories)).putOpt2("rpe", c.rpe).put("reviewed", c.reviewed).put("sync", c.syncState.name).put("syncMsg", c.syncMessage)
        .putOpt2("recorded", c.recorded?.let { r ->
            JSONObject().put("start", r.start).put("end", r.end).put("segments", r.segments.toArray { segment(it) })
        })

    fun completed(o: JSONObject) = CompletedSession(
        sessionId = o.getLong("id"),
        title = o.getString("title"),
        type = runCatching { ActivityType.valueOf(o.getString("type")) }.getOrDefault(ActivityType.OTHER),
        start = o.getLong("start"),
        end = o.getLong("end"),
        activeSeconds = o.getLong("active"),
        segments = o.getJSONArray("segments").mapObjects { segment(it) },
        calories = calories(o.getJSONObject("cal")),
        rpe = o.optIntOrNull("rpe"),
        // Classes from older builds count as reviewed so they don't flood the home screen.
        reviewed = o.optBoolean("reviewed", true),
        syncState = runCatching { SyncState.valueOf(o.getString("sync")) }.getOrDefault(SyncState.LOCAL),
        syncMessage = o.optString("syncMsg"),
        recorded = o.optJSONObject("recorded")?.let { r ->
            RecordedTimes(r.getLong("start"), r.getLong("end"), r.getJSONArray("segments").mapObjects { segment(it) })
        },
    )

    fun completedList(list: List<CompletedSession>) = list.toArray { completed(it) }.toString()
    fun completedList(s: String) = JSONArray(s).mapObjects { completed(it) }

    /**
     * Older builds kept each class's HR log inside history.json. Returns every class with the log
     * it still carries (empty once migrated), so [dev.tuxfoo.forge.data.HistoryFiles] can move it out.
     */
    fun completedListWithLegacyHr(s: String): List<Pair<CompletedSession, List<HrSample>>> =
        JSONArray(s).mapObjects { completed(it) to hr(it.optJSONArray("hr")) }
}
