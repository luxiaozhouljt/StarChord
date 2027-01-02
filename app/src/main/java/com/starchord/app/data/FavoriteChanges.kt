package com.starchord.app.data

import com.starchord.app.core.library.TrackLibraryEngine
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType

/** A pending removal must survive even when the key is no longer in favoriteKeys. */
internal fun PersistedAppState.editFavorite(track: Track, added: Boolean): PersistedAppState {
    if (!AccountIsolation.isAvailable(track, remoteServers)) return this
    val key = track.stableKey
    val remote = track.sourceType == TrackSourceType.NAVIDROME_SUBSONIC && !track.remoteSongId.isNullOrBlank()
    return copy(
        favoriteKeys = if (added) favoriteKeys + key else favoriteKeys - key,
        pendingFavorites = if (remote) pendingFavorites + (key to added) else pendingFavorites
    )
}

/** A pull does not acknowledge a write. Apply pending edits over this owner's snapshot. */
internal fun PersistedAppState.mergeFavorites(serverId: String, ids: Set<String>): PersistedAppState {
    val owner = remoteServers.singleOrNull { it.id == serverId } ?: return this
    if (!owner.enabled || owner.type != RemoteServerType.NAVIDROME_SUBSONIC) return this
    val prefix = "${TrackSourceType.NAVIDROME_SUBSONIC.name}:$serverId:"
    val merged = TrackLibraryEngine.mergeServerStarredFavorites(favoriteKeys, serverId, ids).toMutableSet()
    for ((key, added) in pendingFavorites) {
        if (key.startsWith(prefix)) {
            if (added) merged.add(key) else merged.remove(key)
        }
    }
    return if (merged == favoriteKeys) this else copy(favoriteKeys = merged)
}

internal fun PersistedAppState.ackFavorite(key: String, added: Boolean): PersistedAppState =
    if (pendingFavorites[key] == added) copy(pendingFavorites = pendingFavorites - key) else this
