package com.starchord.app.viewmodel

import com.starchord.app.core.library.RequestSequenceGuard
import com.starchord.app.core.library.TrackCatalog
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.model.UserPlaylist
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryUpdatesTest {
    private val state = MutableStateFlow(MusicUiState())
    private val updates = LibraryUpdates(state)
    private val local = Track("a", "Local", "", "", "content://fixture/a")
    private val remote = Track("b", "Remote", "", "", "https://fixture.invalid/b",
        sourceType = TrackSourceType.NAVIDROME_SUBSONIC, remoteServerId = "s", remoteSongId = "b")
    private val playlist = UserPlaylist("p", "New playlist", listOf(local.stableKey))

    @Test fun queuedLocalScanAndPlaylistEditReadThePublishedRemoteResult() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val sync = launch(start = CoroutineStart.UNDISPATCHED) {
            updates.publish { prior ->
                release.await()
                state.value = prior.copy(remoteTracks = listOf(remote))
            }
        }
        val scan = launch(start = CoroutineStart.UNDISPATCHED) {
            updates.publish { latest ->
                state.value = latest.copy(localTracks = listOf(local), catalog = TrackCatalog(listOf(local) + latest.remoteTracks))
            }
        }
        val edit = launch(start = CoroutineStart.UNDISPATCHED) {
            updates.publish { latest -> state.value = latest.copy(playlists = latest.playlists + playlist) }
        }
        assertFalse(scan.isCompleted)
        assertFalse(edit.isCompleted)
        release.complete(Unit)
        joinAll(sync, scan, edit)
        assertEquals(listOf(playlist), state.value.playlists)
        assertEquals(listOf(local, remote), state.value.allTracks)
    }

    @Test fun delayedRemotePublicationPreservesNewLocalTracksAndPlaylistEdits() = runBlocking {
        val fetched = CompletableDeferred<List<Track>>()
        val sync = launch(start = CoroutineStart.UNDISPATCHED) {
            val incoming = fetched.await()
            updates.publish { latest ->
                state.value = latest.copy(remoteTracks = incoming, catalog = TrackCatalog(latest.localTracks + incoming))
            }
        }
        updates.publish { state.value = it.copy(localTracks = listOf(local)) }
        updates.publish { state.value = it.copy(playlists = listOf(playlist)) }
        fetched.complete(listOf(remote))
        sync.join()
        assertEquals(listOf(local, remote), state.value.allTracks)
        assertEquals(listOf(playlist), state.value.playlists)
    }

    @Test fun invalidationWhileWaitingAndCancellationBothReleaseTheNextUpdate() = runBlocking {
        val guard = RequestSequenceGuard()
        val token = guard.nextToken()
        val cancelled = launch(start = CoroutineStart.UNDISPATCHED) {
            updates.publish { awaitCancellation() }
        }
        val stale = launch(start = CoroutineStart.UNDISPATCHED) {
            updates.publish({ guard.isCurrent(token) }) { error("stale result published") }
        }
        guard.invalidate()
        cancelled.cancelAndJoin()
        stale.join()
        updates.publish { state.value = it.copy(playlists = listOf(playlist)) }
        assertTrue(state.value.remoteTracks.isEmpty())
        assertEquals(listOf(playlist), state.value.playlists)
    }
}
