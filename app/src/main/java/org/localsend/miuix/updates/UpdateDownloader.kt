package org.localsend.miuix.updates

import android.content.Context
import android.os.SystemClock
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.URI

internal class UpdateTransferException(
    val failure: UpdateDownloadFailure,
    cause: Throwable? = null,
) : Exception(cause)

/**
 * 进程级下载器：关掉弹窗不会取消，更新页与弹窗共用同一份 [state]。
 */
class UpdateDownloader(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val state: StateFlow<UpdateDownloadState> = _state.asStateFlow()

    private var job: kotlinx.coroutines.Job? = null
    private var generation = 0

    @Synchronized
    fun start(asset: UpdateAsset) {
        if (_state.value is UpdateDownloadState.Downloading) return
        generation += 1
        val attempt = generation
        _state.value = UpdateDownloadState.Downloading(downloaded = 0L, total = asset.size, speedBytesPerSec = 0L)
        val downloadJob = scope.launch(Dispatchers.IO) { runDownload(asset, attempt) }
        job = downloadJob
        downloadJob.invokeOnCompletion { cause ->
            if (cause is CancellationException) publish(attempt, UpdateDownloadState.Idle)
        }
    }

    fun cancel() {
        synchronized(this) {
            generation += 1
            job?.cancel()
            job = null
            _state.value = UpdateDownloadState.Idle
        }
    }

    @Synchronized
    fun reset() {
        if (_state.value is UpdateDownloadState.Downloading) return
        _state.value = UpdateDownloadState.Idle
    }

    private fun publish(
        attempt: Int,
        state: UpdateDownloadState,
    ) {
        synchronized(this) {
            if (attempt == generation) _state.value = state
        }
    }

    private suspend fun runDownload(
        asset: UpdateAsset,
        attempt: Int,
    ) {
        val dir = File(context.cacheDir, "update")
        val safeName = asset.name.substringAfterLast('/').ifBlank { "localsend-update.apk" }
        // 每次尝试独立文件，取消/重试不会互相踩到半包
        val target = File(dir, "$attempt-$safeName")

        try {
            currentCoroutineContext().ensureActive()
            if (!dir.exists() && !dir.mkdirs()) {
                throw UpdateTransferException(UpdateDownloadFailure.WRITE)
            }
            // 上一次完成或中断的包不再需要
            currentCoroutineContext().ensureActive()
            val staleFiles = dir.listFiles().orEmpty()
            currentCoroutineContext().ensureActive()
            staleFiles.forEach { it.delete() }

            executeFollowingRedirects(asset.downloadUrl) { response ->
                currentCoroutineContext().ensureActive()
                if (response.status.value !in 200..299) {
                    throw UpdateTransferException(UpdateDownloadFailure.NETWORK)
                }
                val total =
                    response.headers[HttpHeaders.ContentLength]
                        ?.toLongOrNull()
                        ?.takeIf { it > 0L }
                        ?: asset.size
                publish(attempt, UpdateDownloadState.Downloading(downloaded = 0L, total = total, speedBytesPerSec = 0L))

                var downloaded = 0L
                var speed = 0L
                var speedTick = SystemClock.elapsedRealtime()
                var speedBytes = 0L
                val channel = response.bodyAsChannel()
                val output =
                    try {
                        FileOutputStream(target)
                    } catch (e: IOException) {
                        throw UpdateTransferException(UpdateDownloadFailure.WRITE, e)
                    }
                output.use { out ->
                    val bufferBytes = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read =
                            try {
                                channel.readAvailable(bufferBytes, 0, bufferBytes.size)
                            } catch (e: IOException) {
                                currentCoroutineContext().ensureActive()
                                throw UpdateTransferException(UpdateDownloadFailure.NETWORK, e)
                            }
                        currentCoroutineContext().ensureActive()
                        if (read == -1) break
                        if (read == 0) continue
                        try {
                            out.write(bufferBytes, 0, read)
                        } catch (e: IOException) {
                            throw UpdateTransferException(UpdateDownloadFailure.WRITE, e)
                        }
                        downloaded += read
                        val now = SystemClock.elapsedRealtime()
                        val elapsed = now - speedTick
                        if (elapsed >= 400L) {
                            val deltaBytes = downloaded - speedBytes
                            if (deltaBytes > 0L) {
                                val instant = deltaBytes * 1000L / elapsed
                                speed = if (speed <= 0L) instant else (speed * 7 + instant * 3) / 10
                            }
                            speedTick = now
                            speedBytes = downloaded
                        }
                        publish(
                            attempt,
                            UpdateDownloadState.Downloading(
                                downloaded = downloaded,
                                total = total,
                                speedBytesPerSec = speed,
                            ),
                        )
                    }
                    try {
                        out.flush()
                    } catch (e: IOException) {
                        throw UpdateTransferException(UpdateDownloadFailure.WRITE, e)
                    }
                }

                if (!downloadedSizeMatches(asset.size, downloaded)) {
                    throw UpdateTransferException(UpdateDownloadFailure.CHECKSUM)
                }
                val check =
                    try {
                        ApkDigest.verify(target, asset.digest)
                    } catch (e: IOException) {
                        throw UpdateTransferException(UpdateDownloadFailure.CHECKSUM, e)
                    }
                if (check is DigestCheck.Mismatched) {
                    throw UpdateTransferException(UpdateDownloadFailure.CHECKSUM)
                }

                publish(attempt, UpdateDownloadState.Done(target))
            }
        } catch (e: CancellationException) {
            target.delete()
            publish(attempt, UpdateDownloadState.Idle)
            throw e
        } catch (e: UpdateTransferException) {
            target.delete()
            publish(attempt, UpdateDownloadState.Failed(context.getString(e.failure.messageRes)))
        } catch (e: Exception) {
            target.delete()
            publish(attempt, UpdateDownloadState.Failed(context.getString(UpdateDownloadFailure.NETWORK.messageRes)))
        } finally {
            synchronized(this) {
                if (attempt == generation) job = null
            }
        }
    }

    private suspend fun <T> executeFollowingRedirects(
        initialUrl: String,
        consumeResponse: suspend (HttpResponse) -> T,
    ): T {
        var target =
            try {
                URI(initialUrl)
            } catch (e: Exception) {
                throw UpdateTransferException(UpdateDownloadFailure.NETWORK, e)
            }
        var redirects = 0

        while (true) {
            val hop =
                executeWithSelectedProxy(target) { response ->
                    val location = response.headers[HttpHeaders.Location]
                    if (response.status.value in REDIRECT_STATUS_CODES && location != null) {
                        RedirectHop.Follow(resolveRedirect(target, location))
                    } else {
                        RedirectHop.Complete(consumeResponse(response))
                    }
                }
            when (hop) {
                is RedirectHop.Complete -> return hop.value
                is RedirectHop.Follow -> {
                    if (redirects >= MAX_REDIRECTS) {
                        throw UpdateTransferException(UpdateDownloadFailure.NETWORK)
                    }
                    target = hop.target
                    redirects += 1
                }
            }
        }
    }

    private suspend fun <T> executeWithSelectedProxy(
        target: URI,
        consumeResponse: suspend (HttpResponse) -> T,
    ): T {
        val selector = ProxySelector.getDefault()
        val proxies = selector?.select(target)?.takeIf { it.isNotEmpty() } ?: listOf(Proxy.NO_PROXY)
        var lastFailure: Exception? = null

        for (proxy in proxies) {
            currentCoroutineContext().ensureActive()
            var client: HttpClient? = null
            var responseReceived = false
            try {
                client =
                    HttpClient(CIO) {
                        engine {
                            this.proxy = proxy.takeUnless { it.type() == Proxy.Type.DIRECT }
                        }
                        followRedirects = false
                        install(HttpTimeout) {
                            connectTimeoutMillis = 15000
                            socketTimeoutMillis = 30000
                        }
                    }
                return client
                    .prepareGet(target.toASCIIString()) {
                        header(HttpHeaders.UserAgent, "LocalSend-Miuix-App")
                    }.execute { response ->
                        responseReceived = true
                        consumeResponse(response)
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (responseReceived) throw e
                lastFailure = e
                val address = proxy.address()
                if (selector != null && proxy.type() != Proxy.Type.DIRECT && address != null) {
                    selector.connectFailed(target, address, e.toIOException())
                }
            } finally {
                client?.close()
            }
        }

        throw UpdateTransferException(UpdateDownloadFailure.NETWORK, lastFailure)
    }

    private fun resolveRedirect(
        from: URI,
        location: String,
    ): URI {
        val target =
            try {
                from.resolve(URI(location)).normalize()
            } catch (e: Exception) {
                throw UpdateTransferException(UpdateDownloadFailure.NETWORK, e)
            }
        val scheme = target.scheme?.lowercase()
        if (target.host.isNullOrBlank() || scheme !in SUPPORTED_SCHEMES) {
            throw UpdateTransferException(UpdateDownloadFailure.NETWORK)
        }
        if (from.scheme.equals("https", ignoreCase = true) && scheme == "http") {
            throw UpdateTransferException(UpdateDownloadFailure.NETWORK)
        }
        return target
    }

    private fun Exception.toIOException(): IOException = this as? IOException ?: IOException(this)

    private sealed interface RedirectHop<out T> {
        data class Follow(
            val target: URI,
        ) : RedirectHop<Nothing>

        data class Complete<T>(
            val value: T,
        ) : RedirectHop<T>
    }

    private companion object {
        val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)
        val SUPPORTED_SCHEMES = setOf("http", "https")
        const val MAX_REDIRECTS = 20
    }
}
