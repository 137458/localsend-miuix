package org.localsend.miuix.manager

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.localsend.miuix.model.Device

class PinPromptSlotTest {
    @Test
    fun occupiedPromptIsPreservedAndConcurrentRequestIsCanceled() =
        runBlocking {
            val slot = PinPromptSlot()
            val first = prompt("first")
            val second = prompt("second")
            val secondDeferred = CompletableDeferred<String?>()

            assertTrue(slot.tryPublish(first) {})
            assertFalse(slot.tryPublish(second) { secondDeferred.complete(null) })

            assertSame(first, slot.state.value)
            assertNull(secondDeferred.await())
            slot.clear("first")
            assertNull(slot.state.value)
        }

    @Test
    fun clearingAnOldSessionDoesNotClearAnotherVisiblePrompt() {
        val slot = PinPromptSlot()
        val prompt = prompt("current")
        assertTrue(slot.tryPublish(prompt) {})

        slot.clear("old")

        assertSame(prompt, slot.state.value)
    }

    private fun prompt(sessionId: String) =
        PinPromptRequest(
            sessionId = sessionId,
            device = Device(alias = sessionId, fingerprint = sessionId, ip = "127.0.0.1"),
            onPinEntered = {},
            onDismiss = {},
        )
}
