package org.localsend.miuix.manager

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.localsend.miuix.model.TransferStatus
import org.localsend.miuix.service.ForegroundServiceFailure
import org.localsend.miuix.service.ForegroundServiceFailureReason
import org.localsend.miuix.service.TransferServiceFailureBus

class ForegroundServiceFailureTest {
    @Test
    fun lifecycleFailureIsDeliveredAndOnlyActiveSessionsAreCanceled() =
        runBlocking {
            val failures = TransferServiceFailureBus()
            val event = ForegroundServiceFailure(ForegroundServiceFailureReason.DataSyncTimeout)
            failures.publish(event)

            assertEquals(event, withTimeout(1_000L) { failures.events.first() })

            val statuses =
                linkedMapOf(
                    "incoming" to TransferStatus.WaitingApproval,
                    "outgoing" to TransferStatus.InProgress,
                    "finished" to TransferStatus.Completed,
                    "failed" to TransferStatus.Failed,
                    "already-canceled" to TransferStatus.Canceled,
                )
            val registry = SessionLifecycleRegistry()
            statuses.forEach { (id, _) -> registry.register(id, workerActive = true) }

            val canceledIds = ForegroundServiceFailurePolicy.sessionIdsToCancel(statuses)
            assertEquals(2, ForegroundServiceFailurePolicy.activeSessionCount(statuses))
            canceledIds.forEach { id ->
                registry.requestCancellation(id)
                statuses[id] = registry.acceptStatus(id, TransferStatus.InProgress)!!
            }

            assertEquals(listOf("incoming", "outgoing"), canceledIds)
            assertEquals(0, ForegroundServiceFailurePolicy.activeSessionCount(statuses))
            assertEquals(emptyList<String>(), ForegroundServiceFailurePolicy.sessionIdsToCancel(statuses))
            assertEquals(TransferStatus.Canceled, statuses["incoming"])
            assertEquals(TransferStatus.Canceled, statuses["outgoing"])
            assertEquals(TransferStatus.Completed, statuses["finished"])
            assertEquals(TransferStatus.Failed, statuses["failed"])
            assertEquals(TransferStatus.Canceled, statuses["already-canceled"])
        }

    @Test
    fun foregroundStartFailuresAreBufferedBeforeCollection() =
        runBlocking {
            val failures = TransferServiceFailureBus()
            val startFailure = ForegroundServiceFailure(ForegroundServiceFailureReason.ForegroundStartFailed)
            val rejection = ForegroundServiceFailure(ForegroundServiceFailureReason.StartRequestRejected)
            failures.publish(startFailure)
            failures.publish(rejection)

            assertEquals(startFailure, withTimeout(1_000L) { failures.events.first() })
            assertEquals(rejection, withTimeout(1_000L) { failures.events.first() })
        }
}
