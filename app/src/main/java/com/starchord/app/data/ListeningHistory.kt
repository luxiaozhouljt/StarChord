package com.starchord.app.data

import com.starchord.app.core.model.UserPlaylist

/** The marker, not the playlist name or presence, records this one-time migration. */
internal fun PersistedAppState.seedDefaultPlaylist(now: Long): PersistedAppState {
    if (defaultPlaylistSeeded) return this
    val name = "默认歌单"
    val id = "pl_default"
    val existing = playlists.any { it.id == id || it.name.trim() == name }
    return copy(
        defaultPlaylistSeeded = true,
        playlists = if (existing) playlists else listOf(
            UserPlaylist(id = id, name = name, createdAtMs = now, updatedAtMs = now)
        ) + playlists
    )
}

internal fun PersistedAppState.recordListen(key: String): PersistedAppState {
    // The player can finish a callback after logout. A detached track no longer owns a queue slot.
    if (key.isBlank() || key !in queueTrackKeys) return this
    val previous = listenCounts[key] ?: 0
    if (previous == Int.MAX_VALUE) return this
    return copy(listenCounts = listenCounts + (key to (previous + 1)))
}

internal fun rankedListenCounts(counts: Map<String, Int>): Map<String, Int> =
    counts.entries.filter { it.value > 0 }.sortedByDescending { it.value }.associate { it.toPair() }
