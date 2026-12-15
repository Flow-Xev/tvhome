package com.hamad.tvhome.weather

import android.content.Context
import android.util.Log
import com.hamad.tvhome.prefs.LauncherPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

object WeatherCities {
    val all = listOf(
        WeatherCity("anantnag", "Anantnag", 33.7311, 75.1487, "Asia/Kolkata"),
        WeatherCity("srinagar", "Srinagar", 34.0837, 74.7973, "Asia/Kolkata"),
        WeatherCity("jammu", "Jammu", 32.7266, 74.8570, "Asia/Kolkata"),
        WeatherCity("delhi", "Delhi", 28.6139, 77.2090, "Asia/Kolkata"),
        WeatherCity("mumbai", "Mumbai", 19.0760, 72.8777, "Asia/Kolkata"),
        WeatherCity("baghdad", "Baghdad", 33.3152, 44.3661),
        WeatherCity("basra", "Basra", 30.5085, 47.7804),
        WeatherCity("erbil", "Erbil", 36.1912, 44.0092),
        WeatherCity("najaf", "Najaf", 32.0000, 44.3360),
        WeatherCity("karbala", "Karbala", 32.6160, 44.0249),
        WeatherCity("mosul", "Mosul", 36.3400, 43.1300),
        WeatherCity("kirkuk", "Kirkuk", 35.4681, 44.3922),
        WeatherCity("sulaymaniyah", "Sulaymaniyah", 35.5613, 45.4300),
        WeatherCity("nasiriyah", "Nasiriyah", 31.0580, 46.2573),
        WeatherCity("dubai", "Dubai", 25.2048, 55.2708, "Asia/Dubai"),
        WeatherCity("riyadh", "Riyadh", 24.7136, 46.6753, "Asia/Riyadh"),
        WeatherCity("istanbul", "Istanbul", 41.0082, 28.9784, "Europe/Istanbul"),
        WeatherCity("london", "London", 51.5072, -0.1276, "Europe/London"),
    )

    fun byId(id: String): WeatherCity = all.firstOrNull { it.id == id } ?: all.first()
}

/**
 * One process-wide keyless weather feed shared by Home, the Weather screen and screensaver.
 * Open-Meteo supplies the forecast detail; MET Norway independently corroborates the current
 * temperature. The last good Open-Meteo response remains available through short outages.
 */
class WeatherRepository private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("weather", Context.MODE_PRIVATE)
    private val launcherPrefs = LauncherPrefs.get(appContext)
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()
    private val lock = Mutex()
    private val _snapshot = MutableStateFlow<WeatherSnapshot?>(null)
    val snapshot: StateFlow<WeatherSnapshot?> = _snapshot.asStateFlow()

    init {
        val city = WeatherCities.byId(launcherPrefs.state.value.weatherCity)
        _snapshot.value = cached(city)
    }

    /** Fetches Open-Meteo at most every 15 minutes and MET Norway at most every 3 hours. */
    suspend fun refresh(force: Boolean = false) = lock.withLock {
        val city = WeatherCities.byId(launcherPrefs.state.value.weatherCity)
        val current = now()
        val held = _snapshot.value?.takeIf { it.city.id == city.id }
        val openDue = force || held == null || current - held.fetchedAt >= FRESH_MS
        // A forced primary refresh must not violate MET Norway's per-location request interval.
        val metDue = current - prefs.getLong(metAttemptKey(city), 0L) >= MET_INTERVAL_MS
        if (!openDue && !metDue) {
            val primary = held?.let(::openMeteoSnapshot) ?: cached(city)
            val met = cachedMetNorway(city, current)?.let { parseMetNorway(it, current) }
            primary?.let { _snapshot.value = applyTemperatureMerge(it, met) }
            return@withLock
        }

        // Providers fail independently. Parallel bounded calls avoid serial startup delay, and all
        // network work is dispatched away from the main thread.
        val (primary, metBody) = coroutineScope {
            val openCall = if (openDue) async(Dispatchers.IO) { fetchOpenMeteo(city) } else null
            val metCall = if (metDue) async(Dispatchers.IO) { fetchMetNorway(city) } else null
            val openBody = openCall?.await()
            val base = if (openBody != null) {
                val parsed = parseOpenMeteo(city, openBody, current)
                if (parsed != null) {
                    prefs.edit().putString(key(city), openBody).putLong(key(city) + "_at", parsed.fetchedAt).apply()
                    parsed
                } else held?.let(::openMeteoSnapshot) ?: cached(city)
            } else held?.let(::openMeteoSnapshot) ?: cached(city)
            // Show the primary feed as soon as it arrives; the secondary source must not hold up
            // first useful content. A current cached MET Norway point may already corroborate it.
            val cachedObservation = cachedMetNorway(city, current)?.let { parseMetNorway(it, current) }
            base?.let { _snapshot.value = applyTemperatureMerge(it, cachedObservation) }
            base to metCall?.await()
        }

        if (metDue) {
            // Record failed attempts too, so an outage cannot cause repeated requests every 15 min.
            prefs.edit().putLong(metAttemptKey(city), current).apply()
            if (metBody != null && parseMetNorway(metBody, current) != null) {
                prefs.edit().putString(metBodyKey(city), metBody).putLong(metBodyKey(city) + "_at", current).apply()
            }
        }

        val metObservation = metBody?.let { parseMetNorway(it, current) }
            ?: cachedMetNorway(city, current)?.let { parseMetNorway(it, current) }
        val merged = primary?.let { applyTemperatureMerge(it, metObservation) }
        if (merged != null) _snapshot.value = merged
    }

    private fun now() = System.currentTimeMillis()

    private fun key(city: WeatherCity) = "wx_${city.id}"
    private fun metBodyKey(city: WeatherCity) = "wx_met_${city.id}"
    private fun metAttemptKey(city: WeatherCity) = "wx_met_${city.id}_attempt_at"

    /** Recover the unblended baseline from disk before re-evaluating source agreement. */
    private fun openMeteoSnapshot(snapshot: WeatherSnapshot): WeatherSnapshot =
        if (snapshot.temperatureSource == TemperatureSource.Blended) cached(snapshot.city) ?: snapshot else snapshot

    private fun cached(city: WeatherCity): WeatherSnapshot? {
        val at = prefs.getLong(key(city) + "_at", 0L)
        if (now() - at > MAX_AGE_MS) return null
        val body = prefs.getString(key(city), null) ?: return null
        return parseOpenMeteo(city, body, at)
    }

    private fun cachedMetNorway(city: WeatherCity, now: Long): String? {
        val at = prefs.getLong(metBodyKey(city) + "_at", 0L)
        if (now - at > MET_CACHE_MAX_AGE_MS) return null
        return prefs.getString(metBodyKey(city), null)
    }

    private fun fetchOpenMeteo(city: WeatherCity): String? = try {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=${city.lat}&longitude=${city.lon}" +
            "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,is_day," +
            "cloud_cover,pressure_msl,wind_speed_10m,wind_direction_10m" +
            "&hourly=temperature_2m,weather_code,precipitation_probability,is_day,visibility,uv_index" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,sunrise,sunset,precipitation_probability_max" +
            "&timezone=auto&forecast_days=7&wind_speed_unit=kmh"
        val req = Request.Builder().url(url).header("Accept", "application/json").build()
        http.newCall(req).execute().use { response ->
            if (response.isSuccessful) response.body?.string()
            else null.also { Log.w(TAG, "Open-Meteo HTTP ${response.code}") }
        }
    } catch (e: IOException) {
        Log.w(TAG, "Open-Meteo request failed", e)
        null
    }

    private fun fetchMetNorway(city: WeatherCity): String? = try {
        val url = "https://api.met.no/weatherapi/locationforecast/2.0/compact?lat=${city.lat}&lon=${city.lon}"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            // MET Norway requires a unique descriptive identifier; generic platform User-Agents are rejected.
            .header("User-Agent", "tvhome/1.2 (https://github.com/Flow-Xev/tvhome)")
            .build()
        http.newCall(req).execute().use { response ->
            if (response.isSuccessful) response.body?.string()
            else null.also { Log.w(TAG, "MET Norway HTTP ${response.code}") }
        }
    } catch (e: IOException) {
        Log.w(TAG, "MET Norway request failed", e)
        null
    }

    private fun applyTemperatureMerge(primary: WeatherSnapshot, second: ProviderTemperature?): WeatherSnapshot {
        val merge = WeatherMerge.temperature(
            ProviderTemperature(primary.temp, primary.conditionTimeMs),
            second,
        )
        return primary.copy(temp = merge.temperatureC, temperatureSource = merge.source)
    }

    private fun parseOpenMeteo(city: WeatherCity, body: String, fetchedAt: Long): WeatherSnapshot? = runCatching {
        val o = JSONObject(body)
        val offsetMs = o.optLong("utc_offset_seconds", 0L) * 1000L
        val cur = o.getJSONObject("current")
        val hourly = o.getJSONObject("hourly")
        val daily = o.getJSONObject("daily")

        val hTimes = hourly.getJSONArray("time")
        val first = (0 until hTimes.length()).firstOrNull {
            localToEpoch(hTimes.getString(it), offsetMs) >= fetchedAt - HOUR_MS / 2
        } ?: 0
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
        val currentTime = cur.optString("time").takeIf { it.isNotBlank() }
        WeatherSnapshot(
            city = city,
            fetchedAt = fetchedAt,
            conditionTimeMs = currentTime?.let { localToEpoch(it, offsetMs) } ?: fetchedAt,
            temperatureSource = TemperatureSource.OpenMeteo,
            utcOffsetSec = (offsetMs / 1000L).toInt(),
            temp = cur.getDouble("temperature_2m").roundToInt(),
            feelsLike = cur.getDouble("apparent_temperature").roundToInt(),
            code = cur.getInt("weather_code"),
            isDay = cur.optInt("is_day", 1) == 1,
            humidity = cur.optInt("relative_humidity_2m", 0),
            windKmh = cur.optDouble("wind_speed_10m", 0.0).roundToInt(),
            windDirDeg = cur.optDouble("wind_direction_10m", 0.0).roundToInt(),
            pressureHpa = cur.optDouble("pressure_msl", 0.0).roundToInt(),
            cloudCover = cur.optInt("cloud_cover", 0),
            visibilityKm = vis?.let { (it / 1000.0).roundToInt() },
            uvIndex = uv?.let { it.roundToInt() },
            sunriseMin = minutesOfDay(daily.optJSONArray("sunrise")?.optString(0)),
            sunsetMin = minutesOfDay(daily.optJSONArray("sunset")?.optString(0)),
            hours = hours,
            days = days,
        )
    }.onFailure { Log.w(TAG, "Open-Meteo parse failed", it) }.getOrNull()

    /** MET Norway's global compact JSON provides hourly point forecasts with UTC timestamps. */
    private fun parseMetNorway(body: String, now: Long): ProviderTemperature? = runCatching {
        val series = JSONObject(body).getJSONObject("properties").getJSONArray("timeseries")
        val closest = (0 until series.length()).mapNotNull { i ->
            val row = series.getJSONObject(i)
            val at = Instant.parse(row.getString("time")).toEpochMilli()
            val details = row.getJSONObject("data").getJSONObject("instant").getJSONObject("details")
            val temperature = details.optDouble("air_temperature", Double.NaN)
            if (!temperature.isFinite()) null else ProviderTemperature(temperature.roundToInt(), at)
        }.minByOrNull { abs(it.forecastTimeMs - now) }
        closest?.takeIf { abs(it.forecastTimeMs - now) <= WeatherMerge.MAX_TIME_DIFFERENCE_MS }
    }.onFailure { Log.w(TAG, "MET Norway parse failed", it) }.getOrNull()

    private fun JSONArray.num(i: Int): Int = getDouble(i).roundToInt()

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
        /** MET Norway asks that global-location identical requests are not repeated sooner. */
        private const val MET_INTERVAL_MS = 3L * HOUR_MS
        private const val MET_CACHE_MAX_AGE_MS = 6L * HOUR_MS

        @Volatile private var instance: WeatherRepository? = null

        fun get(context: Context): WeatherRepository =
            instance ?: synchronized(this) {
                instance ?: WeatherRepository(context.applicationContext).also { instance = it }
            }
    }
}
