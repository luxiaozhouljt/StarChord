package com.starchord.app.core.remote

import com.starchord.app.core.lyrics.LrcParser
import com.starchord.app.core.model.CellularBitratePolicy
import com.starchord.app.core.model.LyricLine
import com.starchord.app.core.model.ParsedLyrics
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.text.MojibakeRepair
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

data class SubsonicPingResult(
    val ok: Boolean,
    val serverType: String = "",
    val serverVersion: String = "",
    val openSubsonic: Boolean = false,
    val errorMessage: String? = null,
    val errorCode: Int? = null
)

data class SubsonicScanStatus(
    val scanning: Boolean,
    val count: Int,
    val folderCount: Int = 0,
    val lastScan: String = "",
    val scanFailed: Boolean = false
) {
    val catalogVersionKey: String get() = "$count|$folderCount|$lastScan"

    // An unchanged count alone cannot detect a replacement or a metadata edit.
    fun reusableVersion(trackCount: Int): String? {
        if (scanning || scanFailed || count <= 0 || count != trackCount) return null
        // Keep second precision. Older Android Instant parsers reject numeric offsets such as +08:00.
        if (lastScan.getOrNull(16) != ':') return null
        val completed = try {
            OffsetDateTime.parse(lastScan).toInstant()
        } catch (_: DateTimeParseException) {
            return null
        }
        return catalogVersionKey.takeIf { completed.isAfter(Instant.EPOCH) }
    }
}

/** Only an explicit unsupported search response permits falling back to the album API. */
class SearchUnavailableException : IllegalArgumentException("search3 unavailable")

data class SubsonicAlbumHeader(
    val id: String,
    val name: String,
    val artist: String,
    val songCount: Int?,
    val coverArtId: String?,
    val year: Int
)

/**
 * Pure Kotlin/JVM implementation of OpenSubsonic / Subsonic REST API v1.16.1
 * compatible with Navidrome, Gonic, Subsonic, and Airsonic servers.
 */
object SubsonicProtocol {

    private const val API_VERSION = "1.16.1"
    private const val CLIENT_NAME = "StarChord"
    const val FOREGROUND_POLL_IDLE_MS = 180_000L
    const val FOREGROUND_POLL_SCANNING_MS = 10_000L
    const val FOREGROUND_POLL_MAX_BACKOFF_MS = 600_000L
    private val secureRandom = SecureRandom()

    /**
     * Adaptive foreground poll cadence for Navidrome `getScanStatus.view`:
     * - While Navidrome is actively scanning new files, poll every 10s to pick up completion quickly.
     * - Otherwise idle at 3 minutes, backing off exponentially (6m -> 10m) on consecutive probe failures.
     */
    fun nextForegroundPollDelayMs(anyScanning: Boolean, consecutiveFailures: Int): Long {
        if (anyScanning) return FOREGROUND_POLL_SCANNING_MS
        if (consecutiveFailures <= 0) return FOREGROUND_POLL_IDLE_MS
        val shift = (consecutiveFailures - 1).coerceIn(0, 4)
        val backedOff = FOREGROUND_POLL_IDLE_MS * (2L shl shift)
        return backedOff.coerceAtMost(FOREGROUND_POLL_MAX_BACKOFF_MS)
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun normalizeBaseUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        return when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.isEmpty() -> ""
            else -> "https://$trimmed"
        }
    }

    fun generateSalt(length: Int = 12): String {
        val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
        val bytes = ByteArray(length).also(secureRandom::nextBytes)
        // The last four byte values do not form a full alphabet. Redraw those positions uniformly.
        return buildString(length) {
            for (byte in bytes) {
                val value = byte.toInt() and 255
                append(chars[if (value < 252) value % chars.length else secureRandom.nextInt(chars.length)])
            }
        }
    }

    fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return digest.toHexString()
    }

    fun buildEndpointUrl(
        server: RemoteServerConfig,
        endpoint: String,
        extraParams: Map<String, String> = emptyMap(),
        saltOverride: String? = null
    ): String = buildString {
        val salt = saltOverride ?: generateSalt()
        append(normalizeBaseUrl(server.baseUrl)).append("/rest/").append(endpoint)
        append("?u=").append(urlEncode(extraParams["u"] ?: server.username))
        append("&t=").append(extraParams["t"]?.let(::urlEncode) ?: md5Hex(server.password + salt))
        append("&s=").append(urlEncode(extraParams["s"] ?: salt))
        append("&v=").append(extraParams["v"]?.let(::urlEncode) ?: API_VERSION)
        append("&c=").append(extraParams["c"]?.let(::urlEncode) ?: CLIENT_NAME)
        append("&f=").append(extraParams["f"]?.let(::urlEncode) ?: "json")
        for ((name, value) in extraParams) {
            if (name !in standardParams) append('&').append(urlEncode(name)).append('=').append(urlEncode(value))
        }
    }

    private val standardParams = setOf("u", "t", "s", "v", "c", "f")

    fun buildStreamUrl(
        server: RemoteServerConfig,
        songId: String,
        isOnWifi: Boolean,
        saltOverride: String? = null,
        timeOffsetSeconds: Int = 0
    ): String = buildStreamUrlForPolicy(server, songId, server.streamPolicy(isOnWifi), saltOverride, timeOffsetSeconds)

    fun buildStreamUrlForPolicy(
        server: RemoteServerConfig,
        songId: String,
        policy: CellularBitratePolicy,
        saltOverride: String? = null,
        timeOffsetSeconds: Int = 0
    ): String = buildString {
        append(buildEndpointUrl(server, "stream.view", saltOverride = saltOverride))
        append("&id=").append(urlEncode(songId))
        if (policy == CellularBitratePolicy.RAW_LOSSLESS) {
            append("&format=raw")
        } else {
            append("&format=mp3&maxBitRate=").append(policy.bitrateKbps)
            if (timeOffsetSeconds > 0) append("&timeOffset=").append(timeOffsetSeconds)
        }
    }

    fun deterministicSalt(seed: String, length: Int = 12): String {
        val hex = md5Hex("starchord-salt:$seed")
        return hex.take(length.coerceIn(6, 32))
    }

    fun buildStreamVariantKey(server: RemoteServerConfig, isOnWifi: Boolean): String {
        return buildVariantKeyForPolicy(server.streamPolicy(isOnWifi))
    }

    fun buildVariantKeyForPolicy(policy: CellularBitratePolicy): String {
        return if (policy == CellularBitratePolicy.RAW_LOSSLESS) "raw" else "mp3_${policy.bitrateKbps}"
    }

    fun stableKeyForNavidromeSong(serverId: String, songId: String): String {
        return "${TrackSourceType.NAVIDROME_SUBSONIC.name}:$serverId:$songId"
    }

    /**
     * Parses `getScanStatus.view` into Navidrome/OpenSubsonic's lightweight scan snapshot
     * (`scanning`, `count`, `folderCount`, `lastScan`). Returns `null` on error or malformed JSON.
     */
    fun parseScanStatus(rawJson: String): SubsonicScanStatus? = try {
        val obj = successfulEnvelope(rawJson).getValueOrThrow("scanStatus")
        SubsonicScanStatus(
            scanning = requireNotNull((obj["scanning"] as? JsonPrimitive)?.booleanOrNull),
            count = requireNotNull(obj.countIfPresent("count")),
            folderCount = obj.countIfPresent("folderCount") ?: 0,
            lastScan = obj.str("lastScan").orEmpty(),
            scanFailed = obj["error"] != JsonNull && !obj.str("error").isNullOrBlank()
        )
    } catch (_: IllegalArgumentException) {
        null
    }

    /** A missing container or broken row is not evidence that the user cleared their favorites. */
    fun parseStarredSongIds(rawJson: String): Set<String>? = try {
        val root = successfulEnvelope(rawJson)
        val starred = root.getValueOrThrow(if ("starred2" in root) "starred2" else "starred")
        starred.rows("song", "artist", "album").mapTo(linkedSetOf()) { it.jsonObject.objectId() }
    } catch (_: IllegalArgumentException) {
        null
    }

    // A stale Track may carry a reusable signed URL. Only the active, unambiguous
    // owner may produce a playback/download URL. Local and imported links are independent.
    private inline fun resolveOwnedUri(
        track: Track,
        servers: List<RemoteServerConfig>,
        stream: (RemoteServerConfig, String) -> String
    ): String {
        if (track.sourceType != TrackSourceType.NAVIDROME_SUBSONIC &&
            track.sourceType != TrackSourceType.WEBDAV
        ) return track.uri
        val ownerId = track.remoteServerId?.takeIf { it.isNotBlank() } ?: return ""
        val server = servers.singleOrNull { it.id == ownerId } ?: return ""
        if (!server.enabled || !LibraryTransport.allowed(server)) return ""
        if (track.sourceType == TrackSourceType.WEBDAV) {
            return if (server.type == RemoteServerType.WEBDAV) track.uri else ""
        }
        val songId = track.remoteSongId?.takeIf { it.isNotBlank() } ?: return ""
        if (server.type != RemoteServerType.NAVIDROME_SUBSONIC) return ""
        return stream(server, songId)
    }

    fun resolvePlaybackUri(
        track: Track,
        servers: List<RemoteServerConfig>,
        isOnWifi: Boolean,
        saltOverride: String? = null,
        timeOffsetSeconds: Int = 0
    ): String = resolveOwnedUri(track, servers) { server, songId ->
        buildStreamUrl(server, songId, isOnWifi, saltOverride, timeOffsetSeconds)
    }

    fun resolveUriForPolicy(
        track: Track,
        servers: List<RemoteServerConfig>,
        policy: CellularBitratePolicy,
        saltOverride: String? = null,
        timeOffsetSeconds: Int = 0
    ): String = resolveOwnedUri(track, servers) { server, songId ->
        buildStreamUrlForPolicy(server, songId, policy, saltOverride, timeOffsetSeconds)
    }

    fun buildCoverArtUrl(
        server: RemoteServerConfig,
        coverArtId: String,
        sizePx: Int = 600,
        saltOverride: String? = null
    ): String {
        val stableSalt = saltOverride ?: deterministicSalt("cover:${server.id}:$coverArtId:$sizePx")
        return buildEndpointUrl(
            server = server,
            endpoint = "getCoverArt.view",
            extraParams = mapOf("id" to coverArtId, "size" to sizePx.toString()),
            saltOverride = stableSalt
        )
    }

    fun confirmsMutation(rawJson: String): Boolean = try {
        successfulEnvelope(rawJson)
        true
    } catch (_: IllegalArgumentException) {
        false
    }

    fun parsePing(rawJson: String): SubsonicPingResult {
        val root = extractEnvelope(rawJson)
        val status = (root?.get("status") as? JsonPrimitive)?.content
        if (root == null || status != "ok") {
            val error = root?.get("error") as? JsonObject
            return SubsonicPingResult(
                ok = false,
                errorMessage = (error?.get("message") as? JsonPrimitive)?.content,
                errorCode = if (status == "failed") (error?.get("code") as? JsonPrimitive)?.intOrNull else null
            )
        }
        return SubsonicPingResult(
            ok = true,
            serverType = root["type"]?.jsonPrimitive?.content.orEmpty(),
            serverVersion = root["serverVersion"]?.jsonPrimitive?.content
                ?: root["version"]?.jsonPrimitive?.content.orEmpty(),
            openSubsonic = root["openSubsonic"]?.jsonPrimitive?.booleanOrNull == true
        )
    }

    // Accept a page as a unit. A dropped row would shift the next offset or mimic an empty page.
    private fun successfulEnvelope(raw: String, search: Boolean = false): JsonObject {
        val root = Json.parseToJsonElement(raw).jsonObject.getValueOrThrow("subsonic-response")
        val status = (root["status"] as? JsonPrimitive)?.content
        if (search && status == "failed") {
            val error = root["error"] as? JsonObject
            val code = (error?.get("code") as? JsonPrimitive)?.intOrNull
            val message = (error?.get("message") as? JsonPrimitive)?.content.orEmpty().lowercase()
            // Code 30 means that the server needs a protocol upgrade. Codes 0 and 70
            // alone are generic errors and cannot authorize switching APIs.
            if (code == 30 || ((code == 0 || code == 70) && "search3" in message &&
                    listOf("not supported", "unsupported", "not implemented", "unknown method").any { it in message })
            ) throw SearchUnavailableException()
        }
        require(status == "ok" && "error" !in root)
        return root
    }

    private fun JsonObject.getValueOrThrow(name: String): JsonObject = requireNotNull(this[name] as? JsonObject)

    private fun JsonObject.rows(key: String, vararg siblings: String): JsonArray {
        if (key in this) return requireNotNull(this[key] as? JsonArray)
        // Empty results are commonly encoded as {} rather than {"song":[]}.
        require(entries.all { (name, value) -> name in siblings && value is JsonArray })
        return JsonArray(emptyList())
    }

    private fun JsonObject.objectId(): String {
        val value = requireNotNull(this["id"] as? JsonPrimitive)
        require(value != JsonNull && (value.isString || value.longOrNull != null))
        return value.content.trim().also { require(it.isNotEmpty()) }
    }

    private fun JsonObject.countIfPresent(name: String): Int? {
        if (name !in this) return null
        return requireNotNull((this[name] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 })
    }

    fun parseAlbumList(rawJson: String): List<SubsonicAlbumHeader> {
        val albums = successfulEnvelope(rawJson).getValueOrThrow("albumList2").rows("album")
        return albums.map { elem ->
            val obj = elem.jsonObject
            SubsonicAlbumHeader(
                id = obj.objectId(),
                name = MojibakeRepair.fixGbkMojibake(obj.str("name") ?: obj.str("title") ?: "未知专辑"),
                artist = MojibakeRepair.fixGbkMojibake(obj.str("artist") ?: "未知艺术家"),
                songCount = obj.countIfPresent("songCount"),
                coverArtId = obj.str("coverArt"),
                year = obj.intVal("year")
            )
        }
    }

    /** Signed stream URLs depend on the current account and policy. A catalog only needs an identity. */
    fun catalogStreamUri(serverId: String, songId: String): String =
        "starchord-stream:/" + serverId.toByteArray().toHexString() + "/" + songId.toByteArray().toHexString()

    fun parseAlbumTracks(
        rawJson: String,
        server: RemoteServerConfig,
        isOnWifi: Boolean? = null,
        saltOverride: String? = null,
        expectedAlbum: SubsonicAlbumHeader? = null
    ): List<Track> {
        val album = successfulEnvelope(rawJson).getValueOrThrow("album")
        val albumId = album.objectId()
        require(expectedAlbum == null || expectedAlbum.id == albumId)
        val count = album.countIfPresent("songCount")
        val songs = if ("song" !in album && (count == 0 || expectedAlbum?.songCount == 0)) {
            JsonArray(emptyList())
        } else requireNotNull(album["song"] as? JsonArray)
        require(count == null || songs.size == count)
        require(expectedAlbum?.songCount == null || songs.size == expectedAlbum.songCount)
        require(songs.isNotEmpty() || count == 0 || expectedAlbum?.songCount == 0)
        val albumName = MojibakeRepair.fixGbkMojibake(album.str("name") ?: "未知专辑")
        val albumCover = album.str("coverArt")
        val covers = mutableMapOf<String, String>()
        return songs.map { elem ->
            parseSongObject(elem.jsonObject, server, covers, isOnWifi, saltOverride, albumName, albumId, albumCover)
        }
    }

    fun parseSearchSongs(
        rawJson: String,
        server: RemoteServerConfig,
        isOnWifi: Boolean? = null,
        saltOverride: String? = null
    ): List<Track> {
        val result = successfulEnvelope(rawJson, search = true).getValueOrThrow("searchResult3")
        val covers = mutableMapOf<String, String>()
        return result.rows("song", "album", "artist").map { elem ->
            parseSongObject(elem.jsonObject, server, covers, isOnWifi, saltOverride)
        }
    }

    /**
     * Parses OpenSubsonic `getLyricsBySongId.view` (structured synced lyrics) OR
     * falls back to plain LRC text if unsynced / classic `getLyrics.view`.
     */
    fun parseLyricsResponse(rawJson: String): ParsedLyrics {
        return parseLyrics(extractEnvelope(rawJson) ?: return ParsedLyrics())
    }

    /** Unlike a missing lyric, an unsuccessful response must be eligible for retry. */
    fun parseLyricsOrThrow(rawJson: String): ParsedLyrics = parseLyrics(successfulEnvelope(rawJson))

    private fun parseLyrics(root: JsonObject): ParsedLyrics {
        // 1. OpenSubsonic structuredLyrics
        val lyricsList = root["lyricsList"]?.jsonObject?.get("structuredLyrics") as? JsonArray
        if (lyricsList != null && lyricsList.isNotEmpty()) {
            val candidates = lyricsList.filterIsInstance<JsonObject>()
                .sortedByDescending { it["synced"]?.jsonPrimitive?.booleanOrNull == true }
            for (preferred in candidates) {
                val synced = preferred["synced"]?.jsonPrimitive?.booleanOrNull == true
                val offsetMs = preferred["offset"]?.jsonPrimitive?.longOrNull ?: 0L
                val lineArr = preferred["line"] as? JsonArray
                if (lineArr != null && lineArr.isNotEmpty()) {
                    if (synced) {
                        val timedLines = lineArr.mapNotNull { el ->
                            val o = el as? JsonObject ?: return@mapNotNull null
                            val rawText = o.str("value")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                            val text = MojibakeRepair.fixGbkMojibake(rawText)
                            val start = (o["start"]?.jsonPrimitive?.longOrNull ?: 0L) + offsetMs
                            LyricLine(timeMs = start.coerceAtLeast(0L), primaryText = text)
                        }.sortedBy { it.timeMs }

                        // Merge same-timestamp bilingual lines
                        val merged = mergeSameTimestampLines(timedLines)
                        if (merged.isNotEmpty()) {
                            return ParsedLyrics(
                                title = preferred.str("displayTitle")?.let(MojibakeRepair::fixGbkMojibake),
                                artist = preferred.str("displayArtist")?.let(MojibakeRepair::fixGbkMojibake),
                                offsetMs = offsetMs,
                                lines = merged
                            )
                        }
                    } else {
                        val rawJoined = lineArr.mapNotNull { (it as? JsonObject)?.str("value") }
                            .joinToString("\n") { MojibakeRepair.fixGbkMojibake(it) }
                        val parsedLrc = LrcParser.parse(rawJoined)
                        if (!parsedLrc.isEmpty) return parsedLrc
                    }
                }
            }
        }

        // 2. Classic Subsonic `lyrics` field
        val classicContent = root["lyrics"]?.jsonObject?.str("value")
        if (!classicContent.isNullOrBlank()) {
            val repaired = classicContent.lineSequence().joinToString("\n") { MojibakeRepair.fixGbkMojibake(it) }
            val parsed = LrcParser.parse(repaired)
            if (!parsed.isEmpty) return parsed
        }
        return ParsedLyrics()
    }

    private fun parseSongObject(
        obj: JsonObject,
        server: RemoteServerConfig,
        covers: MutableMap<String, String>,
        isOnWifi: Boolean?,
        saltOverride: String?,
        fallbackAlbum: String = "未知专辑",
        fallbackAlbumId: String? = null,
        fallbackCoverId: String? = null
    ): Track {
        val songId = obj.objectId()
        val durationSec = obj["duration"]?.jsonPrimitive?.longOrNull ?: 0L
        val cover = obj.str("coverArt") ?: fallbackCoverId
        return Track(
            id = "sub_${server.id}_$songId",
            title = MojibakeRepair.fixGbkMojibake(obj.str("title") ?: "未知曲目"),
            artist = MojibakeRepair.fixGbkMojibake(obj.str("artist") ?: "未知艺术家"),
            album = MojibakeRepair.fixGbkMojibake(obj.str("album") ?: fallbackAlbum),
            uri = if (isOnWifi == null) catalogStreamUri(server.id, songId)
                else buildStreamUrl(server, songId, isOnWifi, saltOverride),
            durationMs = (durationSec * 1000L).coerceAtLeast(0L),
            artworkUri = cover?.let { covers.getOrPut(it) { buildCoverArtUrl(server, it, saltOverride = saltOverride) } },
            sourceType = TrackSourceType.NAVIDROME_SUBSONIC,
            mimeType = obj.str("contentType"),
            fileSuffix = obj.str("suffix"),
            sampleRateHz = obj.intVal("samplingRate"),
            bitDepth = obj.intVal("bitDepth"),
            bitrateKbps = obj.intVal("bitRate"),
            folderName = server.name,
            remoteServerId = server.id,
            remoteSongId = songId,
            remoteAlbumId = obj.str("albumId") ?: fallbackAlbumId,
            trackNumber = obj.intVal("track"),
            year = obj.intVal("year"),
            sourceSizeBytes = obj["size"]?.jsonPrimitive?.longOrNull?.coerceAtLeast(0L) ?: 0L,
            genre = MojibakeRepair.fixGbkMojibake(obj.str("genre").orEmpty()),
            playCount = obj.intVal("playCount").coerceAtLeast(0)
        )
    }

    private fun mergeSameTimestampLines(sorted: List<LyricLine>): List<LyricLine> {
        val result = mutableListOf<LyricLine>()
        var i = 0
        while (i < sorted.size) {
            val t = sorted[i].timeMs
            val texts = mutableListOf<String>()
            while (i < sorted.size && sorted[i].timeMs == t) {
                val txt = sorted[i].primaryText
                if (texts.none { it == txt }) texts += txt
                i++
            }
            if (texts.isNotEmpty()) {
                result += LyricLine(
                    timeMs = t,
                    primaryText = texts.first(),
                    secondaryText = if (texts.size > 1) texts.drop(1).joinToString(" / ") else null
                )
            }
        }
        return result
    }

    private fun extractEnvelope(rawJson: String): JsonObject? {
        return runCatching {
            val parsed = json.parseToJsonElement(rawJson).jsonObject
            parsed["subsonic-response"]?.jsonObject
        }.getOrNull()
    }

    private fun JsonObject.str(key: String): String? =
        this[key]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotEmpty() }

    private fun JsonObject.intVal(key: String): Int =
        this[key]?.jsonPrimitive?.intOrNull ?: 0

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")
}
