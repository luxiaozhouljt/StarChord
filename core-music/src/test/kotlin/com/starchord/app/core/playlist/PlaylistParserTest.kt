package com.starchord.app.core.playlist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistParserTest {

    @Test
    fun `parses M3U8 with BOM, EXTINF artist-title split, comments, and deduplication`() {
        val m3u = """
            |${'\uFEFF'}#EXTM3U
            |#PLAYLIST:Late Night Vinyl
            |#EXTVLCOPT:network-caching=1000
            |#EXTINF:292,Johann Sebastian Bach - Goldberg Variations Aria
            |https://example.org/audio/bach-aria.flac
            |#EXTINF:-1,Ambient Radio Stream
            |https://example.org/live/stream.mp3
            |#EXTINF:292,Duplicate Should Skip
            |https://example.org/audio/bach-aria.flac
            |not_a_valid_uri
        """.trimMargin()

        val result = PlaylistParser.parseM3u(m3u)
        assertEquals("Late Night Vinyl", result.name)
        assertEquals("M3U8", result.format)
        assertEquals(2, result.tracks.size)
        assertEquals(2, result.skippedCount)

        assertEquals("Goldberg Variations Aria", result.tracks[0].title)
        assertEquals("Johann Sebastian Bach", result.tracks[0].artist)
        assertEquals(292_000L, result.tracks[0].durationMs)
        assertEquals("FLAC", result.tracks[0].qualityInfo.formatLabel)

        assertEquals("Ambient Radio Stream", result.tracks[1].title)
        assertEquals("未知艺术家", result.tracks[1].artist)
        assertEquals(0L, result.tracks[1].durationMs)
    }

    @Test
    fun `parses JSON playlist object and bare JSON array ignoring unknown fields`() {
        val jsonObj = """
            {
              "name": "Hi-Fi Reference",
              "extraField": 123,
              "tracks": [
                {
                  "title": "Morning Mood",
                  "artist": "Edvard Grieg",
                  "url": "https://example.org/grieg.flac",
                  "durationSec": 229,
                  "sampleRateHz": 48000,
                  "bitDepth": 24,
                  "unknown": true
                },
                {
                  "title": "Bad Entry",
                  "url": ""
                }
              ]
            }
        """.trimIndent()

        val parsed = PlaylistParser.parseAuto(jsonObj)
        assertEquals("Hi-Fi Reference", parsed.name)
        assertEquals("JSON", parsed.format)
        assertEquals(1, parsed.tracks.size)
        assertEquals(1, parsed.skippedCount)
        assertEquals("Hi-Res", parsed.tracks[0].qualityInfo.badgeText)
        assertEquals(229_000L, parsed.tracks[0].durationMs)

        val bareArray = """
            [
              { "title": "Overture", "artist": "Mozart", "uri": "https://example.org/figaro.mp3", "bitrateKbps": 201 }
            ]
        """.trimIndent()
        val arrayParsed = PlaylistParser.parseJson(bareArray, fallbackName = "Array Mix")
        assertEquals("Array Mix", arrayParsed.name)
        assertEquals(1, arrayParsed.tracks.size)
        assertEquals("MP3 · 201k", arrayParsed.tracks[0].qualityInfo.badgeText)
    }

    @Test
    fun `exports M3U8 and JSON round-trip accurately`() {
        val initial = PlaylistParser.parseM3u(
            """
            #EXTM3U
            #PLAYLIST:RoundTrip
            #EXTINF:180,Artist A - Track A
            https://example.org/a.flac
            """.trimIndent()
        )

        val exportedM3u = PlaylistParser.exportM3u8(initial.name, initial.tracks)
        val reParsedM3u = PlaylistParser.parseM3u(exportedM3u)
        assertEquals(initial.name, reParsedM3u.name)
        assertEquals(1, reParsedM3u.tracks.size)
        assertEquals("Track A", reParsedM3u.tracks[0].title)

        val exportedJson = PlaylistParser.exportJson(initial.name, initial.tracks)
        val reParsedJson = PlaylistParser.parseJson(exportedJson)
        assertEquals(initial.name, reParsedJson.name)
        assertEquals(1, reParsedJson.tracks.size)
        assertTrue(reParsedJson.tracks[0].uri.endsWith("/a.flac"))
    }
}
