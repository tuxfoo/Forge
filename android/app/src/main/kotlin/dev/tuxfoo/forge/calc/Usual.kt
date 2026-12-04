// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.calc

import dev.tuxfoo.forge.model.CompletedSession
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * "Compared to usual": how a class's calories and average heart rate compare with your recent
 * classes of the same kind. Nothing is said when the class was typical.
 *
 * - Baseline: the same class (by name) if it has at least [MIN_SAMPLES] earlier reliable sessions,
 *   otherwise the same class type. The last [WINDOW] of those, medians (robust to one-off outliers).
 * - Calories are compared per active minute, so a class stopped early isn't "fewer calories than
 *   usual" just for being shorter. The message names the length when it differs from usual.
 * - Reliable = at least [MIN_HR_COVERAGE] heart-rate coverage and [MIN_ACTIVE_SECS] of activity,
 *   both for the baseline and for the class being compared.
 */
object Usual {
    const val MIN_SAMPLES = 3
    const val WINDOW = 10
    const val MIN_HR_COVERAGE = 0.8
    const val MIN_ACTIVE_SECS = 10 * 60L
    /** Calories within ±10% of usual are typical. */
    const val KCAL_TYPICAL_FRACTION = 0.10
    /** Average heart rate within ±4 bpm of usual is typical. */
    const val HR_TYPICAL_BPM = 4
    /** Mention the class length when it is more than 10% shorter or longer than usual. */
    const val LENGTH_NOTE_FRACTION = 0.10

    data class Baseline(
        /** Class name, or the class type's label when there wasn't enough of this class. */
        val name: String,
        val byClass: Boolean,
        val count: Int,
        val kcalPerMin: Double,
        val avgHr: Int?,
        val activeSeconds: Long,
    ) {
        /** e.g. "your last 7 Spin classes" or "your last 4 Strength / Circuit classes". */
        val description: String get() = "your last $count $name class${if (count == 1) "" else "es"}"
    }

    data class Comparison(
        val baseline: Baseline,
        /** Active kcal above (+) or below (-) what usual would give for this class's length. */
        val kcalDiff: Int,
        val hrDiff: Int?,
        /** Empty when the class was typical. */
        val messages: List<String>,
    )

    fun classKey(title: String) = title.trim().lowercase()

    fun reliable(c: CompletedSession) =
        c.calories.hrCoverage >= MIN_HR_COVERAGE && c.activeSeconds >= MIN_ACTIVE_SECS

    fun baseline(target: CompletedSession, history: List<CompletedSession>): Baseline? {
        val earlier = history
            .filter { it.sessionId != target.sessionId && it.start < target.start && reliable(it) }
            .sortedByDescending { it.start }
        val sameClass = earlier.filter { classKey(it.title) == classKey(target.title) }
        val byClass = sameClass.size >= MIN_SAMPLES
        val pool = (if (byClass) sameClass else earlier.filter { it.type == target.type }).take(WINDOW)
        if (pool.size < MIN_SAMPLES) return null
        val hrs = pool.mapNotNull { it.calories.avgHr }
        return Baseline(
            name = if (byClass) target.title.trim() else target.type.label,
            byClass = byClass,
            count = pool.size,
            kcalPerMin = median(pool.map { it.calories.activeKcal / (it.activeSeconds / 60.0) }),
            avgHr = if (hrs.size >= MIN_SAMPLES) median(hrs.map { it.toDouble() }).roundToInt() else null,
            activeSeconds = median(pool.map { it.activeSeconds.toDouble() }).toLong(),
        )
    }

    fun compare(target: CompletedSession, history: List<CompletedSession>): Comparison? {
        if (!reliable(target)) return null
        val b = baseline(target, history) ?: return null
        val minutes = target.activeSeconds / 60.0
        val expected = b.kcalPerMin * minutes
        val kcalDiff = (target.calories.activeKcal - expected).roundToInt()
        val hrDiff = target.calories.avgHr?.let { t -> b.avgHr?.let { t - it } }

        val messages = buildList {
            if (expected > 0 && abs(kcalDiff) >= expected * KCAL_TYPICAL_FRACTION) {
                val lengthDiffers = abs(target.activeSeconds - b.activeSeconds) > b.activeSeconds * LENGTH_NOTE_FRACTION
                val forWhat = if (lengthDiffers) "${minutes.roundToInt()} minutes of ${b.name}" else b.name
                add("You burned ${abs(kcalDiff)} kcal ${if (kcalDiff > 0) "more" else "fewer"} than usual for $forWhat.")
            }
            if (hrDiff != null && abs(hrDiff) >= HR_TYPICAL_BPM) {
                add("Your heart rate averaged ${abs(hrDiff)} bpm ${if (hrDiff > 0) "higher" else "lower"} than usual for ${b.name}.")
            }
        }
        return Comparison(b, kcalDiff, hrDiff, messages)
    }

    private fun median(values: List<Double>): Double {
        val s = values.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }
}
