package com.starchord.app.player

/** Main-thread timer. Only time actually playing contributes, never seek position or buffering. */
internal class ListenSession {
    private var key: String? = null
    private var started: Long? = null
    private var remaining = 0L
    private var counted = false

    fun update(id: String?, playing: Boolean, now: Long, newPass: Boolean = false): Long? {
        if (id != key || newPass) {
            key = id
            remaining = 5_000L
            counted = false
            started = null
        }
        if (id == null || counted) return null
        started?.let { remaining = (remaining - (now - it).coerceAtLeast(0L)).coerceAtLeast(0L) }
        started = if (playing) now else null
        return remaining.takeIf { playing }
    }

    fun claim(id: String, now: Long): Boolean {
        val since = started ?: return false
        if (id != key || counted || now - since < remaining) return false
        counted = true
        return true
    }
}
