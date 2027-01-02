package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.model.UserPlaylist
import com.starchord.app.core.portal.PortalProtocol
import com.starchord.app.core.remote.SubsonicProtocol
import com.starchord.app.player.AudioCacheHolder
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator

class AccountChangeTest {
    @get:Rule val folder = TemporaryFolder()
    private val files by lazy { folder.newFolder("files") }
    private val store by lazy { folder.newFolder("state") }
    private val audio by lazy { folder.newFolder("offline") }
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private var full = false
    private fun repo() = AppStateRepository(files, store, audio, AesStateCipher { key }, beforeReplace = {
        if (full && it.name == "current.json") throw IOException("No space")
    })

    private val a = RemoteServerConfig(
        PortalProtocol.BUILTIN_CLOUD_SERVER_ID, "Cloud", RemoteServerType.NAVIDROME_SUBSONIC,
        "https://one.invalid", "Alice", "private-credential-A", isManagedCloud = true
    )
    private val b = a.copy(username = "Bob", password = "private-credential-B")
    private val other = a.copy(id = "another", baseUrl = "https://another.invalid", isManagedCloud = false)
    private fun song(server: RemoteServerConfig) = Track(
        id = "sub_${server.id}_1", title = "${server.name} / 1", artist = "Artist", album = "Album",
        uri = SubsonicProtocol.buildStreamUrl(server, "1", true),
        artworkUri = SubsonicProtocol.buildCoverArtUrl(server, "cover-1"),
        sourceType = TrackSourceType.NAVIDROME_SUBSONIC, remoteSongId = "1", remoteServerId = server.id
    )
    private val local = Track("1", "Local", "", "", "content://audio/1")
    private val tracks = listOf(local, song(a), song(other))
    private val keys = tracks.map { it.stableKey }
    private val aKey = keys[1]
    private val list = UserPlaylist("pl", "Mix", keys, tracks)
    private val initial = PersistedAppState(
        remoteServers = listOf(a, other), remoteTracksCache = tracks.drop(1), playlists = listOf(list),
        favoriteKeys = keys.toSet(), queueTrackKeys = keys, queueTracks = listOf(local),
        recentTrackKeys = keys, explicitOfflineTrackKeys = setOf(aKey, keys.last()),
        customLyricsByTrackKey = mapOf(aKey to "private-lyrics-A", local.stableKey to "Local"),
        currentTrackKey = local.stableKey, lastPositionMs = 9500L
    )
    private suspend fun opened(): AppStateRepository {
        val r = repo()
        assertEquals(StorageStatus.FIRST_RUN, r.loadWithMeta().status)
        r.updateLightState { initial }
        assertTrue(r.saveRemoteCatalog(initial.remoteTracksCache))
        return r
    }

    @After fun tearDown() = RemoteAuthRegistry.updateServers(emptyList())

    @Test fun switchRestartFailedSyncAndSameSongIdUseDifferentMediaNamespaces() = runBlocking {
        val r = opened()
        val span = File(audio, "fixture.exo").apply { writeText("offline-A") }
        val switched = requireNotNull(r.changeAccount(AccountChange(a, b, true)))
        val active = switched.remoteServers.first()
        assertNotEquals(a.id, active.id)
        // Simulate a failure before the first song of B's catalog is returned.
        val reopened = repo()
        val saved = reopened.loadWithMeta()
        assertEquals(StorageStatus.READY, saved.status)
        assertEquals(listOf(other.id), saved.state.remoteTracksCache.map { it.remoteServerId })
        assertEquals(listOf(keys.first(), keys.last()), saved.state.queueTrackKeys)
        assertEquals(9500L, saved.state.lastPositionMs)
        assertEquals(keys, saved.state.playlists.single().trackKeys)
        assertEquals(mapOf(aKey to song(a).title), saved.state.playlists.single().unavailableTitles)
        assertEquals(mapOf(local.stableKey to "Local"), saved.state.customLyricsByTrackKey)
        assertEquals(setOf(keys.last()), saved.state.explicitOfflineTrackKeys)
        assertEquals("offline-A", span.readText())
        RemoteAuthRegistry.updateServers(saved.state.remoteServers)
        val cache = mapOf(aKey to "$aKey:raw")
        val denied = AudioCacheHolder.resolveStreamSpecFast(song(a), saved.state.remoteServers, true, cache)
        assertFalse(denied.isAlreadyCached)
        assertTrue(denied.uri.isEmpty())
        assertTrue(reopened.saveRemoteCatalog(saved.state.remoteTracksCache + song(active)))
        val second = repo().loadWithMeta().state
        val bTrack = second.remoteTracksCache.last()
        assertNotEquals(aKey, bTrack.stableKey)
        assertFalse(AudioCacheHolder.resolveStreamSpecFast(bTrack, second.remoteServers, true, cache).isAlreadyCached)
        assertFalse(bTrack.stableKey in second.favoriteKeys)
        assertEquals(listOf(keys.first(), keys.last()), second.recentTrackKeys)
        assertEquals("offline-A", span.readText())
        store.walkTopDown().filter { it.isFile }.forEach {
            val text = it.readBytes().decodeToString()
            assertFalse(text.contains("private-credential-"))
            assertFalse(text.contains("https://one.invalid"))
        }
        val head = kotlinx.serialization.json.Json.decodeFromString<StateIndex>(File(store, "starchord_v4/current.json").readText())
        assertFalse(File(store, "starchord_v4/${head.light}.part").readText().contains("private-lyrics-A"))
    }

    @Test fun logoutAndVerifiedReturnRestoreReferencesWithoutRestoringOldUrls() = runBlocking {
        val r = opened()
        val loggedOut = requireNotNull(r.changeAccount(AccountChange(a, null, false)))
        assertEquals(listOf(other), loggedOut.remoteServers)
        assertEquals(listOf(keys.first(), keys.last()), loggedOut.playlists.single().importedTracks.map { it.stableKey })
        val now = repo()
        val restored = now.loadWithMeta().state
        assertEquals(1, restored.detachedLibraries.size)
        assertNull(now.changeAccount(AccountChange(null, a, false)))
        val again = requireNotNull(now.changeAccount(AccountChange(null, a.copy(password = "updated"), true)))
        assertEquals(a.id, again.remoteServers.first().id)
        assertTrue(again.detachedLibraries.isEmpty())
        assertEquals(initial.explicitOfflineTrackKeys, again.explicitOfflineTrackKeys)
        assertEquals(initial.favoriteKeys, again.favoriteKeys)
        assertEquals(initial.customLyricsByTrackKey, again.customLyricsByTrackKey)
        assertTrue(aKey in again.playlists.single().unavailableTitles)
        assertTrue(AccountIsolation.reconcile(again.playlists, listOf(song(a))).single().unavailableTitles.isEmpty())
    }

    @Test fun failedVerificationAndStaleCompletionCannotReplaceCurrentAccount() = runBlocking {
        val r = opened()
        val head = File(store, "starchord_v4/current.json")
        val bytes = head.readBytes()
        val moved = a.copy(baseUrl = "https://moved.invalid")
        assertNull(r.changeAccount(AccountChange(a, moved, false)))
        assertNull(r.changeAccount(AccountChange(a, b, false)))
        assertArrayEquals(bytes, head.readBytes())
        val active = requireNotNull(r.changeAccount(AccountChange(a, b, true)))
        assertNull(r.changeAccount(AccountChange(a, moved, true)))
        assertEquals(active.remoteServers, repo().loadWithMeta().state.remoteServers)
    }

    @Test fun passwordOnlyUpdateKeepsLocalDataAfterRestart() = runBlocking {
        val r = opened()
        val audioFile = File(audio, "download.exo").apply { writeText("sample") }
        val changed = a.copy(password = "new credential")
        requireNotNull(r.changeAccount(AccountChange(a, changed, verified = true)))
        val state = repo().loadWithMeta().state
        assertEquals(listOf(changed, other), state.remoteServers)
        assertEquals(initial.favoriteKeys, state.favoriteKeys)
        assertEquals(initial.playlists.single().trackKeys, state.playlists.single().trackKeys)
        assertEquals(initial.explicitOfflineTrackKeys, state.explicitOfflineTrackKeys)
        assertEquals(initial.customLyricsByTrackKey, state.customLyricsByTrackKey)
        assertEquals(initial.queueTrackKeys, state.queueTrackKeys)
        assertEquals(initial.lastPositionMs, state.lastPositionMs)
        assertEquals("sample", audioFile.readText())
        assertTrue(state.detachedLibraries.isEmpty())
    }

    @Test fun verifiedMigrationKeepsKeysButRebuildsUrlsIncludingLegacyManagedIdentity() = runBlocking {
        val r = opened()
        val legacy = a.copy(isManagedCloud = false)
        r.updateLightState { it.copy(remoteServers = listOf(legacy, other)) }
        val moved = a.copy(baseUrl = "https://new.invalid/music", password = "rotated")
        val saved = requireNotNull(r.changeAccount(AccountChange(legacy, moved, true)))
        assertEquals(moved, saved.remoteServers.first())
        assertEquals(initial.queueTrackKeys, saved.queueTrackKeys)
        val restarted = repo().loadWithMeta().state
        assertEquals(initial.favoriteKeys, restarted.favoriteKeys)
        assertEquals(initial.explicitOfflineTrackKeys, restarted.explicitOfflineTrackKeys)
        assertTrue(restarted.detachedLibraries.isEmpty())
        assertTrue(restarted.playlists.single().unavailableTitles.isEmpty())
        for (track in listOf(restarted.remoteTracksCache.first(), restarted.playlists.single().importedTracks[1])) {
            assertEquals(aKey, track.stableKey)
            assertTrue(track.artworkUri!!.startsWith(moved.baseUrl))
            assertTrue(SubsonicProtocol.resolvePlaybackUri(track, restarted.remoteServers, true).startsWith(moved.baseUrl))
        }
    }

    @Test fun newRegistrationAndUserCaseChangeNeverInheritThePriorIdentity() {
        for (change in listOf(
            AccountChange(a, a, true, registration = true),
            AccountChange(a, a.copy(username = "alice"), true)
        )) {
            val saved = requireNotNull(change.apply(initial))
            assertNotEquals(a.id, saved.remoteServers.first().id)
            assertFalse(aKey in saved.explicitOfflineTrackKeys)
        }
    }

    @Test fun webDavRootOrEndpointChangeGetsIndependentKeys() {
        val dav = other.copy(type = RemoteServerType.WEBDAV)
        val state = PersistedAppState(remoteServers = listOf(dav))
        for (candidate in listOf(dav.copy(rootPath = "/private/"), dav.copy(baseUrl = "https://new.invalid"))) {
            val saved = requireNotNull(AccountChange(dav, candidate, true).apply(state))
            assertNotEquals(dav.id, saved.remoteServers.first().id)
        }
    }

    @Test fun failedCommitKeepsOriginalCredentialsLibraryPlaylistAndAudioTogether() = runBlocking {
        val r = opened()
        val audioFile = File(audio, "sample.exo").apply { writeText("A") }
        val snapshot = repo().loadWithMeta()
        full = true
        assertNull(r.changeAccount(AccountChange(a, b, true)))
        assertFalse(r.isWritable)
        assertEquals(snapshot, repo().loadWithMeta())
        assertEquals("A", audioFile.readText())
    }

    @Test fun loopbackSwitchSeesOnlyBWhenFirstCatalogRequestReturns503() = runBlocking {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val failedOnce = java.util.concurrent.atomic.AtomicBoolean(false)
        http.createContext("/rest/") { exchange ->
            val account = exchange.requestURI.rawQuery.split('&').single { it.startsWith("u=") }.drop(2)
            val ping = exchange.requestURI.path.endsWith("/ping.view")
            val fail = !ping && account == "Bob" && failedOnce.compareAndSet(false, true)
            val json = when {
                fail -> ""
                ping -> """{"subsonic-response":{"status":"ok"}}"""
                "songOffset=1" in exchange.requestURI.rawQuery.split('&') ->
                    """{"subsonic-response":{"status":"ok","searchResult3":{}}}"""
                else -> """{"subsonic-response":{"status":"ok","searchResult3":{"song":[{"id":"1","title":"$account-only"}]}}}"""
            }.encodeToByteArray()
            exchange.sendResponseHeaders(if (fail) 503 else 200, json.size.toLong())
            exchange.responseBody.use { it.write(json) }
        }
        http.start()
        try {
            val first = a.copy(
                id = "fixture", isManagedCloud = false, baseUrl = "http://127.0.0.1:${http.address.port}",
                allowLocalHttp = true
            )
            val second = first.copy(username = b.username, password = b.password)
            val r = repo()
            r.loadWithMeta()
            val signedIn = requireNotNull(r.changeAccount(AccountChange(
                null, first, RemoteLibraryClient.testConnection(first).ok
            )))
            RemoteAuthRegistry.updateServers(signedIn.remoteServers)
            val owner = signedIn.remoteServers.single()
            val songA = (RemoteLibraryClient.syncServerTracks(owner) as CatalogResult.Complete).tracks.single()
            assertEquals("Alice-only", songA.title)
            assertTrue(r.saveRemoteCatalog(listOf(songA)))
            r.updateLightState { it.copy(explicitOfflineTrackKeys = setOf(songA.stableKey)) }
            val next = requireNotNull(r.changeAccount(AccountChange(
                owner, second, RemoteLibraryClient.testConnection(second).ok
            )))
            RemoteAuthRegistry.updateServers(next.remoteServers)
            val bob = next.remoteServers.single()
            val failed = RemoteLibraryClient.syncServerTracks(bob)
            assertTrue(failed is CatalogResult.Failed)
            assertTrue((failed as CatalogResult.Failed).reason.contains("503"))
            val reboot = repo()
            val persisted = reboot.loadWithMeta().state
            assertEquals(listOf(bob), persisted.remoteServers)
            assertTrue(persisted.remoteTracksCache.isEmpty())
            assertTrue(persisted.explicitOfflineTrackKeys.isEmpty())
            RemoteAuthRegistry.updateServers(persisted.remoteServers)
            val songB = (RemoteLibraryClient.syncServerTracks(bob) as CatalogResult.Complete).tracks.single()
            assertEquals("Bob-only", songB.title)
            assertEquals(songA.remoteSongId, songB.remoteSongId)
            assertNotEquals(songA.stableKey, songB.stableKey)
            assertTrue(reboot.saveRemoteCatalog(listOf(songB)))
            assertEquals("Bob-only", repo().loadWithMeta().state.remoteTracksCache.single().title)
        } finally {
            http.stop(0)
        }
    }

    @Test fun stopCancelsARealCallAndDrainsOldWorkBeforeResuming() = runBlocking {
        val work = LibraryWork(this)
        val entered = CompletableDeferred<Unit>()
        val gate = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor {
            entered.complete(Unit)
            gate.await(5, TimeUnit.SECONDS)
            throw IOException("fixture")
        }.build()
        val call = client.newCall(Request.Builder().url("https://fixture.invalid/").build())
        var wrote = false
        var finished = false
        try {
            work.launch {
                try {
                    RemoteLibraryClient.executeLibraryCall(call) { it.code }
                    wrote = true
                } finally {
                    finished = true
                }
            }
            withTimeout(5000L) { entered.await() }
            work.stop()
            assertTrue(call.isCanceled())
            assertTrue(finished)
            assertFalse(wrote)
            work.launch { error("stale work ran while paused") }.join()
            work.resume()
            work.launch { wrote = true }.join()
            assertTrue(wrote)
        } finally {
            gate.countDown()
            client.dispatcher.executorService.shutdown()
        }
    }
}
