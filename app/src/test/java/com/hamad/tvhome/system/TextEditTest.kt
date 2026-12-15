package com.hamad.tvhome.system

import org.junit.Assert.assertEquals
import org.junit.Test

class TextEditTest {
    @Test
    fun `paste replaces the selection and puts the caret after it`() {
        val r = TextEdit.insert("hello world", "there", 6, 11)
        assertEquals("hello there", r.text.toString())
        assertEquals(11, r.caret)
    }

    @Test
    fun `paste at a cursor inserts`() {
        val r = TextEdit.insert("ab", "X", 1, 1)
        assertEquals("aXb", r.text.toString())
        assertEquals(2, r.caret)
    }

    @Test
    fun `word jumps skip spaces`() {
        val t = "one two  three"
        assertEquals(3, TextEdit.nextWord(t, 0))
        assertEquals(7, TextEdit.nextWord(t, 3))
        assertEquals(14, TextEdit.nextWord(t, 7))
        assertEquals(9, TextEdit.previousWord(t, 14))
        assertEquals(4, TextEdit.previousWord(t, 9))
        assertEquals(0, TextEdit.previousWord(t, 0))
    }
}
