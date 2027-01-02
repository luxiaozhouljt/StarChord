package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

class WebDavCatalogRequestTest {
    @Test fun automaticProbeOnlyChecksRootAndManualTestCanListChildren() = runBlocking {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val server = RemoteServerConfig(
            "dav", "Library", RemoteServerType.WEBDAV,
            "http://127.0.0.1:${http.address.port}", rootPath = "/music", allowLocalHttp = true
        )
        val depths = java.util.concurrent.CopyOnWriteArrayList<String>()
        http.createContext("/music/") { exchange ->
            exchange.requestBody.use { it.readBytes() }
            depths.add(exchange.requestHeaders.getFirst("Depth"))
            val bytes = """<d:multistatus xmlns:d="DAV:"><d:response><d:href>/music/</d:href></d:response></d:multistatus>""".encodeToByteArray()
            exchange.sendResponseHeaders(207, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        http.start()
        try {
            RemoteAuthRegistry.updateServers(listOf(server))
            assertTrue(RemoteLibraryClient.testConnection(server, lightweight = true).ok)
            assertTrue(RemoteLibraryClient.testConnection(server).ok)
            assertEquals(listOf("0", "1"), depths.toList())
        } finally {
            RemoteAuthRegistry.updateServers(emptyList())
            http.stop(0)
        }
    }

    @Test fun probeAndScanRejectInvalidSuccessBodiesAndPartialTrees() = runBlocking {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val server = RemoteServerConfig(
            "fixture", "Library", RemoteServerType.WEBDAV,
            "http://127.0.0.1:${http.address.port}", rootPath = "/bad", allowLocalHttp = true
        )
        fun listing(vararg paths: String) = paths.joinToString(
            separator = "", prefix = """<d:multistatus xmlns:d="DAV:">""", postfix = "</d:multistatus>"
        ) { "<d:response><d:href>$it</d:href></d:response>" }
        http.createContext("/") { exchange ->
            exchange.requestBody.use { it.readBytes() }
            val (code, text) = when (exchange.requestURI.path) {
                "/bad/" -> 200 to "<html>fixture-secret</html>"
                "/complete/" -> 207 to listing("/complete/")
                "/partial/" -> 207 to listing("/partial/", "song.flac", "child/")
                "/partial/child/" -> 503 to "fixture-secret"
                else -> 404 to ""
            }
            val bytes = text.encodeToByteArray()
            exchange.sendResponseHeaders(code, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        http.start()
        try {
            RemoteAuthRegistry.updateServers(listOf(server))
            val probe = RemoteLibraryClient.testConnection(server)
            assertFalse(probe.ok)
            assertFalse(probe.detail.contains("fixture-secret"))
            assertTrue(RemoteLibraryClient.syncServerTracks(server) is CatalogResult.Failed)
            val complete = server.copy(rootPath = "/complete")
            RemoteAuthRegistry.updateServers(listOf(complete))
            assertTrue(RemoteLibraryClient.testConnection(complete).ok)
            assertEquals(CatalogResult.Complete(emptyList()), RemoteLibraryClient.syncServerTracks(complete))
            val partial = server.copy(rootPath = "/partial")
            RemoteAuthRegistry.updateServers(listOf(partial))
            val result = RemoteLibraryClient.syncServerTracks(partial) as CatalogResult.Partial
            assertTrue(result.reason.contains("503"))
            assertFalse(result.reason.contains("fixture-secret"))
        } finally {
            RemoteAuthRegistry.updateServers(emptyList())
            http.stop(0)
        }
    }
}
