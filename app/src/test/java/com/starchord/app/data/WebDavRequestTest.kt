package com.starchord.app.data

import coil3.toUri
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.remote.SubsonicProtocol
import com.starchord.app.core.remote.WebDavProtocol
import com.starchord.app.player.AudioCacheHolder
import com.starchord.app.player.WebDavMediaRoute
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/** Loopback only. Retain a synthetic account label, never raw request headers or their values. */
class WebDavRequestTest {
    private data class Hit(val method: String, val path: String, val account: String)

    private val hits = CopyOnWriteArrayList<Hit>()
    private val outside = CopyOnWriteArrayList<Hit>()
    private val root = "/dav/Music/"
    private val origin = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val other = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val host = "http://127.0.0.1:${origin.address.port}"
    private val foreign = "http://127.0.0.1:${other.address.port}"
    private val a = RemoteServerConfig(
        "one", "fixture", RemoteServerType.WEBDAV, "$host/dav",
        "alice", "test-one", "/Music", allowLocalHttp = true
    )
    private val b = a.copy(id = "two", username = "bob", password = "test-two")
    private val servers = listOf(a, b)

    private fun record(exchange: HttpExchange): Hit {
        val headers = exchange.requestHeaders["Authorization"].orEmpty()
        val label = when {
            headers.isEmpty() -> "none"
            headers.size != 1 -> "multiple"
            else -> servers.firstOrNull {
                WebDavProtocol.buildBasicAuthHeader(it.username, it.password) == headers.single()
            }?.id ?: "unexpected"
        }
        return Hit(exchange.requestMethod, exchange.requestURI.path, label)
    }

    private fun HttpExchange.reply(code: Int, text: String = "", location: String? = null) {
        if (location != null) responseHeaders.set("Location", location)
        val bytes = text.toByteArray()
        sendResponseHeaders(code, if (bytes.isEmpty()) -1L else bytes.size.toLong())
        responseBody.use { if (bytes.isNotEmpty()) it.write(bytes) }
    }

    private fun listing(vararg hrefs: String) = hrefs.joinToString(
        separator = "", prefix = """<D:multistatus xmlns:D="DAV:">""", postfix = "</D:multistatus>"
    ) { "<D:response><D:href>$it</D:href></D:response>" }

    @Before fun start() {
        RemoteAuthRegistry.updateServers(servers)
        other.createContext("/") { e ->
            outside += record(e)
            e.reply(200, "external")
        }
        origin.createContext("/") { e ->
            val body = e.requestBody.bufferedReader().use { it.readText() }
            val hit = record(e)
            hits += hit
            when (hit.path) {
                root -> e.reply(207, listing(root, "Jazz/", "/dav/MusicBox/", "$foreign${root}extra/"))
                "${root}Jazz/" -> e.reply(307, location = "${root}Disc/")
                "${root}Disc/" -> {
                    if (hit.method != "PROPFIND" || e.requestHeaders.getFirst("Depth") != "1" ||
                        !body.contains("<D:propfind")
                    ) {
                        e.reply(400)
                    } else {
                        e.reply(207, listing("song.flac", "song.lrc", "cover.jpg", "$foreign${root}wrong.mp3"))
                    }
                }
                "${root}Disc/song.lrc" -> e.reply(200, "[00:01.00]test line")
                "${root}ok" -> e.reply(302, location = "good")
                "${root}bounce" -> e.reply(301, location = "out")
                "${root}out" -> e.reply(307, location = "$foreign${root}song.flac")
                "${root}sibling" -> e.reply(308, location = "/dav/MusicBox/song.flac")
                "${root}loop" -> e.reply(302, location = "loop")
                "${root}revoke" -> {
                    RemoteAuthRegistry.updateServers(listOf(b))
                    e.reply(302, location = "good")
                }
                else -> e.reply(200, "ok")
            }
        }
        origin.start()
        other.start()
    }

    @After fun stop() {
        RemoteAuthRegistry.updateServers(emptyList())
        origin.stop(0)
        other.stop(0)
    }

    private fun get(client: OkHttpClient, url: String) {
        val request = Request.Builder().url(url).build()
        client.newCall(request).execute().use { assertEquals(200, it.code) }
    }

    @Test fun twoAccountsKeepTheirOwnIdentityAcrossScanLyricsPlaybackDownloadAndCover() = runBlocking {
        val tracks = servers.map { server ->
            async {
                assertTrue(RemoteLibraryClient.testConnection(server).ok)
                (RemoteLibraryClient.syncServerTracks(server) as CatalogResult.Complete).tracks.single()
            }
        }.awaitAll()
        assertEquals(tracks[0].uri, tracks[1].uri)
        for ((server, track) in servers.zip(tracks)) {
            assertEquals(server.id, track.remoteServerId)
            assertEquals("$host${root}Disc/song.flac", track.uri)
            val before = hits.size
            assertFalse(RemoteLibraryClient.fetchRemoteLyrics(track, servers).isEmpty)
            val key = AudioCacheHolder.playbackKey(track, track.stableKey, servers)
            get(WebDavMediaRoute.forPlayback(key, track.uri)!!.client!!, track.uri)
            get(WebDavMediaRoute.downloadClient(track, servers)!!, track.uri)
            val art = WebDavArtwork.resolve(track.artworkModelUri()!!.toUri())!!
            get(art.session.client, art.url)
            assertEquals(List(4) { server.id }, hits.drop(before).map { it.account })
            val byAccount = hits.filter { it.account == server.id }
            assertEquals(4, byAccount.count { it.method == "PROPFIND" })
            assertEquals(2, byAccount.count { it.path.endsWith("song.flac") })
            assertEquals(1, byAccount.count { it.path.endsWith("song.lrc") })
            assertEquals(1, byAccount.count { it.path.endsWith("cover.jpg") })
        }
        assertEquals(16, hits.size)
        assertTrue(hits.all { it.path.startsWith(root) })
        assertTrue(outside.isEmpty())
    }

    @Test fun publicImagesPortalFeedbackAndExternalTracksStayAnonymousEvenAtTheSameUrl() {
        val url = "$host${root}resource"
        val external = Track("x", "x", "", "", url, sourceType = TrackSourceType.EXTERNAL_STREAM)
        val clients = listOf(
            AudioCacheHolder.sharedOkHttpClient, PortalClient.apiHttpClient, FeedbackClient.feedbackHttpClient,
            WebDavMediaRoute.downloadClient(external, servers)!!
        )
        val dav = RemoteAuthRegistry.requireSession(a).client
        get(dav, url)
        for (client in clients) {
            assertSame(dav.connectionPool, client.connectionPool)
            get(client, url)
        }
        assertEquals(listOf("one", "none", "none", "none", "none"), hits.map { it.account })
    }

    @Test fun adjacentPathsForeignItemsAndRedirectsReceiveNoAccountHeader() = runBlocking {
        val client = RemoteAuthRegistry.requireSession(a).client
        val song = Track("t", "", "", "", "$host${root}song.flac",
            sourceType = TrackSourceType.WEBDAV, remoteServerId = a.id)
        for (target in listOf("$host/dav/MusicBox/test", "$host/dav/music/test", "$foreign${root}test")) {
            assertThrows(IOException::class.java) { get(client, target) }
            assertTrue(RemoteLibraryClient.fetchRemoteLyrics(song.copy(sidecarLyricUri = target), servers).isEmpty)
        }
        assertTrue(hits.isEmpty())
        get(client, "$host${root}ok")
        assertEquals(listOf("${root}ok", "${root}good"), hits.map { it.path })
        for (path in listOf("bounce", "sibling", "loop")) {
            assertThrows(IOException::class.java) { get(client, "$host$root$path") }
        }
        assertEquals(6, hits.count { it.path.endsWith("loop") })
        assertTrue(hits.all { it.path.startsWith(root) && it.account == a.id })
        assertTrue(outside.isEmpty())
    }

    @Test fun editorTestDoesNotRegisterOrReplaceAnAccount() = runBlocking {
        RemoteAuthRegistry.updateServers(listOf(a))
        assertTrue(RemoteLibraryClient.testConnection(b.copy(id = a.id), editorProbe = true).ok)
        assertTrue(RemoteLibraryClient.testConnection(a).ok)
        assertEquals(listOf(b.id, a.id), hits.map { it.account })
    }

    @Test fun removalDuringRedirectStopsTheNextHopAndDoesNotBorrowAnotherAccount() {
        val stale = RemoteAuthRegistry.requireSession(a).client
        assertThrows(IOException::class.java) { get(stale, "$host${root}revoke") }
        assertThrows(IOException::class.java) { get(stale, "$host${root}good") }
        get(RemoteAuthRegistry.requireSession(b).client, "$host${root}good")
        assertEquals(listOf(a.id, b.id), hits.map { it.account })
    }

    @Test fun editRevokesOldSessionsButRenamingPreservesUnchangedBindings() {
        val previous = RemoteAuthRegistry.requireSession(a)
        RemoteAuthRegistry.updateServers(listOf(b, a.copy(name = "updated")))
        assertSame(previous, RemoteAuthRegistry.requireSession(a))
        val changed = a.copy(password = "replacement")
        RemoteAuthRegistry.updateServers(listOf(changed, b))
        assertThrows(IOException::class.java) { get(previous.client, "$host${root}good") }
        assertThrows(IOException::class.java) { RemoteAuthRegistry.requireSession(a) }
        assertTrue(hits.isEmpty())
        get(RemoteAuthRegistry.requireSession(b).client, "$host${root}good")
        assertEquals(b.id, hits.single().account)
    }

    @Test fun duplicateIdsFailClosedAndAnonymousDavRemainsUsable() {
        RemoteAuthRegistry.updateServers(listOf(a, b.copy(id = a.id)))
        assertThrows(IOException::class.java) { RemoteAuthRegistry.requireSession(a) }
        val anonymous = a.copy(username = "", password = "")
        RemoteAuthRegistry.updateServers(listOf(anonymous))
        get(RemoteAuthRegistry.requireSession(anonymous).client, "$host${root}public")
        assertEquals("none", hits.single().account)
    }

    @Test fun oldSubsonicTrackDoesNotBuildASignedUrlUsingDavSettings() {
        val track = Track("n", "n", "", "", "https://stream.example/song",
            sourceType = TrackSourceType.NAVIDROME_SUBSONIC, remoteServerId = a.id, remoteSongId = "n")
        // A mismatched account must not fall back to an old, possibly signed URI either.
        assertEquals("", SubsonicProtocol.resolvePlaybackUri(track, servers, true))
        assertEquals("", SubsonicProtocol.resolveUriForPolicy(track, servers, a.wifiPolicy))
    }
}
