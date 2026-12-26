package org.localsend.miuix

import org.junit.Assert.assertEquals
import org.junit.Test
import org.localsend.miuix.ui.util.resolveLocalIpSelection

class LocalIpAddressSelectionTest {
    @Test
    fun keepsSelectedAddressWhenItRemainsAvailable() {
        assertEquals(
            "192.168.1.8",
            resolveLocalIpSelection("192.168.1.8", listOf("10.0.0.4", "192.168.1.8")),
        )
    }

    @Test
    fun selectsFirstAvailableAddressWhenPreviousSelectionDisappears() {
        assertEquals(
            "10.0.0.4",
            resolveLocalIpSelection("192.168.1.8", listOf("10.0.0.4", "172.16.0.3")),
        )
    }

    @Test
    fun fallsBackToLoopbackWhenNoLocalAddressIsAvailable() {
        assertEquals("127.0.0.1", resolveLocalIpSelection("192.168.1.8", emptyList()))
    }
}
