package com.starchord.app.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.security.MessageDigest
import java.util.Locale

@Serializable
enum class TrackSourceType {
    LOCAL_MEDIA_STORE,
    NAVIDROME_SUBSONIC,
    WEBDAV,
    EXTERNAL_STREAM
}

@Serializable
enum class RemoteServerType {
    NAVIDROME_SUBSONIC,
    WEBDAV
}

@Serializable
enum class CellularBitratePolicy(val bitrateKbps: Int, val label: String) {
    RAW_LOSSLESS(0, "原码无损"),
    HIGH_320(320, "320 kbps"),
    BALANCED_192(192, "192 kbps"),
    SAVER_128(128, "128 kbps")
}

@Serializable
enum class OfflineCacheLimitPolicy(val maxBytes: Long, val label: String) {
    GB_1(1024L * 1024L * 1024L, "1 GB"),
    GB_2(2L * 1024L * 1024L * 1024L, "2 GB"),
    GB_5(5L * 1024L * 1024L * 1024L, "5 GB"),
    UNLIMITED(Long.MAX_VALUE, "不限")
}

@Serializable
data class RemoteServerConfig(
    val id: String,
    val name: String,
    val type: RemoteServerType,
    val baseUrl: String,
    val username: String = "",
    val password: String = "",
    val rootPath: String = "/",
    val wifiRawLossless: Boolean = true,
    val cellularPolicy: CellularBitratePolicy = CellularBitratePolicy.BALANCED_192,
    val enabled: Boolean = true,
    // Keep v4.1 server settings readable. A null override follows the two network preferences.
    val wifiPolicy: CellularBitratePolicy = if (wifiRawLossless) CellularBitratePolicy.RAW_LOSSLESS else cellularPolicy,
    val playbackOverride: CellularBitratePolicy? = null,
    val isManagedCloud: Boolean = false,
    val allowLocalHttp: Boolean = false
) {
    fun streamPolicy(isOnWifi: Boolean): CellularBitratePolicy =
        playbackOverride ?: if (isOnWifi) wifiPolicy else cellularPolicy
}

@Serializable
enum class AudioQualityTier(val priority: Int) {
    HI_RES(5),
    LOSSLESS_FLAC(4),
    LOSSLESS_WAV(3),
    HQ_320(2),
    STANDARD_LOSSY(1),
    UNKNOWN(0)
}

@Serializable
data class AudioQualityInfo(
    val tier: AudioQualityTier,
    val badgeText: String,
    val formatLabel: String,
    val detailLabel: String
)

object AudioQualityResolver {
    fun resolve(
        mimeType: String?,
        uri: String,
        sampleRateHz: Int = 0,
        bitDepth: Int = 0,
        bitrateKbps: Int = 0,
        explicitSuffix: String? = null
    ): AudioQualityInfo {
        val ext = explicitSuffix?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
            ?: uri.substringBefore('?').substringBefore('#')
                .substringAfterLast('.', "")
                .lowercase(Locale.ROOT)
        val mime = mimeType.orEmpty().lowercase(Locale.ROOT)

        val format = when {
            mime.contains("flac") || ext == "flac" -> "FLAC"
            mime.contains("wav") || ext == "wav" -> "WAV"
            mime.contains("mpeg") || mime.contains("mp3") || ext == "mp3" -> "MP3"
            mime.contains("mp4") || mime.contains("aac") || ext == "m4a" || ext == "aac" -> "AAC"
            mime.contains("opus") || ext == "opus" -> "OPUS"
            mime.contains("ogg") || mime.contains("vorbis") || ext == "ogg" -> "OGG"
            else -> ext.uppercase(Locale.ROOT).ifBlank { "AUDIO" }
        }

        val isLosslessFormat = format == "FLAC" || format == "WAV"
        val isTrueHiRes = isLosslessFormat && (sampleRateHz > 48_000 || bitDepth >= 24)

        val tier = when {
            isTrueHiRes -> AudioQualityTier.HI_RES
            format == "FLAC" -> AudioQualityTier.LOSSLESS_FLAC
            format == "WAV" -> AudioQualityTier.LOSSLESS_WAV
            bitrateKbps >= 310 -> AudioQualityTier.HQ_320
            format == "MP3" || format == "AAC" || format == "OGG" || format == "OPUS" -> AudioQualityTier.STANDARD_LOSSY
            else -> AudioQualityTier.UNKNOWN
        }

        val badgeText = when (tier) {
            AudioQualityTier.HI_RES -> "Hi-Res"
            AudioQualityTier.LOSSLESS_FLAC -> "FLAC"
            AudioQualityTier.LOSSLESS_WAV -> "WAV"
            AudioQualityTier.HQ_320 -> "320kbps"
            AudioQualityTier.STANDARD_LOSSY -> if (bitrateKbps > 0) "$format · ${bitrateKbps}k" else format
            AudioQualityTier.UNKNOWN -> format
        }

        val detailParts = buildList {
            add(format)
            if (bitDepth > 0 && isLosslessFormat) add("${bitDepth}-bit")
            if (sampleRateHz > 0) {
                val khz = sampleRateHz / 1000
                val remainder = sampleRateHz % 1000
                add(when {
                    remainder == 0 -> "$khz kHz"
                    remainder % 100 == 0 -> "$khz.${remainder / 100} kHz"
                    else -> String.format(Locale.US, "%.1f kHz", sampleRateHz / 1000.0)
                })
            }
            if (bitrateKbps > 0) add("${bitrateKbps} kbps")
        }

        return AudioQualityInfo(
            tier = tier,
            badgeText = badgeText,
            formatLabel = format,
            detailLabel = detailParts.joinToString(" · ")
        )
    }
}

@Serializable
data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val uri: String,
    val durationMs: Long = 0L,
    val artworkUri: String? = null,
    val sourceType: TrackSourceType = TrackSourceType.LOCAL_MEDIA_STORE,
    val mimeType: String? = null,
    val fileSuffix: String? = null,
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0,
    val bitrateKbps: Int = 0,
    val folderName: String = "",
    val embeddedLyrics: String? = null,
    val sidecarLyricUri: String? = null,
    val mediaStoreId: Long? = null,
    val remoteServerId: String? = null,
    val remoteSongId: String? = null,
    val remoteAlbumId: String? = null,
    val trackNumber: Int = 0,
    val year: Int = 0,
    val sourceSizeBytes: Long = 0L,
    val genre: String = "",
    val playCount: Int = 0
) {
    /** Full original file, in decimal MB. Older catalogs only store the average bitrate. */
    val originalSizeMb: Double?
        get() = when {
            sourceSizeBytes > 0L -> sourceSizeBytes / 1_000_000.0
            durationMs > 0L && bitrateKbps > 0 -> durationMs.toDouble() * bitrateKbps / 8_000_000.0
            else -> null
        }

    // These depend only on immutable constructor fields. Never add them to the stored schema.
    @Transient
    val stableKey = if (sourceType == TrackSourceType.NAVIDROME_SUBSONIC &&
        !remoteServerId.isNullOrBlank() && !remoteSongId.isNullOrBlank()
    ) "${sourceType.name}:$remoteServerId:$remoteSongId" else "${sourceType.name}:$id:${shortHash(uri)}"

    val qualityInfo by lazy(LazyThreadSafetyMode.PUBLICATION) {
        AudioQualityResolver.resolve(mimeType, uri, sampleRateHz, bitDepth, bitrateKbps, fileSuffix)
    }

    val sourceLabel: String
        get() = when (sourceType) {
            TrackSourceType.LOCAL_MEDIA_STORE -> "本地音乐"
            TrackSourceType.NAVIDROME_SUBSONIC -> "Navidrome"
            TrackSourceType.WEBDAV -> "WebDAV"
            TrackSourceType.EXTERNAL_STREAM -> "外部歌单"
        }

    val isRemoteStream: Boolean
        get() = sourceType == TrackSourceType.NAVIDROME_SUBSONIC ||
            sourceType == TrackSourceType.WEBDAV ||
            sourceType == TrackSourceType.EXTERNAL_STREAM

    companion object {
        fun shortHash(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return digest.toHexString(0, 6)
        }

        fun formatDuration(ms: Long): String {
            if (ms <= 0L) return "00:00"
            val totalSeconds = ms / 1000L
            val minutes = totalSeconds / 60L
            val seconds = totalSeconds % 60L
            return minutes.toString().padStart(2, '0') + ":" + seconds.toString().padStart(2, '0')
        }
    }
}

@Serializable
data class UserPlaylist(
    val id: String,
    val name: String,
    val trackKeys: List<String> = emptyList(),
    val importedTracks: List<Track> = emptyList(),
    val sourceFormat: String = "CUSTOM",
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    // trackKeys preserves each position. Detached entries have only a display label, never a URI.
    val unavailableTitles: Map<String, String> = emptyMap()
)

@Serializable
enum class PlaybackMode {
    SEQUENTIAL,
    REPEAT_ALL,
    REPEAT_ONE,
    SHUFFLE
}

data class QueueState(
    val tracks: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val mode: PlaybackMode = PlaybackMode.REPEAT_ALL,
    val shuffleOrder: List<Int> = emptyList(),
    val shufflePosition: Int = -1
) {
    val currentTrack: Track?
        get() = tracks.getOrNull(currentIndex)

    val isEmpty: Boolean
        get() = tracks.isEmpty() || currentIndex !in tracks.indices
}

data class LyricLine(
    val timeMs: Long,
    val primaryText: String,
    val secondaryText: String? = null
)

data class ParsedLyrics(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val offsetMs: Long = 0L,
    val lines: List<LyricLine> = emptyList()
) {
    val isEmpty: Boolean get() = lines.isEmpty()
}

data class AlbumGroup(
    val key: String,
    val name: String,
    val artist: String,
    val artworkUri: String?,
    val year: Int,
    val tracks: List<Track>,
    val sourceLabel: String
)

data class ArtistGroup(
    val key: String,
    val name: String,
    val artworkUri: String?,
    val tracks: List<Track>,
    val albumCount: Int
)
