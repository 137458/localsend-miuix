package org.localsend.miuix.manager

import org.localsend.miuix.model.TransferStatus

internal object ForegroundServiceFailurePolicy {
    fun activeSessionCount(statuses: Map<String, TransferStatus>): Int = statuses.values.count(::isActive)

    fun sessionIdsToCancel(statuses: Map<String, TransferStatus>): List<String> =
        statuses
            .filterValues(::isActive)
            .keys
            .toList()

    private fun isActive(status: TransferStatus): Boolean = status == TransferStatus.WaitingApproval || status == TransferStatus.InProgress
}
