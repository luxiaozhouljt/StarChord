package com.starchord.app.data

import com.starchord.app.core.model.UserPlaylist

internal fun List<UserPlaylist>.withoutPlaylistTrack(
    playlistId: String,
    trackKey: String,
    updatedAtMs: Long
): List<UserPlaylist> = map { pl ->
    if (pl.id != playlistId) pl else pl.copy(
        trackKeys = pl.trackKeys.filterNot { it == trackKey },
        unavailableTitles = pl.unavailableTitles - trackKey,
        importedTracks = pl.importedTracks.filterNot { it.stableKey == trackKey },
        updatedAtMs = updatedAtMs
    )
}
