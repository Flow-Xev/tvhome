package com.hamad.tvhome.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.hamad.tvhome.design.TvType
import com.hamad.tvhome.design.TvType.overArt
import com.hamad.tvhome.home.LocalWeather
import com.hamad.tvhome.home.WeatherKind
import com.hamad.tvhome.home.WeatherNow
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.runtime.mutableStateMapOf
import android.text.format.DateFormat
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.hamad.tvhome.HomeViewModel
import com.hamad.tvhome.R
import com.hamad.tvhome.design.LiquidGlass.glass
import com.hamad.tvhome.design.TvColors
import com.hamad.tvhome.design.TvDims
import com.hamad.tvhome.design.TvMotion
import com.hamad.tvhome.design.TvShapes
import com.hamad.tvhome.home.Bar
import com.hamad.tvhome.home.Tab
import com.hamad.tvhome.home.Zone
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

private const val BAR_SLIDE_DP = 22f
private const val PRESS_DIP = 0.94f

/**
 * tvOS 26's floating Liquid Glass tab bar, top-centre: Search · Home · Movies · TV Shows · Apps ·
 * Settings, with the time at the top-right. It is there while focus is on it or on the hero and
 * slides away as the page scrolls into the rows. [shown] is derived from the page scroll target.
 */
@Composable
fun TabBar(vm: HomeViewModel, shown: State<Boolean>, modifier: Modifier = Modifier) {
    val reveal = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        snapshotFlow { shown.value }.collect { visible ->
            reveal.animateTo(if (visible) 1f else 0f, tween(if (visible) 260 else 180))
        }
    }
    Box(
        modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = reveal.value
                translationY = -(1f - reveal.value) * BAR_SLIDE_DP.dp.toPx()
            },
    ) {
        val bounds = remember { mutableStateMapOf<Int, Pair<Float, Float>>() }
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = HomeDims.BarTop)
                .height(HomeDims.BarH)
                .glass(TvShapes.Capsule, intensity = 0.35f, refraction = 12.dp, blurRadius = 5.dp)
                .padding(horizontal = 4.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            SlidingPills(vm, bounds, Modifier.matchParentSize())
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                BarGlyph(vm, Bar.SEARCH, R.drawable.ic_search, bounds)
                for (tab in Tab.entries) BarTab(vm, tab, bounds)
                BarGlyph(vm, Bar.SETTINGS, R.drawable.ic_gear, bounds)
            }
        }
        Clock(Modifier.align(Alignment.TopEnd).padding(top = HomeDims.BarTop - 6.dp, end = TvDims.SafeH))
    }
}

/** 0 idle, 1 focused. */
@Composable
private fun slotFocus(vm: HomeViewModel, slot: Int): State<Float> {
    val focused by remember(slot) { derivedStateOf { vm.page.row == Zone.BAR && vm.barSlot == slot } }
    return animateFloatAsState(if (focused) 1f else 0f, TvMotion.focus(), label = "barFocus")
}

/** 1 while the bar itself holds focus (the selected tab then casts a shadow). */
@Composable
private fun barFocus(vm: HomeViewModel): State<Float> {
    val focused by remember { derivedStateOf { vm.page.row == Zone.BAR } }
    return animateFloatAsState(if (focused) 1f else 0f, tween(200), label = "barHasFocus")
}

@Composable
private fun BarTab(vm: HomeViewModel, tab: Tab, bounds: MutableMap<Int, Pair<Float, Float>>) {
    val slot = Bar.slotOf(tab)
    val focus by slotFocus(vm, slot)
    val isCurrent by remember(tab) { derivedStateOf { vm.tab == tab } }
    val selected by animateFloatAsState(if (isCurrent) 1f else 0f, tween(200), label = "barSel")
    val pressed = vm.pressedKey == HomeViewModel.barKey(slot)
    val bar by barFocus(vm)
    Box(
        Modifier
            .height(HomeDims.BarItemH)
            .reportBounds(slot, bounds)
            .pressDip(pressed)
            .padding(horizontal = HomeDims.BarItemPadH),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            tab.label,
            style = Type.BarLabel,
            maxLines = 1,
            color = { labelColor(focus * bar, selected) },
        )
    }
}

@Composable
private fun BarGlyph(vm: HomeViewModel, slot: Int, @DrawableRes icon: Int, bounds: MutableMap<Int, Pair<Float, Float>>) {
    val focus by slotFocus(vm, slot)
    val pressed = vm.pressedKey == HomeViewModel.barKey(slot)
    val painter = painterResource(icon)
    Box(
        Modifier
            .size(HomeDims.BarItemH)
            .reportBounds(slot, bounds)
            .pressDip(pressed)
            .drawBehind {
                val g = HomeDims.BarGlyph.toPx()
                translate((size.width - g) / 2, (size.height - g) / 2) {
                    with(painter) { draw(Size(g, g), colorFilter = ColorFilter.tint(labelColor(focus, 0f))) }
                }
            },
    )
}

/** Black on the opaque selected/focused pill, secondary on the translucent bar. */
private fun labelColor(focus: Float, selected: Float): Color =
    lerp(TvColors.SecondaryLabel, TvColors.FocusedLabel, maxOf(focus, selected).coerceIn(0f, 1f))

/**
 * HIG tab bar states with one moving highlight, as on Apple TV: the selected tab's opaque pill and
 * the white focus pill each spring from item to item instead of fading in place. Both are drawn in
 * the bar's draw phase from animated bounds, so a move never relayouts the bar.
 */
@Composable
private fun SlidingPills(vm: HomeViewModel, bounds: Map<Int, Pair<Float, Float>>, modifier: Modifier) {
    val focusSlot = vm.barSlot
    val selectedSlot = Bar.slotOf(vm.tab)
    val barFocused by barFocus(vm)
    val fx = animateFloatAsState(bounds[focusSlot]?.first ?: 0f, PILL_SPRING, label = "fx")
    val fw = animateFloatAsState(bounds[focusSlot]?.second ?: 0f, PILL_SPRING, label = "fw")
    val sx = animateFloatAsState(bounds[selectedSlot]?.first ?: 0f, PILL_SPRING, label = "sx")
    val sw = animateFloatAsState(bounds[selectedSlot]?.second ?: 0f, PILL_SPRING, label = "sw")
    val itemH = HomeDims.BarItemH
    Box(
        modifier
            .drawBehind {
                val h = itemH.toPx()
                val top = (size.height - h) / 2
                val r = CornerRadius(h / 2)
                if (sw.value > 0f) {
                    drawRoundRect(Palette.SelectedTab, Offset(sx.value, top), Size(sw.value, h), r)
                }
                if (fw.value > 0f && barFocused > 0.01f) {
                    // Soft lift under the focus pill, then the pill itself.
                    drawRoundRect(Color.Black.copy(alpha = 0.18f * barFocused), Offset(fx.value, top + 2.dp.toPx()), Size(fw.value, h), r)
                    drawRoundRect(TvColors.FocusedFill, Offset(fx.value, top), Size(fw.value, h), r, alpha = barFocused)
                }
            },
    )
}

private fun Modifier.reportBounds(slot: Int, bounds: MutableMap<Int, Pair<Float, Float>>): Modifier =
    onPlaced { c ->
        val x = c.positionInParent().x
        val w = c.size.width.toFloat()
        if (bounds[slot] != x to w) bounds[slot] = x to w
    }

private fun Modifier.pressDip(pressed: Boolean): Modifier = graphicsLayer {
    val dip = if (pressed) PRESS_DIP else 1f
    scaleX = dip
    scaleY = dip
}

private val PILL_SPRING = spring<Float>(dampingRatio = 0.86f, stiffness = 520f)

/**
 * The home widget, top-right: a Liquid Glass card with the time, the date, and the weather where
 * the TV is (temperature, condition, today's high and low). The clock ticks once a minute; the
 * weather refreshes every 30 minutes.
 */
@Composable
private fun Clock(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val pattern = if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm"
    val format = remember(pattern) { SimpleDateFormat(pattern, Locale.getDefault()) }
    val dayFormat = remember { SimpleDateFormat("EEE, d MMM", Locale.getDefault()) }
    var now by remember { mutableStateOf(format.format(Date())) }
    var day by remember { mutableStateOf(dayFormat.format(Date())) }
    var weather by remember { mutableStateOf<WeatherNow?>(null) }
    LaunchedEffect(format) {
        while (true) {
            now = format.format(Date())
            day = dayFormat.format(Date())
            delay(MINUTE_MS - System.currentTimeMillis() % MINUTE_MS + 50)
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            LocalWeather.get()?.let { weather = it }
            delay(if (weather == null) 60_000L else 30 * MINUTE_MS)
        }
    }
    Row(
        modifier
            .glass(RoundedCornerShape(20.dp), intensity = 0.45f, refraction = 14.dp, blurRadius = 8.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column {
            BasicText(now, style = WidgetTime, maxLines = 1)
            BasicText(day, style = WidgetSmall, maxLines = 1)
        }
        val w = weather
        if (w != null) {
            Box(Modifier.width(1.dp).height(30.dp).background(Color.White.copy(alpha = 0.25f)))
            WeatherGlyph(w.kind, w.isDay, Modifier.size(26.dp))
            Column {
                BasicText("${w.tempC}°", style = WidgetTime, maxLines = 1)
                BasicText(
                    if (w.city.isNotBlank()) "${w.label} · ${w.city}" else "${w.label} · H${w.hiC}° L${w.loC}°",
                    style = WidgetSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 130.dp),
                )
            }
        }
    }
}

private val WidgetTime = TvType.Body.copy(fontSize = 20.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, color = Color.White).overArt()
private val WidgetSmall = TvType.Caption1.copy(fontSize = 10.sp, lineHeight = 13.sp, color = Color(0xD9FFFFFF)).overArt()

@Composable
private fun WeatherGlyph(kind: WeatherKind, isDay: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val sun = Color(0xFFFFD25A)
        val cloud = Color(0xF2FFFFFF)
        fun drawCloud(dy: Float = 0f, tint: Color = cloud) {
            drawCircle(tint, w * 0.20f, Offset(w * 0.36f, h * 0.58f + dy))
            drawCircle(tint, w * 0.26f, Offset(w * 0.58f, h * 0.50f + dy))
            drawCircle(tint, w * 0.17f, Offset(w * 0.78f, h * 0.62f + dy))
            drawRoundRect(tint, Offset(w * 0.18f, h * 0.58f + dy), Size(w * 0.76f, h * 0.20f), CornerRadius(h * 0.1f))
        }
        fun drawSunOrMoon(cx: Float, cy: Float, r: Float) {
            if (isDay) {
                for (k in 0 until 8) {
                    val a = Math.toRadians(k * 45.0)
                    val c = kotlin.math.cos(a).toFloat()
                    val s = kotlin.math.sin(a).toFloat()
                    drawLine(sun, Offset(cx + c * r * 1.35f, cy + s * r * 1.35f), Offset(cx + c * r * 1.8f, cy + s * r * 1.8f), strokeWidth = w * 0.06f, cap = StrokeCap.Round)
                }
                drawCircle(sun, r, Offset(cx, cy))
            } else {
                drawCircle(Color(0xFFE8ECF5), r, Offset(cx, cy))
                drawCircle(Color(0xFF2A3346), r * 0.85f, Offset(cx + r * 0.45f, cy - r * 0.3f))
            }
        }
        when (kind) {
            WeatherKind.Clear -> drawSunOrMoon(w / 2, h / 2, w * 0.24f)
            WeatherKind.PartlyCloudy -> { drawSunOrMoon(w * 0.36f, h * 0.36f, w * 0.17f); drawCloud(h * 0.08f) }
            WeatherKind.Cloudy -> drawCloud()
            WeatherKind.Fog -> {
                drawCloud(-h * 0.12f, cloud.copy(alpha = 0.7f))
                for (k in 0..1) drawLine(cloud, Offset(w * 0.15f, h * (0.82f + k * 0.12f)), Offset(w * 0.85f, h * (0.82f + k * 0.12f)), strokeWidth = w * 0.06f, cap = StrokeCap.Round)
            }
            WeatherKind.Rain, WeatherKind.Storm -> {
                drawCloud(-h * 0.14f)
                val drop = if (kind == WeatherKind.Storm) Color(0xFFFFD25A) else Color(0xFF7CC4FF)
                for (k in 0..2) {
                    val x = w * (0.32f + k * 0.2f)
                    drawLine(drop, Offset(x, h * 0.78f), Offset(x - w * 0.07f, h * 0.98f), strokeWidth = w * 0.07f, cap = StrokeCap.Round)
                }
            }
            WeatherKind.Snow -> {
                drawCloud(-h * 0.14f)
                for (k in 0..2) drawCircle(Color.White, w * 0.05f, Offset(w * (0.32f + k * 0.2f), h * (0.84f + (k % 2) * 0.1f)))
            }
        }
    }
}

private const val MINUTE_MS = 60_000L
