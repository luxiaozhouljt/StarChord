package com.starchord.app.core.remote

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SubsonicCatalogTest {
    private val server = RemoteServerConfig(
        "sample", "Sample", RemoteServerType.NAVIDROME_SUBSONIC, "https://fixture.invalid"
    )

    private fun ok(body: String) = """{"subsonic-response":{"status":"ok",$body}}"""

    @Test fun onlyAnExplicitOkWithARecognizedContainerCanReturnAnEmptyPage() {
        for (invalid in listOf(
            "bad", "{}", """{"subsonic-response":{"searchResult3":{}}}""",
            """{"subsonic-response":{"status":"failed","searchResult3":{},"albumList2":{}}}""",
            ok(""""error":{"code":40},"searchResult3":{},"albumList2":{}"""),
            ok(""""searchResult3":null,"albumList2":null"""),
            ok(""""searchResult3":{"song":null},"albumList2":{"album":{}}"""),
            ok(""""searchResult3":{"wrong":[]},"albumList2":{"wrong":[]}""")
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                SubsonicProtocol.parseSearchSongs(invalid, server, true)
            }
            assertThrows(IllegalArgumentException::class.java) { SubsonicProtocol.parseAlbumList(invalid) }
        }
        assertTrue(SubsonicProtocol.parseSearchSongs(ok(""""searchResult3":{}"""), server, true).isEmpty())
        assertTrue(SubsonicProtocol.parseAlbumList(ok(""""albumList2":{"album":[]}""")).isEmpty())
    }

    @Test fun brokenRowsDoNotBecomeShortPagesOrAValidSetOfFavorites() {
        for (invalid in listOf("""{}""", "null", "false", """{"id":null}""", """{"id":" "}""", """{"id":true}""")) {
            val rows = """[{"id":"1"},$invalid]"""
            assertThrows(IllegalArgumentException::class.java) {
                SubsonicProtocol.parseSearchSongs(ok(""""searchResult3":{"song":$rows}"""), server, true)
            }
            assertThrows(IllegalArgumentException::class.java) {
                SubsonicProtocol.parseAlbumList(ok(""""albumList2":{"album":$rows}"""))
            }
            assertNull(SubsonicProtocol.parseStarredSongIds(ok(""""starred2":{"song":$rows}""")))
        }
    }

    @Test fun scanAndStarredResponsesDoNotDefaultToZeroWhenDataIsMissing() {
        for (bad in listOf(
            """{"subsonic-response":{"status":"ok"}}""",
            ok(""""scanStatus":{},"starred2":false"""),
            ok(""""scanStatus":{"scanning":false},"starred2":{"song":"none"}"""),
            ok(""""scanStatus":{"count":20},"starred2":{"song":null}"""),
            ok(""""scanStatus":{"scanning":true,"count":-1},"starred2":{"unknown":[]}""")
        )) {
            assertNull(SubsonicProtocol.parseScanStatus(bad))
            assertNull(SubsonicProtocol.parseStarredSongIds(bad))
        }
        assertEquals(0, SubsonicProtocol.parseScanStatus(ok(""""scanStatus":{"scanning":false,"count":0}"""))?.count)
        assertEquals(emptySet<String>(), SubsonicProtocol.parseStarredSongIds(ok(""""starred":{"album":[]}""")))
    }

    @Test fun albumIdAndBothPublishedSongCountsMustAgree() {
        val header = SubsonicProtocol.parseAlbumList(
            ok(""""albumList2":{"album":[{"id":"a","songCount":1}]}""")
        ).single()
        for (invalid in listOf(
            """{"id":"other","song":[{"id":"1"}]}""",
            """{"id":"a","song":[]}""",
            """{"id":"a","songCount":3,"song":[{"id":"1"}]}""",
            """{"id":"a","songCount":1}""",
            """{"id":"a","song":[{}]}"""
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                SubsonicProtocol.parseAlbumTracks(ok(""""album":$invalid"""), server, true, expectedAlbum = header)
            }
        }
    }
}
