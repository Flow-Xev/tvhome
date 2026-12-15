package com.hamad.tvhome.ambient

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hamad.tvhome.dashboard.GlyphIcon
import com.hamad.tvhome.dashboard.weatherGlyph
import com.hamad.tvhome.design.LiquidGlass.glass
import com.hamad.tvhome.design.TvColors
import com.hamad.tvhome.design.TvShapes
import com.hamad.tvhome.design.TvType
import com.hamad.tvhome.design.TvType.emphasized
import com.hamad.tvhome.prayer.PrayerPlace
import com.hamad.tvhome.prayer.PrayerSchedule
import com.hamad.tvhome.weather.WeatherCodes
import com.hamad.tvhome.weather.WeatherSnapshot
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** White-only type with an opacity hierarchy, as everywhere else in the launcher. */
private object Ink {
    val Primary = Color.White
    val Secondary = Color.White.copy(alpha = 0.78f)
    val Tertiary = Color.White.copy(alpha = 0.58f)
    val Track = Color.White.copy(alpha = 0.28f)
}

private val Hero = TvType.Title1.emphasized().copy(fontSize = 40.sp, lineHeight = 44.sp)
private val Value = TvType.Title3.emphasized()
private val Line = TvType.Callout.copy(color = Ink.Primary)
private val Small = TvType.Caption1.copy(color = Ink.Secondary)
private val Tag = TvType.Caption2.copy(color = Ink.Tertiary, letterSpacing = 0.9.sp, fontWeight = FontWeight.Bold)

@Composable
private fun Txt(text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color? = null) {
    BasicText(
        text,
        modifier = modifier,
        style = if (color != null) style.copy(color = color) else style,
        maxLines = 1,
        overflow = TextOverflow.Clip,
    )
}

/**
 * Dark Liquid Glass in a pill (capsule) shape, like the rest of the launcher's chrome. A dark body
 * keeps white type readable on a bright blue day sky; the wide side padding keeps content clear
 * of the capsule's round ends.
 */
@Composable
fun GlassCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shape = TvShapes.Capsule
    Box(
        modifier
            // Real Liquid Glass over the live sky: the clouds and sun bend at the rim.
            .glass(shape, intensity = 0.3f, refraction = 18.dp, blurRadius = 10.dp, darken = 0.22f)
            .border(0.5.dp, Color.White.copy(alpha = 0.10f), shape)
            .padding(horizontal = 26.dp, vertical = 6.dp),
    ) { content() }
}

// ── Formatting ───────────────────────────────────────────────────────────────────────────────

/** Minutes after midnight → "6:12 AM" or "06:12". */
internal fun clockText(minutes: Int, is24h: Boolean): String {
    val h = (minutes / 60) % 24
    val m = minutes % 60
    return if (is24h) "%02d:%02d".format(Locale.US, h, m) else "%d:%02d %s".format(Locale.US, if (h % 12 == 0) 12 else h % 12, m, if (h < 12) "AM" else "PM")
}

/** Formats an instant on a city's own clock (its UTC offset), not the box's. */
internal fun cityTime(pattern: String, epochMs: Long, offsetSec: Int): String =
    SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        .format(Date(epochMs + offsetSec * 1000L))

private fun countdown(minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return if (h > 0) "in ${h}h ${m}m" else "in ${m}m"
}

// ── 1 · Weather ──────────────────────────────────────────────────────────────────────────────

@Composable
fun WeatherWidget(s: WeatherSnapshot, modifier: Modifier = Modifier) {
    val today = s.days.firstOrNull()
    GlassCard(modifier) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            GlyphIcon(weatherGlyph(s.code, s.isDay), 52.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                Txt("${s.temp}°", Hero)
                Txt(WeatherCodes.label(s.code, s.isDay), Line)
                Txt(s.city.name, Small)
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.Center) {
                today?.let {
                    Txt("H ${it.max}°", Line)
                    Txt("L ${it.min}°", Small)
                }
                Txt("Feels ${s.feelsLike}°", Small)
            }
        }
    }
}

// ── 2 · Time ─────────────────────────────────────────────────────────────────────────────────

@Composable
fun TimeWidget(nowMs: Long, is24h: Boolean, modifier: Modifier = Modifier) {
    val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
    val h = cal[Calendar.HOUR_OF_DAY]
    val clock = if (is24h) "%02d:%02d".format(Locale.US, h, cal[Calendar.MINUTE])
    else "%d:%02d".format(Locale.US, if (h % 12 == 0) 12 else h % 12, cal[Calendar.MINUTE])
    val greeting = when (h) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        in 17..20 -> "Good evening"
        else -> "Good night"
    }
    GlassCard(modifier) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.Bottom) {
                Txt(clock, Hero.copy(fontSize = 52.sp, lineHeight = 56.sp))
                if (!is24h) {
                    Spacer(Modifier.width(8.dp))
                    Txt(if (h < 12) "AM" else "PM", Value, Modifier.padding(bottom = 8.dp), Ink.Secondary)
                }
            }
            Txt(greeting, Line, color = Ink.Secondary)
        }
    }
}

// ── 3 · Date ─────────────────────────────────────────────────────────────────────────────────

@Composable
fun DateWidget(nowMs: Long, modifier: Modifier = Modifier) {
    val d = Date(nowMs)
    GlassCard(modifier) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
            Txt(SimpleDateFormat("MMM", Locale.US).format(d).uppercase(Locale.US), TvType.Caption1.emphasized(), color = TvColors.Red)
            Txt(SimpleDateFormat("d", Locale.US).format(d), Hero.copy(fontSize = 40.sp, lineHeight = 44.sp))
            Txt(SimpleDateFormat("EEEE", Locale.US).format(d), Line, color = Ink.Secondary)
        }
    }
}

// ── 4 · Prayer ───────────────────────────────────────────────────────────────────────────────

@Composable
fun PrayerWidget(nowMs: Long, is24h: Boolean, modifier: Modifier = Modifier) {
    val cfg = PrayerPlace.current(LocalContext.current, nowMs)
    val snap = PrayerSchedule.at(nowMs, cfg)
    GlassCard(modifier) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
            Txt("NEXT PRAYER", Tag)
            Txt(snap.next.english, Value)
            Txt(clockText(snap.times.getValue(snap.next), is24h), Line)
            Txt(countdown(snap.minutesUntilNext), Small)
            Txt("${cfg.placeName} · Jafari", Small, color = Ink.Tertiary)
        }
    }
}

// ── 5 · Hourly ───────────────────────────────────────────────────────────────────────────────

@Composable
fun HourlyWidget(
    s: WeatherSnapshot,
    is24h: Boolean,
    modifier: Modifier = Modifier,
    nowMs: Long = System.currentTimeMillis(),
) {
    val start = hourlyStartIndex(s.hours.map { it.epochMs }, nowMs)
    if (start < 0) return
    val hours = s.hours.drop(start).take(6)
    if (hours.isEmpty()) return
    GlassCard(modifier) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
            Txt("HOURLY", Tag)
            Spacer(Modifier.size(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                hours.forEachIndexed { i, h ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Txt(
                            if (h.epochMs <= nowMs) "Now" else cityTime(if (is24h) "HH" else "h a", h.epochMs, s.utcOffsetSec),
                            Small,
                        )
                        GlyphIcon(weatherGlyph(h.code, h.isDay), 24.dp)
                        Txt("${h.temp}°", Line)
                    }
                }
            }
        }
    }
}

// ── 6 · Five days ────────────────────────────────────────────────────────────────────────────

/**
 * Five equal day columns side by side, split by hairlines: weekday, glyph, the high, a range bar
 * placed on one shared scale (so days compare at a glance), and the low.
 */
@Composable
fun WeekWidget(s: WeatherSnapshot, modifier: Modifier = Modifier) {
    val days = s.days.take(5)
    if (days.isEmpty()) return
    val lo = days.minOf { it.min }
    val hi = days.maxOf { it.max }
    GlassCard(modifier) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            days.forEachIndexed { i, d ->
                if (i > 0) Box(Modifier.width(0.5.dp).height(52.dp).background(Ink.Track))
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Txt(
                        if (i == 0) "Today" else cityTime("EEE", d.epochMs, s.utcOffsetSec),
                        Small,
                        color = if (i == 0) Ink.Primary else Ink.Secondary,
                    )
                    GlyphIcon(weatherGlyph(d.code, true), 24.dp)
                    Txt("${d.max}°", Line)
                    RangeBar(d.min, d.max, lo, hi)
                    Txt("${d.min}°", Small, Modifier.padding(top = 1.dp), Ink.Tertiary)
                }
            }
        }
    }
}

/** A day's low–high span drawn on the week's shared low–high scale. */
@Composable
private fun RangeBar(min: Int, max: Int, weekLo: Int, weekHi: Int) {
    Canvas(Modifier.padding(vertical = 2.dp).width(44.dp).height(4.dp)) {
        val h = size.height
        val radius = CornerRadius(h / 2f)
        drawRoundRect(Ink.Track, cornerRadius = radius)
        val span = (weekHi - weekLo).coerceAtLeast(1).toFloat()
        val x0 = size.width * (min - weekLo) / span
        val x1 = size.width * (max - weekLo) / span
        drawRoundRect(
            Brush.horizontalGradient(listOf(Color(0xFF64D2FF), Color(0xFFFFD60A)), startX = x0, endX = maxOf(x1, x0 + h)),
            topLeft = Offset(x0, 0f),
            size = Size(maxOf(x1 - x0, h), h),
            cornerRadius = radius,
        )
    }
}

// ── 7 · Wind ─────────────────────────────────────────────────────────────────────────────────

@Composable
fun WindWidget(s: WeatherSnapshot, modifier: Modifier = Modifier) {
    GlassCard(modifier) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                Txt("WIND", Tag)
                Txt("${s.windKmh}", Hero.copy(fontSize = 36.sp, lineHeight = 40.sp))
                Txt("km/h · ${WeatherCodes.compass(s.windDirDeg)}", Small)
            }
            Compass(s.windDirDeg, 32.dp)
        }
    }
}

/** An arrow that points the way the wind is blowing (the feed reports where it comes from). */
@Composable
private fun Compass(fromDeg: Int, size: Dp) {
    Canvas(Modifier.size(size)) {
        val c = center
        val r = this.size.minDimension / 2f
        drawCircle(Ink.Track, r, c, style = Stroke(width = 1.2.dp.toPx()))
        rotate((fromDeg + 180).toFloat(), c) {
            val len = r * 0.72f
            val head = r * 0.3f
            drawLine(Ink.Primary, Offset(c.x, c.y + len), Offset(c.x, c.y - len), 2.dp.toPx(), StrokeCap.Round)
            drawLine(Ink.Primary, Offset(c.x, c.y - len), Offset(c.x - head * 0.7f, c.y - len + head), 2.dp.toPx(), StrokeCap.Round)
            drawLine(Ink.Primary, Offset(c.x, c.y - len), Offset(c.x + head * 0.7f, c.y - len + head), 2.dp.toPx(), StrokeCap.Round)
        }
    }
}

// ── 8 · Conditions ───────────────────────────────────────────────────────────────────────────

@Composable
fun AirWidget(s: WeatherSnapshot, modifier: Modifier = Modifier) {
    val stats = buildList {
        if (s.humidity in 1..100) add("HUMIDITY" to "${s.humidity}%")
        if (s.pressureHpa > 0) add("PRESSURE" to "${s.pressureHpa} hPa")
        s.visibilityKm?.takeIf { it >= 0 }?.let { add("VISIBILITY" to "$it km") }
        s.uvIndex?.takeIf { it >= 0 }?.let { add("UV INDEX" to it.toString()) }
    }
    GlassCard(modifier) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceEvenly) {
            stats.chunked(2).forEach { rowStats ->
                Row(Modifier.fillMaxWidth()) {
                    rowStats.forEach { (label, value) -> Stat(label, value, Modifier.weight(1f)) }
                    if (rowStats.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier) {
    Column(modifier) {
        Txt(label, Tag)
        Txt(value, Line)
    }
}

// ── 9 · Sun ──────────────────────────────────────────────────────────────────────────────────

@Composable
fun SunWidget(s: WeatherSnapshot, nowMin: Float, is24h: Boolean, modifier: Modifier = Modifier) {
    val rise = s.sunriseMin ?: return
    val set = s.sunsetMin ?: return
    val arc = com.hamad.tvhome.weather.DayCycle.arc(nowMin, rise, set)
    GlassCard(modifier) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
            Canvas(Modifier.fillMaxWidth().height(40.dp)) {
                val w = size.width
                val h = size.height
                val base = h - 2.dp.toPx()
                val radius = minOf(w / 2f - 4.dp.toPx(), base - 2.dp.toPx())
                val c = Offset(w / 2f, base)
                drawLine(Ink.Track, Offset(0f, base), Offset(w, base), 1.dp.toPx())
                val path = Path().apply { arcTo(Rect(c.x - radius, c.y - radius, c.x + radius, c.y + radius), 180f, 180f, true) }
                drawPath(path, Ink.Track, style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))))
                if (arc in 0f..1f) {
                    val a = PI * (1.0 - arc)
                    drawCircle(Color(0xFFFFD60A), 4.5.dp.toPx(), Offset(c.x + (radius * cos(a)).toFloat(), c.y - (radius * sin(a)).toFloat()))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Txt("SUNRISE", Tag)
                    Txt(clockText(rise, is24h), Small, color = Ink.Primary)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Txt("SUNSET", Tag)
                    Txt(clockText(set, is24h), Small, color = Ink.Primary)
                }
            }
        }
    }
}

// ── 10 · Moon ────────────────────────────────────────────────────────────────────────────────

@Composable
fun MoonWidget(nowMs: Long, modifier: Modifier = Modifier) {
    val f = MoonPhase.fraction(nowMs)
    GlassCard(modifier) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                Txt("MOON", Tag)
                Txt("${MoonPhase.illumination(f)}%", Value)
                Txt(MoonPhase.name(f), Small)
            }
            Canvas(Modifier.size(34.dp)) { moonDisc(f.toFloat()) }
        }
    }
}

/** The lit part is the right half-disc joined to (or cut by) the half-ellipse of the terminator. */
private fun DrawScope.moonDisc(fraction: Float) {
    val r = size.minDimension / 2f
    val c = center
    drawCircle(Color(0xFF2A3042), r, c)
    val waxing = fraction <= 0.5f
    val f = if (waxing) fraction else 1f - fraction
    val k = cos(2.0 * PI * f).toFloat()
    withTransform({ if (!waxing) scale(-1f, 1f, c) }) {
        val ex = r * abs(k)
        val path = Path().apply {
            arcTo(Rect(c.x - r, c.y - r, c.x + r, c.y + r), -90f, 180f, true)
            val ellipse = Rect(c.x - ex, c.y - r, c.x + ex, c.y + r)
            if (k > 0f) arcTo(ellipse, 90f, -180f, false) else arcTo(ellipse, 90f, 180f, false)
            close()
        }
        drawPath(path, Brush.linearGradient(listOf(Color(0xFFF6F8FD), Color(0xFFDDE3F0)), Offset(c.x - r, c.y - r), Offset(c.x + r, c.y + r)))
    }
}
