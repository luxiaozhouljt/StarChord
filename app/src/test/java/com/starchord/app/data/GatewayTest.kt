package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.remote.SubsonicProtocol
import com.starchord.app.player.WebDavMediaRoute
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.Request
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/** Caddy can serve a healthy portal while its separate Navidrome upstream is unreachable. */
class GatewayTest {
    private val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val server = RemoteServerConfig("a", "Test", RemoteServerType.NAVIDROME_SUBSONIC,
        "http://127.0.0.1:${http.address.port}", "fixture", "private", allowLocalHttp = true)
    private val paths = CopyOnWriteArrayList<String>()
    private val ranges = CopyOnWriteArrayList<String>()
    private val ping = "/rest/ping.view"
    @Volatile private var errors = 1
    @Volatile private var status = 502
    @Volatile private var nextPing: String? = null
    @Volatile private var retryAfter: String? = null

    @Before fun start() {
        RemoteAuthRegistry.updateServers(listOf(server))
        http.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            paths.add(path)
            exchange.requestHeaders.getFirst("Range")?.let { ranges.add(it) }
            val fail = paths.size <= errors
            val body = when {
                fail -> "private-proxy-error"
                path == ping && nextPing != null -> nextPing!!
                path.endsWith("/stream.view") -> "audio"
                path.endsWith("/search3.view") -> """{"subsonic-response":{"status":"ok","searchResult3":{}}}"""
                path.endsWith("/getAlbumList2.view") -> """{"subsonic-response":{"status":"ok","albumList2":{}}}"""
                else -> """{"subsonic-response":{"status":"ok","type":"navidrome"}}"""
            }.encodeToByteArray()
            if (fail) retryAfter?.split('|')?.forEach { exchange.responseHeaders.add("Retry-After", it) }
            exchange.sendResponseHeaders(if (fail) status else 200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        http.start()
    }

    @After fun stop() {
        http.stop(0)
        RemoteAuthRegistry.updateServers(emptyList())
    }

    @Test fun transientGatewayDuringLoginRequiresARealSuccessfulPing() = runBlocking {
        val result = RemoteLibraryClient.testConnection(server, editorProbe = true)
        assertTrue(result.detail, result.ok)
        assertEquals(listOf(ping, ping), paths)
    }

    @Test fun persistentGatewayIsDistinctFromWrongCredentialsAndNeverLeaksResponse() = runBlocking {
        errors = 10
        val result = RemoteLibraryClient.testConnection(server)
        assertFalse(result.ok)
        assertTrue(result.summary.contains("502") && result.detail.contains("网关"))
        assertFalse(result.toString().contains("private"))
        assertEquals(listOf(ping, ping), paths)
    }

    @Test fun authenticationFailureAndRetryAfterAreNotRetried() = runBlocking {
        for (code in listOf(401, 403, 429, 502)) {
            paths.clear()
            status = code
            if (code == 502) retryAfter = "60"
            assertFalse(RemoteLibraryClient.testConnection(server).ok)
            assertEquals(listOf(ping), paths)
        }
    }

    @Test fun conflictingRetryAfterHeadersMustNotOverrideARequestedWait() = runBlocking {
        retryAfter = "60|0"
        assertFalse(RemoteLibraryClient.testConnection(server).ok)
        assertEquals(listOf(ping), paths)
    }

    @Test fun unavailableScanGatewayDoesNotPermitAnUnverifiedFullRefresh() = runBlocking {
        errors = 2
        val failure = runCatching { RemoteLibraryClient.fetchNavidromeScanStatus(server) }.exceptionOrNull()
        assertEquals(502, (failure as? CatalogHttpException)?.code)
        assertEquals(List(2) { "/rest/getScanStatus.view" }, paths)
    }

    @Test fun missingScanEndpointStillPermitsLegacyCatalogs() = runBlocking {
        status = 404
        assertNull(RemoteLibraryClient.fetchNavidromeScanStatus(server))
        assertEquals(listOf("/rest/getScanStatus.view"), paths)
    }

    @Test fun catalogRetriesOnlyTheFailedReadAndConfirmsEnd() = runBlocking {
        assertEquals(CatalogResult.Complete(emptyList()), RemoteLibraryClient.syncServerTracks(server))
        assertEquals(listOf("/rest/search3.view", "/rest/search3.view", "/rest/getAlbumList2.view"), paths)
    }

    @Test fun favoriteWritesAreNotReplayedEvenThoughTheyUseGet() = runBlocking {
        assertFalse(RemoteLibraryClient.syncFavoriteToServer(server, "song", true))
        assertEquals(listOf("/rest/star.view"), paths)
    }

    @Test fun mediaReadRetriesBeforeTheFirstByteWithTheSameRange() {
        val client = requireNotNull(RemoteAuthRegistry.subsonicFor(server.id)).client
        val request = Request.Builder().url(SubsonicProtocol.buildStreamUrl(server, "song", true))
            .header("Range", "bytes=50-").build()
        client.newCall(request).execute().use { assertEquals("audio", it.body.string()) }
        assertEquals(listOf("bytes=50-", "bytes=50-"), ranges)
    }

    @Test fun gatewayRecoveryStillRejectsLoginErrorsAndNonSubsonicBodies() = runBlocking {
        for (reply in listOf("not JSON", """{"subsonic-response":{"status":"failed","error":{"code":40}}}""")) {
            paths.clear()
            nextPing = reply
            assertFalse(RemoteLibraryClient.testConnection(server).ok)
            assertEquals(listOf(ping, ping), paths)
        }
    }

    @Test fun htmlAndWrongBasePathsAreNotReportedAsWrongPasswords() = runBlocking {
        errors = 0
        for (reply in listOf("<html>private</html>", "{}", """{"subsonic-response":{}}""")) {
            nextPing = reply
            val result = RemoteLibraryClient.testConnection(server)
            assertFalse(result.ok)
            assertTrue(result.summary, result.summary.contains("地址"))
            assertFalse(result.toString().contains("private"))
        }
        nextPing = """{"subsonic-response":{"status":"failed","error":{"code":40,"message":"private"}}}"""
        val denied = RemoteLibraryClient.testConnection(server)
        assertTrue(denied.summary.contains("鉴权"))
        assertFalse(denied.toString().contains("private"))
        assertEquals(List(4) { ping }, paths)
    }

    @Test fun absentEndpointAndRedirectDoNotTryAnotherAddress() = runBlocking {
        errors = 5
        for (code in listOf(302, 404)) {
            status = code
            val failure = RemoteLibraryClient.testConnection(server)
            assertFalse(failure.ok)
            assertTrue(failure.summary.contains("$code") && failure.detail.contains("地址"))
            assertFalse(failure.toString().contains("private"))
        }
        assertEquals(List(2) { ping }, paths)
    }

    @Test fun canceledLoginDoesNotScheduleAnotherPing() = runBlocking {
        val login = launch(start = CoroutineStart.UNDISPATCHED) { RemoteLibraryClient.testConnection(server) }
        withTimeout(5_000) { while (paths.isEmpty()) yield() }
        login.cancel()
        login.join()
        assertEquals(listOf(ping), paths)
    }

    @Test fun playerControlsRetriesAndRechecksTheAccountOnEveryAttempt() {
        val session = requireNotNull(RemoteAuthRegistry.subsonicFor(server.id))
        val id = SubsonicProtocol.stableKeyForNavidromeSong(server.id, "song")
        val key = "sub-session:${session.key}:$id:raw"
        val url = SubsonicProtocol.buildStreamUrl(server, "song", true)
        val route = requireNotNull(WebDavMediaRoute.forPlayback(key, url))
        val player = requireNotNull(route.client)
        val request = Request.Builder().url(url).header("Range", "bytes=2048-").build()
        player.newCall(request).execute().use { assertEquals(502, it.code) }
        player.newCall(request).execute().use { assertEquals("audio", it.body.string()) }
        RemoteAuthRegistry.updateServers(listOf(server.copy(username = "other")))
        assertNull(route.client)
        assertThrows(java.io.IOException::class.java) { player.newCall(request).execute().close() }
        assertEquals(List(2) { "/rest/stream.view" }, paths)
        assertEquals(List(2) { "bytes=2048-" }, ranges)
    }

    @Test fun persistentStreamGatewayReturnsOneFailureWithoutALoop() {
        errors = 10
        val client = requireNotNull(RemoteAuthRegistry.subsonicFor(server.id)).client
        val request = Request.Builder().url(SubsonicProtocol.buildStreamUrl(server, "song", true)).build()
        client.newCall(request).execute().use { assertEquals(502, it.code) }
        assertEquals(listOf("/rest/stream.view", "/rest/stream.view"), paths)
    }
}
