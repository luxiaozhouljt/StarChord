package com.starchord.app.ui.screens

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.portal.PortalProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PausedHttpLibraryTest {
    private val server = RemoteServerConfig(
        "dav", "WebDAV", RemoteServerType.WEBDAV, "http://127.0.0.1:18762", enabled = false
    )
    private val track = Track(
        "1", "Alpha", "", "", "", sourceType = TrackSourceType.WEBDAV, remoteServerId = "dav"
    )

    @Test fun onlyCountsRetainedEntriesForPausedServers() {
        val second = server.copy(id = "nas", type = RemoteServerType.NAVIDROME_SUBSONIC)
        val other = track.copy(id = "2", remoteServerId = "nas", sourceType = TrackSourceType.NAVIDROME_SUBSONIC)
        val tracks = listOf(track, other, track.copy(remoteServerId = "unrelated"))
        assertEquals(2, pausedHttpTrackCount(listOf(server, second), tracks))
        assertEquals(1, pausedHttpTrackCount(listOf(server), tracks))
        assertEquals(0, pausedHttpTrackCount(emptyList(), tracks))
        assertEquals(0, pausedHttpTrackCount(listOf(server), emptyList()))
    }

    @Test fun consentAndRemovalClearTheNoticeWithoutChangingRetainedTracks() {
        val tracks = listOf(track)
        val restored = server.copy(enabled = true, allowLocalHttp = true)
        assertEquals(1, pausedHttpTrackCount(listOf(server), tracks))
        assertEquals(0, pausedHttpTrackCount(listOf(restored), tracks))
        assertEquals(0, pausedHttpTrackCount(listOf(server.copy(id = "replacement")), tracks))
        assertEquals(listOf(track), tracks)
    }

    @Test fun neverSuggestsHttpConsentForOtherConnectionProblems() {
        for (other in listOf(
            server.copy(isManagedCloud = true),
            server.copy(id = PortalProtocol.BUILTIN_CLOUD_SERVER_ID),
            server.copy(baseUrl = "https://192.168.1.2"),
            server.copy(baseUrl = "http://example.org"),
            server.copy(baseUrl = "http://192.168.1.2?token=example"),
            server.copy(allowLocalHttp = true)
        )) assertFalse(other.needsLocalHttpConsent)
    }
}
