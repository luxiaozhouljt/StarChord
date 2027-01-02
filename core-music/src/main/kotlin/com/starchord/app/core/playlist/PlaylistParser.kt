package com.starchord.app.core.playlist

import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import java.net.URI

data class ParsedPlaylistResult(
    val name: String,
    val format: String,
    val tracks: List<Track>,
    val skippedCount: Int = 0
)

@Serializable
private data class JsonPlaylistEnvelope(
    val name: String? = null,
    val tracks: List<JsonTrackItem> = emptyList()
)

@Serializable
private data class JsonTrackItem(
    val id: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val uri: String? = null,
    val url: String? = null,
    val durationMs: Long? = null,
    val durationSec: Long? = null,
    val artworkUri: String? = null,
    val cover: String? = null,
    val mimeType: String? = null,
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val bitrateKbps: Int? = null,
    val lyrics: String? = null
)

object PlaylistParser {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        prettyPrint = true
    }

    private val extInfRegex = Regex("""^#EXTINF:\s*(-?\d+(?:\.\d+)?)\s*(?:[^,]*)?,(.*)$""")

    fun parseAuto(rawText: String, fallbackName: String = "导入歌单"): ParsedPlaylistResult {
        val cleaned = rawText.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) {
            return ParsedPlaylistResult(name = fallbackName, format = "EMPTY", tracks = emptyList())
        }
        return if (cleaned.startsWith("{") || cleaned.startsWith("[")) {
            parseJson(cleaned, fallbackName)
        } else {
            parseM3u(cleaned, fallbackName)
        }
    }

    fun parseM3u(rawText: String, fallbackName: String = "M3U 歌单"): ParsedPlaylistResult {
        val cleaned = rawText.removePrefix("\uFEFF")
        var playlistName = fallbackName
        var pendingTitle: String? = null
        var pendingArtist: String? = null
        var pendingDurationMs = 0L

        val tracks = mutableListOf<Track>()
        val seenUris = LinkedHashSet<String>()
        var skipped = 0

        cleaned.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach

            if (line.startsWith("#")) {
                when {
                    line.startsWith("#PLAYLIST:", ignoreCase = true) -> {
                        val candidate = line.substringAfter(':').trim()
                        if (candidate.isNotEmpty()) playlistName = candidate
                    }
                    line.startsWith("#EXTINF:", ignoreCase = true) -> {
                        val match = extInfRegex.matchEntire(line)
                        if (match != null) {
                            val sec = match.groupValues[1].toDoubleOrNull() ?: 0.0
                            pendingDurationMs = if (sec > 0) (sec * 1000.0).toLong() else 0L
                            val display = match.groupValues[2].trim()
                            val dashIdx = display.indexOf(" - ")
                            if (dashIdx > 0) {
                                pendingArtist = display.substring(0, dashIdx).trim().ifEmpty { null }
                                pendingTitle = display.substring(dashIdx + 3).trim().ifEmpty { null }
                            } else {
                                pendingArtist = null
                                pendingTitle = display.ifEmpty { null }
                            }
                        }
                    }
                }
                return@forEach
            }

            if (!isSupportedMediaTarget(line)) {
                skipped++
                pendingTitle = null
                pendingArtist = null
                pendingDurationMs = 0L
                return@forEach
            }

            if (!seenUris.add(line)) {
                skipped++
                pendingTitle = null
                pendingArtist = null
                pendingDurationMs = 0L
                return@forEach
            }

            val inferredName = inferNameFromUri(line)
            val title = pendingTitle ?: inferredName
            val artist = pendingArtist ?: "未知艺术家"

            tracks += Track(
                id = "ext_${Track.shortHash(line)}",
                title = title,
                artist = artist,
                album = playlistName,
                uri = line,
                durationMs = pendingDurationMs,
                sourceType = TrackSourceType.EXTERNAL_STREAM,
                folderName = playlistName
            )

            pendingTitle = null
            pendingArtist = null
            pendingDurationMs = 0L
        }

        return ParsedPlaylistResult(
            name = playlistName,
            format = "M3U8",
            tracks = tracks,
            skippedCount = skipped
        )
    }

    fun parseJson(rawText: String, fallbackName: String = "JSON 歌单"): ParsedPlaylistResult {
        val cleaned = rawText.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) {
            return ParsedPlaylistResult(name = fallbackName, format = "JSON", tracks = emptyList())
        }

        val element = runCatching { json.parseToJsonElement(cleaned) }.getOrNull()
            ?: return ParsedPlaylistResult(name = fallbackName, format = "JSON", tracks = emptyList(), skippedCount = 1)

        val (resolvedName, items) = when (element) {
            is JsonObject -> {
                val env = runCatching { json.decodeFromJsonElement<JsonPlaylistEnvelope>(element) }.getOrNull()
                val name = env?.name?.trim()?.ifEmpty { fallbackName } ?: fallbackName
                name to (env?.tracks ?: emptyList())
            }
            is JsonArray -> {
                val list = runCatching { json.decodeFromJsonElement<List<JsonTrackItem>>(element) }.getOrNull()
                    ?: emptyList()
                fallbackName to list
            }
            else -> return ParsedPlaylistResult(name = fallbackName, format = "JSON", tracks = emptyList(), skippedCount = 1)
        }

        val tracks = mutableListOf<Track>()
        val seenUris = LinkedHashSet<String>()
        var skipped = 0

        items.forEach { item ->
            val targetUri = (item.uri ?: item.url).orEmpty().trim()
            if (targetUri.isEmpty() || !isSupportedMediaTarget(targetUri) || !seenUris.add(targetUri)) {
                skipped++
                return@forEach
            }

            val durationMs = when {
                (item.durationMs ?: 0L) > 0L -> item.durationMs!!
                (item.durationSec ?: 0L) > 0L -> item.durationSec!! * 1000L
                else -> 0L
            }

            tracks += Track(
                id = item.id?.trim()?.ifEmpty { null } ?: "ext_${Track.shortHash(targetUri)}",
                title = item.title?.trim()?.ifEmpty { null } ?: inferNameFromUri(targetUri),
                artist = item.artist?.trim()?.ifEmpty { null } ?: "未知艺术家",
                album = item.album?.trim()?.ifEmpty { null } ?: resolvedName,
                uri = targetUri,
                durationMs = durationMs,
                artworkUri = (item.artworkUri ?: item.cover)?.trim()?.ifEmpty { null },
                sourceType = TrackSourceType.EXTERNAL_STREAM,
                mimeType = item.mimeType?.trim()?.ifEmpty { null },
                sampleRateHz = (item.sampleRateHz ?: 0).coerceAtLeast(0),
                bitDepth = (item.bitDepth ?: 0).coerceAtLeast(0),
                bitrateKbps = (item.bitrateKbps ?: 0).coerceAtLeast(0),
                folderName = resolvedName,
                embeddedLyrics = item.lyrics?.trim()?.ifEmpty { null }
            )
        }

        return ParsedPlaylistResult(
            name = resolvedName,
            format = "JSON",
            tracks = tracks,
            skippedCount = skipped
        )
    }

    fun exportM3u8(playlistName: String, tracks: List<Track>): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#PLAYLIST:$playlistName")
        tracks.forEach { track ->
            val sec = if (track.durationMs > 0L) track.durationMs / 1000L else -1L
            appendLine("#EXTINF:$sec,${track.artist} - ${track.title}")
            appendLine(track.uri)
        }
    }

    fun exportJson(playlistName: String, tracks: List<Track>): String {
        val envelope = JsonPlaylistEnvelope(
            name = playlistName,
            tracks = tracks.map {
                JsonTrackItem(
                    id = it.id,
                    title = it.title,
                    artist = it.artist,
                    album = it.album,
                    uri = it.uri,
                    durationMs = it.durationMs,
                    artworkUri = it.artworkUri,
                    mimeType = it.mimeType,
                    sampleRateHz = it.sampleRateHz.takeIf { v -> v > 0 },
                    bitDepth = it.bitDepth.takeIf { v -> v > 0 },
                    bitrateKbps = it.bitrateKbps.takeIf { v -> v > 0 },
                    lyrics = it.embeddedLyrics
                )
            }
        )
        return json.encodeToString(envelope)
    }

    private fun isSupportedMediaTarget(target: String): Boolean {
        val lower = target.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return runCatching {
                val uri = URI(target)
                !uri.host.isNullOrBlank()
            }.getOrDefault(false)
        }
        return lower.startsWith("content://") ||
            lower.startsWith("file://") ||
            lower.startsWith("android.resource://") ||
            target.startsWith("/")
    }

    private fun inferNameFromUri(uri: String): String {
        val stripped = uri.substringBefore('?').substringBefore('#')
        val segment = stripped.substringAfterLast('/').substringAfterLast('\\')
        val decoded = runCatching { java.net.URLDecoder.decode(segment, "UTF-8") }.getOrDefault(segment)
        return decoded.substringBeforeLast('.').ifBlank { "未命名音轨" }
    }
}
