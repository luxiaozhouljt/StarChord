package com.starchord.app.data

import com.starchord.app.core.model.CellularBitratePolicy.*
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.player.AudioCacheHolder
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class PlaybackQualityTest {
    private val server = RemoteServerConfig("one", "Library", RemoteServerType.NAVIDROME_SUBSONIC,
        "https://music.invalid", "fixture", "fixture-only", playbackOverride = SAVER_128)
    private val song = Track("1", "First", "", "", "", sourceType = TrackSourceType.NAVIDROME_SUBSONIC,
        remoteServerId = server.id, remoteSongId = "1", fileSuffix = "mp3", bitrateKbps = 128)

    @Test fun legacyStateRetainsOverridesAndNewPreferencesSurviveRestart() {
        val legacy = Json.decodeFromString<PersistedAppState>("{}")
        assertNull(legacy.playbackQuality)
        val saved = legacy.copy(remoteServers = listOf(server), playbackQuality = PlaybackQuality(HIGH_320),
            offlineCacheQuality = BALANCED_192, explicitOfflineTrackKeys = setOf(song.stableKey))
        assertEquals(saved, Json.decodeFromString<PersistedAppState>(Json.encodeToString(saved)))
    }

    @Test fun fixedQualityCoversOtherLibrariesAndAutomaticUsesNetworkDefaults() {
        val fixed = PlaybackQuality(HIGH_320)
        for (owner in listOf(server, server.copy(id = "two", playbackOverride = null))) {
            assertEquals(HIGH_320, fixed.applyTo(owner).streamPolicy(true))
            assertEquals(HIGH_320, fixed.applyTo(owner).streamPolicy(false))
            val auto = fixed.forNetwork(false, SAVER_128)
            assertNull(auto.fixed)
            assertEquals(RAW_LOSSLESS, auto.applyTo(owner).streamPolicy(true))
            assertEquals(SAVER_128, auto.applyTo(owner).streamPolicy(false))
            val updated = auto.forNetwork(true, BALANCED_192)
            assertEquals(BALANCED_192, updated.applyTo(owner).streamPolicy(true))
            assertEquals(SAVER_128, updated.applyTo(owner).streamPolicy(false))
        }
        val dav = server.copy(type = RemoteServerType.WEBDAV)
        assertSame(dav, fixed.applyTo(dav))
    }

    @Test fun lowerSourceDoesNotUpscaleOrChangeTheNextSong() {
        val fixed = PlaybackQuality(HIGH_320)
        val owners = listOf(fixed.applyTo(server))
        RemoteAuthRegistry.updateServers(listOf(server))
        try {
            val low = AudioCacheHolder.resolveStreamSpecFast(song, owners, false, emptyMap(), 21)
            assertTrue(low.uri.contains("format=raw"))
            assertFalse(low.uri.contains("timeOffset"))
            assertEquals("${song.stableKey}:raw", low.cacheKey)
            val next = song.copy(id = "2", remoteSongId = "2", fileSuffix = "flac", bitrateKbps = 1012)
            val high = AudioCacheHolder.resolveStreamSpecFast(next, owners, true, emptyMap(), 21)
            assertTrue(high.uri.contains("maxBitRate=320"))
            assertTrue(high.cacheKey.endsWith(":mp3_320@t21"))
            val cached = AudioCacheHolder.resolveStreamSpecFast(next, owners, true,
                mapOf(next.stableKey to "${next.stableKey}:mp3_128"))
            assertTrue(cached.isAlreadyCached)
            assertTrue(cached.cacheKey.endsWith(":mp3_128"))
        } finally {
            RemoteAuthRegistry.updateServers(emptyList())
        }
    }

    @Test fun unknownRateKeepsCapAndOriginalSourcesAreUnaffected() {
        assertEquals(SAVER_128, song.copy(bitrateKbps = 0).limitQuality(SAVER_128))
        assertEquals(SAVER_128, song.copy(bitrateKbps = 320).limitQuality(SAVER_128))
        assertEquals(RAW_LOSSLESS, song.limitQuality(RAW_LOSSLESS))
        assertEquals(RAW_LOSSLESS, song.copy(sourceType = TrackSourceType.WEBDAV).limitQuality(SAVER_128))
        assertEquals(RAW_LOSSLESS, song.copy(sourceType = TrackSourceType.LOCAL_MEDIA_STORE).limitQuality(SAVER_128))
    }
}
