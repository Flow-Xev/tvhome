package com.hamad.tvhome.ambient

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import com.hamad.tvhome.design.LocalGlassBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.hamad.tvhome.prefs.LauncherPrefs
import com.hamad.tvhome.weather.DayCycle
import com.hamad.tvhome.weather.Sky
import com.hamad.tvhome.weather.SkyPalette
import com.hamad.tvhome.weather.WeatherRepository
import com.hamad.tvhome.weather.WeatherScene
import com.hamad.tvhome.weather.rememberSceneClock
import kotlinx.coroutines.delay
import java.util.Calendar

/** Minutes after midnight at the weather's city, or on the box's own clock when there is no data yet. */
internal fun localMinutes(nowMs: Long, utcOffsetSec: Int?): Float {
    val total = if (utcOffsetSec != null) ((nowMs + utcOffsetSec * 1000L) / 60_000L) % 1440L else {
        val c = Calendar.getInstance().apply { timeInMillis = nowMs }
        (c[Calendar.HOUR_OF_DAY] * 60 + c[Calendar.MINUTE]).toLong()
    }
    return ((total + 1440L) % 1440L).toFloat()
}

/**
 * The weather screen saver: a live sky for the real weather and time of day, with the chosen widgets
 * floating slowly on top. The sky animates at ~30 fps from one clock read in the draw phase; the
 * widgets only move a few dp per second and are redrawn from cached layers.
 */
@Composable
fun AmbientScreen() {
    val context = LocalContext.current
    val weather by remember { WeatherRepository.get(context).snapshot }.collectAsState()
    val settings by remember { LauncherPrefs.get(context).state }.collectAsState()
    val now = remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now.longValue = System.currentTimeMillis()
            delay(60_000L - now.longValue % 60_000L + 100L)
        }
    }
    val clock = rememberSceneClock(30)
    val is24h = DateFormat.is24HourFormat(context)

    LaunchedEffect(settings.weatherCity) {
        // A city change should not leave the previous city's conditions on screen until the timer fires.
        WeatherRepository.get(context).refresh()
    }
    val snap = weather?.takeIf {
        weatherSnapshotUsable(it.city.id, it.conditionTimeMs, settings.weatherCity, now.longValue)
    }
    val minutes = localMinutes(now.longValue, snap?.utcOffsetSec)
    val daylight = DayCycle.daylight(minutes, snap?.sunriseMin, snap?.sunsetMin)
    val glow = DayCycle.glow(minutes, snap?.sunriseMin, snap?.sunsetMin)
    val sky = snap?.sky ?: Sky.Clear
    val colors = remember(sky, (daylight * 200).toInt(), (glow * 200).toInt()) { SkyPalette.colors(sky, daylight, glow) }
    val sunArc = DayCycle.arc(minutes, snap?.sunriseMin, snap?.sunsetMin)
    // The moon crosses the sky between sunset and the next sunrise.
    val rise = snap?.sunriseMin ?: DayCycle.FALLBACK_SUNRISE
    val set = snap?.sunsetMin ?: DayCycle.FALLBACK_SUNSET
    val nightLen = 1440f - (set - rise)
    val moonArc = ((minutes - set + 1440f) % 1440f) / nightLen

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val glassBackdrop = rememberLayerBackdrop()
        // The live sky is what every widget's glass refracts.
        Box(Modifier.fillMaxSize().layerBackdrop(glassBackdrop)) {
            if (snap != null) WeatherScene(sky, colors, daylight, glow, sunArc, moonArc, clock)
        }
        // Safe area with overscan room; the wander and drift paths stay inside it (see AmbientLayoutTest).
        val areaW = maxWidth.value - 2 * AmbientLayout.SAFE_X
        val areaH = maxHeight.value - 2 * AmbientLayout.SAFE_Y

        val hoursAvailable = snap?.let { hourlyStartIndex(it.hours.map { hour -> hour.epochMs }, now.longValue) >= 0 } == true
        val airAvailable = snap?.let {
            it.humidity in 1..100 || it.pressureHpa > 0 || it.visibilityKm?.let { value -> value >= 0 } == true ||
                it.uvIndex?.let { value -> value >= 0 } == true
        } == true
        val widgets = visibleWidgets(
            hiddenIds = settings.ambientHidden,
            weatherAvailable = snap != null,
            hourlyAvailable = hoursAvailable,
            weekAvailable = snap?.days?.isNotEmpty() == true,
            airAvailable = airAvailable,
            sunAvailable = snap?.let { it.sunriseMin != null && it.sunsetMin != null } == true,
        )
        CompositionLocalProvider(LocalGlassBackdrop provides glassBackdrop) {
        Box(
            Modifier
                .offset(x = AmbientLayout.SAFE_X.dp, y = AmbientLayout.SAFE_Y.dp)
                .size(areaW.dp, areaH.dp)
                .graphicsLayer {
                    val t = clock.longValue / 1e9
                    translationX = Wander.x(t).dp.toPx()
                    translationY = Wander.y(t).dp.toPx()
                },
        ) {
            val slots = remember(widgets, areaW, areaH) { AmbientLayout.place(AmbientLayout.pack(widgets), areaW, areaH) }
            slots.forEach { slot ->
                val index = slot.widget.ordinal
                Box(
                    Modifier
                        .offset(slot.x.dp, slot.y.dp)
                        .size(slot.w.dp, slot.h.dp)
                        .graphicsLayer {
                            val t = clock.longValue / 1e9
                            translationX = Drift.x(index, t).dp.toPx()
                            translationY = Drift.y(index, t).dp.toPx()
                        },
                ) {
                    val fill = Modifier.fillMaxSize()
                    when (slot.widget) {
                        AmbientWidget.Weather -> snap?.let { WeatherWidget(it, fill) }
                        AmbientWidget.Time -> TimeWidget(now.longValue, is24h, fill)
                        AmbientWidget.Date -> DateWidget(now.longValue, fill)
                        AmbientWidget.Prayer -> PrayerWidget(now.longValue, is24h, fill)
                        AmbientWidget.Hourly -> snap?.let { HourlyWidget(it, is24h, fill, now.longValue) }
                        AmbientWidget.Week -> snap?.let { WeekWidget(it, fill) }
                        AmbientWidget.Wind -> snap?.let { WindWidget(it, fill) }
                        AmbientWidget.Air -> snap?.let { AirWidget(it, fill) }
                        AmbientWidget.Sun -> snap?.let { SunWidget(it, minutes, is24h, fill) }
                        AmbientWidget.Moon -> MoonWidget(now.longValue, fill)
                    }
                }
            }
        }
        }
    }
}
