package com.hamad.tvhome.prayer

import android.content.Context
import com.hamad.tvhome.prefs.LauncherPrefs
import com.hamad.tvhome.weather.WeatherCities

/** Prayer settings for the city chosen in Settings > Screen Saver > City. */
object PrayerPlace {
    fun current(context: Context, millis: Long = System.currentTimeMillis()): PrayerConfig {
        val id = LauncherPrefs.get(context.applicationContext).state.value.weatherCity
        return PrayerConfig.jafariFor(WeatherCities.byId(id), millis)
    }
}
