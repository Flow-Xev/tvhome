package com.hamad.tvhome.design

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import androidx.compose.foundation.border
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * Liquid Glass (HIG › Materials › tvOS: navigation elements, Top Shelf, Control Center; buttons
 * and images adopt it on focus). API 28 can't refract or blur what's behind, so this approximates
 * the material's visible signature: a translucent tinted body, a bright specular rim that is
 * strongest at the top-leading edge, and a soft inner top highlight.
 *
 * [intensity] 0..1 raises the body and rim — use ~0.4 idle and 1.0 focused.
 */
/** What the glass refracts: the hero artwork layer, provided by HomeScreen. */
val LocalGlassBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

object LiquidGlass {
    val Tint = Color(0xFF8E8E93)

    /**
     * Actual Liquid Glass: the artwork behind is bent at the edges (lens refraction), blurred and
     * made more vivid, with a specular highlight rim and a soft shadow. Android 12+ blurs, 13+
     * refracts; older TVs get the painted approximation [liquidGlass].
     */
    @Composable
    fun Modifier.glass(
        shape: Shape,
        intensity: Float = 0.5f,
        refraction: Dp = 16.dp,
        blurRadius: Dp = 6.dp,
        /** 0..1 dark body under the light, for white type over a bright scene. */
        darken: Float = 0.08f,
    ): Modifier {
        val backdrop = LocalGlassBackdrop.current
        if (backdrop == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            val base = if (darken > 0.1f) this.background(Color.Black.copy(alpha = darken), shape) else this
            return base.liquidGlass(shape, intensity)
        }
        val i = intensity.coerceIn(0f, 1f)
        val dark = darken.coerceIn(0f, 1f)
        return this.drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                // Order matters: saturate, then frost, then bend the frosted light at the rim.
                vibrancy()
                blur(blurRadius.toPx())
                lens(refraction.toPx(), (refraction * 2).toPx(), depthEffect = true, chromaticAberration = true)
            },
            onDrawSurface = {
                if (dark > 0f) drawRect(Color.Black.copy(alpha = dark))
                // Brighter, milkier glass as focus rises.
                drawRect(Color.White.copy(alpha = 0.04f + 0.12f * i))
                drawRect(
                    Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.10f + 0.10f * i),
                        0.45f to Color.Transparent,
                    ),
                )
            },
        )
    }

    fun Modifier.liquidGlass(shape: Shape, intensity: Float = 0.5f, tint: Color = Tint): Modifier {
        val i = intensity.coerceIn(0f, 1f)
        return this
            .background(tint.copy(alpha = 0.18f + 0.16f * i), shape)
            .background(
                Brush.verticalGradient(
                    0f to Color.White.copy(alpha = 0.10f + 0.14f * i),
                    0.5f to Color.Transparent,
                ),
                shape,
            )
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    0f to Color.White.copy(alpha = 0.55f + 0.35f * i),
                    0.35f to Color.White.copy(alpha = 0.08f),
                    0.7f to Color.White.copy(alpha = 0.04f),
                    1f to Color.White.copy(alpha = 0.28f + 0.2f * i),
                    start = Offset.Zero,
                    end = Offset.Infinite,
                ),
                shape = shape,
            )
            .drawWithContent { drawContent() }
    }
}
