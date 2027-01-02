package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.model.UserPlaylist
import com.starchord.app.core.remote.WebDavProtocol
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountIsolationTest {
    private val a = RemoteServerConfig(
        "a", "A", RemoteServerType.NAVIDROME_SUBSONIC, "https://music.invalid", "Artist", "password-A"
    )
    private val other = a.copy(id = "a_other", username = "Other", baseUrl = "https://other.invalid", password = "")
    private val local = Track("local", "本地曲目", "", "", "content://media/1")
    private val external = local.copy(id = "ext", sourceType = TrackSourceType.EXTERNAL_STREAM, uri = "https://radio.invalid")
    private val song = Track(
        "sub_a_42", "旧曲目", "歌手", "专辑", "https://music.invalid/song?token=old",
        sourceType = TrackSourceType.NAVIDROME_SUBSONIC, remoteServerId = a.id, remoteSongId = "42",
        artworkUri = "https://music.invalid/art?token=old", sidecarLyricUri = "https://music.invalid/lyrics?token=old"
    )
    private val anotherSong = song.copy(
        id = "sub_a_other_42", remoteServerId = other.id, uri = "starchord-stream:/other/42",
        title = "另一台服务器", artworkUri = null, sidecarLyricUri = null
    )
    private val tracks = listOf(local, song, anotherSong, external)
    private val keys = tracks.map { it.stableKey }
    private val mixed = UserPlaylist("mix", "混合歌单", keys, tracks)
    private val localOnly = UserPlaylist("mine", "本地歌单", listOf(local.stableKey), listOf(local))
    private val state = PersistedAppState(
        queueTrackKeys = keys, queueTracks = tracks, currentTrackKey = song.stableKey, lastPositionMs = 1234L,
        playlists = listOf(mixed, localOnly), remoteTracksCache = listOf(song, anotherSong), remoteServers = listOf(a, other),
        favoriteKeys = keys.toSet(), recentTrackKeys = keys, explicitOfflineTrackKeys = setOf(song.stableKey, anotherSong.stableKey),
        customLyricsByTrackKey = mapOf(song.stableKey to "private lyrics", local.stableKey to "local lyrics")
    )

    @Test fun logoutRetainsPlaylistOrderButRevokesAllPlayableCopies() {
        val result = AccountIsolation.detach(state, a.id)
        assertEquals(listOf(other), result.remoteServers)
        assertEquals(listOf(anotherSong), result.remoteTracksCache)
        assertEquals(keys - song.stableKey, result.queueTrackKeys)
        assertEquals(tracks - song, result.queueTracks)
        assertEquals(anotherSong.stableKey, result.currentTrackKey)
        assertEquals(0L, result.lastPositionMs)
        assertEquals(state.favoriteKeys - song.stableKey, result.favoriteKeys)
        assertEquals(keys - song.stableKey, result.recentTrackKeys)
        assertEquals(setOf(anotherSong.stableKey), result.explicitOfflineTrackKeys)
        assertEquals(mapOf(local.stableKey to "local lyrics"), result.customLyricsByTrackKey)
        val pl = result.playlists.first()
        assertEquals(keys, pl.trackKeys)
        assertEquals(tracks - song, pl.importedTracks)
        assertEquals(mapOf(song.stableKey to song.title), pl.unavailableTitles)
        assertEquals(localOnly, result.playlists.last())
        val archived = result.detachedLibraries.single()
        assertEquals(a.id, archived.serverId)
        assertEquals(setOf(song.stableKey), archived.explicitOfflineTrackKeys)
        assertEquals(mapOf(song.stableKey to "private lyrics"), archived.customLyricsByTrackKey)
        val serialized = Json.encodeToString(result)
        listOf("password-A", "Artist", "token=old", "music.invalid").forEach { assertFalse(serialized.contains(it)) }
        assertEquals(result, AccountIsolation.sanitize(Json.decodeFromString<PersistedAppState>(serialized)))
        assertEquals(result, AccountIsolation.detach(result, a.id))
    }

    @Test fun sameSongIdUnderAnotherAccountCannotRebindEvenIfSyncFailsOrAppRestarts() {
        val signedOut = AccountIsolation.detach(state, a.id)
        val b = a.copy(id = "b", username = "artist")
        val afterLogin = AccountIsolation.restoreVerified(signedOut, b)
        val restarted = AccountIsolation.sanitize(Json.decodeFromString<PersistedAppState>(Json.encodeToString(afterLogin)))
        val theirs = song.copy(id = "sub_b_42", remoteServerId = b.id, title = "另一份")
        assertEquals(b, restarted.remoteServers.first())
        assertFalse(AccountIsolation.isAvailable(song, restarted.remoteServers))
        assertTrue(AccountIsolation.isAvailable(theirs, restarted.remoteServers))
        assertFalse(theirs.stableKey in restarted.favoriteKeys)
        assertFalse(theirs.stableKey in restarted.explicitOfflineTrackKeys)
        assertEquals(signedOut.detachedLibraries, restarted.detachedLibraries)
        assertEquals(signedOut.playlists, AccountIsolation.reconcile(restarted.playlists, listOf(theirs)))
        assertThrows(IllegalArgumentException::class.java) {
            AccountIsolation.restoreVerified(signedOut, b.copy(id = a.id))
        }
    }

    @Test fun verifiedOwnerReclaimsReferencesButOnlyFreshCatalogCanResolvePlaceholders() {
        val signedOut = AccountIsolation.detach(state, a.id)
        val changedPassword = a.copy(id = "new", password = "replacement")
        val rebound = AccountIsolation.restoreVerified(signedOut, changedPassword)
        assertEquals(a.copy(password = "replacement"), rebound.remoteServers.first())
        assertEquals(state.favoriteKeys, rebound.favoriteKeys)
        assertEquals(state.explicitOfflineTrackKeys, rebound.explicitOfflineTrackKeys)
        assertEquals(state.customLyricsByTrackKey, rebound.customLyricsByTrackKey)
        assertTrue(rebound.detachedLibraries.isEmpty())
        assertEquals(signedOut.queueTrackKeys, rebound.queueTrackKeys)
        assertEquals(signedOut.remoteTracksCache, rebound.remoteTracksCache)
        assertEquals(signedOut.playlists, AccountIsolation.reconcile(rebound.playlists, emptyList()))
        val resolved = AccountIsolation.reconcile(rebound.playlists, listOf(song.copy(uri = "starchord-stream:/a/42")))
        assertTrue(resolved.first().unavailableTitles.isEmpty())
        assertEquals(keys, resolved.first().trackKeys)
        assertFalse(song in resolved.first().importedTracks)
    }

    @Test fun webDavReconnectRestoresOnlyKeptSongsAfterTheOriginalOwnersCatalogArrives() {
        val owner = RemoteServerConfig("dav_a", "WebDAV", RemoteServerType.WEBDAV, "https://fixture.invalid", "one")
        val entries = listOf("Alpha", "Bravo", "Cedar", "Delta").joinToString("") { title ->
            """<D:response><D:href>/music/$title.mp3</D:href><D:propstat><D:prop><D:resourcetype/></D:prop>
                <D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"""
        }
        fun catalog(server: RemoteServerConfig) = WebDavProtocol.requireListing(
            """<D:multistatus xmlns:D="DAV:">$entries</D:multistatus>""",
            server.baseUrl + "/music/", server
        ).tracks
        fun restart(saved: PersistedAppState) =
            AccountIsolation.sanitize(Json.decodeFromString<PersistedAppState>(Json.encodeToString(saved)))

        val songs = catalog(owner)
        val (alpha, bravo, cedar, delta) = songs
        val mix = UserPlaylist("mix", "StarMix", songs.map { it.stableKey }, songs)
        val original = PersistedAppState(
            remoteServers = listOf(owner),
            remoteTracksCache = songs,
            playlists = listOf(mix).withoutPlaylistTrack(mix.id, delta.stableKey, updatedAtMs = 1L)
        )
        val detached = AccountIsolation.detach(original, owner.id)
        val saved = restart(detached.copy(
            playlists = detached.playlists.withoutPlaylistTrack(mix.id, bravo.stableKey, updatedAtMs = 2L)
        ))
        val kept = listOf(alpha.stableKey, cedar.stableKey)
        val pending = saved.playlists.single()
        assertEquals(kept, pending.trackKeys)
        assertEquals(mapOf(alpha.stableKey to "Alpha", cedar.stableKey to "Cedar"), pending.unavailableTitles)
        assertTrue(pending.importedTracks.isEmpty())

        val second = owner.copy(id = "dav_b", username = "two")
        val switched = AccountIsolation.restoreVerified(saved, second).copy(remoteTracksCache = catalog(second))
        assertEquals(saved.playlists, AccountIsolation.reconcile(switched.playlists, switched.remoteTracksCache))

        val signedOut = AccountIsolation.detach(switched, second.id)
        val reconnected = AccountIsolation.restoreVerified(signedOut, owner.copy(id = "new"))
        val current = reconnected.remoteServers.single()
        assertEquals(owner.id, current.id)
        assertEquals(saved.playlists, AccountIsolation.reconcile(reconnected.playlists, reconnected.remoteTracksCache))

        val fresh = restart(reconnected.copy(remoteTracksCache = catalog(current)))
        val resolved = AccountIsolation.reconcile(fresh.playlists, fresh.remoteTracksCache).single()
        assertEquals(pending.copy(unavailableTitles = emptyMap()), resolved)
    }

    @Test fun ambiguousChangedOrAnonymousIdentityCannotClaimArchivedMaterial() {
        val signedOut = AccountIsolation.detach(state, a.id)
        val candidate = a.copy(id = "new")
        for (next in listOf(
            candidate.copy(rootPath = "/another"), candidate.copy(type = RemoteServerType.WEBDAV),
            candidate.copy(baseUrl = "https://different.invalid"), candidate.copy(enabled = false),
            candidate.copy(username = ""), candidate.copy(isManagedCloud = true)
        )) {
            val result = AccountIsolation.restoreVerified(signedOut, next)
            assertEquals(next, result.remoteServers.first())
            assertEquals(signedOut.detachedLibraries, result.detachedLibraries)
        }
        val record = signedOut.detachedLibraries.single()
        val ambiguous = signedOut.copy(detachedLibraries = listOf(record, record.copy(serverId = "duplicate")))
        val result = AccountIsolation.restoreVerified(ambiguous, candidate)
        assertEquals(candidate, result.remoteServers.first())
        assertEquals(ambiguous.detachedLibraries, result.detachedLibraries)
    }

    @Test fun oldOrphanedCopiesAndKeysCannotReenterCatalogButLocalKeysSurvive() {
        val missingLocal = "LOCAL_MEDIA_STORE:pending:old"
        val orphan = state.copy(
            remoteServers = listOf(other), remoteTracksCache = listOf(anotherSong),
            currentTrackKey = local.stableKey, queueTracks = listOf(local, external),
            favoriteKeys = state.favoriteKeys + missingLocal, playlists = listOf(mixed.copy(trackKeys = emptyList()))
        )
        val result = AccountIsolation.sanitize(orphan)
        assertEquals(keys, result.playlists.single().trackKeys)
        assertEquals(tracks - song, result.playlists.single().importedTracks)
        assertEquals(mapOf(song.stableKey to song.title), result.playlists.single().unavailableTitles)
        assertTrue(missingLocal in result.favoriteKeys)
        assertEquals(1234L, result.lastPositionMs)
        assertEquals(local.stableKey, result.currentTrackKey)
        assertEquals("", result.detachedLibraries.single().fingerprint)
        assertEquals(result, AccountIsolation.sanitize(result))
    }

    @Test fun disabledAccountRemainsOwnedButUnavailable() {
        val disabled = state.copy(remoteServers = listOf(a.copy(enabled = false), other))
        assertEquals(disabled, AccountIsolation.sanitize(disabled))
        assertFalse(AccountIsolation.isAvailable(song, disabled.remoteServers))
        assertFalse(AccountIsolation.isAvailable(song, listOf(a, a)))
        assertFalse(AccountIsolation.isAvailable(song, listOf(a.copy(type = RemoteServerType.WEBDAV))))
        assertTrue(AccountIsolation.isAvailable(local, emptyList()))
        assertTrue(AccountIsolation.isAvailable(external, emptyList()))
    }

    @Test fun webDavKeysAreMatchedByFullServerIdEvenWithoutCatalog() {
        val dav = a.copy(type = RemoteServerType.WEBDAV)
        val sibling = other.copy(type = RemoteServerType.WEBDAV)
        val owned = "WEBDAV:dav_a_0123456789ab:0123456789ab"
        val retained = "WEBDAV:dav_a_other_0123456789ab:0123456789ab"
        val source = PersistedAppState(
            remoteServers = listOf(dav, sibling),
            queueTrackKeys = listOf(owned, retained),
            favoriteKeys = setOf(owned, retained),
            explicitOfflineTrackKeys = setOf(owned, retained)
        )
        val result = AccountIsolation.detach(source, dav.id)
        assertEquals(listOf(retained), result.queueTrackKeys)
        assertEquals(setOf(retained), result.favoriteKeys)
        assertEquals(setOf(retained), result.explicitOfflineTrackKeys)
        assertEquals(setOf(owned), result.detachedLibraries.single().explicitOfflineTrackKeys)
        assertEquals(result, AccountIsolation.sanitize(result))
    }

    @Test fun legacySubsonicPrefixesDoNotConsumeSiblingRecords() {
        val owned = "NAVIDROME_SUBSONIC:sub_a_42:old"
        val retained = "NAVIDROME_SUBSONIC:sub_a_other_42:old"
        val source = state.copy(
            favoriteKeys = setOf(owned, retained), queueTrackKeys = listOf(owned, retained),
            playlists = listOf(mixed.copy(trackKeys = listOf(owned, retained)))
        )
        val result = AccountIsolation.detach(source, a.id)
        assertEquals(listOf(retained), result.queueTrackKeys)
        assertEquals(setOf(retained), result.favoriteKeys)
        assertEquals(song.title, result.playlists.single().unavailableTitles[owned])
        assertEquals(result, AccountIsolation.sanitize(result))
        val rebound = AccountIsolation.reconcile(result.playlists, listOf(song)).single()
        assertEquals(listOf(song.stableKey, retained), rebound.trackKeys)
        assertTrue(rebound.unavailableTitles.isEmpty())
    }

    @Test fun rankingIsIsolatedEvenWhenAnotherOwnerHasTheSameSongId() {
        val old = state.recordListen(song.stableKey).recordListen(local.stableKey)
        val detached = AccountIsolation.detach(old, a.id)
        assertEquals(mapOf(local.stableKey to 1), detached.listenCounts)
        assertEquals(mapOf(song.stableKey to 1), detached.detachedLibraries.single().listenCounts)
        assertSame(detached, detached.recordListen(song.stableKey))
        val otherUser = AccountIsolation.restoreVerified(detached, a.copy(id = "new", username = "someone-else"))
        assertEquals(detached.listenCounts, otherUser.listenCounts)
        assertEquals(old.listenCounts, AccountIsolation.restoreVerified(detached, a).listenCounts)
    }
}
