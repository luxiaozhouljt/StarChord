package com.starchord.app.ui.screens

import com.starchord.app.viewmodel.PlaybackProgressState
import org.junit.Assert.*
import org.junit.Test

class BufferLabelTest {
    private val stalled = PlaybackProgressState(bufferedMs = 900, networkBytesPerSec = 63 * 1024L)

    @Test fun originalShowsAverageRateAtCurrentSpeed() {
        assertEquals(listOf("已缓冲 0.9 秒", "63 KB/s", "约需 201 KB/s"), bufferLabels(stalled, 1647, 1f))
        assertEquals("约需 402 KB/s", bufferLabels(stalled, 1647, 2f).last())
        assertEquals("约需 101 KB/s", bufferLabels(stalled, 1647, .5f).last())
    }

    @Test fun neverAttributesOriginalRateToAnotherFormatOrCachedSong() {
        assertEquals(listOf("已缓冲 0.9 秒", "63 KB/s"), bufferLabels(stalled, 0, 1f))
        assertEquals(listOf("缓冲中"), bufferLabels(PlaybackProgressState(), -1, 1f))
        assertEquals(listOf("已缓冲 0.9 秒"), bufferLabels(stalled.copy(networkBytesPerSec = 0), 1647, 1f))
        assertEquals(listOf("已缓冲 0.9 秒", "2.0 MB/s"),
            bufferLabels(stalled.copy(networkBytesPerSec = 2 * 1024 * 1024L), 1647, 1f))
    }
}
