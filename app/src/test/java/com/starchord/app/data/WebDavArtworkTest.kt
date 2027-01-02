package com.starchord.app.data

import coil3.toUri
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.IOException

class WebDavArtworkTest {
    private val first = RemoteServerConfig(
        "one", "NAS", RemoteServerType.WEBDAV, "https://library.example/dav",
        username = "fixture-user", password = "fixture-password", rootPath = "Music"
    )
    private val second = first.copy(id = "two", username = "another-user")
    private val song = Track(
        "song", "Song", "Artist", "Album", "https://library.example/dav/Music/song.flac",
        artworkUri = "https://library.example/dav/Music/A+B%20C/cover.jpg",
        sourceType = TrackSourceType.WEBDAV, remoteServerId = first.id
    )

    @Before fun register() = RemoteAuthRegistry.updateServers(listOf(first, second))
    @After fun clear() = RemoteAuthRegistry.updateServers(emptyList())

    @Test fun sameAddressUsesTheActualCoverOwnersSessionAndCache() {
        val other = song.copy(remoteServerId = second.id)
        val groupModel = listOf(song.copy(artworkUri = null), other, song).firstArtworkModelUri()!!
        val model = song.artworkModelUri()!!
        assertNotEquals(model, groupModel)
        val a = WebDavArtwork.resolve(model.toUri())!!
        val b = WebDavArtwork.resolve(groupModel.toUri())!!
        assertEquals(a.session.artworkKey, model.toUri().authority)
        assertNull(RemoteAuthRegistry.sessionByKey(a.session.artworkKey))
        assertNull(RemoteAuthRegistry.sessionByArtworkKey(a.session.key))
        assertSame(RemoteAuthRegistry.sessionFor(first.id), a.session)
        assertSame(RemoteAuthRegistry.sessionFor(second.id), b.session)
        assertEquals(song.artworkUri, a.url)
        assertNotEquals(a.diskKey, b.diskKey)
        for (key in listOf(model, a.diskKey)) {
            assertFalse(key.contains(first.username))
            assertFalse(key.contains(first.password))
        }
    }

    @Test fun removalAndAccountChangesInvalidateOldModelsButAnUnchangedAccountCanReuseDisk() {
        val old = song.artworkModelUri()!!.toUri()
        val key = WebDavArtwork.resolve(old)!!.diskKey
        clear()
        assertNull(song.artworkModelUri())
        assertThrows(IOException::class.java) { WebDavArtwork.resolve(old) }
        register()
        val current = song.artworkModelUri()!!.toUri()
        assertNotEquals(old, current)
        assertEquals(key, WebDavArtwork.resolve(current)!!.diskKey)
        RemoteAuthRegistry.updateServers(listOf(first.copy(username = "changed")))
        assertThrows(IOException::class.java) { WebDavArtwork.resolve(current) }
        assertNotEquals(key, WebDavArtwork.resolve(song.artworkModelUri()!!.toUri())!!.diskKey)
    }

    @Test fun outOfScopeAndDisabledCoversNeverFallBackToAnAnonymousOrDifferentAccount() {
        for (url in listOf("https://library.example/dav/Music2/cover.jpg", "https://other.example/cover.jpg")) {
            assertNull(song.copy(artworkUri = url).artworkModelUri())
        }
        RemoteAuthRegistry.updateServers(listOf(first.copy(enabled = false), second))
        assertNull(song.artworkModelUri())
        val available = song.copy(remoteServerId = second.id)
        assertEquals(available.artworkModelUri(), listOf(song, available).firstArtworkModelUri())
    }

    @Test fun ordinaryCoversStayUnboundAndImportedTracksCannotSelectAPrivateModel() {
        val external = song.copy(sourceType = TrackSourceType.EXTERNAL_STREAM)
        assertEquals(song.artworkUri, external.artworkModelUri())
        assertNull(WebDavArtwork.resolve(external.artworkModelUri()!!.toUri()))
        assertNull(external.copy(artworkUri = song.artworkModelUri()).artworkModelUri())
        val local = song.copy(sourceType = TrackSourceType.LOCAL_MEDIA_STORE, artworkUri = "local-audio-art://42/7")
        assertEquals(local.artworkUri, local.artworkModelUri())
        // A Subsonic track bound to a DAV server is not a public image.
        assertNull(song.copy(sourceType = TrackSourceType.NAVIDROME_SUBSONIC).artworkModelUri())
    }
}
