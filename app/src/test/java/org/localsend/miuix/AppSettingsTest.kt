package org.localsend.miuix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.localsend.miuix.model.AppSettings
import org.localsend.miuix.model.BottomBarStyle

class AppSettingsTest {
    @Test
    fun testDefaultSettingsIncludeUpdateAndEffectFlags() {
        val settings = AppSettings()
        assertTrue(settings.useHttps)
        assertTrue(settings.autoCheckUpdate)
        assertNull(settings.ignoredVersion)
        assertTrue(settings.isOs3Effect)
    }

    @Test
    fun testUpdateSettingsModifications() {
        val settings = AppSettings()
        val updated =
            settings.copy(
                autoCheckUpdate = false,
                ignoredVersion = "v1.2.3",
                isOs3Effect = false,
            )
        assertEquals(false, updated.autoCheckUpdate)
        assertEquals("v1.2.3", updated.ignoredVersion)
        assertEquals(false, updated.isOs3Effect)
    }

    @Test
    fun testBottomBarStyleFromIndexFallsBackToFloatingOnOutOfRange() {
        assertEquals(BottomBarStyle.FLOATING, BottomBarStyle.fromIndex(0))
        assertEquals(BottomBarStyle.DOCKED, BottomBarStyle.fromIndex(1))
        assertEquals(BottomBarStyle.FLOATING, BottomBarStyle.fromIndex(-1))
        assertEquals(BottomBarStyle.FLOATING, BottomBarStyle.fromIndex(2))
        assertEquals(BottomBarStyle.FLOATING, BottomBarStyle.fromIndex(99))
    }
}
