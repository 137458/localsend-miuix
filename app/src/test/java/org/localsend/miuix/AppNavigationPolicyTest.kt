package org.localsend.miuix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.localsend.miuix.model.MainTabs
import org.localsend.miuix.ui.navigation.AppRoute
import org.localsend.miuix.ui.navigation.mainTabBackTarget
import org.localsend.miuix.ui.navigation.shouldPushUpdateRoute

class AppNavigationPolicyTest {
    @Test
    fun `system back returns non-home tabs to home`() {
        assertEquals(null, mainTabBackTarget(MainTabs.HOME))
        assertEquals(MainTabs.HOME, mainTabBackTarget(MainTabs.HISTORY))
        assertEquals(MainTabs.HOME, mainTabBackTarget(MainTabs.SETTINGS))
    }

    @Test
    fun `update route is not pushed twice`() {
        assertTrue(shouldPushUpdateRoute(AppRoute.Main))
        assertFalse(shouldPushUpdateRoute(AppRoute.Update))
        assertTrue(shouldPushUpdateRoute(null))
    }
}
