package com.starchord.app.core.remote

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.concurrent.CancellationException

class WebDavBudgetTest {
    private val server = RemoteServerConfig("fixture", "test", RemoteServerType.WEBDAV, "https://fixture.invalid")
    private val root = WebDavScope(server).rootUrl
    private val row = "<response><href>/track.flac</href></response>"

    private fun xml(body: String) = """<multistatus xmlns="DAV:">$body</multistatus>"""
    private fun parse(body: String) = WebDavProtocol.requireListing(xml(body), root, server)

    @Test fun nestingBudgetAppliesDuringParsingEvenToUnknownElements() {
        fun nested(levels: Int) = row + "<x>".repeat(levels) + "</x>".repeat(levels)
        assertEquals(1, parse(nested(31)).tracks.size)
        assertThrows(WebDavListingLimitExceeded::class.java) { parse(nested(32)) }
    }

    @Test fun entryOverflowAndOversizedFieldsNeitherTruncateNorPublish() {
        assertThrows(WebDavListingLimitExceeded::class.java) { parse(row.repeat(10_001)) }
        assertThrows(WebDavListingLimitExceeded::class.java) {
            parse(row + "<response><href>" + "x".repeat(65_537) + "</href></response>")
        }
    }

    @Test fun rejectDtdAndExternalIncludesWithoutDisclosingParserText() {
        for (payload in listOf(
            """<!DOCTYPE multistatus SYSTEM "https://invalid.example/fixture">""" + xml(row),
            xml(row + """<xi:include xmlns:xi="http://www.w3.org/2001/XInclude" href="fixture"/>""")
        )) {
            val failure = assertThrows(IllegalArgumentException::class.java) {
                WebDavProtocol.requireListing(payload, root, server)
            }
            assertEquals("WebDAV 目录响应无效或不完整", failure.message)
        }
    }

    @Test fun cancellationDuringParsingEscapesUnchanged() {
        var calls = 0
        assertThrows(CancellationException::class.java) {
            WebDavProtocol.requireListing(xml(row.repeat(300)), root, server) {
                if (++calls == 2) throw CancellationException()
            }
        }
        assertEquals(2, calls)
    }
}
