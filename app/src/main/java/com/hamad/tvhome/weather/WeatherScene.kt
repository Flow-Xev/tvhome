package com.hamad.tvhome.weather

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/**
 * A frame clock for the scene: nanoseconds of the latest drawn frame, throttled to [fps]. Only the
 * draw phase reads it, so a tick redraws the canvas and recomposes nothing.
 */
@Composable
fun rememberSceneClock(fps: Int = 30): LongState {
    val time = remember { mutableLongStateOf(0L) }
    LaunchedEffect(fps) {
        val step = 1_000_000_000L / fps
        var last = 0L
        while (true) {
            androidx.compose.runtime.withFrameNanos { now ->
                if (now - last >= step) {
                    last = now
                    time.longValue = now
                }
            }
        }
    }
    return time
}

/** The animated sky: gradient, sun / moon / stars, drifting clouds, rain, snow, fog and lightning. */
@Composable
fun WeatherScene(
    sky: Sky,
    colors: SkyColors,
    daylight: Float,
    glow: Float,
    sunArc: Float,
    moonArc: Float,
    clock: LongState,
    modifier: Modifier = Modifier,
    sideLanes: Boolean = false,
) {
    val recipe = remember(sky) { SceneRecipes.of(sky) }
    Box(
        modifier
            .fillMaxSize()
            .drawWithCache {
                val scene = SceneBuffers(size.width, size.height, density, recipe, colors, daylight, glow, sunArc, moonArc, sideLanes)
                onDrawBehind { scene.draw(this, clock.longValue / 1e9) }
            },
    )
}

/** Everything the scene needs per size, built once; frames only do arithmetic on these arrays. */
private class SceneBuffers(
    private val w: Float,
    private val h: Float,
    private val dp: Float,
    private val r: SceneRecipe,
    colors: SkyColors,
    private val daylight: Float,
    private val glow: Float,
    private val sunArc: Float,
    private val moonArc: Float,
    /** Keep the sun and moon in the left and right thirds, clear of a centred clock. */
    private val sideLanes: Boolean = false,
) {
    private val night = 1f - daylight
    private val skyBrush = Brush.verticalGradient(0f to colors.top, 0.55f to colors.mid, 1f to colors.bottom, startY = 0f, endY = h)
    private val vignette = Brush.radialGradient(
        0.55f to Color.Transparent,
        1f to Color.Black.copy(alpha = 0.42f),
        center = Offset(w / 2f, h / 2f),
        radius = hypot(w, h) / 2f,
    )

    private fun unit(c: Color, core: Float, mid: Float) = Brush.radialGradient(
        0f to c.copy(alpha = core),
        0.55f to c.copy(alpha = mid),
        1f to c.copy(alpha = 0f),
        center = Offset.Zero,
        radius = 1f,
    )

    // ── Celestial bodies ──
    private val sunColor = lerp(Color(0xFFFFF4C2), Color(0xFFFFA94D), glow)
    private val sunGlow = unit(sunColor, 0.55f, 0.18f)
    private val moonGlow = unit(Color(0xFFDCE6FF), 0.35f, 0.1f)
    private val starCount = if (night > 0.35f && r.celestial > 0f) 90 else 0
    private val rng = Random(7)
    private val starX = FloatArray(starCount) { rng.nextFloat() * w }
    private val starY = FloatArray(starCount) { rng.nextFloat() * h * 0.7f }
    private val starR = FloatArray(starCount) { (0.5f + rng.nextFloat() * 1.1f) * dp }
    private val starPhase = FloatArray(starCount) { rng.nextFloat() * 6.28f }
    private val starRate = FloatArray(starCount) { 0.6f + rng.nextFloat() * 1.6f }

    // ── Clouds ──
    private val cloudColor = lerp(lerp(Color.White, Color(0xFF3F474F), r.cloudDark), Color(0xFF1A2130), (night * 0.8f).coerceIn(0f, 1f))
    private val puff = unit(cloudColor, 0.72f, 0.46f)
    private val cx = FloatArray(r.clouds)
    private val cy = FloatArray(r.clouds)
    private val cu = FloatArray(r.clouds)
    private val cv = FloatArray(r.clouds)

    init {
        val g = Random(21)
        for (i in 0 until r.clouds) {
            cu[i] = (34f + g.nextFloat() * 44f) * dp * (if (r.cloudDark > 0.3f) 1.25f else 1f)
            cx[i] = g.nextFloat() * (w + 6f * cu[i])
            cy[i] = h * (0.04f + g.nextFloat() * 0.5f)
            cv[i] = (4f + cu[i] / dp * 0.16f) * dp
        }
    }

    // ── Rain ──
    private val rx = FloatArray(r.rainDrops)
    private val ry = FloatArray(r.rainDrops)
    private val rv = FloatArray(r.rainDrops)
    private val rl = FloatArray(r.rainDrops)
    private val ra = FloatArray(r.rainDrops)

    init {
        val g = Random(33)
        for (i in 0 until r.rainDrops) {
            rx[i] = -r.rainSlant * h + g.nextFloat() * (w + r.rainSlant * h)
            ry[i] = g.nextFloat() * h
            rv[i] = (420f + g.nextFloat() * 380f) * dp
            rl[i] = (12f + g.nextFloat() * 18f) * dp
            ra[i] = 0.18f + g.nextFloat() * 0.32f
        }
    }

    // ── Snow ──
    private val sx = FloatArray(r.snowFlakes)
    private val sy = FloatArray(r.snowFlakes)
    private val sv = FloatArray(r.snowFlakes)
    private val sr = FloatArray(r.snowFlakes)
    private val sAmp = FloatArray(r.snowFlakes)
    private val sFreq = FloatArray(r.snowFlakes)
    private val sPh = FloatArray(r.snowFlakes)

    init {
        val g = Random(45)
        for (i in 0 until r.snowFlakes) {
            sx[i] = g.nextFloat() * w
            sy[i] = g.nextFloat() * h
            sv[i] = (22f + g.nextFloat() * 50f) * dp
            sr[i] = (1f + g.nextFloat() * 2.4f) * dp
            sAmp[i] = (8f + g.nextFloat() * 26f) * dp
            sFreq[i] = 0.4f + g.nextFloat() * 0.9f
            sPh[i] = g.nextFloat() * 6.28f
        }
    }

    // ── Fog ──
    private val fogColor = lerp(Color(0xFFF0F2F4), Color(0xFF4A535C), (night * 0.85f).coerceIn(0f, 1f))
    private val fogPuff = unit(fogColor, 0.5f, 0.26f)
    private val fogCount = if (r.fog > 0.3f) 8 else 0
    private val fx = FloatArray(fogCount) { it * (w / fogCount) }
    private val fy = FloatArray(fogCount) { h * (0.42f + 0.5f * ((it * 37) % 10) / 10f) }
    private val fu = FloatArray(fogCount) { (150f + ((it * 53) % 7) * 18f) * dp }
    private val fv = FloatArray(fogCount) { (3f + (it % 4) * 1.6f) * dp }

    fun draw(s: DrawScope, t: Double) = with(s) {
        drawRect(skyBrush)
        celestial(t)
        clouds(t)
        if (fogCount > 0) fog(t)
        if (r.fog > 0f) drawRect(fogColor.copy(alpha = r.fog * 0.16f))
        if (r.rainDrops > 0) rain(t)
        if (r.snowFlakes > 0) snow(t)
        if (r.lightning) lightning(t)
        drawRect(vignette)
    }

    /** First half of the arc climbs the left third, second half descends the right third. */
    private fun lane(a: Float): Float = if (a < 0.5f) 0.07f + 0.22f * a else 0.71f + 0.22f * a

    private fun laneY(a: Float): Float = 0.34f - 0.16f * sin(PI * a).toFloat()

    private fun DrawScope.celestial(t: Double) {
        val sunA = (daylight * r.celestial).coerceIn(0f, 1f)
        if (sunA > 0.01f) {
            val a = sunArc.coerceIn(0.02f, 0.98f)
            val x = if (sideLanes) w * lane(a) else w * (0.12f + 0.76f * a)
            val y = if (sideLanes) h * laneY(a) else h * (0.62f - 0.5f * sin(PI * a).toFloat())
            val glowR = h * 0.3f
            translate(x, y) {
                scale(glowR, glowR, Offset.Zero) { drawCircle(sunGlow, 1f, Offset.Zero, alpha = sunA) }
                drawCircle(sunColor, 20f * dp, Offset.Zero, alpha = sunA)
            }
        }
        val moonA = (night * r.celestial).coerceIn(0f, 1f)
        if (moonA > 0.01f) {
            val a = moonArc.coerceIn(0.02f, 0.98f)
            val x = if (sideLanes) w * lane(a) else w * (0.14f + 0.72f * a)
            val y = if (sideLanes) h * laneY(a) else h * (0.5f - 0.36f * sin(PI * a).toFloat())
            val glowR = h * 0.2f
            translate(x, y) {
                scale(glowR, glowR, Offset.Zero) { drawCircle(moonGlow, 1f, Offset.Zero, alpha = moonA) }
                drawCircle(Color(0xFFEFF3FF), 13f * dp, Offset.Zero, alpha = moonA)
                drawCircle(Color(0xFFD3DAEA), 3.2f * dp, Offset(-4f * dp, -3f * dp), alpha = moonA)
                drawCircle(Color(0xFFD3DAEA), 2.2f * dp, Offset(4f * dp, 4.5f * dp), alpha = moonA)
            }
        }
        if (starCount > 0) {
            val base = ((night - 0.35f) / 0.65f).coerceIn(0f, 1f) * r.celestial
            for (i in 0 until starCount) {
                val tw = 0.65f + 0.35f * sin(t * starRate[i] + starPhase[i]).toFloat()
                drawCircle(Color.White, starR[i], Offset(starX[i], starY[i]), alpha = (base * tw).coerceIn(0f, 1f))
            }
        }
    }

    private fun DrawScope.clouds(t: Double) {
        for (i in 0 until r.clouds) {
            val u = cu[i]
            val range = (w + 6f * u).toDouble()
            val x = (((cx[i] + t * cv[i]) % range) - 3f * u).toFloat()
            val y = cy[i]
            cloudPuff(x - 1.1f * u, y + 0.15f * u, 0.75f * u)
            cloudPuff(x - 0.5f * u, y - 0.2f * u, 1.0f * u)
            cloudPuff(x + 0.25f * u, y - 0.35f * u, 1.15f * u)
            cloudPuff(x + 0.95f * u, y - 0.05f * u, 0.9f * u)
            cloudPuff(x + 1.5f * u, y + 0.2f * u, 0.65f * u)
        }
    }

    private fun DrawScope.cloudPuff(x: Float, y: Float, radius: Float) {
        translate(x, y) { scale(radius, radius, Offset.Zero) { drawCircle(puff, 1f, Offset.Zero) } }
    }

    private fun DrawScope.fog(t: Double) {
        for (i in 0 until fogCount) {
            val u = fu[i]
            val range = (w + 4f * u).toDouble()
            val x = (((fx[i] + t * fv[i]) % range) - 2f * u).toFloat()
            translate(x, fy[i]) { scale(u, u * 0.38f, Offset.Zero) { drawCircle(fogPuff, 1f, Offset.Zero, alpha = r.fog) } }
        }
    }

    private fun DrawScope.rain(t: Double) {
        val slant = r.rainSlant
        val streak = Color(0xFFD8E6F5)
        for (i in 0 until r.rainDrops) {
            val span = (h + rl[i]).toDouble()
            val y = (((ry[i] + t * rv[i]) % span) - rl[i]).toFloat()
            val x = rx[i] + y * slant
            drawLine(
                streak,
                Offset(x - slant * rl[i], y - rl[i]),
                Offset(x, y),
                strokeWidth = 1.2f * dp,
                cap = StrokeCap.Round,
                alpha = ra[i],
            )
        }
    }

    private fun DrawScope.snow(t: Double) {
        for (i in 0 until r.snowFlakes) {
            val span = (h + 10f * dp).toDouble()
            val y = (((sy[i] + t * sv[i]) % span) - 5f * dp).toFloat()
            val x = sx[i] + sAmp[i] * sin(t * sFreq[i] + sPh[i]).toFloat()
            drawCircle(Color.White, sr[i], Offset(x, y), alpha = 0.55f + 0.4f * (sr[i] / (3.4f * dp)).coerceAtMost(1f))
        }
    }

    /** A strike every ~9 s: a quick double flash of the whole sky and a jagged bolt on the second. */
    private fun DrawScope.lightning(t: Double) {
        val period = 9.0
        val n = (t / period).toLong()
        val p = (t % period).toFloat()
        val flash = when {
            p < 0.08f -> p / 0.08f * 0.35f
            p < 0.2f -> 0.35f - (p - 0.08f) / 0.12f * 0.3f
            p in 0.26f..0.34f -> 0.05f + (p - 0.26f) / 0.08f * 0.55f
            p in 0.34f..0.75f -> 0.6f * (1f - (p - 0.34f) / 0.41f)
            else -> 0f
        }
        if (flash <= 0f) return
        drawRect(Color(0xFFDDE6FF), alpha = flash.coerceIn(0f, 0.7f))
        if (p in 0.26f..0.5f) {
            val g = Random(n * 31 + 5)
            var x = w * (0.2f + g.nextFloat() * 0.6f)
            var y = 0f
            val path = Path().apply { moveTo(x, y) }
            while (y < h * 0.55f) {
                y += (18f + g.nextFloat() * 26f) * dp
                x += (g.nextFloat() - 0.5f) * 46f * dp
                path.lineTo(x, y)
            }
            drawPath(path, Color.White, alpha = 0.9f, style = Stroke(width = 2.2f * dp, cap = StrokeCap.Round))
        }
    }
}
