package com.starchord.app.player

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.data.RemoteAuthRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import java.io.IOException
import org.junit.Before
import org.junit.Test

class WebDavMediaRouteTest {
    private val first = RemoteServerConfig(
        "one", "NAS", RemoteServerType.WEBDAV, "https://music.example/dav",
        username = "sample-a", password = "fixture-a", rootPath = "/Records"
    )
    private val second = first.copy(id = "two", username = "sample-b", password = "fixture-b")
    private val servers = listOf(first, second)
    private val song = Track(
        "dav_one_01", "song", "artist", "album", "https://music.example/dav/Records/disc/song.mp3",
        sourceType = TrackSourceType.WEBDAV, remoteServerId = first.id
    )

    @Before fun register() = RemoteAuthRegistry.updateServers(servers)
    @After fun clear() = RemoteAuthRegistry.updateServers(emptyList())

    @Test fun sameUrlUsesTheSelectedAccountForBothPlaybackAndDownload() {
        val other = song.copy(id = "dav_two_01", remoteServerId = second.id)
        val clients = listOf(song, other).map { track ->
            val key = AudioCacheHolder.playbackKey(track, track.stableKey, servers)
            val route = WebDavMediaRoute.forPlayback(key, track.uri)!!
            assertEquals(track.stableKey, route.cacheKey)
            assertSame(RemoteAuthRegistry.sessionFor(track.remoteServerId)!!.client, route.client)
            assertSame(route.client, WebDavMediaRoute.downloadClient(track, servers))
            route.client
        }
        assertNotSame(clients.first(), clients.last())
    }

    @Test fun sameUrlCannotRebindTheOldAccountsCacheByChangingOnlyTheServerReference() {
        val stale = song.copy(remoteServerId = second.id)
        assertNull(WebDavMediaRoute.downloadClient(stale, servers))
        val active = stale.copy(id = "dav_two_01")
        val activeKey = AudioCacheHolder.playbackKey(active, active.stableKey, servers)
        val mixed = activeKey.replace(active.stableKey, song.stableKey)
        assertThrows(IOException::class.java) { WebDavMediaRoute.forPlayback(mixed, song.uri)!!.requireCurrent() }
        WebDavMediaRoute.forPlayback(activeKey, active.uri)!!.requireCurrent()
    }

    @Test fun publicMediaNeverInheritsAnAccountFromItsUrlOrACopiedPlaybackKey() {
        val privateKey = AudioCacheHolder.playbackKey(song, song.stableKey, servers)
        for (type in listOf(TrackSourceType.LOCAL_MEDIA_STORE, TrackSourceType.EXTERNAL_STREAM)) {
            val public = song.copy(sourceType = type)
            val key = AudioCacheHolder.playbackKey(public, privateKey, servers)
            assertEquals(public.stableKey, key)
            assertNull(WebDavMediaRoute.forPlayback(key, public.uri))
            assertSame(RemoteAuthRegistry.publicClient, WebDavMediaRoute.downloadClient(public, servers))
        }
    }

    @Test fun expiredPlaybackAndOldDownloadSnapshotCannotSwitchToReplacementAccount() {
        val key = AudioCacheHolder.playbackKey(song, song.stableKey, servers)
        for (replacement in listOf(first.copy(username = "changed"), first.copy(enabled = false), null)) {
            RemoteAuthRegistry.updateServers(listOfNotNull(replacement, second))
            val route = WebDavMediaRoute.forPlayback(key, song.uri)!!
            assertEquals(song.stableKey, route.cacheKey)
            assertNull(route.client)
            assertThrows(IOException::class.java) { route.requireCurrent() }
            assertNull(WebDavMediaRoute.downloadClient(song, servers))
            val rebuilt = AudioCacheHolder.playbackKey(song, song.stableKey, servers)
            assertNull(WebDavMediaRoute.forPlayback(rebuilt, song.uri)!!.client)
        }
    }

    @Test fun unboundOrOutOfScopeMediaCannotOpenCache() {
        assertThrows(IOException::class.java) { WebDavMediaRoute.forPlayback(song.stableKey, song.uri)!!.requireCurrent() }
        assertNull(WebDavMediaRoute.forPlayback("dav-session:missing", song.uri)!!.client)
        for (url in listOf("https://music.example/dav/Records2/x.mp3", "https://cdn.example/dav/Records/x.mp3")) {
            val outside = song.copy(uri = url)
            val key = AudioCacheHolder.playbackKey(outside, outside.stableKey, servers)
            val route = WebDavMediaRoute.forPlayback(key, url)!!
            assertEquals(outside.stableKey, route.cacheKey)
            assertNull(route.client)
            assertThrows(IOException::class.java) { route.requireCurrent() }
            assertNull(WebDavMediaRoute.downloadClient(outside, servers))
        }
    }
}
