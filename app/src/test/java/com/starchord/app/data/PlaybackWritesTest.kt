package com.starchord.app.data

import com.starchord.app.core.model.QueueState
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PlaybackWritesTest {
    @Test fun outOfOrderSaveNeverRewindsOrReplacesOtherEdits() {
        val writes = PlaybackWrites()
        val track = Track("1", "first", "", "", "content://test")
        val remote = track.copy(id = "2", sourceType = TrackSourceType.WEBDAV, remoteServerId = "owner")
        val queue = QueueState(tracks = listOf(track, remote), currentIndex = 0)
        val late = writes.capture(queue, 1000L, 1f, emptyList())
        val newest = writes.capture(queue.copy(currentIndex = 1), 2300L, 1.5f, listOf(remote.stableKey))
        val current = PersistedAppState(explicitOfflineTrackKeys = setOf(remote.stableKey))
        val saved = newest(current)
        assertSame(saved, late(saved))
        assertEquals(current.explicitOfflineTrackKeys, saved.explicitOfflineTrackKeys)
        assertEquals(2300L, saved.lastPositionMs)
        assertEquals(remote.stableKey, saved.currentTrackKey)
        assertEquals(listOf(track), saved.queueTracks)
        assertEquals(listOf(track.stableKey, remote.stableKey), saved.queueTrackKeys)
    }
}
