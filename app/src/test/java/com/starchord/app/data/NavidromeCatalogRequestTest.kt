package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.model.UserPlaylist
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGenerator

/** Exercise the HTTP client, parser, completeness gate and on-disk snapshot as one flow. */
class NavidromeCatalogRequestTest {
    @get:Rule val temp = TemporaryFolder()
    private val files by lazy { temp.newFolder("files") }
    private val state by lazy { temp.newFolder("state") }
    private val audio by lazy { temp.newFolder("audio") }
    private val marker get() = File(state, "starchord_v4/current.json")
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun repository() = AppStateRepository(files, state, audio, AesStateCipher { key })
    private val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val a = RemoteServerConfig(
        "first", "First", RemoteServerType.NAVIDROME_SUBSONIC, "http://127.0.0.1:${http.address.port}",
        "fixture", "local-only", allowLocalHttp = true
    )
    private val b = a.copy(id = "second", name = "Second", username = "other")
    private fun song(owner: RemoteServerConfig) = Track(
        "sub_${owner.id}_1", "Existing title", "Artist", "Album", "${owner.baseUrl}/rest/stream.view?id=1",
        sourceType = TrackSourceType.NAVIDROME_SUBSONIC, remoteServerId = owner.id, remoteSongId = "1"
    )

    private val paths = CopyOnWriteArrayList<String>()
    private val search = "/rest/search3.view"
    private val albums = "/rest/getAlbumList2.view"
    private val emptySearch = """{"subsonic-response":{"status":"ok","searchResult3":{"song":[]}}}"""
    private val emptyAlbums = """{"subsonic-response":{"status":"ok","albumList2":{}}}"""
    private val rejected = """{"subsonic-response":{"status":"failed","error":{"code":40,"message":"private-detail"}}}"""
    @Volatile private var searchCode = 200
    @Volatile private var page = emptySearch
    @Volatile private var albumPage = emptyAlbums

    @Before fun start() {
        RemoteAuthRegistry.updateServers(listOf(a, b))
        http.createContext("/rest/") { exchange ->
            // Keep only endpoint names. Never record the signed query.
            val path = exchange.requestURI.path
            paths.add(path)
            val response = when (path) {
                search -> if ("songOffset=500" in exchange.requestURI.rawQuery.split('&')) rejected else page
                albums -> albumPage
                else -> error("Unexpected endpoint")
            }
            val bytes = response.encodeToByteArray()
            exchange.sendResponseHeaders(if (path == search) searchCode else 200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        http.start()
    }

    @After fun close() {
        http.stop(0)
        RemoteAuthRegistry.updateServers(emptyList())
    }

    private suspend fun open(): AppStateRepository {
        val repo = repository()
        assertEquals(StorageStatus.FIRST_RUN, repo.loadWithMeta().status)
        repo.updateLightState {
            it.copy(
                remoteServers = listOf(a, b),
                favoriteKeys = setOf(song(a).stableKey, song(b).stableKey),
                explicitOfflineTrackKeys = setOf(song(a).stableKey),
                playlists = listOf(UserPlaylist("keep", "Keep", listOf(song(a).stableKey, song(b).stableKey)))
            )
        }
        assertTrue(repo.saveRemoteCatalog(listOf(song(a), song(b))))
        File(audio, "sample.exo").writeText("sample")
        return repo
    }

    private suspend fun restart(): PersistedAppState {
        val loaded = repository().loadWithMeta()
        assertEquals(StorageStatus.READY, loaded.status)
        assertEquals("sample", File(audio, "sample.exo").readText())
        return loaded.state
    }

    private suspend fun sync(repo: AppStateRepository): CatalogResult {
        val ticket = requireNotNull(repo.beginCatalogSync(a))
        try {
            val result = RemoteLibraryClient.syncServerTracks(a)
            if (result is CatalogResult.Complete) {
                requireNotNull(repo.commitCatalog(ticket, result))
            }
            return result
        } finally {
            repo.finishCatalogSync(ticket)
        }
    }

    @Test fun failedOrMalformedSearchWithHttp200NeverFallsThroughToEmptyAlbumList() = runBlocking {
        val repo = open()
        val old = restart()
        val bytes = marker.readBytes()
        for (invalid in listOf(rejected, emptySearch.dropLast(4))) {
            paths.clear()
            page = invalid
            val result = sync(repo)
            assertTrue(result is CatalogResult.Failed)
            assertFalse((result as CatalogResult.Failed).reason.contains("private-detail"))
            assertEquals(listOf(search), paths.toList())
            assertArrayEquals(bytes, marker.readBytes())
            assertEquals(old, restart())
        }
        assertTrue(repo.isWritable)
    }

    @Test fun partialContentCannotConfirmAnEmptyPageEvenWithValidJson() = runBlocking {
        val repo = open()
        val old = restart()
        val bytes = marker.readBytes()
        searchCode = 206
        assertTrue(sync(repo) is CatalogResult.Failed)
        assertEquals(listOf(search), paths.toList())
        assertArrayEquals(bytes, marker.readBytes())
        assertEquals(old, restart())
    }

    @Test fun fullFirstPageThenRejectedSecondPageNeverReplacesTheCatalog() = runBlocking {
        val repo = open()
        val old = restart()
        val bytes = marker.readBytes()
        val songs = (1..500).joinToString(",") { """{"id":"$it","title":"Song $it"}""" }
        page = """{"subsonic-response":{"status":"ok","searchResult3":{"song":[$songs]}}}"""
        assertTrue(sync(repo) is CatalogResult.Partial)
        assertEquals(listOf(search, search), paths.toList())
        assertArrayEquals(bytes, marker.readBytes())
        assertEquals(old, restart())
    }

    @Test fun failedAlbumConfirmationDoesNotMakeAnEmptySearchAuthoritative() = runBlocking {
        val repo = open()
        val old = restart()
        val bytes = marker.readBytes()
        albumPage = rejected
        assertTrue(sync(repo) is CatalogResult.Failed)
        assertEquals(listOf(search, albums), paths.toList())
        assertArrayEquals(bytes, marker.readBytes())
        assertEquals(old, restart())
    }

    @Test fun bothEmptyResponsesReplaceOnlyTheRequestedServerAndSurviveRestart() = runBlocking {
        val repo = open()
        val old = restart()
        assertEquals(CatalogResult.Complete(emptyList()), sync(repo))
        assertEquals(listOf(search, albums), paths.toList())
        val expected = old.copy(remoteTracksCache = old.remoteTracksCache.filter { it.remoteServerId == b.id })
        assertEquals(listOf(song(b).stableKey), expected.remoteTracksCache.map { it.stableKey })
        assertEquals(expected, restart())
    }
}
