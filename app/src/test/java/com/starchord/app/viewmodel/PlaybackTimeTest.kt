package com.starchord.app.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackTimeTest {
    @Test fun stopsShowingThroughputDuringAStallAndIgnoresOldTraffic() {
        val speed = BufferingSpeed()
        assertEquals(0, speed.sample(0, 20_000))
        assertEquals(0, speed.sample(250, 25_000))
        assertEquals(20_000, speed.sample(500, 30_000))
        assertEquals(20_000, speed.sample(750, 30_000))
        assertEquals(0, speed.sample(1000, 30_000))
        assertEquals(0, speed.sample(1250, null))
        assertEquals(0, speed.sample(30_000, 900_000))
        assertEquals(50_000, speed.sample(30_800, 940_000))
        assertEquals(0, speed.sample(31_300, null))
    }


    @Test fun usesWholeTrackTimeWhenPlayingATranscodedSegment() {
        val duration = playbackDurationMs(offsetMs = 60_000L, trackDurationMs = 100_000L) { 40_000L }
        assertEquals(100_000L, duration)
        assertEquals(65_000L, playbackPositionMs(60_000L, 5_000L, duration))
        assertEquals(60_000L, playbackPositionMs(60_000L, -1L, duration))
        assertEquals(100_000L, playbackPositionMs(60_000L, 55_000L, duration))
    }

    @Test fun withoutAnOffsetUsesThePlayerDurationWhenAvailable() {
        val duration = playbackDurationMs(0L, 100_000L) { 99_000L }
        assertEquals(99_000L, duration)
        assertEquals(5_000L, playbackPositionMs(0L, 5_000L, duration))
        assertEquals(0L, playbackPositionMs(0L, -1L, duration))
        assertEquals(99_000L, playbackPositionMs(0L, 110_000L, duration))
    }

    @Test fun usesTheReportedLengthOnceTheFullStreamHasBeenRead() {
        assertEquals(100_032L, playbackDurationMs(0L, 100_000L) { 100_032L })
    }

    @Test fun fallsBackToTheAvailableDuration() {
        assertEquals(100_000L, playbackDurationMs(0L, 100_000L) { -1L })
        assertEquals(40_000L, playbackDurationMs(60_000L, 0L) { 40_000L })
    }

    @Test fun unknownDurationDoesNotClampThePositionToZero() {
        val duration = playbackDurationMs(60_000L, 0L) { -1L }
        assertEquals(0L, duration)
        assertEquals(65_000L, playbackPositionMs(60_000L, 5_000L, duration))
    }
}
