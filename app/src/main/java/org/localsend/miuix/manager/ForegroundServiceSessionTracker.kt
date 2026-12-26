package org.localsend.miuix.manager

class ForegroundServiceSessionTracker {
    private val retryDelaysMs = listOf(500L, 1_500L)
    private var lastAcceptedCount = 0
    private var lastObservedCount = 0
    private var startAttempts = 0
    private var lastAttemptAtMs: Long? = null

    fun nextAction(
        activeCount: Int,
        nowMs: Long,
    ): Int? {
        if (activeCount <= 0) {
            val shouldStop = lastObservedCount > 0 || lastAcceptedCount > 0
            reset()
            return if (shouldStop) 0 else null
        }
        if (activeCount != lastObservedCount) {
            lastObservedCount = activeCount
            startAttempts = 0
            lastAttemptAtMs = null
        }
        if (activeCount == lastAcceptedCount || startAttempts >= MAX_START_ATTEMPTS) return null
        if (retryDelayUntilNextAttempt(nowMs)?.let { it > 0L } == true) return null

        startAttempts += 1
        lastAttemptAtMs = nowMs
        return activeCount
    }

    fun retryDelayUntilNextAttempt(nowMs: Long): Long? {
        if (lastObservedCount <= 0 || lastObservedCount == lastAcceptedCount || startAttempts >= MAX_START_ATTEMPTS) return null
        val retryDelay = retryDelaysMs.getOrNull(startAttempts - 1) ?: return 0L
        val lastAttempt = lastAttemptAtMs ?: return 0L
        return (retryDelay - (nowMs - lastAttempt).coerceAtLeast(0L)).coerceAtLeast(0L)
    }

    fun markStartAccepted(activeCount: Int) {
        if (activeCount > 0 && activeCount == lastObservedCount) lastAcceptedCount = activeCount
    }

    fun shouldCancelOnStartRejection(): Boolean = lastAcceptedCount <= 0 && startAttempts >= MAX_START_ATTEMPTS

    fun reset() {
        lastAcceptedCount = 0
        lastObservedCount = 0
        startAttempts = 0
        lastAttemptAtMs = null
    }

    private companion object {
        const val MAX_START_ATTEMPTS = 3
    }
}
