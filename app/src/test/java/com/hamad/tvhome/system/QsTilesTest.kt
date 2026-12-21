package com.hamad.tvhome.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QsTilesTest {
    private val all = CcKind.entries.toList()

    @Test
    fun defaultHidesTheRarerButtonsAndHeader() {
        val shown = QsTiles.resolve(null, all)
        assertTrue(CcKind.Mute in shown)
        assertFalse(CcKind.Developer in shown)
        assertFalse(shown.any { it.header })
        assertFalse(CcKind.Stream in shown)
        assertTrue(CcKind.Volume in shown)
        assertEquals(QsTiles.DEFAULT_ROUND_BUTTONS, shown.count { !it.pill && !it.wide })
    }

    @Test
    fun savedOrderIsKeptAndUnknownOrUnavailableDropped() {
        val available = all - CcKind.Stream
        val shown = QsTiles.resolve("Mute,Stream,Bogus,Network,Mute,Edit", available)
        assertEquals(listOf(CcKind.Mute, CcKind.Network), shown)
    }

    @Test
    fun emptySaveMeansNothingShown() {
        assertEquals(emptyList<CcKind>(), QsTiles.resolve("", all))
    }

    @Test
    fun addableIsTheRest() {
        val shown = listOf(CcKind.Mute)
        val add = QsTiles.addable(shown, all)
        assertFalse(CcKind.Mute in add)
        assertTrue(CcKind.Developer in add)
        assertFalse(add.any { it.header })
    }

    @Test
    fun encodeRoundTrips() {
        val kinds = listOf(CcKind.Volume, CcKind.Network, CcKind.Screenshot)
        assertEquals(kinds, QsTiles.resolve(QsTiles.encode(kinds), all))
    }

    @Test
    fun sleepTimerCycles() {
        assertEquals(15, SleepTimerSteps.next(null))
        assertEquals(30, SleepTimerSteps.next(15))
        assertEquals(30, SleepTimerSteps.next(22))
        assertEquals(60, SleepTimerSteps.next(30))
        assertNull(SleepTimerSteps.next(90))
    }
}
