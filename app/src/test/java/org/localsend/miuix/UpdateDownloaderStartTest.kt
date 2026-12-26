package org.localsend.miuix

import android.content.ContextWrapper
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.localsend.miuix.updates.UpdateAsset
import org.localsend.miuix.updates.UpdateDownloadState
import org.localsend.miuix.updates.UpdateDownloader
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class UpdateDownloaderStartTest {
    @Test
    fun `cancel disconnects a response stalled before its first body byte`() {
        val headersSent = CountDownLatch(1)
        val peerClosed = CountDownLatch(1)
        val serverSocket = ServerSocket(0)
        val acceptedSocket = AtomicReference<Socket?>()
        val serverExecutor = Executors.newSingleThreadExecutor()
        serverExecutor.submit {
            serverSocket.accept().use { socket ->
                acceptedSocket.set(socket)
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.US_ASCII))
                while (reader.readLine()?.isNotEmpty() == true) {
                    // Consume the request headers before watching for the client's close.
                }
                socket.getOutputStream().write(
                    "HTTP/1.1 200 OK\r\nContent-Length: 1\r\nConnection: keep-alive\r\n\r\n".toByteArray(Charsets.US_ASCII),
                )
                socket.getOutputStream().flush()
                headersSent.countDown()
                try {
                    if (socket.getInputStream().read() == -1) peerClosed.countDown()
                } catch (_: java.io.IOException) {
                    peerClosed.countDown()
                }
            }
        }

        val cacheDir = Files.createTempDirectory("localsend-update-cancel-test").toFile()
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + Dispatchers.IO)
        val downloader = UpdateDownloader(TestContext(cacheDir), scope)
        try {
            downloader.start(
                UpdateAsset(
                    name = "update.apk",
                    size = 0L,
                    downloadUrl = "http://127.0.0.1:${serverSocket.localPort}/update.apk",
                ),
            )

            assertTrue("The response headers were not sent", headersSent.await(2, TimeUnit.SECONDS))
            runBlocking {
                withTimeout(2_000) {
                    downloader.state.first { it is UpdateDownloadState.Downloading && it.total == 1L }
                }
            }
            downloader.cancel()

            assertTrue(
                "cancel() must close the socket even while the body read is blocked",
                peerClosed.await(2, TimeUnit.SECONDS),
            )
        } finally {
            downloader.cancel()
            acceptedSocket.get()?.close()
            serverSocket.close()
            runBlocking {
                withTimeout(2_000) {
                    scopeJob.cancelAndJoin()
                }
            }
            serverExecutor.shutdownNow()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun `start publishes downloading while server has not sent response headers`() {
        val requestEntered = CountDownLatch(1)
        val secondRequestEntered = CountDownLatch(1)
        val releaseResponse = CountDownLatch(1)
        val requestCount = AtomicInteger()
        val serverExecutor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = serverExecutor
        server.createContext("/update.apk") { exchange ->
            if (requestCount.incrementAndGet() > 1) secondRequestEntered.countDown()
            requestEntered.countDown()
            try {
                releaseResponse.await(3, TimeUnit.SECONDS)
                val body = byteArrayOf(1)
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        server.start()

        val cacheDir = Files.createTempDirectory("localsend-update-test").toFile()
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + Dispatchers.IO)
        val downloader = UpdateDownloader(TestContext(cacheDir), scope)
        val asset =
            UpdateAsset(
                name = "update.apk",
                size = 1L,
                downloadUrl = "http://127.0.0.1:${server.address.port}/update.apk",
            )
        try {
            downloader.start(asset)

            assertTrue("The download request did not reach the test server", requestEntered.await(2, TimeUnit.SECONDS))
            assertTrue(
                "start() must publish an active state before waiting on network headers",
                downloader.state.value is UpdateDownloadState.Downloading,
            )
            downloader.start(asset)
            assertFalse(
                "a second start must not open another request while the first is active",
                secondRequestEntered.await(250, TimeUnit.MILLISECONDS),
            )
        } finally {
            downloader.cancel()
            releaseResponse.countDown()
            server.stop(0)
            runBlocking {
                withTimeout(2_000) {
                    scopeJob.cancelAndJoin()
                }
            }
            serverExecutor.shutdownNow()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun `a canceled download cannot delete the APK produced by its retry`() {
        val oldAttemptEntered = CountDownLatch(1)
        val resumeOldAttempt = CountDownLatch(1)
        val cacheDirRequests = AtomicInteger()
        val cacheDir = Files.createTempDirectory("localsend-update-retry-test").toFile()
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + Dispatchers.IO)
        val context =
            TestContext(cacheDir) {
                if (cacheDirRequests.incrementAndGet() == 1) {
                    oldAttemptEntered.countDown()
                    check(resumeOldAttempt.await(10, TimeUnit.SECONDS))
                }
            }
        val downloader = UpdateDownloader(context, scope)
        val body = byteArrayOf(1, 2, 3, 4)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/download.apk") { exchange ->
            exchange.responseHeaders.add("Location", "/release.apk")
            exchange.sendResponseHeaders(302, -1L)
            exchange.close()
        }
        server.createContext("/release.apk") { exchange ->
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()

        val asset = UpdateAsset("update.apk", body.size.toLong(), "http://127.0.0.1:${server.address.port}/download.apk")
        try {
            downloader.start(asset)
            assertTrue("The first download did not reach the cache directory lookup", oldAttemptEntered.await(2, TimeUnit.SECONDS))
            val oldAttempt = scopeJob.children.single()
            downloader.cancel()
            downloader.start(asset)

            val retry =
                runBlocking {
                    withTimeout(3_000) { downloader.state.first { it is UpdateDownloadState.Done } as UpdateDownloadState.Done }
                }
            resumeOldAttempt.countDown()
            runBlocking { withTimeout(2_000) { oldAttempt.join() } }

            assertTrue("The canceled download deleted the retry's APK", retry.file.isFile)
            assertArrayEquals(body, retry.file.readBytes())
        } finally {
            resumeOldAttempt.countDown()
            downloader.cancel()
            server.stop(0)
            runBlocking { withTimeout(2_000) { scopeJob.cancelAndJoin() } }
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun `download uses the system proxy selector for every redirect target`() {
        val body = byteArrayOf(4, 3, 2, 1)
        val firstRequestTarget = AtomicReference<String?>()
        val secondRequestTarget = AtomicReference<String?>()
        val selectedHosts = Collections.synchronizedList(mutableListOf<String>())
        val serverExecutor = Executors.newCachedThreadPool()
        val firstProxy = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        firstProxy.executor = serverExecutor
        firstProxy.createContext("/") { exchange ->
            firstRequestTarget.set(exchange.requestURI.toString())
            exchange.responseHeaders.add("Location", "http://update-cdn.invalid/release.apk")
            exchange.sendResponseHeaders(302, -1L)
            exchange.close()
        }
        val secondProxy = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        secondProxy.executor = serverExecutor
        secondProxy.createContext("/") { exchange ->
            secondRequestTarget.set(exchange.requestURI.toString())
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        firstProxy.start()
        secondProxy.start()

        val originalSelector = ProxySelector.getDefault()
        ProxySelector.setDefault(
            object : ProxySelector() {
                override fun select(uri: URI): MutableList<Proxy> {
                    selectedHosts += uri.host
                    val proxyAddress =
                        when (uri.host) {
                            "update-origin.invalid" -> firstProxy.address
                            "update-cdn.invalid" -> secondProxy.address
                            else -> error("Unexpected proxy selection host: ${uri.host}")
                        }
                    return mutableListOf(Proxy(Proxy.Type.HTTP, proxyAddress))
                }

                override fun connectFailed(
                    uri: URI,
                    socketAddress: SocketAddress,
                    exception: IOException,
                ) = throw AssertionError("The selected proxy failed for $uri", exception)
            },
        )

        val cacheDir = Files.createTempDirectory("localsend-update-proxy-test").toFile()
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + Dispatchers.IO)
        val downloader = UpdateDownloader(TestContext(cacheDir), scope)
        try {
            downloader.start(
                UpdateAsset(
                    name = "update.apk",
                    size = body.size.toLong(),
                    downloadUrl = "http://update-origin.invalid/start",
                ),
            )

            val result =
                runBlocking {
                    withTimeout(3_000) {
                        downloader.state.first { it is UpdateDownloadState.Done } as UpdateDownloadState.Done
                    }
                }

            assertArrayEquals(body, result.file.readBytes())
            assertEquals("http://update-origin.invalid/start", firstRequestTarget.get())
            assertEquals("http://update-cdn.invalid/release.apk", secondRequestTarget.get())
            assertEquals(listOf("update-origin.invalid", "update-cdn.invalid"), selectedHosts.toList())
        } finally {
            downloader.cancel()
            try {
                runBlocking { withTimeout(2_000) { scopeJob.cancelAndJoin() } }
            } finally {
                ProxySelector.setDefault(originalSelector)
                firstProxy.stop(0)
                secondProxy.stop(0)
                serverExecutor.shutdownNow()
                cacheDir.deleteRecursively()
            }
        }
    }

    private class TestContext(
        private val cacheDir: File,
        private val beforeCacheDirLookup: () -> Unit = {},
    ) : ContextWrapper(null) {
        override fun getCacheDir(): File {
            beforeCacheDirLookup()
            return cacheDir
        }
    }
}
