package com.starchord.app.data

import com.starchord.app.core.model.QueueState
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import javax.crypto.KeyGenerator

class PlaybackProgressTest {
    @get:Rule val temp = TemporaryFolder()
    private val files by lazy { temp.newFolder("files") }
    private val state by lazy { temp.newFolder("state") }
    private val audio by lazy { temp.newFolder("audio") }
    private val store get() = File(state, "starchord_v4")
    private val current get() = File(store, "current.json")
    private val previous get() = File(store, "previous.json")
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val server = RemoteServerConfig("fixture", "Queue", RemoteServerType.NAVIDROME_SUBSONIC,
        "https://fixture.invalid", "fixture-account", "private-test-secret")
    private val writes = PlaybackWrites()
    private fun repository(beforeReplace: (File) -> Unit = {}) =
        AppStateRepository(files, state, audio, AesStateCipher { key }, beforeReplace = beforeReplace)

    private fun queue(count: Int = 2) = QueueState(
        tracks = List(count) { i ->
            Track("id-$i", "Song $i", "", "", "https://fixture.invalid/$i",
                sourceType = TrackSourceType.NAVIDROME_SUBSONIC, remoteServerId = server.id, remoteSongId = "$i")
        }, currentIndex = 0
    )

    private fun index() = Json.decodeFromString<StateIndex>(current.readText())

    private suspend fun AppStateRepository.save(queue: QueueState, pos: Long, tick: Boolean = true) =
        updateLightState(writes.capture(queue, pos, 1f, emptyList(), progressOnly = tick))

    private suspend fun AppStateRepository.open() {
        assertEquals(StorageStatus.FIRST_RUN, loadWithMeta().status)
        updateLightState { it.copy(remoteServers = listOf(server)) }
    }

    @Test fun progressWriteVolumeIsIndependentOfQueueLength() = runBlocking {
        var bytes = 0L
        val repo = repository { file -> bytes += File(file.parentFile, file.name + ".pending").length() }
        repo.open()
        for (count in listOf(500, 5_000, 30_000)) {
            val queue = queue(count)
            repo.save(queue, 0L, tick = false)
            bytes = 0L
            val full = repo.save(queue, 5_000L, tick = false)
            val fullBytes = bytes
            val before = index()
            val backup = previous.readBytes()
            bytes = 0L
            val tick = repo.save(queue, 10_000L)
            val tickBytes = bytes
            println("Queue=$count fullBytes=$fullBytes tickBytes=$tickBytes")
            assertSame(full.queueTrackKeys, tick.queueTrackKeys)
            assertSame(full.queueTracks, tick.queueTracks)
            assertEquals(before.light, index().light)
            assertEquals(before.catalog, index().catalog)
            assertArrayEquals(backup, previous.readBytes())
            assertTrue(tickBytes in 1L..512L)
            assertTrue(tickBytes < fullBytes)
            assertFalse(current.readText().contains("fixture"))
            assertEquals(tick, repository().loadWithMeta().state)
        }
    }

    @Test fun catalogSwitchCarriesPositionAndPauseFoldsItIntoRegularV4State() = runBlocking {
        val queue = queue()
        val repo = repository()
        repo.open()
        repo.save(queue, 0L, tick = false)
        assertFalse(current.readText().contains("progress"))
        val start = index()
        repo.save(queue, 5_000L)
        val ticket = requireNotNull(repo.beginCatalogSync(server))
        requireNotNull(repo.commitCatalog(ticket, CatalogResult.Complete(queue.tracks)))
        assertEquals(start.light, index().light)
        assertNotEquals(start.catalog, index().catalog)
        assertEquals(5_000L, repository().loadWithMeta().state.lastPositionMs)
        repo.save(queue, 5_000L, tick = false)
        assertNull(index().progress)
        assertNotEquals(start.light, index().light)
        assertEquals(5_000L, repository().loadWithMeta().state.lastPositionMs)
    }

    @Test fun aTrackChangeOnATickRequiresFullSaveAndLatePositionsCannotReturn() = runBlocking {
        val queue = queue()
        val repo = repository()
        repo.open()
        repo.save(queue, 0L, tick = false)
        repo.save(queue, 5_000L)
        val late = writes.capture(queue, 10_000L, 1f, emptyList(), progressOnly = true)
        val second = queue.copy(currentIndex = 1)
        val expected = repo.save(second, 3L)
        assertNull(index().progress)
        assertEquals(second.currentTrack?.stableKey, expected.currentTrackKey)
        assertEquals(expected, repo.updateLightState(late))
        assertEquals(expected, repository().loadWithMeta().state)
    }

    @Test fun failedTickPreservesTheCommittedPositionAndStructuralBackup() = runBlocking {
        var fail = false
        val repo = repository { if (fail && it == current) throw IOException("Full") }
        val queue = queue()
        repo.open()
        repo.save(queue, 0L, tick = false)
        val stable = repo.save(queue, 5_000L)
        val head = current.readBytes()
        val backup = previous.readBytes()
        fail = true
        assertEquals(stable, repo.save(queue, 10_000L))
        assertFalse(repo.isWritable)
        assertArrayEquals(head, current.readBytes())
        assertArrayEquals(backup, previous.readBytes())
        assertEquals(stable, repository().loadWithMeta().state)
    }

    @Test fun damagedPositionOrLightPartCannotBePromotedByAnotherTick() = runBlocking {
        val repo = repository()
        val queue = queue()
        repo.open()
        repo.save(queue, 0L, tick = false)
        repo.save(queue, 5_000L)
        val head = current.readText()
        current.writeText(head.replace("5000", "7000"))
        assertEquals(StorageStatus.CORRUPT, repository().loadWithMeta().status)
        current.writeText(head)
        File(store, "${index().light}.part").writeText("damaged")
        repo.save(queue, 10_000L)
        assertFalse(repo.isWritable)
        assertEquals(head, current.readText())
    }
}
