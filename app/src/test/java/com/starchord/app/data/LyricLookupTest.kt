package com.starchord.app.data

import com.starchord.app.core.model.ParsedLyrics
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import com.starchord.app.core.remote.SubsonicProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class LyricLookupTest {
    private val found = SubsonicProtocol.parseLyricsOrThrow(
        """{"subsonic-response":{"status":"ok","lyricsList":{"structuredLyrics":[
            {"synced":true,"line":[]},{"synced":true,"line":[{"start":100,"value":"sample"}]}
        ]}}}"""
    )

    @Test fun navidromeServerRecoversOnTheSameSongWithoutReopeningApp() = runBlocking {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requests = AtomicInteger()
        http.createContext("/rest/getLyricsBySongId.view") { exchange ->
            val code = if (requests.incrementAndGet() == 1) 503 else 200
            val bytes = """{"subsonic-response":{"status":"ok","lyricsList":{"structuredLyrics":[
                {"synced":true,"line":[{"start":450,"value":"sample"}]}
            ]}}}""".toByteArray()
            exchange.sendResponseHeaders(code, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        http.start()
        try {
            val url = "http://127.0.0.1:${http.address.port}"
            val owner = RemoteServerConfig("fixture", "Local", RemoteServerType.NAVIDROME_SUBSONIC,
                url, "fixture", "fixture", allowLocalHttp = true)
            val track = Track("1", "Sample", "Author", "", url, remoteServerId = owner.id,
                remoteSongId = "1", sourceType = TrackSourceType.NAVIDROME_SUBSONIC)
            RemoteAuthRegistry.updateServers(listOf(owner))
            val lyrics = RemoteLibraryClient.fetchRemoteLyrics(track, listOf(owner))
            assertEquals("sample", lyrics.lines.single().primaryText)
            assertEquals(2, requests.get())
        } finally {
            http.stop(0)
            RemoteAuthRegistry.updateServers(emptyList())
        }
    }

    @Test fun transientFailureRecoversWithoutRestart() = runBlocking {
        var calls = 0
        val result = resolveRemoteLyrics(listOf({
            if (++calls == 1) throw IOException()
            found
        })) {}
        assertEquals(2, calls)
        assertEquals("sample", result.lines.single().primaryText)
    }

    @Test fun missingIsDifferentFromFailure() = runBlocking {
        assertTrue(resolveRemoteLyrics(listOf({ ParsedLyrics() })).isEmpty)
        var count = 0
        assertThrows(IOException::class.java) {
            runBlocking {
                resolveRemoteLyrics(listOf({ count++; throw CatalogHttpException(503) }, { ParsedLyrics() })) {}
            }
        }
        assertEquals(2, count)
    }

    @Test fun compatibilityEndpointCanRecover() = runBlocking {
        assertSame(found, resolveRemoteLyrics(listOf({ throw UnsupportedCatalogMethod() }, { found })))
        assertSame(found, resolveRemoteLyrics(listOf({ throw CatalogHttpException(403) }, { found })))
    }

    @Test fun rejectedEnvelopeIsNotAnEmptySong() {
        for (body in listOf("not json", """{"subsonic-response":{"status":"failed"}}""")) {
            assertThrows(IllegalArgumentException::class.java) { SubsonicProtocol.parseLyricsOrThrow(body) }
        }
    }

    @Test fun doNotRetryLimitsOrCancelledTracks() {
        for (error in listOf(CancellationException(), InputLimitExceeded(1))) {
            var calls = 0
            assertThrows(error.javaClass) {
                runBlocking { resolveRemoteLyrics(listOf({ calls++; throw error }, { found })) {} }
            }
            assertEquals(1, calls)
        }
    }
}
