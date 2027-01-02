package com.starchord.app.core.library

import com.starchord.app.core.model.AudioQualityResolver
import com.starchord.app.core.model.AudioQualityTier
import com.starchord.app.core.model.PlaybackMode
import com.starchord.app.core.model.QueueState
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TrackLibraryAndGuardTest {

    @Test fun elapsedTimeUsesWholeSecondsAndDoesNotTruncateLongAlbums() {
        assertEquals("00:00", Track.formatDuration(-1))
        assertEquals("00:09", Track.formatDuration(9_999))
        assertEquals("59:59", Track.formatDuration(3_599_999))
        assertEquals("101:02", Track.formatDuration(6_062_000))
    }

    @Test fun indexedFavoritesFollowVisibleCatalogOrderAcrossAddsRemovalsAndHiddenSongs() {
        val songs = (1..150).map { Track("$it", "Song $it", "", "", "file:///$it") }
        val catalog = TrackCatalog(songs)
        val favorites = linkedSetOf("detached")
        var visible = emptyList<Track>()
        for (index in (songs.indices step 7).toList() + songs.indices.reversed() + songs.indices) {
            val key = songs[index].stableKey
            val adding = favorites.add(key)
            if (!adding) favorites.remove(key)
            visible = catalog.changeFavorite(visible, key, adding)
            val expected = songs.filter { it.stableKey in favorites }
            assertEquals(expected, visible)
            assertEquals(expected, catalog.tracksForKeys(favorites))
            assertEquals(visible, catalog.changeFavorite(visible, key, adding))
        }
        assertEquals(visible, catalog.changeFavorite(visible, "detached", true))
        assertEquals(emptyList<Track>(), TrackCatalog(emptyList()).tracksForKeys(favorites))
    }

    @Test fun derivedTrackDataStaysOutOfSavedStateAndFollowsCopies() {
        val first = Track("old", "歌", "A", "B", "abc", fileSuffix = "flac", bitDepth = 24)
        assertEquals("LOCAL_MEDIA_STORE:old:ba7816bf8f01", first.stableKey)
        assertEquals(AudioQualityTier.HI_RES, first.qualityInfo.tier)
        val raw = Json.encodeToString(first)
        assertFalse("stableKey" in raw || "qualityInfo" in raw || "Hi-Res" in raw)
        val loaded = Json.decodeFromString<Track>(raw)
        assertEquals(first.stableKey, loaded.stableKey)
        assertEquals(first.qualityInfo, loaded.qualityInfo)
        val next = loaded.copy(id = "new", uri = "def", fileSuffix = "mp3")
        assertEquals("LOCAL_MEDIA_STORE:new:cb8379ac2098", next.stableKey)
        assertEquals(AudioQualityTier.STANDARD_LOSSY, next.qualityInfo.tier)
    }

    @Test fun duplicateIncomingKeysCannotConcealADeletedSong() {
        val first = Track("a", "Song", "Artist", "Album", "file:///one.mp3")
        val other = first.copy(id = "b", uri = "file:///two.mp3")
        assertTrue(TrackLibraryEngine.hasServerCatalogChanged(listOf(first, other), listOf(first, first)))
    }

    @Test fun discoveryMixUsesBoundedReadsWhenSamplingALargeIndexedLibrary() {
        val songs = (1..1000).map { Track("$it", "Song $it", "Artist", "Album", "file:///$it") }
        var reads = 0
        val indexed = object : AbstractList<Track>(), RandomAccess {
            override val size = songs.size
            override fun get(index: Int): Track {
                reads++
                return songs[index]
            }
        }
        val mix = TrackLibraryEngine.discoveryMix(indexed, songs.take(30).map { it.stableKey })
        assertEquals(30, mix.toSet().size)
        assertTrue(mix.all { it.id.toInt() > 30 })
        assertTrue("read $reads entries to select 30", reads <= 60)
        val almostAll = songs.drop(2).map { it.stableKey }
        assertEquals(songs.take(2).toSet(), TrackLibraryEngine.discoveryMix(indexed, almostAll).toSet())
        assertEquals(songs.take(2).toSet(), TrackLibraryEngine.discoveryMix(java.util.LinkedList(songs), almostAll).toSet())
    }

    @Test
    fun `discovery mix excludes recent tracks and limits large libraries`() {
        val songs = (1..60).map { Track("$it", "Song $it", "Artist", "Album", "file:///$it") }
        val recent = songs.take(12).map { it.stableKey }
        val mix = TrackLibraryEngine.discoveryMix(songs, recent)
        assertEquals(30, mix.distinct().size)
        assertTrue(mix.all { it in songs && it.stableKey !in recent })
    }

    @Test
    fun `discovery mix handles a fully played or empty library`() {
        val song = Track("1", "Song", "Artist", "Album", "file:///song")
        assertEquals(listOf(song), TrackLibraryEngine.discoveryMix(listOf(song), listOf(song.stableKey)))
        assertTrue(TrackLibraryEngine.discoveryMix(emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun `quality badges strictly reflect real track metadata without inflating low bitrates`() {
        val lowMp3 = AudioQualityResolver.resolve("audio/mpeg", "https://a/b.mp3", sampleRateHz = 44100, bitDepth = 16, bitrateKbps = 128)
        assertEquals(AudioQualityTier.STANDARD_LOSSY, lowMp3.tier)
        assertEquals("MP3 · 128k", lowMp3.badgeText)

        val mp320 = AudioQualityResolver.resolve("audio/mpeg", "https://a/b.mp3", bitrateKbps = 320)
        assertEquals(AudioQualityTier.HQ_320, mp320.tier)
        assertEquals("320kbps", mp320.badgeText)

        val cdFlac = AudioQualityResolver.resolve("audio/flac", "https://a/b.flac", sampleRateHz = 44100, bitDepth = 16, bitrateKbps = 900)
        assertEquals(AudioQualityTier.LOSSLESS_FLAC, cdFlac.tier)
        assertEquals("FLAC", cdFlac.badgeText)

        val hiResFlac = AudioQualityResolver.resolve("audio/flac", "https://a/b.flac", sampleRateHz = 48000, bitDepth = 24, bitrateKbps = 1373)
        assertEquals(AudioQualityTier.HI_RES, hiResFlac.tier)
        assertEquals("Hi-Res", hiResFlac.badgeText)

        val stdWav = AudioQualityResolver.resolve("audio/wav", "android.resource://app/raw/clip.wav", sampleRateHz = 24000, bitDepth = 16, bitrateKbps = 768)
        assertEquals(AudioQualityTier.LOSSLESS_WAV, stdWav.tier)
        assertEquals("WAV", stdWav.badgeText)
    }

    @Test
    fun `WebDAV files are unique per account and case sensitive path across both deduplication passes`() {
        val first = Track(
            "dav_a_1", "Title", "Artist", "Album", "https://dav.example/Music/Title.mp3",
            durationMs = 180_000, sourceType = TrackSourceType.WEBDAV, remoteServerId = "a"
        )
        val otherAccount = first.copy(id = "dav_b_1", remoteServerId = "b")
        val otherFile = first.copy(id = "dav_a_2", uri = "https://dav.example/Music/title.mp3")
        val external = first.copy(id = "external", sourceType = TrackSourceType.EXTERNAL_STREAM, remoteServerId = null)
        val files = listOf(first, otherAccount, otherFile, external)
        assertEquals(files, TrackLibraryEngine.deduplicate(files + first + otherAccount))
        val withoutTags = files.map { it.copy(durationMs = 0L) }
        assertEquals(withoutTags, TrackLibraryEngine.deduplicate(withoutTags + withoutTags))
    }

    @Test
    fun `deduplicate keeps higher quality audio and ensures unique compose stable keys`() {
        val mp3Copy = Track(
            id = "dup",
            title = "Morning Mood",
            artist = "Edvard Grieg",
            album = "Peer Gynt",
            uri = "https://example.org/morning.mp3",
            durationMs = 229_000L,
            mimeType = "audio/mpeg",
            bitrateKbps = 191,
            sourceType = TrackSourceType.NAVIDROME_SUBSONIC
        )
        val flacCopy = Track(
            id = "dup",
            title = "Morning Mood",
            artist = "Edvard Grieg",
            album = "Peer Gynt",
            uri = "https://example.org/morning.flac",
            durationMs = 229_200L,
            mimeType = "audio/flac",
            sampleRateHz = 48000,
            bitDepth = 24,
            bitrateKbps = 1373,
            sourceType = TrackSourceType.NAVIDROME_SUBSONIC
        )
        val distinctSameId = Track(
            id = "dup",
            title = "Aria",
            artist = "J. S. Bach",
            album = "Goldberg",
            uri = "https://example.org/aria.flac",
            durationMs = 292_000L,
            mimeType = "audio/flac",
            sampleRateHz = 44100,
            bitDepth = 24,
            sourceType = TrackSourceType.NAVIDROME_SUBSONIC
        )

        val deduped = TrackLibraryEngine.deduplicate(listOf(mp3Copy, flacCopy, distinctSameId))
        assertEquals(2, deduped.size)
        assertEquals("Hi-Res", deduped[0].qualityInfo.badgeText)
        assertEquals(deduped.size, deduped.map { it.stableKey }.toSet().size)

        // Distinct remoteSongId entries on the same server (e.g., studio vs live) must both survive
        val studio = Track(
            id = "sub_s1_101", title = "K歌之王", artist = "陈奕迅", album = "打得火热",
            uri = "http://srv/stream?id=101", durationMs = 220_000L,
            sourceType = TrackSourceType.NAVIDROME_SUBSONIC,
            remoteServerId = "s1", remoteSongId = "101"
        )
        val live = Track(
            id = "sub_s1_202", title = "K歌之王", artist = "陈奕迅", album = "DUO演唱会",
            uri = "http://srv/stream?id=202", durationMs = 220_500L,
            sourceType = TrackSourceType.NAVIDROME_SUBSONIC,
            remoteServerId = "s1", remoteSongId = "202"
        )
        assertEquals(2, TrackLibraryEngine.deduplicate(listOf(studio, live)).size)
    }

    @Test
    fun `filters short local notifications and excluded folders while keeping built-in tracks`() {
        val shortLocal = Track(
            id = "s1", title = "Ding", artist = "System", album = "Alerts",
            uri = "content://media/1", durationMs = 4_000L,
            sourceType = TrackSourceType.LOCAL_MEDIA_STORE, folderName = "Notifications"
        )
        val excludedLocal = Track(
            id = "s2", title = "Call Recording", artist = "Phone", album = "Calls",
            uri = "content://media/2", durationMs = 65_000L,
            sourceType = TrackSourceType.LOCAL_MEDIA_STORE, folderName = "Recordings"
        )
        val validLocal = Track(
            id = "s3", title = "Moonlight", artist = "Beethoven", album = "Sonatas",
            uri = "content://media/3", durationMs = 310_000L,
            sourceType = TrackSourceType.LOCAL_MEDIA_STORE, folderName = "Music"
        )
        val remoteTrack = Track(
            id = "b1", title = "Prelude", artist = "VinylHiFi", album = "Session",
            uri = "http://100.64.0.8:4533/rest/stream.view?id=1", durationMs = 12_000L,
            sourceType = TrackSourceType.NAVIDROME_SUBSONIC, folderName = "Navidrome"
        )

        val filtered = TrackLibraryEngine.filterLocalTracks(
            tracks = listOf(shortLocal, excludedLocal, validLocal, remoteTrack),
            minDurationMs = 15_000L,
            excludedFolders = setOf("recordings")
        )
        assertEquals(listOf("s3", "b1"), filtered.map { it.id })
    }

    @Test
    fun `multi-field multi-token search matches title, artist, format, and folder`() {
        val tracks = listOf(
            Track(
                id = "1", title = "Goldberg Variations Aria", artist = "Johann Sebastian Bach",
                album = "Keyboard Works", uri = "https://a/1.flac",
                mimeType = "audio/flac", sampleRateHz = 44100, bitDepth = 24,
                folderName = "Classical", sourceType = TrackSourceType.NAVIDROME_SUBSONIC
            ),
            Track(
                id = "2", title = "Marriage of Figaro", artist = "Wolfgang Amadeus Mozart",
                album = "Overtures", uri = "https://a/2.mp3",
                mimeType = "audio/mpeg", bitrateKbps = 201,
                folderName = "Opera", sourceType = TrackSourceType.WEBDAV
            )
        )

        val flacBach = TrackLibraryEngine.search(tracks, "bach hi-res")
        assertEquals(listOf("1"), flacBach.map { it.id })

        val operaMp3 = TrackLibraryEngine.search(tracks, "opera mp3")
        assertEquals(listOf("2"), operaMp3.map { it.id })

        assertTrue(TrackLibraryEngine.search(tracks, "nonexistent").isEmpty())
    }

    @Test
    fun `request sequence guard and latest task runner prevent stale data overwrite and reset loading on error`() = runTest {
        val guard = RequestSequenceGuard()
        val t1 = guard.nextToken()
        val t2 = guard.nextToken()
        assertFalse(guard.isCurrent(t1))
        assertTrue(guard.isCurrent(t2))

        val runner = LatestTaskRunner<String>(this)
        val results = mutableListOf<String>()
        val loadingStates = mutableListOf<Boolean>()

        // Slow request 1 followed immediately by fast request 2
        runner.submit(
            onLoadingChanged = { loadingStates += it },
            block = {
                delay(500)
                "stale_tab_1"
            },
            onSuccess = { results += it }
        )
        runner.submit(
            onLoadingChanged = { loadingStates += it },
            block = {
                delay(50)
                "fresh_tab_2"
            },
            onSuccess = { results += it }
        )

        advanceUntilIdle()
        assertEquals(listOf("fresh_tab_2"), results)
        assertFalse(loadingStates.last())

        // Error path must also reset loading cleanly
        var caught = false
        runner.submit(
            onLoadingChanged = { loadingStates += it },
            block = { throw IllegalStateException("disk error") },
            onSuccess = { results += it },
            onError = { caught = true }
        )
        advanceUntilIdle()
        assertTrue(caught)
        assertFalse(loadingStates.last())
    }

    @Test
    fun `migrates legacy salted Navidrome track keys to deterministic stableKey`() {
        val track = Track(
            id = "sub_srv1_42",
            title = "稻香",
            artist = "周杰伦",
            album = "魔杰座",
            uri = "http://host:4533/rest/stream.view?id=42&s=newsalt",
            sourceType = TrackSourceType.NAVIDROME_SUBSONIC,
            remoteServerId = "srv1",
            remoteSongId = "42"
        )
        assertEquals("NAVIDROME_SUBSONIC:srv1:42", track.stableKey)

        val migrated = TrackLibraryEngine.migrateLegacyTrackKey(
            rawKey = "NAVIDROME_SUBSONIC:sub_srv1_42:a1b2c3d4e5f6",
            tracks = listOf(track)
        )
        assertEquals("NAVIDROME_SUBSONIC:srv1:42", migrated)

        // Unrelated local key remains untouched
        val localKey = "LOCAL_MEDIA_STORE:ms_99:112233445566"
        assertEquals(localKey, TrackLibraryEngine.migrateLegacyTrackKey(localKey, listOf(track)))

        // Pre-indexed O(1) migrator yields identical results for legacy, current, and local keys
        val migrator = TrackLibraryEngine.LegacyTrackKeyMigrator(listOf(track))
        assertEquals("NAVIDROME_SUBSONIC:srv1:42", migrator.migrate("NAVIDROME_SUBSONIC:sub_srv1_42:a1b2c3d4e5f6"))
        assertEquals("NAVIDROME_SUBSONIC:srv1:42", migrator.migrate("NAVIDROME_SUBSONIC:srv1:42"))
        assertEquals(localKey, migrator.migrate(localKey))
    }

    @Test
    fun `artist and folder drill-down filters match normalized blank and multi-space groups`() {
        val tracks = listOf(
            Track("1", "Track A", "", "Album", "file:///1", folderName = ""),
            Track("2", "Track B", "   ", "Album", "file:///2", folderName = "   "),
            Track("3", "Track C", "Jay   Chou", "Album", "file:///3", folderName = "My  Music"),
            Track("4", "Track D", "jay chou", "Album", "file:///4", folderName = "my music")
        )

        val artists = TrackLibraryEngine.groupArtists(tracks)
        assertEquals(2, artists.size)
        val unknownGroup = artists.first { it.name == "未知艺术家" }
        assertEquals(2, unknownGroup.tracks.size)
        assertEquals(
            listOf("1", "2"),
            TrackLibraryEngine.filterByArtist(tracks, unknownGroup.name).map { it.id }
        )

        val jayGroup = artists.first { it.name.contains("Chou", ignoreCase = true) }
        assertEquals(
            listOf("3", "4"),
            TrackLibraryEngine.filterByArtist(tracks, jayGroup.name).map { it.id }
        )

        assertEquals(
            listOf("1", "2"),
            TrackLibraryEngine.filterByFolder(tracks, "默认目录").map { it.id }
        )
        assertEquals(
            listOf("3", "4"),
            TrackLibraryEngine.filterByFolder(tracks, "My  Music").map { it.id }
        )
    }

    @Test
    fun `daily recommendations are deterministic per day, refresh per batch, and favor varied unplayed artists`() {
        val songs = (1..12).map { i ->
            Track("$i", "Song $i", "Artist ${(i - 1) % 6}", "Album", "file:///$i")
        }
        val recent = songs.take(3).map { it.stableKey }

        val first = TrackLibraryEngine.dailyRecommendations(songs, recent, daySeed = 20447L, batchOffset = 0, limit = 3)
        val same = TrackLibraryEngine.dailyRecommendations(songs, recent, daySeed = 20447L, batchOffset = 0, limit = 3)
        val nextBatch = TrackLibraryEngine.dailyRecommendations(songs, recent, daySeed = 20447L, batchOffset = 1, limit = 3)

        assertEquals(3, first.size)
        assertEquals(first, same)
        assertTrue(first.all { it.stableKey !in recent })
        assertEquals(3, first.map { it.artist }.toSet().size)
        assertFalse(first == nextBatch)
    }

    @Test
    fun `daily recommendations weight personal taste signals while respecting excludeKeys and diversity`() {
        val songs = listOf(
            // Preferred artists & genre (Cantopop / Rock)
            Track("f1", "Fav Song", "陈奕迅", "U87", "file:///f1", genre = "Cantopop", year = 2005, playCount = 12),
            Track("f2", "Hidden Gem Eason", "陈奕迅", "U87", "file:///f2", genre = "Cantopop", year = 2005, playCount = 0),
            Track("f3", "Fav Song 2", "周杰伦", "叶惠美", "file:///f3", genre = "Mandopop", year = 2003, playCount = 9),
            Track("f4", "Hidden Gem Jay", "周杰伦", "叶惠美", "file:///f4", genre = "Mandopop", year = 2003, playCount = 0),
            Track("f5", "Genre Match", "林俊杰", "江南", "file:///f5", genre = "Mandopop", year = 2004, playCount = 1),
            // Unrelated background catalog for exploration
            Track("u1", "Ambient 1", "Other A", "Calm 1", "file:///u1", genre = "Ambient", year = 2022),
            Track("u2", "Ambient 2", "Other B", "Calm 2", "file:///u2", genre = "Ambient", year = 2022),
            Track("u3", "Ambient 3", "Other C", "Calm 3", "file:///u3", genre = "Classical", year = 1980),
            Track("u4", "Ambient 4", "Other D", "Calm 4", "file:///u4", genre = "Jazz", year = 1995),
            Track("u5", "Ambient 5", "Other E", "Calm 5", "file:///u5", genre = "Electronic", year = 2024)
        )
        val favorites = setOf(songs[0].stableKey, songs[2].stableKey)
        val batch1 = TrackLibraryEngine.dailyRecommendations(
            library = songs,
            recentKeys = emptyList(),
            daySeed = 20447L,
            batchOffset = 0,
            limit = 3,
            favoriteKeys = favorites
        )
        assertEquals(3, batch1.size)
        assertEquals(3, batch1.map { it.artist }.toSet().size)
        // Taste-weighted batch should surface at least one unplayed track from favorited artists or matching genre
        assertTrue(batch1.any { it.artist in setOf("陈奕迅", "周杰伦", "林俊杰") })

        // Explicit refresh excluding batch1 must yield completely fresh tracks
        val batch2 = TrackLibraryEngine.dailyRecommendations(
            library = songs,
            recentKeys = emptyList(),
            daySeed = 20447L,
            batchOffset = 1,
            limit = 3,
            favoriteKeys = favorites,
            excludeKeys = batch1.map { it.stableKey }.toSet()
        )
        assertEquals(3, batch2.size)
        assertTrue(batch2.none { it.stableKey in batch1.map { b -> b.stableKey }.toSet() })
    }

    @Test
    fun `mergeServerStarredFavorites reconciles target server hearts without touching local or other servers`() {
        val existing = setOf(
            "LOCAL_MEDIA_STORE:ms_1:abcdef",
            "NAVIDROME_SUBSONIC:srv1:old_unstarred",
            "NAVIDROME_SUBSONIC:srv1:kept_song",
            "NAVIDROME_SUBSONIC:srv2:other_server_song"
        )
        val merged = TrackLibraryEngine.mergeServerStarredFavorites(
            currentFavorites = existing,
            serverId = "srv1",
            serverStarredSongIds = setOf("kept_song", "newly_starred")
        )
        assertEquals(
            setOf(
                "LOCAL_MEDIA_STORE:ms_1:abcdef",
                "NAVIDROME_SUBSONIC:srv1:kept_song",
                "NAVIDROME_SUBSONIC:srv1:newly_starred",
                "NAVIDROME_SUBSONIC:srv2:other_server_song"
            ),
            merged
        )
    }

    @Test
    fun `removeServerFavorites clears target server hearts without touching local or other servers`() {
        val webdavTrack = Track(
            id = "dav_srv1_1",
            title = "Remote Track",
            artist = "Artist",
            album = "Album",
            uri = "https://nas.local/a.flac",
            sourceType = TrackSourceType.WEBDAV,
            remoteServerId = "srv1"
        )
        val existing = setOf(
            "LOCAL_MEDIA_STORE:ms_1:abcdef",
            "NAVIDROME_SUBSONIC:srv1:song_a",
            "NAVIDROME_SUBSONIC:srv1:song_b",
            webdavTrack.stableKey,
            "NAVIDROME_SUBSONIC:srv2:other_song"
        )
        val remaining = TrackLibraryEngine.removeServerFavorites(
            currentFavorites = existing,
            serverId = "srv1",
            serverTracks = listOf(webdavTrack)
        )
        assertEquals(
            setOf(
                "LOCAL_MEDIA_STORE:ms_1:abcdef",
                "NAVIDROME_SUBSONIC:srv2:other_song"
            ),
            remaining
        )
    }

    @Test
    fun `hasServerCatalogChanged ignores volatile Navidrome auth salts while detecting real metadata or song edits`() {
        val prev = Track(
            id = "sub_srv1_s1",
            title = "晴天",
            artist = "周杰伦",
            album = "叶惠美",
            uri = "http://host:4533/rest/stream.view?id=s1&s=saltA&t=tokA",
            durationMs = 269_000L,
            artworkUri = "http://host:4533/rest/getCoverArt.view?id=c1&s=stable",
            sourceType = TrackSourceType.NAVIDROME_SUBSONIC,
            remoteServerId = "srv1",
            remoteSongId = "s1",
            bitrateKbps = 1411,
            sourceSizeBytes = 32_000_000L
        )
        val sameWithNewSalt = prev.copy(
            uri = "http://host:4533/rest/stream.view?id=s1&s=saltB&t=tokB"
        )
        assertFalse(TrackLibraryEngine.hasServerCatalogChanged(listOf(prev), listOf(sameWithNewSalt)))

        val editedTitle = sameWithNewSalt.copy(title = "晴天 (Live)")
        assertTrue(TrackLibraryEngine.hasServerCatalogChanged(listOf(prev), listOf(editedTitle)))

        val addedSong = prev.copy(id = "sub_srv1_s2", remoteSongId = "s2", title = "稻香")
        assertTrue(TrackLibraryEngine.hasServerCatalogChanged(listOf(prev), listOf(sameWithNewSalt, addedSong)))
    }

    @Test
    fun `refreshQueueMetadata updates re-tagged tracks in place without disturbing indices or salt-only diffs`() {
        val original = Track(
            id = "sub_srv1_s1",
            title = "Old Title",
            artist = "Old Artist",
            album = "Album",
            uri = "http://host:4533/rest/stream.view?id=s1&s=salt1",
            sourceType = TrackSourceType.NAVIDROME_SUBSONIC,
            remoteServerId = "srv1",
            remoteSongId = "s1"
        )
        val queue = QueueState(
            tracks = listOf(original),
            currentIndex = 0,
            mode = PlaybackMode.SHUFFLE,
            shuffleOrder = listOf(0),
            shufflePosition = 0
        )

        // Salt-only URI change must return the same queue without unnecessary state churn
        val saltOnly = original.copy(uri = "http://host:4533/rest/stream.view?id=s1&s=salt2")
        val unchanged = TrackLibraryEngine.refreshQueueMetadata(queue, mapOf(saltOnly.stableKey to saltOnly))
        assertEquals(original, unchanged.tracks.single())

        // Real metadata fix must update the queued track while keeping indices/shuffle intact
        val fixed = saltOnly.copy(title = "稻香", artist = "周杰伦")
        val refreshed = TrackLibraryEngine.refreshQueueMetadata(queue, mapOf(fixed.stableKey to fixed))
        assertEquals("稻香", refreshed.tracks.single().title)
        assertEquals("周杰伦", refreshed.tracks.single().artist)
        assertEquals(0, refreshed.currentIndex)
        assertEquals(listOf(0), refreshed.shuffleOrder)
        assertEquals(0, refreshed.shufflePosition)
    }
}
