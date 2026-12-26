package org.localsend.miuix

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.localsend.miuix.core.ChecksumHeaders
import org.localsend.miuix.network.CommitState
import org.localsend.miuix.network.PendingUploads
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** 覆盖接收端“先落临时文件、校验通过才转正”的决策表，包括幂等、状态查询、越权与超时清理。 */
class PendingUploadsTest {
    private class Probe {
        var commits = 0
        var discards = 0
    }

    private fun entry(
        probe: Probe,
        sessionId: String = "session-1",
        fileId: String = "file-1",
        token: String = "token-1",
        deviceIp: String = "192.168.1.10",
        createdAt: Long = 0L,
        commitResult: Boolean = true,
    ) = PendingUploads.Entry(
        sessionId = sessionId,
        fileId = fileId,
        token = token,
        deviceIp = deviceIp,
        createdAt = createdAt,
        commitAction = {
            probe.commits++
            commitResult
        },
        discardAction = { probe.discards++ },
    )

    private fun reservation(result: PendingUploads.ReserveResult): PendingUploads.DecisionReservation = (result as? PendingUploads.ReserveResult.Reserved)?.reservation ?: error("Expected a reserved decision")

    @Test
    fun commitKeepsFileAndConsumesEntry() {
        val probe = Probe()
        val uploads = PendingUploads { 100L }
        uploads.register(entry(probe))

        val result = uploads.commit("session-1", "file-1", "token-1")

        assertEquals(CommitState.COMMITTED, result.state)
        assertEquals("校验通过时只转正，不删除", 1, probe.commits)
        assertEquals(0, probe.discards)
    }

    @Test
    fun repeatedCommitReturnsSameSuccessWithoutTouchingFileAgain() {
        val probe = Probe()
        val uploads = PendingUploads { 100L }
        uploads.register(entry(probe))

        val first = uploads.commit("session-1", "file-1", "token-1")
        val second = uploads.commit("session-1", "file-1", "token-1")

        assertEquals(CommitState.COMMITTED, first.state)
        assertEquals("确认接口必须幂等：重复 commit 返回同样的成功结果", CommitState.COMMITTED, second.state)
        assertNull("幂等重放不再携带条目", second.entry)
        assertEquals("幂等重放不会再次操作文件", 1, probe.commits)
        assertEquals(0, probe.discards)
    }

    @Test
    fun failedCommitDiscardsTemporaryFile() {
        val probe = Probe()
        val uploads = PendingUploads { 100L }
        uploads.register(entry(probe, commitResult = false))

        val result = uploads.commit("session-1", "file-1", "token-1")

        assertEquals(CommitState.DISCARDED, result.state)
        assertEquals("转正动作确实执行过，只是失败", 1, probe.commits)
        assertEquals("转正失败必须回滚，不留半成品", 1, probe.discards)
    }

    @Test
    fun rejectDiscardsTemporaryFile() {
        val probe = Probe()
        val uploads = PendingUploads { 100L }
        uploads.register(entry(probe))

        assertEquals(CommitState.DISCARDED, uploads.reject("session-1", "file-1", "token-1"))

        assertEquals(0, probe.commits)
        assertEquals("摘要不一致必须删除临时文件", 1, probe.discards)
    }

    @Test
    fun rejectAfterCommitCannotDeleteFinalFile() {
        val probe = Probe()
        val uploads = PendingUploads { 100L }
        uploads.register(entry(probe))
        assertEquals(CommitState.COMMITTED, uploads.commit("session-1", "file-1", "token-1").state)

        val rejected = uploads.reject("session-1", "file-1", "token-1")

        assertEquals("已转正的文件不能被后续丢弃请求删除", CommitState.COMMITTED, rejected)
        assertEquals("丢弃动作不得执行", 0, probe.discards)
    }

    @Test
    fun statusReportsPendingThenFinalState() {
        val probe = Probe()
        val uploads = PendingUploads { 100L }
        uploads.register(entry(probe))

        assertEquals(CommitState.PENDING, uploads.state("session-1", "file-1", "token-1"))
        uploads.commit("session-1", "file-1", "token-1")
        assertEquals(CommitState.COMMITTED, uploads.state("session-1", "file-1", "token-1"))
        assertNull("伪造 token 不得查询结果", uploads.state("session-1", "file-1", "forged"))
        assertNull(uploads.state("session-1", "other-file", "token-1"))
    }

    @Test
    fun pendingSessionProtectionEndsWhenItsEntryExpires() {
        var now = 1_000L
        val uploads = PendingUploads { now }
        uploads.register(entry(Probe(), createdAt = now))

        assertTrue(uploads.hasPendingSession("session-1"))
        assertFalse(uploads.hasPendingSession("session-2"))

        now += 1_000L
        uploads.discardExpired(ttlMs = 1_000L)

        assertFalse("过期条目不应继续阻止 stale 会话清理", uploads.hasPendingSession("session-1"))
    }

    @Test
    fun concurrentSameDecisionSharesOneFileOperationAndOppositeDecisionConflicts() {
        val callbackEntered = CountDownLatch(1)
        val releaseCallback = CountDownLatch(1)
        val probe = Probe()
        val uploads = PendingUploads { 100L }
        val entry =
            PendingUploads.Entry(
                sessionId = "session-1",
                fileId = "file-1",
                token = "token-1",
                deviceIp = "192.168.1.10",
                createdAt = 0L,
                commitAction = {
                    probe.commits++
                    callbackEntered.countDown()
                    check(releaseCallback.await(5, TimeUnit.SECONDS))
                    true
                },
                discardAction = { probe.discards++ },
            )
        uploads.register(entry)
        val firstReservation = reservation(uploads.reserveCommit("session-1", "file-1", "token-1", entry.attemptId))
        val firstResult = AtomicReference<PendingUploads.CommitResult?>()
        val executor = Thread { firstResult.set(uploads.execute(firstReservation)) }
        executor.start()
        assertTrue("commit callback did not start", callbackEntered.await(2, TimeUnit.SECONDS))

        val duplicate = reservation(uploads.reserveCommit("session-1", "file-1", "token-1", entry.attemptId))
        assertFalse("only one request may execute the file operation", duplicate.executor)
        assertEquals(
            "opposite decision conflicts with the reserved commit",
            PendingUploads.ReserveResult.Conflict,
            uploads.reserveReject("session-1", "file-1", "token-1", entry.attemptId),
        )
        assertEquals(1, probe.commits)

        releaseCallback.countDown()
        executor.join(2_000L)
        assertFalse("commit executor did not finish", executor.isAlive)
        assertEquals(CommitState.COMMITTED, firstResult.get()?.state)
        assertEquals(CommitState.COMMITTED, runBlocking { uploads.await(duplicate).state })
        assertEquals("duplicate requests share the first result", 1, probe.commits)
        assertEquals(0, probe.discards)
    }

    @Test
    fun cancellationAndExpiryDoNotWaitForReservedCommitOrDeleteItsFile() {
        var now = 1_000L
        val callbackEntered = CountDownLatch(1)
        val releaseCallback = CountDownLatch(1)
        val probe = Probe()
        val uploads = PendingUploads { now }
        val entry =
            PendingUploads.Entry(
                sessionId = "session-1",
                fileId = "file-1",
                token = "token-1",
                deviceIp = "192.168.1.10",
                createdAt = now,
                commitAction = {
                    callbackEntered.countDown()
                    check(releaseCallback.await(5, TimeUnit.SECONDS))
                    probe.commits++
                    true
                },
                discardAction = { probe.discards++ },
            )
        uploads.register(entry)
        val reservation = reservation(uploads.reserveCommit("session-1", "file-1", "token-1", entry.attemptId))
        val executor = Thread { uploads.execute(reservation) }
        executor.start()
        assertTrue("commit callback did not start", callbackEntered.await(2, TimeUnit.SECONDS))

        now += ChecksumHeaders.PENDING_TTL_MS
        assertEquals("cancel skips a file whose decision already linearized", 0, uploads.discardSession("session-1"))
        assertTrue("stop skips a file whose decision already linearized", uploads.discardAll().isEmpty())
        assertTrue("expiry skips a file whose decision already linearized", uploads.discardExpired().isEmpty())
        assertTrue("reserved file remains visible while commit is running", uploads.inFlightFileIds("session-1").contains("file-1"))
        assertEquals(0, probe.discards)

        releaseCallback.countDown()
        executor.join(2_000L)
        assertFalse("commit executor did not finish", executor.isAlive)
        assertEquals(CommitState.COMMITTED, uploads.resolvedState("session-1", "file-1", "token-1", entry.attemptId))
        assertEquals(1, probe.commits)
        assertEquals(0, probe.discards)
    }

    @Test
    fun cleanupForOldAttemptCannotRemoveNewRetryEntry() {
        val probe = Probe()
        val uploads = PendingUploads { 100L }
        val oldEntry = entry(probe)
        uploads.register(oldEntry)
        val newEntry = entry(probe, createdAt = 1L)
        uploads.register(newEntry)

        assertFalse(uploads.discardForFile("session-1", "file-1", oldEntry.attemptId))
        assertEquals(CommitState.PENDING, uploads.state("session-1", "file-1", "token-1"))
        assertEquals(CommitState.COMMITTED, uploads.commit("session-1", "file-1", "token-1").state)
        assertEquals(1, probe.commits)
    }

    @Test
    fun unrelatedEntryCanRegisterWhileAnotherEntryIsBeingDiscarded() {
        val enteredCallback = CountDownLatch(1)
        val releaseCallback = CountDownLatch(1)
        val otherRegistered = CountDownLatch(1)
        val otherState = AtomicReference<CommitState?>(null)
        val now = ChecksumHeaders.PENDING_TTL_MS
        val uploads = PendingUploads { now }
        val oldEntry =
            PendingUploads.Entry(
                sessionId = "session-1",
                fileId = "file-1",
                token = "token-1",
                deviceIp = "192.168.1.10",
                createdAt = 0L,
                commitAction = { true },
                discardAction = {
                    enteredCallback.countDown()
                    check(releaseCallback.await(5, TimeUnit.SECONDS))
                },
            )
        uploads.register(oldEntry)

        val expiration =
            Thread {
                uploads.discardExpired()
            }
        val registration =
            Thread {
                uploads.register(entry(Probe(), sessionId = "session-2", fileId = "file-2", createdAt = now))
                otherState.set(uploads.state("session-2", "file-2", "token-1"))
                otherRegistered.countDown()
            }
        expiration.start()

        try {
            assertTrue("expiration callback did not start", enteredCallback.await(2, TimeUnit.SECONDS))
            registration.start()
            assertTrue("unrelated file registration was blocked", otherRegistered.await(2, TimeUnit.SECONDS))
            assertEquals(CommitState.PENDING, otherState.get())
        } finally {
            releaseCallback.countDown()
            expiration.join(2_000L)
            registration.join(2_000L)
        }
        assertFalse("expiration worker did not finish", expiration.isAlive)
        assertFalse("registration worker did not finish", registration.isAlive)
    }

    @Test
    fun statusReportsDiscardedAfterReject() {
        val probe = Probe()
        val uploads = PendingUploads { 100L }
        uploads.register(entry(probe))
        uploads.reject("session-1", "file-1", "token-1")

        assertEquals(CommitState.DISCARDED, uploads.state("session-1", "file-1", "token-1"))
    }

    @Test
    fun wrongTokenCannotTouchPendingFile() {
        val probe = Probe()
        val uploads = PendingUploads { 100L }
        uploads.register(entry(probe))

        // 伪造的 token / 其他会话的 fileId 均不得命中，既不转正也不删除
        assertNull(uploads.commit("session-1", "file-1", "forged").state)
        assertNull(uploads.reject("session-1", "file-1", "forged"))
        assertNull(uploads.commit("session-1", "other-file", "token-1").state)

        assertEquals(0, probe.commits)
        assertEquals(0, probe.discards)
        // 条目未被破坏，合法请求仍可正常处理
        assertEquals(CommitState.COMMITTED, uploads.commit("session-1", "file-1", "token-1").state)
        assertEquals(1, probe.commits)
    }

    @Test
    fun ownerIpIsOnlyVisibleWithMatchingToken() {
        val probe = Probe()
        val uploads = PendingUploads { 100L }
        uploads.register(entry(probe, deviceIp = "192.168.1.10"))

        assertEquals("192.168.1.10", uploads.ownerIp("session-1", "file-1", "token-1"))
        assertNull("越权 token 不得查到归属 IP", uploads.ownerIp("session-1", "file-1", "forged"))
        uploads.commit("session-1", "file-1", "token-1")
        assertEquals("会话结束后仍可凭原 token 校验来源", "192.168.1.10", uploads.ownerIp("session-1", "file-1", "token-1"))
    }

    @Test
    fun expiredPendingIsDiscardedWithoutConfirmation() {
        val probe = Probe()
        var now = 1_000L
        val uploads = PendingUploads { now }
        uploads.register(entry(probe, createdAt = now))

        now += ChecksumHeaders.PENDING_TTL_MS - 1
        assertEquals(0, uploads.discardExpired().size)
        assertEquals(CommitState.PENDING, uploads.state("session-1", "file-1", "token-1"))

        now += 1
        val expired = uploads.discardExpired()
        assertEquals(1, expired.size)
        assertEquals("超时未确认必须自动丢弃", 1, probe.discards)
        assertEquals(0, probe.commits)
        assertEquals("超时后状态可查询为已丢弃", CommitState.DISCARDED, uploads.state("session-1", "file-1", "token-1"))
        assertEquals(0, uploads.discardExpired().size)
    }

    @Test
    fun expiredUploadCannotBeCommittedBeforeTheSweep() {
        val probe = Probe()
        var now = 1_000L
        val uploads = PendingUploads { now }
        uploads.register(entry(probe, createdAt = now))

        now += 59_999L
        assertEquals(CommitState.PENDING, uploads.state("session-1", "file-1", "token-1"))

        now += 1L
        val attemptId = checkNotNull(uploads.currentAttemptId("session-1", "file-1", "token-1"))
        assertEquals(
            PendingUploads.ReserveResult.Resolved(CommitState.DISCARDED),
            uploads.reserveCommit("session-1", "file-1", "token-1", attemptId, allowNewDecision = false),
        )
        assertEquals(0, probe.commits)
        assertEquals(1, probe.discards)
        assertEquals(CommitState.DISCARDED, uploads.commit("session-1", "file-1", "token-1").state)
        assertTrue(uploads.discardExpired().isEmpty())
    }

    @Test
    fun statusQueryExpiresPendingUploadBeforeBackgroundSweep() {
        val probe = Probe()
        var now = 1_000L
        val uploads = PendingUploads { now }
        uploads.register(entry(probe, createdAt = now))

        now += ChecksumHeaders.PENDING_TTL_MS

        assertEquals(CommitState.DISCARDED, uploads.state("session-1", "file-1", "token-1"))
        assertEquals(0, probe.commits)
        assertEquals("状态查询到期时应在锁外回收暂存文件", 1, probe.discards)
        assertTrue(uploads.hasPendingSession("session-1").not())
    }

    @Test
    fun terminalReplayReturnsSavedDecisionAndCannotStartANewDecision() {
        val probe = Probe()
        val uploads = PendingUploads { 100L }
        val entry = entry(probe)
        uploads.register(entry)

        val first = reservation(uploads.reserveCommit("session-1", "file-1", "token-1", entry.attemptId))
        assertEquals(CommitState.COMMITTED, uploads.execute(first).state)

        assertEquals(
            PendingUploads.ReserveResult.Resolved(CommitState.COMMITTED),
            uploads.reserveCommit("session-1", "file-1", "token-1", entry.attemptId, allowNewDecision = false),
        )
        assertEquals(
            "a completed commit is replayed even when the caller asked for reject",
            PendingUploads.ReserveResult.Resolved(CommitState.COMMITTED),
            uploads.reserveReject("session-1", "file-1", "token-1", entry.attemptId, allowNewDecision = false),
        )
        assertEquals(1, probe.commits)
        assertEquals(0, probe.discards)
    }

    @Test
    fun terminalRequestCannotReserveAnUnresolvedPendingEntry() {
        val probe = Probe()
        val uploads = PendingUploads { 100L }
        val entry = entry(probe)
        uploads.register(entry)

        assertEquals(
            PendingUploads.ReserveResult.Missing,
            uploads.reserveCommit("session-1", "file-1", "token-1", entry.attemptId, allowNewDecision = false),
        )
        assertEquals(0, probe.commits)
        assertEquals(0, probe.discards)
        assertEquals(CommitState.PENDING, uploads.state("session-1", "file-1", "token-1"))
        assertNull("terminal session cannot authorize a new decision from an unreserved upload", uploads.decisionOwner("session-1", "file-1", "token-1"))
    }

    @Test
    fun failedDecisionCompletesDuplicateReservationWithDiscardedState() {
        val probe = Probe()
        val uploads = PendingUploads { 100L }
        val entry =
            PendingUploads.Entry(
                sessionId = "session-1",
                fileId = "file-1",
                token = "token-1",
                deviceIp = "192.168.1.10",
                createdAt = 0L,
                commitAction = { throw IllegalStateException("storage failure") },
                discardAction = { probe.discards++ },
            )
        uploads.register(entry)

        val first = reservation(uploads.reserveCommit("session-1", "file-1", "token-1", entry.attemptId))
        val duplicate = reservation(uploads.reserveCommit("session-1", "file-1", "token-1", entry.attemptId))

        assertEquals(CommitState.DISCARDED, uploads.execute(first).state)
        assertEquals(CommitState.DISCARDED, runBlocking { uploads.await(duplicate).state })
        assertEquals(1, probe.discards)
    }

    @Test
    fun cancellingDuplicateWaitDoesNotCancelAcceptedDecision() =
        runBlocking {
            val callbackEntered = CountDownLatch(1)
            val releaseCallback = CountDownLatch(1)
            val uploads = PendingUploads { 100L }
            val entry =
                PendingUploads.Entry(
                    sessionId = "session-1",
                    fileId = "file-1",
                    token = "token-1",
                    deviceIp = "192.168.1.10",
                    createdAt = 0L,
                    commitAction = {
                        callbackEntered.countDown()
                        check(releaseCallback.await(5, TimeUnit.SECONDS))
                        true
                    },
                    discardAction = {},
                )
            uploads.register(entry)
            val first = reservation(uploads.reserveCommit("session-1", "file-1", "token-1", entry.attemptId))
            val executor = Thread { uploads.execute(first) }
            executor.start()
            assertTrue("commit callback did not start", callbackEntered.await(2, TimeUnit.SECONDS))
            val duplicate = reservation(uploads.reserveCommit("session-1", "file-1", "token-1", entry.attemptId))

            var timedOut = false
            try {
                withTimeout(25L) { uploads.await(duplicate) }
            } catch (_: TimeoutCancellationException) {
                timedOut = true
            }
            assertTrue("duplicate waiter should remain cancellable", timedOut)

            releaseCallback.countDown()
            executor.join(2_000L)
            assertFalse("accepted decision was cancelled with its duplicate waiter", executor.isAlive)
            assertEquals(CommitState.COMMITTED, uploads.state("session-1", "file-1", "token-1"))
        }

    @Test
    fun resolutionIsOnlyReadableDuringItsRetentionWindowBeforeTheSweep() {
        val probe = Probe()
        var now = 1_000L
        val uploads = PendingUploads { now }
        uploads.register(entry(probe, createdAt = now))
        assertEquals(CommitState.COMMITTED, uploads.commit("session-1", "file-1", "token-1").state)

        now += 299_999L
        assertEquals(CommitState.COMMITTED, uploads.state("session-1", "file-1", "token-1"))
        now += 1L
        assertNull(uploads.state("session-1", "file-1", "token-1"))
        assertNull(uploads.commit("session-1", "file-1", "token-1").state)
        assertEquals(1, probe.commits)
    }

    @Test
    fun resolutionIsPrunedAfterItsTtl() {
        var now = 1_000L
        val uploads = PendingUploads { now }
        uploads.register(entry(Probe()))
        uploads.commit("session-1", "file-1", "token-1")
        assertEquals(CommitState.COMMITTED, uploads.state("session-1", "file-1", "token-1"))

        now += ChecksumHeaders.RESOLUTION_TTL_MS
        uploads.discardExpired()
        assertNull("过期墓碑必须清理，避免内存无界增长", uploads.state("session-1", "file-1", "token-1"))
    }

    @Test
    fun reRegisterDiscardsPreviousTemporaryFile() {
        val probe = Probe()
        val uploads = PendingUploads { 100L }
        uploads.register(entry(probe))
        // 上传重试会覆盖同一条目，旧临时文件必须先删除
        uploads.register(entry(probe))

        assertEquals(1, probe.discards)
        assertEquals(0, probe.commits)
    }

    @Test
    fun discardSessionOnlyAffectsThatSession() {
        val probe = Probe()
        val uploads = PendingUploads { 100L }
        uploads.register(entry(probe, sessionId = "session-1", fileId = "file-1"))
        uploads.register(entry(probe, sessionId = "session-2", fileId = "file-2"))

        assertEquals(1, uploads.discardSession("session-1"))
        assertEquals(1, probe.discards)

        // 其他会话的待确认文件不受影响
        assertEquals(CommitState.COMMITTED, uploads.commit("session-2", "file-2", "token-1").state)
    }

    @Test
    fun discardAllClearsPendingFiles() {
        val probe = Probe()
        val uploads = PendingUploads { 100L }
        uploads.register(entry(probe, sessionId = "session-1", fileId = "file-1"))
        uploads.register(entry(probe, sessionId = "session-2", fileId = "file-2"))

        val all = uploads.discardAll()

        assertEquals(2, all.size)
        assertEquals(2, probe.discards)
        assertNull(uploads.state("session-1", "file-1", "token-1"))
        assertNull(uploads.state("session-2", "file-2", "token-1"))
    }
}
