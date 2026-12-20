package com.hamad.tvhome.home

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import coil3.size.Size
import coil3.transform.Transformation

/**
 * Title logos as tvOS shows them: trimmed to their visible pixels, so the logo sits flush with the
 * leading edge and the meta line directly under it, and recoloured white when the artwork is a
 * dark logo that would vanish into the hero's black scrim.
 */
internal object LogoTransformation : Transformation() {
    override val cacheKey: String = "tvhome.logo.trim-lift.v1"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val w = input.width
        val h = input.height
        if (w <= 0 || h <= 0) return input
        val px = IntArray(w * h)
        input.getPixels(px, 0, w, 0, 0, w, h)
        val bounds = HeroGeometry.opaqueBounds(px, w, h) ?: return input
        val dark = HeroGeometry.isDark(px)
        val trimmed = if (bounds.width == w && bounds.height == h) input
            else Bitmap.createBitmap(input, bounds.left, bounds.top, bounds.width, bounds.height)
        if (!dark) return trimmed
        val out = Bitmap.createBitmap(trimmed.width, trimmed.height, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = PorterDuffColorFilter(android.graphics.Color.WHITE, PorterDuff.Mode.SRC_IN)
        }
        Canvas(out).drawBitmap(trimmed, 0f, 0f, paint)
        return out
    }
}
