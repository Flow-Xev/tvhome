package com.hamad.tvhome.ambient

import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.graphics.RectF
import android.os.Build
import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Shadow
import androidx.core.content.res.ResourcesCompat
import com.hamad.tvhome.R
import com.hamad.tvhome.design.TvFonts
import com.hamad.tvhome.prefs.LauncherPrefs
import com.hamad.tvhome.weather.DayCycle
import com.hamad.tvhome.weather.Sky
import com.hamad.tvhome.weather.SkyColors
import com.hamad.tvhome.weather.SkyPalette
import com.hamad.tvhome.weather.WeatherCodes
import com.hamad.tvhome.weather.WeatherRepository
import com.hamad.tvhome.weather.WeatherScene
import com.hamad.tvhome.weather.rememberSceneClock
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.vibrancy
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * The Depth screen saver: a lock-screen "depth effect" in the style of Pixel wallpapers. Back to
 * front: the live weather sky, a huge Liquid Glass clock, a photographic mountain range that the
 * clock sinks behind, then mist, rain or snow in front of everything. The mountain is relit for the
 * real time of day and weather (night blue, sunrise gold, overcast grey), and the layers drift at
 * different speeds so the scene reads in 3D and no pixel holds still for long.
 */
@Composable
fun DepthScreen() {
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
    LaunchedEffect(settings.weatherCity) { WeatherRepository.get(context).refresh() }

    val snap = weather?.takeIf {
        weatherSnapshotUsable(it.city.id, it.conditionTimeMs, settings.weatherCity, now.longValue)
    }
    val minutes = localMinutes(now.longValue, snap?.utcOffsetSec)
    val daylight = DayCycle.daylight(minutes, snap?.sunriseMin, snap?.sunsetMin)
    val glow = DayCycle.glow(minutes, snap?.sunriseMin, snap?.sunsetMin)
    val sky = snap?.sky ?: Sky.Clear
    val colors = remember(sky, (daylight * 200).toInt(), (glow * 200).toInt()) { SkyPalette.colors(sky, daylight, glow) }
    val sunArc = DayCycle.arc(minutes, snap?.sunriseMin, snap?.sunsetMin)
    val rise = snap?.sunriseMin ?: DayCycle.FALLBACK_SUNRISE
    val set = snap?.sunsetMin ?: DayCycle.FALLBACK_SUNSET
    val moonArc = ((minutes - set + 1440f) % 1440f) / (1440f - (set - rise))

    val mountain = ImageBitmap.imageResource(R.drawable.depth_mountain)
    val light = remember(sky, (daylight * 100).toInt(), (glow * 100).toInt()) { DepthLight.of(sky, daylight, glow) }
    val time = remember(now.longValue / 60_000L, is24h) { DepthText.time(now.longValue, is24h) }
    val header = remember(now.longValue / 60_000L, snap) {
        val date = SimpleDateFormat("EEEE, d MMMM", Locale.US).format(Date(now.longValue))
        if (snap == null) date else "$date   ·   ${snap.temp}°  ${WeatherCodes.label(snap.code, snap.isDay)}"
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val backdrop = rememberLayerBackdrop()

        // 1 · Sky. Recorded as the backdrop the glass clock frosts and saturates.
        Box(Modifier.fillMaxSize().layerBackdrop(backdrop)) {
            Box(Modifier.fillMaxSize().drift(clock, 4f, 1.05f)) {
                WeatherScene(sky, colors, daylight, glow, sunArc, moonArc, clock, sideLanes = true)
            }
        }

        // 2 · Date and weather line above the clock.
        BasicText(
            header,
            Modifier.fillMaxWidth().offset { IntOffset(0, (h * 0.075f).toInt()) }.drift(clock, 9f, 1f),
            style = TextStyle(
                fontFamily = TvFonts.Text,
                fontWeight = FontWeight.SemiBold,
                fontSize = 17.sp,
                letterSpacing = 0.4.sp,
                color = Color.White.copy(alpha = 0.92f),
                textAlign = TextAlign.Center,
                shadow = Shadow(Color(0x66000000), Offset(0f, 2f), 12f),
            ),
        )

        // 3 · The glass clock, sitting behind the peaks.
        GlassClock(time, w, h, backdrop, Modifier.fillMaxSize().drift(clock, 9f, 1f))

        // 4 · The mountain range, relit for the hour and the weather; it covers the clock's base.
        Canvas(
            Modifier.fillMaxSize()
                .drift(clock, 16f, 1.02f)
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
        ) { drawMountain(mountain, light, colors) }

        // 5 · Mist, rain and snow in front of the mountain.
        FrontWeather(sky, light, clock, Modifier.fillMaxSize())
    }
}

/** A slow orbit (about three minutes a loop); nearer layers move further, which is what reads as depth. */
private fun Modifier.drift(clock: LongState, amplitudeDp: Float, scale: Float): Modifier = graphicsLayer {
    val t = clock.longValue / 1e9
    val a = amplitudeDp.dp.toPx()
    translationX = (a * sin(t * 2 * PI / 190.0)).toFloat()
    translationY = (a * 0.45f * sin(t * 2 * PI / 130.0 + 1.3)).toFloat()
    scaleX = scale
    scaleY = scale
}

internal object DepthText {
    fun time(nowMs: Long, is24h: Boolean): String {
        val c = Calendar.getInstance().apply { timeInMillis = nowMs }
        val hr = c[Calendar.HOUR_OF_DAY]
        return if (is24h) "%02d:%02d".format(Locale.US, hr, c[Calendar.MINUTE])
        else "%d:%02d".format(Locale.US, if (hr % 12 == 0) 12 else hr % 12, c[Calendar.MINUTE])
    }
}

/** How the mountain is lit: overall brightness, a colour cast, saturation and how much mist hangs in front. */
internal data class DepthLight(
    val r: Float,
    val g: Float,
    val b: Float,
    val saturation: Float,
    val mist: Float,
    val night: Float,
) {
    companion object {
        fun of(sky: Sky, daylight: Float, glow: Float): DepthLight {
            val dim = when (sky) {
                Sky.Clear -> 1f
                Sky.PartlyCloudy -> 0.95f
                Sky.Cloudy -> 0.82f
                Sky.Fog -> 0.9f
                Sky.Drizzle -> 0.78f
                Sky.Rain -> 0.7f
                Sky.Thunder -> 0.58f
                Sky.Snow -> 0.95f
            }
            val clear = when (sky) {
                Sky.Clear -> 1f
                Sky.PartlyCloudy -> 0.85f
                Sky.Cloudy, Sky.Snow -> 0.35f
                else -> 0.2f
            }
            val night = 1f - daylight
            val bright = (0.5f + 0.5f * daylight) * dim
            // Moonlight is blue; sunrise and sunset paint the snow gold and rose.
            val warm = glow * clear
            val r = bright * (1f - 0.14f * night + 0.22f * warm)
            val g = bright * (1f - 0.05f * night - 0.02f * warm)
            val b = bright * (1f + 0.14f * night - 0.2f * warm)
            val sat = (if (sky == Sky.Clear || sky == Sky.PartlyCloudy) 1.08f else 0.78f) - 0.2f * night
            val mist = when (sky) {
                Sky.Fog -> 0.95f
                Sky.Cloudy -> 0.4f
                Sky.Drizzle -> 0.45f
                Sky.Rain -> 0.55f
                Sky.Thunder -> 0.6f
                Sky.Snow -> 0.5f
                Sky.PartlyCloudy -> 0.18f
                Sky.Clear -> 0.08f
            }
            return DepthLight(r, g, b, sat.coerceIn(0.2f, 1.2f), mist, night)
        }
    }

    val filter: ColorFilter by lazy {
        val m = ColorMatrix().apply { setToSaturation(saturation) }
        m.timesAssign(ColorMatrix(floatArrayOf(r, 0f, 0f, 0f, 0f, 0f, g, 0f, 0f, 0f, 0f, 0f, b, 0f, 0f, 0f, 0f, 0f, 1f, 0f)))
        ColorFilter.colorMatrix(m)
    }
}

/** The photo covers the width with some overscan and sits on the bottom edge, so its summits rise into the clock. */
private const val MOUNTAIN_OVERSCAN = 1.1f

private fun DrawScope.drawMountain(image: ImageBitmap, light: DepthLight, colors: SkyColors) {
    val dw = size.width * MOUNTAIN_OVERSCAN
    val dh = dw * image.height / image.width
    val left = (size.width - dw) / 2f
    val top = size.height - dh
    drawImage(
        image,
        dstOffset = IntOffset(left.toInt(), top.toInt()),
        dstSize = IntSize(dw.toInt(), dh.toInt()),
        colorFilter = light.filter,
        filterQuality = FilterQuality.High,
    )
    // Aerial perspective: the far summits take on the sky's colour; only where the mountain is (SrcAtop).
    val ridge = top + dh * 0.37f
    drawRect(
        Brush.verticalGradient(
            0f to colors.bottom.copy(alpha = 0.42f),
            0.22f to colors.bottom.copy(alpha = 0.18f),
            0.5f to Color.Transparent,
            startY = ridge - dh * 0.05f,
            endY = size.height,
        ),
        blendMode = BlendMode.SrcAtop,
    )
    // Ground the scene: the foot of the mountain falls into shade.
    drawRect(
        Brush.verticalGradient(
            0.55f to Color.Transparent,
            1f to Color.Black.copy(alpha = 0.4f + 0.05f * light.night),
            startY = 0f,
            endY = size.height,
        ),
        blendMode = BlendMode.SrcAtop,
    )
}

/**
 * The big clock as Liquid Glass. Each glyph is a real outline (from SF Pro Display Bold), used as
 * the glass shape: the sky behind is frosted and made more vivid inside it, with a bright specular
 * rim and an inner edge glow. Older boxes (no RenderEffect) get a painted version of the same glass.
 */
@Composable
private fun GlassClock(time: String, w: Float, h: Float, backdrop: LayerBackdrop, modifier: Modifier) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val path = remember(time, w, h) {
        val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            typeface = ResourcesCompat.getFont(context, R.font.sf_display_bold)
            textSize = h * 0.46f
            letterSpacing = -0.02f
        }
        val p = AndroidPath()
        paint.getTextPath(time, 0, time.length, 0f, 0f, p)
        val b = RectF()
        p.computeBounds(b, true)
        // Centre horizontally; the digits span roughly 11 % to 41 % of the height, so the peaks cut into their base.
        val targetTop = h * 0.14f
        p.offset((w - b.width()) / 2f - b.left, targetTop - b.top)
        p.asComposePath()
    }
    val shape = remember(path) { GenericShape { _, _ -> addPath(path) } }
    val rim = with(density) { 2.2.dp.toPx() }
    val inner = with(density) { 7.dp.toPx() }
    val lift = with(density) { 3.dp.toPx() }

    val front: DrawScope.() -> Unit = {
        // Inner edge glow, then a soft shade on the lower inside edge, as thick glass catches light.
        clipPath(path) {
            drawPath(path, Color.White.copy(alpha = 0.32f), style = Stroke(inner))
            translate(-lift, -lift * 1.4f) { drawPath(path, Color.Black.copy(alpha = 0.10f), style = Stroke(inner * 1.6f)) }
            translate(lift, lift * 1.4f) { drawPath(path, Color.White.copy(alpha = 0.16f), style = Stroke(inner * 0.8f)) }
        }
        // Specular rim, brightest top-left like the tvOS material.
        drawPath(
            path,
            Brush.linearGradient(
                0f to Color.White.copy(alpha = 0.95f),
                0.35f to Color.White.copy(alpha = 0.28f),
                0.65f to Color.White.copy(alpha = 0.18f),
                1f to Color.White.copy(alpha = 0.7f),
                start = Offset(0f, h * 0.1f),
                end = Offset(w, h * 0.45f),
            ),
            style = Stroke(rim, cap = StrokeCap.Round),
        )
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Box(
            modifier.drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur(with(density) { 14.dp.toPx() })
                },
                highlight = null,
                shadow = null,
                innerShadow = null,
                onDrawSurface = {
                    drawPath(path, Color.White.copy(alpha = 0.10f))
                    drawPath(
                        path,
                        Brush.verticalGradient(
                            0f to Color.White.copy(alpha = 0.26f),
                            0.5f to Color.White.copy(alpha = 0.04f),
                            startY = h * 0.14f,
                            endY = h * 0.45f,
                        ),
                    )
                },
                onDrawFront = front,
            ),
        )
    } else {
        Canvas(modifier) {
            drawPath(path, Color.White.copy(alpha = 0.22f))
            drawPath(
                path,
                Brush.verticalGradient(0f to Color.White.copy(alpha = 0.3f), 0.6f to Color.Transparent, startY = h * 0.14f, endY = h * 0.45f),
            )
            front()
        }
    }
}

/** Mist banks drifting across the slopes, and rain or snow falling in front of the whole scene. */
@Composable
private fun FrontWeather(sky: Sky, light: DepthLight, clock: LongState, modifier: Modifier) {
    val rain = when (sky) { Sky.Drizzle -> 40; Sky.Rain -> 80; Sky.Thunder -> 100; else -> 0 }
    val snow = if (sky == Sky.Snow) 70 else 0
    val mistColor = lerp(Color(0xFFEEF1F4), Color(0xFF3A434D), light.night.coerceIn(0f, 1f) * 0.9f)
    Canvas(modifier) {
        val t = clock.longValue / 1e9
        val w = size.width
        val h = size.height
        val dp = density
        if (light.mist > 0f) {
            // A low haze over the valley, then three slow banks at different heights and speeds.
            drawRect(
                Brush.verticalGradient(
                    0f to Color.Transparent,
                    0.55f to mistColor.copy(alpha = 0.32f * light.mist),
                    1f to mistColor.copy(alpha = 0.12f * light.mist),
                    startY = h * 0.45f,
                    endY = h,
                ),
            )
            for (i in 0 until 3) {
                val bandW = w * (0.9f + 0.25f * i)
                val speed = (6f + 4f * i) * dp
                val x = ((t * speed + i * w * 0.37f) % (w + bandW)).toFloat() - bandW
                val y = h * (0.52f + 0.11f * i)
                val bandH = h * (0.10f + 0.03f * i)
                drawOval(
                    Brush.radialGradient(
                        0f to mistColor.copy(alpha = 0.38f * light.mist),
                        1f to Color.Transparent,
                        center = Offset(x + bandW / 2f, y + bandH / 2f),
                        radius = bandW / 2f,
                    ),
                    topLeft = Offset(x, y),
                    size = androidx.compose.ui.geometry.Size(bandW, bandH),
                )
            }
        }
        if (rain > 0) {
            val g = Random(91)
            val slant = 0.18f
            val streak = Color(0xFFDDE8F4)
            repeat(rain) {
                val x0 = g.nextFloat() * (w + slant * h) - slant * h
                val y0 = g.nextFloat() * h
                val v = (700f + g.nextFloat() * 500f) * dp
                val len = (22f + g.nextFloat() * 26f) * dp
                val a = 0.16f + g.nextFloat() * 0.28f
                val y = (((y0 + t * v) % (h + len)) - len).toFloat()
                val x = x0 + y * slant
                drawLine(streak, Offset(x - slant * len, y - len), Offset(x, y), 1.6f * dp, StrokeCap.Round, alpha = a)
            }
        }
        if (snow > 0) {
            val g = Random(57)
            repeat(snow) {
                val x0 = g.nextFloat() * w
                val y0 = g.nextFloat() * h
                val v = (35f + g.nextFloat() * 60f) * dp
                val r = (1.6f + g.nextFloat() * 3.2f) * dp
                val amp = (10f + g.nextFloat() * 30f) * dp
                val f = 0.3f + g.nextFloat() * 0.8f
                val ph = g.nextFloat() * 6.28f
                val y = (((y0 + t * v) % (h + 12f * dp)) - 6f * dp).toFloat()
                val x = x0 + amp * sin(t * f + ph).toFloat()
                drawCircle(Color.White, r, Offset(x, y), alpha = 0.5f + 0.4f * (r / (4.8f * dp)).coerceAtMost(1f))
            }
        }
    }
}
