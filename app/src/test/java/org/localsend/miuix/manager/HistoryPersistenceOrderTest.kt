package org.localsend.miuix.manager

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryPersistenceOrderTest {
    @Test
    fun newerSnapshotWinsWhenOlderWriteFinishesLater() =
        runBlocking {
            val order = HistoryPersistenceOrder<List<String>>()
            val persisted = mutableListOf<String>()
            val olderRevision = order.request()
            val oldWriteStarted = CompletableDeferred<Unit>()
            val releaseOldWrite = CompletableDeferred<Unit>()

            val olderWrite =
                async {
                    order.writeIfLatest(olderRevision) {
                        oldWriteStarted.complete(Unit)
                        releaseOldWrite.await()
                        persisted += "old"
                    }
                }
            oldWriteStarted.await()

            val newerRevision = order.request()
            val newerWrite =
                async {
                    order.writeIfLatest(newerRevision) {
                        persisted += "new"
                    }
                }

            releaseOldWrite.complete(Unit)
            assertTrue(olderWrite.await())
            assertTrue(newerWrite.await())
            assertEquals(listOf("old", "new"), persisted)
        }

    @Test
    fun staleSnapshotDoesNotWriteWhenItStartsAfterNewerSnapshot() =
        runBlocking {
            val order = HistoryPersistenceOrder<List<String>>()
            val persisted = mutableListOf<String>()
            val olderRevision = order.request()
            val newerRevision = order.request()

            assertTrue(order.writeIfLatest(newerRevision) { persisted += "new" })
            assertFalse(order.writeIfLatest(olderRevision) { persisted += "old" })
            assertEquals(listOf("new"), persisted)
        }

    @Test
    fun stateMutationPersistsOnlyAfterSuccessfulCompareAndSet() {
        val order = HistoryPersistenceOrder<List<String>>()
        val state = MutableStateFlow(listOf("initial"))
        var transformCalls = 0
        val persisted = mutableListOf<List<String>>()

        order.updateState(
            state = state,
            transform = { current ->
                transformCalls += 1
                if (transformCalls == 1) state.value = listOf("concurrent")
                current + "updated"
            },
            persist = { persisted += it },
        )

        assertEquals(2, transformCalls)
        assertEquals(listOf("concurrent", "updated"), state.value)
        assertEquals(listOf(listOf("concurrent", "updated")), persisted)
    }

    @Test
    fun addsBeforeStartupLoadPreserveDiskHistoryAndPersistOnlyTheMergedSnapshot() =
        runBlocking {
            val order = HistoryPersistenceOrder<List<String>>()
            val state = MutableStateFlow(emptyList<String>())
            order.beginLoad()
            val loadStarted = CompletableDeferred<Unit>()
            val finishLoad = CompletableDeferred<List<String>>()
            val persisted = mutableListOf<List<String>>()
            val load =
                async {
                    loadStarted.complete(Unit)
                    val loaded = finishLoad.await()
                    order.completeLoad(
                        loaded = loaded,
                        apply = { state.value = it },
                        persist = { persisted += it },
                    )
                }
            loadStarted.await()

            order.updateState(state, { listOf("newer") + it }, {
                persisted += it
                order.request()
            })
            order.updateState(state, { listOf("newest") + it }, {
                persisted += it
                order.request()
            })
            val snapshotsBeforeLoad = persisted.toList()
            finishLoad.complete(listOf("old"))

            load.await()
            assertEquals(emptyList<List<String>>(), snapshotsBeforeLoad)
            assertEquals(listOf("newest", "newer", "old"), state.value)
            assertEquals(listOf(listOf("newest", "newer", "old")), persisted)
        }

    @Test
    fun startupReplaysClearAndPostClearDeleteAgainstTheDiskSnapshot() =
        runBlocking {
            val order = HistoryPersistenceOrder<List<String>>()
            val state = MutableStateFlow(emptyList<String>())
            order.beginLoad()
            val loadStarted = CompletableDeferred<Unit>()
            val finishLoad = CompletableDeferred<List<String>>()
            val persisted = mutableListOf<List<String>>()
            val load =
                async {
                    loadStarted.complete(Unit)
                    val loaded = finishLoad.await()
                    order.completeLoad(
                        loaded = loaded,
                        apply = { state.value = it },
                        persist = { persisted += it },
                    )
                }
            loadStarted.await()

            val persist: (List<String>) -> Unit = {
                persisted += it
                order.request()
            }
            order.updateState(state, { listOf("before-clear") + it }, persist)
            order.updateState(state, { emptyList() }, persist)
            order.updateState(state, { listOf("keep", "discard") + it }, persist)
            order.updateState(state, { it.filterNot { item -> item == "discard" } }, persist)
            finishLoad.complete(listOf("old"))

            load.await()
            assertEquals(listOf("keep"), state.value)
            assertEquals(listOf(listOf("keep")), persisted)
        }

    @Test
    fun startupDeleteIsAppliedToTheDiskSnapshot() =
        runBlocking {
            val order = HistoryPersistenceOrder<List<String>>()
            val state = MutableStateFlow(emptyList<String>())
            val persisted = mutableListOf<List<String>>()
            order.beginLoad()

            order.updateState(state, { it.filterNot { item -> item == "delete" } }) { persisted += it }
            order.completeLoad(
                loaded = listOf("keep", "delete"),
                apply = { state.value = it },
                persist = { persisted += it },
            )

            assertEquals(listOf("keep"), state.value)
            assertEquals(listOf(listOf("keep")), persisted)
        }
}
