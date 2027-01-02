package com.starchord.app.core.library

import com.starchord.app.core.model.AlbumGroup
import com.starchord.app.core.model.ArtistGroup
import com.starchord.app.core.model.QueueState
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/** One visible, deduplicated catalog. The same index resolves queue keys and preserves favorite order. */
class TrackCatalog(val tracks: List<Track>) {
    private val positions = HashMap<String, Int>(tracks.size).apply {
        tracks.forEachIndexed { index, track -> put(track.stableKey, index) }
    }
    val albums = TrackLibraryEngine.groupAlbums(tracks)
    val artists = TrackLibraryEngine.groupArtists(tracks)

    operator fun get(key: String): Track? = positions[key]?.let(tracks::get)
    operator fun contains(key: String): Boolean = key in positions

    fun tracksForKeys(keys: Set<String>): List<Track> = when {
        keys.isEmpty() -> emptyList()
        keys.size > tracks.size / 8 -> tracks.filter { it.stableKey in keys }
        else -> keys.mapNotNull(positions::get).sorted().map(tracks::get)
    }

    fun changeFavorite(visible: List<Track>, key: String, adding: Boolean): List<Track> {
        val position = positions[key] ?: return visible
        val slot = visible.binarySearch { positions.getValue(it.stableKey).compareTo(position) }
        if ((slot >= 0) == adding) return visible
        return visible.toMutableList().apply {
            if (adding) add(-slot - 1, tracks[position]) else removeAt(slot)
        }
    }
}

object TrackLibraryEngine {

    private val authorityEnd = charArrayOf('/', '?', '#')

    /** Only the scheme and host can be folded. Never rewrite a stored URI or its stable key. */
    private fun resourceKey(raw: String): String {
        val uri = raw.trim()
        val scheme = uri.indexOf("://")
        if (scheme < 0) return uri
        val end = uri.indexOfAny(authorityEnd, scheme + 3).let { if (it < 0) uri.length else it }
        val origin = uri.substring(0, end)
        if ('@' in origin) return uri
        val folded = origin.lowercase(Locale.ROOT)
        return if (origin == folded) uri else folded + uri.substring(end)
    }

    /**
     * Deduplicates by resource location, then by metadata for sources without stable remote identities.
     * When duplicates exist, keeps the higher-quality audio version (e.g. Hi-Res/FLAC over MP3).
     * Guarantees every returned track has a distinct [Track.stableKey] safe for Compose LazyColumn keys.
     */
    fun deduplicate(tracks: List<Track>): List<Track> {
        if (tracks.isEmpty()) return emptyList()

        val byUri = LinkedHashMap<String, Track>()
        for (track in tracks) {
            // WebDAV accounts can expose different files at the exact same case-sensitive path.
            val uriKey = when {
                track.sourceType == TrackSourceType.WEBDAV -> "dav:${track.remoteServerId}|${resourceKey(track.uri)}"
                track.sourceType == TrackSourceType.EXTERNAL_STREAM -> "stream:${resourceKey(track.uri)}"
                track.sourceType == TrackSourceType.NAVIDROME_SUBSONIC &&
                    !track.remoteServerId.isNullOrBlank() && !track.remoteSongId.isNullOrBlank() -> track.stableKey
                else -> track.uri.trim().lowercase(Locale.ROOT)
            }
            val existing = byUri[uriKey]
            if (existing == null || isBetterDuplicate(track, existing)) {
                byUri[uriKey] = track
            }
        }

        val bySignature = LinkedHashMap<String, Track>()
        for ((uriKey, track) in byUri) {
            val sig = when (track.sourceType) {
                TrackSourceType.WEBDAV, TrackSourceType.EXTERNAL_STREAM -> uriKey
                else -> buildCanonicalSignature(track)
            }
            val existing = bySignature[sig]
            if (existing == null || isBetterDuplicate(track, existing)) {
                bySignature[sig] = track
            }
        }

        // Defensive pass to ensure unique stableKey even if upstream provided colliding IDs
        val usedKeys = HashSet<String>()
        return bySignature.values.mapIndexed { idx, track ->
            if (usedKeys.add(track.stableKey)) {
                track
            } else {
                val disambiguated = track.copy(id = "${track.id}_$idx")
                usedKeys.add(disambiguated.stableKey)
                disambiguated
            }
        }
    }

    fun filterLocalTracks(
        tracks: List<Track>,
        minDurationMs: Long = 15_000L,
        excludedFolders: Set<String> = emptySet()
    ): List<Track> {
        val normalizedExcluded = excludedFolders
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .toSet()

        return tracks.filter { track ->
            if (track.sourceType != TrackSourceType.LOCAL_MEDIA_STORE) return@filter true
            if (minDurationMs > 0L && track.durationMs in 1 until minDurationMs) return@filter false
            val folderLower = track.folderName.trim().lowercase(Locale.ROOT)
            if (folderLower.isNotEmpty() && folderLower in normalizedExcluded) return@filter false
            true
        }
    }

    /**
     * Multi-field, multi-token case-insensitive search across:
     * title, artist, album, quality badge/format, folder name, and source label.
     */
    fun search(tracks: List<Track>, query: String): List<Track> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return tracks

        val tokens = trimmed.lowercase(Locale.ROOT).split(whitespace).filter(String::isNotEmpty)
        if (tokens.isEmpty()) return tracks
        return tracks.mapNotNull { track ->
            val titleLower = track.title.lowercase(Locale.ROOT)
            val artistLower = track.artist.lowercase(Locale.ROOT)
            val albumLower = track.album.lowercase(Locale.ROOT)
            val folderLower = track.folderName.lowercase(Locale.ROOT)
            val sourceLower = track.sourceLabel.lowercase(Locale.ROOT)
            val quality = track.qualityInfo
            val badgeLower = quality.badgeText.lowercase(Locale.ROOT)
            val formatLower = quality.formatLabel.lowercase(Locale.ROOT)
            val detailLower = quality.detailLabel.lowercase(Locale.ROOT)
            var score = 0
            for (token in tokens) {
                val tokenScore = when {
                    titleLower == token -> 100
                    titleLower.startsWith(token) -> 80
                    titleLower.contains(token) -> 60
                    artistLower.startsWith(token) -> 50
                    artistLower.contains(token) -> 40
                    albumLower.contains(token) -> 30
                    badgeLower.contains(token) || formatLower.contains(token) || detailLower.contains(token) -> 25
                    folderLower.contains(token) || sourceLower.contains(token) -> 15
                    else -> 0
                }
                if (tokenScore == 0) return@mapNotNull null
                score += tokenScore
            }
            ScoredTrack(track, score, titleLower)
        }.sortedWith(
            compareByDescending<ScoredTrack> { it.score }
                .thenByDescending { it.track.qualityInfo.tier.priority }
                .thenBy { it.titleLower }
        ).map { it.track }
    }

    private fun buildCanonicalSignature(track: Track): String {
        // Remote server tracks with distinct song IDs on the same server are distinct catalog entries
        // (e.g. studio vs live album releases with same name) and must not be silently collapsed.
        if (!track.remoteServerId.isNullOrBlank() && !track.remoteSongId.isNullOrBlank()) {
            return "remote:${track.remoteServerId}|${track.remoteSongId}"
        }
        val normTitle = normalizeText(track.title)
        val normArtist = normalizeText(track.artist)
        // Only merge across URIs if title+artist are meaningful and durations are within 2 seconds
        if (normTitle.isEmpty() || normArtist.isEmpty() || normArtist == "未知艺术家" || track.durationMs <= 0L) {
            return "uri:${track.uri.trim().lowercase(Locale.ROOT)}"
        }
        val durationBucket = track.durationMs / 2_000L
        return "sig:$normTitle|$normArtist|$durationBucket"
    }

    private fun isBetterDuplicate(candidate: Track, existing: Track): Boolean {
        val tierDiff = candidate.qualityInfo.tier.priority - existing.qualityInfo.tier.priority
        if (tierDiff != 0) return tierDiff > 0
        if (candidate.bitrateKbps != existing.bitrateKbps) return candidate.bitrateKbps > existing.bitrateKbps
        if (candidate.embeddedLyrics != null && existing.embeddedLyrics == null) return true
        return candidate.artworkUri != null && existing.artworkUri == null
    }

    private val whitespace = Regex("\\s+")

    private fun normalizeText(value: String): String {
        val text = value.trim().lowercase(Locale.ROOT)
        return if ("  " in text || text.any { it != ' ' && (it.isWhitespace() || it == '\u0085') })
            text.replace(whitespace, " ") else text
    }

    /** Pick up to 30 tracks outside listening history. A fully played library stays usable. */
    fun discoveryMix(library: List<Track>, recentKeys: List<String>): List<Track> {
        val recentlyPlayed = recentKeys.toHashSet()
        // Only materialize the swapped indices of a partial Fisher–Yates shuffle.
        // For a dense history or a sequential list, filtering once costs less.
        if (library is RandomAccess && library.size > 90 && recentlyPlayed.size < library.size / 2) {
            val swaps = HashMap<Int, Int>()
            val mix = ArrayList<Track>(30)
            for (last in library.lastIndex downTo library.size - 90) {
                val slot = Random.nextInt(last + 1)
                val track = library[swaps[slot] ?: slot]
                swaps[slot] = swaps[last] ?: last
                if (track.stableKey !in recentlyPlayed) mix.add(track)
                if (mix.size == 30) return mix
            }
        }
        val pool = library.filterNotTo(ArrayList()) { it.stableKey in recentlyPlayed }
        if (pool.isEmpty()) pool.addAll(library)
        pool.shuffle()
        return pool.take(30)
    }

    /**
     * Picks up to [limit] daily recommended tracks from [library] seeded by [daySeed] and [batchOffset].
     * Combines personal taste signals (favorites, playlists, recent listening decay, Navidrome play counts,
     * artist/genre/album/decade affinity) with freshness cooldown, distinct-artist diversity, and a dedicated
     * exploration slot when the library is large enough.
     */
    fun dailyRecommendations(
        library: List<Track>,
        recentKeys: List<String>,
        daySeed: Long,
        batchOffset: Int = 0,
        limit: Int = 3,
        favoriteKeys: Set<String> = emptySet(),
        playlistTrackKeys: Set<String> = emptySet(),
        excludeKeys: Set<String> = emptySet()
    ): List<Track> {
        if (library.isEmpty() || limit <= 0) return emptyList()
        val recentlyPlayed = recentKeys.toHashSet()
        fun avoiding(keys: Set<String>) = if (keys.isEmpty()) library else
            library.filterNot { it.stableKey in keys }.takeIf { it.size >= limit }
        val pool = avoiding(recentlyPlayed + excludeKeys) ?: avoiding(recentlyPlayed) ?: avoiding(excludeKeys) ?: library
        val rng = Random(daySeed * 31L + batchOffset.toLong() * 7919L + 17L)

        // Build personal taste profile from favorites, playlists, recent history, and server play counts
        val artistAffinity = HashMap<String, Double>()
        val genreAffinity = HashMap<String, Double>()
        val albumAffinity = HashMap<String, Double>()
        val decadeAffinity = HashMap<Int, Double>()

        fun addWeight(track: Track, artistW: Double, genreW: Double, albumW: Double, decadeW: Double) {
            val art = normalizeText(track.artist)
            if (art.isNotEmpty() && art != "未知艺术家") {
                artistAffinity[art] = (artistAffinity[art] ?: 0.0) + artistW
            }
            val gen = normalizeText(track.genre)
            if (gen.isNotEmpty()) {
                genreAffinity[gen] = (genreAffinity[gen] ?: 0.0) + genreW
            }
            val alb = normalizeText(track.album)
            if (alb.isNotEmpty() && alb != "未知专辑") {
                albumAffinity[alb] = (albumAffinity[alb] ?: 0.0) + albumW
            }
            if (track.year in 1900..2100) {
                val decade = (track.year / 10) * 10
                decadeAffinity[decade] = (decadeAffinity[decade] ?: 0.0) + decadeW
            }
        }

        val recentIndexByKey = recentKeys.withIndex().associate { (idx, key) -> key to idx }
        for (track in library) {
            val key = track.stableKey
            if (key in favoriteKeys) {
                addWeight(track, artistW = 3.5, genreW = 2.2, albumW = 1.5, decadeW = 0.7)
            }
            if (key in playlistTrackKeys) {
                addWeight(track, artistW = 2.0, genreW = 1.2, albumW = 0.8, decadeW = 0.4)
            }
            recentIndexByKey[key]?.let { recIdx ->
                val decay = (1.0 - (recIdx.toDouble() / 32.0)).coerceIn(0.25, 1.0)
                addWeight(track, artistW = 2.0 * decay, genreW = 1.0 * decay, albumW = 0.6 * decay, decadeW = 0.35 * decay)
            }
            if (track.playCount > 0) {
                val capped = track.playCount.coerceAtMost(20).toDouble()
                addWeight(track, artistW = capped * 0.16, genreW = capped * 0.08, albumW = capped * 0.06, decadeW = capped * 0.03)
            }
        }

        val hasTasteProfile = artistAffinity.isNotEmpty() || genreAffinity.isNotEmpty() || albumAffinity.isNotEmpty()
        if (!hasTasteProfile) {
            val shuffled = pool.toMutableList().apply { shuffle(rng) }
            return pickDistinctArtists(shuffled, limit)
        }

        // Normalize profile peaks so no single prolific artist completely overwhelms genres/albums
        val maxArtist = artistAffinity.values.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
        val maxGenre = genreAffinity.values.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
        val maxAlbum = albumAffinity.values.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
        val maxDecade = decadeAffinity.values.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0

        class Candidate(val track: Track, val artist: String, val album: String, val taste: Double, val explore: Double)

        val ranked = pool.map { track ->
            val artKey = normalizeText(track.artist)
            val genKey = normalizeText(track.genre)
            val albKey = normalizeText(track.album)
            val decade = if (track.year in 1900..2100) (track.year / 10) * 10 else 0

            val artNorm = (artistAffinity[artKey] ?: 0.0) / maxArtist
            val genNorm = (genreAffinity[genKey] ?: 0.0) / maxGenre
            val albNorm = (albumAffinity[albKey] ?: 0.0) / maxAlbum
            val decNorm = (decadeAffinity[decade] ?: 0.0) / maxDecade

            // Hidden-gem boost: unplayed / lightly played tracks by artists or genres you like
            val gemBoost = when {
                (artNorm > 0.15 || genNorm > 0.15) && track.playCount == 0 -> 0.55
                (artNorm > 0.15 || genNorm > 0.15) && track.playCount in 1..3 -> 0.25
                track.playCount > 15 -> -0.35
                else -> 0.0
            }
            // Slight damping on already-starred exact tracks so daily picks surface fresh discoveries
            val favDamp = if (track.stableKey in favoriteKeys) -0.45 else 0.0
            val jitter = rng.nextDouble(0.0, 1.15)

            val tasteScore = artNorm * 3.0 + genNorm * 1.6 + albNorm * 1.1 + decNorm * 0.5 + gemBoost + favDamp + jitter
            // Exploration favors artists outside the user's top-played circle while loosely respecting genre/era
            val exploreNovelty = (1.0 - artNorm).coerceIn(0.0, 1.0) * 1.8
            val exploreScore = exploreNovelty + genNorm * 0.9 + decNorm * 0.4 + rng.nextDouble(0.0, 1.6)
            Candidate(track, if (track.artist.isBlank()) "未知艺术家" else artKey, albKey, tasteScore, exploreScore)
        }

        val picked = ArrayList<Track>(minOf(limit, pool.size))
        val usedArtists = HashSet<String>()
        val usedAlbums = HashSet<String>()
        val tasteSlots = if (limit >= 3 && pool.size >= 8) limit - 1 else limit
        val byTaste = ranked.sortedByDescending { it.taste }
        for (c in byTaste) {
            if (picked.size == tasteSlots) break
            if (c.artist in usedArtists || (c.album.isNotEmpty() && !usedAlbums.add(c.album))) continue
            picked.add(c.track)
            usedArtists.add(c.artist)
        }
        // Relax album uniqueness first. This leaves at most one slot for a new artist.
        for (c in byTaste) {
            if (picked.size == tasteSlots) break
            if (usedArtists.add(c.artist)) picked.add(c.track)
        }
        if (picked.size < limit) {
            ranked.asSequence().filterNot { it.artist in usedArtists }.maxByOrNull { it.explore }
                ?.let { picked.add(it.track) }
        }
        for (c in byTaste) {
            if (picked.size == limit) break
            if (c.track !in picked) picked.add(c.track)
        }
        return picked
    }

    private fun pickDistinctArtists(ordered: List<Track>, limit: Int): List<Track> {
        val picked = ArrayList<Track>(limit)
        val usedArtists = HashSet<String>(limit)
        for (track in ordered) {
            if (picked.size >= limit) break
            val artistKey = normalizeText(track.artist.ifBlank { "未知艺术家" })
            if (usedArtists.add(artistKey)) picked.add(track)
        }
        if (picked.size < limit) {
            for (track in ordered) {
                if (picked.size >= limit) break
                if (track !in picked) picked.add(track)
            }
        }
        return picked
    }

    /**
     * Reconciles a Navidrome server's authoritative starred song IDs with local [currentFavorites],
     * preserving all local, WebDAV, external, and other-server favorites untouched.
     */
    fun mergeServerStarredFavorites(
        currentFavorites: Set<String>,
        serverId: String,
        serverStarredSongIds: Set<String>
    ): Set<String> {
        val prefix = "${TrackSourceType.NAVIDROME_SUBSONIC.name}:$serverId:"
        val merged = currentFavorites.filterNotTo(linkedSetOf()) { it.startsWith(prefix) }
        for (id in serverStarredSongIds) if (id.isNotBlank()) merged.add(prefix + id)
        return merged
    }

    fun groupAlbums(tracks: List<Track>): List<AlbumGroup> {
        if (tracks.isEmpty()) return emptyList()
        return tracks.groupBy { track ->
            val albumKey = normalizeText(track.album.ifBlank { "未知专辑" })
            val serverKey = track.remoteServerId ?: track.sourceType.name
            "$serverKey|$albumKey"
        }.map { (key, list) ->
            val sorted = list.sortedWith(
                compareBy<Track> { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
                    .thenBy { it.title.lowercase(Locale.ROOT) }
            )
            val rep = sorted.first()
            AlbumGroup(
                key = "alb_${Track.shortHash(key)}",
                name = rep.album.ifBlank { "未知专辑" },
                artist = rep.artist.ifBlank { "未知艺术家" },
                artworkUri = sorted.firstNotNullOfOrNull { it.artworkUri },
                year = sorted.maxOfOrNull { it.year } ?: 0,
                tracks = sorted,
                sourceLabel = rep.sourceLabel
            )
        }.sortedWith(
            compareByDescending<AlbumGroup> { it.artworkUri != null }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    fun groupArtists(tracks: List<Track>): List<ArtistGroup> {
        if (tracks.isEmpty()) return emptyList()
        return tracks.groupBy { normalizeText(it.artist.ifBlank { "未知艺术家" }) }
            .map { (key, list) ->
                val rep = list.first()
                ArtistGroup(
                    key = "art_${Track.shortHash(key)}",
                    name = rep.artist.ifBlank { "未知艺术家" },
                    artworkUri = list.firstNotNullOfOrNull { it.artworkUri },
                    tracks = list,
                    albumCount = list.map { normalizeText(it.album) }.toSet().size
                )
            }
            .sortedByDescending { it.tracks.size }
    }

    /** Matches the exact normalization used by [groupArtists] so blank/multi-space artists never drill down empty. */
    fun filterByArtist(tracks: List<Track>, artistName: String): List<Track> {
        val target = normalizeText(artistName.ifBlank { "未知艺术家" })
        return tracks.filter { normalizeText(it.artist.ifBlank { "未知艺术家" }) == target }
    }

    data class FolderGroup(val key: String, val name: String, val tracks: List<Track>)

    private fun folderDisplayName(raw: String) = raw.ifBlank { "默认目录" }

    private fun folderKey(raw: String) = normalizeText(folderDisplayName(raw))

    /** Merge same-name folders within the caller's visible scope, keeping track order and spelling. */
    fun groupFolders(tracks: List<Track>): List<FolderGroup> =
        tracks.groupBy { folderKey(it.folderName) }
            .map { (key, members) -> FolderGroup(key, folderDisplayName(members.first().folderName), members) }
            .sortedBy { it.key }

    fun findFolder(folders: List<FolderGroup>, folderName: String): FolderGroup? {
        val key = folderKey(folderName)
        return folders.firstOrNull { it.key == key }
    }

    fun filterByFolder(tracks: List<Track>, folderName: String): List<Track> {
        val target = folderKey(folderName)
        return tracks.filter { folderKey(it.folderName) == target }
    }

    /**
     * Pre-indexed O(1) migrator for cold startup so migrating thousands of queue/playlist/favorite
     * keys never performs O(K * N) linear scans across the track catalog.
     */
    class LegacyTrackKeyMigrator(tracks: List<Track>) {
        private val index = lazy {
            val keys = HashSet<String>(tracks.size)
            val legacy = HashMap<String, String>()
            for (track in tracks) {
                keys.add(track.stableKey)
                if (track.sourceType == TrackSourceType.NAVIDROME_SUBSONIC) {
                    legacy.putIfAbsent("NAVIDROME_SUBSONIC:${track.id}:", track.stableKey)
                }
            }
            keys to legacy
        }

        fun migrate(rawKey: String): String {
            val legacyPrefix = "${TrackSourceType.NAVIDROME_SUBSONIC.name}:sub_"
            if (!rawKey.startsWith(legacyPrefix)) return rawKey
            val lastColon = rawKey.lastIndexOf(':')
            if (lastColon <= legacyPrefix.length) return rawKey
            val (existingKeys, navidromeLegacyPrefixToStable) = index.value
            if (rawKey in existingKeys) return rawKey
            val candidatePrefix = rawKey.substring(0, lastColon + 1)
            return navidromeLegacyPrefixToStable[candidatePrefix] ?: rawKey
        }
    }

    /**
     * Migrates pre-v4.0.2 salted Navidrome track keys (`NAVIDROME_SUBSONIC:sub_<srv>_<song>:<hash>`)
     * to the new deterministic `NAVIDROME_SUBSONIC:<srv>:<song>` key while preserving all other keys.
     */
    fun migrateLegacyTrackKey(rawKey: String, tracks: List<Track>): String {
        if (tracks.any { it.stableKey == rawKey }) return rawKey
        if (!rawKey.startsWith("${TrackSourceType.NAVIDROME_SUBSONIC.name}:sub_")) return rawKey
        val matched = tracks.firstOrNull { track ->
            track.sourceType == TrackSourceType.NAVIDROME_SUBSONIC &&
                rawKey.startsWith("${TrackSourceType.NAVIDROME_SUBSONIC.name}:${track.id}:")
        }
        return matched?.stableKey ?: rawKey
    }

    /**
     * Removes all local favorite keys belonging to [serverId] (both Navidrome key-prefix matches
     * and any WebDAV/remote track keys from [serverTracks]) while preserving local and other-server hearts.
     */
    fun removeServerFavorites(
        currentFavorites: Set<String>,
        serverId: String,
        serverTracks: List<Track>
    ): Set<String> {
        val navidromePrefix = "${TrackSourceType.NAVIDROME_SUBSONIC.name}:$serverId:"
        val serverTrackKeys = serverTracks
            .asSequence()
            .filter { it.remoteServerId == serverId }
            .map { it.stableKey }
            .toSet()
        return currentFavorites.filterNot { key ->
            key.startsWith(navidromePrefix) || key in serverTrackKeys
        }.toSet()
    }

    /**
     * Compares two snapshots of a remote server's catalog while ignoring volatile per-sync
     * Subsonic stream auth salts (`s=`/`t=`) in [Track.uri], preventing redundant disk writes
     * and UI rebuilds when nothing in the library actually changed.
     */
    fun hasServerCatalogChanged(previous: List<Track>, fetched: List<Track>): Boolean {
        if (previous.size != fetched.size) return true
        val unmatched = previous.associateByTo(HashMap(previous.size)) { it.stableKey }
        if (unmatched.size != fetched.size) return true
        return fetched.any { track ->
            val old = unmatched.remove(track.stableKey)
            old == null || !old.sameCatalogData(track)
        }
    }

    /** Only copy the queue on the first changed item. Keep the shuffle order and current slot. */
    fun refreshQueueMetadata(queue: QueueState, trackMap: Map<String, Track>): QueueState =
        if (trackMap.isEmpty()) queue else refreshQueueMetadata(queue, trackMap::get)

    fun refreshQueueMetadata(queue: QueueState, find: (String) -> Track?): QueueState {
        var updates: MutableList<Track>? = null
        queue.tracks.forEachIndexed { index, old ->
            val latest = find(old.stableKey) ?: return@forEachIndexed
            if (!old.sameCatalogData(latest)) {
                val tracks = updates ?: queue.tracks.toMutableList().also { updates = it }
                tracks[index] = latest
            }
        }
        return updates?.let { queue.copy(tracks = it) } ?: queue
    }

    // Navidrome stream URLs carry fresh salts. A change in any other catalog field still matters.
    private fun Track.sameCatalogData(other: Track): Boolean = this === other || (
        stableKey == other.stableKey && title == other.title && artist == other.artist && album == other.album &&
            (sourceType == TrackSourceType.NAVIDROME_SUBSONIC || uri == other.uri) &&
            durationMs == other.durationMs && artworkUri == other.artworkUri && mimeType == other.mimeType &&
            fileSuffix == other.fileSuffix && sampleRateHz == other.sampleRateHz && bitDepth == other.bitDepth &&
            bitrateKbps == other.bitrateKbps && folderName == other.folderName && remoteAlbumId == other.remoteAlbumId &&
            trackNumber == other.trackNumber && year == other.year && sourceSizeBytes == other.sourceSizeBytes &&
            genre == other.genre && playCount == other.playCount && sidecarLyricUri == other.sidecarLyricUri
        )

    private data class ScoredTrack(val track: Track, val score: Int, val titleLower: String)
}

/**
 * Monotonic request sequence guard preventing stale async responses from overwriting
 * newer tab/playlist/search state.
 */
class RequestSequenceGuard {
    private val seq = AtomicLong(0L)

    fun nextToken(): Long = seq.incrementAndGet()

    fun isCurrent(token: Long): Boolean = seq.get() == token

    fun invalidate() {
        seq.incrementAndGet()
    }
}

/**
 * Cancels the prior in-flight coroutine job, verifies monotonic sequence tokens,
 * and guarantees loading state resets cleanly on completion, cancellation, or error.
 */
class LatestTaskRunner<T>(
    private val scope: CoroutineScope
) {
    private val guard = RequestSequenceGuard()
    private var activeJob: Job? = null

    fun submit(
        onLoadingChanged: (Boolean) -> Unit,
        block: suspend () -> T,
        onSuccess: (T) -> Unit,
        onError: (Throwable) -> Unit = {}
    ): Long {
        activeJob?.cancel()
        val token = guard.nextToken()
        onLoadingChanged(true)
        activeJob = scope.launch {
            try {
                val result = block()
                if (guard.isCurrent(token)) {
                    onSuccess(result)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (guard.isCurrent(token)) {
                    onError(t)
                }
            } finally {
                if (guard.isCurrent(token)) {
                    onLoadingChanged(false)
                }
            }
        }
        return token
    }

    fun cancel(onLoadingChanged: (Boolean) -> Unit) {
        activeJob?.cancel()
        activeJob = null
        guard.invalidate()
        onLoadingChanged(false)
    }
}
