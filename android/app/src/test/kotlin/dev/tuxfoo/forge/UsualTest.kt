// SPDX-License-Identifier: GPL-3.0-or-later

package dev.tuxfoo.forge

import dev.tuxfoo.forge.calc.Usual
import dev.tuxfoo.forge.model.*
import org.junit.Assert.*
import org.junit.Test

class UsualTest {
    private val day = 86_400L

    private fun cls(
        n: Int, kcal: Double, avgHr: Int?, title: String = "Spin", type: ActivityType = ActivityType.SPIN,
        minutes: Int = 45, coverage: Double = 1.0,
    ) = CompletedSession(
        sessionId = n.toLong(), title = title, type = type, start = n * day, end = n * day + minutes * 60,
        activeSeconds = minutes * 60L, segments = emptyList(),
        calories = CalorieResult(kcal, kcal + 50, 50.0, avgHr, avgHr?.plus(15), coverage, "test"),
    )

    /** Five earlier Spin classes: 45 min, ~500 kcal, ~140 bpm. */
    private val spins = listOf(
        cls(1, 490.0, 138), cls(2, 510.0, 141), cls(3, 500.0, 140), cls(4, 495.0, 139), cls(5, 505.0, 142),
    )

    @Test fun needsThreeEarlierClasses() {
        assertNull(Usual.compare(cls(10, 700.0, 160), spins.take(2)))
        assertNotNull(Usual.compare(cls(10, 700.0, 160), spins.take(3)))
    }

    @Test fun typicalClassSaysNothing() {
        val c = Usual.compare(cls(10, 520.0, 142), spins)!!
        assertTrue(c.messages.isEmpty())
        assertEquals(5, c.baseline.count)
        assertTrue(c.baseline.byClass)
    }

    @Test fun moreCaloriesAndHigherHeartRate() {
        val c = Usual.compare(cls(10, 600.0, 151), spins)!!
        assertEquals(
            listOf(
                "You burned 100 kcal more than usual for Spin.",
                "Your heart rate averaged 11 bpm higher than usual for Spin.",
            ),
            c.messages,
        )
    }

    @Test fun fewerCaloriesAndLowerHeartRate() {
        val c = Usual.compare(cls(10, 400.0, 131), spins)!!
        assertEquals(
            listOf(
                "You burned 100 kcal fewer than usual for Spin.",
                "Your heart rate averaged 9 bpm lower than usual for Spin.",
            ),
            c.messages,
        )
    }

    @Test fun shorterClassAtTheUsualPaceIsTypical() {
        // 30 min at the usual ~11.1 kcal/min: fewer calories only because it was shorter.
        val c = Usual.compare(cls(10, 333.0, 140, minutes = 30), spins)!!
        assertTrue(c.messages.isEmpty())
    }

    @Test fun lengthIsNamedWhenItDiffers() {
        val c = Usual.compare(cls(10, 450.0, 140, minutes = 30), spins)!!
        assertEquals(listOf("You burned 117 kcal more than usual for 30 minutes of Spin."), c.messages)
    }

    @Test fun fallsBackToClassType() {
        // Only one earlier "Tuesday Spin", but five Spin-type classes.
        val c = Usual.compare(cls(10, 600.0, 140, title = "Tuesday Spin"), spins + cls(6, 500.0, 140, title = "Tuesday Spin"))!!
        assertFalse(c.baseline.byClass)
        assertEquals("Spin", c.baseline.name)
        assertEquals("your last 6 Spin classes", c.baseline.description)
    }

    @Test fun usesTheSameClassWhenThereIsEnough() {
        val pump = listOf(1, 2, 3).map { cls(it + 20, 300.0, 120, title = "BodyPump", type = ActivityType.STRENGTH) }
        val circuits = listOf(1, 2, 3).map { cls(it + 30, 450.0, 135, title = "Circuits", type = ActivityType.STRENGTH) }
        val c = Usual.compare(cls(40, 300.0, 120, title = "BodyPump", type = ActivityType.STRENGTH), pump + circuits)!!
        assertTrue(c.baseline.byClass)
        assertTrue(c.messages.isEmpty())
    }

    @Test fun unreliableClassesAreLeftOut() {
        val poor = listOf(cls(6, 100.0, 90, coverage = 0.3), cls(7, 100.0, 90, minutes = 5))
        val c = Usual.compare(cls(10, 500.0, 140), spins + poor)!!
        assertEquals(5, c.baseline.count)
        assertTrue(c.messages.isEmpty())
        // And no comparison for a class that is itself unreliable.
        assertNull(Usual.compare(cls(10, 500.0, 140, coverage = 0.5), spins))
    }

    @Test fun onlyEarlierClassesCount() {
        assertNull(Usual.compare(cls(0, 500.0, 140), spins))
    }

    @Test fun usesTheTenMostRecent() {
        val old = (1..10).map { cls(it, 300.0, 120) }           // long ago: much easier
        val recent = (11..20).map { cls(it, 500.0, 140) }       // last 10
        val c = Usual.compare(cls(30, 500.0, 140), old + recent)!!
        assertEquals(10, c.baseline.count)
        assertTrue(c.messages.isEmpty())
    }
}
