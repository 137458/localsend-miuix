package org.localsend.miuix.manager

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.localsend.miuix.R
import org.localsend.miuix.core.AppJson
import org.localsend.miuix.core.NetworkConstants
import org.localsend.miuix.discovery.DeviceDirectory
import org.localsend.miuix.discovery.FavoriteDevice
import org.localsend.miuix.discovery.FavoriteStore
import org.localsend.miuix.history.HistoryStore
import org.localsend.miuix.model.AppSettings
import org.localsend.miuix.model.Device
import org.localsend.miuix.model.DeviceType
import org.localsend.miuix.model.FileItem
import org.localsend.miuix.model.HistoryFileEntry
import org.localsend.miuix.model.MainTabs
import org.localsend.miuix.model.SaveTarget
import org.localsend.miuix.model.ShareSession
import org.localsend.miuix.model.TransferHistoryItem
import org.localsend.miuix.model.TransferSession
import org.localsend.miuix.model.TransferStatus
import org.localsend.miuix.network.ChecksumPlan
import org.localsend.miuix.network.DiscoveryService
import org.localsend.miuix.network.FingerprintTrust
import org.localsend.miuix.network.IncomingDecision
import org.localsend.miuix.network.InfoProbe
import org.localsend.miuix.network.LocalSendClient
import org.localsend.miuix.network.LocalSendServer
import org.localsend.miuix.network.NetworkUtils
import org.localsend.miuix.network.TargetPinRequiredException
import org.localsend.miuix.network.TlsStore
import org.localsend.miuix.network.WebShareHtmlRenderer
import org.localsend.miuix.notification.TransferNotifier
import org.localsend.miuix.service.ForegroundServiceFailure
import org.localsend.miuix.service.ForegroundServiceFailureReason
import org.localsend.miuix.service.TransferServiceFailureBus
import org.localsend.miuix.transfer.TransferOutcome
import org.localsend.miuix.transfer.cumulativeAverageSpeed
import org.localsend.miuix.transfer.pendingFilesAfterSend
import org.localsend.miuix.updates.UpdateDomain
import org.localsend.miuix.util.AutoFinishPolicy
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class LocalSendManager(
    private val context: Context,
) {
    init {
        instance = this
        TlsStore.init(context)
    }

    private val json = AppJson.default
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val started = AtomicBoolean(false)
    private val deviceDirectory =
        DeviceDirectory(
            primaryIp = {
                // 同网段优选依据的本机 IP 与发现层共用白/黑名单过滤（惰性求值）
                filteredLocalIps().firstOrNull { it != "127.0.0.1" }
            },
        )
    private val sessionLifecycle = SessionLifecycleRegistry()
    private val remoteSessionIds = ConcurrentHashMap<String, String>()
    private val remoteSessionDevices = ConcurrentHashMap<String, Device>()

    // 会话快照发布节流状态：上次发布时间与当时的会话状态（状态一变立即放行，不压在节流窗口里）
    private val snapshotPublishAtMs = ConcurrentHashMap<String, Long>()
    private val snapshotPublishStatus = ConcurrentHashMap<String, TransferStatus>()

    /** 发送方向会话速率的计时起点（首个进度回调的 elapsedRealtime）；终结态随快照闸门一起清理。 */
    private val sendRateAnchors = ConcurrentHashMap<String, Long>()

    // 默认保存位置说明：公共 Download/LocalSend（通过 MediaStore 写入，Android 10+ 免存储权限）
    private val defaultDownloadPath: String by lazy {
        Environment.DIRECTORY_DOWNLOADS + "/LocalSend"
    }

    private val prefs = context.getSharedPreferences(org.localsend.miuix.core.PreferenceKeys.PREF_NAME, Context.MODE_PRIVATE)

    // 从持久化恢复设置；别名首次生成后即固化，避免冷启动每次都随机更换。
    private val initialAlias = resolveInitialAlias(prefs)

    // 设备类型从未被用户设置过时按真实屏幕形态取默认值：宽度 ≥600dp 视为平板（与 AppIcons.localDeviceIcon 阈值一致）
    private val screenIsTablet = context.resources.configuration.screenWidthDp >= 600

    private val _settings =
        MutableStateFlow(loadSettings(prefs, initialAlias, defaultDownloadPath, isTablet = screenIsTablet))
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    // 进程级更新域：下载状态跨弹窗/更新页共享，prompted 仅存内存
    val updates = UpdateDomain(context, scope)

    private val favoriteStore = FavoriteStore(File(context.filesDir, FavoriteStore.FILENAME))
    private val _favoriteDevices = MutableStateFlow<List<FavoriteDevice>>(favoriteStore.load())
    val favoriteDevices: StateFlow<List<FavoriteDevice>> = _favoriteDevices.asStateFlow()

    private val _nearbyDevices = MutableStateFlow<List<Device>>(emptyList())
    val nearbyDevices: StateFlow<List<Device>> = _nearbyDevices.asStateFlow()

    private val _selectedFiles = MutableStateFlow<List<FileItem>>(emptyList())
    val selectedFiles: StateFlow<List<FileItem>> = _selectedFiles.asStateFlow()

    private val historyStore = HistoryStore(File(context.filesDir, HistoryStore.FILENAME))
    private val historyPersistenceOrder = HistoryPersistenceOrder<List<TransferHistoryItem>>()

    private fun persistHistory(items: List<TransferHistoryItem>) {
        val revision = historyPersistenceOrder.request()
        scope.launch(Dispatchers.IO) {
            try {
                historyPersistenceOrder.writeIfLatest(revision) {
                    historyStore.persist(items)
                }
            } catch (_: Exception) {
            }
        }
    }

    private val _pendingIncomingSession = MutableStateFlow<TransferSession?>(null)
    val pendingIncomingSession: StateFlow<TransferSession?> = _pendingIncomingSession.asStateFlow()

    private val _activeSessions = MutableStateFlow<List<TransferSession>>(emptyList())
    val activeSessions: StateFlow<List<TransferSession>> = _activeSessions.asStateFlow()

    // 服务端真实监听端口（0 = 未启动）。端口被占用顺延时此处与设置项一致，界面据此生成链接而非使用请求值
    private val _serverPort = MutableStateFlow(0)
    val serverPort: StateFlow<Int> = _serverPort.asStateFlow()

    private val _localIpAddresses = MutableStateFlow(NetworkUtils.getLocalIpAddresses())
    val localIpAddresses: StateFlow<List<String>> = _localIpAddresses.asStateFlow()
    private var defaultNetworkCallback: ConnectivityManager.NetworkCallback? = null

    private val _transferHistory = MutableStateFlow<List<TransferHistoryItem>>(emptyList())
    val transferHistory: StateFlow<List<TransferHistoryItem>> = _transferHistory.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    // 传输过程中的一次性提示（如"对方拒绝接收"、"已自动复制文本"），UI 读取后清空
    private val _sessionMessage = MutableStateFlow<String?>(null)
    val sessionMessage: StateFlow<String?> = _sessionMessage.asStateFlow()

    // Web Share：当前正在共享给它人浏览器下载的文件会话；空即未共享
    private val _shares = MutableStateFlow<List<ShareSession>>(emptyList())
    val shares: StateFlow<List<ShareSession>> = _shares.asStateFlow()

    // 外部 Intent（如分享或打开文件）驱动的主界面 Tab 切换请求（0: 首页, 1: 传输历史, 2: 设置），消费后置空
    private val _requestedTabIndex = MutableStateFlow<Int?>(null)
    val requestedTabIndex: StateFlow<Int?> = _requestedTabIndex.asStateFlow()

    // 传输历史一键重发时关联的目标设备，回到首页时可置顶展示并支持一键发起传输
    private val _targetResendDevice = MutableStateFlow<Device?>(null)
    val targetResendDevice: StateFlow<Device?> = _targetResendDevice.asStateFlow()

    fun clearTargetResendDevice() {
        _targetResendDevice.value = null
    }

    private val recentIpStore = RecentIpStore(context)

    // 手动输入 IP 历史记录（最多保留最近 5 个不同 IP）
    private val _recentManualIps = MutableStateFlow<List<String>>(recentIpStore.load())
    val recentManualIps: StateFlow<List<String>> = _recentManualIps.asStateFlow()

    fun addRecentIp(ip: String) {
        _recentManualIps.update { current ->
            recentIpStore.add(ip, current)
        }
    }

    fun requestNavigateToTab(index: Int) {
        _requestedTabIndex.value = index
    }

    fun consumeRequestedTab() {
        _requestedTabIndex.value = null
    }

    private val incomingApprovalDeferreds = ConcurrentHashMap<String, CompletableDeferred<IncomingDecision>>()
    private val notifiedIncoming = ConcurrentHashMap.newKeySet<String>()

    /** 串行化服务端重启（改端口 / 改 HTTPS 都会重启），避免两次变更并行时互相覆盖端口回写。 */
    private val serverRestartMutex = Mutex()

    private val discoveryService =
        DiscoveryService(
            context = context,
            scope = scope,
            getLocalDevice = { getLocalDevice() },
            onDeviceDiscovered = { device ->
                upsertDevice(device)
            },
            getMulticastGroup = { _settings.value.multicastGroup },
            getDiscoveryTimeoutSeconds = { _settings.value.discoveryTimeout },
            getNetworkWhitelist = { _settings.value.networkWhitelist },
            getNetworkBlacklist = { _settings.value.networkBlacklist },
        )

    private val targetDevicePins = java.util.concurrent.ConcurrentHashMap<String, String>()

    private val outgoingPinPromptSlot = PinPromptSlot()
    private val outgoingPinDeferreds = ConcurrentHashMap<String, CompletableDeferred<String?>>()
    val pendingTargetPinPrompt: StateFlow<PinPromptRequest?> = outgoingPinPromptSlot.state

    private val client =
        LocalSendClient(
            context = context,
            getLocalDevice = { getLocalDevice() },
        )

    private val server =
        LocalSendServer(
            context = context,
            scope = scope,
            getPort = { _settings.value.port },
            getLocalDevice = { getLocalDevice() },
            isQuickSave = { _settings.value.quickSave },
            isQuickSaveFavoritesOnly = { _settings.value.quickSaveFromFavorites },
            isFavoriteDevice = { device -> isFavorite(device) },
            getSaveTarget = { getSaveTarget() },
            getPin = { _settings.value.pin },
            getUseHttps = { _settings.value.useHttps },
            getShares = { _shares.value },
            onDeviceDiscovered = { device ->
                upsertDevice(device)
            },
            onIncomingRequest = { session ->
                val deferred = CompletableDeferred<IncomingDecision>()
                val canWaitForApproval =
                    sessionLifecycle.runIfActive(session.sessionId) {
                        incomingApprovalDeferreds[session.sessionId] = deferred
                        _pendingIncomingSession.value = session
                    }
                if (!canWaitForApproval) {
                    IncomingDecision.Rejected
                } else {
                    try {
                        withTimeoutOrNull(60_000L) { deferred.await() } ?: IncomingDecision.Rejected
                    } finally {
                        _pendingIncomingSession.update { current ->
                            clearPendingSessionIfMatches(current, session.sessionId) { it.sessionId }
                        }
                        incomingApprovalDeferreds.remove(session.sessionId, deferred)
                    }
                }
            },
            onSessionUpdated = { session ->
                if (session.isIncoming && !isTerminal(session.status)) {
                    sessionLifecycle.register(session.sessionId, workerActive = true)
                }
                handleSessionUpdate(session)
            },
            onSessionWorkFinished = { sessionId ->
                if (sessionLifecycle.finishWorker(sessionId)) cleanupSessionTracking(sessionId)
            },
            onCancelReceived = { sessionId, remoteIp ->
                handleCancelReceived(sessionId, remoteIp)
            },
            getSaveTextAsFile = { _settings.value.saveTextAsFile },
            getAutoCategorizeMedia = { _settings.value.autoCategorizeMedia },
        )

    fun start() {
        if (!started.compareAndSet(false, true)) {
            onResume()
            return
        }
        startLocalIpAddressMonitoring()
        historyPersistenceOrder.beginLoad()
        foregroundServiceFailureJob =
            scope.launch {
                TransferServiceFailureBus.shared.events.collect(::handleForegroundServiceFailure)
            }
        scope.launch(Dispatchers.IO) {
            val history = historyStore.load()
            historyPersistenceOrder.completeLoad(
                loaded = history,
                apply = { _transferHistory.value = it },
                persist = ::persistHistory,
            )
            server.start()
            syncBoundPortFromServer()
            discoveryService.start()
            preloadInstalledApps()
            startDevicePruneLoop()
        }
    }

    /** 局域网长时间无广播时，离线设备不会因收包而被动清理，这里按 TTL 周期剔除。 */
    private fun startDevicePruneLoop() {
        devicePruneJob?.cancel()
        devicePruneJob =
            scope.launch(Dispatchers.IO) {
                while (isActive) {
                    delay(DEVICE_PRUNE_INTERVAL_MS)
                    val pruned = deviceDirectory.prune()
                    if (pruned.size != _nearbyDevices.value.size) {
                        _nearbyDevices.value = pruned
                    }
                }
            }
    }

    fun onResume() {
        refreshLocalIpAddresses()
        scope.launch(Dispatchers.IO) {
            server.ensureStarted()
            discoveryService.ensureStarted()
            discoveryService.sendAnnouncement()
        }
    }

    private val foregroundServiceSessionTracker = ForegroundServiceSessionTracker()
    private var foregroundServiceRetryJob: Job? = null
    private var foregroundServiceRetryCount = 0
    private var foregroundServiceFailureJob: Job? = null

    private var devicePruneJob: Job? = null

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        stopLocalIpAddressMonitoring()
        discoveryService.stop()
        server.stop()
        devicePruneJob?.cancel()
        devicePruneJob = null
        foregroundServiceRetryJob?.cancel()
        foregroundServiceRetryJob = null
        foregroundServiceRetryCount = 0
        foregroundServiceFailureJob?.cancel()
        foregroundServiceFailureJob = null
        foregroundServiceSessionTracker.reset()
        org.localsend.miuix.service.TransferService
            .stop(context)
    }

    private fun handleForegroundServiceFailure(failure: ForegroundServiceFailure) {
        if (failure.reason == ForegroundServiceFailureReason.StartRequestRejected &&
            !foregroundServiceSessionTracker.shouldCancelOnStartRejection()
        ) {
            return
        }
        val sessionIds =
            ForegroundServiceFailurePolicy.sessionIdsToCancel(
                _activeSessions.value.associate { session -> session.sessionId to session.status },
            )
        Log.w(TAG, "Foreground service failed (${failure.reason}); canceling ${sessionIds.size} active sessions")
        foregroundServiceRetryJob?.cancel()
        foregroundServiceRetryJob = null
        sessionIds.forEach(::cancelTransfer)
    }

    private fun syncForegroundServiceState(activeCount: Int) {
        if (activeCount != foregroundServiceRetryCount) {
            foregroundServiceRetryJob?.cancel()
            foregroundServiceRetryJob = null
            foregroundServiceRetryCount = activeCount
        }
        val action = foregroundServiceSessionTracker.nextAction(activeCount, SystemClock.elapsedRealtime())
        if (action == null) {
            scheduleForegroundServiceRetry(activeCount)
            return
        }
        if (action == 0) {
            foregroundServiceRetryJob?.cancel()
            foregroundServiceRetryJob = null
            org.localsend.miuix.service.TransferService
                .stop(context)
            return
        }
        if (org.localsend.miuix.service.TransferService
                .start(context, action)
        ) {
            foregroundServiceSessionTracker.markStartAccepted(action)
            foregroundServiceRetryJob?.cancel()
            foregroundServiceRetryJob = null
        } else {
            scheduleForegroundServiceRetry(activeCount)
        }
    }

    private fun scheduleForegroundServiceRetry(activeCount: Int) {
        if (foregroundServiceRetryJob?.isActive == true) return
        val retryDelay = foregroundServiceSessionTracker.retryDelayUntilNextAttempt(SystemClock.elapsedRealtime()) ?: return
        foregroundServiceRetryJob =
            scope.launch {
                delay(retryDelay)
                foregroundServiceRetryJob = null
                if (activeTransferCount() == activeCount) syncForegroundServiceState(activeCount)
            }
    }

    private fun activeTransferCount(): Int =
        ForegroundServiceFailurePolicy.activeSessionCount(
            _activeSessions.value.associate { session -> session.sessionId to session.status },
        )

    private fun startLocalIpAddressMonitoring() {
        if (defaultNetworkCallback != null) return
        refreshLocalIpAddresses()
        val connectivityManager = context.getSystemService(ConnectivityManager::class.java) ?: return
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = refreshLocalIpAddresses()

                override fun onLost(network: Network) = refreshLocalIpAddresses()

                override fun onLinkPropertiesChanged(
                    network: Network,
                    linkProperties: LinkProperties,
                ) = refreshLocalIpAddresses()
            }
        connectivityManager.registerDefaultNetworkCallback(callback)
        defaultNetworkCallback = callback
    }

    private fun stopLocalIpAddressMonitoring() {
        val callback = defaultNetworkCallback ?: return
        defaultNetworkCallback = null
        context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback)
    }

    private fun refreshLocalIpAddresses() {
        _localIpAddresses.value = NetworkUtils.getLocalIpAddresses()
    }

    /** 本机参与发现与被发现所用的 IP 列表，已按高级网络选项白/黑名单过滤。 */
    private fun filteredLocalIps(): List<String> = NetworkUtils.getLocalIpAddresses(_settings.value.networkWhitelist, _settings.value.networkBlacklist)

    fun getLocalDevice(): Device {
        val primaryIp = filteredLocalIps().firstOrNull() ?: "127.0.0.1"
        val useHttps = _settings.value.useHttps
        return Device(
            alias = _settings.value.alias,
            version = NetworkConstants.PROTOCOL_VERSION,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            deviceType = _settings.value.deviceType,
            // 始终与本机自签名证书 SHA-256 指纹保持一致（协议 §2），确保作为客户端连接 HTTPS 对端时证书与 DTO 指纹完全匹配
            fingerprint = TlsStore.fingerprint(context),
            port = server.getBoundPort(),
            protocol = if (useHttps) "https" else "http",
            // 与上游一致：仅 Web Share 下载页活动期间宣告 download=true
            download = _shares.value.isNotEmpty(),
            ip = primaryIp,
        )
    }

    /** 预热并发上限：同时最多两份，避免连续添加文件时堆积大量并发整文件读取。 */
    private val sha256WarmupPermits = Semaphore(2)

    /** 每份待发文件至多一条预热任务，便于移出待发列表时精确取消。 */
    private val sha256WarmupJobs = ConcurrentHashMap<String, Job>()

    fun addFiles(files: List<FileItem>) {
        _selectedFiles.update { it + files }
        // 后台预热 sha256：只对走声明路径的条目排队（≤3 份且单份 ≤2 MB），大文件永不预读
        val selected = _selectedFiles.value
        files.forEach { fileItem ->
            if (LocalSendClient.checksumPlan(selected, fileItem) != ChecksumPlan.Declared) return@forEach
            sha256WarmupJobs.remove(fileItem.id)?.cancel()
            val job =
                scope.launch {
                    sha256WarmupPermits.withPermit {
                        client.precomputeSha256(listOf(fileItem)) { !isFileSelected(fileItem.id) }
                    }
                }
            // 完成后从表中移除，避免已结束的任务对象长期堆积
            job.invokeOnCompletion { sha256WarmupJobs.remove(fileItem.id, job) }
            sha256WarmupJobs[fileItem.id] = job
        }
    }

    /** 文件仍在待发列表中；预热据此在文件被移出后立即停止补算。 */
    private fun isFileSelected(id: String): Boolean = _selectedFiles.value.any { it.id == id }

    fun removeFile(id: String) {
        sha256WarmupJobs.remove(id)?.cancel()
        _selectedFiles.update { it.filterNot { item -> item.id == id } }
    }

    fun clearFiles() {
        sha256WarmupJobs.values.forEach { it.cancel() }
        sha256WarmupJobs.clear()
        _selectedFiles.value = emptyList()
    }

    fun refreshDevices() {
        discoveryService.sendAnnouncement()
        scanSubnet()
    }

    fun scanSubnet() {
        _isScanning.value = true
        discoveryService.scanSubnet { current, total ->
            if (current >= total) {
                _isScanning.value = false
            }
        }
    }

    /**
     * 发起扫描并挂起等待结束，供下拉刷新等需要真实完成信号的地方使用。
     * 扫描协程始终会回调一次完成态（含无可扫描网卡的早退路径），因此不会永久挂起。
     */
    suspend fun scanSubnetAwait() {
        _isScanning.value = true
        val done = CompletableDeferred<Unit>()
        val job =
            discoveryService.scanSubnet { current, total ->
                if (current >= total) {
                    _isScanning.value = false
                    done.complete(Unit)
                }
            }
        // 本轮被新一轮扫描取代（任务被取消）时同样结束等待：否则“由扫描完成驱动”的刷新会永久挂起
        job.invokeOnCompletion { done.complete(Unit) }
        done.await()
    }

    suspend fun refreshDevicesAwait() {
        discoveryService.sendAnnouncement()
        scanSubnetAwait()
    }

    private fun upsertDevice(device: Device) {
        val mergedDevice =
            synchronized(deviceDirectory) {
                val updatedList = deviceDirectory.upsert(device)
                _nearbyDevices.value = updatedList
                updatedList.firstOrNull { it.matches(device) } ?: device
            }
        val existingFavorite = _favoriteDevices.value.firstOrNull { it.matches(mergedDevice) }
        if (existingFavorite != null && existingFavorite.mergedWith(mergedDevice) != existingFavorite) {
            scope.launch(Dispatchers.IO) {
                favoriteStore.syncFromDevice(mergedDevice)?.let { updatedFavorites ->
                    _favoriteDevices.value = updatedFavorites
                }
            }
        }
    }

    /** 弹窗“接收”：仅接收勾选的文件。 */
    fun acceptIncomingTransfer(
        sessionId: String,
        selectedFileIds: Set<String>,
    ) {
        incomingApprovalDeferreds[sessionId]?.complete(IncomingDecision.accept(selectedFileIds))
    }

    /** 全部接收：接收页卡片与通知栏快捷操作使用。 */
    fun acceptAllIncomingTransfer(sessionId: String) {
        incomingApprovalDeferreds[sessionId]?.complete(IncomingDecision.AcceptAll)
    }

    fun declineIncomingTransfer(sessionId: String) {
        incomingApprovalDeferreds[sessionId]?.complete(IncomingDecision.Rejected)
    }

    fun toggleFavorite(device: Device) {
        scope.launch(Dispatchers.IO) {
            val updated = favoriteStore.toggle(device)
            _favoriteDevices.value = updated
        }
    }

    fun isFavorite(device: Device): Boolean = _favoriteDevices.value.any { it.matches(device) }

    suspend fun resendHistoryItem(item: TransferHistoryItem): Int =
        withContext(Dispatchers.IO) {
            val liveDevice = _nearbyDevices.value.firstOrNull { it.ip == item.deviceIp }
            val favoriteDevice = _favoriteDevices.value.map { it.toDevice() }.firstOrNull { it.ip == item.deviceIp }
            val target =
                resolveResendTarget(
                    item = item,
                    liveDevice = liveDevice,
                    favoriteDevice = favoriteDevice,
                    probeDevice = { ip, port -> probeAndTrustDevice(ip = ip, port = port, timeoutMs = 2_000) },
                )
            _targetResendDevice.value = target

            if (item.isTextMessage && !item.textContent.isNullOrEmpty()) {
                val textBytes = item.textContent.toByteArray(Charsets.UTF_8)
                val fileItem =
                    FileItem(
                        name = context.getString(R.string.notif_plain_text_message),
                        size = textBytes.size.toLong(),
                        mimeType = "text/plain",
                        textContent = item.textContent,
                    )
                addFiles(listOf(fileItem))
                requestNavigateToTab(MainTabs.HOME) // 切换到首页（含待发送队列）
                return@withContext 1
            }

            val validItems = mutableListOf<FileItem>()
            item.fileEntries.forEach { entry ->
                val uri = entry.uri
                val path = entry.path
                if (uri != null) {
                    try {
                        context.contentResolver.openInputStream(uri)?.use {
                            validItems.add(
                                FileItem(
                                    name = entry.name,
                                    size = entry.size,
                                    uri = uri,
                                    mimeType = entry.mimeType,
                                ),
                            )
                        }
                    } catch (_: Exception) {
                    }
                } else if (!path.isNullOrEmpty()) {
                    val file = File(path)
                    if (file.exists() && file.canRead()) {
                        validItems.add(
                            FileItem(
                                name = entry.name,
                                size = file.length(),
                                path = path,
                                mimeType = entry.mimeType,
                            ),
                        )
                    }
                }
            }

            if (validItems.isNotEmpty()) {
                addFiles(validItems)
                requestNavigateToTab(MainTabs.HOME) // 切换到首页（含待发送队列）
            }
            validItems.size
        }

    fun setAutoCategorizeMedia(enabled: Boolean) {
        updateSettings { it.copy(autoCategorizeMedia = enabled) }
    }

    fun sendFilesTo(
        targetDevice: Device,
        filesToSend: List<FileItem> = _selectedFiles.value,
    ) {
        if (filesToSend.isEmpty()) return

        if (targetDevice.deviceType == DeviceType.web || targetDevice.port == 0) {
            startShare(filesToSend)
            _sessionMessage.value = context.getString(R.string.msg_web_share_published, filesToSend.size)
            return
        }

        val sessionId = UUID.randomUUID().toString()
        val totalBytes = filesToSend.sumOf { it.size }
        val session =
            TransferSession(
                sessionId = sessionId,
                device = targetDevice,
                isIncoming = false,
                files = filesToSend,
                totalBytes = totalBytes,
                status = TransferStatus.InProgress,
            )

        sessionLifecycle.register(sessionId, workerActive = true)
        _activeSessions.update { it + session.createSnapshot() }
        syncForegroundServiceState(activeTransferCount())

        val sendJob =
            scope.launch(Dispatchers.IO) {
                val effectiveTarget =
                    resolveFavoriteSendTarget(
                        targetDevice = targetDevice,
                        isOnline = _nearbyDevices.value.any { it.matches(targetDevice) },
                        isFavorite = isFavorite(targetDevice),
                        probeDevice = { ip, port -> probeAndTrustDevice(ip = ip, port = port, timeoutMs = 2_000) },
                    )
                if (effectiveTarget != targetDevice) {
                    upsertDevice(effectiveTarget)
                }
                FingerprintTrust.pin(effectiveTarget.fingerprint)
                try {
                    if (sessionLifecycle.isCancellationRequested(sessionId)) {
                        session.status = TransferStatus.Canceled
                        session.endTime = System.currentTimeMillis()
                        updateSessionState(session)
                        return@launch
                    }
                    val deviceKey = effectiveTarget.fingerprint.ifEmpty { effectiveTarget.ip }
                    var currentPin = targetDevicePins[deviceKey]
                    // 握手不再等待预热：只有门槛内（≤3 份、单份 ≤2 MB）的条目会声明 sha256，
                    // prepareUpload 内即时补算，大文件不会被整文件预读
                    var prepResult =
                        client.prepareUpload(
                            effectiveTarget,
                            filesToSend,
                            targetPin = currentPin,
                            shouldCancel = { sessionLifecycle.isCancellationRequested(sessionId) },
                        )
                    if (prepResult.isFailure && prepResult.exceptionOrNull() is TargetPinRequiredException) {
                        val deferred = CompletableDeferred<String?>()
                        val prompt =
                            PinPromptRequest(
                                sessionId = sessionId,
                                device = effectiveTarget,
                                onPinEntered = { pin ->
                                    deferred.complete(pin)
                                    outgoingPinPromptSlot.clear(sessionId)
                                },
                                onDismiss = {
                                    deferred.complete(null)
                                    outgoingPinPromptSlot.clear(sessionId)
                                },
                            )
                        val sessionCanWaitForPin =
                            sessionLifecycle.runIfActive(sessionId) {
                                outgoingPinDeferreds[sessionId] = deferred
                                outgoingPinPromptSlot.tryPublish(prompt) {
                                    deferred.complete(null)
                                    outgoingPinDeferreds.remove(sessionId, deferred)
                                }
                            }
                        if (!sessionCanWaitForPin) deferred.complete(null)
                        val enteredPin =
                            try {
                                deferred.await()
                            } finally {
                                outgoingPinDeferreds.remove(sessionId, deferred)
                                outgoingPinPromptSlot.clear(sessionId)
                            }
                        if (sessionLifecycle.isCancellationRequested(sessionId)) {
                            session.status = TransferStatus.Canceled
                            session.endTime = System.currentTimeMillis()
                            updateSessionState(session)
                            return@launch
                        }
                        if (!enteredPin.isNullOrBlank()) {
                            targetDevicePins[deviceKey] = enteredPin
                            prepResult =
                                client.prepareUpload(
                                    effectiveTarget,
                                    filesToSend,
                                    targetPin = enteredPin,
                                    shouldCancel = { sessionLifecycle.isCancellationRequested(sessionId) },
                                )
                        }
                    }
                    if (prepResult.isFailure) {
                        if (sessionLifecycle.isCancellationRequested(sessionId)) {
                            session.status = TransferStatus.Canceled
                            session.endTime = System.currentTimeMillis()
                            updateSessionState(session)
                            return@launch
                        }
                        session.status = TransferStatus.Failed
                        session.errorMessage = prepResult.exceptionOrNull()?.message
                            ?: context.getString(R.string.msg_handshake_failed)
                        if (updateSessionState(session) == TransferStatus.Failed) {
                            _sessionMessage.value = context.getString(R.string.msg_peer_declined_detail, session.errorMessage)
                        }
                        return@launch
                    }

                    val handshake = prepResult.getOrNull()!!
                    val responseDto = handshake.response
                    val activeDevice = handshake.activeDevice
                    val remoteSessionId = responseDto.sessionId
                    val fileTokens = responseDto.files
                    if (remoteSessionId.isNotBlank()) {
                        remoteSessionDevices[sessionId] = activeDevice
                        remoteSessionIds[sessionId] = remoteSessionId
                        if (sessionLifecycle.bindRemoteSession(sessionId, remoteSessionId)) {
                            client.cancelUpload(activeDevice, remoteSessionId)
                        }
                    }
                    if (sessionLifecycle.isCancellationRequested(sessionId)) {
                        session.status = TransferStatus.Canceled
                        session.endTime = System.currentTimeMillis()
                        updateSessionState(session)
                        return@launch
                    }

                    if (activeDevice.ip != effectiveTarget.ip) {
                        upsertDevice(activeDevice)
                    }

                    val isAllTextMessage = filesToSend.all { it.isTextMessage }
                    // 1. 协议 §4.1 / 原版应用纯文本传输特性：
                    // 当对端响应 HTTP 204 No Content（完成，无需传输文件），说明接收方已在握手弹窗中直接复制/消费纯文本，无需上传二进制实体；
                    // 或当发送纯文本消息时，对端返回 HTTP 200 但未分配任何上传令牌（fileTokens 为空），同样表示纯文本已被接收方消费且免后续上传
                    if (handshake.completedImmediately || (isAllTextMessage && fileTokens.isEmpty())) {
                        Log.i(TAG, "Transfer completed immediately without upload (completedImmediately=${handshake.completedImmediately}, isAllTextMessage=$isAllTextMessage)")
                        filesToSend.forEach { fileItem ->
                            fileItem.status = TransferStatus.Completed
                            fileItem.progress = 1f
                            fileItem.bytesTransferred = fileItem.size
                        }
                        session.transferredBytes = session.totalBytes
                        session.speed = 0L
                        session.status = TransferStatus.Completed
                        session.errorMessage = null
                        session.endTime = System.currentTimeMillis()
                        updateSessionState(session)
                        return@launch
                    }

                    Log.i(TAG, "Starting transfer session $remoteSessionId to '${activeDevice.alias}' (${activeDevice.url}), ${filesToSend.size} files, ${fileTokens.size} tokens granted")

                    // 先在原顺序上解析可上传项：纯文本直通、未授权等分支不涉及 I/O，保持串行即可；
                    // 真正的上传按官方 upload_isolate.dart 的 _concurrency = 2 并发执行——单条 TCP 流吃不满
                    // 千兆局域网，两个文件同时在飞才能压满带宽，小文件也能把每份文件各自的建连往返叠起来。
                    val uploadTargets = ArrayList<Pair<FileItem, String>>(filesToSend.size)
                    for ((index, fileItem) in filesToSend.withIndex()) {
                        if (sessionLifecycle.isCancellationRequested(sessionId)) {
                            session.status = TransferStatus.Canceled
                            session.endTime = System.currentTimeMillis()
                            updateSessionState(session)
                            return@launch
                        }
                        val token = fileTokens[fileItem.id]
                        if (token == null) {
                            // 若该项为纯文本消息且其内容已在 prepare-upload 握手阶段通过 preview 完整提供，
                            // 且对端未授予 upload token，表明接收方已在对话框中复制/消费该文本且无需上传二进制流
                            if (fileItem.inlineTextContent != null) {
                                Log.i(TAG, "Text message '${fileItem.name}' (id=${fileItem.id}) accepted via preview without upload token.")
                                fileItem.status = TransferStatus.Completed
                                fileItem.progress = 1f
                                fileItem.bytesTransferred = fileItem.size
                                session.transferredBytes = filesToSend.sumOf { it.bytesTransferred }
                                updateSessionState(session)
                                continue
                            }

                            Log.w(TAG, "File '${fileItem.name}' (id=${fileItem.id}) has no token from peer! Skipping upload.")
                            fileItem.status = TransferStatus.Failed
                            fileItem.error = context.getString(R.string.msg_file_not_accepted)
                            updateSessionState(session)
                            continue
                        }
                        uploadTargets += fileItem to token
                    }

                    val uploadSlots = Semaphore(SEND_CONCURRENCY)
                    coroutineScope {
                        uploadTargets.forEachIndexed { index, target ->
                            val (fileItem, token) = target
                            launch {
                                uploadSlots.withPermit {
                                    if (sessionLifecycle.isCancellationRequested(sessionId)) return@withPermit
                                    fileItem.status = TransferStatus.InProgress
                                    Log.i(TAG, "Uploading [${index + 1}/${filesToSend.size}]: '${fileItem.name}' (${fileItem.size} bytes, id=${fileItem.id})")

                                    // 完整性校验路径与握手前预置共用同一次判定：超出门槛的条目在上传中流式计算摘要并要求接收端回报
                                    val requestChecksum = LocalSendClient.checksumPlan(filesToSend, fileItem) == ChecksumPlan.Streamed
                                    val uploadResult =
                                        client.uploadFile(
                                            targetDevice = activeDevice,
                                            sessionId = remoteSessionId,
                                            fileItem = fileItem,
                                            token = token,
                                            requestChecksum = requestChecksum,
                                            isCanceled = { sessionLifecycle.isCancellationRequested(sessionId) },
                                        ) { bytesWritten, speed ->
                                            fileItem.bytesTransferred = bytesWritten
                                            fileItem.speed = speed
                                            if (fileItem.size > 0) {
                                                fileItem.progress = (bytesWritten.toFloat() / fileItem.size).coerceIn(0f, 1f)
                                            }
                                            session.transferredBytes = filesToSend.sumOf { it.bytesTransferred }
                                            // 会话级读数用"已传字节 ÷ 已用时间"的累计平均，与接收方向及官方客户端同口径：
                                            // 两条并发流的瞬时速率相加会随任一流的抖动整体跳动，累计平均只随总进度单调变化
                                            val now = SystemClock.elapsedRealtime()
                                            val anchor = sendRateAnchors.getOrPut(session.sessionId) { now }
                                            session.speed = cumulativeAverageSpeed(session.transferredBytes, now - anchor)
                                            updateSessionState(session)
                                        }

                                    if (uploadResult.isSuccess) {
                                        Log.i(TAG, "File [${index + 1}/${filesToSend.size}] completed: '${fileItem.name}'")
                                        fileItem.status = TransferStatus.Completed
                                        fileItem.progress = 1f
                                        fileItem.bytesTransferred = fileItem.size
                                    } else {
                                        val errMsg =
                                            uploadResult.exceptionOrNull()?.message
                                                ?: context.getString(R.string.msg_upload_failed)
                                        Log.e(TAG, "File [${index + 1}/${filesToSend.size}] failed: '${fileItem.name}', error: $errMsg")
                                        fileItem.status = TransferStatus.Failed
                                        fileItem.error = errMsg
                                    }
                                    updateSessionState(session)
                                }
                            }
                        }
                    }

                    if (sessionLifecycle.isCancellationRequested(sessionId)) {
                        session.status = TransferStatus.Canceled
                        session.endTime = System.currentTimeMillis()
                        updateSessionState(session)
                        return@launch
                    }

                    val outcome =
                        TransferOutcome.aggregate(
                            files = filesToSend,
                            currentStatus = if (sessionLifecycle.isCancellationRequested(sessionId)) TransferStatus.Canceled else session.status,
                            allFailedMessage = { context.getString(R.string.msg_all_files_failed) },
                            partialFailedMessage = { failed, total ->
                                context.getString(R.string.msg_partial_files_failed, failed, total)
                            },
                        )
                    session.status = outcome.status
                    session.errorMessage = outcome.errorMessage
                    session.endTime = System.currentTimeMillis()
                    // 收尾读数同样是全程平均：最后一次进度回调之后可能还有校验往返与落盘收尾，
                    // 若沿用上一次瞬时值，卡片会停在传输中途的读数上
                    sendRateAnchors[session.sessionId]?.let { anchor ->
                        session.speed = cumulativeAverageSpeed(session.transferredBytes, SystemClock.elapsedRealtime() - anchor)
                    }
                    updateSessionState(session)
                } finally {
                    FingerprintTrust.unpin(effectiveTarget.fingerprint)
                }
            }
        sendJob.invokeOnCompletion {
            if (sessionLifecycle.finishWorker(sessionId)) cleanupSessionTracking(sessionId)
        }
    }

    /** 探查目标设备 `/info` 元数据；若返回 HTTPS 设备则将证书指纹加入信任集合。 */
    private fun probeAndTrustDevice(
        ip: String,
        port: Int = NetworkConstants.DEFAULT_PORT,
        timeoutMs: Int = 3_000,
    ): Device? {
        val probedDevice =
            InfoProbe.probe(
                targetIp = ip,
                port = port,
                json = json,
                localFingerprint = "",
                requireBodyFingerprintMatch = true,
                connectTimeoutMs = timeoutMs,
                readTimeoutMs = timeoutMs,
                followRedirects = true,
            )
        if (probedDevice != null &&
            probedDevice.protocol.equals("https", ignoreCase = true) &&
            probedDevice.fingerprint.isNotBlank()
        ) {
            FingerprintTrust.trust(probedDevice.fingerprint)
        }
        return probedDevice
    }

    /** 手动输入 IP 发起传输：先通过 /info 探查目标设备元数据，再发起上传。 */
    fun sendToIp(
        ip: String,
        port: Int = NetworkConstants.DEFAULT_PORT,
        filesToSend: List<FileItem> = _selectedFiles.value,
    ) {
        if (filesToSend.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            val probedDevice = probeAndTrustDevice(ip = ip, port = port, timeoutMs = 3_000)

            val finalDevice =
                probedDevice ?: Device(
                    alias = context.getString(R.string.msg_device_alias_ip, ip),
                    fingerprint = "",
                    port = port,
                    protocol = "http",
                    ip = ip,
                )
            addRecentIp(ip)
            withContext(Dispatchers.Main) {
                sendFilesTo(finalDevice, filesToSend)
            }
        }
    }

    /**
     * 会话快照的发布闸门。
     *
     * 进度回调按 10 Hz 采样，但每次发布都要复制整张会话的文件表，再在主线程上重建会话列表；
     * 5 Hz 人眼已分辨不出差别，主线程压力减半。状态变化不受节流约束，终结态一定发布。
     */
    private fun shouldPublishSession(session: TransferSession): Boolean {
        if (isTerminal(session.status)) {
            snapshotPublishAtMs.remove(session.sessionId)
            snapshotPublishStatus.remove(session.sessionId)
            sendRateAnchors.remove(session.sessionId)
            return true
        }
        val now = SystemClock.elapsedRealtime()
        val publishedStatus = snapshotPublishStatus[session.sessionId]
        val publishedAt = snapshotPublishAtMs[session.sessionId] ?: 0L
        if (publishedStatus == session.status && now - publishedAt < SNAPSHOT_PUBLISH_INTERVAL_MS) return false
        snapshotPublishAtMs[session.sessionId] = now
        snapshotPublishStatus[session.sessionId] = session.status
        return true
    }

    private fun handleSessionUpdate(session: TransferSession): TransferStatus? {
        synchronized(sessionLifecycle) {
            return publishSessionUpdate(session)
        }
    }

    private fun publishSessionUpdate(session: TransferSession): TransferStatus? {
        val acceptedStatus = sessionLifecycle.acceptStatus(session.sessionId, session.status) ?: return null
        if (acceptedStatus != session.status) {
            session.status = acceptedStatus
            if (acceptedStatus == TransferStatus.Canceled) {
                session.endTime = System.currentTimeMillis()
                session.errorMessage = null
            }
        }
        if (!shouldPublishSession(session)) return acceptedStatus
        // 快照连文件表一起复制：调用方多在网络协程（IO 线程）上，就地算完再切主线程，
        // 避免把这笔每秒数次的整表复制压到主线程
        val snapshot = session.createSnapshot().also { it.status = acceptedStatus }
        val terminal = isTerminal(snapshot.status)
        scope.launch {
            updateTransferNotification(snapshot)

            if (terminal) {
                // 先更新快照，让界面展示最终完成/失败/取消状态
                _activeSessions.update { list ->
                    val index = list.indexOfFirst { it.sessionId == snapshot.sessionId }
                    if (index >= 0) {
                        list.toMutableList().apply { set(index, snapshot) }
                    } else {
                        list + snapshot
                    }
                }
                syncForegroundServiceState(activeTransferCount())
                if (!snapshot.isIncoming) {
                    _selectedFiles.update { pendingFilesAfterSend(it, snapshot.files) }
                }

                // 处理文本接收与反馈
                if (snapshot.isIncoming && snapshot.status == TransferStatus.Completed) {
                    if (snapshot.isTextMessage && !snapshot.singleTextMessageContent.isNullOrEmpty()) {
                        val text = snapshot.singleTextMessageContent!!
                        if (_settings.value.autoCopyText) {
                            if (text.length <= 65536) {
                                copyTextToClipboard(text)
                                _sessionMessage.value = context.getString(R.string.msg_text_auto_copied, text.take(20))
                            } else {
                                _sessionMessage.value = context.getString(R.string.msg_text_received_from, snapshot.device.alias)
                            }
                        } else {
                            _sessionMessage.value = context.getString(R.string.msg_text_received_from, snapshot.device.alias)
                        }
                    }
                    vibrateIfEnabled()
                } else if (!snapshot.isIncoming && snapshot.status == TransferStatus.Completed) {
                    _sessionMessage.value = context.getString(R.string.msg_sent_to, snapshot.device.alias)
                    vibrateIfEnabled()
                }

                if (_settings.value.saveToHistory) {
                    val recordedFiles =
                        if (snapshot.isIncoming) {
                            val completedFiles = snapshot.files.filter { it.status == TransferStatus.Completed }
                            if (completedFiles.isNotEmpty()) completedFiles else snapshot.files.filter { it.status != TransferStatus.Canceled }
                        } else {
                            snapshot.files
                        }
                    val effectiveFiles = if (recordedFiles.isNotEmpty()) recordedFiles else snapshot.files
                    val historyItem =
                        TransferHistoryItem(
                            deviceAlias = snapshot.device.alias,
                            deviceIp = snapshot.device.ip,
                            isIncoming = snapshot.isIncoming,
                            fileCount = effectiveFiles.size,
                            totalSize = effectiveFiles.sumOf { it.size },
                            status = snapshot.status,
                            fileNames = effectiveFiles.map { it.name },
                            textContent = if (snapshot.isTextMessage) snapshot.singleTextMessageContent else null,
                            isTextMessage = snapshot.isTextMessage,
                            fileEntries =
                                effectiveFiles.map {
                                    HistoryFileEntry(
                                        name = it.name,
                                        size = it.size,
                                        uri = it.uri ?: it.mediaStoreUri,
                                        path = it.path,
                                        mimeType = it.mimeType,
                                    )
                                },
                        )
                    addHistory(historyItem)
                }

                // 终结状态保留片刻，以便用户在设备 Card 内看清结果；失败与取消保留更久，便于读完错误原因。
                // 开启 autoFinish 时完成的会话跳过展示期直接收起
                if (!AutoFinishPolicy.shouldAutoDismiss(
                        finished = snapshot.status == TransferStatus.Completed,
                        autoFinish = _settings.value.autoFinish,
                    )
                ) {
                    delay(if (snapshot.status == TransferStatus.Completed) 2000L else 4000L)
                }
                _activeSessions.update { list -> list.filterNot { it.sessionId == snapshot.sessionId } }
                syncForegroundServiceState(activeTransferCount())
                if (sessionLifecycle.finishTerminalDisplay(snapshot.sessionId)) cleanupSessionTracking(snapshot.sessionId)
            } else {
                _activeSessions.update { list ->
                    val index = list.indexOfFirst { it.sessionId == snapshot.sessionId }
                    if (index >= 0) {
                        list.toMutableList().apply { set(index, snapshot) }
                    } else {
                        list + snapshot
                    }
                }
                syncForegroundServiceState(activeTransferCount())
            }
        }
        return acceptedStatus
    }

    private fun updateSessionState(session: TransferSession): TransferStatus? = handleSessionUpdate(session)

    private fun cleanupSessionTracking(sessionId: String) {
        remoteSessionIds.remove(sessionId)
        remoteSessionDevices.remove(sessionId)
        notifiedIncoming.remove(sessionId)
        snapshotPublishAtMs.remove(sessionId)
        snapshotPublishStatus.remove(sessionId)
        sendRateAnchors.remove(sessionId)
    }

    private fun isTerminal(status: TransferStatus): Boolean =
        status == TransferStatus.Completed ||
            status == TransferStatus.Failed ||
            status == TransferStatus.Canceled

    private var lastNotifTime = 0L

    /**
     * 进度通知最小刷新间隔。通知里的速度与剩余时间已按展示粒度收敛
     * （见 RemainingTime.coarsenedForDisplay），1Hz 足以跟上文本变化，
     * 同时把系统侧的进度通知重绘与状态栏/流体云刷新次数减半。
     */
    private val notificationRefreshIntervalMs = 1000L

    private fun updateTransferNotification(session: TransferSession) {
        if (isTerminal(session.status)) {
            TransferNotifier.notifyResult(context, session)
        } else if (session.isIncoming && notifiedIncoming.add(session.sessionId)) {
            TransferNotifier.notifyIncoming(context, session)
        } else {
            val now = System.currentTimeMillis()
            if (now - lastNotifTime >= notificationRefreshIntervalMs) {
                lastNotifTime = now
                TransferNotifier.updateProgress(context, session)
            }
        }
    }

    fun copyTextToClipboard(text: String) {
        try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("LocalSend", text))
        } catch (ignored: Exception) {
        }
    }

    private fun vibrateIfEnabled() {
        if (!_settings.value.vibrateOnComplete) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
            } else {
                @Suppress("DEPRECATION")
                val v = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                v?.vibrate(VibrationEffect.createOneShot(50, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (ignored: Exception) {
        }
    }

    fun consumeSessionMessage() {
        _sessionMessage.value = null
    }

    /** 对端通过 /cancel 取消：先结束挂起的审批，再按来源 IP 停止本机对应的外发会话（不回发 cancel，避免循环）。 */
    private fun handleCancelReceived(
        sessionId: String,
        remoteIp: String,
    ) {
        incomingApprovalDeferreds[sessionId]?.complete(IncomingDecision.Rejected)
        val localSessionId = remoteSessionIds.entries.firstOrNull { it.value == sessionId }?.key ?: sessionId
        val session = _activeSessions.value.firstOrNull { it.sessionId == localSessionId && !it.isIncoming } ?: return
        val expectedRemoteIp = remoteSessionDevices[localSessionId]?.ip ?: session.device.ip
        if (!WebShareHtmlRenderer.isSameIp(remoteIp, expectedRemoteIp)) return
        if (!sessionLifecycle.requestCancellation(session.sessionId)) return
        cancelOutgoingPinWait(session.sessionId)
        session.status = TransferStatus.Canceled
        session.endTime = System.currentTimeMillis()
        updateSessionState(session)
    }

    fun cancelTransfer(sessionId: String) {
        val session = _activeSessions.value.firstOrNull { it.sessionId == sessionId }
        if (session != null && !sessionLifecycle.requestCancellation(sessionId)) return
        if (session != null) {
            cancelOutgoingPinWait(sessionId)
            session.status = TransferStatus.Canceled
            session.endTime = System.currentTimeMillis()
            updateSessionState(session)
        }
        if (session == null || session.isIncoming) {
            // 接收侧取消必须同时终止本地服务端的接收循环，否则会话只被标记为取消，文件仍会继续写盘
            server.cancelIncomingSession(sessionId)
            // 尚在等待批准的请求没有接收循环可终止，必须立刻终结挂起的审批：
            // 否则发送方要白等到 60 秒超时才收到 403，且拿不到“已取消”的明确提示
            incomingApprovalDeferreds[sessionId]?.complete(IncomingDecision.Rejected)
        } else {
            scope.launch(Dispatchers.IO) {
                val remoteId = sessionLifecycle.remoteSessionId(sessionId) ?: sessionId
                val targetDevice = remoteSessionDevices[sessionId] ?: session.device
                client.cancelUpload(targetDevice, remoteId)
            }
        }
    }

    private fun cancelOutgoingPinWait(sessionId: String) {
        outgoingPinDeferreds.remove(sessionId)?.complete(null)
        outgoingPinPromptSlot.clear(sessionId)
    }

    private fun addHistory(item: TransferHistoryItem) {
        updateTransferHistory { current -> (listOf(item) + current).take(200) }
    }

    fun clearHistory() {
        updateTransferHistory { emptyList() }
    }

    fun deleteHistoryItem(id: String) {
        updateTransferHistory { current -> current.filterNot { item -> item.id == id } }
    }

    private fun updateTransferHistory(transform: (List<TransferHistoryItem>) -> List<TransferHistoryItem>) {
        historyPersistenceOrder.updateState(
            state = _transferHistory,
            transform = transform,
            persist = ::persistHistory,
        )
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val updated = transform(_settings.value)
        _settings.value = updated
        persistSettingsTo(prefs, updated)
    }

    private val appCatalog = AppCatalog(context)

    /** 异步在后台预热本机应用列表缓存，避免首次打开弹窗时等待。 */
    fun preloadInstalledApps() {
        scope.launch(Dispatchers.IO) {
            try {
                appCatalog.get(forceRefresh = false)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * 提取本机已安装的应用 (APK) 列表。
     * - 支持二级内存缓存（forceRefresh = false 时 0ms 秒开）
     * - 单次 IPC 批量获取 PackageInfo，消除数百次跨进程 Binder 往返
     * - 结合 CPU 核心数进行协程分块并发解析 (loadLabel 与 apkSize)
     */
    suspend fun getInstalledApps(forceRefresh: Boolean = false): List<AppInfoItem> = appCatalog.get(forceRefresh)

    /** 将选中的已安装应用作为 APK 文件添加到待发送列表。 */
    fun addAppsAsFiles(apps: List<AppInfoItem>) {
        addFiles(appInfoToFileItems(apps))
    }

    /** 递归解析用户通过 SAF 选择的文件夹，将其下所有文件添加进发送队列。 */
    suspend fun addFolder(treeUri: Uri) =
        withContext(Dispatchers.IO) {
            val rootDoc = DocumentFile.fromTreeUri(context, treeUri) ?: return@withContext
            val items = mutableListOf<FileItem>()

            fun traverse(
                doc: DocumentFile,
                relativePrefix: String,
            ) {
                val children = doc.listFiles()
                for (child in children) {
                    val childName = child.name ?: "unnamed"
                    val relativePath = if (relativePrefix.isEmpty()) childName else "$relativePrefix/$childName"
                    if (child.isDirectory) {
                        traverse(child, relativePath)
                    } else if (child.isFile) {
                        val mime = child.type ?: "application/octet-stream"
                        items.add(
                            FileItem(
                                name = relativePath,
                                size = child.length(),
                                uri = child.uri,
                                mimeType = mime,
                            ),
                        )
                    }
                }
            }

            traverse(rootDoc, "")
            if (items.isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    addFiles(items)
                    _sessionMessage.value = context.getString(R.string.msg_folder_files_added, items.size)
                }
            }
        }

    /** 重新生成自签名安全证书（HTTPS 模式）。与服务端重启共用互斥锁，避免证书写入与重启竞态。 */
    fun regenerateCertificate() {
        if (_settings.value.useHttps && hasActiveIncomingTransfer()) {
            _sessionMessage.value = context.getString(R.string.msg_busy_cannot_change_network)
            return
        }
        scope.launch(Dispatchers.IO) {
            serverRestartMutex.withLock {
                TlsStore.regenerateKeyStore(context)
                if (_settings.value.useHttps) {
                    restartServerLocked(notifyUser = false)
                }
            }
            withContext(Dispatchers.Main) {
                _sessionMessage.value = context.getString(R.string.msg_certificate_regenerated)
            }
        }
    }

    fun getSaveTarget(): SaveTarget {
        val tree = _settings.value.downloadTreeUri
        if (!tree.isNullOrEmpty()) {
            try {
                return SaveTarget.UriTarget(Uri.parse(tree))
            } catch (ignored: Exception) {
            }
        }
        return SaveTarget.MediaStoreTarget
    }

    fun setDownloadTree(
        uri: Uri,
        display: String,
    ) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (ignored: Exception) {
        }
        updateSettings { it.copy(downloadTreeUri = uri.toString(), downloadDisplay = display, downloadPath = display) }
    }

    fun applyPortChange(newPort: Int): Boolean {
        if (newPort == _settings.value.port) return true
        if (hasActiveIncomingTransfer()) {
            _sessionMessage.value = context.getString(R.string.msg_busy_cannot_change_network)
            return false
        }
        updateSettings { it.copy(port = newPort) }
        scope.launch(Dispatchers.IO) { restartServerAndSyncPort(notifyUser = true) }
        return true
    }

    fun applyUseHttpsChange(useHttps: Boolean) {
        if (useHttps == _settings.value.useHttps) return
        if (hasActiveIncomingTransfer()) {
            _sessionMessage.value = context.getString(R.string.msg_busy_cannot_change_network)
            return
        }
        updateSettings { it.copy(useHttps = useHttps) }
        scope.launch(Dispatchers.IO) { restartServerAndSyncPort(notifyUser = false) }
    }

    /**
     * 端口与协议变更都要重启服务端：串行化避免两次变更互相覆盖回写，
     * 重启后统一同步真实监听端口并重新广播，否则对端仍会按旧端口连接。
     */
    private suspend fun restartServerAndSyncPort(notifyUser: Boolean) =
        serverRestartMutex.withLock {
            restartServerLocked(notifyUser)
        }

    /** 调用方须已持有 [serverRestartMutex]。 */
    private suspend fun restartServerLocked(notifyUser: Boolean) {
        server.stop()
        server.start()
        syncBoundPortFromServer(notifyUser)
        discoveryService.sendAnnouncement()
    }

    /**
     * 正在接收时重启服务端会丢弃会话并中断对方上传，故此时拒绝修改端口与 HTTPS 开关。
     * 界面读取设置状态，因此拒绝后开关会自动回弹，并由提示告知原因。
     */
    private fun hasActiveIncomingTransfer(): Boolean =
        _activeSessions.value.any {
            it.isIncoming && (it.status == TransferStatus.InProgress || it.status == TransferStatus.WaitingApproval)
        }

    /**
     * 端口被占用时服务端会自动顺延，这里把真实监听端口回写为设置值，保证设置页与 Web Share 链接一致。
     * [notifyUser] 仅在用户主动改端口时为 true：未顺延时也要给出确认提示，避免用户以为改动未生效。
     */
    private fun syncBoundPortFromServer(notifyUser: Boolean = false) {
        val boundPort = server.getBoundPort()
        if (boundPort <= 0) {
            _serverPort.value = 0
            return
        }
        _serverPort.value = boundPort
        val requestedPort = _settings.value.port
        if (boundPort == requestedPort) {
            if (notifyUser) _sessionMessage.value = context.getString(R.string.toast_port_updated, boundPort)
            return
        }
        updateSettings { it.copy(port = boundPort) }
        _sessionMessage.value = context.getString(R.string.msg_port_occupied_fallback, requestedPort, boundPort)
    }

    fun startShare(files: List<FileItem>) {
        if (files.isEmpty() || _shares.value.isNotEmpty()) return
        val session = ShareSession(files = files)
        _shares.value = listOf(session)
        discoveryService.sendAnnouncement()
    }

    fun stopShare() {
        if (_shares.value.isEmpty()) return
        _shares.value = emptyList()
        discoveryService.sendAnnouncement()
    }

    companion object {
        private const val TAG = "LocalSendTransfer"

        /** 离线设备清理轮询间隔：upsert 只在收包时被动清理，长时间无广播需定时兜底。 */
        private const val DEVICE_PRUNE_INTERVAL_MS = 10_000L

        /** 并发上传上限：对齐官方 upload_isolate.dart 的 _concurrency = 2，单条 TCP 流吃不满局域网。 */
        private const val SEND_CONCURRENCY = 2

        /** 非终结态会话快照的最小发布间隔：采样 10 Hz，发布降到 5 Hz。 */
        private const val SNAPSHOT_PUBLISH_INTERVAL_MS = 200L

        @Volatile
        private var instance: LocalSendManager? = null

        fun getInstance(): LocalSendManager? = instance

        fun getOrCreate(context: Context): LocalSendManager {
            instance?.let { return it }
            synchronized(this) {
                instance?.let { return it }
                return LocalSendManager(context.applicationContext).also { instance = it }
            }
        }
    }
}

/**
 * 解析历史重发的目标设备：优先使用在线列表，其次实时 `/info` 探测（获取 HTTPS 协议与证书指纹），
 * 探测失败再回退到已收藏记录或无指纹 HTTP 兜底（避免空指纹走 HTTPS 触发证书校验必败）。
 */
internal fun resolveResendTarget(
    item: TransferHistoryItem,
    liveDevice: Device?,
    favoriteDevice: Device?,
    probeDevice: (ip: String, port: Int) -> Device?,
): Device {
    if (liveDevice != null) return liveDevice
    val probePort = favoriteDevice?.port ?: NetworkConstants.DEFAULT_PORT
    return probeDevice(item.deviceIp, probePort)
        ?: favoriteDevice
        ?: Device(
            alias = item.deviceAlias,
            fingerprint = "",
            port = NetworkConstants.DEFAULT_PORT,
            protocol = "http",
            ip = item.deviceIp,
        )
}

/**
 * 解析发送前离线收藏设备的最新连接信息：仅当目标是未在线的已收藏设备且具备 IP/端口时，
 * 通过 `/info` 探查其最新协议与证书指纹，探测失败则保留原收藏记录。
 */
internal fun resolveFavoriteSendTarget(
    targetDevice: Device,
    isOnline: Boolean,
    isFavorite: Boolean,
    probeDevice: (ip: String, port: Int) -> Device?,
): Device {
    if (isOnline || !isFavorite || targetDevice.ip.isBlank() || targetDevice.port <= 0) {
        return targetDevice
    }
    return probeDevice(targetDevice.ip, targetDevice.port) ?: targetDevice
}

class PinPromptSlot {
    private val _state = MutableStateFlow<PinPromptRequest?>(null)
    val state: StateFlow<PinPromptRequest?> = _state.asStateFlow()

    fun tryPublish(
        prompt: PinPromptRequest,
        onOccupied: () -> Unit,
    ): Boolean {
        if (_state.compareAndSet(null, prompt)) return true
        onOccupied()
        return false
    }

    fun clear(sessionId: String) {
        while (true) {
            val current = _state.value ?: return
            if (current.sessionId != sessionId) return
            if (_state.compareAndSet(current, null)) return
        }
    }
}

class HistoryPersistenceOrder<T> {
    private val mutex = Mutex()
    private val updateLock = Any()
    private val requestedRevision = AtomicLong()
    private var isLoading = false
    private val pendingTransforms = mutableListOf<(T) -> T>()

    fun request(): Long = requestedRevision.incrementAndGet()

    fun beginLoad() =
        synchronized(updateLock) {
            isLoading = true
            pendingTransforms.clear()
        }

    fun completeLoad(
        loaded: T,
        apply: (T) -> Unit,
        persist: (T) -> Unit,
    ) = synchronized(updateLock) {
        var merged = loaded
        pendingTransforms.forEach { transform -> merged = transform(merged) }
        val changedWhileLoading = pendingTransforms.isNotEmpty()
        pendingTransforms.clear()
        isLoading = false
        apply(merged)
        if (changedWhileLoading) persist(merged)
    }

    fun updateState(
        state: MutableStateFlow<T>,
        transform: (T) -> T,
        persist: (T) -> Unit,
    ) = synchronized(updateLock) {
        while (true) {
            val current = state.value
            val updated = transform(current)
            if (state.compareAndSet(current, updated)) {
                if (isLoading) {
                    pendingTransforms += transform
                } else {
                    persist(updated)
                }
                return@synchronized
            }
        }
    }

    suspend fun writeIfLatest(
        revision: Long,
        write: suspend () -> Unit,
    ): Boolean {
        mutex.lock()
        try {
            if (revision != requestedRevision.get()) return false
            write()
            return true
        } finally {
            mutex.unlock()
        }
    }
}
