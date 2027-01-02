package com.starchord.app.player

import com.starchord.app.core.model.CellularBitratePolicy
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineBatchLifecycleTest {
    private val song = Track(
        "id", "fixture", "", "", "https://fixture.invalid/song",
        sourceType = TrackSourceType.WEBDAV, remoteServerId = "a"
    )
    private val request = OfflineDownloadRequest(
        "test", listOf(song), emptyList(), CellularBitratePolicy.RAW_LOSSLESS
    )
    private val queue = OfflineBatchQueue()
    private val starts = OfflineServiceStarts()

    @Test fun launchFailureNeverLeavesAnActiveRequest() {
        assertFalse(queue.enqueue(request) { false })
        assertFalse(queue.enqueue(request) { throw IllegalStateException("foreground service denied") })
        assertFalse(queue.hasBatch())
        assertNull(queue.claim())
        assertTrue(queue.enqueue(request))
        assertTrue(queue.hasBatch())
    }

    @Test fun failedPromotionCanReleaseTheStartAndRetryImmediately() {
        assertTrue(queue.enqueue(request))
        val batch = requireNotNull(queue.claim())
        starts.started(8, batch)
        val notification = starts.promote<String> { throw SecurityException("promotion denied") }
        assertNull(notification)
        assertTrue(starts.finished(batch))
        queue.finish(batch)
        assertEquals(8, starts.stopIdIfIdle(queue.hasBatch()))
        assertTrue(queue.enqueue(request))
    }

    @Test fun canceledStartAndOldNotificationCannotAffectPendingRetry() {
        var oldId = ""
        assertTrue(queue.enqueue(request) { oldId = it; true })
        val canceled = requireNotNull(queue.cancel())
        assertTrue(canceled.finished.isCompleted)
        var newId = ""
        assertTrue(queue.enqueue(request) { newId = it; true })
        assertNull(queue.claim(oldId))
        assertNull(queue.cancel(id = oldId))
        assertFalse(queue.isLatest(oldId))
        assertTrue(queue.isLatest(newId))
        val retry = requireNotNull(queue.claim(newId))
        assertFalse(retry.canceled.get())
        assertNull(queue.claim(newId))
    }

    @Test fun oldWriterCannotStopNewerForegroundStart() {
        assertTrue(queue.enqueue(request))
        val old = requireNotNull(queue.claim())
        starts.started(3, old)
        assertSame(old, queue.cancel())
        assertTrue(queue.enqueue(request))
        val retry = requireNotNull(queue.claim())
        starts.started(4, retry)
        assertFalse(starts.finished(old))
        queue.finish(old)
        assertFalse(queue.isLatest(old.id))
        assertNull(starts.stopIdIfIdle(queue.hasBatch()))
        assertNull(queue.cancel(id = old.id))
        starts.started(5, null) // stale cancel delivery still advances Android's last service start
        assertSame(retry, starts.owner)
        assertTrue(starts.finished(retry))
        queue.finish(retry)
        assertEquals(5, starts.stopIdIfIdle(queue.hasBatch()))
    }

    @Test fun newStartInTransitPreventsStoppingAndCanceledWritersStayVisibleToAccountChanges() {
        assertTrue(queue.enqueue(request))
        val first = requireNotNull(queue.claim())
        starts.started(1, first)
        assertSame(first, queue.cancel())
        assertTrue(queue.enqueue(request))
        assertEquals(listOf(first), queue.drainingFor("a"))
        assertTrue(queue.drainingFor("b").isEmpty())
        assertFalse(first.finished.isCompleted)
        assertTrue(starts.finished(first))
        queue.finish(first)
        assertNull(starts.stopIdIfIdle(queue.hasBatch()))
        assertTrue(first.finished.isCompleted)
        assertTrue(queue.drainingFor("a").isEmpty())
        assertFalse(requireNotNull(queue.claim()).canceled.get())
    }
}
