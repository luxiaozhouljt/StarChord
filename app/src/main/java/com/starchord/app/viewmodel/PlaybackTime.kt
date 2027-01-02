package com.starchord.app.viewmodel

// A transcoded segment can be shorter than the track shown on the timeline.
internal inline fun playbackDurationMs(
    offsetMs: Long,
    trackDurationMs: Long,
    controllerDurationMs: () -> Long
): Long {
    if (offsetMs > 0L && trackDurationMs > 0L) return trackDurationMs
    return controllerDurationMs().takeIf { it > 0L } ?: trackDurationMs
}

internal fun playbackPositionMs(offsetMs: Long, controllerPositionMs: Long, durationMs: Long): Long {
    val positionMs = offsetMs + controllerPositionMs.coerceAtLeast(0L)
    return if (durationMs > 0L) positionMs.coerceAtMost(durationMs) else positionMs
}

// Sample on the progress tick so a stalled socket cannot leave a stale speed on screen.
internal class BufferingSpeed {
    private var started = 0L
    private var previous: Long? = null
    private var speed = 0L

    fun sample(nowMs: Long, received: Long?): Long {
        val before = previous
        val elapsed = nowMs - started
        if (received != null && before != null && elapsed < 500L) return speed
        speed = if (received == null || before == null) 0L else (received - before) * 1000L / elapsed
        started = nowMs
        previous = received
        return speed
    }
}
