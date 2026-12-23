package org.localsend.miuix

import org.junit.Assert.assertEquals
import org.junit.Test
import org.localsend.miuix.model.FileItem
import org.localsend.miuix.model.TransferStatus
import org.localsend.miuix.transfer.pendingFilesAfterSend

class PendingSendQueueTest {
    @Test
    fun removesCompletedFilesAndKeepsFailedAndNewFiles() {
        val completed = FileItem(id = "completed", name = "sent.txt", status = TransferStatus.Completed)
        val failed = FileItem(id = "failed", name = "retry.txt", status = TransferStatus.Failed)
        val newlyAdded = FileItem(id = "new", name = "new.txt")

        val pending =
            pendingFilesAfterSend(
                pendingFiles = listOf(completed, failed, newlyAdded),
                sentFiles = listOf(completed, failed),
            )

        assertEquals(listOf(failed, newlyAdded), pending)
    }

    @Test
    fun canceledSessionRemovesCompletedFilesAndKeepsCanceledFiles() {
        val completed = FileItem(id = "completed", name = "sent.txt", status = TransferStatus.Completed)
        val canceled = FileItem(id = "canceled", name = "cancelled.txt", status = TransferStatus.Canceled)
        val pending = listOf(completed, canceled)

        assertEquals(listOf(canceled), pendingFilesAfterSend(pending, listOf(completed, canceled)))
    }
}
