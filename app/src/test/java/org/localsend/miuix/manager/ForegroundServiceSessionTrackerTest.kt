package org.localsend.miuix.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundServiceSessionTrackerTest {
    @Test
    fun retriesRejectedStartAtBoundedBackoffIntervals() {
        val tracker = ForegroundServiceSessionTracker()

        assertEquals(1, tracker.nextAction(activeCount = 1, nowMs = 0L))
        assertFalse(tracker.shouldCancelOnStartRejection())
        assertNull(tracker.nextAction(activeCount = 1, nowMs = 499L))
        assertEquals(1, tracker.nextAction(activeCount = 1, nowMs = 500L))
        assertNull(tracker.nextAction(activeCount = 1, nowMs = 1_999L))
        assertEquals(1, tracker.nextAction(activeCount = 1, nowMs = 2_000L))
        assertTrue(tracker.shouldCancelOnStartRejection())
        assertNull(tracker.retryDelayUntilNextAttempt(nowMs = 10_000L))
        assertNull(tracker.nextAction(activeCount = 1, nowMs = 10_000L))
    }

    @Test
    fun activeCountChangeResetsRetryBudgetAndSuccessStopsRetries() {
        val tracker = ForegroundServiceSessionTracker()

        assertEquals(1, tracker.nextAction(activeCount = 1, nowMs = 0L))
        assertNull(tracker.nextAction(activeCount = 1, nowMs = 100L))
        assertEquals(2, tracker.nextAction(activeCount = 2, nowMs = 100L))
        tracker.markStartAccepted(2)
        assertFalse(tracker.shouldCancelOnStartRejection())
        assertNull(tracker.nextAction(activeCount = 2, nowMs = 10_000L))
        assertEquals(0, tracker.nextAction(activeCount = 0, nowMs = 10_001L))
        assertEquals(1, tracker.nextAction(activeCount = 1, nowMs = 10_002L))
    }

    @Test
    fun rejectedNotificationRefreshDoesNotCancelProtectedSessions() {
        val tracker = ForegroundServiceSessionTracker()

        tracker.nextAction(activeCount = 1, nowMs = 0L)
        tracker.markStartAccepted(1)
        tracker.nextAction(activeCount = 2, nowMs = 100L)
        tracker.nextAction(activeCount = 2, nowMs = 600L)
        tracker.nextAction(activeCount = 2, nowMs = 2_100L)

        assertFalse(tracker.shouldCancelOnStartRejection())
    }
}
