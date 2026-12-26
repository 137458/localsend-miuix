package org.localsend.miuix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.localsend.miuix.network.DeferredStagingStore
import org.localsend.miuix.network.DeferredTempNames
import org.localsend.miuix.network.DeferredWrite
import org.localsend.miuix.network.SweepNode
import org.localsend.miuix.network.TempFileSweeper
import org.localsend.miuix.network.commitStagedCopy
import org.localsend.miuix.network.deleteOwnedUri
import java.io.File
import java.nio.file.Files

/** 覆盖临时文件命名、残留清理边界与 SAF 复制回退。 */
class DeferredTempFilesTest {
    private class FakeNode(
        override val name: String?,
        override val isDirectory: Boolean,
    ) : SweepNode {
        val kids = mutableListOf<FakeNode>()
        var deleted = false

        override fun children(): List<SweepNode> = kids

        override fun delete(): Boolean {
            deleted = true
            return true
        }

        fun file(name: String): FakeNode = FakeNode(name, isDirectory = false).also { kids.add(it) }

        fun dir(name: String): FakeNode = FakeNode(name, isDirectory = true).also { kids.add(it) }
    }

    @Test
    fun generatedTempNameIsRecognized() {
        val name = DeferredTempNames.of()

        assertTrue(DeferredTempNames.isTempFile(name))
        assertTrue("临时名仅包含本地标记和 UUID，不依赖远端名称", name.matches(Regex("\\.localsend-miuix-tmp-[0-9a-f-]{36}")))
        assertFalse("不同上传使用独立暂存文件名", name == DeferredTempNames.of())
    }

    @Test
    fun foreignNamesAreNotTreatedAsOwnTempFiles() {
        // 用户文件、其他应用的 .part、标记后不是完整本地 token 的，全部不能当作残留
        assertFalse(DeferredTempNames.isTempFile("movie.mp4"))
        assertFalse(DeferredTempNames.isTempFile("movie.mp4.part-3f7a9b21"))
        assertFalse(DeferredTempNames.isTempFile("movie.mp4.localsend-miuix-tmp-abc"))
        assertFalse(DeferredTempNames.isTempFile("movie.mp4.localsend-miuix-tmp-12345678.bak"))
        assertFalse(DeferredTempNames.isTempFile(".localsend-miuix-tmp-12345678"))
        assertFalse(DeferredTempNames.isTempFile("report.localsend-miuix-tmp-12345678"))
        assertFalse(DeferredTempNames.isTempFile("report.localsend-miuix-tmp-12345678-1234-4234-9234-123456789abc"))
        assertFalse(DeferredTempNames.isTempFile(null))
    }

    @Test
    fun privateStagingSweepDoesNotTouchRemoteFinalNameInUserTree() {
        val cacheDirectory = Files.createTempDirectory("localsend-cache-test").toFile()
        val userTree = Files.createTempDirectory("localsend-user-tree-test").toFile()
        try {
            val store = DeferredStagingStore(cacheDirectory)
            val remoteFinal = File(userTree, ".localsend-miuix-tmp-12345678-1234-4234-9234-123456789abc")
            assertTrue(remoteFinal.createNewFile())
            assertTrue("清理边界不能只依赖文件名格式", DeferredTempNames.isTempFile(remoteFinal.name))
            assertTrue(store.directory.mkdirs())
            assertTrue(File(store.directory, DeferredTempNames.of()).createNewFile())

            assertEquals(1, store.sweep())

            assertTrue("SAF 用户目录中的同名最终文件不属于缓存清理范围", remoteFinal.exists())
            assertFalse("回滚同样不能删除私有缓存以外的文件", store.delete(remoteFinal))
            assertTrue(remoteFinal.exists())
        } finally {
            cacheDirectory.deleteRecursively()
            userTree.deleteRecursively()
        }
    }

    @Test
    fun startupSweepDoesNotDeleteStagingFilesCreatedBeforeServerRestart() {
        val localDirectory = Files.createTempDirectory("localsend-startup-sweep-test").toFile()
        try {
            val store = DeferredStagingStore(localDirectory)
            val orphanedFromPreviousProcess = File(store.directory, DeferredTempNames.of())
            assertTrue(store.directory.mkdirs())
            assertTrue(orphanedFromPreviousProcess.createNewFile())

            assertEquals(1, store.sweep())
            assertFalse(orphanedFromPreviousProcess.exists())

            val stagedForAcceptedCommit = store.create()

            assertEquals(0, store.sweep())
            assertTrue("再次启动服务不能删除仍在执行的 checksum commit 源文件", stagedForAcceptedCommit.exists())
        } finally {
            localDirectory.deleteRecursively()
        }
    }

    @Test
    fun delayedDiscardDoesNotDeleteRetryStagingFile() {
        val localDirectory = Files.createTempDirectory("localsend-staging-attempt-test").toFile()
        try {
            val store = DeferredStagingStore(localDirectory)
            val firstStaging = store.create().apply { writeText("original") }
            val firstWrite = DeferredWrite(firstStaging, commitOwned = { _, _ -> false }, deleteOwned = store::delete)
            val retryStaging = store.create().apply { writeText("retry") }

            firstWrite.discard()

            assertFalse(firstStaging.exists())
            assertEquals("retry", retryStaging.readText())
        } finally {
            localDirectory.deleteRecursively()
        }
    }

    @Test
    fun failedDeferredWriteRetainsOwnershipOfPartialDestinationForCleanupRetry() {
        val directory = Files.createTempDirectory("localsend-partial-copy-test").toFile()
        try {
            val staging = File(directory, "staging").apply { writeText("source") }
            val partial = File(directory, "partial")
            val preexisting = File(directory, "existing").apply { writeText("existing") }
            var partialDeletionAttempts = 0
            val write =
                DeferredWrite(
                    ownedUri = staging,
                    commitOwned = { _, recordFinal ->
                        partial.writeText("incomplete")
                        recordFinal(partial)
                        false
                    },
                    deleteOwned = { file ->
                        if (file == partial) partialDeletionAttempts++
                        (file != partial || partialDeletionAttempts > 1) && file.delete()
                    },
                )

            assertFalse(write.commit())
            assertEquals(1, partialDeletionAttempts)
            assertTrue(partial.exists())
            assertTrue(staging.exists())
            write.discard()

            assertEquals(2, partialDeletionAttempts)
            assertFalse(partial.exists())
            assertFalse(staging.exists())
            assertEquals("existing", preexisting.readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun discardCannotRemoveACommittedDestination() {
        val directory = Files.createTempDirectory("localsend-committed-copy-test").toFile()
        try {
            val staging = File(directory, "staging").apply { writeText("complete") }
            val destination = File(directory, "destination")
            val write =
                DeferredWrite(
                    ownedUri = staging,
                    commitOwned = { source, recordFinal ->
                        val created = source.copyTo(destination)
                        recordFinal(created)
                        source.delete()
                    },
                    deleteOwned = File::delete,
                )

            assertTrue(write.commit())
            write.discard()

            assertEquals("complete", destination.readText())
            assertFalse(staging.exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun sweepPreservesUploadedFilenameThatContainsOldShortMarker() {
        val root = FakeNode("/", isDirectory = true)
        val uploaded = root.file("report.localsend-miuix-tmp-12345678")

        assertEquals(0, TempFileSweeper().sweep(root))

        assertFalse("普通上传文件不能被当作本地残留清理", uploaded.deleted)
    }

    @Test
    fun sweepDeletesOnlyOwnTempFilesWithinScope() {
        val root = FakeNode("/", isDirectory = true)
        root.file("holiday.jpg")
        root.file("holiday.jpg.part-3f7a9b21")
        val own = root.file(DeferredTempNames.of())
        root.dir("sub").file(DeferredTempNames.of())

        assertEquals(2, TempFileSweeper().sweep(root))

        assertTrue(own.deleted)
        assertFalse("用户文件绝不能被清理逻辑删除", root.kids.first { it.name == "holiday.jpg" }.deleted)
        assertFalse(root.kids.first { it.name == "holiday.jpg.part-3f7a9b21" }.deleted)
        assertFalse("目录本身永不删除", root.kids.first { it.name == "sub" }.deleted)
    }

    @Test
    fun sweepStopsAtDepthLimit() {
        val root = FakeNode("/", isDirectory = true)
        var cursor = root
        repeat(4) { level ->
            cursor = cursor.dir("level$level")
        }
        // 超过深度上限的目录不再下钻，其中的文件本轮不扫描
        cursor.file(DeferredTempNames.of())

        assertEquals(0, TempFileSweeper(maxDepth = 4).sweep(root))
    }

    @Test
    fun sweepStopsAtEntryLimit() {
        val root = FakeNode("/", isDirectory = true)
        root.file(DeferredTempNames.of())
        val second = root.file(DeferredTempNames.of())

        assertEquals(1, TempFileSweeper(maxEntries = 1).sweep(root))

        assertFalse("超出条目上限的文件本轮不处理", second.deleted)
    }

    @Test
    fun successfulStagedCopyDeletesTempAfterCommit() {
        var copied = 0
        var tempDeleted = 0

        val committed =
            commitStagedCopy(
                copyToFinal = {
                    copied++
                    true
                },
                deleteStaged = { tempDeleted++ },
            )

        assertTrue(committed)
        assertEquals(1, copied)
        assertEquals("复制成功后删除临时文件", 1, tempDeleted)
    }

    @Test
    fun failedStagedCopyRetainsTempForRollback() {
        var copied = 0
        var tempDeleted = 0

        val committed =
            commitStagedCopy(
                copyToFinal = {
                    copied++
                    false
                },
                deleteStaged = { tempDeleted++ },
            )

        assertFalse(committed)
        assertEquals(1, copied)
        assertEquals("失败后保留暂存件，交给拥有 URI 的回滚路径删除", 0, tempDeleted)
    }

    @Test
    fun deletionPlanUsesOwnedUriAndNeverLogicalNameMatch() {
        val ownedUri = "content://tree/created-by-this-transfer"
        val sameNameExistingUri = "content://tree/preexisting-file-with-same-name"
        val deleted = mutableListOf<String>()

        val deletedOwned =
            deleteOwnedUri(ownedUri) { uri ->
                deleted += uri
                true
            }

        assertTrue(deletedOwned)
        assertEquals(listOf(ownedUri), deleted)
        assertFalse(sameNameExistingUri in deleted)
        assertFalse(
            deleteOwnedUri<String>(null) { uri ->
                deleted += uri
                true
            },
        )
    }

    @Test
    fun throwingCopyIsTreatedAsFailure() {
        var tempDeleted = 0
        val committed =
            commitStagedCopy(
                copyToFinal = { throw java.io.IOException("provider failure") },
                deleteStaged = { tempDeleted++ },
            )

        assertFalse(committed)
        assertEquals("复制异常时保留暂存件，交给回滚清理", 0, tempDeleted)
    }
}
