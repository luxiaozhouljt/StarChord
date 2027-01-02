package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import javax.crypto.KeyGenerator

class FavoriteChangesTest {
    @get:Rule val temp = TemporaryFolder()
    private val files by lazy { temp.newFolder("files") }
    private val storage by lazy { temp.newFolder("state") }
    private val audio by lazy { temp.newFolder("audio") }
    private val marker get() = File(storage, "starchord_v4/current.json")
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun repository(beforeReplace: (File) -> Unit = {}) =
        AppStateRepository(files, storage, audio, AesStateCipher { key }, beforeReplace = beforeReplace)

    private val a = RemoteServerConfig(
        "library_a", "A", RemoteServerType.NAVIDROME_SUBSONIC, "https://fixture.invalid", "alice", "fixture"
    )
    private val b = a.copy(id = "library_b", username = "bob")
    private val dav = a.copy(id = "dav", type = RemoteServerType.WEBDAV)
    private fun song(owner: RemoteServerConfig, id: String) =
        Track("sub_${owner.id}_$id", "Song", "", "", "https://fixture.invalid/$id",
            sourceType = TrackSourceType.NAVIDROME_SUBSONIC, remoteServerId = owner.id, remoteSongId = id)
    private val first = song(a, "1")
    private val second = song(a, "2")
    private val other = song(b, "1")
    private val initial = PersistedAppState(remoteServers = listOf(a, b, dav))

    @Test fun stalePullAndLateAcknowledgementCannotUndoTheLastClick() {
        val pending = initial.editFavorite(first, true).editFavorite(second, true)
            .editFavorite(first, false).editFavorite(other, true)
        val merged = pending.mergeFavorites(a.id, setOf("1", "3"))
        assertEquals(setOf(second.stableKey, song(a, "3").stableKey, other.stableKey), merged.favoriteKeys)
        assertSame(merged, merged.ackFavorite(first.stableKey, true))
        assertEquals(mapOf(first.stableKey to false, second.stableKey to true, other.stableKey to true),
            merged.pendingFavorites)
        val confirmed = merged.ackFavorite(first.stableKey, false)
        assertEquals(mapOf(second.stableKey to true, other.stableKey to true), confirmed.pendingFavorites)
        assertEquals(merged.favoriteKeys, confirmed.favoriteKeys)
        assertTrue(first.stableKey in confirmed.mergeFavorites(a.id, setOf("1")).favoriteKeys)
    }

    @Test fun onlyAnActiveNavidromeOwnerCanQueueWrites() {
        val local = Track("local", "Local", "", "", "content://media/1")
        val file = local.copy(sourceType = TrackSourceType.WEBDAV, remoteServerId = dav.id)
        val saved = initial.editFavorite(local, true).editFavorite(file, true)
        assertTrue(saved.pendingFavorites.isEmpty())
        assertEquals(setOf(local.stableKey, file.stableKey), saved.favoriteKeys)
        assertSame(saved, saved.mergeFavorites(dav.id, setOf("1")))
        for (servers in listOf(emptyList(), listOf(a.copy(enabled = false)), listOf(a, a))) {
            val inactive = saved.copy(remoteServers = servers)
            assertSame(inactive, inactive.editFavorite(first, true))
            assertSame(inactive, inactive.mergeFavorites(a.id, setOf("1")))
        }
    }

    @Test fun pendingRemovalSurvivesSignOutAndOnlyReattachesToTheVerifiedAccount() {
        val changed = initial.editFavorite(first, false).editFavorite(other, true)
        val detached = AccountIsolation.detach(changed, a.id)
        assertEquals(mapOf(other.stableKey to true), detached.pendingFavorites)
        assertEquals(mapOf(first.stableKey to false), detached.detachedLibraries.single().pendingFavorites)
        assertSame(detached, detached.mergeFavorites(a.id, setOf("1")))
        val stranger = AccountIsolation.restoreVerified(detached, a.copy(id = "new", username = "other"))
        assertEquals(detached.pendingFavorites, stranger.pendingFavorites)
        val reattached = AccountIsolation.restoreVerified(stranger, a.copy(id = "fresh"))
        assertEquals(changed.pendingFavorites, reattached.pendingFavorites)
        assertEquals(changed.favoriteKeys, reattached.mergeFavorites(a.id, setOf("1")).favoriteKeys)
    }

    @Test fun catalogAndOfflineEditsRemainConsistentAfterRestart() = runBlocking {
        val repo = repository()
        repo.loadWithMeta()
        repo.updateLightState { initial.editFavorite(first, true).editFavorite(second, false) }
        val ticket = requireNotNull(repo.beginCatalogSync(a))
        val complete = CatalogResult.Complete(listOf(first, second))
        val saved = requireNotNull(repo.commitCatalog(ticket, complete, setOf("2")))
        val restored = repository().loadWithMeta().state
        assertEquals(setOf(first.stableKey), restored.favoriteKeys)
        assertEquals(mapOf(first.stableKey to true, second.stableKey to false), restored.pendingFavorites)
        assertEquals(saved.remoteTracksCache.map { it.stableKey }, restored.remoteTracksCache.map { it.stableKey })
        repo.updateLightState { it.ackFavorite(first.stableKey, true) }
        assertEquals(mapOf(second.stableKey to false), repository().loadWithMeta().state.pendingFavorites)
    }

    @Test fun diskFailureDuringAcknowledgementKeepsTheDurableIntent() = runBlocking {
        var full = false
        val repo = repository { if (full && it == marker) throw IOException("Full") }
        repo.loadWithMeta()
        val saved = repo.updateLightState { initial.editFavorite(first, true) }
        val previous = marker.readBytes()
        full = true
        assertEquals(saved, repo.updateLightState { it.ackFavorite(first.stableKey, true) })
        assertFalse(repo.isWritable)
        assertArrayEquals(previous, marker.readBytes())
        assertEquals(saved, repository().loadWithMeta().state)
    }

    @Test fun oldDataHasNoImplicitWritesAndUrlKeysAreProtectedAcrossDetachment() {
        val json = """{"favoriteKeys":["old"],"detachedLibraries":[{"serverId":"s","fingerprint":"f"}]}"""
        val old = Json.decodeFromString<PersistedAppState>(json)
        assertTrue(old.pendingFavorites.isEmpty())
        assertTrue(old.detachedLibraries.single().pendingFavorites.isEmpty())
        val pending = initial.editFavorite(song(a, "https://private.invalid/secret"), false)
        for (state in listOf(pending, AccountIsolation.detach(pending, a.id))) {
            val hidden = StateRedaction.redact(state)
            assertFalse(hidden.state.toString().contains("private.invalid"))
            assertEquals(state, StateRedaction.restore(hidden.state, hidden.secrets))
        }
    }
}
