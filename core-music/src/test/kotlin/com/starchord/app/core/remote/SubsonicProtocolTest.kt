package com.starchord.app.core.remote

import com.starchord.app.core.model.AudioQualityTier
import com.starchord.app.core.model.CellularBitratePolicy
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubsonicProtocolTest {

    private val server = RemoteServerConfig(
        id = "srv1",
        name = "Home PC Navidrome",
        type = RemoteServerType.NAVIDROME_SUBSONIC,
        baseUrl = "http://100.64.0.8:4533/",
        username = "musicfan",
        password = "secret",
        wifiRawLossless = true,
        cellularPolicy = CellularBitratePolicy.BALANCED_192
    )

    @Test fun streamParametersPreserveEscapingOrderAndEndpointOverrides() {
        val host = server.copy(username = "名字 +&/")
        val token = SubsonicProtocol.md5Hex("secreta+b")
        val url = SubsonicProtocol.buildStreamUrl(host, "a b/+", false, "a+b", 10)
        val path = "http://100.64.0.8:4533/rest/stream.view"
        val auth = "u=%E5%90%8D%E5%AD%97+%2B%26%2F&t=$token&s=a%2Bb&v=1.16.1&c=StarChord&f=json"
        assertEquals("$path?$auth&id=a+b%2F%2B&format=mp3&maxBitRate=192&timeOffset=10", url)
        val params = linkedMapOf("f" to "xml", "part name" to "a&b")
        assertEquals("$path?${auth.removeSuffix("json")}xml&part+name=a%26b",
            SubsonicProtocol.buildEndpointUrl(host, "stream.view", params, "a+b"))
    }

    @Test
    fun `original data estimate prefers the server file size regardless of requested bitrate`() {
        val json = """{"subsonic-response":{"status":"ok","searchResult3":{"song":[{"id":"1","duration":240,"size":32100000,"bitRate":1000,"suffix":"flac"}]}}}"""
        val song = SubsonicProtocol.parseSearchSongs(json, server, isOnWifi = false).single()
        assertEquals(32.1, song.originalSizeMb!!, 0.001)
        assertEquals(30.0, song.copy(sourceSizeBytes = 0).originalSizeMb!!, 0.001)
    }

    @Test
    fun `old remote catalog without file size needs both duration and bitrate for an estimate`() {
        val json = """{"subsonic-response":{"status":"ok","searchResult3":{"song":[{"id":"1","duration":120},{"id":"2","size":-5,"bitRate":700}]}}}"""
        val songs = SubsonicProtocol.parseSearchSongs(json, server, isOnWifi = false)
        assertEquals(2, songs.size)
        assertTrue(songs.all { it.originalSizeMb == null })
    }

    @Test
    fun `builds valid salted MD5 auth token and adaptive Wi-Fi vs cellular stream URLs`() {
        val expectedToken = SubsonicProtocol.md5Hex("secret" + "abc123")
        val wifiUrl = SubsonicProtocol.buildStreamUrl(server, songId = "song-99", isOnWifi = true, saltOverride = "abc123")
        assertTrue(wifiUrl.startsWith("http://100.64.0.8:4533/rest/stream.view?"))
        assertTrue(wifiUrl.contains("u=musicfan"))
        assertTrue(wifiUrl.contains("t=$expectedToken"))
        assertTrue(wifiUrl.contains("s=abc123"))
        assertTrue(wifiUrl.contains("format=raw"))
        assertFalse(wifiUrl.contains("maxBitRate="))

        val cellUrl = SubsonicProtocol.buildStreamUrl(server, songId = "song-99", isOnWifi = false, saltOverride = "abc123")
        assertTrue(cellUrl.contains("format=mp3"))
        assertTrue(cellUrl.contains("maxBitRate=192"))
    }

    @Test
    fun `manual quality selects the same URL and cache variant on either network`() {
        for (policy in CellularBitratePolicy.entries) {
            val fixed = server.copy(playbackOverride = policy)
            for (wifi in listOf(true, false)) {
                val url = SubsonicProtocol.buildStreamUrl(fixed, "track", wifi)
                val variant = SubsonicProtocol.buildStreamVariantKey(fixed, wifi)
                if (policy.bitrateKbps == 0) {
                    assertEquals("raw", variant)
                    assertTrue(url.contains("format=raw"))
                    assertFalse(url.contains("maxBitRate="))
                } else {
                    assertEquals("mp3_${policy.bitrateKbps}", variant)
                    assertTrue(url.contains("format=mp3"))
                    assertTrue(url.contains("maxBitRate=${policy.bitrateKbps}"))
                }
            }
        }
    }

    @Test
    fun `automatic quality retains independent preferences after saving a manual selection`() {
        val custom = server.copy(
            wifiPolicy = CellularBitratePolicy.HIGH_320,
            cellularPolicy = CellularBitratePolicy.SAVER_128,
            playbackOverride = CellularBitratePolicy.RAW_LOSSLESS
        )
        val restored = Json.decodeFromString<RemoteServerConfig>(Json.encodeToString(custom))
        assertEquals("raw", SubsonicProtocol.buildStreamVariantKey(restored, false))
        val auto = restored.copy(playbackOverride = null)
        assertEquals("mp3_320", SubsonicProtocol.buildStreamVariantKey(auto, true))
        assertEquals("mp3_128", SubsonicProtocol.buildStreamVariantKey(auto, false))
        assertTrue(SubsonicProtocol.buildStreamUrl(auto, "song", true).contains("maxBitRate=320"))
        assertTrue(SubsonicProtocol.buildStreamUrl(auto, "song", false).contains("maxBitRate=128"))
    }

    @Test
    fun `previous server configurations preserve their mobile quality and use auto by default`() {
        val legacy = Json.decodeFromString<RemoteServerConfig>(
            """{"id":"s","name":"Home","type":"NAVIDROME_SUBSONIC","baseUrl":"https://example.invalid","wifiRawLossless":true,"cellularPolicy":"SAVER_128"}"""
        )
        assertEquals(null, legacy.playbackOverride)
        assertEquals("raw", SubsonicProtocol.buildStreamVariantKey(legacy, true))
        assertEquals("mp3_128", SubsonicProtocol.buildStreamVariantKey(legacy, false))
    }

    @Test
    fun `parses ping ok and error responses`() {
        val okJson = """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome","serverVersion":"0.55.0","openSubsonic":true}}"""
        val ok = SubsonicProtocol.parsePing(okJson)
        assertTrue(ok.ok)
        assertEquals("navidrome", ok.serverType)
        assertTrue(ok.openSubsonic)

        val errJson = """{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Wrong username or password"}}}"""
        val fail = SubsonicProtocol.parsePing(errJson)
        assertFalse(fail.ok)
        assertEquals("Wrong username or password", fail.errorMessage)
    }

    @Test
    fun `parses album tracks with truthful lossless and lossy audio quality badges`() {
        val albumJson = """
            {
              "subsonic-response": {
                "status": "ok",
                "album": {
                  "id": "al-1",
                  "name": "Midnight Jazz",
                  "coverArt": "al-1",
                  "song": [
                    {
                      "id": "s1",
                      "title": "Blue Velvet",
                      "artist": "Miles Trio",
                      "album": "Midnight Jazz",
                      "duration": 245,
                      "suffix": "flac",
                      "contentType": "audio/flac",
                      "bitRate": 1411,
                      "samplingRate": 96000,
                      "bitDepth": 24,
                      "track": 1,
                      "year": 2024
                    },
                    {
                      "id": "s2",
                      "title": "Rainy Street",
                      "artist": "Miles Trio",
                      "album": "Midnight Jazz",
                      "duration": 198,
                      "suffix": "mp3",
                      "contentType": "audio/mpeg",
                      "bitRate": 192,
                      "samplingRate": 44100,
                      "track": 2
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val tracks = SubsonicProtocol.parseAlbumTracks(albumJson, server, isOnWifi = true, saltOverride = "fixed")
        assertEquals(2, tracks.size)
        assertEquals(AudioQualityTier.HI_RES, tracks[0].qualityInfo.tier)
        assertEquals("Hi-Res", tracks[0].qualityInfo.badgeText)
        assertEquals(245_000L, tracks[0].durationMs)
        assertTrue(tracks[0].artworkUri!!.contains("getCoverArt.view"))

        assertEquals(AudioQualityTier.STANDARD_LOSSY, tracks[1].qualityInfo.tier)
        assertEquals("MP3 · 192k", tracks[1].qualityInfo.badgeText)
    }

    @Test
    fun `parses OpenSubsonic structured synced lyrics with bilingual timestamp merging`() {
        val lyricsJson = """
            {
              "subsonic-response": {
                "status": "ok",
                "lyricsList": {
                  "structuredLyrics": [
                    {
                      "displayTitle": "Blue Velvet",
                      "displayArtist": "Miles Trio",
                      "synced": true,
                      "offset": 0,
                      "line": [
                        {"start": 5000, "value": "Soft rain falls on obsidian streets"},
                        {"start": 5000, "value": "细雨落在曜石色的街道上"},
                        {"start": 12500, "value": "A warm saxophone echoes in the dark"}
                      ]
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val parsed = SubsonicProtocol.parseLyricsResponse(lyricsJson)
        assertEquals(2, parsed.lines.size)
        assertEquals(5_000L, parsed.lines[0].timeMs)
        assertEquals("Soft rain falls on obsidian streets", parsed.lines[0].primaryText)
        assertEquals("细雨落在曜石色的街道上", parsed.lines[0].secondaryText)
        assertEquals(12_500L, parsed.lines[1].timeMs)
    }

    @Test
    fun `stableKey and coverArtUrl remain deterministic across re-syncs while playback URI adapts live to network`() {
        val searchJson = """
            {
              "subsonic-response": {
                "status": "ok",
                "searchResult3": {
                  "song": [
                    {
                      "id": "song-77",
                      "title": "Nocturne",
                      "artist": "Chopin",
                      "album": "Night Pieces",
                      "duration": 260,
                      "coverArt": "al-77",
                      "suffix": "flac",
                      "contentType": "audio/flac",
                      "bitRate": 1000
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val sync1 = SubsonicProtocol.parseSearchSongs(searchJson, server, isOnWifi = true).single()
        val sync2 = SubsonicProtocol.parseSearchSongs(searchJson, server, isOnWifi = false).single()

        // Different random salts / network modes MUST yield the exact same stableKey & coverArtUrl
        assertEquals("NAVIDROME_SUBSONIC:srv1:song-77", sync1.stableKey)
        assertEquals(sync1.stableKey, sync2.stableKey)
        assertEquals(sync1.artworkUri, sync2.artworkUri)

        // Dynamic playback URI switches live between raw lossless (Wi-Fi) and transcoded MP3 (Cellular)
        // A local HTTP endpoint must have an explicit grant before a signed URL can be issued.
        assertEquals("", SubsonicProtocol.resolvePlaybackUri(sync1, listOf(server), isOnWifi = true))
        val approved = server.copy(allowLocalHttp = true)
        val liveWifi = SubsonicProtocol.resolvePlaybackUri(sync2, listOf(approved), isOnWifi = true, saltOverride = "s1")
        val liveCell = SubsonicProtocol.resolvePlaybackUri(sync1, listOf(approved), isOnWifi = false, saltOverride = "s1")
        assertTrue(liveWifi.contains("format=raw"))
        assertTrue(liveCell.contains("format=mp3"))
        assertTrue(liveCell.contains("maxBitRate=192"))
        assertEquals("raw", SubsonicProtocol.buildStreamVariantKey(server, isOnWifi = true))
        assertEquals("mp3_192", SubsonicProtocol.buildStreamVariantKey(server, isOnWifi = false))
    }

    @Test
    fun `explicit offline cache quality policy overrides network streaming policy cleanly`() {
        val rawUrl = SubsonicProtocol.buildStreamUrlForPolicy(server, "song-1", CellularBitratePolicy.RAW_LOSSLESS, "s1")
        assertTrue(rawUrl.contains("format=raw"))
        assertFalse(rawUrl.contains("maxBitRate="))
        assertEquals("raw", SubsonicProtocol.buildVariantKeyForPolicy(CellularBitratePolicy.RAW_LOSSLESS))

        val highUrl = SubsonicProtocol.buildStreamUrlForPolicy(server, "song-1", CellularBitratePolicy.HIGH_320, "s1")
        assertTrue(highUrl.contains("format=mp3"))
        assertTrue(highUrl.contains("maxBitRate=320"))
        assertEquals("mp3_320", SubsonicProtocol.buildVariantKeyForPolicy(CellularBitratePolicy.HIGH_320))

        val saverUrl = SubsonicProtocol.buildStreamUrlForPolicy(server, "song-1", CellularBitratePolicy.SAVER_128, "s1")
        assertTrue(saverUrl.contains("format=mp3"))
        assertTrue(saverUrl.contains("maxBitRate=128"))
        assertEquals("mp3_128", SubsonicProtocol.buildVariantKeyForPolicy(CellularBitratePolicy.SAVER_128))
    }

    @Test
    fun `parses starred2 song IDs and returns null on server error to avoid wiping local favorites`() {
        val starredJson = """
            {
              "subsonic-response": {
                "status": "ok",
                "starred2": {
                  "song": [
                    {"id": "s10", "title": "稻香"},
                    {"id": "s20", "title": "七里香"}
                  ]
                }
              }
            }
        """.trimIndent()
        assertEquals(setOf("s10", "s20"), SubsonicProtocol.parseStarredSongIds(starredJson))

        val emptyOkJson = """{"subsonic-response":{"status":"ok","starred2":{}}}"""
        assertEquals(emptySet<String>(), SubsonicProtocol.parseStarredSongIds(emptyOkJson))

        val failedJson = """{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Auth error"}}}"""
        assertEquals(null, SubsonicProtocol.parseStarredSongIds(failedJson))
        assertEquals(null, SubsonicProtocol.parseStarredSongIds("not-json"))
    }

    @Test
    fun `extracts genre and playCount from Navidrome song metadata`() {
        val json = """
            {
              "subsonic-response": {
                "status": "ok",
                "searchResult3": {
                  "song": [
                    {"id": "g1", "title": "晴天", "artist": "周杰伦", "genre": "Mandopop", "playCount": 14, "year": 2003}
                  ]
                }
              }
            }
        """.trimIndent()
        val track = SubsonicProtocol.parseSearchSongs(json, server, isOnWifi = true).single()
        assertEquals("Mandopop", track.genre)
        assertEquals(14, track.playCount)
        assertEquals(2003, track.year)
    }

    @Test
    fun `appends timeOffset for transcoded MP3 streams only and repairs GBK mojibake in Subsonic responses`() {
        val offsetMp3 = SubsonicProtocol.buildStreamUrlForPolicy(
            server = server,
            songId = "s-42",
            policy = CellularBitratePolicy.BALANCED_192,
            saltOverride = "fixed",
            timeOffsetSeconds = 109
        )
        assertTrue(offsetMp3.contains("format=mp3"))
        assertTrue(offsetMp3.contains("maxBitRate=192"))
        assertTrue(offsetMp3.contains("timeOffset=109"))

        val rawUrl = SubsonicProtocol.buildStreamUrlForPolicy(
            server = server,
            songId = "s-42",
            policy = CellularBitratePolicy.RAW_LOSSLESS,
            saltOverride = "fixed",
            timeOffsetSeconds = 109
        )
        assertTrue(rawUrl.contains("format=raw"))
        assertFalse(rawUrl.contains("timeOffset="))

        val mojibakeJson = """
            {
              "subsonic-response": {
                "status": "ok",
                "searchResult3": {
                  "song": [
                    {
                      "id": "m1",
                      "title": "ÑÌ»¨Ò×Àä",
                      "artist": "ÖÜ½ÜÂ×",
                      "album": "¿çÊ±´ú",
                      "duration": 263,
                      "suffix": "mp3",
                      "bitRate": 320
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val repaired = SubsonicProtocol.parseSearchSongs(mojibakeJson, server, isOnWifi = true).single()
        assertEquals("烟花易冷", repaired.title)
        assertEquals("周杰伦", repaired.artist)
        assertEquals("跨时代", repaired.album)
    }

    @Test fun completedScansAcceptNumericOffsetsAndKeepTheOriginalVersion() {
        val completed = SubsonicScanStatus(false, 1, 1, "2027-01-02T04:07:12.247+08:00")
        assertEquals("1|1|2027-01-02T04:07:12.247+08:00", completed.reusableVersion(1))
        val west = completed.copy(lastScan = "2027-01-01T14:37:12-05:30")
        assertEquals(west.catalogVersionKey, west.reusableVersion(1))
        assertEquals(null, completed.reusableVersion(2))
        for (unverified in listOf(
            "1970-01-01T08:00:00+08:00", "2027-01-01T12:34:56", "2027-01-01T12:34Z",
            "2027-01-01T12:34:56+25:00", "2027-02-30T00:00:00+08:00"
        )) assertEquals(null, completed.copy(lastScan = unverified).reusableVersion(1))
    }

    @Test
    fun `parses Navidrome getScanStatus snapshot and rejects failed or malformed payloads`() {
        val okJson = """
            {
              "subsonic-response": {
                "status": "ok",
                "scanStatus": {
                  "scanning": false,
                  "count": 412,
                  "folderCount": 38,
                  "lastScan": "2026-12-26T02:15:00Z"
                }
              }
            }
        """.trimIndent()
        val parsed = SubsonicProtocol.parseScanStatus(okJson)
        assertEquals(false, parsed?.scanning)
        assertEquals(412, parsed?.count)
        assertEquals(38, parsed?.folderCount)
        assertEquals("2026-12-26T02:15:00Z", parsed?.lastScan)
        assertEquals("412|38|2026-12-26T02:15:00Z", parsed?.catalogVersionKey)
        assertEquals(parsed?.catalogVersionKey, parsed?.reusableVersion(412))
        val failure = okJson.replace("\"count\": 412", "\"count\": 412, \"error\": \"failed\"")
        assertEquals(true, SubsonicProtocol.parseScanStatus(failure)?.scanFailed)
        assertEquals(null, SubsonicProtocol.parseScanStatus(failure)?.reusableVersion(412))

        val scanningJson = """{"subsonic-response":{"status":"ok","scanStatus":{"scanning":true,"count":415}}}"""
        val scanning = SubsonicProtocol.parseScanStatus(scanningJson)
        assertEquals(true, scanning?.scanning)
        assertEquals(415, scanning?.count)

        val failedJson = """{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Auth error"}}}"""
        assertEquals(null, SubsonicProtocol.parseScanStatus(failedJson))
        assertEquals(null, SubsonicProtocol.parseScanStatus("not-json"))
    }

    @Test
    fun `computes adaptive foreground poll cadence with fast scanning check and capped exponential backoff`() {
        assertEquals(SubsonicProtocol.FOREGROUND_POLL_SCANNING_MS, SubsonicProtocol.nextForegroundPollDelayMs(anyScanning = true, consecutiveFailures = 0))
        assertEquals(SubsonicProtocol.FOREGROUND_POLL_SCANNING_MS, SubsonicProtocol.nextForegroundPollDelayMs(anyScanning = true, consecutiveFailures = 3))
        assertEquals(SubsonicProtocol.FOREGROUND_POLL_IDLE_MS, SubsonicProtocol.nextForegroundPollDelayMs(anyScanning = false, consecutiveFailures = 0))
        assertEquals(360_000L, SubsonicProtocol.nextForegroundPollDelayMs(anyScanning = false, consecutiveFailures = 1))
        assertEquals(SubsonicProtocol.FOREGROUND_POLL_MAX_BACKOFF_MS, SubsonicProtocol.nextForegroundPollDelayMs(anyScanning = false, consecutiveFailures = 2))
        assertEquals(SubsonicProtocol.FOREGROUND_POLL_MAX_BACKOFF_MS, SubsonicProtocol.nextForegroundPollDelayMs(anyScanning = false, consecutiveFailures = 9))
    }
}
