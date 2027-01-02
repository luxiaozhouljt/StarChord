package com.starchord.app.core.remote

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavListingTest {
    private val server = RemoteServerConfig(
        "one", "Library", RemoteServerType.WEBDAV, "https://dav.invalid", rootPath = "/Library"
    )
    private val root = WebDavScope(server).rootUrl
    private fun xml(body: String) = """<d:multistatus xmlns:d="DAV:">$body</d:multistatus>"""
    private fun entry(href: String, extra: String = "") = "<d:response><d:href>$href</d:href>$extra</d:response>"
    private fun props(status: Int, data: String) =
        "<d:propstat><d:prop>$data</d:prop><d:status>HTTP/1.1 $status Result</d:status></d:propstat>"

    private fun parse(raw: String) = WebDavProtocol.requireListing(raw, root, server)

    @Test fun validEmptyDirectoryIncludesTheRequestedCollection() {
        val self = entry("/Library/", props(200, "<d:resourcetype><d:collection/></d:resourcetype>"))
        val empty = parse(xml(self))
        assertTrue(empty.tracks.isEmpty())
        assertTrue(empty.subdirectories.isEmpty())
        assertEquals(empty, parse(xml(entry(root))))
        assertEquals(empty, parse(xml(entry("readme.txt"))))
    }

    @Test fun ambiguousOrUnreadableRepliesCannotBeMistakenForAnEmptyLibrary() {
        for (body in listOf(
            "", "not xml", "<html/>", "<d:multistatus", "<multistatus xmlns='other'/>",
            "<!DOCTYPE multistatus><multistatus/>", xml(""), xml("<d:error/>"),
            xml("<d:response/>"), xml(entry("")), xml(entry("broken%ZZ.flac")),
            xml(entry("https://outside.invalid/track.flac")), xml(entry("/Library-other/")),
            xml(entry(root) + entry("https://outside.invalid/")), xml(entry(root) + "<d:response/>"),
            xml(entry("first.flac") + entry("second.flac")).dropLast(1)
        )) assertThrows(IllegalArgumentException::class.java) { parse(body) }
        assertThrows(IllegalArgumentException::class.java) {
            WebDavProtocol.requireListing(xml(entry(root)), "https://other.invalid/", server)
        }
    }

    @Test fun oneFailedEntryRejectsTheWholeMultiStatusWithoutReportingServerText() {
        val type = "<d:resourcetype/>"
        for (failure in listOf(
            "<d:status>HTTP/1.1 403 fixture-secret</d:status>",
            "<d:status>HTTP/1.1 500 Error</d:status>",
            "<d:status>invalid</d:status>", "<d:error/>",
            props(404, "<d:displayname/>"), props(503, type), props(200, type) + props(403, type),
            props(200, "<d:displayname/>") + props(404, type)
        )) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                parse(xml(entry("good.flac") + entry("private-name/", failure)))
            }
            assertFalse(error.message.orEmpty().contains("fixture-secret"))
            assertFalse(error.message.orEmpty().contains("private-name"))
            assertFalse(error.message.orEmpty().contains("dav.invalid"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            parse(xml(entry(root, "<d:status>HTTP/1.1 403 Forbidden</d:status>") + entry("good.flac")))
        }
    }

    @Test fun displayLabelsWithoutExtensionsRetainAudioAndSidecars() {
        val label = props(200, "<d:displayname>Song</d:displayname>")
        val result = parse(xml(entry("song.flac", label) + entry("song.lrc", label)))
        assertEquals(root + "song.lrc", result.tracks.single().sidecarLyricUri)
    }

    @Test fun missingOptionalPropertiesDoNotHideSuccessfulEntriesOrOverrideTheirNames() {
        val optional = props(404, "<d:displayname>ignore.txt</d:displayname><d:getcontentlength/>")
        val track = entry("visible.flac", optional + props(200, "<d:resourcetype/>"))
        val folder = entry("Jazz", props(200, "<d:resourcetype><d:collection/></d:resourcetype>"))
        val result = parse(xml(track + folder + entry("https://outside.invalid/hidden.flac")))
        assertEquals("visible", result.tracks.single().title)
        assertEquals(root + "Jazz", result.subdirectories.single().absoluteUrl)
    }
}
