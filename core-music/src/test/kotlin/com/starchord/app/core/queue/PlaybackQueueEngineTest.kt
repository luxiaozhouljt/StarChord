package com.starchord.app.core.queue

import com.starchord.app.core.model.PlaybackMode
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PlaybackQueueEngineTest {

    private fun sampleTracks(count: Int): List<Track> = (0 until count).map { i ->
        Track(
            id = "t$i",
            title = "Track $i",
            artist = "Artist $i",
            album = "Album",
            uri = "https://example.org/track_$i.mp3",
            durationMs = 180_000L,
            sourceType = TrackSourceType.NAVIDROME_SUBSONIC
        )
    }

    @Test fun restoredTimelineAllowsPartialAndRepeatedEntriesButNoForeignTrack() {
        val engine = PlaybackQueueEngine()
        val tracks = sampleTracks(4)
        val queue = engine.setQueue(tracks, 0)
        val keys = listOf(3, 0, 3).map { tracks[it].stableKey }
        assertTrue(engine.containsTimeline(queue, 0) { error("empty timeline") })
        assertTrue(engine.containsTimeline(queue, keys.size, keys::get))
        assertFalse(engine.containsTimeline(queue, 3) { if (it == 1) "removed" else keys[it] })
        assertFalse(engine.containsTimeline(engine.setQueue(emptyList()), 1, keys::get))
    }

    @Test fun readsEachControllerEntryOnlyOnceAfterAChangeOfLibrary() {
        val engine = PlaybackQueueEngine()
        val tracks = sampleTracks(1_000)
        var reads = 0
        assertTrue(engine.containsTimeline(engine.setQueue(tracks), tracks.size) {
            reads++
            tracks[tracks.lastIndex - it].stableKey
        })
        assertEquals(tracks.size, reads)
    }

    @Test
    fun `sequential stops at end while repeat all wraps around`() {
        val engine = PlaybackQueueEngine(Random(42))
        val seq = engine.setQueue(sampleTracks(3), startIndex = 2, mode = PlaybackMode.SEQUENTIAL)
        val endRes = engine.next(seq, userInitiated = false)
        assertTrue(endRes.reachedEnd)
        assertEquals(2, endRes.state.currentIndex)

        val rep = engine.setMode(seq, PlaybackMode.REPEAT_ALL)
        val wrapRes = engine.next(rep, userInitiated = false)
        assertFalse(wrapRes.reachedEnd)
        assertEquals(0, wrapRes.state.currentIndex)
    }

    @Test
    fun `repeat one loops on natural end but advances on user skip`() {
        val engine = PlaybackQueueEngine(Random(42))
        val state = engine.setQueue(sampleTracks(3), startIndex = 1, mode = PlaybackMode.REPEAT_ONE)

        val natural = engine.next(state, userInitiated = false)
        assertTrue(natural.shouldRestartCurrent)
        assertEquals(1, natural.state.currentIndex)

        val userSkip = engine.next(state, userInitiated = true)
        assertFalse(userSkip.shouldRestartCurrent)
        assertEquals(2, userSkip.state.currentIndex)
    }

    @Test
    fun `fisher-yates shuffle visits every track once without repeat and avoids immediate repeat on new cycle`() {
        val engine = PlaybackQueueEngine(Random(12345))
        val tracks = sampleTracks(8)
        var state = engine.setQueue(tracks, startIndex = 3, mode = PlaybackMode.SHUFFLE)

        val visited = mutableListOf(state.currentIndex)
        repeat(tracks.size - 1) {
            state = engine.next(state, userInitiated = false).state
            visited += state.currentIndex
        }

        // First track is anchored at startIndex=3 and every track visited exactly once
        assertEquals(3, visited.first())
        assertEquals(tracks.size, visited.toSet().size)

        val lastOfCycle = state.currentIndex
        val firstOfNextCycle = engine.next(state, userInitiated = false).state.currentIndex
        assertNotEquals(lastOfCycle, firstOfNextCycle)
    }

    @Test
    fun `enqueueNext places track immediately after current in both sequential and shuffle modes`() {
        val engine = PlaybackQueueEngine(Random(99))
        val tracks = sampleTracks(4)
        val extra = Track(
            id = "extra",
            title = "Inserted Next",
            artist = "Guest",
            album = "Single",
            uri = "https://example.org/extra.flac",
            sourceType = TrackSourceType.EXTERNAL_STREAM
        )

        var seqState = engine.setQueue(tracks, startIndex = 1, mode = PlaybackMode.SEQUENTIAL)
        seqState = engine.enqueueNext(seqState, extra)
        assertEquals("extra", engine.next(seqState, userInitiated = true).state.currentTrack?.id)

        var shuffleState = engine.setQueue(tracks, startIndex = 0, mode = PlaybackMode.SHUFFLE)
        shuffleState = engine.enqueueNext(shuffleState, extra)
        assertEquals("extra", engine.next(shuffleState, userInitiated = false).state.currentTrack?.id)
    }

    @Test
    fun `moveTrack and removeAt handle current track boundaries cleanly`() {
        val engine = PlaybackQueueEngine(Random(7))
        var state = engine.setQueue(sampleTracks(4), startIndex = 1, mode = PlaybackMode.REPEAT_ALL)

        // Drag current track (index 1 = t1) to index 3
        state = engine.moveTrack(state, fromIndex = 1, toIndex = 3)
        assertEquals("t1", state.currentTrack?.id)
        assertEquals(3, state.currentIndex)

        // Remove track before current (index 0) -> current stays t1, index becomes 2
        state = engine.removeAt(state, 0)
        assertEquals("t1", state.currentTrack?.id)
        assertEquals(2, state.currentIndex)

        // Remove current track when it is last (index 2) -> falls back to new last index 1
        state = engine.removeAt(state, 2)
        assertEquals(2, state.tracks.size)
        assertEquals(1, state.currentIndex)

        // Remove until empty
        state = engine.removeAt(state, 1)
        state = engine.removeAt(state, 0)
        assertTrue(state.isEmpty)
        assertEquals(-1, state.currentIndex)
    }

    @Test
    fun `previous restarts track past threshold and steps back under threshold`() {
        val engine = PlaybackQueueEngine(Random(5))
        val state = engine.setQueue(sampleTracks(3), startIndex = 2, mode = PlaybackMode.SEQUENTIAL)

        val restart = engine.previous(state, currentPositionMs = 5_000L)
        assertTrue(restart.shouldRestartCurrent)
        assertEquals(2, restart.state.currentIndex)

        val prev = engine.previous(state, currentPositionMs = 1_000L)
        assertFalse(prev.shouldRestartCurrent)
        assertEquals(1, prev.state.currentIndex)
    }

    @Test
    fun serviceAndManualShiftUseTheSameCycleWithoutSkippingTheArrivingTrack() {
        val initial = PlaybackQueueEngine(Random(23))
        for (size in listOf(3, 4, 11)) {
            val service = PlaybackQueueEngine(Random(5))
            val manual = PlaybackQueueEngine(Random(5))
            var queue = initial.setQueue(sampleTracks(size), mode = PlaybackMode.SHUFFLE)
            repeat(5) {
                val before = queue.shuffleOrder
                val last = initial.playAt(queue, before.last())
                val expected = manual.next(last, userInitiated = true).state
                val timeline = before.map { queue.tracks[it].stableKey }.toMutableList()
                val oldLast = timeline.last()
                timeline.add(0, timeline.removeAt(service.nextShuffleSlot(size)))
                val prepared = service.syncControllerOrder(last, timeline, size - 1)
                assertEquals(oldLast, prepared.currentTrack?.stableKey)
                val arrived = timeline.first()
                val nextTimeline = listOf(arrived) + service.shuffledTail(size).map { timeline[it] }
                queue = service.syncControllerOrder(prepared, nextTimeline, 0)
                assertEquals(expected, queue)
                assertEquals(arrived, queue.currentTrack?.stableKey)
                assertNotEquals(oldLast, arrived)
                assertNotEquals(before.first(), queue.currentIndex)
                assertEquals(queue.tracks.indices.toList(), queue.shuffleOrder.sorted())
                assertEquals(nextTimeline[1], service.next(queue, userInitiated = true).state.currentTrack?.stableKey)
            }
        }
    }

    @Test
    fun oneAndTwoSlotCyclesAvoidInvalidSelections() {
        val engine = PlaybackQueueEngine(Random(9))
        for (size in 1..2) {
            val queue = engine.setQueue(sampleTracks(size), mode = PlaybackMode.SHUFFLE)
            assertEquals(0, engine.nextShuffleSlot(size))
            assertEquals((1 until size).toList(), engine.shuffledTail(size))
            val last = engine.playAt(queue, queue.shuffleOrder.last())
            assertEquals(queue, engine.next(last, userInitiated = false).state)
        }
    }

    @Test
    fun timelineReconciliationRejectsTransientAndForeignOrders() {
        val engine = PlaybackQueueEngine(Random(9))
        val tracks = sampleTracks(3)
        val queue = engine.setQueue(tracks, mode = PlaybackMode.SHUFFLE)
        val ids = tracks.map { it.stableKey }
        for (invalid in listOf(ids.take(2), ids.drop(1) + "unknown", ids.drop(1) + ids[1])) {
            assertEquals(queue, engine.syncControllerOrder(queue, invalid, 0))
        }
        assertEquals(queue, engine.syncControllerOrder(queue, ids, -1))
        assertEquals(queue, engine.syncControllerOrder(queue, ids, 3))
        val sequential = engine.setMode(queue, PlaybackMode.SEQUENTIAL)
        assertEquals(sequential, engine.syncControllerOrder(sequential, ids.reversed(), 0))
    }

    @Test
    fun repeatedPlaylistEntriesConsumeDistinctControllerSlots() {
        val engine = PlaybackQueueEngine(Random(3))
        val tracks = sampleTracks(2)
        val queue = engine.setQueue(tracks + tracks[0], mode = PlaybackMode.SHUFFLE)
        val ids = listOf(tracks[0], tracks[0], tracks[1]).map { it.stableKey }
        val synced = engine.syncControllerOrder(queue, ids, 1)
        assertEquals(ids, synced.shuffleOrder.map { synced.tracks[it].stableKey })
        assertEquals(3, synced.shuffleOrder.distinct().size)
        assertEquals(synced.shuffleOrder[1], synced.currentIndex)
        assertEquals(synced, engine.syncControllerOrder(synced, ids, 1))
    }
}
