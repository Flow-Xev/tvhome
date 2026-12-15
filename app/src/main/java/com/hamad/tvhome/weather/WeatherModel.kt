package com.hamad.tvhome.weather

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/** What the sky is doing, collapsed from WMO weather codes into the scenes the screensaver can draw. */
enum class Sky { Clear, PartlyCloudy, Cloudy, Fog, Drizzle, Rain, Thunder, Snow }

data class WeatherCity(val id: String, val name: String, val lat: Double, val lon: Double, val tz: String = "Asia/Baghdad")

data class HourForecast(val epochMs: Long, val temp: Int, val code: Int, val rainChance: Int, val isDay: Boolean)

data class WeatherDay(val epochMs: Long, val code: Int, val max: Int, val min: Int, val rainChance: Int)

/** Open-Meteo forecast values with optional, explicitly attributed temperature corroboration. */
data class WeatherSnapshot(
    val city: WeatherCity,
    val fetchedAt: Long,
    /** Forecast timestamp for current conditions, distinct from the device's fetch time. */
    val conditionTimeMs: Long = fetchedAt,
    /** Other displayed forecast details still come from Open-Meteo. */
    val temperatureSource: TemperatureSource = TemperatureSource.OpenMeteo,
    /** The city's offset from UTC, so its sunrise and sunset can be compared with its own clock. */
    val utcOffsetSec: Int,
    val temp: Int,
    val feelsLike: Int,
    val code: Int,
    val isDay: Boolean,
    val humidity: Int,
    val windKmh: Int,
    val windDirDeg: Int,
    val pressureHpa: Int,
    val cloudCover: Int,
    val visibilityKm: Int?,
    val uvIndex: Int?,
    /** Today's sunrise / sunset as minutes after local midnight (null when the feed has none). */
    val sunriseMin: Int?,
    val sunsetMin: Int?,
    val hours: List<HourForecast>,
    val days: List<WeatherDay>,
) {
    val sky: Sky get() = WeatherCodes.sky(code)
}

object WeatherCodes {
    fun sky(code: Int): Sky = when (code) {
        0 -> Sky.Clear
        1, 2 -> Sky.PartlyCloudy
        3 -> Sky.Cloudy
        45, 48 -> Sky.Fog
        51, 53, 55, 56, 57 -> Sky.Drizzle
        61, 63, 65, 66, 67, 80, 81, 82 -> Sky.Rain
        71, 73, 75, 77, 85, 86 -> Sky.Snow
        95, 96, 99 -> Sky.Thunder
        else -> Sky.Cloudy
    }

    fun label(code: Int, isDay: Boolean = true): String = when (code) {
        0 -> if (isDay) "Clear" else "Clear night"
        1 -> if (isDay) "Mostly clear" else "Mostly clear"
        2 -> "Partly cloudy"
        3 -> "Overcast"
        45, 48 -> "Fog"
        51, 53, 55 -> "Drizzle"
        56, 57 -> "Freezing drizzle"
        61 -> "Light rain"
        63 -> "Rain"
        65 -> "Heavy rain"
        66, 67 -> "Freezing rain"
        71 -> "Light snow"
        73 -> "Snow"
        75 -> "Heavy snow"
        77 -> "Snow grains"
        80 -> "Light showers"
        81 -> "Showers"
        82 -> "Heavy showers"
        85, 86 -> "Snow showers"
        95 -> "Thunderstorm"
        96, 99 -> "Thunderstorm, hail"
        else -> "Cloudy"
    }

    fun compass(deg: Int): String {
        val names = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        return names[(((deg % 360) + 360) % 360 + 22) / 45 % 8]
    }
}

/**
 * Where the sun is, as two numbers the sky can be painted from. All inputs are minutes after
 * local midnight, so a cached sunrise from yesterday still places the sun correctly today.
 */
object DayCycle {
    const val FALLBACK_SUNRISE = 6 * 60
    const val FALLBACK_SUNSET = 18 * 60
    private const val HALF_WINDOW = 40f
    private const val GLOW_REACH = 70f

    private fun smooth(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** 0 = deep night … 1 = full day, easing through about 80 minutes around each sun event. */
    fun daylight(nowMin: Float, sunriseMin: Int?, sunsetMin: Int?): Float {
        val rise = (sunriseMin ?: FALLBACK_SUNRISE).toFloat()
        val set = (sunsetMin ?: FALLBACK_SUNSET).toFloat()
        val up = smooth(rise - HALF_WINDOW, rise + HALF_WINDOW, nowMin)
        val down = 1f - smooth(set - HALF_WINDOW, set + HALF_WINDOW, nowMin)
        return (up * down).coerceIn(0f, 1f)
    }

    /** 1 right at sunrise or sunset, fading to 0 about an hour either side. */
    fun glow(nowMin: Float, sunriseMin: Int?, sunsetMin: Int?): Float {
        val rise = (sunriseMin ?: FALLBACK_SUNRISE).toFloat()
        val set = (sunsetMin ?: FALLBACK_SUNSET).toFloat()
        val d = minOf(kotlin.math.abs(nowMin - rise), kotlin.math.abs(nowMin - set))
        return (1f - d / GLOW_REACH).coerceIn(0f, 1f)
    }

    /** Fraction 0..1 of the way from sunrise to sunset; outside daylight it keeps running for the moon. */
    fun arc(nowMin: Float, sunriseMin: Int?, sunsetMin: Int?): Float {
        val rise = (sunriseMin ?: FALLBACK_SUNRISE).toFloat()
        val set = (sunsetMin ?: FALLBACK_SUNSET).toFloat()
        return (nowMin - rise) / (set - rise)
    }
}

/** Three-stop sky gradient. */
data class SkyColors(val top: Color, val mid: Color, val bottom: Color)

object SkyPalette {
    private class Pair2(val day: Color, val night: Color)

    private fun c(day: Long, night: Long) = Pair2(Color(day), Color(night))

    private val TOP = mapOf(
        Sky.Clear to c(0xFF1F6FD1, 0xFF040A1E),
        Sky.PartlyCloudy to c(0xFF3A7CC4, 0xFF060D22),
        Sky.Cloudy to c(0xFF5A6772, 0xFF0D1218),
        Sky.Fog to c(0xFF8895A0, 0xFF181E25),
        Sky.Drizzle to c(0xFF4C5963, 0xFF0A0F15),
        Sky.Rain to c(0xFF38434E, 0xFF070B10),
        Sky.Thunder to c(0xFF262D37, 0xFF04060A),
        Sky.Snow to c(0xFF78879A, 0xFF141C29),
    )
    private val BOTTOM = mapOf(
        Sky.Clear to c(0xFF8FCBF6, 0xFF1A2B4D),
        Sky.PartlyCloudy to c(0xFF9CC7E8, 0xFF1B2A48),
        Sky.Cloudy to c(0xFF98A4AE, 0xFF272F38),
        Sky.Fog to c(0xFFC8CFD4, 0xFF39424A),
        Sky.Drizzle to c(0xFF84919B, 0xFF1D252D),
        Sky.Rain to c(0xFF65727D, 0xFF1A2129),
        Sky.Thunder to c(0xFF48525D, 0xFF141921),
        Sky.Snow to c(0xFFCAD4DD, 0xFF3A4759),
    )
    /** How much of the warm sunrise / sunset glow shows through each kind of sky. */
    private val CLEARNESS = mapOf(
        Sky.Clear to 1f, Sky.PartlyCloudy to 0.85f, Sky.Cloudy to 0.5f, Sky.Fog to 0.35f,
        Sky.Drizzle to 0.3f, Sky.Rain to 0.2f, Sky.Snow to 0.3f, Sky.Thunder to 0.1f,
    )
    private val GLOW_MID = Color(0xFFE4766A)
    private val GLOW_LOW = Color(0xFFF7B955)
    private val GLOW_TOP = Color(0xFF3A4A86)

    fun colors(sky: Sky, daylight: Float, glow: Float): SkyColors {
        val top = TOP.getValue(sky)
        val bottom = BOTTOM.getValue(sky)
        var t = lerp(top.night, top.day, daylight)
        var b = lerp(bottom.night, bottom.day, daylight)
        var m = lerp(t, b, 0.55f)
        val g = glow * CLEARNESS.getValue(sky)
        t = lerp(t, GLOW_TOP, g * 0.35f)
        m = lerp(m, GLOW_MID, g * 0.7f)
        b = lerp(b, GLOW_LOW, g * 0.85f)
        return SkyColors(t, m, b)
    }
}

/** Which layers of the scene a sky switches on. Pure data, so it unit-tests. */
data class SceneRecipe(
    val clouds: Int,
    val cloudDark: Float,
    val rainDrops: Int,
    val rainSlant: Float,
    val snowFlakes: Int,
    val fog: Float,
    val lightning: Boolean,
    /** 0..1 how clearly the sun, moon and stars show through. */
    val celestial: Float,
)

object SceneRecipes {
    fun of(sky: Sky): SceneRecipe = when (sky) {
        Sky.Clear -> SceneRecipe(2, 0f, 0, 0f, 0, 0f, false, 1f)
        Sky.PartlyCloudy -> SceneRecipe(6, 0.05f, 0, 0f, 0, 0f, false, 0.8f)
        Sky.Cloudy -> SceneRecipe(10, 0.25f, 0, 0f, 0, 0f, false, 0.25f)
        Sky.Fog -> SceneRecipe(4, 0.1f, 0, 0f, 0, 0.75f, false, 0.12f)
        Sky.Drizzle -> SceneRecipe(10, 0.4f, 70, 0.10f, 0, 0.12f, false, 0.1f)
        Sky.Rain -> SceneRecipe(11, 0.55f, 150, 0.16f, 0, 0.15f, false, 0f)
        Sky.Thunder -> SceneRecipe(12, 0.75f, 180, 0.24f, 0, 0.1f, true, 0f)
        Sky.Snow -> SceneRecipe(8, 0.15f, 0, 0f, 110, 0.18f, false, 0.2f)
    }
}
