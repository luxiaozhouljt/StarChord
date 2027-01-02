package com.starchord.app.core.library

import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class TrackFolderGroupsTest {
    private fun song(id: String, folder: String) =
        Track(id, "Song $id", "Artist", "Album", "file:///$id", folderName = folder)

    @Test
    fun `folder counts and drill down share the same members across visible sources`() {
        val local = song("1", " My  Music ")
        val dav = song("2", "my\tmusic").copy(
            sourceType = TrackSourceType.WEBDAV, remoteServerId = "dav",
            uri = "https://dav.example/MyMusic/Track.flac"
        )
        val server = song("3", "MY MUSIC").copy(
            sourceType = TrackSourceType.NAVIDROME_SUBSONIC, remoteServerId = "server", remoteSongId = "3"
        )
        val other = song("4", "Music")
        val tracks = listOf(local, dav, other, server)
        val folders = TrackLibraryEngine.groupFolders(tracks)
        assertEquals(listOf("music", "my music"), folders.map { it.key })
        val selected = folders.last()
        assertEquals(local.folderName, selected.name)
        assertEquals(listOf(local, dav, server), selected.tracks)
        for (folder in folders) {
            val detail = TrackLibraryEngine.findFolder(folders, folder.name)
            assertSame(folder.tracks, detail?.tracks)
            assertEquals(folder.tracks, TrackLibraryEngine.filterByFolder(tracks, folder.name))
        }
        assertEquals(tracks.size, folders.sumOf { it.tracks.size })
    }

    @Test
    fun `empty whitespace and literal default share the default display name`() {
        val tracks = listOf(song("1", ""), song("2", " \t "), song("3", "默认目录"))
        val folders = TrackLibraryEngine.groupFolders(tracks)
        val group = folders.single()
        assertEquals("默认目录", group.name)
        assertEquals(tracks, group.tracks)
        assertSame(group, TrackLibraryEngine.findFolder(folders, "\n"))
    }

    @Test
    fun `a restored title resolves only the new visible scope and never rewrites identities`() {
        val original = song("1", "Live Set")
        val current = song("2", "LIVE  SET").copy(
            sourceType = TrackSourceType.WEBDAV, remoteServerId = "dav",
            uri = "https://dav.example/Mix/Take.flac"
        )
        val alternate = current.copy(id = "3", uri = "https://dav.example/mix/take.flac")
        val groups = TrackLibraryEngine.groupFolders(listOf(current, alternate))
        val selected = requireNotNull(TrackLibraryEngine.findFolder(groups, original.folderName))
        assertEquals(current.folderName, selected.name)
        assertSame(current, selected.tracks.first())
        assertSame(alternate, selected.tracks.last())
        assertEquals(2, selected.tracks.map { it.stableKey }.distinct().size)
        assertNull(TrackLibraryEngine.findFolder(groups, "unrelated"))
        assertNull(TrackLibraryEngine.findFolder(TrackLibraryEngine.groupFolders(emptyList()), original.folderName))
    }
}
