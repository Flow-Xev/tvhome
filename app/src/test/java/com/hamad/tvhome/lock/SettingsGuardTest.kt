package com.hamad.tvhome.lock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsGuardTest {
    private val labels = mapOf("Netflix" to "com.netflix.ninja", "Home" to "com.hamad.tvhome")
    private val own = "com.hamad.tvhome"

    @Test
    fun `app info page of a locked app is covered`() {
        val texts = listOf("Netflix", "version 8.1", "Open", "Force stop", "Uninstall", "Clear data")
        assertEquals("com.netflix.ninja", SettingsGuard.protectedTarget(texts, false, labels, "Apple TV Controls", own))
    }

    @Test
    fun `arabic app info page is covered`() {
        val texts = listOf("Netflix", "فتح", "إيقاف إجباري", "إلغاء التثبيت")
        assertEquals("com.netflix.ninja", SettingsGuard.protectedTarget(texts, false, labels, null, own))
    }

    @Test
    fun `apps list without app-info actions is left alone`() {
        val texts = listOf("Apps", "Netflix", "YouTube", "See all apps")
        assertNull(SettingsGuard.protectedTarget(texts, false, labels, "Apple TV Controls", own))
    }

    @Test
    fun `installer dialog for a protected app is covered`() {
        val texts = listOf("Home", "Do you want to uninstall this app?", "Cancel", "OK")
        assertEquals(own, SettingsGuard.protectedTarget(texts, true, labels, "Apple TV Controls", own))
    }

    @Test
    fun `accessibility page showing the guard is covered`() {
        val texts = listOf("Accessibility", "Services", "Apple TV Controls")
        assertEquals(own, SettingsGuard.protectedTarget(texts, false, labels, "Apple TV Controls", own))
    }

    @Test
    fun `unrelated pages are left alone`() {
        assertNull(SettingsGuard.protectedTarget(listOf("Network & Internet", "Wi-Fi"), false, labels, "Apple TV Controls", own))
        assertNull(SettingsGuard.protectedTarget(emptyList(), true, labels, null, own))
    }
}
