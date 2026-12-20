package com.hamad.tvhome.home

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A rectangle in source pixels. */
internal data class PixelRect(val left: Int, val top: Int, val width: Int, val height: Int)

/**
 * Pure hero-art geometry, free of Android so it unit-tests: how a backdrop is cropped to the
 * screen, how big the baked art is, and how a title logo's empty margins and darkness are found.
 */
internal object HeroGeometry {
    /** Hero art is baked at the panel's real resolution, never above 1080p (box GPU budget). */
    const val MAX_W = 1920
    const val MAX_H = 1080

    /** Key art keeps faces and action in its upper half, so a vertical crop favours the top. */
    const val VERTICAL_BIAS = 0.3f

    /** Pixels at or below this alpha are treated as empty logo margin (soft anti-aliased edges stay). */
    const val ALPHA_MIN = 12

    /** Logos whose visible pixels average below this luminance are unreadable on the dark scrim. */
    const val DARK_LUMA = 0.22f

    /** The baked art size: the display's landscape size, capped at 1920×1080 and kept 16:9. */
    fun bakeSize(displayW: Int, displayH: Int): Pair<Int, Int> {
        val w = max(displayW, displayH).coerceAtLeast(1)
        val outW = min(w, MAX_W)
        val outH = (outW * MAX_H.toFloat() / MAX_W).roundToInt()
        return outW to outH
    }

    /**
     * The part of a [srcW]×[srcH] image that fills [dstW]×[dstH] without distortion: centred
     * horizontally, [bias] of the way down vertically (0 = top, 0.5 = centre).
     */
    fun coverCrop(srcW: Int, srcH: Int, dstW: Int, dstH: Int, bias: Float = VERTICAL_BIAS): PixelRect {
        require(srcW > 0 && srcH > 0 && dstW > 0 && dstH > 0)
        val scale = max(dstW / srcW.toFloat(), dstH / srcH.toFloat())
        val w = (dstW / scale).roundToInt().coerceIn(1, srcW)
        val h = (dstH / scale).roundToInt().coerceIn(1, srcH)
        val left = (srcW - w) / 2
        val top = ((srcH - h) * bias.coerceIn(0f, 1f)).roundToInt()
        return PixelRect(left, top, w, h)
    }

    /** Bounds of the visible pixels of an ARGB image, or null when it is entirely transparent. */
    fun opaqueBounds(argb: IntArray, w: Int, h: Int, alphaMin: Int = ALPHA_MIN): PixelRect? {
        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                if ((argb[row + x] ushr 24) > alphaMin) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < 0) return null
        return PixelRect(minX, minY, maxX - minX + 1, maxY - minY + 1)
    }

    /** Whether the visible pixels of a logo are, on average, too dark to read over the hero scrim. */
    fun isDark(argb: IntArray, alphaMin: Int = ALPHA_MIN, threshold: Float = DARK_LUMA): Boolean {
        var sum = 0.0
        var weight = 0.0
        for (p in argb) {
            val a = p ushr 24
            if (a <= alphaMin) continue
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val luma = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
            sum += luma * a
            weight += a
        }
        if (weight == 0.0) return false
        return sum / weight < threshold
    }
}
