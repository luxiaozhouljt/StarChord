package com.starchord.app.ui.screens

import com.starchord.app.core.model.Track
import com.starchord.app.core.model.UserPlaylist

/** Row positions include detached entries. Player indices only count playable songs. */
internal class PlaylistRows(playlist: UserPlaylist, resolved: List<Track>) {
    data class Entry(val key: String, val playIndex: Int?, val unavailableTitle: String?)

    val tracks: List<Track>
    val entries: List<Entry>

    init {
        val byKey = resolved.associateBy { it.stableKey }
        val playable = mutableListOf<Track>()
        entries = playlist.trackKeys.mapNotNull { key ->
            val title = playlist.unavailableTitles[key]
            if (title != null) {
                Entry(key, null, title.ifBlank { "未命名曲目" })
            } else {
                val track = byKey[key] ?: return@mapNotNull null
                playable.add(track)
                Entry(key, playable.lastIndex, null)
            }
        }
        tracks = playable
    }
}
