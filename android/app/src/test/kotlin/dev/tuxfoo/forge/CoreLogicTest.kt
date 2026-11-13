// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge

import dev.tuxfoo.forge.calc.CalorieEngine
import dev.tuxfoo.forge.calc.Timeline
import dev.tuxfoo.forge.data.JsonCodec
import dev.tuxfoo.forge.model.*
import dev.tuxfoo.forge.pebble.Protocol
import org.junit.Assert.*
import org.junit.Test

class CoreLogicTest {
    private val person = CalorieEngine.Person(Sex.MALE, ageYears = 40, weightKg = 80.0, heightCm = 180.0)

    @Test fun timelineSplitsOutPauses() {
        val events = listOf(
            WatchEvent(Protocol.CMD_PAUSE, 40),
            WatchEvent(Protocol.CMD_PAUSE, 40), // duplicate retry
            WatchEvent(Protocol.CMD_RESUME, 70),
        )
        val segs = Timeline.build(0, 100, events)
        assertEquals(listOf(Segment(0, 40), Segment(40, 70, paused = true), Segment(70, 100)), segs)
        assertEquals(70L, Timeline.activeSeconds(segs))
    }

    @Test fun noPausesIsOneSegment() {
        assertEquals(listOf(Segment(0, 60)), Timeline.build(0, 60, emptyList()))
    }

    @Test fun unmatchedPauseRunsToEnd() {
        val segs = Timeline.build(0, 60, listOf(WatchEvent(Protocol.CMD_PAUSE, 30)))
        assertEquals(30L, Timeline.activeSeconds(segs))
    }

    @Test fun noHeartRateUsesMets() {
        val segs = listOf(Segment(0, 3600))
        val met = ActivityType.YOGA.metForEffort(null)
        val r = CalorieEngine.calculate(person, ActivityType.YOGA, segs, emptyList(), met)
        val bmr = CalorieEngine.bmrKcalPerDay(person).first
        // default yoga MET * resting rate for an hour, minus resting
        assertEquals((met - 1) * bmr / 24, r.activeKcal, 0.5)
        assertNull(r.avgHr)
        assertEquals(0.0, r.hrCoverage, 1e-9)
    }

    @Test fun highHeartRateUsesKeytel() {
        val segs = listOf(Segment(0, 600))
        val hr = (0..600 step 5).map { HrSample(it.toLong(), 150) }
        val r = CalorieEngine.calculate(person, ActivityType.HIIT, segs, hr)
        val expectedGross = CalorieEngine.keytelKcalPerMin(person, 150.0) * 10
        assertEquals(expectedGross, r.totalKcal, 1.0)
        assertEquals(150, r.avgHr)
        assertEquals(1.0, r.hrCoverage, 0.01)
        assertTrue(r.method.startsWith("Heart rate"))
    }

    @Test fun lowHeartRateFallsBackToMets() {
        val segs = listOf(Segment(0, 600))
        val hr = (0..600 step 5).map { HrSample(it.toLong(), 75) }
        val withHr = CalorieEngine.calculate(person, ActivityType.YOGA, segs, hr)
        val noHr = CalorieEngine.calculate(person, ActivityType.YOGA, segs, emptyList())
        assertEquals(noHr.totalKcal, withHr.totalKcal, 0.01)
    }

    @Test fun pausesAreExcluded() {
        val hr = (0..600 step 5).map { HrSample(it.toLong(), 150) }
        val full = CalorieEngine.calculate(person, ActivityType.HIIT, listOf(Segment(0, 600)), hr)
        val half = CalorieEngine.calculate(person, ActivityType.HIIT,
            listOf(Segment(0, 300), Segment(300, 600, paused = true)), hr)
        assertEquals(full.totalKcal / 2, half.totalKcal, 1.0)
    }

    @Test fun gapsAreNotInterpolated() {
        val series = CalorieEngine.HrSeries(listOf(HrSample(0, 100), HrSample(10, 120), HrSample(200, 140)))
        assertEquals(110.0, series.at(5)!!, 1e-9)
        assertNull(series.at(100))
        assertEquals(140.0, series.at(195)!!, 1e-9)
    }

    @Test fun bmrPrefersHealthConnectThenBodyFat() {
        assertEquals(1800.0, CalorieEngine.bmrKcalPerDay(person.copy(bmrKcalPerDay = 1800.0)).first, 1e-9)
        assertEquals(370 + 21.6 * 64.0, CalorieEngine.bmrKcalPerDay(person.copy(bodyFatPct = 20.0)).first, 1e-9)
        assertEquals(10 * 80 + 6.25 * 180 - 5 * 40 + 5.0, CalorieEngine.bmrKcalPerDay(person).first, 1e-9)
    }

    @Test fun classWireFormat() {
        assertEquals("7|7|Cafe Spin 45", Protocol.encodeClass(WorkoutClass(7, "Café|Spin; 45", ActivityType.SPIN)))
        assertEquals("3|2|Yoga", Protocol.encodeClass(WorkoutClass(3, "   ", ActivityType.YOGA)))
        assertTrue(Protocol.encodeClass(WorkoutClass(1, "x".repeat(50), ActivityType.HIIT)).length <= 30)
    }

    @Test fun hrSlotDecoding() {
        val session = 1_763_000_000L
        val bytes = byteArrayOf(120.toByte(), 0, 10, 150.toByte(), 200.toByte())
        assertEquals(
            listOf(HrSample(session + 50, 120), HrSample(session + 65, 150), HrSample(session + 70, 200)),
            Protocol.decodeHrSlots(session, startSlot = 10, bytes = bytes),
        )
    }

    @Test fun effortRatingMapping() {
        val t = ActivityType.YOGA
        assertEquals(t.metForEffort(t.defaultIntensity), t.metForEffort(null), 1e-9)   // unrated = highlighted default
        assertEquals(t.lightMet, t.metForEffort(1), 1e-9)
        assertEquals(t.lightMet, t.metForEffort(2), 1e-9)
        assertEquals(t.moderateMet, t.metForEffort(4), 1e-9)
        assertEquals(t.vigorousMet, t.metForEffort(7), 1e-9)
        assertEquals(t.vigorousMet, t.metForEffort(10), 1e-9)
        ActivityType.entries.forEach {
            assertTrue("${it.name} levels ordered", it.lightMet <= it.moderateMet && it.moderateMet <= it.vigorousMet)
            assertTrue("${it.name} default in range", it.defaultIntensity in 1..10)
        }
    }

    @Test fun effortOnlyMattersWhenHeartRateIsLow() {
        val segs = listOf(Segment(0, 600))
        val high = (0..600 step 5).map { HrSample(it.toLong(), 160) }
        val low = (0..600 step 5).map { HrSample(it.toLong(), 70) }
        val t = ActivityType.YOGA
        val hiLight = CalorieEngine.calculate(person, t, segs, high, t.metForEffort(1))
        val hiHard = CalorieEngine.calculate(person, t, segs, high, t.metForEffort(8))
        assertEquals(hiLight.totalKcal, hiHard.totalKcal, 1e-6)
        val loLight = CalorieEngine.calculate(person, t, segs, low, t.metForEffort(1))
        val loHard = CalorieEngine.calculate(person, t, segs, low, t.metForEffort(8))
        assertTrue(loHard.totalKcal > loLight.totalKcal)
    }

    @Test fun retimeTrimsForgottenEndAndKeepsPauses() {
        // Recorded 0..7200 (forgot to stop), paused 1000..1300; the class really ended at 3600.
        val recorded = listOf(Segment(0, 1000), Segment(1000, 1300, paused = true), Segment(1300, 7200))
        val trimmed = Timeline.retime(recorded, 0, 3600)
        assertEquals(listOf(Segment(0, 1000), Segment(1000, 1300, paused = true), Segment(1300, 3600)), trimmed)
        assertEquals(3300L, Timeline.activeSeconds(trimmed))
        // A pause cut by the new end is shortened; one outside the range disappears.
        assertEquals(listOf(Segment(0, 1000), Segment(1000, 1100, paused = true)), Timeline.retime(recorded, 0, 1100))
        assertEquals(listOf(Segment(2000, 3000)), Timeline.retime(recorded, 2000, 3000))
        // Started earlier than the watch did: the extra time is active.
        assertEquals(Segment(-600, 1000), Timeline.retime(recorded, -600, 3600).first())
    }

    @Test fun trimmedTimesOnlyCountHeartRateInside() {
        val hr = (0L..7200L step 5).map { HrSample(it, if (it < 3600) 150 else 70) }
        val full = CalorieEngine.calculate(person, ActivityType.HIIT, listOf(Segment(0, 7200)), hr)
        val trimmed = CalorieEngine.calculate(person, ActivityType.HIIT, Timeline.retime(listOf(Segment(0, 7200)), 0, 3600), hr)
        assertEquals(150, trimmed.avgHr)
        assertTrue(trimmed.activeKcal < full.activeKcal)
    }

    @Test fun editedSessionRoundTripsThroughJson() {
        val cal = CalorieResult(100.0, 150.0, 50.0, 140, 170, 1.0, "test")
        val c = CompletedSession(
            sessionId = 1000, title = "Saturday BodyPump", type = ActivityType.STRENGTH, start = 1000, end = 4600,
            activeSeconds = 3600, segments = listOf(Segment(1000, 4600)), hr = listOf(HrSample(1005, 120)),
            calories = cal,
            recorded = RecordedTimes(1000, 8200, listOf(Segment(1000, 2000), Segment(2000, 2100, true), Segment(2100, 8200))),
        )
        val back = JsonCodec.completedList(JsonCodec.completedList(listOf(c))).single()
        assertEquals(c, back)
        assertNull(JsonCodec.completedList(JsonCodec.completedList(listOf(c.copy(recorded = null)))).single().recorded)
    }
}
