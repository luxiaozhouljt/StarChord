package com.starchord.app.data

import com.starchord.app.core.library.TrackLibraryEngine
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.model.UserPlaylist
import com.starchord.app.core.portal.CloudPortalConfig
import com.starchord.app.core.remote.SubsonicProtocol
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

class StateRedactionTest {
    private val server = RemoteServerConfig(
        "nav", "Music", RemoteServerType.NAVIDROME_SUBSONIC,
        "https://library.invalid/player", "fixture-user", "fixture-secret"
    )
    private val coverId = "Artist/演出 + %"
    private val nav = Track(
        "row", "Song", "Artist", "Album",
        SubsonicProtocol.buildStreamUrl(server, "A", true, "old-salt"),
        artworkUri = SubsonicProtocol.buildCoverArtUrl(server, coverId, 300, "old-salt"),
        sourceType = TrackSourceType.NAVIDROME_SUBSONIC,
        remoteServerId = server.id,
        remoteSongId = "A"
    )

    @Test
    fun catalogUsesIdsAndResolvesCurrentAccountOnPlaybackWithoutCaseCollisions() {
        val other = nav.copy(id = "row2", remoteSongId = "a", uri = SubsonicProtocol.buildStreamUrl(server, "a", true))
        val catalog = PersistedAppState(remoteTracksCache = listOf(nav, other))
        val stored = StateRedaction.redact(catalog, listOf(server))
        assertTrue(stored.secrets.isEmpty())
        val json = Json.encodeToString(stored.state)
        assertFalse(json.contains("old-salt"))
        assertFalse(json.contains("https://"))
        val current = listOf(server.copy(password = "changed"))
        val loaded = StateRedaction.restore(stored.state, stored.secrets, current)
        assertEquals(stored, StateRedaction.redact(loaded, current))
        assertEquals(2, TrackLibraryEngine.deduplicate(loaded.remoteTracksCache).size)
        val song = loaded.remoteTracksCache.first()
        assertFalse(URI(song.uri).isOpaque)
        assertEquals(nav.stableKey, song.stableKey)
        assertEquals(SubsonicProtocol.buildCoverArtUrl(current.single(), coverId, 300), song.artworkUri)
        assertEquals(
            SubsonicProtocol.buildStreamUrl(current.single(), "A", false, "new-salt"),
            SubsonicProtocol.resolvePlaybackUri(song, current, false, "new-salt")
        )
    }

    @Test
    fun missingDisabledOrAmbiguousServerDoesNotResurrectOldUrls() {
        val state = PersistedAppState(queueTracks = listOf(nav))
        val stored = StateRedaction.redact(state)
        for (servers in listOf(emptyList(), listOf(server.copy(enabled = false)), listOf(server, server))) {
            val restored = StateRedaction.restore(stored.state, stored.secrets, servers)
            assertFalse(Json.encodeToString(restored).contains("https://"))
            assertFalse(URI(restored.queueTracks.single().uri).isOpaque)
            assertEquals(stored, StateRedaction.redact(restored, servers))
        }
    }

    @Test
    fun webDavAndImportedLinksRoundTripAcrossAllLightStateCopiesAndCatalog() {
        val endpoint = "https://example.invalid/file?token=fixture-access"
        val dav = server.copy(type = RemoteServerType.WEBDAV, baseUrl = endpoint, rootPath = "/?key=fixture-access")
        val track = Track(
            "row", "Song", "Artist", "Album", endpoint,
            artworkUri = "https://fixture-user:fixture-secret@example.invalid/pic",
            sidecarLyricUri = "$endpoint&ext=lrc",
            sourceType = TrackSourceType.WEBDAV, remoteServerId = dav.id
        )
        val imported = track.copy(id = endpoint, sourceType = TrackSourceType.EXTERNAL_STREAM, remoteServerId = null)
        val keys = listOf(track.stableKey, imported.stableKey)
        val original = PersistedAppState(
            queueTracks = listOf(imported), remoteServers = listOf(dav), remoteTracksCache = listOf(track),
            favoriteKeys = keys.toSet(), recentTrackKeys = keys, explicitOfflineTrackKeys = keys.toSet(),
            currentTrackKey = imported.stableKey, queueTrackKeys = keys,
            playlists = listOf(UserPlaylist("list", "Playlist", keys, listOf(track, imported))),
            customLyricsByTrackKey = mapOf(imported.stableKey to "Original lyrics"),
            feedbackEndpointUrl = "$endpoint&feedback=1", cloudPortalConfig = CloudPortalConfig("$endpoint&portal=1")
        )
        val stored = StateRedaction.redact(original)
        val plain = Json.encodeToString(stored.state)
        assertFalse(plain.contains("https://"))
        assertFalse(plain.contains("fixture-"))
        assertEquals(1, stored.secrets.count { it == endpoint })
        val restored = StateRedaction.restore(stored.state, stored.secrets)
        assertEquals(original, restored)
        assertEquals(keys, restored.playlists.single().importedTracks.map { it.stableKey })
        assertEquals(stored, StateRedaction.redact(restored))
    }

    @Test
    fun legacySongsWithoutStableIdsAndNonStandardCoversRoundTripExactly() {
        val customCover = "https://example.invalid/image?sig=legacy"
        val legacy = nav.copy(remoteSongId = null, artworkUri = customCover)
        val original = PersistedAppState(remoteServers = listOf(server), queueTracks = listOf(legacy))
        val stored = StateRedaction.redact(original)
        assertFalse(Json.encodeToString(stored.state).contains("https://"))
        assertEquals(original, StateRedaction.restore(stored.state, stored.secrets))
    }

    @Test
    fun localStateDoesNotRequireSecretsAndUserSuppliedReferencesAreLiteral() {
        val local = PersistedAppState(queueTracks = listOf(Track("id", "Title", "", "", "content://media/13")))
        assertEquals(RedactedState(local, emptyList()), StateRedaction.redact(local))
        val original = local.copy(
            remoteServers = listOf(server),
            playlists = listOf(UserPlaylist("list", "starchord-private:0"))
        )
        val stored = StateRedaction.redact(original)
        assertThrows(IllegalArgumentException::class.java) {
            StateRedaction.restore(stored.state, emptyList())
        }
        assertEquals(original, StateRedaction.restore(stored.state, stored.secrets))
    }
}
