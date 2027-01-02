package com.starchord.app.player

import androidx.media3.common.Player
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.data.RemoteAuthRegistry
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TranscodeReplayTest {
    private val server = RemoteServerConfig("one", "Fixture", RemoteServerType.NAVIDROME_SUBSONIC,
        "https://music.invalid/lib", "fixture", "fixture-only")
    private val owners = listOf(server)
    private val song = Track("1", "First", "", "", "", sourceType = TrackSourceType.NAVIDROME_SUBSONIC,
        remoteServerId = server.id, remoteSongId = "1")

    @Before fun attach() = RemoteAuthRegistry.updateServers(owners)
    @After fun detach() = RemoteAuthRegistry.updateServers(emptyList())

    @Test fun repeatWrappingAndLeavingEndAnOffsetButInstallingItOrSeekingWithinItDoesNot() {
        assertTrue(finishedPlaybackSlot(0, 0, Player.DISCONTINUITY_REASON_AUTO_TRANSITION))
        assertTrue(finishedPlaybackSlot(2, 0, Player.DISCONTINUITY_REASON_AUTO_TRANSITION))
        assertTrue(finishedPlaybackSlot(1, 2, Player.DISCONTINUITY_REASON_SEEK))
        assertTrue(finishedPlaybackSlot(1, 0, Player.DISCONTINUITY_REASON_SKIP))
        assertFalse(finishedPlaybackSlot(2, 2, Player.DISCONTINUITY_REASON_SEEK))
        assertFalse(finishedPlaybackSlot(1, 0, Player.DISCONTINUITY_REASON_REMOVE))
        assertFalse(finishedPlaybackSlot(1, 1, Player.DISCONTINUITY_REASON_INTERNAL))
    }

    @Test fun replayDropsOffsetAndSuffixOnlyAndPreservesTheAccountAndBitrate() {
        val spec = AudioCacheHolder.resolveStreamSpecFast(song, owners, false, emptyMap(), 47)
        val key = AudioCacheHolder.playbackKey(song, spec.cacheKey, owners)
        val result = requireNotNull(transcodeReplay(song.stableKey, spec.uri, key))
        val before = spec.uri.toHttpUrl()
        val base = result.uri.toHttpUrl()
        assertEquals("47", before.queryParameter("timeOffset"))
        assertNull(base.queryParameter("timeOffset"))
        assertTrue(before.newBuilder().removeAllQueryParameters("timeOffset").build() == base)
        assertEquals(key.removeSuffix("@t47"), result.cacheKey)
        assertEquals(song.stableKey + ":mp3_192", WebDavMediaRoute.subsonicCacheKey(result.cacheKey))
        WebDavMediaRoute.forPlayback(result.cacheKey, result.uri)!!.requireCurrent()
        assertNull(transcodeReplay(song.stableKey, result.uri, result.cacheKey))
    }

    @Test fun rawStreamsUnboundKeysAndChangedAccountsAreNotRestored() {
        val spec = AudioCacheHolder.resolveStreamSpecFast(song, owners, false, emptyMap(), 47)
        val key = AudioCacheHolder.playbackKey(song, spec.cacheKey, owners)
        assertNull(transcodeReplay(song.stableKey, spec.uri, key.replace("@t47", "@t46")))
        assertNull(transcodeReplay(song.stableKey, spec.uri, spec.cacheKey))
        assertNull(transcodeReplay(song.stableKey, spec.uri.replace("format=mp3", "format=raw"), key))
        assertNull(transcodeReplay("another-song", spec.uri, key))
        detach()
        assertNull(transcodeReplay(song.stableKey, spec.uri, key))
    }
}
