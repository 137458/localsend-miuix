package org.localsend.miuix.manager

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.localsend.miuix.model.TransferStatus

class SessionLifecycleRegistryTest {
    @Test
    fun cancellationWinsLateFailureAndCleanupWaitsForWorker() {
        val lifecycle = SessionLifecycleRegistry()
        lifecycle.register("session", workerActive = true)

        assertTrue(lifecycle.requestCancellation("session"))
        assertEquals(TransferStatus.Canceled, lifecycle.acceptStatus("session", TransferStatus.Failed))
        assertNull(lifecycle.acceptStatus("session", TransferStatus.Completed))
        assertFalse(lifecycle.finishTerminalDisplay("session"))
        assertTrue(lifecycle.finishWorker("session"))
        assertFalse(lifecycle.isCancellationRequested("session"))
    }

    @Test
    fun firstTerminalStatusWinsAndRejectsLateCancellation() {
        val lifecycle = SessionLifecycleRegistry()
        lifecycle.register("session", workerActive = true)

        assertEquals(TransferStatus.Completed, lifecycle.acceptStatus("session", TransferStatus.Completed))
        assertFalse(lifecycle.requestCancellation("session"))
        assertNull(lifecycle.acceptStatus("session", TransferStatus.Canceled))
        assertFalse(lifecycle.finishWorker("session"))
        assertTrue(lifecycle.finishTerminalDisplay("session"))
    }

    @Test
    fun cancellationBeforeRemoteSessionBindingRequestsRemoteCancellation() {
        val lifecycle = SessionLifecycleRegistry()
        lifecycle.register("session", workerActive = true)

        assertTrue(lifecycle.requestCancellation("session"))
        assertTrue(lifecycle.bindRemoteSession("session", "remote-session"))
        assertEquals("remote-session", lifecycle.remoteSessionId("session"))
    }

    @Test
    fun cancellationAfterRemoteSessionBindingCanResolveRemoteSessionId() {
        val lifecycle = SessionLifecycleRegistry()
        lifecycle.register("session", workerActive = true)

        assertFalse(lifecycle.bindRemoteSession("session", "remote-session"))
        assertTrue(lifecycle.requestCancellation("session"))
        assertEquals("remote-session", lifecycle.remoteSessionId("session"))
    }

    @Test
    fun canceledSessionCannotPublishPinPrompt() {
        val lifecycle = SessionLifecycleRegistry()
        lifecycle.register("session", workerActive = true)
        assertTrue(lifecycle.requestCancellation("session"))
        var promptPublished = false

        assertFalse(lifecycle.runIfActive("session") { promptPublished = true })
        assertFalse(promptPublished)
    }

    @Test
    fun lateRemoteSessionCanBindAfterCanceledDisplayEndsButWorkerStillRuns() {
        val lifecycle = SessionLifecycleRegistry()
        lifecycle.register("session", workerActive = true)
        assertTrue(lifecycle.requestCancellation("session"))
        assertEquals(TransferStatus.Canceled, lifecycle.acceptStatus("session", TransferStatus.Canceled))
        assertFalse(lifecycle.finishTerminalDisplay("session"))

        assertTrue(lifecycle.bindRemoteSession("session", "late-remote-session"))
        assertEquals("late-remote-session", lifecycle.remoteSessionId("session"))
        assertTrue(lifecycle.finishWorker("session"))
        assertNull(lifecycle.remoteSessionId("session"))
    }

    @Test
    fun canceledApprovalCannotReplaceNewerPendingSessionAndOldCleanupKeepsIt() {
        val lifecycle = SessionLifecycleRegistry()
        lifecycle.register("old", workerActive = true)
        lifecycle.register("new", workerActive = true)
        val pendingSession = MutableStateFlow<String?>(null)
        var oldApprovalRegistered = false

        assertTrue(lifecycle.requestCancellation("old"))
        assertFalse(lifecycle.runIfActive("old") { oldApprovalRegistered = true })
        assertFalse(oldApprovalRegistered)
        assertTrue(lifecycle.runIfActive("new") { pendingSession.value = "new" })

        pendingSession.update { current -> clearPendingSessionIfMatches(current, "old") { it } }
        assertEquals("new", pendingSession.value)
        pendingSession.update { current -> clearPendingSessionIfMatches(current, "new") { it } }
        assertNull(pendingSession.value)
    }
}
