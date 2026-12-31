package org.localsend.miuix

import com.itos.coui.dialog.CouiDialogPlacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.localsend.miuix.ui.coui.component.shouldUseCouiFloatingNavigationBar
import org.localsend.miuix.ui.coui.component.shouldUseCouiTopBarButtons
import org.localsend.miuix.ui.coui.dialog.couiDialogPlacementForWidth

class CouiCompatibilityPolicyTest {
    @Test
    fun `top bar button group follows the api 34 library requirement`() {
        assertFalse(shouldUseCouiTopBarButtons(sdkInt = 31))
        assertFalse(shouldUseCouiTopBarButtons(sdkInt = 33))
        assertTrue(shouldUseCouiTopBarButtons(sdkInt = 34))
        assertTrue(shouldUseCouiTopBarButtons(sdkInt = 35))
    }

    @Test
    fun `floating navigation bar follows the api 34 library requirement`() {
        assertFalse(shouldUseCouiFloatingNavigationBar(sdkInt = 31))
        assertFalse(shouldUseCouiFloatingNavigationBar(sdkInt = 33))
        assertTrue(shouldUseCouiFloatingNavigationBar(sdkInt = 34))
        assertTrue(shouldUseCouiFloatingNavigationBar(sdkInt = 35))
    }

    @Test
    fun `dialog placement changes to centered at 600 dp`() {
        assertEquals(CouiDialogPlacement.Bottom, couiDialogPlacementForWidth(screenWidthDp = 599))
        assertEquals(CouiDialogPlacement.Center, couiDialogPlacementForWidth(screenWidthDp = 600))
        assertEquals(CouiDialogPlacement.Center, couiDialogPlacementForWidth(screenWidthDp = 840))
    }
}
