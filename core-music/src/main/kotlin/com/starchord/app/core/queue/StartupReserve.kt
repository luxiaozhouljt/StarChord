package com.starchord.app.core.queue

/** Playout time, not bytes, keeps this estimate valid at different bitrates and playback speeds. */
class StartupReserve {
    private var track = ""
    private var firstMs = 0L
    private var firstAheadMs = 0L
    private var lastMs = 0L
    private var lastAheadMs = 0L

    fun canStartEarly(key: String, nowMs: Long, aheadMs: Long): Boolean {
        if (track != key || aheadMs < lastAheadMs || nowMs - lastMs > 500) {
            track = key
            firstMs = nowMs
            firstAheadMs = aheadMs
        } else if (aheadMs == lastAheadMs) {
            return false
        }
        lastMs = nowMs
        lastAheadMs = aheadMs
        val elapsed = nowMs - firstMs
        // Keep a 2.5 s reserve and observe at least half that interval with 10% headroom.
        return aheadMs >= 2_500 && elapsed >= 1_250 && (aheadMs - firstAheadMs) * 10 >= elapsed * 11
    }
}
