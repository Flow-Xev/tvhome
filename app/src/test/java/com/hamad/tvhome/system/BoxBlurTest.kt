package com.hamad.tvhome.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoxBlurTest {
    private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun flatImageStaysFlat() {
        val c = argb(255, 40, 120, 200)
        val px = IntArray(12 * 8) { c }
        repeat(3) { BoxBlur.blur(px, 12, 8, 3) }
        assertTrue(px.all { it == c })
    }

    @Test
    fun hardEdgeIsSoftenedAndStaysInRange() {
        val w = 20
        val h = 4
        val px = IntArray(w * h) { i -> if (i % w < w / 2) argb(255, 0, 0, 0) else argb(255, 255, 255, 255) }
        BoxBlur.blur(px, w, h, 2)
        val mid = (px[w / 2] shr 16) and 0xFF
        assertTrue("edge pixel should be grey, was $mid", mid in 1..254)
        assertEquals(255, px[0] ushr 24)
        assertEquals(0, (px[0] shr 16) and 0xFF)
        assertEquals(255, (px[w - 1] shr 16) and 0xFF)
    }
}
