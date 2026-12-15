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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.hamad.tvhome.ambient.HourlyWidget
import com.hamad.tvhome.ambient.WeekWidget
import com.hamad.tvhome.dashboard.GlyphIcon
import com.hamad.tvhome.dashboard.weatherGlyph
import com.hamad.tvhome.design.TvColors
import com.hamad.tvhome.design.TvDims
import com.hamad.tvhome.design.TvType
import com.hamad.tvhome.design.TvType.emphasized
import kotlinx.coroutines.launch

/** A quiet forecast view: current conditions first, then the next hours, week, and a few details. */
class WeatherActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch { WeatherRepository.get(this@WeatherActivity).refresh() }
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { WeatherScreen() }
        }
    }
}

@Composable
private fun WeatherScreen() {
    val context = LocalContext.current
    val snap by remember { WeatherRepository.get(context).snapshot }.collectAsState()
    val is24h = DateFormat.is24HourFormat(context)

    Box(Modifier.fillMaxSize().background(TvColors.AppBackground)) {
        val w = snap
        if (w == null) {
            Column(
                Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BasicText("Weather", style = TvType.Title3.emphasized())
                BasicText(
                    "Weather details aren’t available right now.",
                    style = TvType.Body.copy(color = TvColors.SecondaryLabel),
                )
            }
            return@Box
        }

        Column(
            Modifier.fillMaxSize().padding(horizontal = TvDims.SafeH, vertical = TvDims.SafeV),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                BasicText(w.city.name, style = TvType.Title3.emphasized())
                val sourceLine = if (w.temperatureSource == TemperatureSource.Blended) {
                    "Temperature from Open-Meteo + MET Norway · other forecast details from Open-Meteo"
                } else {
                    "Forecast from Open-Meteo"
                }
                BasicText(
                    sourceLine,
                    style = TvType.Caption1.copy(color = TvColors.SecondaryLabel),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(5.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GlyphIcon(weatherGlyph(w.code, w.isDay), 76.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        BasicText(
                            "${w.temp}°",
                            style = TvType.Title1.emphasized().copy(fontSize = 78.sp, lineHeight = 82.sp),
                            maxLines = 1,
                        )
                        BasicText(WeatherCodes.label(w.code, w.isDay), style = TvType.Body)
                        val today = w.days.firstOrNull()
                        val detail = buildString {
                            append("Feels like ${w.feelsLike}°")
                            if (today != null) append("  ·  H ${today.max}°  L ${today.min}°")
                        }
                        BasicText(
                            detail,
                            style = TvType.Caption1.copy(color = TvColors.SecondaryLabel),
                            maxLines = 1,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HourlyWidget(w, is24h, Modifier.fillMaxWidth().height(102.dp))
                WeekWidget(w, Modifier.fillMaxWidth().height(116.dp))
                Row(
                    Modifier.fillMaxWidth().height(45.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(52.dp),
                ) {
                    WeatherDetail("WIND", "${w.windKmh} km/h · ${WeatherCodes.compass(w.windDirDeg)}")
                    WeatherDetail("HUMIDITY", "${w.humidity}%")
                    WeatherDetail("CLOUD COVER", "${w.cloudCover}%")
                }
            }
        }
    }
}

@Composable
private fun WeatherDetail(label: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicText(
            label,
            style = TvType.Caption2.copy(color = TvColors.TertiaryLabel),
            maxLines = 1,
        )
        BasicText(value, style = TvType.Caption1.copy(color = Color.White), maxLines = 1)
    }
}
