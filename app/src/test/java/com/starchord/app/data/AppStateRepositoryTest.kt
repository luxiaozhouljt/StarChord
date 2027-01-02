package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.model.UserPlaylist
import com.starchord.app.core.remote.SubsonicProtocol
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.KeyStoreException
import javax.crypto.KeyGenerator

class AppStateRepositoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val files by lazy { folder.newFolder("files") }
    private val audio by lazy { folder.newFolder("audio_cache") }
    private val noBackup by lazy { folder.newFolder("no_backup") }
    private val store get() = File(noBackup, "starchord_v4")
    private val legacy get() = File(files, "vinyl_hifi_state_v2.json")
    private val light get() = File(files, "starchord_state_v3.json")
    private val catalog get() = File(files, "starchord_remote_catalog_v3.json")
    private val marker get() = File(store, "current.json")
    private val archive get() = File(store, "migration.bin")
    private val json = Json { encodeDefaults = true }
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private var locked = false
    private var now = 100L
    private val cipher = AesStateCipher {
        if (locked) throw KeyStoreException("Unavailable")
        key
    }
    private val remote = RemoteServerConfig(
        "server", "Library", RemoteServerType.WEBDAV, "https://music.invalid", "sample-user", "fixture-pw"
    )
    private val song = Track(
        "song", "title", "artist", "album", "https://music.invalid/song?token=fixture-stream",
        artworkUri = "https://music.invalid/art?token=fixture-art", sourceType = TrackSourceType.WEBDAV,
        remoteServerId = remote.id
    )
    private val playlist = UserPlaylist("pl", "保留歌单", listOf(song.stableKey), listOf(song))
    private val state = PersistedAppState(
        queueTracks = listOf(song), queueTrackKeys = listOf(song.stableKey),
        favoriteKeys = setOf(song.stableKey), currentTrackKey = song.stableKey, lastPositionMs = 1200L,
        explicitOfflineTrackKeys = setOf(song.stableKey), playlists = listOf(playlist),
        remoteServers = listOf(remote), remoteTracksCache = listOf(song),
        customLyricsByTrackKey = mapOf(song.stableKey to "本地歌词")
    )

    private fun repo(
        beforeReplace: (File) -> Unit = {},
        sync: (File) -> Unit = {}
    ) = AppStateRepository(files, noBackup, audio, cipher, { now }, beforeReplace, sync)

    @Test fun aLargeSparseCatalogUsesLessSpaceAndRestoresEveryField() {
        val tracks = List(256) { i ->
            song.copy(id = "song-$i", title = "测试 $i", uri = "https://music.invalid/$i?token=fixture-stream",
                durationMs = 169000L, fileSuffix = "flac", bitrateKbps = 1647,
                sampleRateHz = 44100, bitDepth = 24, year = if (i % 2 == 0) 0 else 2001)
        }
        val saved = state.copy(remoteTracksCache = tracks)
        val snapshots = StateSnapshotStore(store, cipher, {}, {})
        val result = snapshots.commit(null, saved, lightChanged = true, catalogChanged = true)
        val bytes = File(store, result.catalog + ".part").readBytes()
        val catalog = PersistedAppState(remoteTracksCache = tracks)
        val full = json.encodeToString(StateRedaction.redact(catalog, listOf(remote)).state)
        assertTrue("catalog bytes: ${bytes.size}", bytes.size < full.encodeToByteArray().size)
        assertFalse(bytes.decodeToString().contains("fixture-stream"))
        assertEquals(saved, StateSnapshotStore(store, cipher, {}, {}).read(result))
    }

    private fun v3() {
        light.writeText(json.encodeToString(state.copy(remoteTracksCache = emptyList())))
        catalog.writeText("""{"tracks":${json.encodeToString(listOf(song))}}""")
    }

    private fun index() = json.decodeFromString<StateIndex>(marker.readText())
    private fun sentinel(): File = File(audio, "download.exo").apply { writeText("do not delete") }

    private suspend fun assertFrozen(repository: AppStateRepository) {
        assertFalse(repository.isWritable)
        assertTrue(repository.failure.value!!.readOnly)
        repository.updateLightState { error("read-only mutation") }
        assertFalse(repository.saveRemoteCatalog(emptyList()))
        repository.withVerifiedOfflineKeys { error("read-only cleanup") }
    }

    private fun assertProtected() {
        folder.root.walkTopDown().filter { it.isFile }.forEach {
            val contents = it.readBytes().decodeToString()
            for (value in listOf("fixture-pw", "sample-user", "fixture-stream", "fixture-art", "music.invalid")) {
                assertFalse("unprotected data in ${it.name}", contents.contains(value))
            }
        }
    }

    @Test fun firstLaunchIsDistinctFromAValidEmptyState() = runBlocking {
        val r = repo()
        r.updateLightState { error("mutation before load") }
        assertEquals(StorageStatus.FIRST_RUN, r.loadWithMeta().status)
        r.withVerifiedOfflineKeys { error("cleanup on first run") }
        assertFalse(marker.exists())
        assertTrue(r.saveRemoteCatalog(emptyList()))
        assertEquals(LoadedAppState(PersistedAppState(), StorageStatus.READY), repo().loadWithMeta())
        r.withVerifiedOfflineKeys { error("cleanup with empty ownership") }
    }

    @Test fun orphanedAudioOrCatalogIsNeverAFirstRun() = runBlocking {
        val span = sentinel()
        val r = repo()
        assertEquals(StorageStatus.CORRUPT, r.loadWithMeta().status)
        assertFrozen(r)
        catalog.writeText("""{"tracks":[]}""")
        assertEquals(StorageStatus.CORRUPT, r.loadWithMeta().status)
        assertFrozen(r)
        assertEquals("do not delete", span.readText())
        assertFalse(marker.exists())
    }

    @Test fun v2RestoresExactLibraryAndProtectsAllOldAtomicSiblings() = runBlocking {
        val old = json.encodeToString(state)
        File(files, legacy.name + ".bak").writeText(old)
        legacy.writeText(old.take(40))
        File(files, legacy.name + ".new").writeText(old.take(60))
        val span = sentinel()
        assertEquals(LoadedAppState(state, StorageStatus.READY), repo().loadWithMeta())
        assertTrue(files.list()!!.isEmpty())
        assertTrue(archive.exists())
        assertEquals(state, repo().loadWithMeta().state)
        assertEquals("do not delete", span.readText())
        assertProtected()
    }

    @Test fun upgradeFrom493KeepsPlaylistOrderFavoritesAndCatalogOnReopen() = runBlocking {
        for (file in listOf(light, catalog)) {
            val sample = AppStateRepositoryTest::class.java.getResource("/upgrade/v493/${file.name}")
            file.writeBytes(requireNotNull(sample).readBytes())
        }
        var partWrites = 0
        fun openRepository() = repo(beforeReplace = { if (it.extension == "part") partWrites++ })

        val migrated = openRepository().loadWithMeta()
        assertEquals(StorageStatus.READY, migrated.status)
        assertEquals(2, partWrites)
        val saved = migrated.state
        assertFalse(saved.automaticUpdateChecks)
        val server = saved.remoteServers.single()
        assertEquals(RemoteServerType.WEBDAV, server.type)
        assertEquals("http://127.0.0.1:18762", server.baseUrl)
        assertFalse(server.allowLocalHttp)
        val tracks = saved.remoteTracksCache
        assertEquals(listOf("Alpha", "Bravo", "Cedar", "Delta"), tracks.map { it.title }.sorted())
        assertTrue(tracks.all { it.remoteServerId == server.id && it.sourceType == TrackSourceType.WEBDAV })
        val keys = tracks.associate { it.title to it.stableKey }
        val mix = saved.playlists.single()
        assertEquals("StarMix", mix.name)
        assertEquals(listOf("Cedar", "Alpha", "Bravo").map { keys.getValue(it) }, mix.trackKeys)
        assertEquals(mix.trackKeys, mix.importedTracks.map { it.stableKey })
        assertEquals(setOf(keys.getValue("Alpha")), saved.favoriteKeys)
        assertFalse(light.exists())
        assertFalse(catalog.exists())

        partWrites = 0
        assertEquals(migrated, openRepository().loadWithMeta())
        assertEquals(0, partWrites)
    }

    @Test fun onlyAnExplicitChoiceEnablesAutomaticChecksAndItSurvivesRestart() = runBlocking {
        val repository = repo()
        assertFalse(repository.loadWithMeta().state.automaticUpdateChecks)
        repository.updateLightState { state.copy(lastUpdateCheckMs = 123L) }
        assertFalse(repo().loadWithMeta().state.automaticUpdateChecks)
        repository.updateLightState { it.copy(automaticUpdateChecks = true) }
        val reopened = repo()
        assertTrue(reopened.loadWithMeta().state.automaticUpdateChecks)
        reopened.updateLightState { it.copy(automaticUpdateChecks = false) }
        assertEquals(state.copy(lastUpdateCheckMs = 123L, remoteTracksCache = emptyList()), repo().loadWithMeta().state)
    }

    @Test fun splitMigrationAndProgressSavesKeepOneUnchangedCatalog() = runBlocking {
        v3()
        val r = repo()
        assertEquals(state, r.loadWithMeta().state)
        val original = index()
        repeat(4) { r.updateLightState { it.copy(lastPositionMs = it.lastPositionMs + 1) } }
        assertEquals(original.catalog, index().catalog)
        assertEquals(3, store.listFiles()!!.count { it.extension == "part" })
        assertEquals(state.copy(lastPositionMs = 1204L), repo().loadWithMeta().state)
        assertProtected()
    }

    @Test fun truncatedUnknownAndEmptyLegacyDataAreUntouched() = runBlocking {
        val span = sentinel()
        val raw = json.encodeToString(state)
        for (text in listOf(raw.dropLast(8), "", "{}", raw.dropLast(1) + ""","futureField":true}""")) {
            legacy.writeText(text)
            val r = repo()
            val loaded = r.loadWithMeta()
            assertEquals(StorageStatus.CORRUPT, loaded.status)
            if ("futureField" in text) assertEquals("保留歌单", loaded.state.playlists.single().name)
            assertFrozen(r)
            assertEquals(text, legacy.readText())
            assertFalse(marker.exists())
            assertEquals("do not delete", span.readText())
        }
    }

    @Test fun unreadableStateCanBeRetriedWithoutDefaultWriteBack() = runBlocking {
        assertTrue(light.mkdir())
        val r = repo()
        assertEquals(StorageStatus.UNAVAILABLE, r.loadWithMeta().status)
        assertFrozen(r)
        assertTrue(light.delete())
        v3()
        assertEquals(state, r.loadWithMeta().state)
        assertTrue(r.isWritable)
        assertNull(r.failure.value)
    }

    @Test fun corruptSplitCatalogLeavesBothOriginalsAndPlaylists() = runBlocking {
        v3()
        val original = light.readBytes()
        catalog.writeText("""{"tracks":[""")
        val r = repo()
        val loaded = r.loadWithMeta()
        assertEquals(StorageStatus.CORRUPT, loaded.status)
        assertEquals("保留歌单", loaded.state.playlists.single().name)
        assertFrozen(r)
        assertArrayEquals(original, light.readBytes())
        assertEquals("""{"tracks":[""", catalog.readText())
    }

    @Test fun noSpaceDuringMigrationNeverCommitsOrDeletesFiles() = runBlocking {
        v3()
        val old = light.readBytes()
        val tracks = catalog.readBytes()
        val span = sentinel()
        val r = repo(beforeReplace = { if (it == marker) throw IOException("No space left on device") })
        assertEquals(StorageStatus.UNAVAILABLE, r.loadWithMeta().status)
        assertFrozen(r)
        assertFalse(marker.exists())
        assertArrayEquals(old, light.readBytes())
        assertArrayEquals(tracks, catalog.readBytes())
        assertEquals("do not delete", span.readText())
        assertEquals(state, repo().loadWithMeta().state)
        assertProtected()
    }

    private class SimulatedExit : Error()

    @Test fun processExitBeforeCommitCanRetryFromOriginal() = runBlocking {
        v3()
        val bytes = light.readBytes()
        val r = repo(beforeReplace = { if (it == marker) throw SimulatedExit() })
        try {
            r.loadWithMeta()
            fail("expected interruption")
        } catch (_: SimulatedExit) {
            assertFalse(marker.exists())
        }
        assertArrayEquals(bytes, light.readBytes())
        assertEquals(state, repo().loadWithMeta().state)
        assertProtected()
    }

    @Test fun processExitAfterCommitFinishesOnlyMatchingLegacyCleanup() = runBlocking {
        v3()
        val r = repo(sync = { if (marker.exists()) throw SimulatedExit() })
        try {
            r.loadWithMeta()
            fail("expected interruption")
        } catch (_: SimulatedExit) {
            assertTrue(light.exists())
            assertTrue(marker.exists())
        }
        now += 8 * 86_400_000L
        assertEquals(state, repo().loadWithMeta().state)
        assertFalse(archive.exists())
        assertProtected()
        // Old version writes a different file after migration. Never silently discard it.
        val changed = json.encodeToString(state.copy(lastPositionMs = 888))
        light.writeText(changed)
        assertTrue(repo().loadWithMeta().status.readOnly)
        assertEquals(changed, light.readText())
    }

    @Test fun failedReadbackCannotPublishAMarker() = runBlocking {
        v3()
        val r = repo(sync = { dir ->
            dir.listFiles()!!.firstOrNull { it.extension == "part" }?.writeText("truncated")
        })
        assertEquals(StorageStatus.CORRUPT, r.loadWithMeta().status)
        assertFrozen(r)
        assertTrue(light.exists() && catalog.exists() && !marker.exists())
    }

    @Test fun keyUnavailableBeforeAndAfterMigrationAllowsExplicitRetry() = runBlocking {
        v3()
        val span = sentinel()
        val original = light.readBytes()
        val r = repo()
        locked = true
        assertEquals(StorageStatus.CREDENTIALS_LOCKED, r.loadWithMeta().status)
        assertFrozen(r)
        assertArrayEquals(original, light.readBytes())
        assertFalse(marker.exists())
        locked = false
        assertEquals(state, r.loadWithMeta().state)
        val current = marker.readBytes()
        locked = true
        val restored = repo()
        val loaded = restored.loadWithMeta()
        assertEquals(StorageStatus.CREDENTIALS_LOCKED, loaded.status)
        assertEquals("保留歌单", loaded.state.playlists.single().name)
        assertFalse(loaded.state.toString().contains("fixture-pw"))
        assertFrozen(restored)
        assertArrayEquals(current, marker.readBytes())
        assertEquals("do not delete", span.readText())
        locked = false
        assertEquals(state, restored.loadWithMeta().state)
        assertProtected()
    }

    @Test fun failedSaveNeverPublishesSpeculativeValuesOrTouchesAudio() = runBlocking {
        v3()
        val span = sentinel()
        var full = false
        val r = repo(beforeReplace = { if (full && it == marker) throw IOException("Full") })
        r.loadWithMeta()
        val old = marker.readBytes()
        full = true
        val result = r.updateLightState { it.copy(playlists = emptyList(), lastPositionMs = 2) }
        assertEquals(state.copy(remoteTracksCache = emptyList()), result)
        assertArrayEquals(old, marker.readBytes())
        assertFrozen(r)
        assertEquals("do not delete", span.readText())
        assertEquals(state, r.loadWithMeta().state)
        assertProtected()
    }

    @Test fun previousSnapshotIsForReadOnlyRecoveryNotAutomaticRollback() = runBlocking {
        v3()
        val r = repo()
        r.loadWithMeta()
        r.updateLightState { it.copy(playlists = emptyList()) }
        val damaged = File(store, index().light + ".part")
        damaged.writeText("{")
        val restored = repo()
        val loaded = restored.loadWithMeta()
        assertEquals(StorageStatus.CORRUPT, loaded.status)
        assertEquals("保留歌单", loaded.state.playlists.single().name)
        assertFrozen(restored)
        assertEquals("{", damaged.readText())
    }

    @Test fun archiveRecoveryOnlyWithinRetentionPeriod() = runBlocking {
        v3()
        repo().loadWithMeta()
        val bytes = marker.readBytes()
        marker.writeText("bad")
        val r = repo()
        assertEquals("保留歌单", r.loadWithMeta().state.playlists.single().name)
        assertFrozen(r)
        now += 7 * 86_400_000L
        assertTrue(repo().loadWithMeta().state.playlists.isEmpty())
        marker.writeBytes(bytes)
        assertEquals(state, repo().loadWithMeta().state)
        assertFalse(archive.exists())
    }

    @Test fun concurrentDownloadsAndStartupRepairDoNotLoseNewerKeys() = runBlocking {
        v3()
        val r = repo()
        val old = r.loadWithMeta().state
        val keys = (1..8).map { "new-$it" }
        coroutineScope {
            keys.map { new -> async {
                r.updateLightState { it.copy(explicitOfflineTrackKeys = it.explicitOfflineTrackKeys + new) }
            } }.awaitAll()
        }
        assertFalse(r.repairOnStartup(old, old, null))
        assertNull(r.failure.value)
        var actual = emptySet<String>()
        r.withVerifiedOfflineKeys { actual = it }
        assertEquals(state.explicitOfflineTrackKeys + keys, actual)
        assertEquals(actual, repo().loadWithMeta().state.explicitOfflineTrackKeys)
    }

    @Test fun damagedCatalogBlocksCleanupEvenAfterSuccessfulStartup() = runBlocking {
        v3()
        val span = sentinel()
        val r = repo()
        r.loadWithMeta()
        File(store, index().catalog + ".part").writeText("corrupt")
        r.withVerifiedOfflineKeys { error("cleanup after damage") }
        assertFrozen(r)
        assertEquals("do not delete", span.readText())
    }

    @Test fun initialSaveInterruptedAtRenameCanCompleteWithoutGuessingDefaults() = runBlocking {
        val r = repo(beforeReplace = { if (it == marker) throw IOException("Full") })
        assertEquals(StorageStatus.FIRST_RUN, r.loadWithMeta().status)
        r.updateLightState { it.copy(playlists = listOf(playlist)) }
        assertFrozen(r)
        assertFalse(marker.exists())
        val loaded = repo().loadWithMeta()
        assertEquals(StorageStatus.READY, loaded.status)
        assertEquals(listOf(playlist), loaded.state.playlists)
        assertProtected()
    }

    @Test fun damageDuringPlaybackCannotRotateAwayTheHealthySnapshot() = runBlocking {
        v3()
        val r = repo()
        r.loadWithMeta()
        r.updateLightState { it.copy(lastPositionMs = 2222L) }
        val previous = File(store, "previous.json")
        val backup = previous.readBytes()
        val current = marker.readBytes()
        File(store, index().light + ".part").writeText("corrupt")
        r.updateLightState { it.copy(lastPositionMs = 3333L) }
        assertFrozen(r)
        assertArrayEquals(current, marker.readBytes())
        assertArrayEquals(backup, previous.readBytes())
        assertEquals("保留歌单", repo().loadWithMeta().state.playlists.single().name)
    }

    @Test fun missingCatalogDuringPlaybackBlocksProgressWrite() = runBlocking {
        v3()
        val r = repo()
        r.loadWithMeta()
        val current = marker.readBytes()
        assertTrue(File(store, index().catalog + ".part").delete())
        r.updateLightState { it.copy(lastPositionMs = 3333L) }
        assertFrozen(r)
        assertArrayEquals(current, marker.readBytes())
    }

    @Test fun subsonicCatalogMigrationPreservesKeysAndUsesCurrentCredentials() = runBlocking {
        val server = remote.copy(type = RemoteServerType.NAVIDROME_SUBSONIC)
        val tracks = List(2000) { n ->
            song.copy(
                id = "sub_$n", title = "Track $n", sourceType = TrackSourceType.NAVIDROME_SUBSONIC,
                remoteSongId = n.toString(), remoteAlbumId = (n / 20).toString(),
                uri = SubsonicProtocol.buildStreamUrl(server, n.toString(), true, "fixture-stream"),
                artworkUri = SubsonicProtocol.buildCoverArtUrl(server, (n / 20).toString(), 600, "fixture-art")
            )
        }
        val sample = tracks.last()
        val selected = listOf(sample.stableKey)
        val original = PersistedAppState(
            remoteServers = listOf(server), remoteTracksCache = tracks,
            playlists = listOf(playlist.copy(trackKeys = selected, importedTracks = listOf(sample))),
            queueTracks = listOf(sample), queueTrackKeys = selected, currentTrackKey = sample.stableKey,
            favoriteKeys = selected.toSet(), recentTrackKeys = selected, explicitOfflineTrackKeys = selected.toSet(),
            lastPositionMs = 3456L, customLyricsByTrackKey = mapOf(sample.stableKey to "自选歌词")
        )
        legacy.writeText(json.encodeToString(original))
        val r = repo()
        val verified = r.loadWithMeta()
        assertEquals(StorageStatus.READY, verified.status)
        val rotated = server.copy(password = "fixture-pw-next")
        r.updateLightState { it.copy(remoteServers = listOf(rotated)) }
        val restored = repo().loadWithMeta().state
        assertEquals(tracks.map { it.stableKey }, restored.remoteTracksCache.map { it.stableKey })
        assertEquals(selected, restored.playlists.single().trackKeys)
        assertEquals(selected, restored.playlists.single().importedTracks.map { it.stableKey })
        assertEquals(selected, restored.queueTracks.map { it.stableKey })
        assertEquals(original.queueTrackKeys, restored.queueTrackKeys)
        assertEquals(original.currentTrackKey, restored.currentTrackKey)
        assertEquals(original.favoriteKeys, restored.favoriteKeys)
        assertEquals(original.recentTrackKeys, restored.recentTrackKeys)
        assertEquals(original.explicitOfflineTrackKeys, restored.explicitOfflineTrackKeys)
        assertEquals(original.customLyricsByTrackKey, restored.customLyricsByTrackKey)
        assertEquals(original.lastPositionMs, restored.lastPositionMs)
        assertEquals(
            SubsonicProtocol.buildStreamUrl(rotated, "1999", true, "fresh"),
            SubsonicProtocol.resolvePlaybackUri(restored.queueTracks.single(), restored.remoteServers, true, "fresh")
        )
        assertEquals(
            SubsonicProtocol.buildCoverArtUrl(rotated, "99", 600),
            restored.remoteTracksCache.last().artworkUri
        )
        assertProtected()
    }

    @Test fun damagedOptionalArchiveDoesNotBlockHealthyState() = runBlocking {
        v3()
        repo().loadWithMeta()
        archive.writeBytes(byteArrayOf(0))
        assertEquals(LoadedAppState(state, StorageStatus.READY), repo().loadWithMeta())
    }

    @Test fun starterPlaylistCanBeRenamedAndDeletedPermanentlyAcrossRestarts() = runBlocking {
        val repo = repo()
        val old = repo.loadWithMeta().state
        val seeded = old.seedDefaultPlaylist(42L)
        assertTrue(repo.repairOnStartup(old, seeded, null))
        val starter = seeded.playlists.single()
        assertEquals("默认歌单", starter.name)
        assertTrue(starter.trackKeys.isEmpty())
        repo.editPlaylists { list -> list.map { it.copy(name = "夜晚") } }
        val renamed = repo().loadWithMeta().state.seedDefaultPlaylist(43L)
        assertEquals(listOf(starter.copy(name = "夜晚")), renamed.playlists)
        repo.editPlaylists { list -> list.filterNot { it.id == starter.id } }
        assertTrue(repo().loadWithMeta().state.seedDefaultPlaylist(44L).playlists.isEmpty())
    }

    @Test fun upgradeKeepsPlaylistsAndAvoidsDuplicateDefaultNames() {
        val seeded = state.seedDefaultPlaylist(42L)
        assertEquals(state.playlists, seeded.playlists.drop(1))
        assertEquals(state.favoriteKeys, seeded.favoriteKeys)
        assertEquals(state.explicitOfflineTrackKeys, seeded.explicitOfflineTrackKeys)
        val existing = listOf(playlist.copy(name = "默认歌单"))
        val upgraded = state.copy(playlists = existing).seedDefaultPlaylist(42L)
        assertEquals(existing, upgraded.playlists)
        assertTrue(upgraded.defaultPlaylistSeeded)
        assertTrue(upgraded.copy(playlists = emptyList()).seedDefaultPlaylist(50L).playlists.isEmpty())
    }

    @Test fun countsPersistAndRankDistinctSongsWithoutTurningRecentSelectionsIntoPlays() = runBlocking {
        val repo = repo()
        repo.loadWithMeta()
        repo.updateLightState { it.copy(queueTrackKeys = listOf("one", "two"), recentTrackKeys = listOf("skip")) }
        listOf("one", "two", "two", "stale").forEach { key -> repo.updateLightState { it.recordListen(key) } }
        val saved = repo().loadWithMeta().state
        assertEquals(mapOf("one" to 1, "two" to 2), saved.listenCounts)
        assertEquals(saved.listenCounts, repo.listenCounts.value)
        assertEquals(listOf("two", "one"), rankedListenCounts(saved.listenCounts).keys.toList())
        assertEquals(listOf("skip"), saved.recentTrackKeys)
    }
}
