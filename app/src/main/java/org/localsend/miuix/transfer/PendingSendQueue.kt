package org.localsend.miuix.transfer

import org.localsend.miuix.model.FileItem
import org.localsend.miuix.model.TransferStatus

internal fun pendingFilesAfterSend(
    pendingFiles: List<FileItem>,
    sentFiles: List<FileItem>,
): List<FileItem> {
    val completedIds =
        sentFiles
            .asSequence()
            .filter { it.status == TransferStatus.Completed }
            .map { it.id }
            .toHashSet()
    if (completedIds.isEmpty()) return pendingFiles
    return pendingFiles.filterNot { it.id in completedIds }
}
