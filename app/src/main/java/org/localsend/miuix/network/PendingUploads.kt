package org.localsend.miuix.network

import kotlinx.coroutines.suspendCancellableCoroutine
import org.localsend.miuix.core.ChecksumHeaders
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** 本次文件的确认状态；PENDING 表示临时文件仍在等待确认。 */
internal enum class CommitState {
    PENDING,
    COMMITTED,
    DISCARDED,
}

/** 接收端待确认文件表。所有文件操作均在索引锁之外执行。 */
internal class PendingUploads(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    internal data class Key(
        val sessionId: String,
        val fileId: String,
    )

    internal data class AttemptId(
        val value: String = UUID.randomUUID().toString(),
    )

    internal enum class Decision {
        COMMIT,
        REJECT,
    }

    internal class Entry(
        val sessionId: String,
        val fileId: String,
        val token: String,
        val deviceIp: String,
        val createdAt: Long,
        val attemptId: AttemptId = AttemptId(),
        private val commitAction: () -> Boolean,
        private val discardAction: () -> Unit,
    ) {
        fun commit(): Boolean = commitAction()

        fun discard() = discardAction()
    }

    /** 确认结果：state 为空表示未命中/越权；DISCARDED 表示文件已丢弃或转正失败。 */
    internal class CommitResult(
        val state: CommitState?,
        val entry: Entry?,
    )

    internal sealed interface ReserveResult {
        data class Reserved(
            val reservation: DecisionReservation,
        ) : ReserveResult

        data class Resolved(
            val state: CommitState,
        ) : ReserveResult

        data object Conflict : ReserveResult

        data object Missing : ReserveResult
    }

    internal data class DecisionOwner(
        val ownerIp: String,
        val attemptId: AttemptId,
    )

    internal class DecisionReservation internal constructor(
        val key: Key,
        val attemptId: AttemptId,
        internal val slot: Slot,
        internal val executor: Boolean,
    )

    internal class Slot internal constructor(
        val attemptId: AttemptId,
        val decision: Decision,
        val entry: Entry,
        val completion: CompletableFuture<CommitResult> = CompletableFuture(),
    )

    private class Resolution(
        val token: String,
        val attemptId: AttemptId,
        val state: CommitState,
        val deviceIp: String,
        val at: Long,
    )

    private val lock = Any()
    private val entries = HashMap<Key, Entry>()
    private val resolutions = HashMap<Key, Resolution>()
    private val inFlight = HashMap<Key, Slot>()

    /** 登记新上传尝试；已预留决策的同一文件不会被新条目替换。 */
    fun register(entry: Entry): Boolean {
        val key = Key(entry.sessionId, entry.fileId)
        var previous: Entry? = null
        val registered =
            synchronized(lock) {
                if (key in inFlight) {
                    false
                } else {
                    previous = entries.put(key, entry)
                    resolutions.remove(key)
                    true
                }
            }
        if (!registered) runCatching { entry.discard() }
        previous?.let { runCatching { it.discard() } }
        return registered
    }

    fun currentAttemptId(
        sessionId: String,
        fileId: String,
        token: String,
    ): AttemptId? =
        synchronized(lock) {
            val key = Key(sessionId, fileId)
            entries[key]?.let { return@synchronized if (it.token == token) it.attemptId else null }
            resolutions[key]?.let { if (it.token == token) it.attemptId else null }
        }

    fun reserveCommit(
        sessionId: String,
        fileId: String,
        token: String,
        expectedAttemptId: AttemptId,
        allowNewDecision: Boolean = true,
    ): ReserveResult = reserve(sessionId, fileId, token, expectedAttemptId, Decision.COMMIT, allowNewDecision)

    fun reserveReject(
        sessionId: String,
        fileId: String,
        token: String,
        expectedAttemptId: AttemptId,
        allowNewDecision: Boolean = true,
    ): ReserveResult = reserve(sessionId, fileId, token, expectedAttemptId, Decision.REJECT, allowNewDecision)

    private fun reserve(
        sessionId: String,
        fileId: String,
        token: String,
        attemptId: AttemptId,
        decision: Decision,
        allowNewDecision: Boolean,
    ): ReserveResult {
        var expiredEntry: Entry? = null
        val result =
            synchronized(lock) {
                val key = Key(sessionId, fileId)
                val active = inFlight[key]
                if (active != null) {
                    return@synchronized if (active.entry.token == token && active.attemptId == attemptId && active.decision == decision) {
                        ReserveResult.Reserved(DecisionReservation(key, attemptId, active, executor = false))
                    } else if (active.entry.token == token && active.attemptId == attemptId) {
                        ReserveResult.Conflict
                    } else {
                        ReserveResult.Missing
                    }
                }
                val resolution = resolutions[key]
                if (resolution != null) {
                    if (resolution.token != token || resolution.attemptId != attemptId) return@synchronized ReserveResult.Missing
                    if (isResolutionRetained(resolution, clock())) return@synchronized ReserveResult.Resolved(resolution.state)
                    resolutions.remove(key)
                }
                val entry = entries[key] ?: return@synchronized ReserveResult.Missing
                if (entry.token != token || entry.attemptId != attemptId) return@synchronized ReserveResult.Missing
                val now = clock()
                if (isPendingExpired(entry, now)) {
                    entries.remove(key)
                    resolutions[key] = Resolution(entry.token, entry.attemptId, CommitState.DISCARDED, entry.deviceIp, now)
                    expiredEntry = entry
                    return@synchronized ReserveResult.Resolved(CommitState.DISCARDED)
                }
                if (!allowNewDecision) return@synchronized ReserveResult.Missing
                val slot = Slot(attemptId, decision, entry)
                inFlight[key] = slot
                ReserveResult.Reserved(DecisionReservation(key, attemptId, slot, executor = true))
            }
        expiredEntry?.let { runCatching { it.discard() } }
        return result
    }

    /** 只允许 reservation 的唯一执行者调用文件回调；重复同向请求等待相同结果。 */
    fun execute(reservation: DecisionReservation): CommitResult {
        val slot = reservation.slot
        if (!reservation.executor) return slot.completion.join()

        var state = CommitState.DISCARDED
        try {
            state =
                if (slot.decision == Decision.COMMIT) {
                    val committed = runCatching { slot.entry.commit() }.getOrDefault(false)
                    if (!committed) runCatching { slot.entry.discard() }
                    if (committed) CommitState.COMMITTED else CommitState.DISCARDED
                } else {
                    runCatching { slot.entry.discard() }
                    CommitState.DISCARDED
                }
        } finally {
            val result = CommitResult(state, slot.entry)
            val resolvedAt = runCatching(clock).getOrElse { System.currentTimeMillis() }
            try {
                synchronized(lock) {
                    if (inFlight[reservation.key] === slot) {
                        if (entries[reservation.key]?.attemptId == slot.attemptId) entries.remove(reservation.key)
                        resolutions[reservation.key] =
                            Resolution(slot.entry.token, slot.attemptId, state, slot.entry.deviceIp, resolvedAt)
                        inFlight.remove(reservation.key)
                    }
                }
            } finally {
                synchronized(lock) {
                    inFlight.remove(reservation.key, slot)
                    slot.completion.complete(result)
                }
            }
        }
        return slot.completion.join()
    }

    suspend fun await(reservation: DecisionReservation): CommitResult {
        if (reservation.executor) return execute(reservation)
        return suspendCancellableCoroutine { continuation ->
            val deliveryStarted = AtomicBoolean(false)
            continuation.invokeOnCancellation { deliveryStarted.compareAndSet(false, true) }
            reservation.slot.completion.whenComplete { result, error ->
                if (deliveryStarted.compareAndSet(false, true)) {
                    if (error == null) {
                        continuation.resume(result)
                    } else {
                        val cause = (error as? CompletionException)?.cause ?: error
                        continuation.resumeWithException(cause)
                    }
                }
            }
        }
    }

    fun resolvedState(
        sessionId: String,
        fileId: String,
        token: String,
        attemptId: AttemptId,
    ): CommitState? =
        synchronized(lock) {
            val resolution = resolutions[Key(sessionId, fileId)] ?: return@synchronized null
            if (resolution.token == token && resolution.attemptId == attemptId && isResolutionRetained(resolution, clock())) {
                resolution.state
            } else {
                null
            }
        }

    /** 兼容状态查询与协议测试。 */
    fun commit(
        sessionId: String,
        fileId: String,
        token: String,
    ): CommitResult {
        val attemptId = currentAttemptId(sessionId, fileId, token) ?: return resolvedResult(sessionId, fileId, token)
        return when (val result = reserveCommit(sessionId, fileId, token, attemptId)) {
            is ReserveResult.Reserved -> execute(result.reservation)
            is ReserveResult.Resolved -> CommitResult(result.state, null)
            ReserveResult.Conflict, ReserveResult.Missing -> resolvedResult(sessionId, fileId, token)
        }
    }

    fun reject(
        sessionId: String,
        fileId: String,
        token: String,
    ): CommitState? {
        val attemptId = currentAttemptId(sessionId, fileId, token) ?: return state(sessionId, fileId, token)
        return when (val result = reserveReject(sessionId, fileId, token, attemptId)) {
            is ReserveResult.Reserved -> execute(result.reservation).state
            is ReserveResult.Resolved -> result.state
            ReserveResult.Conflict, ReserveResult.Missing -> resolvedState(sessionId, fileId, token, attemptId)
        }
    }

    private fun resolvedResult(
        sessionId: String,
        fileId: String,
        token: String,
    ): CommitResult =
        synchronized(lock) {
            val resolution = resolutions[Key(sessionId, fileId)]
            if (resolution?.token == token && isResolutionRetained(resolution, clock())) {
                CommitResult(resolution.state, null)
            } else {
                CommitResult(null, null)
            }
        }

    fun state(
        sessionId: String,
        fileId: String,
        token: String,
    ): CommitState? {
        var expiredEntry: Entry? = null
        val result =
            synchronized(lock) {
                val key = Key(sessionId, fileId)
                val entry = entries[key]
                if (entry != null) {
                    if (entry.token != token) {
                        return@synchronized null
                    }
                    val now = clock()
                    if (key !in inFlight && isPendingExpired(entry, now)) {
                        entries.remove(key)
                        resolutions[key] = Resolution(entry.token, entry.attemptId, CommitState.DISCARDED, entry.deviceIp, now)
                        expiredEntry = entry
                        return@synchronized CommitState.DISCARDED
                    }
                    return@synchronized CommitState.PENDING
                }
                resolutions[key]?.let { if (it.token == token && isResolutionRetained(it, clock())) it.state else null }
            }
        expiredEntry?.let { runCatching { it.discard() } }
        return result
    }

    fun decisionOwner(
        sessionId: String,
        fileId: String,
        token: String,
    ): DecisionOwner? =
        synchronized(lock) {
            val key = Key(sessionId, fileId)
            val active = inFlight[key]
            if (active?.entry?.token == token) return@synchronized DecisionOwner(active.entry.deviceIp, active.attemptId)
            resolutions[key]?.let {
                if (it.token == token && isResolutionRetained(it, clock())) return@synchronized DecisionOwner(it.deviceIp, it.attemptId)
            }
            null
        }

    fun ownerIp(
        sessionId: String,
        fileId: String,
        token: String,
    ): String? =
        synchronized(lock) {
            val key = Key(sessionId, fileId)
            entries[key]?.let { return@synchronized if (it.token == token) it.deviceIp else null }
            resolutions[key]?.let { if (it.token == token && isResolutionRetained(it, clock())) it.deviceIp else null }
        }

    fun hasPendingSession(sessionId: String): Boolean = synchronized(lock) { entries.values.any { it.sessionId == sessionId } }

    fun inFlightFileIds(sessionId: String): Set<String> =
        synchronized(lock) {
            inFlight.keys.filter { it.sessionId == sessionId }.mapTo(mutableSetOf()) { it.fileId }
        }

    /** 仅删除指定上传尝试；有确认决策在途时由该决策拥有文件生命周期。 */
    fun discardForFile(
        sessionId: String,
        fileId: String,
        expectedAttemptId: AttemptId? = null,
    ): Boolean {
        val key = Key(sessionId, fileId)
        val entry =
            synchronized(lock) {
                if (key in inFlight) return@synchronized null
                val existing = entries[key] ?: return@synchronized null
                if (expectedAttemptId != null && existing.attemptId != expectedAttemptId) return@synchronized null
                entries.remove(key)
                resolutions.remove(key)
                existing
            } ?: return false
        runCatching { entry.discard() }
        return true
    }

    fun discardSession(
        sessionId: String,
        excludedFileIds: Set<String> = emptySet(),
    ): Int {
        val removed =
            synchronized(lock) {
                val matching = entries.values.filter { it.sessionId == sessionId && it.fileId !in excludedFileIds && Key(sessionId, it.fileId) !in inFlight }
                matching.forEach {
                    val key = Key(it.sessionId, it.fileId)
                    entries.remove(key)
                    resolutions[key] = Resolution(it.token, it.attemptId, CommitState.DISCARDED, it.deviceIp, clock())
                }
                matching
            }
        removed.forEach { runCatching { it.discard() } }
        return removed.size
    }

    fun discardExpired(
        ttlMs: Long = ChecksumHeaders.PENDING_TTL_MS,
        resolutionTtlMs: Long = ChecksumHeaders.RESOLUTION_TTL_MS,
    ): List<Entry> {
        val now = clock()
        val cutoff = now - ttlMs
        val resolutionCutoff = now - resolutionTtlMs
        val expired =
            synchronized(lock) {
                resolutions.entries.removeAll { it.value.at <= resolutionCutoff }
                val matching = entries.values.filter { it.createdAt <= cutoff && Key(it.sessionId, it.fileId) !in inFlight }
                matching.forEach {
                    val key = Key(it.sessionId, it.fileId)
                    entries.remove(key)
                    resolutions[key] = Resolution(it.token, it.attemptId, CommitState.DISCARDED, it.deviceIp, now)
                }
                matching
            }
        expired.forEach { runCatching { it.discard() } }
        return expired
    }

    private fun isPendingExpired(
        entry: Entry,
        now: Long,
    ): Boolean = now - entry.createdAt >= ChecksumHeaders.PENDING_TTL_MS

    private fun isResolutionRetained(
        resolution: Resolution,
        now: Long,
    ): Boolean = now - resolution.at < ChecksumHeaders.RESOLUTION_TTL_MS

    fun discardAll(excluded: Set<Key> = emptySet()): List<Entry> {
        val all =
            synchronized(lock) {
                val matching = entries.filterKeys { it !in excluded && it !in inFlight }.values.toList()
                matching.forEach { entries.remove(Key(it.sessionId, it.fileId)) }
                if (excluded.isEmpty() && inFlight.isEmpty()) resolutions.clear()
                matching
            }
        all.forEach { runCatching { it.discard() } }
        return all
    }
}
