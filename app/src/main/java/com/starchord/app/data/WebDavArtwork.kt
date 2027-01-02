package com.starchord.app.data

import coil3.ImageLoader
import coil3.Uri
import coil3.fetch.Fetcher
import coil3.key.Keyer
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.Options
import coil3.toUri
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.util.Base64

private const val ART_SCHEME = "starchord-dav-art"
private const val SUB_ART_SCHEME = "starchord-sub-art"

private fun encode(value: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray())

/** Bind only app-created library covers. Never persist these models in a catalog or exported playlist. */
internal fun Track.artworkModelUri(): String? {
    val url = artworkUri?.takeIf { it.isNotBlank() } ?: return null
    if (sourceType == TrackSourceType.NAVIDROME_SUBSONIC) {
        val session = RemoteAuthRegistry.subsonicFor(remoteServerId) ?: return null
        val cover = url.toHttpUrlOrNull() ?: return null
        if (!cover.encodedPath.endsWith("/rest/getCoverArt.view")) return null
        val id = cover.queryParameter("id")?.takeIf { it.isNotBlank() } ?: return null
        val size = cover.queryParameter("size")?.toIntOrNull()?.takeIf { it > 0 } ?: 600
        val path = encode("$size:$id")
        return "$SUB_ART_SCHEME://" + session.artworkKey + "/$path"
    }
    if (sourceType != TrackSourceType.WEBDAV) {
        // Imported artwork strings cannot select either account-bound fetcher.
        return url.takeUnless {
            it.startsWith("$ART_SCHEME:", ignoreCase = true) || it.startsWith("$SUB_ART_SCHEME:", ignoreCase = true)
        }
    }
    val session = RemoteAuthRegistry.sessionFor(remoteServerId) ?: return null
    if (!session.allows(url)) return null
    val path = encode(url)
    return "$ART_SCHEME://${session.artworkKey}/$path"
}

internal fun List<Track>.firstArtworkModelUri(): String? =
    firstNotNullOfOrNull { it.artworkModelUri() }

internal class WebDavArtwork private constructor(val session: LibrarySession, val url: String, val diskKey: String) {
    companion object : Fetcher.Factory<Uri> {
        // A queued notification can outlive the account. Check before Coil reads memory as well as disk.
        val memoryKeyer = Keyer<Uri> { data, _ -> resolve(data)?.let { data.toString() } }

        fun resolve(data: Uri): WebDavArtwork? {
            if (data.scheme != ART_SCHEME && data.scheme != SUB_ART_SCHEME) return null
            val handle = data.authority ?: throw IOException("封面账户已变更")
            val path = data.path.orEmpty().removePrefix("/")
            val payload = try {
                Base64.getUrlDecoder().decode(path).decodeToString()
            } catch (_: IllegalArgumentException) {
                throw IOException("封面地址无效")
            }
            if (data.scheme == SUB_ART_SCHEME) {
                val session = RemoteAuthRegistry.subsonicByArtworkKey(handle)
                    ?: throw IOException("曲库账户已变更")
                val id = payload.substringAfter(':', "")
                val size = payload.substringBefore(':').toIntOrNull()
                if (size == null || size <= 0 || id.isBlank()) throw IOException("封面参数无效")
                val diskKey = "$SUB_ART_SCHEME:" + session.artworkCacheScope + ":$path"
                return WebDavArtwork(session, session.artworkUrl(id, size), diskKey)
            }
            val session = RemoteAuthRegistry.sessionByArtworkKey(handle)
                ?: throw IOException("WebDAV 账户已变更")
            if (!session.allows(payload)) throw IOException("WebDAV 封面超出授权目录")
            val diskKey = "$ART_SCHEME:" + session.artworkCacheScope + ":$payload"
            return WebDavArtwork(session, payload, diskKey)
        }

        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val cover = resolve(data) ?: return null
            return OkHttpNetworkFetcherFactory(callFactory = { cover.session.client }).create(
                cover.url.toUri(), options.copy(diskCacheKey = cover.diskKey), imageLoader
            )
        }
    }
}
