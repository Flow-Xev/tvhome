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

    @Test fun packingBalancesTheShortRowsInsteadOfStrandingAThinFinalRow() {
        val rows = AmbientLayout.pack(all)
        assertEquals(4, rows.size)
        assertEquals(listOf(3, 3, 4, 4), rows.map { row -> row.sumOf { it.span } }.sorted())
        assertEquals(emptyList<List<AmbientWidget>>(), AmbientLayout.pack(emptyList()))
    }

    @Test fun driftNeverMakesNeighboursTouch() {
        // Two neighbours can each move AMP towards the other, so the gutter must exceed 2 * AMP.
        assertTrue(AmbientLayout.GUTTER > 2 * Drift.AMP_X)
        assertTrue(AmbientLayout.GUTTER > 2 * Drift.AMP_Y)
    }

    @Test fun wanderAndDriftNeverCarryCardsPastTheSafeMargin() {
        val slack = 8f // always keep a little clear of the edge
        assertTrue(Wander.AMP_X + Drift.AMP_X <= AmbientLayout.SAFE_X + AmbientLayout.GUTTER / 2 - slack)
        assertTrue(Wander.AMP_Y + Drift.AMP_Y <= AmbientLayout.SAFE_Y + AmbientLayout.GUTTER / 2 - slack)
    }

    @Test fun pillsAreNoWiderThanTheirContentNeeds() {
        val slots = AmbientLayout.place(AmbientLayout.pack(all), 848f, 452f)
        slots.forEach { assertTrue("${it.widget} is ${it.w} dp wide", it.w <= it.widget.prefW) }
        assertTrue(slots.first { it.widget == AmbientWidget.Time }.w <= 230f)
        assertTrue(slots.first { it.widget == AmbientWidget.Weather }.w <= 300f)
    }

    @Test fun aNarrowPillStaysCentredInItsColumns() {
        val rows = listOf(listOf(AmbientWidget.Time, AmbientWidget.Weather))
        val slots = AmbientLayout.place(rows, 848f, 452f)
        val centre = slots.map { it.x + it.w / 2f }
        // Time owns columns 0-1 and Weather columns 2-3; each pill is centred on its own columns.
        assertEquals(848f / 4f, centre[0], 0.01f)
        assertEquals(848f * 3f / 4f, centre[1], 0.01f)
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

    @Test fun rowHeightScalesUpOnLargeScreensButRemainsBoundedForSparseLayouts() {
        val large = AmbientLayout.place(AmbientLayout.pack(all), 1720f, 1020f)
        assertTrue(large.all { it.h > 200f })
        val sparse = AmbientLayout.place(listOf(listOf(AmbientWidget.Weather, AmbientWidget.Time)), 1720f, 1020f)
        assertTrue(sparse.all { it.h == AmbientLayout.MAX_ROW_H - AmbientLayout.GUTTER })
    }

    @Test fun staleAndWrongCityWeatherIsNotPresentedAsCurrent() {
        val now = 10_000_000L
        assertTrue(weatherSnapshotUsable("baghdad", now - 20 * 60_000L, "baghdad", now))
        assertTrue(weatherSnapshotUsable("baghdad", now - AMBIENT_WEATHER_MAX_AGE_MS, "baghdad", now))
        assertTrue(!weatherSnapshotUsable("baghdad", now, "london", now))
        assertTrue(!weatherSnapshotUsable("baghdad", now - AMBIENT_WEATHER_MAX_AGE_MS - 1, "baghdad", now))
        assertTrue(!weatherSnapshotUsable("baghdad", now + 1, "baghdad", now))
        assertTrue(!weatherSnapshotUsable(null, now, "baghdad", now))
    }

    @Test fun hourlyForecastSkipsOldPointsAndReportsWhenNothingIsUseful() {
        val now = 3_600_000L
        assertEquals(1, hourlyStartIndex(listOf(0L, now - 29 * 60_000L, now + 30 * 60_000L), now))
        assertEquals(-1, hourlyStartIndex(listOf(0L, now - 31 * 60_000L), now))
        assertEquals(-1, hourlyStartIndex(emptyList(), now))
    }

    @Test fun unavailableWeatherForecastCardsAreRemovedButOfflineWidgetsRemain() {
        val offline = visibleWidgets(
            hiddenIds = setOf("date"),
            weatherAvailable = false,
            hourlyAvailable = false,
            weekAvailable = false,
            airAvailable = false,
            sunAvailable = false,
        )
        assertEquals(listOf(AmbientWidget.Time, AmbientWidget.Prayer, AmbientWidget.Moon), offline)

        val partial = visibleWidgets(
            hiddenIds = emptySet(),
            weatherAvailable = true,
            hourlyAvailable = false,
            weekAvailable = true,
            airAvailable = false,
            sunAvailable = false,
        )
        assertTrue(AmbientWidget.Week in partial)
        assertTrue(AmbientWidget.Hourly !in partial)
        assertTrue(AmbientWidget.Air !in partial)
        assertTrue(AmbientWidget.Sun !in partial)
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
