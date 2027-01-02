package com.starchord.app.player

import org.junit.Assert.*
import org.junit.Test

class PlaybackNetworkTest {
    private val mobile = PlaybackAccess(StreamingPolicy.ASK, 1, LinkType.OTHER)
    private val song = "NAVIDROME_SUBSONIC:library:123"

    @Test fun onlineOriginalNeedsExtraBufferOnWifiAndApprovedMobile() {
        val allowed = mobile.copy(policy = StreamingPolicy.ALLOW)
        val key = "sub-session:owner:$song:raw"
        assertTrue(allowed.needsOriginalBuffer(song, key, complete = false))
        assertFalse(allowed.needsOriginalBuffer(song, key, complete = true))
        assertFalse(allowed.needsOriginalBuffer(song, null, complete = false))
        assertFalse(allowed.needsOriginalBuffer(song, "sub-session:owner:$song:mp3_320", complete = false))
        assertFalse(allowed.needsOriginalBuffer(song, "dav-session:owner:$song:raw", complete = false))
        assertFalse(allowed.needsOriginalBuffer("another-song", key, complete = false))
        assertFalse(mobile.needsOriginalBuffer(song, key, complete = false))
        assertTrue(mobile.connected(2L, LinkType.WIFI).needsOriginalBuffer(song, key, complete = false))
        assertFalse(allowed.connected(0L, LinkType.OFFLINE).needsOriginalBuffer(song, key, complete = false))
    }

    @Test fun preferenceIsBackwardCompatibleAndRoundTrips() {
        assertEquals(StreamingPolicy.ASK, StreamingPolicy.restore(null))
        assertEquals(StreamingPolicy.ASK, StreamingPolicy.restore("unknown"))
        StreamingPolicy.entries.forEach { assertEquals(it, StreamingPolicy.restore(it.name)) }
    }

    @Test fun legacyWifiOnlyDoesNotEnableMobilePlayback() {
        val restored = mobile.copy(policy = StreamingPolicy.restore("WIFI_ONLY"))
        assertFalse(restored.permitsStreaming)
        assertNotNull(restored.block(song).prompt)
    }

    @Test fun strictWifiAndMixedRoutes() {
        assertEquals(LinkType.OFFLINE, playbackLink(false, false, false))
        assertEquals(LinkType.WIFI, playbackLink(true, true, false))
        assertEquals(LinkType.OTHER, playbackLink(true, true, true))
        assertEquals(LinkType.OTHER, playbackLink(true, false, false))
        assertEquals(LinkType.OTHER, playbackLink(true, false, true))
    }

    @Test fun allModesPermitWifiAndNeverInterruptOfflineContent() {
        for (policy in StreamingPolicy.entries) {
            val access = mobile.copy(policy = policy)
            assertTrue(access.connected(3, LinkType.WIFI).permitsStreaming)
            assertFalse(access.shouldPause(online = false, complete = false))
            assertFalse(access.shouldPause(online = true, complete = true))
            assertEquals(policy != StreamingPolicy.ALLOW, access.shouldPause(true, false))
            assertEquals(policy == StreamingPolicy.ALLOW, access.permitsStreaming)
        }
    }

    @Test fun confirmationTurnsOnTheSwitchForFutureTracksAndConnections() {
        for (key in listOf(song, "WEBDAV:x:hash", "EXTERNAL_STREAM:x:hash")) {
            val held = mobile.block(key)
            val approved = held.confirm(held.prompt!!)
            assertEquals(StreamingPolicy.ALLOW, approved.policy)
            assertTrue(approved.permitsStreaming)
            assertNull(approved.prompt)
            assertNull(approved.select("next").block("next").prompt)
            assertTrue(approved.connected(2, LinkType.OTHER).permitsStreaming)
            assertFalse(approved.connected(0, LinkType.OFFLINE).permitsStreaming)
            assertTrue(mobile.copy(policy = StreamingPolicy.restore(approved.policy.name)).permitsStreaming)
        }
    }

    @Test fun switchingOffAsksAgainWhenLeavingWifi() {
        val wifi = mobile.connected(2, LinkType.WIFI)
        assertNull(wifi.block(song).prompt)
        val cellular = wifi.connected(3, LinkType.OTHER)
        assertTrue(cellular.shouldPause(online = true, complete = false))
        val held = cellular.block(song)
        assertNotNull(held.prompt)
        assertSame(held, held.block(song))
        assertNull(held.connected(0, LinkType.OFFLINE).block(song).prompt)
    }

    @Test fun staleOrCancelledDialogCannotAuthorizePlayback() {
        val held = mobile.block(song)
        val old = held.prompt!!
        val cancelled = held.dismiss(old)
        assertNull(cancelled.prompt)
        assertFalse(cancelled.confirm(old).permitsStreaming)
        assertFalse(cancelled.block(song).confirm(old).permitsStreaming)
        assertFalse(held.select("next").confirm(old).permitsStreaming)
        assertFalse(held.connected(9, LinkType.OTHER).confirm(old).permitsStreaming)
        assertFalse(held.select(null).confirm(old).permitsStreaming)
    }
}
