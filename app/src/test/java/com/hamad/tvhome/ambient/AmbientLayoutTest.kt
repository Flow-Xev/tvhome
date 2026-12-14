package com.hamad.tvhome.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbientLayoutTest {
    private val all = AmbientWidget.entries

    @Test fun tenWidgetsExist() = assertEquals(10, all.size)

    @Test fun everyWidgetIsPlacedExactlyOnce() {
        val rows = AmbientLayout.pack(all)
        assertEquals(all.toSet(), rows.flatten().toSet())
        assertEquals(all.size, rows.flatten().size)
        rows.forEach { row -> assertTrue(row.sumOf { it.span } <= AmbientLayout.COLS) }
    }

    @Test fun driftNeverMakesNeighboursTouch() {
        // Two neighbours can each move AMP towards the other, so the gutter must exceed 2 * AMP.
        assertTrue(AmbientLayout.GUTTER > 2 * Drift.AMP_X)
        assertTrue(AmbientLayout.GUTTER > 2 * Drift.AMP_Y)
    }

    @Test fun slotsStayInsideTheAreaAndDoNotOverlap() {
        val slots = AmbientLayout.place(AmbientLayout.pack(all), 880f, 480f)
        slots.forEach {
            assertTrue(it.x >= 0f && it.y >= 0f && it.x + it.w <= 880f && it.y + it.h <= 480f)
        }
        for (a in slots) for (b in slots) {
            if (a === b) continue
            val apart = a.x + a.w <= b.x || b.x + b.w <= a.x || a.y + a.h <= b.y || b.y + b.h <= a.y
            assertTrue("${a.widget} overlaps ${b.widget}", apart)
        }
    }

    @Test fun allTenCardsStayTallEnoughForTheirContent() {
        val slots = AmbientLayout.place(AmbientLayout.pack(all), 880f, 480f)
        slots.forEach { assertTrue("${it.widget} is ${it.h} dp tall", it.h >= 94f) }
    }

    @Test fun wanderStaysInsideTheSafeMargins() {
        for (t in 0..2000 step 7) {
            assertTrue(kotlin.math.abs(Wander.x(t.toDouble())) <= Wander.AMP_X + 0.01f)
            assertTrue(kotlin.math.abs(Wander.y(t.toDouble())) <= Wander.AMP_Y + 0.01f)
        }
        // Wander plus a card's own drift must stay inside the 40 / 30 dp margins and the half gutter.
        assertTrue(Wander.AMP_X + Drift.AMP_X <= 40f + AmbientLayout.GUTTER / 2f)
        assertTrue(Wander.AMP_Y + Drift.AMP_Y <= 30f + AmbientLayout.GUTTER / 2f)
    }

    @Test fun everyCardIsAlwaysMoving() {
        // Burn-in guard: over any second, each card's position changes by a visible amount.
        for (index in 0 until 10) {
            var t = 0.0
            while (t < 1000.0) {
                val dx = Wander.x(t + 1) + Drift.x(index, t + 1) - Wander.x(t) - Drift.x(index, t)
                val dy = Wander.y(t + 1) + Drift.y(index, t + 1) - Wander.y(t) - Drift.y(index, t)
                assertTrue("card $index stalls at ${t}s", kotlin.math.hypot(dx, dy) > 0.2f)
                t += 0.5
            }
        }
    }

    @Test fun moonPhaseIsFullNearKnownFullMoon() {
        // 2000-01-21 04:40 UTC was a full moon.
        val f = MoonPhase.fraction(948429600000L)
        assertEquals("Full moon", MoonPhase.name(f))
    }
}
