package com.starchord.app.player

import com.starchord.app.core.model.CellularBitratePolicy
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadRemovalTest {
    private fun song(id: String) = Track(
        id, "Same title", "", "", "", sourceType = TrackSourceType.NAVIDROME_SUBSONIC,
        remoteServerId = "library", remoteSongId = id
    )

    @Test fun skipsInvalidHiddenLocalPlayingAndBusyItems() {
        val tracks = (1..9).map { song(it.toString()) } +
            song("local").copy(sourceType = TrackSourceType.LOCAL_MEDIA_STORE)
        val lookup = tracks.associateBy { it.stableKey }
        val all = lookup.keys + "stale"
        fun key(n: Int) = song(n.toString()).stableKey
        val result = removableDownloads(
            requested = all - key(9), visible = all - key(3), recorded = all - key(4),
            complete = all - key(5), protected = setOf(key(6), key(7)), findTrack = lookup::get
        ) { it.stableKey != key(8) }
        assertEquals(setOf(key(1), key(2)), result)
    }

    @Test fun removesAllFullVariantsButNotOtherSongsAccountsOrSeekOffsets() {
        val a = song("1").stableKey
        val other = song("10").stableKey
        val account = song("1").copy(remoteServerId = "other").stableKey
        val dav = "WEBDAV:dav_1:abc"
        val targets = listOf(a, "$a:raw", "$a:mp3_128", "$a:mp3_320", dav)
        val ignored = listOf("$other:raw", "$account:raw", "$a:mp3_128@t15", "$a:custom", "$dav-other")
        val deleted = mutableListOf<String>()
        val failures = removeDownloadFiles(setOf(a, dav), targets + ignored) { deleted.add(it) }
        assertEquals(targets, deleted)
        assertTrue(failures.isEmpty())
    }

    @Test fun checksPlaybackAgainBeforeDeletingEachSong() {
        val a = song("1").stableKey
        val b = song("2").stableKey
        var playing = ""
        val removed = mutableListOf<String>()
        val failures = removeDownloadFiles(setOf(a, b), listOf(a, b), skip = { it == playing }) {
            playing = b
            removed.add(it)
        }
        assertTrue(failures.isEmpty())
        assertEquals(listOf(a), removed)
    }

    @Test fun countsFailedSongOnlyOnceAndStillCleansLaterFiles() {
        val a = song("1").stableKey
        val b = song("2").stableKey
        val files = listOf("$a:raw", "$a:mp3_192", "$b:raw")
        val attempts = mutableListOf<String>()
        val failures = removeDownloadFiles(setOf(a, b), files) {
            attempts.add(it)
            it == "$b:raw"
        }
        assertEquals(files, attempts)
        assertEquals(setOf(a), failures)
        assertEquals("已删除 1 首下载歌曲，1 首清理失败，跳过 2 首占用或失效歌曲",
            downloadRemovalMessage(4, 2, failures.size))
        assertEquals("已删除 2 首下载歌曲", downloadRemovalMessage(2, 2, 0))
        assertTrue(downloadRemovalMessage(2, 0, 0).startsWith("已跳过"))
    }

    @Test fun pendingRunningAndDrainingBatchesProtectExactlyTheirOwnKeys() {
        val queue = OfflineBatchQueue()
        val first = OfflineDownloadRequest("one", listOf(song("1")), emptyList(), CellularBitratePolicy.RAW_LOSSLESS)
        val second = first.copy(tracks = listOf(song("2")))
        assertTrue(queue.enqueue(first))
        val a = song("1").stableKey
        val b = song("2").stableKey
        assertEquals(setOf(a), queue.busyTrackKeys())
        val running = requireNotNull(queue.claim())
        assertEquals(setOf(a), queue.busyTrackKeys())
        queue.cancel()
        assertTrue(queue.enqueue(second))
        assertEquals(setOf(a, b), queue.busyTrackKeys())
        queue.finish(running)
        assertEquals(setOf(b), queue.busyTrackKeys())
        queue.cancel()
        assertTrue(queue.busyTrackKeys().isEmpty())
    }
}
