package com.hamad.tvhome.weather

import android.content.Context
import android.util.Log
import com.hamad.tvhome.prefs.LauncherPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

object WeatherCities {
    val all = listOf(
        WeatherCity("anantnag", "Anantnag", 33.7311, 75.1487),
        WeatherCity("srinagar", "Srinagar", 34.0837, 74.7973),
        WeatherCity("jammu", "Jammu", 32.7266, 74.8570),
        WeatherCity("delhi", "Delhi", 28.6139, 77.2090),
        WeatherCity("mumbai", "Mumbai", 19.0760, 72.8777),
        WeatherCity("baghdad", "Baghdad", 33.3152, 44.3661),
        WeatherCity("basra", "Basra", 30.5085, 47.7804),
        WeatherCity("erbil", "Erbil", 36.1912, 44.0092),
        WeatherCity("najaf", "Najaf", 32.0000, 44.3360),
        WeatherCity("karbala", "Karbala", 32.6160, 44.0249),
        WeatherCity("mosul", "Mosul", 36.3400, 43.1300),
        WeatherCity("kirkuk", "Kirkuk", 35.4681, 44.3922),
        WeatherCity("sulaymaniyah", "Sulaymaniyah", 35.5613, 45.4300),
        WeatherCity("nasiriyah", "Nasiriyah", 31.0580, 46.2573),
        WeatherCity("dubai", "Dubai", 25.2048, 55.2708),
        WeatherCity("riyadh", "Riyadh", 24.7136, 46.6753),
        WeatherCity("istanbul", "Istanbul", 41.0082, 28.9784),
        WeatherCity("london", "London", 51.5072, -0.1276),
    )

    fun byId(id: String): WeatherCity = all.firstOrNull { it.id == id } ?: all.first()
}

/**
 * One process-wide weather feed (Open-Meteo, keyless) shared by Home's pill, the Weather screen and
 * the screensaver. The last good response is cached per city so a short outage keeps showing real,
 * recent numbers; anything older than [MAX_AGE_MS] is dropped rather than shown as current.
 */
class WeatherRepository private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("weather", Context.MODE_PRIVATE)
    private val launcherPrefs = LauncherPrefs.get(appContext)
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
    private val lock = Mutex()
    private val _snapshot = MutableStateFlow<WeatherSnapshot?>(null)
    val snapshot: StateFlow<WeatherSnapshot?> = _snapshot.asStateFlow()

    init {
        val city = WeatherCities.byId(launcherPrefs.state.value.weatherCity)
        _snapshot.value = cached(city)
    }

    /** Fetches the selected city unless a fresh enough answer is already held. */
    suspend fun refresh(force: Boolean = false) = lock.withLock {
        val city = WeatherCities.byId(launcherPrefs.state.value.weatherCity)
        val held = _snapshot.value
        if (!force && held != null && held.city.id == city.id && now() - held.fetchedAt < FRESH_MS) return@withLock
        val body = withContext(Dispatchers.IO) { fetch(city) }
        val fresh = body?.let { parse(city, it) }
        if (fresh != null) {
            prefs.edit().putString(key(city), body).putLong(key(city) + "_at", fresh.fetchedAt).apply()
            _snapshot.value = fresh
        } else if (held == null || held.city.id != city.id) {
            _snapshot.value = cached(city)
        }
    }

    private fun now() = System.currentTimeMillis()

    private fun key(city: WeatherCity) = "wx_${city.id}"

    private fun cached(city: WeatherCity): WeatherSnapshot? {
        val at = prefs.getLong(key(city) + "_at", 0L)
        if (now() - at > MAX_AGE_MS) return null
        val body = prefs.getString(key(city), null) ?: return null
        return parse(city, body, fetchedAt = at)
    }

    private fun fetch(city: WeatherCity): String? = try {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=${city.lat}&longitude=${city.lon}" +
            "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,is_day," +
            "cloud_cover,pressure_msl,wind_speed_10m,wind_direction_10m" +
            "&hourly=temperature_2m,weather_code,precipitation_probability,is_day,visibility,uv_index" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,sunrise,sunset,precipitation_probability_max" +
            "&timezone=auto&forecast_days=7&wind_speed_unit=kmh"
        val req = Request.Builder().url(url).header("Accept", "application/json").build()
        http.newCall(req).execute().use { r ->
            if (r.isSuccessful) r.body?.string() else null.also { Log.w(TAG, "HTTP ${r.code}") }
        }
    } catch (e: IOException) {
        Log.w(TAG, "Fetch failed", e)
        null
    }

    private fun parse(city: WeatherCity, body: String, fetchedAt: Long = now()): WeatherSnapshot? = runCatching {
        val o = JSONObject(body)
        val offsetMs = o.optLong("utc_offset_seconds", 0L) * 1000L
        val cur = o.getJSONObject("current")
        val hourly = o.getJSONObject("hourly")
        val daily = o.getJSONObject("daily")

        val hTimes = hourly.getJSONArray("time")
        val first = (0 until hTimes.length()).firstOrNull { localToEpoch(hTimes.getString(it), offsetMs) >= fetchedAt - HOUR_MS / 2 } ?: 0
        val last = minOf(hTimes.length(), first + 24)
        val hours = (first until last).map { i ->
            HourForecast(
                epochMs = localToEpoch(hTimes.getString(i), offsetMs),
                temp = hourly.getJSONArray("temperature_2m").num(i),
                code = hourly.getJSONArray("weather_code").getInt(i),
                rainChance = hourly.getJSONArray("precipitation_probability").optInt(i, 0),
                isDay = hourly.getJSONArray("is_day").optInt(i, 1) == 1,
            )
        }
        val dTimes = daily.getJSONArray("time")
        val days = (0 until dTimes.length()).map { i ->
            WeatherDay(
                epochMs = localToEpoch(dTimes.getString(i) + "T12:00", offsetMs),
                code = daily.getJSONArray("weather_code").getInt(i),
                max = daily.getJSONArray("temperature_2m_max").num(i),
                min = daily.getJSONArray("temperature_2m_min").num(i),
                rainChance = daily.getJSONArray("precipitation_probability_max").optInt(i, 0),
            )
        }
        val vis = hourly.optJSONArray("visibility")?.takeIf { first < it.length() && !it.isNull(first) }?.getDouble(first)
        val uv = hourly.optJSONArray("uv_index")?.takeIf { first < it.length() && !it.isNull(first) }?.getDouble(first)
        WeatherSnapshot(
            city = city,
            fetchedAt = fetchedAt,
            utcOffsetSec = (offsetMs / 1000L).toInt(),
            temp = Math.round(cur.getDouble("temperature_2m")).toInt(),
            feelsLike = Math.round(cur.getDouble("apparent_temperature")).toInt(),
            code = cur.getInt("weather_code"),
            isDay = cur.optInt("is_day", 1) == 1,
            humidity = cur.optInt("relative_humidity_2m", 0),
            windKmh = Math.round(cur.optDouble("wind_speed_10m", 0.0)).toInt(),
            windDirDeg = Math.round(cur.optDouble("wind_direction_10m", 0.0)).toInt(),
            pressureHpa = Math.round(cur.optDouble("pressure_msl", 0.0)).toInt(),
            cloudCover = cur.optInt("cloud_cover", 0),
            visibilityKm = vis?.let { Math.round(it / 1000.0).toInt() },
            uvIndex = uv?.let { Math.round(it).toInt() },
            sunriseMin = minutesOfDay(daily.optJSONArray("sunrise")?.optString(0)),
            sunsetMin = minutesOfDay(daily.optJSONArray("sunset")?.optString(0)),
            hours = hours,
            days = days,
        )
    }.onFailure { Log.w(TAG, "Parse failed", it) }.getOrNull()

    private fun JSONArray.num(i: Int): Int = Math.round(getDouble(i)).toInt()

    /** "2026-12-09T06:55" is local time at the city; [offsetMs] is that city's UTC offset. */
    private fun localToEpoch(local: String, offsetMs: Long): Long {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return (f.parse(local)?.time ?: 0L) - offsetMs
    }

    private fun minutesOfDay(local: String?): Int? {
        if (local == null || local.length < 16) return null
        val h = local.substring(11, 13).toIntOrNull() ?: return null
        val m = local.substring(14, 16).toIntOrNull() ?: return null
        return h * 60 + m
    }

    companion object {
        private const val TAG = "Weather"
        private const val HOUR_MS = 60L * 60 * 1000
        private const val FRESH_MS = 15L * 60 * 1000
        private const val MAX_AGE_MS = 12L * HOUR_MS

        @Volatile private var instance: WeatherRepository? = null

        fun get(context: Context): WeatherRepository =
            instance ?: synchronized(this) {
                instance ?: WeatherRepository(context.applicationContext).also { instance = it }
            }
    }
}
