package org.localsend.miuix.manager

import org.localsend.miuix.model.TransferStatus
import java.util.concurrent.ConcurrentHashMap

class SessionLifecycleRegistry {
    private class State(
        var workerActive: Boolean,
    ) {
        var cancellationRequested = false
        var terminalAccepted = false
        var terminalDisplayFinished = false
        var remoteSessionId: String? = null
    }

    private val states = ConcurrentHashMap<String, State>()

    fun register(
        sessionId: String,
        workerActive: Boolean,
    ) {
        val state = states.computeIfAbsent(sessionId) { State(workerActive) }
        synchronized(state) {
            if (workerActive && !state.terminalAccepted) state.workerActive = true
        }
    }

    fun requestCancellation(sessionId: String): Boolean {
        val state = states[sessionId] ?: return false
        synchronized(state) {
            if (state.terminalAccepted) return false
            state.cancellationRequested = true
            return true
        }
    }

    fun isCancellationRequested(sessionId: String): Boolean {
        val state = states[sessionId] ?: return false
        synchronized(state) { return state.cancellationRequested }
    }

    fun runIfActive(
        sessionId: String,
        action: () -> Unit,
    ): Boolean {
        val state = states[sessionId] ?: return false
        synchronized(state) {
            if (state.cancellationRequested || state.terminalAccepted) return false
            action()
            return true
        }
    }

    fun bindRemoteSession(
        sessionId: String,
        remoteSessionId: String,
    ): Boolean {
        val state = states[sessionId] ?: return false
        synchronized(state) {
            state.remoteSessionId = remoteSessionId
            return state.cancellationRequested
        }
    }

    fun remoteSessionId(sessionId: String): String? {
        val state = states[sessionId] ?: return null
        synchronized(state) { return state.remoteSessionId }
    }

    fun acceptStatus(
        sessionId: String,
        proposed: TransferStatus,
    ): TransferStatus? {
        val state = states.computeIfAbsent(sessionId) { State(workerActive = false) }
        synchronized(state) {
            if (state.terminalAccepted) return null
            val accepted = if (state.cancellationRequested) TransferStatus.Canceled else proposed
            if (accepted.isTerminal()) state.terminalAccepted = true
            return accepted
        }
    }

    fun finishWorker(sessionId: String): Boolean = updateFinishedState(sessionId) { it.workerActive = false }

    fun finishTerminalDisplay(sessionId: String): Boolean = updateFinishedState(sessionId) { it.terminalDisplayFinished = true }

    private fun updateFinishedState(
        sessionId: String,
        update: (State) -> Unit,
    ): Boolean {
        val state = states[sessionId] ?: return false
        synchronized(state) {
            update(state)
            if (state.workerActive || !state.terminalDisplayFinished) return false
            return states.remove(sessionId, state)
        }
    }

    private fun TransferStatus.isTerminal(): Boolean = this == TransferStatus.Completed || this == TransferStatus.Failed || this == TransferStatus.Canceled
}

internal fun <T> clearPendingSessionIfMatches(
    current: T?,
    sessionId: String,
    idOf: (T) -> String,
): T? = current?.takeUnless { idOf(it) == sessionId }
