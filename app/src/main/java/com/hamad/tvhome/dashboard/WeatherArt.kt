package com.hamad.tvhome.dashboard

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import kotlin.math.cos
import kotlin.math.sin

/**
 * Apple-Weather-style multicolour weather art: glowing gradient sun, layered 3D clouds with a soft
 * shadow, teardrop rain, crystal snowflakes, a gradient lightning bolt and a lit crescent moon.
 * Static (drawn once), so Home still idles at zero frames.
 */
internal object WeatherArt {
    private val SunCore = listOf(Color(0xFFFFF4B0), Color(0xFFFFD60A), Color(0xFFFF9F0A))
    private val CloudTop = Color(0xFFFFFFFF)
    private val CloudBottom = Color(0xFFC7D3E3)
    private val CloudBackTop = Color(0xFFDCE4EF)
    private val CloudBackBottom = Color(0xFF8E9BB0)
    private val DropTop = Color(0xFF9BE7FF)
    private val DropBottom = Color(0xFF0A84FF)
    private val BoltTop = Color(0xFFFFF27A)
    private val BoltBottom = Color(0xFFFF9500)
    private val MoonLight = Color(0xFFFFFBEA)
    private val MoonShade = Color(0xFFD9CFA8)

    fun draw(scope: DrawScope, glyph: Glyph): Boolean = with(scope) {
        val w = size.width
        val h = size.height
        when (glyph) {
            Glyph.Sun -> sun(Offset(w * 0.5f, h * 0.5f), w * 0.22f, rays = true)
            Glyph.Moon -> moon(Offset(w * 0.5f, h * 0.5f), w * 0.3f, stars = true)
            Glyph.PartlyCloudy -> {
                sun(Offset(w * 0.36f, h * 0.36f), w * 0.17f, rays = true)
                cloud(0.58f, 0.64f, 0.62f)
            }
            Glyph.Cloud -> {
                cloud(0.62f, 0.44f, 0.5f, back = true)
                cloud(0.48f, 0.6f, 0.7f)
            }
            Glyph.Fog -> {
                cloud(0.5f, 0.44f, 0.66f)
                for ((i, y) in listOf(0.72f, 0.84f, 0.95f).withIndex()) {
                    val inset = if (i == 1) 0.2f else 0.12f
                    drawLine(
                        Color.White.copy(alpha = 0.85f - i * 0.2f),
                        Offset(w * inset, h * y), Offset(w * (1f - inset), h * y),
                        w * 0.07f, StrokeCap.Round,
                    )
                }
            }
            Glyph.Rain -> {
                cloud(0.5f, 0.42f, 0.7f, dark = true)
                for ((x, y) in listOf(0.32f to 0.74f, 0.5f to 0.84f, 0.68f to 0.74f)) drop(Offset(w * x, h * y), w * 0.07f)
            }
            Glyph.Snow -> {
                cloud(0.5f, 0.42f, 0.7f)
                for ((x, y) in listOf(0.3f to 0.8f, 0.52f to 0.9f, 0.72f to 0.8f)) flake(Offset(w * x, h * y), w * 0.075f)
            }
            Glyph.Thunder -> {
                cloud(0.5f, 0.4f, 0.72f, dark = true)
                bolt()
            }
            else -> return false
        }
        true
    }

    private fun DrawScope.sun(c: Offset, r: Float, rays: Boolean) {
        // Soft halo, then gradient rays, then a lit core.
        drawCircle(
            Brush.radialGradient(listOf(Color(0x66FFD60A), Color(0x00FFD60A)), c, r * 2.3f),
            r * 2.3f, c,
        )
        if (rays) {
            for (i in 0 until 8) {
                val a = Math.toRadians(i * 45.0)
                val s = Offset(c.x + cos(a).toFloat() * r * 1.35f, c.y + sin(a).toFloat() * r * 1.35f)
                val e = Offset(c.x + cos(a).toFloat() * r * 1.8f, c.y + sin(a).toFloat() * r * 1.8f)
                drawLine(Brush.linearGradient(listOf(SunCore[1], SunCore[2]), s, e), s, e, r * 0.28f, StrokeCap.Round)
            }
        }
        drawCircle(Brush.radialGradient(SunCore, Offset(c.x - r * 0.35f, c.y - r * 0.35f), r * 1.5f), r, c)
        drawCircle(Color.White.copy(alpha = 0.35f), r * 0.32f, Offset(c.x - r * 0.38f, c.y - r * 0.38f))
    }

    private fun DrawScope.moon(c: Offset, r: Float, stars: Boolean) {
        drawCircle(Brush.radialGradient(listOf(Color(0x40FFF6CC), Color(0x00FFF6CC)), c, r * 1.9f), r * 1.9f, c)
        val disc = Path().apply { addOval(androidx.compose.ui.geometry.Rect(c, r)) }
        val bite = Path().apply { addOval(androidx.compose.ui.geometry.Rect(Offset(c.x + r * 0.55f, c.y - r * 0.4f), r * 0.95f)) }
        val crescent = Path().apply { op(disc, bite, androidx.compose.ui.graphics.PathOperation.Difference) }
        drawPath(crescent, Brush.linearGradient(listOf(MoonLight, MoonShade), Offset(c.x - r, c.y - r), Offset(c.x + r, c.y + r)))
        if (stars) {
            star(Offset(size.width * 0.8f, size.height * 0.22f), size.width * 0.06f)
            star(Offset(size.width * 0.7f, size.height * 0.62f), size.width * 0.04f)
        }
    }

    private fun DrawScope.star(c: Offset, r: Float) {
        val p = Path().apply {
            moveTo(c.x, c.y - r)
            quadraticTo(c.x, c.y, c.x + r, c.y)
            quadraticTo(c.x, c.y, c.x, c.y + r)
            quadraticTo(c.x, c.y, c.x - r, c.y)
            quadraticTo(c.x, c.y, c.x, c.y - r)
            close()
        }
        drawPath(p, MoonLight)
    }

    /** A puffy cloud centred at (cx, cy) as fractions of the canvas, [width] as a fraction of it. */
    private fun DrawScope.cloud(cx: Float, cy: Float, width: Float, back: Boolean = false, dark: Boolean = false) {
        val u = size.width * width
        val x = size.width * cx
        val y = size.height * cy
        val path = Path().apply {
            addOval(androidx.compose.ui.geometry.Rect(Offset(x - u * 0.24f, y + u * 0.02f), u * 0.24f))
            addOval(androidx.compose.ui.geometry.Rect(Offset(x + u * 0.04f, y - u * 0.1f), u * 0.32f))
            addOval(androidx.compose.ui.geometry.Rect(Offset(x + u * 0.3f, y + u * 0.06f), u * 0.2f))
            addRoundRect(
                androidx.compose.ui.geometry.RoundRect(
                    x - u * 0.48f, y + u * 0.02f, x + u * 0.5f, y + u * 0.26f,
                    androidx.compose.ui.geometry.CornerRadius(u * 0.12f),
                ),
            )
        }
        val top = when { back -> CloudBackTop; dark -> Color(0xFFE3E8F0); else -> CloudTop }
        val bottom = when { back -> CloudBackBottom; dark -> Color(0xFF7D8799); else -> CloudBottom }
        // Drop shadow under the cloud for depth.
        translate(0f, u * 0.05f) { drawPath(path, Color.Black.copy(alpha = 0.18f)) }
        drawPath(path, Brush.verticalGradient(listOf(top, bottom), y - u * 0.42f, y + u * 0.26f))
        // Rim light on the top of the big puff.
        drawArc(
            Color.White.copy(alpha = if (back) 0.25f else 0.6f), 200f, 110f, false,
            Offset(x + u * 0.04f - u * 0.26f, y - u * 0.1f - u * 0.26f),
            androidx.compose.ui.geometry.Size(u * 0.52f, u * 0.52f),
            style = Stroke(u * 0.035f, cap = StrokeCap.Round),
        )
    }

    private fun DrawScope.drop(tip: Offset, r: Float) {
        val p = Path().apply {
            moveTo(tip.x, tip.y - r * 1.6f)
            cubicTo(tip.x + r * 0.2f, tip.y - r * 0.9f, tip.x + r, tip.y - r * 0.2f, tip.x + r, tip.y + r * 0.35f)
            cubicTo(tip.x + r, tip.y + r * 0.95f, tip.x + r * 0.5f, tip.y + r * 1.3f, tip.x, tip.y + r * 1.3f)
            cubicTo(tip.x - r * 0.5f, tip.y + r * 1.3f, tip.x - r, tip.y + r * 0.95f, tip.x - r, tip.y + r * 0.35f)
            cubicTo(tip.x - r, tip.y - r * 0.2f, tip.x - r * 0.2f, tip.y - r * 0.9f, tip.x, tip.y - r * 1.6f)
            close()
        }
        drawPath(p, Brush.verticalGradient(listOf(DropTop, DropBottom), tip.y - r * 1.6f, tip.y + r * 1.3f))
        drawCircle(Color.White.copy(alpha = 0.55f), r * 0.25f, Offset(tip.x - r * 0.35f, tip.y + r * 0.2f))
    }

    private fun DrawScope.flake(c: Offset, r: Float) {
        val s = Stroke(r * 0.28f, cap = StrokeCap.Round)
        for (i in 0 until 3) {
            val a = Math.toRadians(i * 60.0 + 90)
            val dx = cos(a).toFloat() * r
            val dy = sin(a).toFloat() * r
            drawLine(Color(0xFFE6F6FF), Offset(c.x - dx, c.y - dy), Offset(c.x + dx, c.y + dy), s.width, StrokeCap.Round)
        }
        drawCircle(Color.White, r * 0.22f, c)
    }

    private fun DrawScope.bolt() {
        val w = size.width
        val h = size.height
        val p = Path().apply {
            moveTo(w * 0.56f, h * 0.56f)
            lineTo(w * 0.38f, h * 0.8f)
            lineTo(w * 0.5f, h * 0.8f)
            lineTo(w * 0.42f, h * 0.99f)
            lineTo(w * 0.66f, h * 0.72f)
            lineTo(w * 0.53f, h * 0.72f)
            lineTo(w * 0.62f, h * 0.56f)
            close()
        }
        drawPath(p, Brush.verticalGradient(listOf(BoltTop, BoltBottom), h * 0.56f, h * 0.99f))
        drawPath(p, Color.White.copy(alpha = 0.5f), style = Stroke(w * 0.015f))
    }
}
