package com.starchord.app.data

import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.model.UserPlaylist
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistEditsTest {
    private val first = Track("local", "第一首", "", "", "content://media/1")
    private val song = Track(
        "song", "同名曲目", "", "", "https://fixture.invalid/old",
        sourceType = TrackSourceType.NAVIDROME_SUBSONIC, remoteServerId = "A", remoteSongId = "42"
    )
    private val last = song.copy(remoteServerId = "B")
    private val mix = UserPlaylist("mix", "歌单", createdAtMs = 1L, updatedAtMs = 2L)

    @Test fun removesEveryCopyByStableKeyOnlyFromTheSelectedPlaylist() {
        val refreshed = song.copy(uri = "https://fixture.invalid/new")
        val tracks = listOf(first, song, refreshed, last)
        val target = mix.copy(trackKeys = tracks.map { it.stableKey }, importedTracks = tracks)
        val other = target.copy(id = "other")

        val result = listOf(other, target).withoutPlaylistTrack(target.id, song.stableKey, updatedAtMs = 3L)

        val expected = mix.copy(
            trackKeys = listOf(first.stableKey, last.stableKey),
            importedTracks = listOf(first, last),
            updatedAtMs = 3L
        )
        assertEquals(listOf(other, expected), result)
    }

    @Test fun removingADetachedEntryPreservesOtherTitlesAndPlayableTracks() {
        val target = mix.copy(
            trackKeys = listOf(first.stableKey, song.stableKey, last.stableKey),
            importedTracks = listOf(first),
            unavailableTitles = mapOf(song.stableKey to song.title, last.stableKey to last.title)
        )

        val result = listOf(target).withoutPlaylistTrack(target.id, song.stableKey, updatedAtMs = 3L)

        val expected = target.copy(
            trackKeys = listOf(first.stableKey, last.stableKey),
            unavailableTitles = mapOf(last.stableKey to last.title),
            updatedAtMs = 3L
        )
        assertEquals(listOf(expected), result)
    }

    @Test fun removingTheLastTrackKeepsTheEmptyPlaylist() {
        val target = mix.copy(trackKeys = listOf(first.stableKey), importedTracks = listOf(first))
        val result = listOf(target).withoutPlaylistTrack(target.id, first.stableKey, updatedAtMs = 3L)
        assertEquals(listOf(mix.copy(updatedAtMs = 3L)), result)
    }

    @Test fun unknownPlaylistLeavesAllPlaylistsUnchanged() {
        val playlists = listOf(mix.copy(trackKeys = listOf(first.stableKey)))
        assertEquals(playlists, playlists.withoutPlaylistTrack("missing", first.stableKey, updatedAtMs = 3L))
    }

    @Test fun alreadyMissingTrackStillUpdatesTheSelectedPlaylistTime() {
        val target = mix.copy(trackKeys = listOf(first.stableKey), importedTracks = listOf(first))
        val result = listOf(target).withoutPlaylistTrack(target.id, song.stableKey, updatedAtMs = 3L)
        assertEquals(listOf(target.copy(updatedAtMs = 3L)), result)
    }
}
