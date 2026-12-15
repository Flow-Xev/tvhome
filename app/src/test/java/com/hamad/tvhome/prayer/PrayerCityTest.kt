package com.hamad.tvhome.prayer

import com.hamad.tvhome.weather.WeatherCities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrayerCityTest {
    private val now = 1_765_800_000_000L // mid-December 2025

    @Test fun anantnagUsesItsOwnClockNotBaghdads() {
        val cfg = PrayerConfig.jafariFor(WeatherCities.byId("anantnag"), now)
        assertEquals("Asia/Kolkata", cfg.zoneId)
        assertEquals(5.5, cfg.utcOffsetHours, 0.001)
        assertEquals("Anantnag", cfg.placeName)
        assertEquals(33.7311, cfg.latitude, 0.0001)
    }

    @Test fun baghdadStillWorksWhenSelected() {
        val cfg = PrayerConfig.jafariFor(WeatherCities.byId("baghdad"), now)
        assertEquals(3.0, cfg.utcOffsetHours, 0.001)
    }

    @Test fun noonPrayerIsNearMiddayLocalTimeInAnantnag() {
        val cfg = PrayerConfig.jafariFor(WeatherCities.byId("anantnag"), now)
        val dhuhr = PrayerTimes.forDay(2025, 12, 15, cfg).getValue(Prayer.Dhuhr)
        assertTrue("Dhuhr at $dhuhr min", dhuhr in 12 * 60..12 * 60 + 30)
    }
}
