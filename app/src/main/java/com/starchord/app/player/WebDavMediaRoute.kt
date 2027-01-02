package com.starchord.app.player

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.data.LibrarySession
import com.starchord.app.data.RemoteAuthRegistry
import okhttp3.OkHttpClient
import java.io.IOException

/** Bind Media3 requests to a process-local account. SimpleCache keeps its existing stable key. */
internal class WebDavMediaRoute private constructor(val cacheKey: String, private val owner: LibrarySession?) {
    val client: OkHttpClient? get() = owner?.takeIf { it.isCurrent() }?.playbackClient

    fun requireCurrent() {
        if (owner?.isCurrent() != true) throw IOException("曲库账号已变更，请重新选择曲目")
    }

    companion object {
        private const val DAV = "dav-session:"
        private const val SUB = "sub-session:"

        private fun owner(track: Track): LibrarySession? = when (track.sourceType) {
            TrackSourceType.WEBDAV -> RemoteAuthRegistry.sessionFor(track.remoteServerId)
                ?.takeIf { track.id.substringBeforeLast('_', "") == "dav_" + it.serverId && it.allows(track.uri) }
            TrackSourceType.NAVIDROME_SUBSONIC -> RemoteAuthRegistry.subsonicFor(track.remoteServerId)
                ?.takeUnless { track.remoteSongId.isNullOrBlank() }
            else -> null
        }

        private fun session(track: Track, servers: List<RemoteServerConfig>): LibrarySession? {
            val server = servers.singleOrNull { it.id == track.remoteServerId } ?: return null
            return owner(track)?.takeIf { it.matches(server) }
        }

        fun canAccess(track: Track): Boolean = when (track.sourceType) {
            TrackSourceType.NAVIDROME_SUBSONIC, TrackSourceType.WEBDAV -> owner(track) != null
            else -> true
        }

        fun canAccess(track: Track, servers: List<RemoteServerConfig>): Boolean = when (track.sourceType) {
            TrackSourceType.NAVIDROME_SUBSONIC, TrackSourceType.WEBDAV -> session(track, servers) != null
            else -> true
        }

        fun playbackKey(track: Track, cacheKey: String, servers: List<RemoteServerConfig>): String {
            val stable = track.stableKey
            val safeKey = cacheKey.takeIf { it == stable || it.startsWith("$stable:") } ?: stable
            val prefix = when (track.sourceType) {
                TrackSourceType.NAVIDROME_SUBSONIC -> SUB
                TrackSourceType.WEBDAV -> DAV
                else -> return safeKey
            }
            val handle = session(track, servers)?.key.orEmpty()
            return "$prefix$handle:$safeKey"
        }

        fun subsonicCacheKey(key: String?): String? {
            if (key == null || !key.startsWith(SUB)) return null
            return key.removePrefix(SUB).substringAfter(':', "")
        }

        // Retain the same handle when the user accepts a temporary raw-quality fallback.
        fun originalQualityKey(key: String?, mediaId: String): String? {
            if (key == null) return null
            val cacheKey = subsonicCacheKey(key) ?: return null
            if (!cacheKey.startsWith("$mediaId:mp3_")) return null
            val handle = key.removePrefix(SUB).substringBefore(':')
            if (RemoteAuthRegistry.subsonicByKey(handle) == null) return null
            return "$SUB$handle:$mediaId:raw"
        }

        fun forPlayback(key: String?, url: String): WebDavMediaRoute? {
            if (key == null) return null
            // Unbound legacy or expired account entries must fail *before* SimpleCache opens.
            if (key.startsWith("WEBDAV:") || key.startsWith("NAVIDROME_SUBSONIC:")) {
                return WebDavMediaRoute(key, null)
            }
            val binding = when {
                key.startsWith(DAV) -> key.removePrefix(DAV)
                key.startsWith(SUB) -> key.removePrefix(SUB)
                else -> return null
            }
            val cacheKey = binding.substringAfter(':', "")
            val handle = binding.substringBefore(':')
            val owner = when {
                key.startsWith(DAV) && cacheKey.startsWith("WEBDAV:") ->
                    RemoteAuthRegistry.sessionByKey(handle)?.takeIf { session ->
                        val trackId = cacheKey.removePrefix("WEBDAV:").substringBefore(':')
                        trackId.substringBeforeLast('_', "") == "dav_" + session.serverId && session.allows(url)
                    }
                key.startsWith(SUB) && cacheKey.startsWith("NAVIDROME_SUBSONIC:") ->
                    RemoteAuthRegistry.subsonicByKey(handle)?.takeIf { it.allowsStream(url, cacheKey) }
                else -> null
            }
            return WebDavMediaRoute(cacheKey, owner)
        }

        fun downloadClient(track: Track, servers: List<RemoteServerConfig>): OkHttpClient? =
            when (track.sourceType) {
                TrackSourceType.NAVIDROME_SUBSONIC, TrackSourceType.WEBDAV -> session(track, servers)?.client
                else -> RemoteAuthRegistry.publicClient
            }
    }
}
