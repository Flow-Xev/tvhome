package com.hamad.tvhome.prefs

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * User-facing launcher preferences, shared by Home (reads), Settings (writes), the screensaver
 * and the system overlays. One process-wide instance; observe [state].
 */
/** Widgets that start switched off so the first screen saver is calm; all ten can be turned on. */
val DEFAULT_AMBIENT_HIDDEN: Set<String> = setOf("week", "wind", "air", "moon")

data class LauncherSettings(
    val hiddenApps: Set<String> = emptySet(),
    /** TMDB watch-provider region for Top Shelf content (ISO 3166-1). */
    val contentRegion: String = "US",
    val topShelfAutoplay: Boolean = true,
    val aerialShowLocation: Boolean = true,
    val aerialShowClock: Boolean = true,
    val aerialShowPrayerTimes: Boolean = true,
    val aerialQuality4k: Boolean = false,
    val clickSounds: Boolean = true,
    /** Weather screen saver: ids (AmbientWidget.id) the user switched off; empty = all ten show. */
    val ambientHidden: Set<String> = DEFAULT_AMBIENT_HIDDEN,
    /** City for Home's weather pill, the Weather screen and the screen saver (WeatherCities id). */
    val weatherCity: String = "anantnag",
)

class LauncherPrefs private constructor(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("launcher", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<LauncherSettings> = _state.asStateFlow()

    fun update(transform: (LauncherSettings) -> LauncherSettings) {
        val next = transform(_state.value)
        prefs.edit()
            .putStringSet(K_HIDDEN, next.hiddenApps)
            .putString(K_REGION, next.contentRegion)
            .putBoolean(K_AUTOPLAY, next.topShelfAutoplay)
            .putBoolean(K_AERIAL_LOC, next.aerialShowLocation)
            .putBoolean(K_AERIAL_CLOCK, next.aerialShowClock)
            .putBoolean(K_AERIAL_PRAYER, next.aerialShowPrayerTimes)
            .putBoolean(K_AERIAL_4K, next.aerialQuality4k)
            .putBoolean(K_CLICKS, next.clickSounds)
            .putStringSet(K_AMBIENT, next.ambientHidden)
            .putString(K_WEATHER_CITY, next.weatherCity)
            .apply()
        _state.value = next
    }

    private fun read(): LauncherSettings {
        val d = LauncherSettings()
        val country = Locale.getDefault().country.takeIf { it.length == 2 } ?: d.contentRegion
        return LauncherSettings(
            hiddenApps = prefs.getStringSet(K_HIDDEN, emptySet())?.toSet().orEmpty(),
            contentRegion = prefs.getString(K_REGION, null) ?: country,
            topShelfAutoplay = prefs.getBoolean(K_AUTOPLAY, d.topShelfAutoplay),
            aerialShowLocation = prefs.getBoolean(K_AERIAL_LOC, d.aerialShowLocation),
            aerialShowClock = prefs.getBoolean(K_AERIAL_CLOCK, d.aerialShowClock),
            aerialShowPrayerTimes = prefs.getBoolean(K_AERIAL_PRAYER, d.aerialShowPrayerTimes),
            aerialQuality4k = prefs.getBoolean(K_AERIAL_4K, d.aerialQuality4k),
            clickSounds = prefs.getBoolean(K_CLICKS, d.clickSounds),
            ambientHidden = prefs.getStringSet(K_AMBIENT, DEFAULT_AMBIENT_HIDDEN)?.toSet().orEmpty(),
            weatherCity = prefs.getString(K_WEATHER_CITY, null) ?: d.weatherCity,
        )
    }

    companion object {
        private const val K_HIDDEN = "hidden"
        private const val K_REGION = "region"
        private const val K_AUTOPLAY = "shelf_autoplay"
        private const val K_AERIAL_LOC = "aerial_location"
        private const val K_AERIAL_CLOCK = "aerial_clock"
        private const val K_AERIAL_PRAYER = "aerial_prayer"
        private const val K_AERIAL_4K = "aerial_4k"
        private const val K_CLICKS = "click_sounds"
        private const val K_AMBIENT = "ambient_hidden"
        private const val K_WEATHER_CITY = "weather_city"

        @Volatile private var instance: LauncherPrefs? = null

        fun get(context: Context): LauncherPrefs =
            instance ?: synchronized(this) {
                instance ?: LauncherPrefs(context.applicationContext).also { instance = it }
            }
    }
}
