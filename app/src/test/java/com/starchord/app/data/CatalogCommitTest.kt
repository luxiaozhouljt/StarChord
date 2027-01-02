package com.starchord.app.data

import com.starchord.app.core.library.TrackLibraryEngine
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.model.UserPlaylist
import com.starchord.app.core.remote.SubsonicScanStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import javax.crypto.KeyGenerator

/** Real encrypted snapshots in a disposable directory. No Android account or network is used. */
class CatalogCommitTest {
    @get:Rule val folder = TemporaryFolder()
    private val files by lazy { folder.newFolder("files") }
    private val store by lazy { folder.newFolder("state") }
    private val audio by lazy { folder.newFolder("offline") }
    private val marker get() = File(store, "starchord_v4/current.json")
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private var failCommit = false
    private fun repository() = AppStateRepository(files, store, audio, AesStateCipher { key }, beforeReplace = {
        if (failCommit && it == marker) throw IOException("No space left on device")
    })

    private val a = RemoteServerConfig(
        "a", "A", RemoteServerType.NAVIDROME_SUBSONIC, "https://a.invalid", "one", "fixture-A"
    )
    private val b = a.copy(id = "b", name = "B", baseUrl = "https://b.invalid", username = "two")
    private fun song(owner: RemoteServerConfig, id: String) = Track(
        id = "sub_${owner.id}_$id", title = "Song $id", artist = "Artist", album = "Album",
        uri = "${owner.baseUrl}/rest/stream.view?id=$id", sourceType = TrackSourceType.NAVIDROME_SUBSONIC,
        remoteServerId = owner.id, remoteSongId = id
    )

    // Same song ID and metadata on both servers must survive the merge as two independent entries.
    private val oldA = song(a, "old")
    private val oldB = song(b, "old")
    private val newA = song(a, "new")
    private val newB = song(b, "new")
    private val local = Track("local", "Local", "", "", "content://audio/1")
    private val playlist = UserPlaylist("local", "Local", listOf(local.stableKey), listOf(local))
    private val initialFavorites = setOf(local.stableKey, oldA.stableKey, oldB.stableKey)
    private fun complete(vararg tracks: Track) = CatalogResult.Complete(tracks.toList())

    private suspend fun opened(): AppStateRepository {
        val repo = repository()
        assertEquals(StorageStatus.FIRST_RUN, repo.loadWithMeta().status)
        repo.updateLightState {
            it.copy(
                remoteServers = listOf(a, b), favoriteKeys = initialFavorites, playlists = listOf(playlist),
                queueTrackKeys = listOf(local.stableKey), queueTracks = listOf(local),
                currentTrackKey = local.stableKey, explicitOfflineTrackKeys = setOf(oldA.stableKey)
            )
        }
        assertTrue(repo.saveRemoteCatalog(listOf(oldA, oldB)))
        return repo
    }

    private suspend fun restart(): PersistedAppState {
        val loaded = repository().loadWithMeta()
        assertEquals(StorageStatus.READY, loaded.status)
        return loaded.state
    }

    private fun assertTracks(state: PersistedAppState, vararg expected: Track) {
        // Authenticated URIs are deliberately regenerated when reading snapshots.
        assertEquals(expected.map { it.stableKey }.sorted(), state.remoteTracksCache.map { it.stableKey }.sorted())
    }

    private val status = SubsonicScanStatus(false, 1, 1, "2026-12-26T02:15:00.123456Z")

    @Test fun onlyVerifiedAccountCanReuseTheCatalogAfterRestartAndStillMergeStars() = runBlocking {
        val repo = opened()
        val first = requireNotNull(repo.beginCatalogSync(a))
        assertNull(repo.reusableCatalog(first, status))
        val verified = complete(oldA).checkScanWindow(status, status) as CatalogResult.Complete
        requireNotNull(repo.commitCatalog(first, verified))
        repo.updateLightState { it.copy(lastPositionMs = 3200) }

        val fresh = repository()
        val loaded = fresh.loadWithMeta().state
        val ticket = requireNotNull(fresh.beginCatalogSync(a))
        val other = requireNotNull(fresh.beginCatalogSync(b))
        assertNull(fresh.reusableCatalog(other, status))
        for (changed in listOf(null, status.copy(scanning = true), status.copy(scanFailed = true), status.copy(count = 2),
            status.copy(lastScan = "2026-12-27T02:15:00Z"), status.copy(folderCount = 2))) {
            assertNull(fresh.reusableCatalog(ticket, changed))
        }
        val hit = requireNotNull(fresh.reusableCatalog(ticket, status))
        assertEquals(listOf(oldA.stableKey), hit.tracks.map { it.stableKey })
        val saved = requireNotNull(fresh.commitCatalog(ticket, hit, emptySet()))
        assertTrue(saved.remoteTracksCache === loaded.remoteTracksCache)
        assertEquals(setOf(oldB.stableKey, local.stableKey), saved.favoriteKeys)
        assertEquals(3200L, saved.lastPositionMs)
        assertNull(fresh.reusableCatalog(ticket, status))
        assertTracks(restart(), oldA, oldB)
    }

    @Test fun unchangedSnapshotCanBeReadTwiceWithoutCopyingOrLettingACallerModifyIt() = runBlocking {
        val repo = opened()
        val first = requireNotNull(repo.beginCatalogSync(a))
        val verified = complete(oldA).checkScanWindow(status, status) as CatalogResult.Complete
        requireNotNull(repo.commitCatalog(first, verified))
        val ticket = requireNotNull(repo.beginCatalogSync(a))
        val songs = requireNotNull(repo.reusableCatalog(ticket, status)).tracks
        repo.updateLightState { it.copy(lastPositionMs = 4500) }
        val again = requireNotNull(repo.reusableCatalog(ticket, status))
        assertTrue(songs === again.tracks)
        assertTrue(runCatching { (songs as MutableList<Track>).clear() }.isFailure)
        val committed = requireNotNull(repo.commitCatalog(ticket, again))
        assertTracks(committed, oldA, oldB)
        assertEquals(4500L, committed.lastPositionMs)
    }

    @Test fun missingOrUnreliableScanInformationNeverAuthorizesReuse() = runBlocking {
        val repo = opened()
        for (probe in listOf(status.copy(lastScan = ""), status.copy(lastScan = "unknown"),
            status.copy(lastScan = "0001-01-01T00:00:00Z"), status.copy(count = 2), status.copy(count = 0))) {
            val first = requireNotNull(repo.beginCatalogSync(a))
            val outcome = complete(oldA).checkScanWindow(probe, probe) as CatalogResult.Complete
            requireNotNull(repo.commitCatalog(first, outcome))
            assertNull(repo.reusableCatalog(requireNotNull(repo.beginCatalogSync(a)), probe))
        }
    }

    @Test fun accountChangesAndUnverifiedRefreshesInvalidateThePreviousVersion() = runBlocking {
        val repo = opened()
        suspend fun save(result: CatalogResult.Complete) =
            requireNotNull(repo.commitCatalog(requireNotNull(repo.beginCatalogSync(a)), result))
        val verified = complete(newA).checkScanWindow(status, status) as CatalogResult.Complete
        save(verified)
        save(complete(oldA))
        assertNull(repo.reusableCatalog(requireNotNull(repo.beginCatalogSync(a)), status))
        save(verified)
        val moved = a.copy(baseUrl = "https://moved.invalid", password = "updated")
        requireNotNull(repo.changeAccount(AccountChange(a, moved, verified = true)))
        val fresh = repository()
        fresh.loadWithMeta()
        assertNull(fresh.reusableCatalog(requireNotNull(fresh.beginCatalogSync(moved)), status))
    }

    @Test fun staleAndDamagedVersionFilesLeaveTheLibraryReadableAndRequireARefresh() = runBlocking {
        val repo = opened()
        val verified = complete(newA).checkScanWindow(status, status) as CatalogResult.Complete
        requireNotNull(repo.commitCatalog(requireNotNull(repo.beginCatalogSync(a)), verified))
        val versions = File(store, "catalog-versions.json")
        val previous = versions.readText()
        assertFalse(previous.contains("\"${a.username}\""))
        assertFalse(previous.contains(a.baseUrl))
        val renamed = a.copy(name = "Changed")
        requireNotNull(repo.changeAccount(AccountChange(a, renamed, verified = true)))
        assertNull(repo.reusableCatalog(requireNotNull(repo.beginCatalogSync(renamed)), status))
        for (bad in listOf(previous, "truncated")) {
            versions.writeText(bad)
            val fresh = repository()
            val loaded = fresh.loadWithMeta()
            assertEquals(StorageStatus.READY, loaded.status)
            assertTracks(loaded.state, newA, oldB)
            assertNull(fresh.reusableCatalog(requireNotNull(fresh.beginCatalogSync(renamed)), status))
        }
    }

    @Test fun derivedLibraryKeepsSameEndpointAndSongIdUnderIndependentServerRecords() {
        val sameHost = song(b.copy(baseUrl = a.baseUrl), "new")
        assertEquals(newA.uri, sameHost.uri)
        assertEquals(newA.remoteSongId, sameHost.remoteSongId)
        val duplicate = newA.copy(uri = newA.uri + "&s=fixture")
        for (input in listOf(listOf(newA, sameHost, duplicate), listOf(sameHost, duplicate, newA))) {
            val visible = TrackLibraryEngine.deduplicate(input)
            assertEquals(2, visible.size)
            assertEquals(setOf(newA.stableKey, sameHost.stableKey), visible.map { it.stableKey }.toSet())
        }
    }

    @Test fun changingScanWindowOrLosingTheFinalStatusInvalidatesTheSnapshot() {
        val stable = SubsonicScanStatus(scanning = false, count = 1, folderCount = 1, lastScan = "first")
        val scanning = stable.copy(scanning = true)
        val result = complete(newA)
        val invalidEnds = listOf(
            null, scanning, stable.copy(scanFailed = true), stable.copy(count = 2), stable.copy(folderCount = 2),
            stable.copy(lastScan = "second")
        )
        for (after in invalidEnds) {
            assertTrue(result.checkScanWindow(stable, after) is CatalogResult.Partial)
        }
        assertTrue(result.checkScanWindow(scanning, stable) is CatalogResult.Partial)
        assertTrue(result.checkScanWindow(null, stable) is CatalogResult.Partial)
        assertTrue(result.checkScanWindow(null, scanning) is CatalogResult.Partial)
        assertTrue(complete().checkScanWindow(stable, stable.copy(count = 0)) is CatalogResult.Partial)
    }

    @Test fun stableWindowPreservesTheActualOutcomeAndSupportsServersWithoutScanStatus() {
        val stable = SubsonicScanStatus(scanning = false, count = 1)
        val snapshot = complete(oldA)
        assertEquals(snapshot, snapshot.checkScanWindow(stable, stable))
        assertEquals(snapshot, snapshot.checkScanWindow(null, null))
        val failed = CatalogResult.Failed("fixture failed")
        val partial = CatalogResult.Partial("fixture short read")
        assertEquals(failed, failed.checkScanWindow(stable, stable))
        assertEquals(partial, partial.checkScanWindow(stable, stable))
    }

    @Test fun reverseCompletionMergesAgainstLatestLibraryAndInterveningLocalEdits() = runBlocking {
        val repo = opened()
        val ticketA = requireNotNull(repo.beginCatalogSync(a))
        val releaseA = CompletableDeferred<Unit>()
        val late = async(start = CoroutineStart.UNDISPATCHED) {
            releaseA.await()
            requireNotNull(repo.commitCatalog(ticketA, complete(newA), setOf("new")))
        }
        val ticketB = requireNotNull(repo.beginCatalogSync(b))
        val first = requireNotNull(repo.commitCatalog(ticketB, complete(newB), setOf("new")))
        assertTracks(first, oldA, newB)
        assertEquals(setOf(local.stableKey, oldA.stableKey, newB.stableKey), first.favoriteKeys)

        val renamed = playlist.copy(name = "Updated locally")
        repo.updateLightState {
            it.copy(
                playlists = listOf(renamed), lastPositionMs = 4321L,
                explicitOfflineTrackKeys = it.explicitOfflineTrackKeys + newB.stableKey
            )
        }
        releaseA.complete(Unit)
        for (state in listOf(late.await(), restart())) {
            assertTracks(state, newA, newB)
            assertEquals(setOf(local.stableKey, newA.stableKey, newB.stableKey), state.favoriteKeys)
            assertEquals(setOf(oldA.stableKey, newB.stableKey), state.explicitOfflineTrackKeys)
            assertEquals(listOf(renamed), state.playlists)
            assertEquals(local.stableKey, state.currentTrackKey)
            assertEquals(4321L, state.lastPositionMs)
        }
    }

    @Test fun concurrentCommitsRetainBothServerSlicesAndExistingFavorites() = runBlocking {
        val repo = opened()
        val ready = CompletableDeferred<Unit>()
        val tasks = listOf(a to newA, b to newB).map { (owner, track) ->
            val ticket = requireNotNull(repo.beginCatalogSync(owner))
            async(start = CoroutineStart.UNDISPATCHED) {
                ready.await()
                requireNotNull(repo.commitCatalog(ticket, complete(track)))
            }
        }
        ready.complete(Unit)
        tasks.awaitAll()
        val latest = restart()
        assertTracks(latest, newA, newB)
        assertEquals(initialFavorites, latest.favoriteKeys)
    }

    @Test fun newerRequestSupersedesOlderOneAndOnlyOneCommitIsAllowed() = runBlocking {
        val repo = opened()
        val first = requireNotNull(repo.beginCatalogSync(a))
        val second = requireNotNull(repo.beginCatalogSync(a))
        assertNull(repo.commitCatalog(first, complete(), emptySet()))
        assertTracks(requireNotNull(repo.commitCatalog(second, complete(newA))), newA, oldB)
        val committed = marker.readBytes()
        assertNull(repo.commitCatalog(second, complete(), emptySet()))
        assertArrayEquals(committed, marker.readBytes())
        assertTracks(restart(), newA, oldB)
    }

    @Test fun abandonedTicketCannotPublishOrRevokeANewerRetry() = runBlocking {
        val repo = opened()
        val abandoned = requireNotNull(repo.beginCatalogSync(a))
        repo.finishCatalogSync(abandoned)
        assertNull(repo.commitCatalog(abandoned, complete(), emptySet()))
        val retry = requireNotNull(repo.beginCatalogSync(a))
        repo.finishCatalogSync(abandoned)
        assertTracks(requireNotNull(repo.commitCatalog(retry, complete(newA))), newA, oldB)
        assertTracks(restart(), newA, oldB)
    }

    @Test fun deletionCannotBeUndoneByLateNetworkCompletion() = runBlocking {
        val repo = opened()
        val old = requireNotNull(repo.beginCatalogSync(a))
        requireNotNull(repo.changeAccount(AccountChange(a, null, verified = false)))
        val committed = marker.readBytes()
        assertNull(repo.beginCatalogSync(a))
        assertNull(repo.commitCatalog(old, complete(newA), setOf("new")))
        assertArrayEquals(committed, marker.readBytes())
        val restored = restart()
        assertTracks(restored, oldB)
        assertEquals(listOf(b), restored.remoteServers)
        assertEquals(setOf(local.stableKey, oldB.stableKey), restored.favoriteKeys)
        assertEquals(listOf(playlist), restored.playlists)
    }

    @Test fun returningToTheSameAccountIdStillRequiresAFreshRequest() = runBlocking {
        val repo = opened()
        val old = requireNotNull(repo.beginCatalogSync(a))
        requireNotNull(repo.changeAccount(AccountChange(a, null, verified = false)))
        val restored = requireNotNull(repo.changeAccount(AccountChange(null, a, verified = true)))
        assertEquals(a, restored.remoteServers.single { it.id == a.id })
        assertNull(repo.commitCatalog(old, complete(newA)))
        assertTracks(restart(), oldB)
        val fresh = requireNotNull(repo.beginCatalogSync(a))
        requireNotNull(repo.commitCatalog(fresh, complete(newA)))
        assertTracks(restart(), newA, oldB)
    }

    @Test fun sameServerIdAfterVerifiedMoveDoesNotAuthorizeOldEndpointResults() = runBlocking {
        val repo = opened()
        val old = requireNotNull(repo.beginCatalogSync(a))
        val moved = a.copy(baseUrl = "https://moved.invalid")
        requireNotNull(repo.changeAccount(AccountChange(a, moved, verified = true)))
        assertNull(repo.beginCatalogSync(a))
        assertNull(repo.commitCatalog(old, complete(newA)))
        assertTracks(restart(), oldA, oldB)
        val fresh = requireNotNull(repo.beginCatalogSync(moved))
        requireNotNull(repo.commitCatalog(fresh, complete(song(moved, "new"))))
        assertTracks(restart(), newA, oldB)
    }

    @Test fun changingAccountRejectsLateTracksAndStars() = runBlocking {
        val repo = opened()
        val old = requireNotNull(repo.beginCatalogSync(a))
        val account = a.copy(username = "replacement", password = "new-fixture")
        val switched = requireNotNull(repo.changeAccount(AccountChange(a, account, verified = true)))
        val replacement = switched.remoteServers.single { it.username == account.username }
        assertNotEquals(a.id, replacement.id)
        assertNull(repo.commitCatalog(old, complete(newA), setOf("new")))
        val restored = restart()
        assertTracks(restored, oldB)
        assertEquals(setOf(local.stableKey, oldB.stableKey), restored.favoriteKeys)
    }

    @Test fun reloadInvalidatesPreviousRequestsEvenWhenServersAreIdentical() = runBlocking {
        val repo = opened()
        val old = requireNotNull(repo.beginCatalogSync(a))
        assertEquals(StorageStatus.READY, repo.loadWithMeta().status)
        assertNull(repo.commitCatalog(old, complete(newA)))
        assertTracks(restart(), oldA, oldB)
        assertTrue(repo.isWritable)
    }

    @Test fun ordinaryEditsPreserveInFlightResultsButChangedCredentialsInvalidateOnlyTheirOwner() = runBlocking {
        val repo = opened()
        val ticketA = requireNotNull(repo.beginCatalogSync(a))
        val ticketB = requireNotNull(repo.beginCatalogSync(b))
        val renamed = b.copy(name = "New label")
        val rotated = a.copy(password = "updated-fixture")
        repo.updateLightState { it.copy(remoteServers = listOf(rotated, renamed)) }
        assertNull(repo.commitCatalog(ticketA, complete(newA)))
        requireNotNull(repo.commitCatalog(ticketB, complete(newB)))
        val saved = restart()
        assertTracks(saved, oldA, newB)
        assertEquals(listOf(rotated, renamed), saved.remoteServers)
    }

    @Test fun mixedOwnersOrDuplicateKeysCannotReplaceEvenPartOfAnExistingServer() = runBlocking {
        val repo = opened()
        val committed = marker.readBytes()
        assertNull(repo.beginCatalogSync(a.copy(enabled = false)))
        assertNull(repo.beginCatalogSync(a.copy(username = "someone-else")))
        val invalid = listOf(newB, local, newA.copy(sourceType = TrackSourceType.WEBDAV), newA.copy(title = "Duplicate"))
        for (unrelated in invalid) {
            val ticket = requireNotNull(repo.beginCatalogSync(a))
            assertNull(repo.commitCatalog(ticket, complete(newA, unrelated), setOf("new")))
        }
        assertTrue(repo.isWritable)
        assertArrayEquals(committed, marker.readBytes())
        val saved = restart()
        assertTracks(saved, oldA, oldB)
        assertEquals(initialFavorites, saved.favoriteKeys)
    }

    @Test fun confirmedEmptyLibraryClearsOnlyItsOwnSliceAndExplicitlyFetchedStars() = runBlocking {
        val repo = opened()
        val ticket = requireNotNull(repo.beginCatalogSync(a))
        val saved = requireNotNull(repo.commitCatalog(ticket, complete(), emptySet()))
        for (state in listOf(saved, restart())) {
            assertTracks(state, oldB)
            assertEquals(setOf(local.stableKey, oldB.stableKey), state.favoriteKeys)
            assertEquals(listOf(playlist), state.playlists)
            assertEquals(setOf(oldA.stableKey), state.explicitOfflineTrackKeys)
        }
    }

    @Test fun unchangedCatalogCanStillCommitAConfirmedFavoriteChange() = runBlocking {
        val repo = opened()
        val ticket = requireNotNull(repo.beginCatalogSync(a))
        requireNotNull(repo.commitCatalog(ticket, complete(oldA), emptySet()))
        val state = restart()
        assertTracks(state, oldA, oldB)
        assertEquals(setOf(local.stableKey, oldB.stableKey), state.favoriteKeys)
    }

    @Test fun failingCommitLeavesTheLastCompleteCatalogAndStarsTogetherAfterRestart() = runBlocking {
        val repo = opened()
        val trackFile = File(audio, "sample.exo").apply { writeText("fixture") }
        val last = restart()
        val committed = marker.readBytes()
        val ticket = requireNotNull(repo.beginCatalogSync(a))
        failCommit = true
        assertNull(repo.commitCatalog(ticket, complete(newA), setOf("new")))
        assertFalse(repo.isWritable)
        assertEquals(StorageStatus.UNAVAILABLE, repo.failure.value)
        assertArrayEquals(committed, marker.readBytes())
        assertEquals(last, restart())
        assertEquals("fixture", trackFile.readText())
    }
}
