// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge.calc

import dev.tuxfoo.forge.model.ActivityType
import dev.tuxfoo.forge.model.CalorieResult
import dev.tuxfoo.forge.model.HrSample
import dev.tuxfoo.forge.model.Segment
import dev.tuxfoo.forge.model.Sex
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Energy expenditure for non-GPS workouts, integrated second by second over active (non-paused) time.
 *
 * - Heart rate available and clearly elevated: Keytel et al. (2005) HR equations, using the
 *   VO2max variant when Health Connect has a VO2max record.
 * - Heart rate low or missing: METs for the activity, scaled by the
 *   person's own resting metabolic rate rather than the generic 3.5 ml/kg/min.
 *   Between the two, a linear blend avoids a step change.
 * - Resting energy comes from Health Connect BMR if present, else Katch-McArdle (body fat known),
 *   else Mifflin-St Jeor. Active = gross - resting.
 */
object CalorieEngine {

    data class Person(
        val sex: Sex,
        val ageYears: Int,
        val weightKg: Double,
        val heightCm: Double,
        val bodyFatPct: Double? = null,
        val restingHr: Int? = null,
        val bmrKcalPerDay: Double? = null,
        val vo2Max: Double? = null,
    )

    /** Max gap between two samples that we still interpolate across. */
    private const val MAX_INTERP_GAP_S = 30L
    /** If no pair is close enough, use the nearest sample within this distance. */
    private const val NEAREST_WINDOW_S = 10L

    fun bmrKcalPerDay(p: Person): Pair<Double, String> {
        p.bmrKcalPerDay?.takeIf { it in 800.0..4500.0 }?.let { return it to "BMR from Health Connect" }
        p.bodyFatPct?.takeIf { it in 3.0..60.0 }?.let { bf ->
            val lbm = p.weightKg * (1 - bf / 100.0)
            return (370 + 21.6 * lbm) to "Katch-McArdle (body fat)"
        }
        val base = 10 * p.weightKg + 6.25 * p.heightCm - 5 * p.ageYears
        return (if (p.sex == Sex.MALE) base + 5 else base - 161) to "Mifflin-St Jeor"
    }

    /** Keytel gross energy expenditure in kcal/min. */
    fun keytelKcalPerMin(p: Person, hr: Double): Double {
        val a = p.ageYears.toDouble()
        val w = p.weightKg
        val kj = when {
            p.vo2Max != null && p.sex == Sex.MALE ->
                -95.7735 + 0.634 * hr + 0.404 * p.vo2Max + 0.394 * w + 0.271 * a
            p.vo2Max != null ->
                -59.3954 + 0.45 * hr + 0.380 * p.vo2Max + 0.103 * w + 0.274 * a
            p.sex == Sex.MALE -> -55.0969 + 0.6309 * hr + 0.1988 * w + 0.2017 * a
            else -> -20.4022 + 0.4472 * hr - 0.1263 * w + 0.074 * a
        }
        return kj / 4.184
    }

    /** Below `low` bpm the HR equations are unreliable; above `high` they are used alone. */
    fun hrThresholds(p: Person): Pair<Double, Double> {
        val low = (p.restingHr?.let { it + 30.0 } ?: 90.0).coerceIn(80.0, 105.0)
        return low to low + 20.0
    }

    fun calculate(
        person: Person,
        type: ActivityType,
        segments: List<Segment>,
        samples: List<HrSample>,
        /** MET used when heart rate is low or missing (from the class's effort rating). */
        met: Double = type.met,
    ): CalorieResult {
        val (bmr, bmrMethod) = bmrKcalPerDay(person)
        val restPerSec = bmr / 1440.0 / 60.0
        val (low, high) = hrThresholds(person)
        val hr = HrSeries(samples)

        var gross = 0.0
        var resting = 0.0
        var activeSecs = 0L
        var hrSecs = 0L
        var hrSum = 0.0
        var hrMax = 0
        var keytelSecs = 0L

        val metGrossPerSec = met * restPerSec
        for (seg in segments) {
            if (seg.paused) continue
            var t = seg.start
            while (t < seg.end) {
                activeSecs++
                resting += restPerSec
                val bpm = hr.at(t)
                val perSec = if (bpm == null) {
                    metGrossPerSec
                } else {
                    hrSecs++
                    hrSum += bpm
                    hrMax = max(hrMax, bpm.roundToInt())
                    val w = ((bpm - low) / (high - low)).coerceIn(0.0, 1.0)
                    if (w > 0) keytelSecs++
                    val keytel = keytelKcalPerMin(person, bpm) / 60.0
                    max(w * keytel + (1 - w) * metGrossPerSec, restPerSec)
                }
                gross += perSec
                t++
            }
        }

        val coverage = if (activeSecs > 0) hrSecs.toDouble() / activeSecs else 0.0
        val method = buildString {
            append(
                when {
                    hrSecs == 0L -> "METs only (no heart rate)"
                    keytelSecs == 0L -> "METs (heart rate stayed low)"
                    person.vo2Max != null -> "Heart rate + VO2max (Keytel)"
                    else -> "Heart rate (Keytel)"
                }
            )
            append(" · ").append(bmrMethod)
        }
        return CalorieResult(
            activeKcal = max(gross - resting, 0.0),
            totalKcal = gross,
            restingKcal = resting,
            avgHr = if (hrSecs > 0) (hrSum / hrSecs).roundToInt() else null,
            maxHr = if (hrMax > 0) hrMax else null,
            hrCoverage = coverage,
            method = method,
        )
    }

    /** Sorted samples with gap-aware linear interpolation. */
    class HrSeries(samples: List<HrSample>) {
        private val ts: LongArray
        private val bpm: IntArray

        init {
            val sorted = samples.distinctBy { it.ts }.sortedBy { it.ts }
            ts = LongArray(sorted.size) { sorted[it].ts }
            bpm = IntArray(sorted.size) { sorted[it].bpm }
        }

        private var cursor = 0

        /** Optimised for monotonically increasing queries (the integration loop). */
        fun at(t: Long): Double? {
            if (ts.isEmpty()) return null
            if (cursor > 0 && ts[cursor - 1] > t) cursor = 0
            while (cursor < ts.size && ts[cursor] <= t) cursor++
            val prev = cursor - 1
            val next = cursor
            if (prev >= 0 && ts[prev] == t) return bpm[prev].toDouble()
            if (prev >= 0 && next < ts.size && ts[next] - ts[prev] <= MAX_INTERP_GAP_S) {
                val f = (t - ts[prev]).toDouble() / (ts[next] - ts[prev])
                return bpm[prev] + f * (bpm[next] - bpm[prev])
            }
            val dPrev = if (prev >= 0) abs(t - ts[prev]) else Long.MAX_VALUE
            val dNext = if (next < ts.size) abs(ts[next] - t) else Long.MAX_VALUE
            val best = minOf(dPrev, dNext)
            if (best > NEAREST_WINDOW_S) return null
            return (if (dPrev <= dNext) bpm[prev] else bpm[next]).toDouble()
        }
    }
}
