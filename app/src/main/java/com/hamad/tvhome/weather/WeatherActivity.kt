package com.hamad.tvhome.weather

import android.os.Bundle
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.hamad.tvhome.ambient.AirWidget
import com.hamad.tvhome.ambient.HourlyWidget
import com.hamad.tvhome.ambient.SunWidget
import com.hamad.tvhome.ambient.WeekWidget
import com.hamad.tvhome.ambient.WindWidget
import com.hamad.tvhome.ambient.localMinutes
import com.hamad.tvhome.design.TvType
import com.hamad.tvhome.design.TvType.emphasized
import kotlinx.coroutines.launch

/** Full weather screen: the live sky behind the current conditions, hours, week, wind and more. Back closes it. */
class WeatherActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch { WeatherRepository.get(this@WeatherActivity).refresh() }
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { WeatherScreen() }
        }
    }
}

@androidx.compose.runtime.Composable
private fun WeatherScreen() {
    val context = LocalContext.current
    val snap by remember { WeatherRepository.get(context).snapshot }.collectAsState()
    val w = snap
    val is24h = DateFormat.is24HourFormat(context)
    val clock = rememberSceneClock(30)
    val minutes = localMinutes(System.currentTimeMillis(), w?.utcOffsetSec)
    val daylight = DayCycle.daylight(minutes, w?.sunriseMin, w?.sunsetMin)
    val glow = DayCycle.glow(minutes, w?.sunriseMin, w?.sunsetMin)
    val sky = w?.sky ?: Sky.Clear
    val colors = remember(sky, (daylight * 200).toInt(), (glow * 200).toInt()) { SkyPalette.colors(sky, daylight, glow) }
    val arc = DayCycle.arc(minutes, w?.sunriseMin, w?.sunsetMin)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        WeatherScene(sky, colors, daylight, glow, arc, 0.5f, clock)
        if (w == null) return@Box
        Column(Modifier.fillMaxSize().padding(horizontal = 40.dp, vertical = 30.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Column {
                BasicText(w.city.name, style = TvType.Title3.emphasized())
                BasicText("${w.temp}°", style = TvType.Title1.emphasized().copy(fontSize = 96.sp, lineHeight = 100.sp))
                BasicText(
                    "${WeatherCodes.label(w.code, w.isDay)} · Feels ${w.feelsLike}°" +
                        (w.days.firstOrNull()?.let { " · H ${it.max}° L ${it.min}°" } ?: ""),
                    style = TvType.Body,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                HourlyWidget(w, is24h, Modifier.fillMaxWidth().height(110.dp))
                WeekWidget(w, Modifier.fillMaxWidth().height(120.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    WindWidget(w, Modifier.weight(1f).height(100.dp))
                    AirWidget(w, Modifier.weight(1f).height(100.dp))
                    SunWidget(w, minutes, is24h, Modifier.weight(1f).height(100.dp))
                }
            }
        }
    }
}
