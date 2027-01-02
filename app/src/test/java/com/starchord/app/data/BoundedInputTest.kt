package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.zip.GZIPOutputStream

class BoundedInputTest {
    @Test fun exactLimitWorksWithUntrustworthySizeHintsAndEof() = runBlocking {
        val bytes = ByteArray(8193) { it.toByte() }
        val stream = object : ByteArrayInputStream(bytes) {
            override fun available(): Int = error("must not use the size hint")
        }
        assertArrayEquals(bytes, stream.readImportBytes(bytes.size))
        assertTrue(stream.readImportBytes(1).isEmpty())
    }

    @Test fun oversizedImportReadsOnlyOneByteBeyondTheCap() {
        val stream = ByteArrayInputStream(ByteArray(20_000))
        val error = assertThrows(InputLimitExceeded::class.java) {
            runBlocking { stream.readImportBytes(8192) }
        }
        assertEquals(8192, error.limit)
        assertEquals(20_000 - 8193, stream.available())
    }

    @Test fun stalledProviderCannotSpinForever() {
        val stream = object : InputStream() {
            override fun read() = 0
            override fun read(bytes: ByteArray, offset: Int, count: Int) = 0
        }
        assertThrows(IOException::class.java) { runBlocking { stream.readImportBytes(16) } }
    }

    @Test fun cancellationInterruptsAWaitingReadAndReleasesTheStream() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        val stream = object : InputStream() {
            override fun read(): Int {
                entered.complete(Unit)
                CountDownLatch(1).await()
                return -1
            }
            override fun close() { closed.complete(Unit) }
        }
        withTimeout(5000) {
            val read = launch { stream.use { it.readImportBytes(128) } }
            entered.await()
            read.cancelAndJoin()
            assertTrue(read.isCancelled)
            assertTrue(closed.isCompleted)
        }
    }

    @Test fun responseLimitsApplyToBytesAndPreserveBomDetection() {
        val text = byteArrayOf(0xff.toByte(), 0xfe.toByte(), 65, 0)
        assertEquals("A", text.toResponseBody().readBoundedString(4))
        assertThrows(InputLimitExceeded::class.java) { text.toResponseBody().readBoundedString(3) }
        assertThrows(InputLimitExceeded::class.java) {
            ByteArray(MAX_LYRICS_BYTES + 1).toResponseBody().readLyricBytes()
        }
    }

    @Test fun compressedChunkedResponseCannotBePublishedWhenDecodedBodyIsTooLarge() = runBlocking {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/rest/") { exchange ->
            exchange.responseHeaders.add("Content-Encoding", "gzip")
            exchange.sendResponseHeaders(200, 0)
            GZIPOutputStream(exchange.responseBody).use { output ->
                val block = ByteArray(8192) { 32 }
                repeat(MAX_CATALOG_PAGE_BYTES / block.size) { output.write(block) }
                output.write(32)
            }
        }
        http.start()
        try {
            val server = RemoteServerConfig(
                "fixture", "Fixture", RemoteServerType.NAVIDROME_SUBSONIC, "http://127.0.0.1:${http.address.port}",
                "fixture", "local-only", allowLocalHttp = true
            )
            RemoteAuthRegistry.updateServers(listOf(server))
            val result = RemoteLibraryClient.syncServerTracks(server) as CatalogResult.Failed
            assertTrue(result.reason.contains("上限"))
            assertFalse(result.reason.contains("local-only"))
        } finally {
            http.stop(0)
            RemoteAuthRegistry.updateServers(emptyList())
        }
    }
}
