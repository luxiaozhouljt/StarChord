package com.starchord.app.core.remote

import com.starchord.app.core.library.TrackLibraryEngine
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavResourcesTest {
    private val server = RemoteServerConfig("s", "Test", RemoteServerType.WEBDAV, "https://dav.invalid",
        rootPath = "/音+乐/100% 🎧")
    private val root = WebDavScope(server).rootUrl

    private fun list(vararg names: String): List<Track> {
        val body = names.joinToString("") { name ->
            val path = name.substringBefore('|')
            val props = if ('|' in name) {
                "<d:propstat><d:prop><d:displayname>${name.substringAfter('|')}</d:displayname></d:prop></d:propstat>"
            } else ""
            "<d:response><d:href>$path</d:href>$props</d:response>"
        }
        return WebDavProtocol.requireListing("""<d:multistatus xmlns:d="DAV:">$body</d:multistatus>""", root, server).tracks
    }

    @Test fun plusPercentAndSupplementaryUnicodeRoundTripWithoutChangingTheKey() {
        assertTrue(root.endsWith("/100%25%20%F0%9F%8E%A7/"))
        val track = list("A+B%25🎶.flac", "A%2BB%25🎶.lrc").single()
        assertEquals("100% 🎧", track.folderName)
        assertEquals("A+B%🎶", track.title)
        assertEquals(root + "A+B%25%F0%9F%8E%B6.flac", track.uri)
        assertEquals(root + "A%2BB%25%F0%9F%8E%B6.lrc", track.sidecarLyricUri)
        assertEquals("WEBDAV:dav_s_${Track.shortHash(track.uri)}:${Track.shortHash(track.uri)}", track.stableKey)
    }

    @Test fun exactCaseSidecarsDoNotCrossBetweenTwoDifferentSongs() {
        val (upper, lower) = list("Song.mp3", "song.mp3", "song.lrc", "Song.lrc")
        assertEquals(root + "Song.lrc", upper.sidecarLyricUri)
        assertEquals(root + "song.lrc", lower.sidecarLyricUri)
        val noExact = list("Song.mp3", "song.mp3", "SONG.lrc")
        assertTrue(noExact.all { it.sidecarLyricUri == null })
        assertNull(list("Song.mp3", "SONG.lrc", "song.lrc").single().sidecarLyricUri)
        assertEquals(root + "SONG.LRC", list("Song.mp3", "SONG.LRC").single().sidecarLyricUri)
    }

    @Test fun labelsAndOtherDirectoriesDoNotMisidentifyFiles() {
        val song = list("a.flac|Live 3.0", "a.lrc|Caption 2.0", "other/a.lrc").single()
        assertEquals(root + "a.lrc", song.sidecarLyricUri)
        assertEquals(root + "a.flac", song.uri)
        assertNull(list("a.flac", "other/a.lrc").single().sidecarLyricUri)
    }

    @Test fun queryAndPathCaseSurviveBothDeduplicationPassesForDavAndImportedStreams() {
        for (type in listOf(TrackSourceType.WEBDAV, TrackSourceType.EXTERNAL_STREAM)) {
            val song = Track("id", "Track", "A", "", "https://dav.invalid/Album/A.mp3?part=X", durationMs = 60000,
                sourceType = type, remoteServerId = if (type == TrackSourceType.WEBDAV) server.id else null)
            val query = song.copy(uri = song.uri.replace("part=X", "part=x"))
            val other = song.copy(uri = song.uri.replace("/Album/", "/album/"))
            val alias = song.copy(uri = song.uri.replace("https://dav", "HTTPS://DAV"))
            val tracks = listOf(song, query, other)
            assertEquals(tracks, TrackLibraryEngine.deduplicate(tracks + alias + song))
            assertEquals(3, tracks.map { it.stableKey }.distinct().size)
        }
    }
}
