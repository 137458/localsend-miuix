package org.localsend.miuix.network

import java.util.concurrent.ConcurrentHashMap

/** Atomic admission for the single incoming session and each session file upload. */
internal class ReceiveConcurrencyGuard(
    initiallyAcceptingRequests: Boolean = true,
) {
    private val prepareLock = Any()
    private var prepareReserved = false
    private var acceptingRequests = initiallyAcceptingRequests
    private val activeUploads = ConcurrentHashMap.newKeySet<UploadKey>()
    private val approvalsInFlight = ConcurrentHashMap.newKeySet<String>()
    private val activeWork = HashMap<String, Int>()
    private val terminalWork = HashSet<String>()
    private val terminalSessions = HashSet<String>()
    private val terminalNotified = HashSet<String>()

    fun <T> withSessionState(action: () -> T): T = synchronized(prepareLock, action)

    fun tryReservePrepare(hasActiveSession: () -> Boolean): Boolean =
        synchronized(prepareLock) {
            if (!acceptingRequests || hasActiveSession() || prepareReserved) {
                false
            } else {
                prepareReserved = true
                true
            }
        }

    fun releasePrepare() {
        synchronized(prepareLock) {
            prepareReserved = false
        }
    }

    fun setAcceptingRequests(accepting: Boolean) {
        withSessionState { acceptingRequests = accepting }
    }

    fun isAcceptingRequests(): Boolean = withSessionState { acceptingRequests }

    fun markApprovalInFlight(sessionId: String) {
        withSessionState { approvalsInFlight.add(sessionId) }
    }

    fun finishApproval(sessionId: String) {
        withSessionState { approvalsInFlight.remove(sessionId) }
    }

    fun isApprovalInFlight(sessionId: String): Boolean = withSessionState { sessionId in approvalsInFlight }

    fun canRemoveSession(sessionId: String): Boolean =
        withSessionState {
            sessionId !in approvalsInFlight && (activeWork[sessionId] ?: 0) == 0
        }

    fun beginWork(
        sessionId: String,
        canBegin: () -> Boolean = { true },
    ): Boolean =
        withSessionState {
            if (sessionId in terminalSessions || !canBegin()) {
                false
            } else {
                activeWork[sessionId] = (activeWork[sessionId] ?: 0) + 1
                true
            }
        }

    fun finishWork(sessionId: String): Boolean =
        withSessionState {
            val remaining = (activeWork[sessionId] ?: return@withSessionState false) - 1
            if (remaining > 0) {
                activeWork[sessionId] = remaining
                false
            } else {
                activeWork.remove(sessionId)
                terminalWork.remove(sessionId) && terminalNotified.add(sessionId)
            }
        }

    fun markTerminal(sessionId: String): Boolean =
        withSessionState {
            terminalSessions.add(sessionId)
            if ((activeWork[sessionId] ?: 0) > 0) {
                terminalWork.add(sessionId)
                false
            } else {
                terminalNotified.add(sessionId)
            }
        }

    fun finishTerminal(sessionId: String) {
        withSessionState {
            terminalWork.remove(sessionId)
            terminalNotified.add(sessionId)
        }
    }

    fun forgetSession(sessionId: String) {
        withSessionState {
            if ((activeWork[sessionId] ?: 0) == 0 && sessionId !in approvalsInFlight) {
                terminalSessions.remove(sessionId)
                terminalWork.remove(sessionId)
                terminalNotified.remove(sessionId)
            }
        }
    }

    fun shouldRemoveAsStale(
        sessionId: String,
        lastActiveTimeMs: Long,
        endTimeMs: Long?,
        nowMs: Long,
    ): Boolean =
        withSessionState {
            sessionId !in approvalsInFlight &&
                (activeWork[sessionId] ?: 0) == 0 &&
                (
                    (nowMs - lastActiveTimeMs > SESSION_STALE_TIMEOUT_MS) ||
                        (endTimeMs?.let { nowMs - it > TERMINAL_SESSION_TTL_MS } ?: false)
                )
        }

    fun canApplyApprovalResult(
        sessionIsActive: Boolean,
        sessionIsCanceled: Boolean,
    ): Boolean = sessionIsActive && !sessionIsCanceled

    fun tryAcquireUpload(
        sessionId: String,
        fileId: String,
        canStart: () -> Boolean = { true },
    ): Boolean =
        withSessionState {
            val key = UploadKey(sessionId, fileId)
            if (sessionId in terminalSessions || !activeUploads.add(key)) return@withSessionState false
            if (!canStart()) {
                activeUploads.remove(key)
                false
            } else {
                true
            }
        }

    fun completeUpload(
        isCurrent: () -> Boolean,
        publish: () -> Unit,
        complete: () -> Unit,
        discard: () -> Unit,
    ): Boolean {
        var discardAfterUnlock = false
        val accepted =
            withSessionState {
                if (!isCurrent()) {
                    discardAfterUnlock = true
                    false
                } else {
                    publish()
                    if (!isCurrent()) {
                        discardAfterUnlock = true
                        false
                    } else {
                        complete()
                        true
                    }
                }
            }
        if (discardAfterUnlock) discard()
        return accepted
    }

    fun releaseUpload(
        sessionId: String,
        fileId: String,
    ) {
        activeUploads.remove(UploadKey(sessionId, fileId))
    }

    private data class UploadKey(
        val sessionId: String,
        val fileId: String,
    )

    private companion object {
        const val SESSION_STALE_TIMEOUT_MS = 30_000L
        const val TERMINAL_SESSION_TTL_MS = 5_000L
    }
}
