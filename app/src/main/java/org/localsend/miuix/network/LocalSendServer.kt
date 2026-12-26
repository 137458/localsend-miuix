package org.localsend.miuix.network

import android.content.Context
import android.util.Log
import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.applicationEngineEnvironment
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.origin
import io.ktor.server.request.receive
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.localsend.miuix.R
import org.localsend.miuix.core.AppJson
import org.localsend.miuix.core.ChecksumHeaders
import org.localsend.miuix.core.LocalSendRoutes
import org.localsend.miuix.core.ProtocolMessages
import org.localsend.miuix.model.Device
import org.localsend.miuix.model.DeviceDto
import org.localsend.miuix.model.FileDto
import org.localsend.miuix.model.FileItem
import org.localsend.miuix.model.PrepareDownloadResponseDto
import org.localsend.miuix.model.PrepareUploadRequestDto
import org.localsend.miuix.model.PrepareUploadResponseDto
import org.localsend.miuix.model.SaveTarget
import org.localsend.miuix.model.ShareSession
import org.localsend.miuix.model.TransferSession
import org.localsend.miuix.model.TransferStatus
import org.localsend.miuix.transfer.TransferOutcome
import org.localsend.miuix.transfer.TransferRateMeter
import org.localsend.miuix.transfer.isReceivedSizeConsistent
import org.localsend.miuix.transfer.pipeUploadBody
import org.localsend.miuix.util.AcceptPolicy
import org.localsend.miuix.util.Sha256
import org.localsend.miuix.webshare.WebShareCopy
import java.io.File
import java.io.InputStream
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class IncomingDecision(
    val accepted: Boolean,
    val selectedFileIds: Set<String>? = null,
) {
    companion object {
        val Rejected = IncomingDecision(false)
        val AcceptAll = IncomingDecision(true)

        fun accept(selectedIds: Set<String>?) = IncomingDecision(true, selectedIds)
    }
}

class LocalSendServer internal constructor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val getPort: () -> Int,
    private val getLocalDevice: () -> Device,
    private val isQuickSave: () -> Boolean,
    private val isQuickSaveFavoritesOnly: () -> Boolean,
    private val isFavoriteDevice: (Device) -> Boolean,
    private val getSaveTarget: () -> SaveTarget,
    private val getPin: () -> String?,
    private val getUseHttps: () -> Boolean,
    private val getShares: () -> List<ShareSession>,
    private val onDeviceDiscovered: (Device) -> Unit,
    private val onIncomingRequest: suspend (session: TransferSession) -> IncomingDecision,
    private val onSessionUpdated: (TransferSession) -> Unit,
    private val onSessionWorkFinished: (sessionId: String) -> Unit = {},
    private val onCancelReceived: (sessionId: String, remoteIp: String) -> Unit = { _, _ -> },
    private val getSaveTextAsFile: () -> Boolean = { false },
    private val getAutoCategorizeMedia: () -> Boolean = { false },
    private val pendingUploads: PendingUploads = PendingUploads(),
) {
    private var engine: ApplicationEngine? = null
    private val json = AppJson.default
    private val activeSessions = ConcurrentHashMap<String, TransferSession>()
    private val sessionTokens = ConcurrentHashMap<String, MutableMap<String, String>>() // sessionId -> (fileId -> token)
    private val downloadSessionIps = ConcurrentHashMap<String, String>() // Web Share 下载会话 -> 绑定来源 IP
    private val webSharePinSessions = ConcurrentHashMap<String, WebSharePinSession>()
    private val webSharePinRandom = SecureRandom()
    private val saveTargetWriter = SaveTargetWriter(context)
    private val rateLimiter = RequestRateLimiter()
    private val receiveConcurrencyGuard = ReceiveConcurrencyGuard(initiallyAcceptingRequests = false)
    private val checksumDecisionReservations = HashSet<PendingUploads.Key>()
    private val uploadAttemptIds = HashMap<PendingUploads.Key, PendingUploads.AttemptId>()
    private val pendingSweepScope = CoroutineScope(Dispatchers.IO)
    private var pendingSweepJob: Job? = null

    private data class StoppedSession(
        val session: TransferSession,
        val notifyTerminalNow: Boolean,
        val shouldPublishCancellation: Boolean,
        val wasWaitingApproval: Boolean,
        val reservedFileIds: Set<String>,
    )

    private data class WebSharePinSession(
        val pin: String,
        val remoteIp: String,
        val expiresAt: Long,
    )

    /**
     * 清理过期、中断、已完成或处于终端状态的残留接收会话，防止 activeSessions 死锁导致后续传输报 409。
     */
    private fun cleanStaleSessions(incomingIp: String? = null) {
        val now = System.currentTimeMillis()
        val removed = mutableListOf<Triple<TransferSession, Boolean, Boolean>>()
        receiveConcurrencyGuard.withSessionState {
            val iterator = activeSessions.entries.iterator()
            while (iterator.hasNext()) {
                val (id, session) = iterator.next()
                val isTerminal =
                    session.status == TransferStatus.Completed ||
                        session.status == TransferStatus.Failed ||
                        session.status == TransferStatus.Canceled
                val isSameSenderReconnecting =
                    incomingIp != null &&
                        session.device.ip == incomingIp &&
                        session.status != TransferStatus.WaitingApproval &&
                        session.status != TransferStatus.InProgress &&
                        now - session.startTime > 10_000L
                val hasChecksumDecision =
                    checksumDecisionReservations.any { it.sessionId == id } || pendingUploads.inFlightFileIds(id).isNotEmpty()

                if (!hasChecksumDecision &&
                    (
                        (
                            !pendingUploads.hasPendingSession(id) &&
                                receiveConcurrencyGuard.shouldRemoveAsStale(id, session.lastActiveTime, session.endTime, now)
                        ) ||
                            (isTerminal && receiveConcurrencyGuard.canRemoveSession(id)) ||
                            (isSameSenderReconnecting && receiveConcurrencyGuard.canRemoveSession(id))
                    )
                ) {
                    iterator.remove()
                    sessionTokens.remove(id)
                    uploadAttemptIds.keys.removeIf { it.sessionId == id }
                    val shouldPublishCancellation = session.status == TransferStatus.WaitingApproval || session.status == TransferStatus.InProgress
                    if (shouldPublishCancellation) {
                        session.status = TransferStatus.Canceled
                        session.endTime = now
                        session.files.forEach { file ->
                            if (file.status != TransferStatus.Completed) file.status = TransferStatus.Canceled
                        }
                    }
                    removed += Triple(session, receiveConcurrencyGuard.markTerminal(id), shouldPublishCancellation)
                }
            }
        }
        removed.forEach { (session, notifyNow, shouldPublishCancellation) ->
            // 会话已从 activeSessions 原子移除；不会再接受新的待确认文件。
            pendingUploads.discardSession(session.sessionId)
            if (shouldPublishCancellation) onSessionUpdated(session)
            notifyTerminalIfIdle(session.sessionId, notifyNow)
            receiveConcurrencyGuard.forgetSession(session.sessionId)
        }
    }

    /** 检查会话内所有文件是否均已到达终态（成功/失败/取消），全部终结时才结算会话状态并释放令牌。 */
    private fun checkSessionFinished(
        session: TransferSession,
        sessionId: String,
    ): Boolean {
        val allTerminal =
            session.files.all {
                it.status == TransferStatus.Completed ||
                    it.status == TransferStatus.Failed ||
                    it.status == TransferStatus.Canceled
            }
        if (allTerminal) {
            // 复用与发送端一致的聚合规则：已取消的会话保持取消；部分失败仍判完成，但携带失败说明供界面展示
            val outcome =
                TransferOutcome.aggregate(
                    files = session.files,
                    currentStatus = session.status,
                    allFailedMessage = { context.getString(R.string.msg_all_files_failed) },
                    partialFailedMessage = { failed, total ->
                        context.getString(R.string.msg_partial_files_failed, failed, total)
                    },
                )
            session.status = outcome.status
            session.errorMessage = outcome.errorMessage
            session.endTime = System.currentTimeMillis()
            activeSessions.remove(sessionId)
            sessionTokens.remove(sessionId)
            uploadAttemptIds.keys.removeIf { it.sessionId == sessionId }
            return receiveConcurrencyGuard.markTerminal(sessionId)
        }
        return false
    }

    /** 单文件到达终态：统一落状态、收敛进度与错误信息，再结算会话并通知界面。 */
    private fun finishUploadFile(
        session: TransferSession,
        sessionId: String,
        fileItem: FileItem,
        status: TransferStatus,
        error: String?,
    ) {
        val notifyTerminalNow =
            receiveConcurrencyGuard.withSessionState {
                updateUploadFileLocked(session, sessionId, fileItem, status, error)
            }
        onSessionUpdated(session)
        notifyTerminalIfIdle(sessionId, notifyTerminalNow)
    }

    private fun updateUploadFileLocked(
        session: TransferSession,
        sessionId: String,
        fileItem: FileItem,
        proposedStatus: TransferStatus,
        proposedError: String?,
    ): Boolean {
        val status = if (session.status == TransferStatus.Canceled && proposedStatus != TransferStatus.Canceled) TransferStatus.Canceled else proposedStatus
        fileItem.status = status
        fileItem.error = if (status == TransferStatus.Canceled) null else proposedError
        if (status == TransferStatus.Completed) {
            fileItem.progress = 1f
            fileItem.bytesTransferred = fileItem.size
        } else {
            fileItem.progress = 0f
        }
        return checkSessionFinished(session, sessionId)
    }

    private fun notifyTerminalIfIdle(
        sessionId: String,
        notifyNow: Boolean,
    ) {
        if (notifyNow) {
            receiveConcurrencyGuard.finishTerminal(sessionId)
            onSessionWorkFinished(sessionId)
            if (activeSessions[sessionId] == null) receiveConcurrencyGuard.forgetSession(sessionId)
        }
    }

    private fun isCurrentUpload(
        sessionId: String,
        fileId: String,
        token: String,
        session: TransferSession,
        fileItem: FileItem,
        attemptId: PendingUploads.AttemptId,
    ): Boolean =
        activeSessions[sessionId] === session &&
            session.status == TransferStatus.InProgress &&
            sessionTokens[sessionId]?.get(fileId) == token &&
            uploadAttemptIds[PendingUploads.Key(sessionId, fileId)] == attemptId &&
            session.files.any { it === fileItem && it.id == fileId } &&
            fileItem.status == TransferStatus.InProgress

    private fun isCurrentUploadAttempt(
        sessionId: String,
        fileId: String,
        token: String,
        attemptId: PendingUploads.AttemptId,
    ): Boolean {
        val key = PendingUploads.Key(sessionId, fileId)
        return uploadAttemptIds[key]?.let { it == attemptId }
            ?: (pendingUploads.currentAttemptId(sessionId, fileId, token) == attemptId)
    }

    /** 服务端真实监听端口；0 表示尚未启动（端口可能被占用而顺延，消费方必须用真实值而非请求值）。 */
    @Volatile
    private var boundPort: Int = 0

    fun getBoundPort(): Int = boundPort

    /**
     * 接收方主动取消传输：把会话置为终态。正在写入的上传循环会在下一个数据块处中止，
     * 半截文件由上传路由的取消分支负责删除，发送方收到明确的取消提示而非令牌错误。
     */
    fun cancelIncomingSession(sessionId: String) {
        var session: TransferSession? = null
        var notifyTerminalNow = false
        var reservedFileIds = emptySet<String>()
        receiveConcurrencyGuard.withSessionState {
            val current = activeSessions[sessionId] ?: return@withSessionState
            if (current.status == TransferStatus.Canceled || current.status == TransferStatus.Completed || current.status == TransferStatus.Failed) {
                return@withSessionState
            }
            session = current
            reservedFileIds = pendingUploads.inFlightFileIds(sessionId) + checksumDecisionReservations.filter { it.sessionId == sessionId }.map { it.fileId }
            current.status = TransferStatus.Canceled
            current.endTime = System.currentTimeMillis()
            sessionTokens.remove(sessionId)
            current.files.forEach { file ->
                if (file.status != TransferStatus.Completed && file.id !in reservedFileIds) file.status = TransferStatus.Canceled
            }
            uploadAttemptIds.keys.removeIf { it.sessionId == sessionId && it.fileId !in reservedFileIds }
            notifyTerminalNow = receiveConcurrencyGuard.markTerminal(sessionId)
        }
        val canceled = session ?: return
        pendingUploads.discardSession(sessionId, reservedFileIds)
        onSessionUpdated(canceled)
        notifyTerminalIfIdle(sessionId, notifyTerminalNow)
    }

    private val startLock = Any()

    @Volatile
    private var isStarting = false

    fun isRunning(): Boolean = engine != null

    fun ensureStarted() {
        if (engine == null && !isStarting) {
            start()
        }
    }

    private fun isPortAvailable(port: Int): Boolean =
        try {
            java.net.ServerSocket().use { socket ->
                socket.reuseAddress = true
                socket.bind(java.net.InetSocketAddress("0.0.0.0", port))
                true
            }
        } catch (e: Exception) {
            false
        }

    private fun findAvailablePort(preferredPort: Int): Int {
        if (isPortAvailable(preferredPort)) return preferredPort
        for (candidate in (preferredPort + 1)..(preferredPort + 20)) {
            if (isPortAvailable(candidate)) return candidate
        }
        return preferredPort
    }

    fun start() {
        synchronized(startLock) {
            if (engine != null || isStarting) return
            isStarting = true
            try {
                val requestedPort = getPort()
                val portToUse = findAvailablePort(requestedPort)
                boundPort = portToUse
                // 上次进程被杀可能遗留待确认临时文件：启动时按专有命名规则与范围上限清理。
                // 在监听端口前同步执行，避免与随后开始的传输并发而误删正在写入的临时文件。
                runCatching { saveTargetWriter.sweepOrphanedTempFiles() }
                try {
                    if (getUseHttps()) startHttps(portToUse) else startHttp(portToUse)
                } catch (e: Exception) {
                    Log.w(TAG, "start server on port $portToUse failed", e)
                    // Retry with a fallback port if needed
                    val fallbackPort = findAvailablePort(portToUse + 1)
                    boundPort = fallbackPort
                    try {
                        if (getUseHttps()) startHttps(fallbackPort) else startHttp(fallbackPort)
                    } catch (retryEx: Exception) {
                        Log.e(TAG, "start server on fallback port $fallbackPort failed", retryEx)
                        boundPort = 0
                    }
                }
                if (engine != null) {
                    receiveConcurrencyGuard.setAcceptingRequests(true)
                    startPendingSweep()
                }
            } finally {
                isStarting = false
            }
        }
    }

    /** 纯 HTTP 模式：CIO 引擎直接监听指定端口。 */
    private fun startHttp(port: Int) {
        engine =
            embeddedServer(
                factory = CIO,
                port = port,
                host = "0.0.0.0",
                configure = {
                    reuseAddress = true
                },
            ) {
                installCommon()
                configureRouting()
            }.start(wait = false)
    }

    /**
     * HTTPS 模式：CIO 服务端引擎不支持 TLS，需切换到 Netty 引擎并挂载自签名证书（sslConnector）。
     */
    private fun startHttps(port: Int) {
        val keystore = TlsStore.loadKeyStore(context)
        val password = TlsStore.STORE_PASSWORD.toCharArray()
        val environment =
            applicationEngineEnvironment {
                sslConnector(
                    keyStore = keystore,
                    keyAlias = TlsStore.KEY_ALIAS,
                    keyStorePassword = { password },
                    privateKeyPassword = { password },
                ) {
                    this.port = port
                }
                module {
                    installCommon()
                    configureRouting()
                }
            }
        engine = embeddedServer(Netty, environment).start(wait = false)
    }

    private fun Application.installCommon() {
        install(ContentNegotiation) {
            json(this@LocalSendServer.json)
        }
        install(CORS) {
            anyHost()
            allowHeaders { true }
            allowNonSimpleContentTypes = true
            allowMethod(HttpMethod.Get)
            allowMethod(HttpMethod.Post)
            allowMethod(HttpMethod.Options)
            allowMethod(HttpMethod.Put)
            allowMethod(HttpMethod.Delete)
            allowHeader(HttpHeaders.ContentType)
            allowHeader(HttpHeaders.Authorization)
            allowHeader(HttpHeaders.ContentLength)
            allowHeader(HttpHeaders.ContentDisposition)
            exposeHeader(HttpHeaders.ContentDisposition)
        }
    }

    fun stop() {
        synchronized(startLock) {
            val stoppedSessions =
                receiveConcurrencyGuard.withSessionState {
                    receiveConcurrencyGuard.setAcceptingRequests(false)
                    val now = System.currentTimeMillis()
                    activeSessions.values.map { session ->
                        val reservedFileIds = pendingUploads.inFlightFileIds(session.sessionId) + checksumDecisionReservations.filter { it.sessionId == session.sessionId }.map { it.fileId }
                        val wasWaitingApproval = session.status == TransferStatus.WaitingApproval
                        val shouldPublishCancellation =
                            session.status != TransferStatus.Completed &&
                                session.status != TransferStatus.Failed &&
                                session.status != TransferStatus.Canceled
                        if (shouldPublishCancellation) {
                            session.status = TransferStatus.Canceled
                            session.endTime = now
                            session.files.forEach { file ->
                                if (file.status != TransferStatus.Completed && file.id !in reservedFileIds) file.status = TransferStatus.Canceled
                            }
                        }
                        uploadAttemptIds.keys.removeIf { it.sessionId == session.sessionId && it.fileId !in reservedFileIds }
                        activeSessions.remove(session.sessionId)
                        sessionTokens.remove(session.sessionId)
                        StoppedSession(
                            session = session,
                            notifyTerminalNow = receiveConcurrencyGuard.markTerminal(session.sessionId),
                            shouldPublishCancellation = shouldPublishCancellation,
                            wasWaitingApproval = wasWaitingApproval,
                            reservedFileIds = reservedFileIds,
                        )
                    }
                }
            try {
                engine?.stop(200, 500)
            } catch (ignored: Exception) {
            }
            engine = null
            isStarting = false
            boundPort = 0
            pendingSweepJob?.cancel()
            pendingSweepJob = null
            // 服务停止时不留下任何未确认的临时文件
            val reservedKeys =
                receiveConcurrencyGuard.withSessionState {
                    checksumDecisionReservations.toSet() +
                        stoppedSessions.flatMap { stopped -> stopped.reservedFileIds.map { fileId -> PendingUploads.Key(stopped.session.sessionId, fileId) } }
                }
            pendingUploads.discardAll(reservedKeys)
            rateLimiter.clear()
            saveTargetWriter.clearAllocatedNames()
            stoppedSessions.forEach { stopped ->
                if (stopped.shouldPublishCancellation) onSessionUpdated(stopped.session)
                if (stopped.wasWaitingApproval) onCancelReceived(stopped.session.sessionId, stopped.session.device.ip)
                notifyTerminalIfIdle(stopped.session.sessionId, stopped.notifyTerminalNow)
            }
        }
    }

    /** 定时清理超过保鲜期仍未确认的临时文件，防止发送方崩溃/断网后留下错误内容。 */
    private fun startPendingSweep() {
        pendingSweepJob?.cancel()
        pendingSweepJob =
            pendingSweepScope.launch {
                while (isActive) {
                    delay(15_000L)
                    expirePendingUploads()
                }
            }
    }

    private fun expirePendingUploads() {
        val expired = pendingUploads.discardExpired()
        for (entry in expired) {
            val session = activeSessions[entry.sessionId] ?: continue
            val fileItem = session.files.firstOrNull { it.id == entry.fileId } ?: continue
            var sessionUpdated = false
            var notifyTerminalNow = false
            receiveConcurrencyGuard.withSessionState {
                if (activeSessions[entry.sessionId] === session &&
                    uploadAttemptIds[PendingUploads.Key(entry.sessionId, entry.fileId)] == entry.attemptId
                ) {
                    uploadAttemptIds.remove(PendingUploads.Key(entry.sessionId, entry.fileId), entry.attemptId)
                    notifyTerminalNow =
                        updateUploadFileLocked(
                            session,
                            entry.sessionId,
                            fileItem,
                            TransferStatus.Failed,
                            context.getString(R.string.msg_checksum_confirm_timeout),
                        )
                    sessionUpdated = true
                }
            }
            if (sessionUpdated) {
                Log.w(TAG, "Pending upload expired without confirmation: '${fileItem.name}' (session=${entry.sessionId})")
                onSessionUpdated(session)
                notifyTerminalIfIdle(entry.sessionId, notifyTerminalNow)
            }
        }
    }

    /** 打开 Web Share 共享文件的源输入流（URI / 路径 / 文本内容）。 */
    private fun openShareStream(fileItem: FileItem): InputStream? =
        try {
            val text = fileItem.textContent
            when {
                fileItem.uri != null -> {
                    if (fileItem.uri.scheme == "file") {
                        fileItem.uri.path?.let { File(it).inputStream() } ?: context.contentResolver.openInputStream(fileItem.uri)
                    } else {
                        context.contentResolver.openInputStream(fileItem.uri)
                    }
                }
                fileItem.path != null -> File(fileItem.path).inputStream()
                text != null -> text.byteInputStream(Charsets.UTF_8)
                else -> null
            }
        } catch (e: Exception) {
            null
        }

    /** Protocol clients may continue using ?pin=; browser sessions use an opaque, server-local cookie. */
    private fun pinOk(
        pinFromRequest: String?,
        browserSessionToken: String? = null,
        remoteIp: String,
    ): Boolean {
        val required = getPin()
        if (required.isNullOrEmpty() || required == pinFromRequest) return true
        val session = browserSessionToken?.let(webSharePinSessions::get) ?: return false
        if (session.expiresAt <= System.currentTimeMillis()) {
            webSharePinSessions.remove(browserSessionToken, session)
            return false
        }
        if (session.pin != required || !WebShareHtmlRenderer.isSameIp(session.remoteIp, remoteIp)) {
            webSharePinSessions.remove(browserSessionToken, session)
            return false
        }
        return true
    }

    private fun createWebSharePinSession(
        pin: String,
        remoteIp: String,
    ): String {
        val now = System.currentTimeMillis()
        synchronized(webSharePinSessions) {
            webSharePinSessions.entries.removeIf { it.value.expiresAt <= now }
            while (webSharePinSessions.size >= MAX_WEB_SHARE_PIN_SESSIONS) {
                val oldest = webSharePinSessions.entries.minByOrNull { it.value.expiresAt } ?: break
                webSharePinSessions.remove(oldest.key, oldest.value)
            }
            val bytes = ByteArray(WEB_SHARE_PIN_TOKEN_BYTES)
            var token: String
            do {
                webSharePinRandom.nextBytes(bytes)
                token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            } while (webSharePinSessions.containsKey(token))
            webSharePinSessions[token] = WebSharePinSession(pin, remoteIp, now + WEB_SHARE_PIN_SESSION_TTL_MS)
            return token
        }
    }

    private fun ApplicationCall.disableWebSharePageCaching() {
        response.header("Cache-Control", "no-store")
        response.header("Referrer-Policy", "no-referrer")
    }

    private fun Application.configureRouting() {
        routing {
            // 协议 §5.1：Web Share 浏览器入口页，展示待共享文件并允许逐个下载与复制文本
            get("/") {
                val copy = WebShareCopy.fromAcceptLanguage(call.request.headers[HttpHeaders.AcceptLanguage])
                call.disableWebSharePageCaching()
                if (!pinOk(null, call.request.cookies[WEB_SHARE_PIN_COOKIE], call.request.origin.remoteHost)) {
                    call.respondText(
                        WebShareHtmlRenderer.buildPinRequiredHtml(copy),
                        ContentType.Text.Html,
                        HttpStatusCode.Unauthorized,
                    )
                    return@get
                }
                val shares = getShares()
                val session = shares.firstOrNull()
                val html = WebShareHtmlRenderer.buildWebShareHtml(getLocalDevice().alias, session, copy)
                call.respondText(html, ContentType.Text.Html)
            }

            post("/") {
                call.disableWebSharePageCaching()
                val remoteIp = call.request.origin.remoteHost
                if (rateLimiter.tooFrequent(remoteIp)) {
                    call.respond(HttpStatusCode.TooManyRequests, "Too many requests")
                    return@post
                }
                val requiredPin = getPin()
                val submittedPin = call.receiveParameters()["pin"]
                if (!requiredPin.isNullOrEmpty() && requiredPin != submittedPin) {
                    val copy = WebShareCopy.fromAcceptLanguage(call.request.headers[HttpHeaders.AcceptLanguage])
                    call.respondText(
                        WebShareHtmlRenderer.buildPinRequiredHtml(copy),
                        ContentType.Text.Html,
                        HttpStatusCode.Unauthorized,
                    )
                    return@post
                }
                if (!requiredPin.isNullOrEmpty()) {
                    val token = createWebSharePinSession(requiredPin, remoteIp)
                    call.response.cookies.append(
                        Cookie(
                            name = WEB_SHARE_PIN_COOKIE,
                            value = token,
                            path = "/",
                            maxAge = WEB_SHARE_PIN_COOKIE_MAX_AGE_SECONDS,
                            httpOnly = true,
                            secure =
                                call.request.origin.scheme
                                    .equals("https", ignoreCase = true),
                            extensions = mapOf("SameSite" to "Strict"),
                        ),
                    )
                }
                call.response.header(HttpHeaders.Location, "/")
                call.respond(HttpStatusCode.SeeOther)
            }

            // 协议 §5.2：接收方请求文件元数据（支持 ?sessionId= 避免刷新后丢失会话）
            post(LocalSendRoutes.PREPARE_DOWNLOAD) {
                if (!pinOk(call.request.queryParameters["pin"], call.request.cookies[WEB_SHARE_PIN_COOKIE], call.request.origin.remoteHost)) {
                    call.respond(HttpStatusCode.Unauthorized, "Request is unauthorized")
                    return@post
                }
                val remoteIp = call.request.origin.remoteHost
                if (rateLimiter.tooFrequent(remoteIp)) {
                    call.respond(HttpStatusCode.TooManyRequests, "Too many requests")
                    return@post
                }
                val shares = getShares()
                if (shares.isEmpty()) {
                    call.respond(HttpStatusCode.NotFound, "No active share session")
                    return@post
                }
                val requestedSessionId = call.request.queryParameters["sessionId"]
                val session =
                    if (requestedSessionId == null) {
                        shares.first()
                    } else {
                        // 与上游一致：下载会话按来源 IP 绑定，仅同一 IP 可复用已有 sessionId
                        val boundIp = downloadSessionIps[requestedSessionId]
                        val matched = shares.firstOrNull { it.sessionId == requestedSessionId }
                        if (matched == null || (boundIp != null && !WebShareHtmlRenderer.isSameIp(remoteIp, boundIp))) {
                            call.respond(HttpStatusCode.Forbidden, "Invalid sessionId.")
                            return@post
                        }
                        matched
                    }
                downloadSessionIps[session.sessionId] = remoteIp
                val filesMap = session.files.associate { it.id to it.toDto() }
                call.respond(
                    PrepareDownloadResponseDto(
                        info = getLocalDevice().toDto(),
                        sessionId = session.sessionId,
                        files = filesMap,
                    ),
                )
            }

            // 协议 §5.3：按 fileId 流式回传文件二进制
            get(LocalSendRoutes.DOWNLOAD) {
                val sessionId = call.request.queryParameters["sessionId"]
                if (sessionId == null) {
                    call.respond(HttpStatusCode.BadRequest, "Missing sessionId.")
                    return@get
                }
                val fileId = call.request.queryParameters["fileId"]
                if (fileId == null) {
                    call.respond(HttpStatusCode.BadRequest, "Missing fileId.")
                    return@get
                }
                val remoteIp = call.request.origin.remoteHost
                val boundIp = downloadSessionIps[sessionId]
                val session = getShares().firstOrNull { it.sessionId == sessionId }
                // 与上游一致：无效会话/非绑定 IP 一律 403，不泄露会话内容
                if (session == null || boundIp == null || !WebShareHtmlRenderer.isSameIp(remoteIp, boundIp)) {
                    call.respond(HttpStatusCode.Forbidden, "Invalid sessionId.")
                    return@get
                }
                val file = session.files.firstOrNull { it.id == fileId }
                if (file == null) {
                    call.respond(HttpStatusCode.Forbidden, "Invalid fileId.")
                    return@get
                }
                val input = openShareStream(file)
                if (input == null) {
                    call.respond(HttpStatusCode.NotFound, "File source unavailable")
                    return@get
                }
                // 协议 §5.3：attachment + octet-stream，文件名百分号编码，浏览器按下载而非内联预览处理
                call.response.header(HttpHeaders.ContentDisposition, attachmentContentDisposition(file.name))
                call.response.header(HttpHeaders.ContentLength, file.size.toString())
                call.respondOutputStream(contentType = ContentType.Application.OctetStream, status = HttpStatusCode.OK) {
                    input.use { src ->
                        val buffer = ByteArray(128 * 1024)
                        var bytesRead: Int
                        while (src.read(buffer).also { bytesRead = it } != -1) {
                            write(buffer, 0, bytesRead)
                        }
                        flush()
                    }
                }
            }

            // Web Share 增强：多文件一键打包流式下载为 ZIP；与单文件下载一致，按来源 IP 绑定会话。
            get(LocalSendRoutes.DOWNLOAD_ZIP) {
                val sessionId = call.request.queryParameters["sessionId"]
                val remoteIp = call.request.origin.remoteHost
                val boundIp = sessionId?.let { downloadSessionIps[it] }
                val session = sessionId?.let { id -> getShares().firstOrNull { it.sessionId == id } }
                if (session == null || session.files.isEmpty()) {
                    call.respond(HttpStatusCode.NotFound, "No files found in share session")
                    return@get
                }
                if (boundIp == null || !WebShareHtmlRenderer.isSameIp(remoteIp, boundIp)) {
                    call.respond(HttpStatusCode.Forbidden, "Invalid sessionId.")
                    return@get
                }
                val zipFileName = "LocalSend_${session.files.size}_Files.zip"
                call.response.header(
                    HttpHeaders.ContentDisposition,
                    "attachment; filename=\"$zipFileName\"",
                )
                call.respondOutputStream(contentType = ContentType("application", "zip"), status = HttpStatusCode.OK) {
                    java.util.zip.ZipOutputStream(this).use { zipOut ->
                        val buffer = ByteArray(128 * 1024)
                        val addedNames = mutableSetOf<String>()
                        for (file in session.files) {
                            val input = openShareStream(file) ?: continue
                            var entryName = file.name
                            var counter = 1
                            while (entryName in addedNames) {
                                val base = file.name.substringBeforeLast('.', "").ifEmpty { file.name }
                                val ext = if (file.name.contains('.')) ".${file.name.substringAfterLast('.')}" else ""
                                entryName = "$base ($counter)$ext"
                                counter++
                            }
                            addedNames.add(entryName)
                            val zipEntry = java.util.zip.ZipEntry(entryName)
                            zipOut.putNextEntry(zipEntry)
                            input.use { src ->
                                var bytesRead: Int
                                while (src.read(buffer).also { bytesRead = it } != -1) {
                                    zipOut.write(buffer, 0, bytesRead)
                                }
                            }
                            zipOut.closeEntry()
                        }
                        zipOut.finish()
                    }
                }
            }

            get(LocalSendRoutes.INFO_V2) {
                call.respond(getLocalDevice().toDto())
            }

            get(LocalSendRoutes.INFO_V1) {
                call.respond(getLocalDevice().toDto())
            }

            // 已知局限：本机服务端不要求客户端证书，也不校验 register 声明的指纹，
            // 安全语义弱于上游（官方在 Web 未启用时强制 mTLS，并比对证书指纹）。
            // Ktor Netty 的 sslConnector 没有读取客户端证书的入口，补齐需要大改。
            post(LocalSendRoutes.REGISTER_V2) {
                val remoteDto = call.receive<DeviceDto>()
                val remoteIp = call.request.origin.remoteHost
                val remoteDevice = Device.fromDto(remoteDto, remoteIp)
                onDeviceDiscovered(remoteDevice)
                call.respond(getLocalDevice().toDto())
            }

            post(LocalSendRoutes.REGISTER_V1) {
                val remoteDto = call.receive<DeviceDto>()
                val remoteIp = call.request.origin.remoteHost
                val remoteDevice = Device.fromDto(remoteDto, remoteIp)
                onDeviceDiscovered(remoteDevice)
                call.respond(getLocalDevice().toDto())
            }

            post(LocalSendRoutes.PREPARE_UPLOAD) {
                if (!pinOk(call.request.queryParameters["pin"], call.request.cookies[WEB_SHARE_PIN_COOKIE], call.request.origin.remoteHost)) {
                    call.respond(HttpStatusCode.Unauthorized, "Request is unauthorized")
                    return@post
                }
                val remoteIp = call.request.origin.remoteHost
                cleanStaleSessions(remoteIp)
                if (rateLimiter.tooFrequent(remoteIp)) {
                    call.respond(HttpStatusCode.TooManyRequests, "Too many requests")
                    return@post
                }
                // 409：同时只允许一个接收会话，被其他进行中会话占用时拒绝
                if (activeSessions.isNotEmpty()) {
                    call.respond(HttpStatusCode.Conflict, "Blocked by another session")
                    return@post
                }
                val request = call.receive<PrepareUploadRequestDto>()
                if (request.files.isEmpty()) {
                    call.respond(HttpStatusCode.BadRequest, "No files provided")
                    return@post
                }
                val senderDevice = Device.fromDto(request.info, remoteIp)
                onDeviceDiscovered(senderDevice)

                val sessionId = UUID.randomUUID().toString()
                val fileItems =
                    request.files.values.map { dto ->
                        val isTextMessage = isInlineTextMessage(dto)
                        FileItem(
                            id = dto.id,
                            name = dto.fileName,
                            size = dto.size,
                            mimeType = dto.fileType,
                            textContent = if (isTextMessage) dto.preview else null,
                            token = UUID.randomUUID().toString(),
                            expectedSha256 = dto.sha256,
                            status = TransferStatus.WaitingApproval,
                            isTextMessage = isTextMessage,
                        )
                    }

                val totalBytes = fileItems.sumOf { it.size }
                val session =
                    TransferSession(
                        sessionId = sessionId,
                        device = senderDevice,
                        isIncoming = true,
                        files = fileItems,
                        totalBytes = totalBytes,
                        status = TransferStatus.WaitingApproval,
                    )

                if (!receiveConcurrencyGuard.tryReservePrepare { activeSessions.isNotEmpty() }) {
                    call.respond(HttpStatusCode.Conflict, "Blocked by another session")
                    return@post
                }
                val workStarted =
                    try {
                        receiveConcurrencyGuard.withSessionState {
                            if (!receiveConcurrencyGuard.isAcceptingRequests()) return@withSessionState false
                            activeSessions[sessionId] = session
                            receiveConcurrencyGuard.markApprovalInFlight(sessionId)
                            val started = receiveConcurrencyGuard.beginWork(sessionId) { activeSessions[sessionId] === session }
                            if (!started) {
                                activeSessions.remove(sessionId)
                                receiveConcurrencyGuard.finishApproval(sessionId)
                            }
                            started
                        }
                    } finally {
                        receiveConcurrencyGuard.releasePrepare()
                    }
                if (!workStarted) {
                    call.respond(HttpStatusCode.Conflict, "Blocked by another session")
                    return@post
                }

                try {
                    onSessionUpdated(session)
                    val approval =
                        if (AcceptPolicy.shouldAutoAccept(
                                quickSave = isQuickSave(),
                                favoritesOnly = isQuickSaveFavoritesOnly(),
                                isFavorite = isFavoriteDevice(senderDevice),
                            )
                        ) {
                            IncomingDecision.AcceptAll
                        } else {
                            onIncomingRequest(session)
                        }
                    receiveConcurrencyGuard.finishApproval(sessionId)

                    var decision: PrepareUploadDecision? = null
                    var applied = false
                    var respondNoContent = false
                    var notifyTerminalNow = false
                    receiveConcurrencyGuard.withSessionState {
                        if (receiveConcurrencyGuard.canApplyApprovalResult(
                                sessionIsActive = activeSessions[sessionId] === session,
                                sessionIsCanceled = session.status == TransferStatus.Canceled,
                            )
                        ) {
                            if (approval.accepted) {
                                val acceptedDecision =
                                    resolvePrepareUploadDecision(
                                        files = fileItems,
                                        saveTextAsFile = getSaveTextAsFile(),
                                        allowedFileIds = approval.selectedFileIds,
                                    )
                                decision = acceptedDecision
                                session.totalBytes = calculateEffectiveTotalBytes(fileItems, approval.selectedFileIds)
                                if (acceptedDecision.shouldRespondNoContent) {
                                    session.status = TransferStatus.Completed
                                    session.transferredBytes = session.totalBytes
                                    session.endTime = System.currentTimeMillis()
                                    activeSessions.remove(sessionId)
                                    sessionTokens.remove(sessionId)
                                    notifyTerminalNow = receiveConcurrencyGuard.markTerminal(sessionId)
                                    respondNoContent = true
                                } else {
                                    session.status = TransferStatus.InProgress
                                    session.transferredBytes = fileItems.filter { it.status == TransferStatus.Completed }.sumOf { it.bytesTransferred }
                                    sessionTokens[sessionId] = acceptedDecision.tokenMap.toMutableMap()
                                }
                                applied = true
                            } else {
                                session.status = TransferStatus.Canceled
                                session.endTime = System.currentTimeMillis()
                                activeSessions.remove(sessionId)
                                sessionTokens.remove(sessionId)
                                notifyTerminalNow = receiveConcurrencyGuard.markTerminal(sessionId)
                                applied = true
                            }
                        }
                    }

                    if (!applied) {
                        call.respond(
                            HttpStatusCode.Forbidden,
                            mapOf("message" to ProtocolMessages.CANCELED_BY_RECEIVER),
                        )
                    } else {
                        onSessionUpdated(session)
                        val acceptedDecision = decision
                        if (respondNoContent) {
                            call.respond(HttpStatusCode.NoContent)
                        } else if (approval.accepted && acceptedDecision != null) {
                            call.respond(
                                PrepareUploadResponseDto(
                                    sessionId = sessionId,
                                    files = acceptedDecision.tokenMap,
                                ),
                            )
                        } else {
                            // 用户拒绝与接收方取消共用 403，但发送方需能区分两种原因。
                            call.respond(
                                HttpStatusCode.Forbidden,
                                mapOf("message" to prepareUploadRejectionMessage(canceledByReceiver = false)),
                            )
                        }
                    }
                    notifyTerminalIfIdle(sessionId, notifyTerminalNow)
                } finally {
                    receiveConcurrencyGuard.finishApproval(sessionId)
                    if (receiveConcurrencyGuard.finishWork(sessionId)) {
                        notifyTerminalIfIdle(sessionId, notifyNow = true)
                    }
                }
            }

            post(LocalSendRoutes.UPLOAD) {
                val sessionId = call.request.queryParameters["sessionId"]
                val fileId = call.request.queryParameters["fileId"]
                val token = call.request.queryParameters["token"]

                if (sessionId == null || fileId == null || token == null) {
                    call.respond(HttpStatusCode.BadRequest, "Missing parameters")
                    return@post
                }

                val session = activeSessions[sessionId]
                val expectedToken = sessionTokens[sessionId]?.get(fileId)
                val requestIp = call.request.origin.remoteHost
                val isIpMatch = session != null && WebShareHtmlRenderer.isSameIp(requestIp, session.device.ip)
                val fileItem = session?.files?.firstOrNull { it.id == fileId }
                // 与上游一致：未知会话/令牌不匹配/来源 IP 不符/文件不属于会话统一 403，不泄露会话是否存在
                if (session == null || expectedToken == null || token != expectedToken || !isIpMatch || fileItem == null) {
                    call.respond(HttpStatusCode.Forbidden, "Invalid token or IP address")
                    return@post
                }
                // 已完成/已取消的文件拒绝重放；失败或中断中的文件保留重试能力
                if (!isUploadFileAcceptable(fileItem.status)) {
                    call.respond(HttpStatusCode.Forbidden, "Invalid token or IP address")
                    return@post
                }

                // "1" requests a digest only; "2" defers promotion until the sender confirms it.
                val checksumRequest = call.request.headers[ChecksumHeaders.REQUEST]
                val requestChecksumDigest =
                    checksumRequest == ChecksumHeaders.REQUEST_REPORT_ONLY ||
                        checksumRequest == ChecksumHeaders.REQUEST_DEFERRED
                val deferredCommit = checksumRequest == ChecksumHeaders.REQUEST_DEFERRED
                val saveTarget = getSaveTarget()
                val key = PendingUploads.Key(sessionId, fileId)
                var uploadAttemptId: PendingUploads.AttemptId? = null
                var previousAttemptId: PendingUploads.AttemptId? = null
                val uploadAcquired =
                    receiveConcurrencyGuard.tryAcquireUpload(sessionId, fileId) {
                        val currentSession = activeSessions[sessionId]
                        val currentFile = currentSession?.files?.firstOrNull { it.id == fileId }
                        currentSession != null &&
                            currentFile != null &&
                            currentSession === session &&
                            currentSession.status == TransferStatus.InProgress &&
                            currentFile === fileItem &&
                            sessionTokens[sessionId]?.get(fileId) == token &&
                            key !in checksumDecisionReservations &&
                            isIpMatch &&
                            isUploadFileAcceptable(currentFile.status) &&
                            receiveConcurrencyGuard
                                .beginWork(sessionId) {
                                    activeSessions[sessionId] === session && session.status == TransferStatus.InProgress
                                }.also { started ->
                                    if (started) {
                                        previousAttemptId = pendingUploads.currentAttemptId(sessionId, fileId, token)
                                        val newAttemptId = PendingUploads.AttemptId(UUID.randomUUID().toString())
                                        uploadAttemptId = newAttemptId
                                        uploadAttemptIds[key] = newAttemptId
                                        fileItem.status = TransferStatus.InProgress
                                        fileItem.bytesTransferred = 0L
                                        fileItem.mediaStoreUri = null
                                    }
                                }
                    }
                if (!uploadAcquired) {
                    call.respond(HttpStatusCode.Conflict, "Upload already in progress")
                    return@post
                }
                val attemptId = checkNotNull(uploadAttemptId)
                try {
                    // The old upload was invalidated under the session lock; discard only that exact attempt.
                    previousAttemptId?.let { pendingUploads.discardForFile(sessionId, fileId, it) }
                    val checksum =
                        withContext(Dispatchers.IO) {
                            var digest: MessageDigest? =
                                if (fileItem.expectedSha256 != null || requestChecksumDigest) {
                                    MessageDigest.getInstance("SHA-256")
                                } else {
                                    null
                                }
                            val textBuffer =
                                if (fileItem.isTextMessage && fileItem.size <= org.localsend.miuix.model.MAX_INLINE_TEXT_SIZE) {
                                    java.io.ByteArrayOutputStream()
                                } else {
                                    null
                                }

                            // 待确认路径先落在临时位置；官方发送端不请求校验，仍按原逻辑立即转正
                            val saveStream = saveTargetWriter.openSaveStream(fileItem, saveTarget, deferCommit = deferredCommit) { getAutoCategorizeMedia() }
                            saveStream.buffered(RECEIVE_WRITE_BUFFER_SIZE).use { fos ->
                                val channel = call.receiveChannel()
                                // 每个文件独立一只速率表：窗口与低通状态不跨文件累积
                                val rateMeter = TransferRateMeter()
                                var lastPublishMs = System.currentTimeMillis()
                                rateMeter.sample(lastPublishMs, 0L)

                                // 读侧只管收包与发布进度，落盘/摘要/文本缓冲交给独立写协程（见 pipeUploadBody）
                                pipeUploadBody(
                                    channel = channel,
                                    sink = fos,
                                    onBytesReceived = { received ->
                                        fileItem.bytesTransferred = received
                                        val now = System.currentTimeMillis()
                                        session.lastActiveTime = now
                                        if (session.status == TransferStatus.Canceled) {
                                            throw kotlinx.coroutines.CancellationException("Transfer session canceled by receiver")
                                        }
                                        // 进度与回调按 SAMPLE_INTERVAL_MS 节流：发布得越密，速率读数抖得越厉害
                                        if (now - lastPublishMs >= TransferRateMeter.SAMPLE_INTERVAL_MS) {
                                            lastPublishMs = now
                                            // 文件行用短窗瞬时速率保持跟手；会话级用累计平均压住抖动（与官方口径一致）
                                            fileItem.speed = rateMeter.sample(now, received)
                                            session.speed = rateMeter.averageSpeed(now, received)
                                            session.transferredBytes = session.files.sumOf { it.bytesTransferred }
                                            if (fileItem.size > 0) {
                                                fileItem.progress = (received.toFloat() / fileItem.size).coerceIn(0f, 1f)
                                            }
                                            onSessionUpdated(session)
                                        }
                                    },
                                    onChunk = { bytes, length ->
                                        textBuffer?.write(bytes, 0, length)
                                        digest?.update(bytes, 0, length)
                                    },
                                )

                                // 收尾用全程平均速率：文件小到一个采样点都没有时也不会显示 0 B/s
                                val finishedAt = System.currentTimeMillis()
                                if (fileItem.size > 0) {
                                    fileItem.progress = (fileItem.bytesTransferred.toFloat() / fileItem.size).coerceIn(0f, 1f)
                                }
                                val finalSpeed = rateMeter.finish(finishedAt, fileItem.bytesTransferred)
                                fileItem.speed = finalSpeed
                                session.speed = finalSpeed
                                session.transferredBytes = session.files.sumOf { it.bytesTransferred }
                                onSessionUpdated(session)
                            }
                            if (textBuffer != null && textBuffer.size() > 0) {
                                fileItem.textContent = textBuffer.toString(Charsets.UTF_8.name())
                            }
                            digest?.digest()?.let { Sha256.hex(it) }
                        }

                    // 声明了大小却与实际收到字节不一致：删除残文件并按请求错误处理
                    if (!isReceivedSizeConsistent(fileItem.size, fileItem.bytesTransferred)) {
                        saveTargetWriter.deleteSavedFile(fileItem, saveTarget)
                        finishUploadFile(session, sessionId, fileItem, TransferStatus.Failed, "SIZE_MISMATCH")
                        call.respond(HttpStatusCode.BadRequest, "SIZE_MISMATCH")
                        return@post
                    }

                    // 发送方声明了 sha256 且校验失败：删除已写入文件并按规范回 422
                    if (fileItem.expectedSha256 != null && fileItem.expectedSha256 != checksum) {
                        saveTargetWriter.deleteSavedFile(fileItem, saveTarget)
                        finishUploadFile(session, sessionId, fileItem, TransferStatus.Failed, "CHECKSUM_MISMATCH")
                        call.respond(HttpStatusCode.UnprocessableEntity, "CHECKSUM_MISMATCH")
                        return@post
                    }

                    if (deferredCommit) {
                        // 发送方要求回报摘要：文件暂存未转正，等发送方确认一致后再 commit，否则 reject 或保鲜期清理
                        val reportedSha256 = checksum ?: error("checksum digest unavailable")
                        val deferredWrite =
                            saveTargetWriter.captureDeferredWrite(fileItem, saveTarget)
                                ?: error("Deferred upload did not retain its saved file")
                        val registered =
                            receiveConcurrencyGuard.completeUpload(
                                isCurrent = { isCurrentUpload(sessionId, fileId, token, session, fileItem, attemptId) },
                                publish = {
                                    pendingUploads.register(
                                        PendingUploads.Entry(
                                            sessionId = sessionId,
                                            fileId = fileId,
                                            token = token,
                                            attemptId = attemptId,
                                            deviceIp = session.device.ip,
                                            createdAt = System.currentTimeMillis(),
                                            commitAction = deferredWrite::commit,
                                            discardAction = deferredWrite::discard,
                                        ),
                                    )
                                },
                                complete = {},
                                discard = { pendingUploads.discardForFile(sessionId, fileId, attemptId) },
                            )
                        if (!registered) {
                            call.respond(HttpStatusCode.Forbidden, mapOf("message" to ProtocolMessages.CANCELED_BY_RECEIVER))
                            return@post
                        }
                        uploadSuccessHeaders(
                            httpVersion = call.request.origin.version,
                            reportedSha256 = reportedSha256,
                            deferredCommit = true,
                        ).forEach { (name, value) ->
                            call.response.header(name, value)
                        }
                        call.respond(HttpStatusCode.OK, mapOf("message" to "File uploaded, awaiting checksum confirmation"))
                        return@post
                    }

                    var notifyTerminalNow = false
                    val completed =
                        receiveConcurrencyGuard.completeUpload(
                            isCurrent = { isCurrentUpload(sessionId, fileId, token, session, fileItem, attemptId) },
                            publish = {
                                if (saveTarget is SaveTarget.MediaStoreTarget && !saveTargetWriter.confirmMediaStoreWrite(fileItem)) {
                                    error("Failed to publish the received file")
                                }
                            },
                            complete = {
                                notifyTerminalNow = updateUploadFileLocked(session, sessionId, fileItem, TransferStatus.Completed, null)
                            },
                            discard = { saveTargetWriter.deleteSavedFile(fileItem, saveTarget) },
                        )
                    if (!completed) {
                        call.respond(HttpStatusCode.Forbidden, mapOf("message" to ProtocolMessages.CANCELED_BY_RECEIVER))
                        return@post
                    }
                    onSessionUpdated(session)
                    notifyTerminalIfIdle(sessionId, notifyTerminalNow)

                    uploadSuccessHeaders(
                        httpVersion = call.request.origin.version,
                        // 旧版发送方（"1"）只要求回报摘要，仍需在响应头里给出实际摘要
                        reportedSha256 = checksum.takeIf { requestChecksumDigest },
                    ).forEach { (name, value) ->
                        call.response.header(name, value)
                    }
                    // 协议 §4.3：成功上传返回 200 空 body
                    call.respond(HttpStatusCode.OK)
                } catch (e: Throwable) {
                    pendingUploads.discardForFile(sessionId, fileId, attemptId)
                    saveTargetWriter.deleteSavedFile(fileItem, saveTarget)
                    if (session.status == TransferStatus.Canceled) {
                        finishUploadFile(session, sessionId, fileItem, TransferStatus.Canceled, null)
                        runCatching {
                            call.respond(
                                HttpStatusCode.Forbidden,
                                mapOf("message" to ProtocolMessages.CANCELED_BY_RECEIVER),
                            )
                        }
                    } else {
                        Log.w(TAG, "upload failed for '${fileItem.name}'", e)
                        val failureMessage = e.message ?: "Upload failed"
                        finishUploadFile(session, sessionId, fileItem, TransferStatus.Failed, failureMessage)
                        call.respond(HttpStatusCode.InternalServerError, mapOf("message" to failureMessage))
                    }
                } finally {
                    receiveConcurrencyGuard.releaseUpload(sessionId, fileId)
                    if (receiveConcurrencyGuard.finishWork(sessionId)) {
                        notifyTerminalIfIdle(sessionId, notifyNow = true)
                    }
                }
            }

            post(LocalSendRoutes.CANCEL) {
                val sessionId = call.request.queryParameters["sessionId"]
                val remoteIp = call.request.origin.remoteHost
                var canceledSession: TransferSession? = null
                var canceledReservedFileIds = emptySet<String>()
                var notifyTerminalNow = false
                val wasPendingApproval =
                    receiveConcurrencyGuard.withSessionState {
                        // 等待审批的会话：上游允许不带 sessionId，仅按来源 IP 匹配，取消应立即结束挂起的审批
                        val target = findPendingCancelTarget(activeSessions.values, sessionId, remoteIp)
                        val matchedPending = target != null
                        val active = target ?: sessionId?.let { activeSessions[it] }
                        if (active == null || !WebShareHtmlRenderer.isSameIp(remoteIp, active.device.ip)) {
                            false
                        } else {
                            canceledReservedFileIds =
                                pendingUploads.inFlightFileIds(active.sessionId) +
                                checksumDecisionReservations.filter { it.sessionId == active.sessionId }.map { it.fileId }
                            activeSessions.remove(active.sessionId)
                            sessionTokens.remove(active.sessionId)
                            active.status = TransferStatus.Canceled
                            active.endTime = System.currentTimeMillis()
                            active.files.forEach { file ->
                                if (file.status != TransferStatus.Completed && file.id !in canceledReservedFileIds) {
                                    file.status = TransferStatus.Canceled
                                }
                            }
                            uploadAttemptIds.keys.removeIf { it.sessionId == active.sessionId && it.fileId !in canceledReservedFileIds }
                            canceledSession = active
                            notifyTerminalNow = receiveConcurrencyGuard.markTerminal(active.sessionId)
                            matchedPending
                        }
                    }

                val canceled = canceledSession
                if (canceled != null) {
                    // work 计数与状态门控已阻止新的落盘/注册；先移除现存 pending，再通知界面。
                    pendingUploads.discardSession(canceled.sessionId, canceledReservedFileIds)
                    if (wasPendingApproval) onCancelReceived(canceled.sessionId, remoteIp)
                    onSessionUpdated(canceled)
                    notifyTerminalIfIdle(canceled.sessionId, notifyTerminalNow)
                } else if (sessionId != null) {
                    // 会话不在本机（对端取消其接收会话）：上游发 CancelReceived 事件，让应用停止对应的外发传输
                    onCancelReceived(sessionId, remoteIp)
                }
                call.respond(HttpStatusCode.OK)
            }

            // 自定义扩展：发送方确认摘要一致后转正 / 不一致时丢弃临时文件
            post(LocalSendRoutes.CHECKSUM_COMMIT) {
                resolveChecksumDecision(call, commit = true)
            }
            post(LocalSendRoutes.CHECKSUM_REJECT) {
                resolveChecksumDecision(call, commit = false)
            }
            // 自定义扩展：查询本次文件的确认结果，供发送方在确认请求超时时区分“确实失败”与“状态未知”
            get(LocalSendRoutes.CHECKSUM_STATUS) {
                resolveChecksumStatus(call)
            }
        }
    }

    /** 已鉴权的确认类请求作用域：会话已结束时 session/fileItem 为空，仅保留幂等结果。 */
    private class ChecksumRequestScope(
        val sessionId: String,
        val fileId: String,
        val token: String,
        val session: TransferSession?,
        val fileItem: FileItem?,
        val attemptId: PendingUploads.AttemptId?,
    )

    /**
     * 确认/丢弃/查询接口的统一鉴权：只接受 sessionId + fileId + token，并校验来源 IP。
     * 绝不接受路径参数，待清理的文件由服务端登记的临时句柄决定，避免伪造请求删除任意文件。
     * 会话已结束后仍凭原 token + 原设备 IP 放行，使确认结果可重放查询。
     */
    private suspend fun authorizeChecksumRequest(call: ApplicationCall): ChecksumRequestScope? {
        val sessionId = call.request.queryParameters["sessionId"]
        val fileId = call.request.queryParameters["fileId"]
        val token = call.request.queryParameters["token"]
        if (sessionId == null || fileId == null || token == null) {
            call.respond(HttpStatusCode.BadRequest, "Missing sessionId, fileId or token")
            return null
        }

        val requestIp = call.request.origin.remoteHost
        val liveScope =
            receiveConcurrencyGuard.withSessionState {
                val session = activeSessions[sessionId] ?: return@withSessionState null
                if (sessionTokens[sessionId]?.get(fileId) != token || !WebShareHtmlRenderer.isSameIp(requestIp, session.device.ip)) {
                    return@withSessionState null
                }
                val fileItem = session.files.firstOrNull { it.id == fileId }
                val attemptId = pendingUploads.currentAttemptId(sessionId, fileId, token)
                ChecksumRequestScope(sessionId, fileId, token, session, fileItem, attemptId)
            }
        if (liveScope != null) {
            if (liveScope.fileItem == null) {
                call.respond(HttpStatusCode.NotFound, "File metadata not found in session")
                return null
            }
            return liveScope
        }

        val owner = pendingUploads.decisionOwner(sessionId, fileId, token)
        if (owner == null) {
            if (activeSessions[sessionId] != null) {
                call.respond(HttpStatusCode.Forbidden, "Invalid token or IP address")
            } else {
                call.respond(HttpStatusCode.NotFound, "Pending upload not found")
            }
            return null
        }
        if (!WebShareHtmlRenderer.isSameIp(requestIp, owner.ownerIp)) {
            call.respond(HttpStatusCode.Forbidden, "Invalid token or IP address")
            return null
        }
        return ChecksumRequestScope(sessionId, fileId, token, null, null, owner.attemptId)
    }

    private suspend fun resolveChecksumDecision(
        call: ApplicationCall,
        commit: Boolean,
    ) {
        val scope = authorizeChecksumRequest(call) ?: return
        val key = PendingUploads.Key(scope.sessionId, scope.fileId)
        var workStarted = false
        val start =
            receiveConcurrencyGuard.withSessionState {
                val attemptId = scope.attemptId ?: return@withSessionState PendingUploads.ReserveResult.Missing
                val session = scope.session
                val allowNewDecision =
                    session != null &&
                        activeSessions[scope.sessionId] === session &&
                        session.status == TransferStatus.InProgress &&
                        sessionTokens[scope.sessionId]?.get(scope.fileId) == scope.token &&
                        isCurrentUploadAttempt(scope.sessionId, scope.fileId, scope.token, attemptId)
                val result =
                    if (commit) {
                        pendingUploads.reserveCommit(scope.sessionId, scope.fileId, scope.token, attemptId, allowNewDecision)
                    } else {
                        pendingUploads.reserveReject(scope.sessionId, scope.fileId, scope.token, attemptId, allowNewDecision)
                    }
                if (result is PendingUploads.ReserveResult.Reserved && result.reservation.executor) {
                    checksumDecisionReservations.add(key)
                    workStarted = receiveConcurrencyGuard.beginWork(scope.sessionId)
                }
                result
            }

        val reservation =
            when (start) {
                is PendingUploads.ReserveResult.Reserved -> start.reservation
                is PendingUploads.ReserveResult.Resolved -> return respondChecksumDecision(call, commit, start.state)
                PendingUploads.ReserveResult.Conflict -> return call.respond(HttpStatusCode.Conflict, "Conflicting checksum decision")
                PendingUploads.ReserveResult.Missing -> return respondChecksumDecision(call, commit, null)
            }
        if (!reservation.executor) {
            respondChecksumDecision(call, commit, pendingUploads.await(reservation).state)
            return
        }

        var state: CommitState? = null
        var sessionUpdated = false
        var notifyTerminalNow = false
        try {
            // Once accepted, the receiver's decision outlives the request that submitted it.
            state = withContext(NonCancellable + Dispatchers.IO) { pendingUploads.execute(reservation).state }
        } finally {
            receiveConcurrencyGuard.withSessionState {
                try {
                    val resolvedState =
                        pendingUploads.resolvedState(scope.sessionId, scope.fileId, scope.token, reservation.attemptId)
                            ?: state
                    state = resolvedState
                    val session = scope.session
                    val fileItem = scope.fileItem
                    val isCurrentAttempt = isCurrentUploadAttempt(scope.sessionId, scope.fileId, scope.token, reservation.attemptId)
                    if (isCurrentAttempt &&
                        session != null &&
                        fileItem != null &&
                        session.files.any { it === fileItem && it.id == scope.fileId } &&
                        resolvedState in setOf(CommitState.COMMITTED, CommitState.DISCARDED)
                    ) {
                        val status = if (resolvedState == CommitState.COMMITTED) TransferStatus.Completed else TransferStatus.Failed
                        val error =
                            if (status == TransferStatus.Completed) {
                                null
                            } else if (commit) {
                                context.getString(R.string.msg_checksum_commit_failed_receiver)
                            } else {
                                context.getString(R.string.msg_checksum_discarded_mismatch)
                            }
                        if (fileItem.status != status || fileItem.error != error) {
                            fileItem.status = status
                            fileItem.error = error
                            if (status == TransferStatus.Completed) {
                                fileItem.progress = 1f
                                fileItem.bytesTransferred = fileItem.size
                            } else {
                                fileItem.progress = 0f
                            }
                            if (activeSessions[scope.sessionId] === session) {
                                notifyTerminalNow = checkSessionFinished(session, scope.sessionId)
                            }
                            sessionUpdated = true
                        }
                        if (activeSessions[scope.sessionId] !== session) {
                            uploadAttemptIds.remove(key, reservation.attemptId)
                        }
                    }
                } finally {
                    checksumDecisionReservations.remove(key)
                    if (workStarted && receiveConcurrencyGuard.finishWork(scope.sessionId)) {
                        notifyTerminalNow = true
                    }
                }
            }
            try {
                if (sessionUpdated) scope.session?.let(onSessionUpdated)
            } finally {
                notifyTerminalIfIdle(scope.sessionId, notifyTerminalNow)
            }
        }
        respondChecksumDecision(call, commit, state)
    }

    private suspend fun respondChecksumDecision(
        call: ApplicationCall,
        commit: Boolean,
        state: CommitState?,
    ) {
        when {
            commit && state == CommitState.COMMITTED -> call.respond(HttpStatusCode.OK, mapOf("state" to "committed"))
            commit && state == CommitState.DISCARDED -> call.respond(HttpStatusCode.InternalServerError, mapOf("state" to "discarded"))
            !commit && state == CommitState.DISCARDED -> call.respond(HttpStatusCode.OK, mapOf("state" to "discarded"))
            !commit && state == CommitState.COMMITTED -> call.respond(HttpStatusCode.Conflict, "Already committed")
            else -> call.respond(HttpStatusCode.NotFound, "Pending upload not found")
        }
    }

    private suspend fun resolveChecksumStatus(call: ApplicationCall) {
        val scope = authorizeChecksumRequest(call) ?: return
        val state = withContext(Dispatchers.IO) { pendingUploads.state(scope.sessionId, scope.fileId, scope.token) }
        val name = state?.name?.lowercase() ?: "unknown"
        call.response.header(ChecksumHeaders.STATE, name)
        call.respond(HttpStatusCode.OK, mapOf("state" to name))
    }

    companion object {
        private const val TAG = "LocalSendServer"
        private const val WEB_SHARE_PIN_COOKIE = "localsend_web_pin"
        private const val WEB_SHARE_PIN_TOKEN_BYTES = 32
        private const val MAX_WEB_SHARE_PIN_SESSIONS = 256
        private const val WEB_SHARE_PIN_SESSION_TTL_MS = 12 * 60 * 60 * 1000L
        private const val WEB_SHARE_PIN_COOKIE_MAX_AGE_SECONDS = 12 * 60 * 60

        /** prepare-upload 被拒时的 403 文案：主动取消与显式拒绝必须可区分，发送方据此选择提示语义。 */
        internal fun prepareUploadRejectionMessage(canceledByReceiver: Boolean): String = if (canceledByReceiver) ProtocolMessages.CANCELED_BY_RECEIVER else ProtocolMessages.DECLINED_BY_USER

        val FORBIDDEN_HTTP2_HEADERS =
            setOf(
                "connection",
                "keep-alive",
                "proxy-connection",
                "transfer-encoding",
                "upgrade",
            )

        fun getUploadResponseHeaders(httpVersion: String?): Map<String, String> {
            val isHttp2 = httpVersion?.contains("2") == true
            return if (isHttp2) {
                emptyMap()
            } else {
                mapOf(HttpHeaders.Connection to "keep-alive")
            }
        }

        /**
         * 上传成功响应头：在原有 Connection 处理之上，仅在发送方请求回报时附带实际落盘摘要；
         * [deferredCommit] 为 true 时额外标记“文件暂存未转正”，发送方须再确认。
         * 这是加载式扩展，不改公开协议字段；不认识该响应头的发送方会直接忽略。
         */
        internal fun uploadSuccessHeaders(
            httpVersion: String?,
            reportedSha256: String?,
            deferredCommit: Boolean = false,
        ): Map<String, String> =
            getUploadResponseHeaders(httpVersion) +
                (if (reportedSha256 != null) mapOf(ChecksumHeaders.RESPONSE to reportedSha256) else emptyMap()) +
                (if (deferredCommit) mapOf(ChecksumHeaders.PENDING to "1") else emptyMap())

        data class PrepareUploadDecision(
            val shouldRespondNoContent: Boolean,
            val tokenMap: Map<String, String>,
            val isSessionCompletedImmediately: Boolean,
        )

        /**
         * 判定 FileDto 是否为完全内联于 preview 的纯文本消息。
         * 只有当 preview 字节数完全等于文件 declared size，且符合文本类型与大小约束时才为 true。
         */
        fun isInlineTextMessage(dto: org.localsend.miuix.model.FileDto): Boolean {
            val preview = dto.preview ?: return false
            // 规范写法为 text/* MIME；裸 "text" 是旧版客户端的枚举名，保留兼容
            val isTextMime =
                dto.fileType.equals("text", ignoreCase = true) ||
                    dto.fileType.startsWith("text/", ignoreCase = true)
            if (!isTextMime) return false
            val previewBytes = preview.toByteArray(Charsets.UTF_8).size.toLong()
            return previewBytes == dto.size && dto.size <= org.localsend.miuix.model.MAX_INLINE_TEXT_SIZE
        }

        fun calculateEffectiveTotalBytes(
            files: List<FileItem>,
            allowedFileIds: Set<String>? = null,
        ): Long =
            if (allowedFileIds != null) {
                files.filter { allowedFileIds.contains(it.id) }.sumOf { it.size }
            } else {
                files.sumOf { it.size }
            }

        /**
         * 依据 LocalSend 协议 §4.1 与配置，决定 prepare-upload 响应及各文件项的 Upload Token 与生命周期。
         */
        fun resolvePrepareUploadDecision(
            files: List<FileItem>,
            saveTextAsFile: Boolean,
            allowedFileIds: Set<String>? = null,
        ): PrepareUploadDecision {
            val effectiveFiles =
                if (allowedFileIds != null) {
                    files.filter { allowedFileIds.contains(it.id) }
                } else {
                    files
                }

            if (allowedFileIds != null) {
                files.filterNot { allowedFileIds.contains(it.id) }.forEach {
                    it.status = TransferStatus.Canceled
                }
            }

            val hasBinaryFiles = effectiveFiles.any { !it.isTextMessage }

            if (!saveTextAsFile && !hasBinaryFiles && effectiveFiles.isNotEmpty()) {
                // 场景 1：全为纯文本消息，且未开启保存为文件。
                // 按照 LocalSend 协议规范 §4.1 直接响应 204 No Content，不分发 token，本地直接标记为已完成
                effectiveFiles.forEach { item ->
                    item.status = TransferStatus.Completed
                    item.bytesTransferred = item.size
                    item.progress = 1f
                }
                return PrepareUploadDecision(
                    shouldRespondNoContent = true,
                    tokenMap = emptyMap(),
                    isSessionCompletedImmediately = true,
                )
            }

            // 场景 2：混合传输或开启了 saveTextAsFile
            val tokenMap = mutableMapOf<String, String>()
            effectiveFiles.forEach { item ->
                if (item.isTextMessage && !saveTextAsFile) {
                    // 混合传输中未开启保存的纯文本项：直接标记完成，不分配 token
                    item.status = TransferStatus.Completed
                    item.bytesTransferred = item.size
                    item.progress = 1f
                } else {
                    // 普通二进制文件或开启了保存为文件的纯文本项：分配 token 进行正常上传
                    tokenMap[item.id] = item.token ?: item.id
                }
            }

            return PrepareUploadDecision(
                shouldRespondNoContent = false,
                tokenMap = tokenMap,
                isSessionCompletedImmediately = false,
            )
        }
    }
}

/** 落盘写缓冲：不小于块大小，整块写入直接透传，不再多拷贝一次。 */
private const val RECEIVE_WRITE_BUFFER_SIZE = 512 * 1024

/** 上传是否仍可写入：仅 Completed/Canceled 拒绝重放，Failed/InProgress 保留断线重试能力。 */
internal fun isUploadFileAcceptable(status: TransferStatus): Boolean = status != TransferStatus.Completed && status != TransferStatus.Canceled

/** pending（等待审批）取消匹配：来源 IP 必须一致；sessionId 为空时匹配该 IP 的任一 pending 会话。 */
internal fun findPendingCancelTarget(
    sessions: Collection<TransferSession>,
    sessionId: String?,
    remoteIp: String,
): TransferSession? =
    sessions.firstOrNull { session ->
        session.status == TransferStatus.WaitingApproval &&
            WebShareHtmlRenderer.isSameIp(remoteIp, session.device.ip) &&
            (sessionId == null || session.sessionId == sessionId)
    }

/** 协议 §5.3：attachment + 百分号编码文件名（空格编码为 %20，去掉引号与路径分隔符）。 */
internal fun attachmentContentDisposition(fileName: String): String {
    val sanitized = fileName.replace('/', '-').replace("\"", "")
    val encoded = URLEncoder.encode(sanitized, "UTF-8").replace("+", "%20")
    return "attachment; filename=\"$encoded\""
}
