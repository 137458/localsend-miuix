package org.localsend.miuix

import android.content.ContextWrapper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.localsend.miuix.core.AppJson
import org.localsend.miuix.core.LocalSendRoutes
import org.localsend.miuix.model.Device
import org.localsend.miuix.model.DeviceDto
import org.localsend.miuix.model.FileDto
import org.localsend.miuix.model.FileItem
import org.localsend.miuix.model.PrepareUploadRequestDto
import org.localsend.miuix.model.PrepareUploadResponseDto
import org.localsend.miuix.model.SaveTarget
import org.localsend.miuix.model.ShareSession
import org.localsend.miuix.model.TransferSession
import org.localsend.miuix.model.TransferStatus
import org.localsend.miuix.network.IncomingDecision
import org.localsend.miuix.network.LocalSendServer
import org.localsend.miuix.network.PendingUploads
import org.localsend.miuix.network.ReceiveConcurrencyGuard
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.net.URLEncoder
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class ReceiveConcurrencyGuardTest {
    @Test
    fun prepareReservationAllowsOnlyOneConcurrentRequest() {
        val guard = ReceiveConcurrencyGuard()
        val workers = 8
        val ready = CountDownLatch(workers)
        val start = CountDownLatch(1)
        val results = Collections.synchronizedList(mutableListOf<Boolean>())
        val executor = Executors.newFixedThreadPool(workers)

        try {
            repeat(workers) {
                executor.submit {
                    ready.countDown()
                    start.await()
                    results.add(guard.tryReservePrepare { false })
                }
            }
            assertTrue(ready.await(2, TimeUnit.SECONDS))
            start.countDown()
            executor.shutdown()
            assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS))

            assertEquals(1, results.count { it })
            assertFalse(guard.tryReservePrepare { false })
            guard.releasePrepare()
            assertTrue(guard.tryReservePrepare { false })
        } finally {
            executor.shutdownNow()
            guard.releasePrepare()
        }
    }

    @Test
    fun uploadReservationIsPerSessionAndFileAndCanBeRetriedAfterRelease() {
        val guard = ReceiveConcurrencyGuard()

        assertTrue(guard.tryAcquireUpload("session-1", "file-1"))
        assertFalse(guard.tryAcquireUpload("session-1", "file-1"))
        assertTrue(guard.tryAcquireUpload("session-1", "file-2"))
        assertTrue(guard.tryAcquireUpload("session-2", "file-1"))

        guard.releaseUpload("session-1", "file-1")
        assertTrue(guard.tryAcquireUpload("session-1", "file-1"))
    }

    @Test
    fun prepareReservationRejectsAnExistingSession() {
        val guard = ReceiveConcurrencyGuard()

        assertFalse(guard.tryReservePrepare { true })
        assertTrue(guard.tryReservePrepare { false })
    }

    @Test
    fun staleCleanerPreservesAnApprovalThatIsStillInFlight() {
        val guard = ReceiveConcurrencyGuard()
        guard.markApprovalInFlight("session-approval")

        assertFalse(
            guard.shouldRemoveAsStale(
                sessionId = "session-approval",
                lastActiveTimeMs = 0L,
                endTimeMs = null,
                nowMs = 30_001L,
            ),
        )
    }

    @Test
    fun staleCleanerPreservesAnySessionWithActiveWork() {
        val guard = ReceiveConcurrencyGuard()
        assertTrue(guard.beginWork("session-upload"))

        assertFalse(
            guard.shouldRemoveAsStale(
                sessionId = "session-upload",
                lastActiveTimeMs = 0L,
                endTimeMs = null,
                nowMs = 30_001L,
            ),
        )
    }

    @Test
    fun terminalSessionRejectsLateWorkAndNotifiesOnlyAfterLastWorkerFinishes() {
        val guard = ReceiveConcurrencyGuard()
        assertTrue(guard.beginWork("session-terminal"))
        assertTrue(guard.beginWork("session-terminal"))

        assertFalse("A terminal session with active work waits for its workers", guard.markTerminal("session-terminal"))
        assertFalse("Terminal sessions must reject late requests", guard.beginWork("session-terminal"))
        assertFalse(guard.finishWork("session-terminal"))
        assertTrue("The last worker owns the terminal callback", guard.finishWork("session-terminal"))
        guard.finishTerminal("session-terminal")
    }

    @Test
    fun terminalSessionWithNoWorkersRejectsWorkUntilTerminalCallbackFinishes() {
        val guard = ReceiveConcurrencyGuard()

        assertTrue(guard.markTerminal("session-canceled"))
        assertFalse("A request admitted before cancellation must not revive the session", guard.beginWork("session-canceled"))
        guard.finishTerminal("session-canceled")
        assertFalse("A session that was removed must still fail its caller's active-session check", guard.beginWork("session-canceled") { false })
    }

    @Test
    fun canceledApprovalCannotBeAppliedEvenIfSessionStillExists() {
        val guard = ReceiveConcurrencyGuard()

        assertFalse("Canceled approval must not issue upload tokens", guard.canApplyApprovalResult(sessionIsActive = true, sessionIsCanceled = true))
        assertFalse(guard.canApplyApprovalResult(sessionIsActive = false, sessionIsCanceled = false))
        assertTrue(guard.canApplyApprovalResult(sessionIsActive = true, sessionIsCanceled = false))
    }

    @Test
    fun uploadIsRejectedIfFileCompletedBeforeItAcquiresTheReservation() {
        val guard = ReceiveConcurrencyGuard()
        assertTrue(guard.tryAcquireUpload("session", "file"))
        guard.releaseUpload("session", "file")

        assertFalse("Completed file must not be written again", guard.tryAcquireUpload("session", "file") { false })
        assertTrue("A rejected attempt must not retain upload reservation", guard.tryAcquireUpload("session", "file") { true })
    }

    @Test
    fun uploadCanceledDuringPublicationIsDiscardedAndNotCompleted() {
        val guard = ReceiveConcurrencyGuard()
        var active = true
        var saved = true
        var completed = false

        val accepted =
            guard.completeUpload(
                isCurrent = { active },
                publish = { active = false },
                complete = { completed = true },
                discard = { saved = false },
            )

        assertFalse("Cancellation must win before completion", accepted)
        assertFalse("Canceled upload must not leave behind its file", saved)
        assertFalse("Canceled upload must not become completed", completed)
    }

    @Test
    fun lateAcceptedApprovalDoesNotIssueTokensAfterCancellation() {
        val guard = ReceiveConcurrencyGuard()
        val approvalWaiting = CountDownLatch(1)
        val resumeApproval = CountDownLatch(1)
        val canceled = AtomicBoolean(false)
        val executor = Executors.newSingleThreadExecutor()

        try {
            val response =
                executor.submit<Boolean> {
                    approvalWaiting.countDown()
                    resumeApproval.await()
                    guard.canApplyApprovalResult(sessionIsActive = true, sessionIsCanceled = canceled.get())
                }
            assertTrue(approvalWaiting.await(2, TimeUnit.SECONDS))
            canceled.set(true)
            resumeApproval.countDown()

            assertFalse("Late approval must not resurrect a canceled session or issue tokens", response.get(2, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }
    }
}

class LocalSendServerLifecycleTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun stoppingAnAcceptedIdleReceivePublishesCancellationAndFinishesItsWorker() {
        val updates = Collections.synchronizedList(mutableListOf<TransferSession>())
        val finished = Collections.synchronizedList(mutableListOf<String>())
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server =
            createServer(
                serverScope = serverScope,
                onSessionUpdated = { updates.add(it.createSnapshot()) },
                onSessionWorkFinished = { finished.add(it) },
            )

        try {
            server.start()
            val response = prepareUpload(server.getBoundPort())
            assertEquals(200, response.first)
            val sessionId = AppJson.default.decodeFromString<PrepareUploadResponseDto>(response.second).sessionId
            assertEquals(TransferStatus.InProgress, updates.last().status)

            server.stop()

            assertEquals(TransferStatus.Canceled, updates.last().status)
            assertEquals(listOf(TransferStatus.Canceled), updates.last().files.map { it.status })
            assertEquals(listOf(sessionId), finished.toList())
            assertFalse(server.isRunning())
            assertEquals(0, server.getBoundPort())
        } finally {
            server.stop()
            serverScope.cancel()
        }
    }

    @Test
    fun stoppingAnApprovalInFlightPublishesCancellationAndFinishesItsWorker() {
        val approvalEntered = CountDownLatch(1)
        val approval = CompletableDeferred<IncomingDecision>()
        val updates = Collections.synchronizedList(mutableListOf<TransferSession>())
        val finished = Collections.synchronizedList(mutableListOf<String>())
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val executor = Executors.newSingleThreadExecutor()
        val server =
            createServer(
                serverScope = serverScope,
                isQuickSave = { false },
                onIncomingRequest = {
                    approvalEntered.countDown()
                    approval.await()
                },
                onSessionUpdated = { updates.add(it.createSnapshot()) },
                onSessionWorkFinished = { finished.add(it) },
            )

        try {
            server.start()
            val request = executor.submit<Pair<Int, String>> { prepareUpload(server.getBoundPort()) }
            assertTrue(approvalEntered.await(3, TimeUnit.SECONDS))
            val sessionId = updates.last().sessionId

            server.stop()
            approval.complete(IncomingDecision.AcceptAll)
            runCatching { request.get(3, TimeUnit.SECONDS) }

            assertEquals(TransferStatus.Canceled, updates.last().status)
            assertEquals(listOf(TransferStatus.Canceled), updates.last().files.map { it.status })
            assertEquals(listOf(sessionId), finished.toList())
        } finally {
            approval.complete(IncomingDecision.Rejected)
            server.stop()
            serverScope.cancel()
            executor.shutdownNow()
        }
    }

    @Test
    fun checksumCommitBeforeUploadDoesNotFailOrReleaseTheReceiveSession() {
        val updates = Collections.synchronizedList(mutableListOf<TransferSession>())
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = createServer(serverScope = serverScope, onSessionUpdated = { updates.add(it.createSnapshot()) })

        try {
            server.start()
            val response = prepareUpload(server.getBoundPort())
            assertEquals(200, response.first)
            val prepared = AppJson.default.decodeFromString<PrepareUploadResponseDto>(response.second)
            val token = prepared.files.getValue("file")

            assertEquals(404, checksumCommit(server.getBoundPort(), prepared.sessionId, token))
            assertEquals(TransferStatus.InProgress, updates.last().status)
            assertEquals(
                TransferStatus.WaitingApproval,
                updates
                    .last()
                    .files
                    .single()
                    .status,
            )
            assertEquals(409, prepareUpload(server.getBoundPort()).first)
        } finally {
            server.stop()
            serverScope.cancel()
        }
    }

    @Test
    fun slowChecksumCommitDoesNotBlockCancellation() {
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val pendingUploads = PendingUploads()
        val commitEntered = CountDownLatch(1)
        val releaseCommit = CountDownLatch(1)
        val updates = Collections.synchronizedList(mutableListOf<TransferSession>())
        val server =
            createServer(
                serverScope = serverScope,
                pendingUploads = pendingUploads,
                onSessionUpdated = { updates.add(it.createSnapshot()) },
            )
        val executor = Executors.newFixedThreadPool(2)
        var cancelTask: java.util.concurrent.Future<*>? = null

        try {
            server.start()
            val (prepareStatus, prepareBody) = prepareUpload(server.getBoundPort())
            assertEquals(200, prepareStatus)
            val prepared = AppJson.default.decodeFromString<PrepareUploadResponseDto>(prepareBody)
            val token = prepared.files.getValue("file")
            pendingUploads.register(
                PendingUploads.Entry(
                    sessionId = prepared.sessionId,
                    fileId = "file",
                    token = token,
                    deviceIp = "127.0.0.1",
                    createdAt = System.currentTimeMillis(),
                    commitAction = {
                        commitEntered.countDown()
                        if (!releaseCommit.await(5, TimeUnit.SECONDS)) error("Timed out waiting to release commit")
                        true
                    },
                    discardAction = {},
                ),
            )

            val commit = executor.submit<Int> { checksumCommit(server.getBoundPort(), prepared.sessionId, token) }
            assertTrue(commitEntered.await(2, TimeUnit.SECONDS))

            val cancelStarted = CountDownLatch(1)
            val cancelReturned = CountDownLatch(1)
            cancelTask =
                executor.submit {
                    cancelStarted.countDown()
                    server.cancelIncomingSession(prepared.sessionId)
                    cancelReturned.countDown()
                }
            assertTrue(cancelStarted.await(2, TimeUnit.SECONDS))
            assertTrue("Cancel must not wait for SAF commit I/O", cancelReturned.await(500, TimeUnit.MILLISECONDS))
            assertEquals(200 to "pending", checksumStatus(server.getBoundPort(), prepared.sessionId, token))
            releaseCommit.countDown()
            assertEquals(200, commit.get(3, TimeUnit.SECONDS))
            assertEquals(200 to "committed", checksumStatus(server.getBoundPort(), prepared.sessionId, token))
            assertEquals(200, checksumCommit(server.getBoundPort(), prepared.sessionId, token))
            val settled = updates.last()
            assertEquals(TransferStatus.Canceled, settled.status)
            assertEquals(TransferStatus.Completed, settled.files.single().status)
        } finally {
            releaseCommit.countDown()
            runCatching { cancelTask?.get(2, TimeUnit.SECONDS) }
            executor.shutdownNow()
            server.stop()
            serverScope.cancel()
        }
    }

    @Test
    fun sequentialChecksumCommitAfterTerminalSessionReplaysSavedResolution() {
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val pendingUploads = PendingUploads()
        val server = createServer(serverScope = serverScope, pendingUploads = pendingUploads)

        try {
            server.start()
            val (prepareStatus, prepareBody) = prepareUpload(server.getBoundPort())
            assertEquals(200, prepareStatus)
            val prepared = AppJson.default.decodeFromString<PrepareUploadResponseDto>(prepareBody)
            val token = prepared.files.getValue("file")
            pendingUploads.register(
                PendingUploads.Entry(
                    sessionId = prepared.sessionId,
                    fileId = "file",
                    token = token,
                    deviceIp = "127.0.0.1",
                    createdAt = System.currentTimeMillis(),
                    commitAction = { true },
                    discardAction = {},
                ),
            )

            assertEquals(200, checksumCommit(server.getBoundPort(), prepared.sessionId, token))
            assertEquals(200, checksumCommit(server.getBoundPort(), prepared.sessionId, token))
        } finally {
            server.stop()
            serverScope.cancel()
        }
    }

    @Test
    fun webShareRootDoesNotExposeSessionBeforePinAuthorization() {
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val sharedText = "private-share-content-93842"
        val share =
            ShareSession(
                sessionId = "private-share-session",
                files =
                    listOf(
                        FileItem(id = "private-text", name = "message", textContent = sharedText),
                        FileItem(id = "private-file", name = "private-name.txt", size = 1L, mimeType = "text/plain"),
                    ),
            )
        val requiredPin = AtomicReference("4821")
        val activeShare = AtomicReference(share)
        val server =
            createServer(
                serverScope = serverScope,
                getPin = requiredPin::get,
                getShares = { listOf(activeShare.get()) },
            )

        try {
            server.start()
            val unauthorized = getWebShareRoot(server.getBoundPort())

            assertEquals(401, unauthorized.status)
            assertEquals("no-store", unauthorized.cacheControl)
            assertEquals("no-referrer", unauthorized.referrerPolicy)
            assertFalse(unauthorized.body.contains(sharedText))
            assertFalse(unauthorized.body.contains("private-name.txt"))
            assertTrue(unauthorized.body.contains("type=\"password\""))

            val pinInQuery = getWebShareRoot(server.getBoundPort(), pin = "4821")
            assertEquals(401, pinInQuery.status)
            assertFalse(pinInQuery.body.contains(sharedText))

            val pinSubmission = postWebSharePin(server.getBoundPort(), "4821")
            assertEquals(303, pinSubmission.status)
            assertEquals("/", pinSubmission.location)
            assertTrue(pinSubmission.setCookie.startsWith("localsend_web_pin="))
            assertTrue(pinSubmission.setCookie.contains("HttpOnly"))
            assertTrue(pinSubmission.setCookie.contains("SameSite=Strict"))
            assertFalse(pinSubmission.location.contains("4821"))
            assertTrue(pinSubmission.setCookie.substringBefore(';').substringAfter('=') != "4821")
            assertFalse(pinSubmission.setCookie.contains("Secure"))

            val authorized = getWebShareRoot(server.getBoundPort(), cookie = pinSubmission.setCookie.substringBefore(';'))
            assertEquals(200, authorized.status)
            assertEquals("no-store", authorized.cacheControl)
            assertTrue(authorized.body.contains(sharedText))
            assertTrue(authorized.body.contains("private-name.txt"))

            val invalidPinSubmission = postWebSharePin(server.getBoundPort(), "wrong")
            assertEquals(401, invalidPinSubmission.status)
            assertEquals("", invalidPinSubmission.location)
            assertTrue(invalidPinSubmission.setCookie.isEmpty())
            assertFalse(invalidPinSubmission.body.contains(sharedText))

            val prepareDownload = postPrepareDownload(server.getBoundPort(), pinSubmission.setCookie.substringBefore(';'))
            assertEquals(200, prepareDownload)

            val protocolPinDownload = postPrepareDownload(server.getBoundPort(), queryPin = "4821")
            assertEquals(200, protocolPinDownload)

            val nextShare =
                ShareSession(
                    sessionId = "next-share-session",
                    files = listOf(FileItem(id = "next-text", name = "next-message", textContent = "next-share-content")),
                )
            activeShare.set(nextShare)
            val refreshedShare = getWebShareRoot(server.getBoundPort(), cookie = pinSubmission.setCookie.substringBefore(';'))
            assertEquals(200, refreshedShare.status)
            assertTrue(refreshedShare.body.contains("next-share-content"))
            assertFalse(refreshedShare.body.contains(sharedText))

            requiredPin.set("7390")
            val invalidatedAfterPinChange = getWebShareRoot(server.getBoundPort(), cookie = pinSubmission.setCookie.substringBefore(';'))
            assertEquals(401, invalidatedAfterPinChange.status)
            assertFalse(invalidatedAfterPinChange.body.contains("next-share-content"))
        } finally {
            server.stop()
            serverScope.cancel()
        }
    }

    @Test
    fun webShareWithoutPinKeepsRootOpenAndDoesNotIssueBrowserCookie() {
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val sharedText = "open-share-content"
        val server =
            createServer(
                serverScope = serverScope,
                getPin = { null },
                getShares = {
                    listOf(ShareSession(sessionId = "open-share-session", files = listOf(FileItem(id = "text", name = "message", textContent = sharedText))))
                },
            )

        try {
            server.start()

            val openRoot = getWebShareRoot(server.getBoundPort())
            assertEquals(200, openRoot.status)
            assertEquals("no-store", openRoot.cacheControl)
            assertTrue(openRoot.body.contains(sharedText))

            val pinSubmission = postWebSharePin(server.getBoundPort(), "unused")
            assertEquals(303, pinSubmission.status)
            assertEquals("/", pinSubmission.location)
            assertTrue(pinSubmission.setCookie.isEmpty())
        } finally {
            server.stop()
            serverScope.cancel()
        }
    }

    @Test
    fun stopWaitsForAnAlreadyStartingServerAndLeavesItStopped() {
        val startupEntered = CountDownLatch(1)
        val continueStartup = CountDownLatch(1)
        val stopEntered = CountDownLatch(1)
        val stopReturned = CountDownLatch(1)
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val executor = Executors.newFixedThreadPool(2)
        val server =
            createServer(
                serverScope = serverScope,
                getPort = {
                    startupEntered.countDown()
                    check(continueStartup.await(3, TimeUnit.SECONDS))
                    findFreeTcpPort()
                },
            )

        try {
            val startup = executor.submit { server.start() }
            assertTrue(startupEntered.await(3, TimeUnit.SECONDS))
            val shutdown =
                executor.submit {
                    stopEntered.countDown()
                    server.stop()
                    stopReturned.countDown()
                }
            assertTrue(stopEntered.await(3, TimeUnit.SECONDS))
            val stoppedBeforeStartupWasReleased = stopReturned.await(200, TimeUnit.MILLISECONDS)
            continueStartup.countDown()
            startup.get(3, TimeUnit.SECONDS)
            shutdown.get(3, TimeUnit.SECONDS)

            assertFalse("Stop must not finish while an earlier start can still bind a server", stoppedBeforeStartupWasReleased)
            assertFalse("An earlier start must not revive the stopped server", server.isRunning())
            assertEquals(0, server.getBoundPort())
        } finally {
            continueStartup.countDown()
            server.stop()
            serverScope.cancel()
            executor.shutdownNow()
        }
    }

    private fun createServer(
        serverScope: CoroutineScope,
        getPort: () -> Int = { findFreeTcpPort() },
        isQuickSave: () -> Boolean = { true },
        getPin: () -> String? = { null },
        getShares: () -> List<ShareSession> = { emptyList() },
        onIncomingRequest: suspend (TransferSession) -> IncomingDecision = { IncomingDecision.AcceptAll },
        onSessionUpdated: (TransferSession) -> Unit = {},
        onSessionWorkFinished: (String) -> Unit = {},
        pendingUploads: PendingUploads = PendingUploads(),
    ): LocalSendServer {
        val context =
            object : ContextWrapper(null) {
                override fun getFilesDir(): File = tempFolder.root

                override fun getCacheDir(): File = tempFolder.root

                override fun getApplicationContext(): android.content.Context = this
            }
        return LocalSendServer(
            context = context,
            scope = serverScope,
            getPort = getPort,
            getLocalDevice = { Device(alias = "Receiver", fingerprint = "receiver", ip = "127.0.0.1") },
            isQuickSave = isQuickSave,
            isQuickSaveFavoritesOnly = { false },
            isFavoriteDevice = { false },
            getSaveTarget = { SaveTarget.MediaStoreTarget },
            getPin = getPin,
            getUseHttps = { false },
            getShares = getShares,
            onDeviceDiscovered = {},
            onIncomingRequest = onIncomingRequest,
            onSessionUpdated = onSessionUpdated,
            onSessionWorkFinished = onSessionWorkFinished,
            pendingUploads = pendingUploads,
        )
    }

    private data class WebShareRootResponse(
        val status: Int,
        val body: String,
        val cacheControl: String?,
        val referrerPolicy: String?,
    )

    private fun getWebShareRoot(
        port: Int,
        pin: String? = null,
        cookie: String? = null,
    ): WebShareRootResponse {
        val url = "http://127.0.0.1:$port/" + pin?.let { "?pin=$it" }.orEmpty()
        val connection = URL(url).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = 3_000
            connection.readTimeout = 3_000
            cookie?.let { connection.setRequestProperty("Cookie", it) }
            val status = connection.responseCode
            val response = if (status < 400) connection.inputStream else connection.errorStream
            WebShareRootResponse(
                status = status,
                body = response?.bufferedReader()?.use { it.readText() }.orEmpty(),
                cacheControl = connection.getHeaderField("Cache-Control"),
                referrerPolicy = connection.getHeaderField("Referrer-Policy"),
            )
        } finally {
            connection.disconnect()
        }
    }

    private data class PinSubmissionResponse(
        val status: Int,
        val location: String,
        val setCookie: String,
        val body: String,
    )

    private fun postWebSharePin(
        port: Int,
        pin: String,
    ): PinSubmissionResponse {
        val connection = URL("http://127.0.0.1:$port/").openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 3_000
            connection.readTimeout = 3_000
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            val body = "pin=${URLEncoder.encode(pin, Charsets.UTF_8.name())}"
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val responseBody = if (status < 400) connection.inputStream else connection.errorStream
            PinSubmissionResponse(
                status = status,
                location = connection.getHeaderField("Location").orEmpty(),
                setCookie = connection.getHeaderField("Set-Cookie").orEmpty(),
                body = responseBody?.bufferedReader()?.use { it.readText() }.orEmpty(),
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun postPrepareDownload(
        port: Int,
        cookie: String? = null,
        queryPin: String? = null,
    ): Int {
        val query = queryPin?.let { "?pin=${URLEncoder.encode(it, Charsets.UTF_8.name())}" }.orEmpty()
        val connection = URL("http://127.0.0.1:$port${LocalSendRoutes.PREPARE_DOWNLOAD}$query").openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 3_000
            connection.readTimeout = 3_000
            cookie?.let { connection.setRequestProperty("Cookie", it) }
            connection.responseCode
        } finally {
            connection.disconnect()
        }
    }

    private fun prepareUpload(port: Int): Pair<Int, String> {
        val request =
            PrepareUploadRequestDto(
                info = DeviceDto(alias = "Sender", fingerprint = "sender"),
                files = mapOf("file" to FileDto(id = "file", fileName = "file.bin", size = 16L)),
            )
        val connection = URL("http://127.0.0.1:$port${LocalSendRoutes.PREPARE_UPLOAD}").openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 3_000
            connection.readTimeout = 3_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use {
                it.write(AppJson.default.encodeToString(PrepareUploadRequestDto.serializer(), request).toByteArray(Charsets.UTF_8))
            }
            val responseCode = connection.responseCode
            val stream = if (responseCode < 400) connection.inputStream else connection.errorStream
            responseCode to stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        } finally {
            connection.disconnect()
        }
    }

    private fun checksumCommit(
        port: Int,
        sessionId: String,
        token: String,
    ): Int {
        val connection =
            URL("http://127.0.0.1:$port${LocalSendRoutes.CHECKSUM_COMMIT}?sessionId=$sessionId&fileId=file&token=$token")
                .openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 3_000
            connection.readTimeout = 3_000
            val status = connection.responseCode
            if (status >= 500) {
                val body =
                    connection.errorStream
                        ?.bufferedReader()
                        ?.use { it.readText() }
                        .orEmpty()
                throw AssertionError("Checksum endpoint returned $status: $body")
            }
            status
        } finally {
            connection.disconnect()
        }
    }

    private fun checksumStatus(
        port: Int,
        sessionId: String,
        token: String,
    ): Pair<Int, String?> {
        val connection =
            URL("http://127.0.0.1:$port${LocalSendRoutes.CHECKSUM_STATUS}?sessionId=$sessionId&fileId=file&token=$token")
                .openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = 3_000
            connection.readTimeout = 3_000
            val status = connection.responseCode
            val state = connection.getHeaderField(org.localsend.miuix.core.ChecksumHeaders.STATE)
            status to state
        } finally {
            connection.disconnect()
        }
    }

    private fun retryUpload(
        port: Int,
        sessionId: String,
        token: String,
    ): Int {
        val connection =
            URL("http://127.0.0.1:$port${LocalSendRoutes.UPLOAD}?sessionId=$sessionId&fileId=file&token=$token")
                .openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 3_000
            connection.readTimeout = 3_000
            connection.doOutput = true
            connection.outputStream.use { }
            connection.responseCode
        } finally {
            connection.disconnect()
        }
    }

    private fun findFreeTcpPort(): Int = ServerSocket(0).use { it.localPort }
}
