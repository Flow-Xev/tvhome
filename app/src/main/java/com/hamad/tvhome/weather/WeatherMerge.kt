package com.hamad.tvhome.weather

import kotlin.math.abs
import kotlin.math.roundToInt
import java.util.Locale

/** A point forecast observation used only to corroborate Open-Meteo's current temperature. */
data class ProviderTemperature(
    val temperatureC: Int,
    val forecastTimeMs: Long,
)

data class TemperatureMerge(
    val temperatureC: Int,
    val source: TemperatureSource,
)

enum class TemperatureSource(val label: String) {
    OpenMeteo("Open-Meteo"),
    Blended("Open-Meteo + MET Norway"),
}

/**
 * Keep the primary feed when the providers are not describing roughly the same time or disagree
 * substantially. Averaging a stale or outlying point forecast would imply accuracy we do not have.
 */
object WeatherMerge {
    const val MAX_TIME_DIFFERENCE_MS = 90L * 60L * 1000L
    const val MAX_TEMPERATURE_DIFFERENCE_C = 8

    fun temperature(
        primary: ProviderTemperature,
        second: ProviderTemperature?,
    ): TemperatureMerge {
        if (second == null) return TemperatureMerge(primary.temperatureC, TemperatureSource.OpenMeteo)
        if (abs(primary.forecastTimeMs - second.forecastTimeMs) > MAX_TIME_DIFFERENCE_MS) {
            return TemperatureMerge(primary.temperatureC, TemperatureSource.OpenMeteo)
        }
        if (abs(primary.temperatureC - second.temperatureC) > MAX_TEMPERATURE_DIFFERENCE_C) {
            return TemperatureMerge(primary.temperatureC, TemperatureSource.OpenMeteo)
        }
        val mean = ((primary.temperatureC + second.temperatureC) / 2.0).roundToInt()
        return TemperatureMerge(mean, TemperatureSource.Blended)
    }
}

/** Maps MET Norway's documented symbol_code family onto WMO codes used by the UI. */
object MetNorwaySymbols {
    fun toWmoCode(symbolCode: String?): Int? {
        val symbol = symbolCode?.lowercase(Locale.ROOT)?.substringBefore('_') ?: return null
        return when {
            symbol in setOf("clearsky", "fair") -> if (symbol == "clearsky") 0 else 1
            symbol.contains("partlycloudy") -> 2
            symbol.contains("cloudy") -> 3
            symbol.contains("fog") -> 45
            symbol.contains("thunder") -> 95
            symbol.contains("snow") -> if (symbol.contains("heavy")) 75 else 71
            symbol.contains("sleet") -> 66
            symbol.contains("rain") -> when {
                symbol.contains("heavy") -> 65
                symbol.contains("light") -> 61
                else -> 63
            }
            else -> null
        }
    }
}
