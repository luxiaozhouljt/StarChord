package com.starchord.app.player

import coil3.toUri
import com.starchord.app.core.model.CellularBitratePolicy
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.remote.SubsonicProtocol
import com.starchord.app.data.RemoteAuthRegistry
import com.starchord.app.data.WebDavArtwork
import com.starchord.app.data.artworkModelUri
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

class AccountMediaTest {
    private val a = RemoteServerConfig(
        "partition-a", "Library", RemoteServerType.NAVIDROME_SUBSONIC, "https://music.example/library",
        "fixture-user-a", "fixture-password-a"
    )
    private val b = a.copy(id = "partition-b", username = "fixture-user-b", password = "fixture-password-b")
    private val song = Track(
        "sub_1", "Song", "Artist", "Album", SubsonicProtocol.buildStreamUrl(a, "1", true),
        artworkUri = SubsonicProtocol.buildCoverArtUrl(a, "cover:/演出 + 1", 320),
        sourceType = TrackSourceType.NAVIDROME_SUBSONIC, remoteServerId = a.id, remoteSongId = "1"
    )
    private val other = song.copy(remoteServerId = b.id)
    private val aKey = song.stableKey + ":raw"
    private val cache = mapOf(song.stableKey to aKey)

    @Before fun connect() = RemoteAuthRegistry.updateServers(listOf(a))
    @After fun disconnect() = RemoteAuthRegistry.updateServers(emptyList())

    @Test fun sameSongInAnotherAccountCannotReachTheOldCacheOrQueue() {
        val loaded = AudioCacheHolder.resolveStreamSpecFast(song, listOf(a), true, cache)
        assertTrue(loaded.isAlreadyCached)
        val key = AudioCacheHolder.playbackKey(song, loaded.cacheKey, listOf(a))
        val route = WebDavMediaRoute.forPlayback(key, loaded.uri)!!
        route.requireCurrent()
        assertEquals(aKey, route.cacheKey)
        RemoteAuthRegistry.updateServers(listOf(b))
        assertThrows(IOException::class.java) { route.requireCurrent() }
        assertThrows(IOException::class.java) { WebDavMediaRoute.forPlayback(key, loaded.uri)!!.requireCurrent() }
        assertNull(WebDavMediaRoute.downloadClient(song, listOf(a)))
        for (servers in listOf(listOf(a), listOf(b), emptyList())) {
            val old = AudioCacheHolder.resolveStreamSpecFast(song, servers, true, cache)
            assertFalse(old.isAlreadyCached)
            assertEquals("", old.uri)
            assertEquals("", old.cacheKey)
        }
        val next = AudioCacheHolder.resolveStreamSpecFast(other, listOf(b), true, cache)
        assertFalse(next.isAlreadyCached)
        assertNotEquals(aKey, next.cacheKey)
        assertTrue(next.uri.contains(b.username))
        assertFalse(next.uri.contains(a.username))
    }

    @Test fun oldAndCurrentCompleteKeysRemainPlayableWithoutTranscodeOffsets() {
        val owners = listOf(a)
        for (key in listOf(song.stableKey, aKey, "${song.stableKey}:mp3_128")) {
            val index = CompleteCacheIndex()
            index.add(key)
            val spec = AudioCacheHolder.resolveStreamSpecFast(song, owners, false, index.selected, 31)
            assertTrue(spec.isAlreadyCached)
            assertEquals(key, spec.cacheKey)
            assertFalse(spec.uri.contains("timeOffset="))
            val bound = AudioCacheHolder.playbackKey(song, key, owners)
            val route = requireNotNull(WebDavMediaRoute.forPlayback(bound, spec.uri))
            route.requireCurrent()
            assertEquals(key, route.cacheKey)
        }
    }

    @Test fun localAndPublicTracksKeepTheirOwnUrisAndKeys() {
        for ((type, uri) in listOf(
            TrackSourceType.LOCAL_MEDIA_STORE to "content://media/audio/1",
            TrackSourceType.EXTERNAL_STREAM to "https://example.invalid/stream"
        )) {
            val item = Track("fixture", "Song", "Artist", "Album", uri, sourceType = type)
            val spec = AudioCacheHolder.resolveStreamSpecFast(item, emptyList(), false, cache, 31)
            assertEquals(uri, spec.uri)
            assertEquals(item.stableKey, spec.cacheKey)
            assertEquals(type == TrackSourceType.LOCAL_MEDIA_STORE, spec.isAlreadyCached)
        }
    }

    @Test fun missingDisabledWrongOrAmbiguousOwnerReturnsNoReusableUri() {
        val options = listOf(
            emptyList(), listOf(b), listOf(a, a), listOf(a.copy(enabled = false)),
            listOf(a.copy(type = RemoteServerType.WEBDAV))
        )
        for (servers in options) {
            assertEquals("", SubsonicProtocol.resolvePlaybackUri(song, servers, true))
            assertEquals("", SubsonicProtocol.resolveUriForPolicy(song, servers, a.cellularPolicy))
        }
        assertEquals("", SubsonicProtocol.resolvePlaybackUri(song.copy(remoteSongId = null), listOf(a), true))
        for (type in listOf(TrackSourceType.LOCAL_MEDIA_STORE, TrackSourceType.EXTERNAL_STREAM)) {
            val public = song.copy(sourceType = type, remoteServerId = null)
            assertEquals(public.uri, SubsonicProtocol.resolvePlaybackUri(public, emptyList(), true))
        }
    }

    @Test fun migratedEndpointAndRestartReuseOnlyStableKeysNotOldHandles() {
        val key = AudioCacheHolder.playbackKey(song, aKey, listOf(a))
        val moved = a.copy(baseUrl = "https://new.example/music")
        RemoteAuthRegistry.updateServers(listOf(moved))
        val current = AudioCacheHolder.resolveStreamSpecFast(song, listOf(moved), true, cache)
        assertTrue(current.isAlreadyCached)
        assertTrue(current.uri.startsWith(moved.baseUrl))
        assertThrows(IOException::class.java) { WebDavMediaRoute.forPlayback(key, song.uri)!!.requireCurrent() }
        val renewed = AudioCacheHolder.playbackKey(song, aKey, listOf(moved))
        assertThrows(IOException::class.java) { WebDavMediaRoute.forPlayback(renewed, song.uri)!!.requireCurrent() }
        WebDavMediaRoute.forPlayback(renewed, current.uri)!!.requireCurrent()
        disconnect()
        RemoteAuthRegistry.updateServers(listOf(moved))
        assertThrows(IOException::class.java) { WebDavMediaRoute.forPlayback(renewed, current.uri)!!.requireCurrent() }
        val restarted = AudioCacheHolder.playbackKey(song, aKey, listOf(moved))
        assertEquals(aKey, WebDavMediaRoute.forPlayback(restarted, current.uri)!!.cacheKey)
        WebDavMediaRoute.forPlayback(restarted, current.uri)!!.requireCurrent()
    }

    @Test fun cachedVariantAndRawFallbackAreBothBoundToTheCurrentOwner() {
        val variant = song.stableKey + ":mp3_192@t18"
        val seek = AudioCacheHolder.resolveStreamSpecFast(song, listOf(a), false, emptyMap(), timeOffsetSeconds = 18)
        assertEquals(variant, seek.cacheKey)
        assertTrue(seek.uri.contains("timeOffset=18"))
        val key = AudioCacheHolder.playbackKey(song, seek.cacheKey, listOf(a))
        WebDavMediaRoute.forPlayback(key, seek.uri)!!.requireCurrent()
        assertEquals(variant, WebDavMediaRoute.subsonicCacheKey(key))
        val original = WebDavMediaRoute.originalQualityKey(key, song.stableKey)!!
        assertEquals(aKey, WebDavMediaRoute.subsonicCacheKey(original))
        WebDavMediaRoute.forPlayback(original, song.uri)!!.requireCurrent()
        assertThrows(IOException::class.java) { WebDavMediaRoute.forPlayback(aKey, song.uri)!!.requireCurrent() }
        RemoteAuthRegistry.updateServers(listOf(a.copy(enabled = false), b))
        assertNull(WebDavMediaRoute.originalQualityKey(key, song.stableKey))
        assertThrows(IOException::class.java) { WebDavMediaRoute.forPlayback(original, song.uri)!!.requireCurrent() }
        val wrongMap = mapOf(other.stableKey to aKey)
        val fresh = AudioCacheHolder.resolveStreamSpecFast(other, listOf(b), true, wrongMap)
        assertFalse(fresh.isAlreadyCached)
        assertNotEquals(aKey, fresh.cacheKey)
    }

    @Test fun coversAndNotificationModelsAreAccountBoundAndExcludeSignedUrls() {
        val first = song.artworkModelUri()!!
        val before = WebDavArtwork.resolve(first.toUri())!!
        assertEquals(song.artworkUri, before.url)
        assertFalse(first.contains("https://"))
        assertFalse(before.diskKey.contains(a.username))
        assertFalse(before.diskKey.contains("t="))
        assertNull(song.copy(sourceType = TrackSourceType.EXTERNAL_STREAM, artworkUri = first).artworkModelUri())
        RemoteAuthRegistry.updateServers(listOf(a.copy(name = "Renamed"), b))
        assertSame(before.session, WebDavArtwork.resolve(first.toUri())!!.session)
        val second = WebDavArtwork.resolve(other.artworkModelUri()!!.toUri())!!
        assertNotEquals(before.diskKey, second.diskKey)
        assertTrue(second.url.contains(b.username))
        RemoteAuthRegistry.updateServers(listOf(b))
        assertThrows(IOException::class.java) { WebDavArtwork.resolve(first.toUri()) }
        assertNull(song.artworkModelUri())
        assertSame(second.session, WebDavArtwork.resolve(other.artworkModelUri()!!.toUri())!!.session)
    }

    private fun request(vararg tracks: Track) =
        OfflineDownloadRequest("batch", tracks.toList(), listOf(a, b), CellularBitratePolicy.RAW_LOSSLESS)

    @Test fun detachOfPendingBatchPreventsLaterServiceStartButPreservesOtherAccounts() {
        val queue = OfflineBatchQueue()
        assertTrue(queue.enqueue(request(song)))
        assertNull(queue.cancel(b.id))
        val removed = queue.cancel(a.id)!!
        assertTrue(removed.finished.isCompleted)
        assertTrue(removed.canceled.get())
        assertNull(queue.claim())
        assertTrue(queue.enqueue(request(other)))
        val second = queue.claim()!!
        assertNull(queue.cancel(a.id))
        assertFalse(second.canceled.get())
        queue.finish(second)
    }

    @Test fun detachCancelsNetworkAndWriterAndWaitsForTheLastCommit() {
        val queue = OfflineBatchQueue()
        assertTrue(queue.enqueue(request(song, other)))
        val active = queue.claim()!!
        var stopped = false
        active.bindWriter { stopped = true }
        val call = RemoteAuthRegistry.publicClient.newCall(Request.Builder().url("https://music.example").build())
        active.bindCall(call)
        assertSame(active, queue.cancel(a.id))
        assertTrue(stopped)
        assertTrue(call.isCanceled())
        assertFalse(active.finished.isCompleted)
        assertFalse(queue.enqueue(request(other)))
        var late = false
        active.bindWriter { late = true }
        assertTrue(late)
        queue.finish(active)
        assertTrue(active.finished.isCompleted)
        assertTrue(queue.enqueue(request(other)))
    }
}
