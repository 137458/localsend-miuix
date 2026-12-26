package org.localsend.miuix

import android.content.ContextWrapper
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsParameters
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.localsend.miuix.core.AppJson
import org.localsend.miuix.core.LocalSendRoutes
import org.localsend.miuix.manager.resolveFavoriteSendTarget
import org.localsend.miuix.manager.resolveResendTarget
import org.localsend.miuix.model.Device
import org.localsend.miuix.model.DeviceType
import org.localsend.miuix.model.FileItem
import org.localsend.miuix.model.PrepareUploadResponseDto
import org.localsend.miuix.model.SaveTarget
import org.localsend.miuix.model.TransferHistoryItem
import org.localsend.miuix.model.TransferStatus
import org.localsend.miuix.network.FingerprintTrust
import org.localsend.miuix.network.IncomingDecision
import org.localsend.miuix.network.InfoProbe
import org.localsend.miuix.network.LocalSendClient
import org.localsend.miuix.network.LocalSendServer
import org.localsend.miuix.network.SslHelper
import org.localsend.miuix.network.TlsStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * 覆盖 HTTPS 协议从 TLS 证书生成、`/info` 探测发现到 `prepare-upload` / `upload` 传输的全链路验证。
 */
class LocalSendHttpsTransferTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var tempFilesDir: File
    private lateinit var context: ContextWrapper

    @Before
    fun setUp() {
        tempFilesDir = tempFolder.newFolder("tls_files")
        context =
            object : ContextWrapper(null) {
                override fun getFilesDir(): File = tempFilesDir

                override fun getCacheDir(): File = tempFilesDir

                override fun getApplicationContext(): android.content.Context = this
            }
        FingerprintTrust.clear()
        FingerprintTrust.resetSslContext()
        SslHelper.resetSslContext()
        TlsStore.init(context)
    }

    @After
    fun tearDown() {
        FingerprintTrust.clear()
        FingerprintTrust.resetSslContext()
        SslHelper.resetSslContext()
    }

    @Test
    fun nettyHttpsServerSupportsInfoProbeAndPrepareUpload() =
        runBlocking {
            val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val peerFingerprint = TlsStore.fingerprint(context)
            val serverDevice =
                Device(
                    alias = "NettyReceiver",
                    version = "2.2",
                    deviceModel = "TestPhone",
                    deviceType = DeviceType.mobile,
                    fingerprint = peerFingerprint,
                    port = 0,
                    protocol = "https",
                    ip = "127.0.0.1",
                )
            val server =
                LocalSendServer(
                    context = context,
                    scope = serverScope,
                    getPort = { findFreeTcpPort() },
                    getLocalDevice = { serverDevice.copy(port = 53317) },
                    isQuickSave = { true },
                    isQuickSaveFavoritesOnly = { false },
                    isFavoriteDevice = { false },
                    getSaveTarget = { SaveTarget.MediaStoreTarget },
                    getPin = { null },
                    getUseHttps = { true },
                    getShares = { emptyList() },
                    onDeviceDiscovered = {},
                    onIncomingRequest = { IncomingDecision.AcceptAll },
                    onSessionUpdated = {},
                )

            try {
                server.start()
                val port = server.getBoundPort()
                assertTrue("HTTPS server should bind a valid port", port > 0)

                val probed =
                    InfoProbe.probe(
                        targetIp = "127.0.0.1",
                        port = port,
                        json = AppJson.default,
                        localFingerprint = "",
                        requireBodyFingerprintMatch = true,
                        connectTimeoutMs = 3_000,
                        readTimeoutMs = 3_000,
                        followRedirects = false,
                    )
                assertNotNull("InfoProbe should discover Netty HTTPS server", probed)
                assertEquals("https", probed!!.protocol)
                assertEquals(peerFingerprint, probed.fingerprint)

                val clientDevice =
                    Device(
                        alias = "TestSender",
                        version = "2.2",
                        deviceType = DeviceType.mobile,
                        fingerprint = peerFingerprint,
                        port = 53399,
                        protocol = "https",
                        ip = "127.0.0.1",
                    )
                val client = LocalSendClient(context) { clientDevice }
                val text = "hello over tls"
                val fileItem =
                    FileItem(
                        id = "text-1",
                        name = "message.txt",
                        size = text.toByteArray(Charsets.UTF_8).size.toLong(),
                        textContent = text,
                        mimeType = "text/plain",
                    )

                // 自排除校验用 localFingerprint="" 已绕开，这里验证经探测得到的 HTTPS 设备可直接完成握手传输
                val handshake = client.prepareUpload(probed.copy(port = port), listOf(fileItem))
                assertTrue(
                    "HTTPS prepareUpload failed: ${handshake.exceptionOrNull()?.message}",
                    handshake.isSuccess,
                )
                assertTrue(handshake.getOrThrow().completedImmediately)
            } finally {
                server.stop()
                serverScope.cancel()
            }
        }

    @Test
    fun httpsUploadPresentsClientCertAndTransmitsPayloadOverTls() =
        runBlocking {
            val keystore = TlsStore.loadKeyStore(context)
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            kmf.init(keystore, TlsStore.STORE_PASSWORD.toCharArray())
            val sslContext =
                SSLContext.getInstance("TLS").apply {
                    init(
                        kmf.keyManagers,
                        arrayOf<TrustManager>(
                            object : X509TrustManager {
                                override fun checkClientTrusted(
                                    chain: Array<out X509Certificate>?,
                                    authType: String?,
                                ) {}

                                override fun checkServerTrusted(
                                    chain: Array<out X509Certificate>?,
                                    authType: String?,
                                ) {}

                                override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
                            },
                        ),
                        SecureRandom(),
                    )
                }

            val observedClientCertFp = AtomicReference<String?>(null)
            val receivedPayload = ByteArrayOutputStream()
            val peerFingerprint = TlsStore.fingerprint(context)

            val httpsServer = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            httpsServer.httpsConfigurator =
                object : HttpsConfigurator(sslContext) {
                    override fun configure(params: HttpsParameters) {
                        val engine = sslContext.createSSLEngine()
                        val sslParams = engine.sslParameters
                        sslParams.wantClientAuth = true
                        params.setSSLParameters(sslParams)
                    }
                }

            httpsServer.createContext(LocalSendRoutes.INFO_V2) { exchange ->
                val dtoJson =
                    """{"alias":"PeerTLS","version":"2.2","deviceType":"desktop","fingerprint":"$peerFingerprint","port":${httpsServer.address.port},"protocol":"https"}"""
                val bytes = dtoJson.toByteArray(Charsets.UTF_8)
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }

            httpsServer.createContext(LocalSendRoutes.PREPARE_UPLOAD) { exchange ->
                val httpsExchange = exchange as com.sun.net.httpserver.HttpsExchange
                val clientCert = httpsExchange.sslSession.peerCertificates?.firstOrNull() as? X509Certificate
                observedClientCertFp.set(clientCert?.let { FingerprintTrust.sha256(it) })
                exchange.requestBody.readAllBytes()
                val response =
                    AppJson.default
                        .encodeToString(
                            PrepareUploadResponseDto.serializer(),
                            PrepareUploadResponseDto(
                                sessionId = "sess-https-1",
                                files = mapOf("file-1" to "tok-1"),
                            ),
                        ).toByteArray(Charsets.UTF_8)
                exchange.sendResponseHeaders(200, response.size.toLong())
                exchange.responseBody.use { it.write(response) }
            }

            httpsServer.createContext(LocalSendRoutes.UPLOAD) { exchange ->
                val body = exchange.requestBody.readAllBytes()
                receivedPayload.writeBytes(body)
                exchange.sendResponseHeaders(200, -1)
                exchange.close()
            }

            httpsServer.start()
            val port = httpsServer.address.port

            try {
                val probed =
                    InfoProbe.probe(
                        targetIp = "127.0.0.1",
                        port = port,
                        json = AppJson.default,
                        localFingerprint = "",
                        requireBodyFingerprintMatch = true,
                        connectTimeoutMs = 3_000,
                        readTimeoutMs = 3_000,
                        followRedirects = false,
                    )
                assertNotNull(probed)
                assertEquals("https", probed!!.protocol)

                val clientDevice =
                    Device(
                        alias = "Sender",
                        version = "2.2",
                        deviceType = DeviceType.mobile,
                        fingerprint = peerFingerprint,
                        port = 53317,
                        protocol = "https",
                        ip = "127.0.0.1",
                    )
                val client = LocalSendClient(context) { clientDevice }
                val payload = ByteArray(16 * 1024) { (it % 251).toByte() }
                val tempFile = tempFolder.newFile("payload.bin").apply { writeBytes(payload) }
                val fileItem =
                    FileItem(
                        id = "file-1",
                        name = "payload.bin",
                        size = payload.size.toLong(),
                        path = tempFile.absolutePath,
                        mimeType = "application/octet-stream",
                    )

                val prep = client.prepareUpload(probed, listOf(fileItem))
                assertTrue("prepareUpload failed: ${prep.exceptionOrNull()?.message}", prep.isSuccess)
                val handshake = prep.getOrThrow()
                assertEquals("https", handshake.activeDevice.protocol)
                assertEquals(peerFingerprint, observedClientCertFp.get())

                val upload =
                    client.uploadFile(
                        targetDevice = handshake.activeDevice,
                        sessionId = handshake.response.sessionId,
                        fileItem = fileItem,
                        token = handshake.response.files.getValue("file-1"),
                        onProgress = { _, _ -> },
                    )
                assertTrue("uploadFile failed: ${upload.exceptionOrNull()?.message}", upload.isSuccess)
                assertArrayEquals(payload, receivedPayload.toByteArray())
            } finally {
                httpsServer.stop(0)
            }
        }

    @Test
    fun resolveResendTargetPrefersLiveOrProbedHttpsAndAvoidsBlankFingerprintHttps() {
        val history =
            TransferHistoryItem(
                deviceAlias = "Peer",
                deviceIp = "192.168.1.88",
                isIncoming = false,
                fileCount = 1,
                totalSize = 100L,
                status = TransferStatus.Completed,
                fileNames = listOf("a.txt"),
            )
        val liveHttps = Device(alias = "Peer", fingerprint = "live-fp", port = 53317, protocol = "https", ip = "192.168.1.88")
        val staleHttpFavorite = Device(alias = "Peer", fingerprint = "fav-fp", port = 53317, protocol = "http", ip = "192.168.1.88")
        val probedHttps = Device(alias = "Peer", fingerprint = "probed-fp", port = 53318, protocol = "https", ip = "192.168.1.88")

        // 1. 在线列表命中时直接复用在线 HTTPS 设备
        val fromLive =
            resolveResendTarget(history, liveHttps, staleHttpFavorite) { _, _ ->
                error("should not probe when live device exists")
            }
        assertEquals(liveHttps, fromLive)

        // 2. 不在在线列表时优先实时探测升级到 HTTPS
        val fromProbe = resolveResendTarget(history, null, staleHttpFavorite) { _, _ -> probedHttps }
        assertEquals(probedHttps, fromProbe)

        // 3. 探测失败但无收藏记录时，回退无指纹 HTTP 而非必败的空指纹 HTTPS
        val fallback = resolveResendTarget(history, null, null) { _, _ -> null }
        assertEquals("http", fallback.protocol)
        assertEquals("", fallback.fingerprint)
    }

    @Test
    fun sslSocketFactoriesDoNotFreezeBeforeTlsStoreInit() {
        TlsStore.clearForTest()
        val preInitFactory = SslHelper.sslSocketFactory
        val preInitPinnedFactory = FingerprintTrust.pinnedSslSocketFactory

        TlsStore.init(context)
        val initializedFactory = SslHelper.sslSocketFactory
        val initializedPinnedFactory = FingerprintTrust.pinnedSslSocketFactory

        assertNotSame(
            "SslHelper.sslSocketFactory must not freeze a keyless factory before TlsStore.init",
            preInitFactory,
            initializedFactory,
        )
        assertNotSame(
            "FingerprintTrust.pinnedSslSocketFactory must not freeze a keyless factory before TlsStore.init",
            preInitPinnedFactory,
            initializedPinnedFactory,
        )
        assertSame(initializedFactory, SslHelper.sslSocketFactory)
        assertSame(initializedPinnedFactory, FingerprintTrust.pinnedSslSocketFactory)
    }

    @Test
    fun resolveFavoriteSendTargetProbesOfflineFavoriteAndSkipsOnlineOrNonFavorite() {
        val staleFavorite = Device(alias = "Peer", fingerprint = "old-fp", port = 53317, protocol = "http", ip = "192.168.1.90")
        val probedHttps = Device(alias = "Peer", fingerprint = "new-fp", port = 53317, protocol = "https", ip = "192.168.1.90")

        // 1. 离线收藏设备应触发实时探测并升级到最新协议与指纹
        val upgraded =
            resolveFavoriteSendTarget(
                targetDevice = staleFavorite,
                isOnline = false,
                isFavorite = true,
                probeDevice = { _, _ -> probedHttps },
            )
        assertEquals(probedHttps, upgraded)

        // 2. 离线收藏探测失败时保留原收藏记录
        val keptOnFailure =
            resolveFavoriteSendTarget(
                targetDevice = staleFavorite,
                isOnline = false,
                isFavorite = true,
                probeDevice = { _, _ -> null },
            )
        assertEquals(staleFavorite, keptOnFailure)

        // 3. 已在线收藏设备或非收藏设备不额外探测
        val onlineKept =
            resolveFavoriteSendTarget(
                targetDevice = staleFavorite,
                isOnline = true,
                isFavorite = true,
                probeDevice = { _, _ -> error("online device should not be re-probed") },
            )
        assertEquals(staleFavorite, onlineKept)

        val nonFavoriteKept =
            resolveFavoriteSendTarget(
                targetDevice = staleFavorite,
                isOnline = false,
                isFavorite = false,
                probeDevice = { _, _ -> error("non-favorite device should not be probed here") },
            )
        assertEquals(staleFavorite, nonFavoriteKept)
    }

    @Test
    fun serverStartResetsBoundPortWhenStartFails() {
        val brokenContext =
            object : ContextWrapper(null) {
                override fun getFilesDir(): File = File(tempFilesDir, "non_existent_parent\u0000invalid")

                override fun getCacheDir(): File = tempFilesDir

                override fun getApplicationContext(): android.content.Context = this
            }
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server =
            LocalSendServer(
                context = brokenContext,
                scope = serverScope,
                getPort = { -1 },
                getLocalDevice = { Device(alias = "Broken", fingerprint = "", ip = "127.0.0.1") },
                isQuickSave = { false },
                isQuickSaveFavoritesOnly = { false },
                isFavoriteDevice = { false },
                getSaveTarget = { SaveTarget.MediaStoreTarget },
                getPin = { null },
                getUseHttps = { false },
                getShares = { emptyList() },
                onDeviceDiscovered = {},
                onIncomingRequest = { IncomingDecision.Rejected },
                onSessionUpdated = {},
            )
        try {
            server.start()
            assertEquals(0, server.getBoundPort())
        } finally {
            server.stop()
            serverScope.cancel()
        }
    }

    private fun findFreeTcpPort(): Int =
        java.net.ServerSocket(0).use { socket ->
            socket.localPort
        }
}
