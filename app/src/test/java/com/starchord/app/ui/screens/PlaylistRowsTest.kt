package com.starchord.app.ui.screens

import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.model.UserPlaylist
import com.starchord.app.data.withoutPlaylistTrack
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistRowsTest {
    private val first = Track("1", "第一首", "", "", "content://media/1")
    private val second = Track("2", "第二首", "", "", "content://media/2")
    private val old = Track(
        "remote", "原账号的音乐", "演奏者", "专辑", "https://fixture.invalid/audio",
        sourceType = TrackSourceType.NAVIDROME_SUBSONIC, remoteServerId = "A", remoteSongId = "same"
    )

    @Test fun detachedEntriesKeepPositionsButNeverEnterPlaybackOrBatchActions() {
        val playlist = UserPlaylist(
            "mix", "混合歌单", trackKeys = listOf(first.stableKey, old.stableKey, second.stableKey),
            unavailableTitles = mapOf(old.stableKey to old.title)
        )
        // A stale copy from the old queue and the same song on account B cannot fill A's slot.
        val resolved = listOf(old.copy(remoteServerId = "B"), old, second, first)
        val rows = PlaylistRows(playlist, resolved)
        assertEquals(playlist.trackKeys, rows.entries.map { it.key })
        assertEquals(listOf(0, null, 1), rows.entries.map { it.playIndex })
        assertEquals(old.title, rows.entries[1].unavailableTitle)
        assertEquals(listOf(first, second), rows.tracks)
    }

    @Test fun allDetachedPlaylistRemainsVisibleAndRemovableAfterRestart() {
        val before = UserPlaylist(
            "remote", "原歌单", listOf(old.stableKey, old.stableKey),
            unavailableTitles = mapOf(old.stableKey to old.title)
        )
        val json = Json.encodeToString(before)
        assertFalse(json.contains(old.uri))
        val restored = Json.decodeFromString<UserPlaylist>(json)
        val rows = PlaylistRows(restored, emptyList())
        assertTrue(rows.tracks.isEmpty())
        assertEquals(before.trackKeys, rows.entries.map { it.key })
        assertEquals(listOf(old.title, old.title), rows.entries.map { it.unavailableTitle })

        val removed = listOf(restored)
            .withoutPlaylistTrack(restored.id, rows.entries.first().key, updatedAtMs = 1L)
            .single()
        assertEquals(emptyList<String>(), removed.trackKeys)
        assertTrue(removed.unavailableTitles.isEmpty())
        assertTrue(PlaylistRows(removed, emptyList()).entries.isEmpty())
    }

    @Test fun preIsolationPlaylistDecodesWithoutCreatingUnavailableSlots() {
        val legacy = Json.decodeFromString<UserPlaylist>("""{"id":"list","name":"本地","trackKeys":["one"]}""")
        assertTrue(legacy.unavailableTitles.isEmpty())
        assertEquals(listOf("one"), legacy.trackKeys)
    }
}
