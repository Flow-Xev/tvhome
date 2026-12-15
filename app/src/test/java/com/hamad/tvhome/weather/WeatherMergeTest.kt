package com.hamad.tvhome.weather

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WeatherMergeTest {
    @Test
    fun nearbyAgreeingSourcesBlendAndDiscloseBothProviders() {
        val result = WeatherMerge.temperature(
            ProviderTemperature(20, 1_000_000L),
            ProviderTemperature(22, 1_030_000L),
        )

        assertEquals(21, result.temperatureC)
        assertEquals(TemperatureSource.Blended, result.source)
        assertEquals("Open-Meteo + MET Norway", result.source.label)
    }

    @Test
    fun missingSecondProviderKeepsPrimary() {
        val result = WeatherMerge.temperature(ProviderTemperature(-3, 1_000_000L), null)
        assertEquals(-3, result.temperatureC)
        assertEquals(TemperatureSource.OpenMeteo, result.source)
    }

    @Test
    fun staleOrDisagreeingSecondProviderIsIgnored() {
        val primary = ProviderTemperature(18, 1_000_000L)
        val stale = WeatherMerge.temperature(
            primary,
            ProviderTemperature(18, 1_000_000L + WeatherMerge.MAX_TIME_DIFFERENCE_MS + 1),
        )
        val outlier = WeatherMerge.temperature(primary, ProviderTemperature(27, 1_000_000L))

        assertEquals(18, stale.temperatureC)
        assertEquals(TemperatureSource.OpenMeteo, stale.source)
        assertEquals(18, outlier.temperatureC)
        assertEquals(TemperatureSource.OpenMeteo, outlier.source)
    }

    @Test
    fun negativeTemperaturesBlendWithoutLosingSign() {
        val result = WeatherMerge.temperature(
            ProviderTemperature(-4, 0L),
            ProviderTemperature(-2, 0L),
        )
        assertEquals(-3, result.temperatureC)
    }

    @Test
    fun metNorwaySymbolsMapToKnownConditions() {
        assertEquals(0, MetNorwaySymbols.toWmoCode("clearsky_night"))
        assertEquals(2, MetNorwaySymbols.toWmoCode("partlycloudy_day"))
        assertEquals(45, MetNorwaySymbols.toWmoCode("fog"))
        assertEquals(65, MetNorwaySymbols.toWmoCode("heavyrain"))
        assertEquals(95, MetNorwaySymbols.toWmoCode("rainandthunder_day"))
        assertNull(MetNorwaySymbols.toWmoCode("unknown_symbol"))
    }
}
