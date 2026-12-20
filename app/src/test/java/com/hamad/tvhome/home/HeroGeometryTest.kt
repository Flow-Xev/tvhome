package com.hamad.tvhome.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeroGeometryTest {
    @Test fun `bake size follows the panel and caps at 1080p`() {
        assertEquals(1920 to 1080, HeroGeometry.bakeSize(1920, 1080))
        assertEquals(1920 to 1080, HeroGeometry.bakeSize(3840, 2160))
        assertEquals(1280 to 720, HeroGeometry.bakeSize(1280, 720))
        assertEquals(1280 to 720, HeroGeometry.bakeSize(720, 1280))
    }

    @Test fun `a 16 by 9 source is used whole`() =
        assertEquals(PixelRect(0, 0, 3840, 2160), HeroGeometry.coverCrop(3840, 2160, 1920, 1080))

    @Test fun `a scope source loses its sides evenly`() {
        val c = HeroGeometry.coverCrop(2390, 1000, 1920, 1080)
        assertEquals(1000, c.height)
        assertEquals(1778, c.width)
        assertEquals((2390 - 1778) / 2, c.left)
        assertEquals(0, c.top)
    }

    @Test fun `a tall source keeps its upper part`() {
        val c = HeroGeometry.coverCrop(1600, 1200, 1920, 1080)
        assertEquals(1600, c.width)
        assertEquals(900, c.height)
        assertEquals(90, c.top) // 30 % of the 300 px overflow
    }

    @Test fun `opaque bounds trim transparent margins`() {
        val w = 6
        val h = 4
        val px = IntArray(w * h)
        px[1 * w + 2] = 0xFFFFFFFF.toInt()
        px[2 * w + 4] = 0x80FFFFFF.toInt()
        px[3 * w + 0] = 0x05FFFFFF // below the alpha floor: margin
        assertEquals(PixelRect(2, 1, 3, 2), HeroGeometry.opaqueBounds(px, w, h))
    }

    @Test fun `a fully transparent logo has no bounds`() =
        assertNull(HeroGeometry.opaqueBounds(IntArray(16), 4, 4))

    @Test fun `black logos are dark, white logos are not`() {
        assertTrue(HeroGeometry.isDark(intArrayOf(0xFF000000.toInt(), 0xFF101010.toInt(), 0)))
        assertFalse(HeroGeometry.isDark(intArrayOf(0xFFFFFFFF.toInt(), 0xFFE0C080.toInt())))
        assertFalse(HeroGeometry.isDark(IntArray(4)))
    }
}
