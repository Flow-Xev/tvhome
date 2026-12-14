package com.hamad.tvhome.home

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt

/** Current weather where the TV is, located by its IP (no permission, no key). */
data class WeatherNow(
    val tempC: Int,
    val hiC: Int,
    val loC: Int,
    val label: String,
    val kind: WeatherKind,
    val isDay: Boolean,
    val city: String,
)

enum class WeatherKind { Clear, PartlyCloudy, Cloudy, Fog, Rain, Snow, Storm }

object LocalWeather {
    private const val TAG = "LocalWeather"
    private const val MAX_AGE_MS = 30 * 60_000L
    @Volatile private var cached: WeatherNow? = null
    @Volatile private var cachedAt = 0L
    @Volatile private var place: Triple<Double, Double, String>? = null

    suspend fun get(): WeatherNow? {
        val now = System.currentTimeMillis()
        cached?.let { if (now - cachedAt < MAX_AGE_MS) return it }
        return withContext(Dispatchers.IO) {
            try {
                val (lat, lon, city) = place ?: locate()?.also { place = it } ?: return@withContext cached
                val o = JSONObject(fetch(
                    "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                        "&current=temperature_2m,weather_code,is_day" +
                        "&daily=temperature_2m_max,temperature_2m_min&timezone=auto&forecast_days=1",
                ) ?: return@withContext cached)
                val c = o.getJSONObject("current")
                val d = o.getJSONObject("daily")
                val code = c.optInt("weather_code")
                WeatherNow(
                    tempC = c.optDouble("temperature_2m").roundToInt(),
                    hiC = d.getJSONArray("temperature_2m_max").optDouble(0).roundToInt(),
                    loC = d.getJSONArray("temperature_2m_min").optDouble(0).roundToInt(),
                    label = label(code),
                    kind = kind(code),
                    isDay = c.optInt("is_day", 1) == 1,
                    city = city,
                ).also { cached = it; cachedAt = System.currentTimeMillis() }
            } catch (e: Exception) {
                Log.w(TAG, "weather failed", e)
                cached
            }
        }
    }

    private fun locate(): Triple<Double, Double, String>? {
        fetch("https://ipwho.is/")?.let { JSONObject(it) }?.takeIf { it.optBoolean("success") }?.let {
            return Triple(it.getDouble("latitude"), it.getDouble("longitude"), it.optString("city"))
        }
        fetch("https://ipapi.co/json/")?.let { JSONObject(it) }?.takeIf { it.has("latitude") }?.let {
            return Triple(it.getDouble("latitude"), it.getDouble("longitude"), it.optString("city"))
        }
        return null
    }

    private fun fetch(url: String): String? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 7000
        conn.readTimeout = 9000
        conn.setRequestProperty("User-Agent", "tvhome/1.1")
        try {
            if (conn.responseCode in 200..299) conn.inputStream.bufferedReader().readText() else null
        } finally {
            conn.disconnect()
        }
    } catch (e: Exception) {
        null
    }

    private fun kind(code: Int) = when (code) {
        0, 1 -> WeatherKind.Clear
        2 -> WeatherKind.PartlyCloudy
        3 -> WeatherKind.Cloudy
        45, 48 -> WeatherKind.Fog
        in 51..67, in 80..82 -> WeatherKind.Rain
        in 71..77, 85, 86 -> WeatherKind.Snow
        in 95..99 -> WeatherKind.Storm
        else -> WeatherKind.Cloudy
    }

    private fun label(code: Int) = when (code) {
        0 -> "Clear"
        1 -> "Mostly clear"
        2 -> "Partly cloudy"
        3 -> "Cloudy"
        45, 48 -> "Fog"
        in 51..57 -> "Drizzle"
        in 61..67 -> "Rain"
        in 71..77 -> "Snow"
        in 80..82 -> "Showers"
        85, 86 -> "Snow showers"
        in 95..99 -> "Thunderstorm"
        else -> "Cloudy"
    }
}
