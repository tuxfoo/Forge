// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.model

/**
 * Activity types. `code` matches ACT_* in watch/src/c/protocol.h.
 *
 * MET values (light / moderate / vigorous) are from the 2024 Adult Compendium of Physical
 * Activities (Herrmann et al. 2024, pacompendium.com); Compendium codes in brackets. They are used
 * when heart rate is low or missing; elevated heart rate drives the estimate otherwise. The
 * moderate value is the default for an unrated class.
 */
enum class ActivityType(
    val code: Int,
    val label: String,
    val lightMet: Double,
    val moderateMet: Double,
    val vigorousMet: Double,
    /** Usual intensity of this kind of class on the 1-10 scale; highlighted as the default. */
    val defaultIntensity: Int,
) {
    // boot camp [02008] / HIIT moderate [02210] / HIIT vigorous, Tabata [02214]
    HIIT(0, "HIIT", 5.0, 7.0, 11.0, 8),
    // circuit training light [02034] / moderate [02035] / vigorous incl. kettlebells [02040]
    STRENGTH(1, "Strength / Circuit", 3.5, 5.0, 7.5, 6),
    // hatha [02150] / vinyasa [02185] / power [02160]
    YOGA(2, "Yoga", 2.3, 2.7, 4.0, 3),
    // traditional mat [02103] / general [02105]; the Compendium has no vigorous Pilates entry
    PILATES(3, "Pilates", 1.8, 2.8, 2.8, 4),
    // calisthenics light [02024] / moderate [02022] / vigorous [02020]
    CALISTHENICS(4, "Calisthenics", 2.8, 3.8, 7.5, 5),
    // stretching, mild [02101] is the only entry
    STRETCHING(5, "Stretching", 2.3, 2.3, 2.3, 2),
    // calisthenics light/moderate general [02030] / health club general [02061] / conditioning classes [02062]
    OTHER(6, "Other workout", 3.5, 5.0, 7.8, 5),
    // stationary general [01200] / RPM-spin class [01270] / stationary 200-229 W vigorous [01236]
    SPIN(7, "Spin", 6.8, 9.0, 10.8, 7),
    // aerobic dance low impact [02005] / Zumba group class [02310] / aerobic dance high impact [02006]
    DANCE(8, "Dance", 4.8, 6.5, 8.0, 6);

    val met: Double get() = moderateMet

    /**
     * MET for a 1-10 intensity rating (same scale for every class). Unchanged mapping, following the
     * ACSM bands: about 2 = light, 4 = moderate, 7 = vigorous; linear in between, clamped outside.
     * Unrated (null) uses this type's highlighted default, [defaultIntensity].
     */
    fun metForEffort(rating: Int?): Double {
        val r = (rating ?: defaultIntensity).coerceIn(EFFORT_MIN, EFFORT_MAX).toDouble()
        return when {
            r <= 2.0 -> lightMet
            r <= 4.0 -> lightMet + (moderateMet - lightMet) * (r - 2.0) / 2.0
            r <= 7.0 -> moderateMet + (vigorousMet - moderateMet) * (r - 4.0) / 3.0
            else -> vigorousMet
        }
    }

    companion object {
        const val EFFORT_MIN = 1
        const val EFFORT_MAX = 10

        fun fromCode(code: Int): ActivityType = entries.firstOrNull { it.code == code } ?: OTHER
    }
}

/** An entry in the watch's class list: just a name and an activity type. */
data class WorkoutClass(val id: Int, val name: String, val type: ActivityType) {
    companion object {
        /** Mirrors DEFAULT_TEMPLATES in watch/src/c/templates.c (the watch uses ids -1..-8 for these). */
        val DEFAULTS = listOf(
            WorkoutClass(1, "HIIT", ActivityType.HIIT),
            WorkoutClass(2, "Strength / Circuit", ActivityType.STRENGTH),
            WorkoutClass(3, "Spin", ActivityType.SPIN),
            WorkoutClass(4, "Dance", ActivityType.DANCE),
            WorkoutClass(5, "Yoga", ActivityType.YOGA),
            WorkoutClass(6, "Pilates", ActivityType.PILATES),
            WorkoutClass(7, "Stretching", ActivityType.STRETCHING),
            WorkoutClass(8, "Other workout", ActivityType.OTHER),
        )
    }
}

enum class Sex { MALE, FEMALE }

/** User settings; values here are fallbacks when Health Connect has no data. */
data class Settings(
    val sex: Sex = Sex.MALE,
    val birthYear: Int = 1990,
    val fallbackWeightKg: Double = 75.0,
    val fallbackHeightCm: Double = 175.0,
    /** Whether Forge has already asked once for read access to body metrics. */
    val askedReadPermission: Boolean = false,
    val writeTotalCalories: Boolean = false,
)

/** Body metrics read from Health Connect (null = not available). */
data class HealthProfile(
    val weightKg: Double? = null,
    val heightCm: Double? = null,
    val bodyFatPct: Double? = null,
    val restingHr: Int? = null,
    val bmrKcalPerDay: Double? = null,
    val vo2Max: Double? = null,
    val readAtEpochMs: Long = 0,
)

data class HrSample(val ts: Long, val bpm: Int)

/** One event as received from the watch (timestamps are epoch seconds). */
data class WatchEvent(val cmd: Int, val ts: Long, val pausedSecs: Int = 0)

/** A stretch of the session that was either active or paused. */
data class Segment(val start: Long, val end: Long, val paused: Boolean = false)

/** A session being recorded (persisted on every change so process death loses nothing). */
data class ActiveSession(
    val sessionId: Long,
    val classId: Int,
    val type: ActivityType,
    val title: String,
    val events: List<WatchEvent> = emptyList(),
    val hr: List<HrSample> = emptyList(),
    val lastLiveKcal: Int = 0,
)

data class CalorieResult(
    val activeKcal: Double,
    val totalKcal: Double,
    val restingKcal: Double,
    val avgHr: Int?,
    val maxHr: Int?,
    /** Fraction of active seconds that had a usable heart rate. */
    val hrCoverage: Double,
    val method: String,
)

/**
 * LOCAL = kept only in Forge (the default; writing is always a user action),
 * SYNCED = written to Health Connect, FAILED = the last write attempt failed.
 * PENDING is legacy (older builds) and is treated like LOCAL.
 */
enum class SyncState { LOCAL, PENDING, SYNCED, FAILED }

data class CompletedSession(
    val sessionId: Long,
    val title: String,
    val type: ActivityType,
    val start: Long,
    val end: Long,
    val activeSeconds: Long,
    val segments: List<Segment>,
    // The class's full heart-rate log lives in its own file (Store.hrLog), so the history list
    // stays small to load and save even after years of classes.
    val calories: CalorieResult,
    /** Intensity 1-10 (1 very easy, 10 all-out); null = not rated, i.e. the type's default. */
    val rpe: Int? = null,
    val syncState: SyncState = SyncState.LOCAL,
    /** Shown in "Finished classes" on the home screen until written or dismissed. */
    val reviewed: Boolean = false,
    val syncMessage: String = "",
    /** The watch's own times, kept the first time the user edits start/end (null = not edited). */
    val recorded: RecordedTimes? = null,
)

/** Start, end and pauses as the watch recorded them, so an edit can be undone. */
data class RecordedTimes(val start: Long, val end: Long, val segments: List<Segment>)
