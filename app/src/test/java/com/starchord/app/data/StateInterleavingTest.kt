package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.model.UserPlaylist
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator

class StateInterleavingTest {
    @get:Rule val temp = TemporaryFolder()
    private val files by lazy { temp.newFolder("files") }
    private val storage by lazy { temp.newFolder("state") }
    private val audio by lazy { temp.newFolder("audio") }
    private val marker get() = File(storage, "starchord_v4/current.json")
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val keep = UserPlaylist("keep", "Original", listOf("old"))

    private fun repository(beforeReplace: (File) -> Unit = {}) =
        AppStateRepository(files, storage, audio, AesStateCipher { key }, beforeReplace = beforeReplace)

    private suspend fun assertRestart(expected: PersistedAppState) {
        val reopened = repository()
        assertEquals(LoadedAppState(expected, StorageStatus.READY), reopened.loadWithMeta())
        assertEquals(expected.copy(remoteTracksCache = emptyList()), reopened.committedLight)
    }

    @Test fun parallelCreateRenameDeleteAndDownloadsRetainEveryIndependentEdit() = runBlocking {
        val repo = repository()
        assertEquals(StorageStatus.FIRST_RUN, repo.loadWithMeta().status)
        val numbers = 1..6
        repo.editPlaylists { listOf(keep) + numbers.map { UserPlaylist("remove-$it", "Remove") } }
        val go = CompletableDeferred<Unit>()
        val edits = numbers.map { n ->
            async(start = CoroutineStart.UNDISPATCHED) {
                go.await()
                repo.editPlaylists { it + UserPlaylist("p-$n", "Draft") }
                repo.editPlaylists { list ->
                    list.map { if (it.id == "p-$n") it.copy(name = "Final $n") else it }
                }
                repo.editPlaylists { list -> list.filterNot { it.id == "remove-$n" } }
            }
        }
        val downloads = numbers.map { n ->
            async(start = CoroutineStart.UNDISPATCHED) {
                go.await()
                repo.updateLightState { it.copy(explicitOfflineTrackKeys = it.explicitOfflineTrackKeys + "d-$n") }
            }
        }
        go.complete(Unit)
        edits.awaitAll()
        downloads.awaitAll()
        val saved = repo.committedLight
        val expected = listOf(keep) + numbers.map { UserPlaylist("p-$it", "Final $it") }
        assertEquals(expected, saved.playlists.sortedBy { it.id })
        assertEquals(numbers.map { "d-$it" }.toSet(), saved.explicitOfflineTrackKeys)
        assertRestart(saved)
    }

    @Test fun readersSeeOnlyThePreviousCommitUntilTheNewIndexIsInstalled() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val repo = repository { file ->
            if (file == marker && marker.exists()) {
                entered.complete(Unit)
                check(release.await(30, TimeUnit.SECONDS))
            }
        }
        repo.loadWithMeta()
        repo.editPlaylists { listOf(keep) }
        val old = repo.committedLight
        val bytes = marker.readBytes()
        val added = UserPlaylist("new", "New")
        val edit = async { repo.editPlaylists { it + added } }
        try {
            withTimeout(15_000) { entered.await() }
            assertEquals(old, repo.committedLight)
            assertArrayEquals(bytes, marker.readBytes())
        } finally {
            release.countDown()
        }
        assertEquals(listOf(keep, added), edit.await())
        assertEquals(listOf(keep), old.playlists)
        assertEquals(listOf(keep, added), repo.committedLight.playlists)
        assertRestart(old.copy(playlists = listOf(keep, added)))
    }

    @Test fun migrationFollowedByEditsCannotBeOverwrittenByStaleStartupRepair() = runBlocking {
        val owner = RemoteServerConfig("s", "Library", RemoteServerType.WEBDAV, "https://fixture.invalid")
        val track = Track("song", "Title", "Artist", "Album", "https://fixture.invalid/song.flac",
            sourceType = TrackSourceType.WEBDAV, remoteServerId = owner.id)
        val original = PersistedAppState(
            playlists = listOf(keep), remoteServers = listOf(owner), remoteTracksCache = listOf(track),
            favoriteKeys = setOf(track.stableKey), lastPositionMs = 1234L
        )
        File(files, "vinyl_hifi_state_v2.json").writeText(Json.encodeToString(original))
        val repo = repository()
        val loaded = repo.loadWithMeta().state
        assertEquals(original, loaded)
        assertEquals(original.copy(remoteTracksCache = emptyList()), repo.committedLight)
        val added = UserPlaylist("p", "After migration", listOf(track.stableKey))
        repo.editPlaylists { it + added }
        repo.updateLightState { it.copy(explicitOfflineTrackKeys = it.explicitOfflineTrackKeys + track.stableKey) }
        assertFalse(repo.repairOnStartup(loaded, loaded.copy(playlists = emptyList()), emptyList()))
        val expected = original.copy(playlists = listOf(keep, added), explicitOfflineTrackKeys = setOf(track.stableKey))
        assertEquals(expected.copy(remoteTracksCache = emptyList()), repo.committedLight)
        assertRestart(expected)
    }

    @Test fun rejectedDeletionReportsLastSavedListAndFreezesUntilReload() = runBlocking {
        var full = false
        val repo = repository { if (it == marker && full) throw IOException("Full") }
        assertTrue(repo.editPlaylists { error("before load") }.isEmpty())
        repo.loadWithMeta()
        repo.editPlaylists { listOf(keep) }
        val before = repo.updateLightState { it.copy(explicitOfflineTrackKeys = setOf("download")) }
        val bytes = marker.readBytes()
        full = true
        assertEquals(listOf(keep), repo.editPlaylists { emptyList() })
        assertEquals(StorageStatus.UNAVAILABLE, repo.failure.value)
        assertEquals(before, repo.committedLight)
        assertArrayEquals(bytes, marker.readBytes())
        full = false
        assertEquals(listOf(keep), repo.editPlaylists { error("frozen") })
        assertEquals(before, repo.loadWithMeta().state)
        assertTrue(repo.editPlaylists { emptyList() }.isEmpty())
        assertRestart(before.copy(playlists = emptyList()))
    }
}
