package com.hamad.tvhome.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hamad.tvhome.HomeViewModel
import com.hamad.tvhome.R
import com.hamad.tvhome.design.LiquidGlass.glass
import com.hamad.tvhome.design.TvDims
import com.hamad.tvhome.design.TvMotion
import com.hamad.tvhome.design.TvShapes
import com.hamad.tvhome.home.Bar
import com.hamad.tvhome.home.Zone
import com.hamad.tvhome.status.DeviceStatus
import com.hamad.tvhome.status.rememberDeviceStatus
import com.hamad.tvhome.weather.WeatherSnapshot

private const val PRESS_DIP_WX = 0.94f
private const val FOCUS_LIFT_WX = 0.08f

/**
 * The top corners of Home. Top-left: the clock and, next to it, the weather pill (live glyph,
 * temperature, city) — reached with Left from Search, opens the full Weather screen. Top-right:
 * two pills: Wi-Fi (the network name, or just the logo when offline; opens Wi-Fi settings) and Bluetooth (opens Bluetooth settings). Event-driven: nothing here
 * animates at rest, so Home still renders zero idle frames.
 */
@Composable
fun HomeStatus(vm: HomeViewModel, modifier: Modifier = Modifier) {
    val device by rememberDeviceStatus()
    Box(modifier.fillMaxSize()) {
        Row(
            Modifier
                .align(Alignment.TopStart)
                .padding(start = TvDims.SafeH, top = HomeDims.BarTop)
                .height(HomeDims.BarH),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Clock()
            val wx = vm.weather
            if (wx != null) WeatherPill(vm, wx) else WeatherPillLoading(vm)
        }
        Row(
            Modifier
                .align(Alignment.TopEnd)
                .padding(end = TvDims.SafeH, top = HomeDims.BarTop)
                .height(HomeDims.BarH),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            StatusPill(vm, Bar.STATUS, vm::openWifiSettings) { WifiChip(device) }
            StatusPill(vm, Bar.BLUETOOTH, vm::openBluetoothSettings) {
                StatusGlyph(R.drawable.sys_bluetooth, if (device.bluetooth) 1f else 0.4f)
            }
        }
    }
}

@Composable
private fun WeatherPill(vm: HomeViewModel, w: WeatherSnapshot) {
    val focused by remember { derivedStateOf { vm.page.row == Zone.BAR && vm.barSlot == Bar.WEATHER } }
    val focus by animateFloatAsState(if (focused) 1f else 0f, TvMotion.focus(), label = "weatherPill")
    val pressed = vm.pressedKey == HomeViewModel.barKey(Bar.WEATHER)
    Row(
        Modifier
            .height(HomeDims.BarH)
            .graphicsLayer {
                val s = (1f + FOCUS_LIFT_WX * focus) * (if (pressed) PRESS_DIP_WX else 1f)
                scaleX = s
                scaleY = s
            }
            // The glyph is white-ish, so the focused state is a brighter glass with a white ring
            // rather than the white platter other controls use (a white cloud would vanish on it).
            .glass(TvShapes.Capsule, intensity = 0.35f + 0.65f * focus, refraction = 10.dp, blurRadius = 5.dp)
            .border(2.dp, Color.White.copy(alpha = focus), TvShapes.Capsule)
            .pointerInput(vm) { detectTapGestures { vm.openWeather() } }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        WeatherThumb(w)
        BasicText("${w.temp}°", style = Type.BarLabel, maxLines = 1)
        BasicText(
            w.city.name,
            style = Type.BarLabel.copy(color = Color.White.copy(alpha = 0.72f)),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 66.dp),
        )
    }
}

/**
 * The pill's weather emoji: a full-colour 3D weather emoji (Microsoft Fluent Emoji, MIT licence)
 * on the glass itself, with no background disc. Static, so Home still idles at zero frames.
 */
@Composable
private fun WeatherThumb(w: WeatherSnapshot) {
    WeatherEmoji(weatherEmoji(w.code, w.isDay), 28.dp)
}

@Composable
private fun WeatherEmoji(drawable: Int, size: androidx.compose.ui.unit.Dp) {
    Image(
        painterResource(drawable),
        contentDescription = null,
        modifier = Modifier.size(size),
    )
}

/** WMO weather code → emoji. Night swaps the sun for the crescent moon. */
private fun weatherEmoji(code: Int, isDay: Boolean): Int = when (code) {
    0 -> if (isDay) R.drawable.wx_sun else R.drawable.wx_crescent_moon
    1 -> if (isDay) R.drawable.wx_sun_behind_small_cloud else R.drawable.wx_crescent_moon
    2 -> if (isDay) R.drawable.wx_sun_behind_large_cloud else R.drawable.wx_cloud
    3, 45, 48 -> R.drawable.wx_cloud
    in 51..67 -> R.drawable.wx_cloud_with_rain
    in 80..82 -> if (isDay) R.drawable.wx_sun_behind_rain_cloud else R.drawable.wx_cloud_with_rain
    in 71..77, 85, 86 -> R.drawable.wx_cloud_with_snow
    in 95..99 -> R.drawable.wx_cloud_with_lightning_and_rain
    else -> R.drawable.wx_cloud
}

/** One glass pill (Wi-Fi, or Bluetooth) at the top-right; focus, tap and press match the weather pill. */
@Composable
private fun StatusPill(vm: HomeViewModel, slot: Int, onOpen: () -> Unit, content: @Composable () -> Unit) {
    val focused by remember { derivedStateOf { vm.page.row == Zone.BAR && vm.barSlot == slot } }
    val focus by animateFloatAsState(if (focused) 1f else 0f, TvMotion.focus(), label = "statusPill$slot")
    val pressed = vm.pressedKey == HomeViewModel.barKey(slot)
    Row(
        Modifier
            .height(HomeDims.BarH)
            .graphicsLayer {
                val s = (1f + FOCUS_LIFT_WX * focus) * (if (pressed) PRESS_DIP_WX else 1f)
                scaleX = s
                scaleY = s
            }
            .glass(TvShapes.Capsule, intensity = 0.35f + 0.65f * focus, refraction = 10.dp, blurRadius = 5.dp)
            .border(2.dp, Color.White.copy(alpha = focus), TvShapes.Capsule)
            .pointerInput(slot) { detectTapGestures { onOpen() } }
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

@Composable
private fun WifiChip(status: DeviceStatus) {
    val label = when {
        status.wifi -> status.ssid
        status.ethernet -> "Ethernet"
        else -> null
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        // Connected: full-strength logo with the network name. Offline: just the dimmed logo.
        StatusGlyph(R.drawable.sys_wifi, if (status.wifi) 1f else 0.4f)
        if (label != null) {
            BasicText(label, style = Type.TileLabel, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 110.dp))
        }
    }
}

@Composable
private fun StatusGlyph(drawable: Int, alpha: Float) {
    Image(
        painterResource(drawable),
        contentDescription = null,
        modifier = Modifier.size(HomeDims.BarGlyph + 2.dp),
        colorFilter = ColorFilter.tint(Color.White.copy(alpha = alpha)),
    )
}

/** Shown until the first forecast lands (or when offline), so the weather pill never vanishes. */
@Composable
private fun WeatherPillLoading(vm: HomeViewModel) {
    Row(
        Modifier
            .height(HomeDims.BarH)
            .glass(TvShapes.Capsule, intensity = 0.35f, refraction = 10.dp, blurRadius = 5.dp)
            .pointerInput(vm) { detectTapGestures { vm.openWeather() } }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        WeatherEmoji(R.drawable.wx_sun_behind_small_cloud, 26.dp)
        BasicText("--\u00B0", style = Type.BarLabel, maxLines = 1)
    }
}
