package org.localsend.miuix

import android.content.ContextWrapper
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.localsend.miuix.core.LocalSendRoutes
import org.localsend.miuix.model.Device
import org.localsend.miuix.model.FileItem
import org.localsend.miuix.network.FingerprintTrust
import org.localsend.miuix.network.LocalSendClient
import java.net.InetSocketAddress
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LocalSendClientCancellationTest {
    private class TestContext : ContextWrapper(null)

    @Test
    fun cancellationAfterHashPrefillDoesNotStartRemoteSession() =
        runBlocking {
            val handshakeRequests = AtomicInteger()
            val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.createContext(LocalSendRoutes.PREPARE_UPLOAD) { exchange ->
                handshakeRequests.incrementAndGet()
                exchange.sendResponseHeaders(204, -1)
                exchange.close()
            }
            server.start()
            try {
                val localDevice = Device(alias = "Sender", fingerprint = "", ip = "127.0.0.1")
                val targetDevice =
                    Device(
                        alias = "Receiver",
                        fingerprint = "",
                        port = server.address.port,
                        protocol = "http",
                        ip = "127.0.0.1",
                    )
                val client = LocalSendClient(TestContext()) { localDevice }
                val cancelChecks = AtomicInteger()

                val result =
                    client.prepareUpload(
                        targetDevice = targetDevice,
                        files = listOf(FileItem(id = "text", name = "message.txt", textContent = "body")),
                        shouldCancel = { cancelChecks.incrementAndGet() > 1 },
                    )

                assertTrue("Cancellation after hash prefill must fail the handshake", result.isFailure)
                assertEquals("Canceled preparation must not contact the receiver", 0, handshakeRequests.get())
            } finally {
                server.stop(0)
            }
        }

    @Test
    fun concurrentPinAndUnpinKeepOutstandingPinAccepted() {
        val fingerprint = "11:22:33:44"
        val iterations = 20_000
        val barrier = CyclicBarrier(3)
        val executor = Executors.newFixedThreadPool(2)
        FingerprintTrust.clear()
        try {
            FingerprintTrust.pin(fingerprint)
            val unpinWorker =
                executor.submit {
                    repeat(iterations) {
                        barrier.await(5, TimeUnit.SECONDS)
                        FingerprintTrust.unpin(fingerprint)
                        barrier.await(5, TimeUnit.SECONDS)
                    }
                }
            val pinWorker =
                executor.submit {
                    repeat(iterations) {
                        barrier.await(5, TimeUnit.SECONDS)
                        FingerprintTrust.pin(fingerprint)
                        barrier.await(5, TimeUnit.SECONDS)
                    }
                }

            repeat(iterations) {
                barrier.await(5, TimeUnit.SECONDS)
                barrier.await(5, TimeUnit.SECONDS)
                assertTrue("A completed pin must remain accepted while held", FingerprintTrust.isAccepted(fingerprint))
                FingerprintTrust.unpin(fingerprint)
                FingerprintTrust.pin(fingerprint)
            }
            unpinWorker.get(5, TimeUnit.SECONDS)
            pinWorker.get(5, TimeUnit.SECONDS)
        } finally {
            FingerprintTrust.clear()
            executor.shutdownNow()
        }
    }
}
