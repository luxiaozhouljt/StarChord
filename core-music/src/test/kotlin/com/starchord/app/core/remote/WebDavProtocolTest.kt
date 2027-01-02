package com.starchord.app.core.remote

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavProtocolTest {

    private val server = RemoteServerConfig(
        id = "dav1",
        name = "Home Alist WebDAV",
        type = RemoteServerType.WEBDAV,
        baseUrl = "http://100.64.0.8:5244/dav",
        username = "admin",
        password = "pw",
        rootPath = "/Music",
        allowLocalHttp = true
    )

    private val secure = server.copy(baseUrl = "https://dav.example/dav/", allowLocalHttp = false)

    @Test
    fun `same origin uses effective ports and exact root segments`() {
        val scope = WebDavScope(secure)
        assertEquals("https://dav.example/dav/Music/", scope.rootUrl)
        assertTrue(scope.contains("https://DAV.EXAMPLE:443/dav/Music"))
        assertTrue(scope.contains("https://dav.example/dav/%4Dusic/Artist/Title.mp3"))
        for (url in listOf(
            "http://dav.example/dav/Music/", "https://dav.example:444/dav/Music/",
            "https://dav.example:/dav/Music/", "https://dav.example:65536/dav/Music/",
            "https://dav.example.other/dav/Music/", "https://dav.example./dav/Music/",
            "https://user@dav.example/dav/Music/", "https://@dav.example/dav/Music/",
            "https://dav.example/dav/music/", "https://dav.example/dav/Music-Old/",
            "https://dav.example/dav/", "https://dav.example/dav/Music/#album",
            "/dav/Music/title.mp3", "//dav.example/dav/Music/", "title.mp3"
        )) assertFalse(scope.contains(url))
    }

    @Test
    fun `root account accepts a bare origin and forbids ambiguous authorities`() {
        val root = WebDavScope(secure.copy(baseUrl = "https://dav.example:443", rootPath = "/"))
        assertTrue(root.contains("https://dav.example"))
        assertEquals("https://dav.example", root.resolve(root.rootUrl, "https://dav.example"))
        assertEquals("https://dav.example/title.mp3", root.resolve("https://dav.example", "title.mp3"))
        assertNull(root.resolve(root.rootUrl, "https:track.mp3"))
        assertNull(root.resolve(root.rootUrl, "//dav.example:444/"))
        assertNull(root.resolve(root.rootUrl, "///other.example/"))
        val local = WebDavScope(server.copy(baseUrl = "http://127.0.0.1/dav"))
        assertTrue(local.contains("http://127.0.0.1:80/dav/Music/song.mp3"))
        assertFalse(local.contains("http://127.0.0.1:5244/dav/Music/song.mp3"))
    }

    @Test
    fun `scope requires confirmed transport and an unambiguous WebDAV root`() {
        for (invalid in listOf(
            server.copy(allowLocalHttp = false), server.copy(baseUrl = "http://public.example"),
            secure.copy(type = RemoteServerType.NAVIDROME_SUBSONIC),
            secure.copy(baseUrl = "https://name@dav.example/dav"),
            secure.copy(baseUrl = "https://dav.example/dav?folder=1"),
            secure.copy(rootPath = "/Music/../"), secure.copy(rootPath = "/Music%2fAlbum")
        )) assertThrows(IllegalArgumentException::class.java) { WebDavScope(invalid) }
    }

    @Test
    fun `relative entries and redirects must stay inside the validated directory`() {
        val scope = WebDavScope(secure)
        val base = scope.rootUrl + "Album/"
        assertEquals(base + "A+B%20Song.mp3", scope.resolve(base, "./A+B Song.mp3"))
        assertEquals(base + "cover.jpg", scope.resolve(base, "cover.jpg"))
        assertEquals(base + "cover.jpg?size=2", scope.resolve(base + "cover.jpg?size=1", "?size=2"))
        assertEquals(base + "cover.jpg", scope.resolve(base, "//dav.example/dav/Music/Album/cover.jpg"))
        assertNull(scope.resolve("https://other.example/dav/Music/", scope.rootUrl))
        for (ref in listOf(
            "//other.example/dav/Music/", "/dav/Music2/", "/dav/music/",
            "../", "%2e./", ".%2E/", "%252E%252E/", "sub//child/", "sub%2fchild.mp3",
            "sub%5Cchild.mp3", "%00.mp3", "invalid%zz.mp3", "invalid%FF.mp3", "unsafe#fragment"
        )) assertNull(scope.resolve(base, ref))
    }

    @Test
    fun `PROPFIND rejects out of scope directories audio covers and lyrics before pairing`() {
        val xml = """
            <D:multistatus xmlns:D="DAV:">
                <D:response><D:href>/dav/Music/</D:href></D:response>
                <D:response><D:href>//other.example/dav/Music/Album/</D:href></D:response>
                <D:response><D:href>/dav/Music2/Album/</D:href></D:response>
                <D:response><D:href>https://dav.example:8443/dav/Music/track.mp3</D:href></D:response>
                <D:response><D:href>/dav/music/cover.jpg</D:href></D:response>
                <D:response><D:href>https://other.example/dav/Music/A+B.lrc</D:href></D:response>
                <D:response><D:href>Jazz/</D:href></D:response>
                <D:response><D:href>A+B.mp3</D:href></D:response>
            </D:multistatus>
        """.trimIndent()
        val root = WebDavScope(secure).rootUrl
        val listing = WebDavProtocol.parsePropfindXml(xml, root.trimEnd('/'), secure)
        assertEquals(root + "Jazz/", listing.subdirectories.single().absoluteUrl)
        val track = listing.tracks.single()
        assertEquals(secure.id, track.remoteServerId)
        assertEquals(root + "A+B.mp3", track.uri)
        assertEquals("A+B", track.title)
        assertNull(track.artworkUri)
        assertNull(track.sidecarLyricUri)
        val wrongBase = WebDavProtocol.parsePropfindXml(xml, "https://other.example/dav/Music/", secure)
        assertTrue(wrongBase.tracks.isEmpty() && wrongBase.subdirectories.isEmpty())
    }

    @Test
    fun `unicode and literal plus signs survive normalization and relative file matching`() {
        val music = secure.copy(rootPath = "/乐+团 🎶")
        val root = WebDavScope(music).rootUrl
        assertTrue(root.endsWith("/%E4%B9%90+%E5%9B%A2%20%F0%9F%8E%B6/"))
        val xml = """
            <D:multistatus xmlns:D="DAV:">
              <D:response><D:href>声+音 01.mp3</D:href></D:response>
              <D:response><D:href>声%2B音%2001.lrc</D:href></D:response>
              <D:response><D:href>cover.jpg</D:href></D:response>
            </D:multistatus>
        """.trimIndent()
        val track = WebDavProtocol.parsePropfindXml(xml, root, music).tracks.single()
        assertEquals("乐+团 🎶", track.album)
        assertEquals("声+音 01", track.title)
        assertEquals(root + "cover.jpg", track.artworkUri)
        assertEquals(root + "%E5%A3%B0%2B%E9%9F%B3%2001.lrc", track.sidecarLyricUri)
    }

    @Test
    fun `parses WebDAV PROPFIND XML, skips self directory, pairs cover art and sidecar lrc`() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/dav/Music/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/Music/Jazz/</D:href>
                <D:propstat><D:prop><D:displayname>Jazz</D:displayname><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/Music/cover.jpg</D:href>
                <D:propstat><D:prop><D:getcontenttype>image/jpeg</D:getcontenttype><D:getcontentlength>42100</D:getcontentlength></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/Music/01%20-%20%E5%91%A8%E6%9D%B0%E4%BC%A6%20-%20%E5%A4%9C%E6%9B%B2.flac</D:href>
                <D:propstat><D:prop><D:getcontenttype>audio/flac</D:getcontenttype><D:getcontentlength>28400123</D:getcontentlength></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/Music/01%20-%20%E5%91%A8%E6%9D%B0%E4%BC%A6%20-%20%E5%A4%9C%E6%9B%B2.lrc</D:href>
                <D:propstat><D:prop><D:getcontenttype>text/plain</D:getcontenttype><D:getcontentlength>1024</D:getcontentlength></D:prop></D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        val listing = WebDavProtocol.parsePropfindXml(
            xmlContent = xml,
            requestedDirUrl = "http://100.64.0.8:5244/dav/Music/",
            server = server
        )

        assertEquals(1, listing.subdirectories.size)
        assertEquals("Jazz", listing.subdirectories[0].name)

        assertEquals(1, listing.tracks.size)
        val track = listing.tracks[0]
        assertEquals("夜曲", track.title)
        assertEquals("周杰伦", track.artist)
        assertEquals("FLAC", track.qualityInfo.badgeText)
        assertEquals("http://100.64.0.8:5244/dav/Music/cover.jpg", track.artworkUri)
        assertNotNull(track.sidecarLyricUri)
        assertTrue(track.sidecarLyricUri!!.endsWith(".lrc"))
    }

    @Test
    fun `builds valid Basic Auth header`() {
        val header = WebDavProtocol.buildBasicAuthHeader("admin", "pw")
        assertEquals("Basic YWRtaW46cHc=", header)
    }

    @Test
    fun `encodes spaces and Chinese segments in WebDAV directory URLs and parses PROPFIND cleanly`() {
        val cjkServer = server.copy(rootPath = "/我的音乐/My Jazz")
        val encodedUrl = WebDavProtocol.buildDirectoryUrl(cjkServer)
        assertEquals("http://100.64.0.8:5244/dav/%E6%88%91%E7%9A%84%E9%9F%B3%E4%B9%90/My%20Jazz/", encodedUrl)

        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/dav/%E6%88%91%E7%9A%84%E9%9F%B3%E4%B9%90/My%20Jazz/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/%E6%88%91%E7%9A%84%E9%9F%B3%E4%B9%90/My%20Jazz/Miles%20Davis%20-%20Blue%20in%20Green.flac</D:href>
                <D:propstat><D:prop><D:getcontenttype>audio/flac</D:getcontenttype></D:prop></D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        val listing = WebDavProtocol.parsePropfindXml(xml, encodedUrl, cjkServer)
        assertEquals(1, listing.tracks.size)
        assertEquals("Blue in Green", listing.tracks[0].title)
        assertEquals("Miles Davis", listing.tracks[0].artist)
        assertEquals("My Jazz", listing.tracks[0].album)
    }
}
