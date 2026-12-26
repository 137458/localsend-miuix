package org.localsend.miuix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.localsend.miuix.ui.coui.page.shouldUseCouiSegmentedControl

class CouiHistoryFilterApiTest {
    @Test
    fun `uses segmented control only from api 34`() {
        assertEquals(false, shouldUseCouiSegmentedControl(sdkInt = 31))
        assertEquals(false, shouldUseCouiSegmentedControl(sdkInt = 33))
        assertTrue(shouldUseCouiSegmentedControl(sdkInt = 34))
        assertTrue(shouldUseCouiSegmentedControl(sdkInt = 35))
    }
}
