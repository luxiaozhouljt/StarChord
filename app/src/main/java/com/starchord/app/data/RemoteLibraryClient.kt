package com.starchord.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.starchord.app.core.library.TrackLibraryEngine
import com.starchord.app.core.lyrics.LrcParser
import com.starchord.app.core.model.ParsedLyrics
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.remote.SubsonicProtocol
import com.starchord.app.core.remote.SubsonicScanStatus
import com.starchord.app.core.remote.WebDavProtocol
import com.starchord.app.player.AudioCacheHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException

data class ServerConnectionTestResult(
    val ok: Boolean,
    val latencyMs: Long,
    val summary: String,
    val detail: String
)

/**
 * Thread-safe registry mapping configured WebDAV base URLs to their Basic Auth headers
 * so both ExoPlayer audio streaming and Coil cover art loading authenticate seamlessly.
 */
object RemoteAuthRegistry {
    private val prefixToAuth = ConcurrentHashMap<String, String>()

    fun updateServers(servers: List<RemoteServerConfig>) {
        prefixToAuth.clear()
        servers.filter { it.enabled && it.type == RemoteServerType.WEBDAV }.forEach { srv ->
            val base = SubsonicProtocol.normalizeBaseUrl(srv.baseUrl).trimEnd('/')
            val header = WebDavProtocol.buildBasicAuthHeader(srv.username, srv.password)
            if (base.isNotEmpty() && header != null) {
                prefixToAuth[base.lowercase()] = header
            }
        }
    }

    fun authHeaderForUrl(url: String): String? {
        val lower = url.lowercase()
        return prefixToAuth.entries.firstOrNull { (prefix, _) -> lower.startsWith(prefix) }?.value
    }
}

object NetworkQualityDetector {
    fun isOnUnmeteredWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        // Even a temporarily unmetered 5G plan must respect the mobile quality setting.
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
}

object RemoteLibraryClient {

    private val propfindMediaType = "application/xml; charset=utf-8".toMediaType()
    private val propfindBodyXml = """
        <?xml version="1.0" encoding="utf-8"?>
        <D:propfind xmlns:D="DAV:">
          <D:prop>
            <D:displayname/>
            <D:resourcetype/>
            <D:getcontenttype/>
            <D:getcontentlength/>
          </D:prop>
        </D:propfind>
    """.trimIndent()

    suspend fun testConnection(server: RemoteServerConfig): ServerConnectionTestResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            when (server.type) {
                RemoteServerType.NAVIDROME_SUBSONIC -> {
                    val url = SubsonicProtocol.buildEndpointUrl(server, "ping.view")
                    executeWithStaleConnRetry(
                        buildRequest = { forceNew ->
                            Request.Builder().url(url).get().apply {
                                if (forceNew) header("Connection", "close")
                            }.build()
                        }
                    ) { resp ->
                        val latency = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                        val body = resp.body.string()
                        if (!resp.isSuccessful) {
                            return@executeWithStaleConnRetry ServerConnectionTestResult(
                                ok = false,
                                latencyMs = latency,
                                summary = "HTTP ${resp.code}",
                                detail = "服务器响应异常（HTTP ${resp.code}），请核对地址与端口"
                            )
                        }
                        val ping = SubsonicProtocol.parsePing(body)
                        if (ping.ok) {
                            val label = listOf(ping.serverType, ping.serverVersion)
                                .filter { it.isNotBlank() }
                                .joinToString(" ")
                                .ifBlank { "OpenSubsonic" }
                            ServerConnectionTestResult(
                                ok = true,
                                latencyMs = latency,
                                summary = "在线 · ${latency}ms",
                                detail = "连接成功：$label（${if (ping.openSubsonic) "支持同步歌词与无损直出" else "标准 Subsonic"}）"
                            )
                        } else {
                            ServerConnectionTestResult(
                                ok = false,
                                latencyMs = latency,
                                summary = "鉴权失败",
                                detail = ping.errorMessage ?: "用户名或密码错误"
                            )
                        }
                    }
                }

                RemoteServerType.WEBDAV -> {
                    val dirUrl = WebDavProtocol.buildDirectoryUrl(server)
                    val authHeader = WebDavProtocol.buildBasicAuthHeader(server.username, server.password)
                    executeWithStaleConnRetry(
                        buildRequest = { forceNew ->
                            Request.Builder()
                                .url(dirUrl)
                                .method("PROPFIND", propfindBodyXml.toRequestBody(propfindMediaType))
                                .header("Depth", "1")
                                .apply {
                                    authHeader?.let { header("Authorization", it) }
                                    if (forceNew) header("Connection", "close")
                                }
                                .build()
                        }
                    ) { resp ->
                        val latency = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                        val body = resp.body.string()
                        when (resp.code) {
                            200, 207 -> {
                                val listing = WebDavProtocol.parsePropfindXml(body, dirUrl, server)
                                ServerConnectionTestResult(
                                    ok = true,
                                    latencyMs = latency,
                                    summary = "在线 · ${latency}ms",
                                    detail = "WebDAV 已连通：根目录发现 ${listing.subdirectories.size} 个子目录与 ${listing.tracks.size} 首音频"
                                )
                            }
                            401, 403 -> ServerConnectionTestResult(
                                ok = false,
                                latencyMs = latency,
                                summary = "认证失败",
                                detail = "WebDAV 账号或密码无效（HTTP ${resp.code}）"
                            )
                            else -> ServerConnectionTestResult(
                                ok = false,
                                latencyMs = latency,
                                summary = "HTTP ${resp.code}",
                                detail = "目标路径不支持 WebDAV PROPFIND（HTTP ${resp.code}）"
                            )
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            val latency = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            ServerConnectionTestResult(
                ok = false,
                latencyMs = latency,
                summary = "无法连接",
                detail = t.localizedMessage ?: "连接超时或网络不可达"
            )
        }
    }

    suspend fun syncServerTracks(
        server: RemoteServerConfig,
        isOnWifi: Boolean
    ): List<Track> = withContext(Dispatchers.IO) {
        if (!server.enabled) return@withContext emptyList()
        when (server.type) {
            RemoteServerType.NAVIDROME_SUBSONIC -> syncNavidrome(server, isOnWifi)
            RemoteServerType.WEBDAV -> syncWebDav(server)
        }
    }

    private suspend fun syncNavidrome(server: RemoteServerConfig, isOnWifi: Boolean): List<Track> = coroutineScope {
        // 1. Primary: OpenSubsonic high-speed paginated search3 (empty query returns all tracks 500/page)
        val searchCollected = mutableListOf<Track>()
        var songOffset = 0
        val pageSize = 500
        val maxPages = 60 // Up to 30,000 tracks
        for (page in 0 until maxPages) {
            val searchUrl = SubsonicProtocol.buildEndpointUrl(
                server = server,
                endpoint = "search3.view",
                extraParams = mapOf(
                    "query" to "",
                    "songCount" to pageSize.toString(),
                    "songOffset" to songOffset.toString(),
                    "albumCount" to "0",
                    "artistCount" to "0"
                )
            )
            val searchJson = executeGetStringOrThrow(searchUrl)
            val batch = SubsonicProtocol.parseSearchSongs(searchJson, server, isOnWifi)
            if (batch.isEmpty()) break
            searchCollected.addAll(batch)
            if (batch.size < pageSize) break
            songOffset += batch.size
        }

        if (searchCollected.isNotEmpty()) {
            return@coroutineScope TrackLibraryEngine.deduplicate(searchCollected)
        }

        // 2. Fallback for legacy Subsonic servers: paginated getAlbumList2 + concurrent getAlbum
        val allAlbums = mutableListOf<com.starchord.app.core.remote.SubsonicAlbumHeader>()
        var albumOffset = 0
        for (page in 0 until maxPages) {
            val listUrl = SubsonicProtocol.buildEndpointUrl(
                server = server,
                endpoint = "getAlbumList2.view",
                extraParams = mapOf(
                    "type" to "alphabeticalByName",
                    "size" to pageSize.toString(),
                    "offset" to albumOffset.toString()
                )
            )
            val albumsJson = executeGetStringOrThrow(listUrl)
            val batch = SubsonicProtocol.parseAlbumList(albumsJson)
            if (batch.isEmpty()) break
            allAlbums.addAll(batch)
            if (batch.size < pageSize) break
            albumOffset += batch.size
        }
        if (allAlbums.isEmpty()) return@coroutineScope emptyList()

        val semaphore = Semaphore(permits = 6)
        val tracks = allAlbums.map { album ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    val albumUrl = SubsonicProtocol.buildEndpointUrl(
                        server = server,
                        endpoint = "getAlbum.view",
                        extraParams = mapOf("id" to album.id)
                    )
                    val body = executeGetString(albumUrl) ?: return@withPermit emptyList()
                    SubsonicProtocol.parseAlbumTracks(body, server, isOnWifi)
                }
            }
        }.awaitAll().flatten()

        TrackLibraryEngine.deduplicate(tracks)
    }

    private suspend fun syncWebDav(server: RemoteServerConfig): List<Track> = withContext(Dispatchers.IO) {
        val rootUrl = WebDavProtocol.buildDirectoryUrl(server)
        val authHeader = WebDavProtocol.buildBasicAuthHeader(server.username, server.password)

        val visited = HashSet<String>()
        val queue = ArrayDeque<Pair<String, Int>>()
        queue.add(rootUrl to 0)
        val collected = mutableListOf<Track>()

        val maxDepth = 4
        val maxDirs = 100
        var scannedDirs = 0

        while (queue.isNotEmpty() && scannedDirs < maxDirs) {
            val (dirUrl, depth) = queue.removeFirst()
            if (!visited.add(dirUrl)) continue
            scannedDirs++

            val xml = runCatching {
                executeWithStaleConnRetry(
                    buildRequest = { forceNew ->
                        Request.Builder()
                            .url(dirUrl)
                            .method("PROPFIND", propfindBodyXml.toRequestBody(propfindMediaType))
                            .header("Depth", "1")
                            .apply {
                                authHeader?.let { header("Authorization", it) }
                                if (forceNew) header("Connection", "close")
                            }
                            .build()
                    }
                ) { resp ->
                    if (resp.code == 200 || resp.code == 207) resp.body.string() else null
                }
            }.getOrNull() ?: continue

            val listing = WebDavProtocol.parsePropfindXml(xml, dirUrl, server)
            collected.addAll(listing.tracks)

            if (depth < maxDepth) {
                listing.subdirectories.forEach { sub ->
                    val nextUrl = if (sub.absoluteUrl.endsWith("/")) sub.absoluteUrl else "${sub.absoluteUrl}/"
                    if (nextUrl !in visited) {
                        queue.add(nextUrl to (depth + 1))
                    }
                }
            }
        }

        TrackLibraryEngine.deduplicate(collected)
    }

    suspend fun fetchRemoteLyrics(
        track: Track,
        servers: List<RemoteServerConfig>
    ): ParsedLyrics = withContext(Dispatchers.IO) {
        val server = servers.firstOrNull { it.id == track.remoteServerId }

        if (track.sourceType == TrackSourceType.NAVIDROME_SUBSONIC && server != null && track.remoteSongId != null) {
            // 1. OpenSubsonic synced lyrics endpoint
            val syncedUrl = SubsonicProtocol.buildEndpointUrl(
                server = server,
                endpoint = "getLyricsBySongId.view",
                extraParams = mapOf("id" to track.remoteSongId!!)
            )
            executeGetString(syncedUrl)?.let { body ->
                val parsed = SubsonicProtocol.parseLyricsResponse(body)
                if (!parsed.isEmpty) return@withContext parsed
            }
            // 2. Classic Subsonic lyrics fallback
            val classicUrl = SubsonicProtocol.buildEndpointUrl(
                server = server,
                endpoint = "getLyrics.view",
                extraParams = mapOf("artist" to track.artist, "title" to track.title)
            )
            executeGetString(classicUrl)?.let { body ->
                val parsed = SubsonicProtocol.parseLyricsResponse(body)
                if (!parsed.isEmpty) return@withContext parsed
            }
        }

        if (!track.sidecarLyricUri.isNullOrBlank()) {
            val reqBuilder = Request.Builder().url(track.sidecarLyricUri!!).get()
            if (server != null && server.type == RemoteServerType.WEBDAV) {
                WebDavProtocol.buildBasicAuthHeader(server.username, server.password)?.let {
                    reqBuilder.header("Authorization", it)
                }
            }
            runCatching {
                AudioCacheHolder.sharedOkHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val rawBytes = resp.body?.bytes() ?: return@use ParsedLyrics()
                        LrcParser.parse(LrcParser.decodeBytes(rawBytes))
                    } else {
                        ParsedLyrics()
                    }
                }
            }.getOrNull()?.let { parsed ->
                if (!parsed.isEmpty) return@withContext parsed
            }
        }

        ParsedLyrics()
    }

    suspend fun fetchNavidromeScanStatus(server: RemoteServerConfig): SubsonicScanStatus? = withContext(Dispatchers.IO) {
        if (!server.enabled || server.type != RemoteServerType.NAVIDROME_SUBSONIC) return@withContext null
        val url = SubsonicProtocol.buildEndpointUrl(server, "getScanStatus.view")
        val body = executeGetString(url) ?: return@withContext null
        SubsonicProtocol.parseScanStatus(body)
    }

    suspend fun fetchNavidromeStarredIds(server: RemoteServerConfig): Set<String>? = withContext(Dispatchers.IO) {
        if (!server.enabled || server.type != RemoteServerType.NAVIDROME_SUBSONIC) return@withContext null
        val url = SubsonicProtocol.buildEndpointUrl(server, "getStarred2.view")
        val body = executeGetString(url) ?: return@withContext null
        SubsonicProtocol.parseStarredSongIds(body)
    }

    suspend fun syncFavoriteToServer(
        track: Track,
        starred: Boolean,
        servers: List<RemoteServerConfig>
    ) = withContext(Dispatchers.IO) {
        if (track.sourceType != TrackSourceType.NAVIDROME_SUBSONIC || track.remoteSongId == null) return@withContext
        val server = servers.firstOrNull { it.id == track.remoteServerId && it.enabled } ?: return@withContext
        val endpoint = if (starred) "star.view" else "unstar.view"
        val url = SubsonicProtocol.buildEndpointUrl(
            server = server,
            endpoint = endpoint,
            extraParams = mapOf("id" to track.remoteSongId!!)
        )
        runCatching { executeGetString(url) }
    }

    private fun isRetryableStaleConnectionError(t: Throwable): Boolean {
        var cur: Throwable? = t
        while (cur != null) {
            if (cur is SocketTimeoutException || cur is UnknownHostException || cur is ConnectException) {
                return false
            }
            if (cur is EOFException || cur is SocketException || cur is ProtocolException || cur is SSLException) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    /**
     * Retries once with a fresh TCP socket (`Connection: close`) when a pooled keep-alive connection
     * was silently dropped by mobile NAT or an intermediate frp tunnel, while failing fast on true
     * offline/DNS/timeout errors.
     */
    private suspend fun <T> executeWithStaleConnRetry(
        buildRequest: (forceNewConnection: Boolean) -> Request,
        handle: (Response) -> T
    ): T {
        return try {
            AudioCacheHolder.sharedOkHttpClient.newCall(buildRequest(false)).execute().use(handle)
        } catch (t: Throwable) {
            if (!isRetryableStaleConnectionError(t)) throw t
            delay(150L)
            AudioCacheHolder.sharedOkHttpClient.newCall(buildRequest(true)).execute().use(handle)
        }
    }

    private suspend fun executeGetStringOrThrow(url: String): String {
        return executeWithStaleConnRetry(
            buildRequest = { forceNew ->
                Request.Builder().url(url).get().apply {
                    if (forceNew) header("Connection", "close")
                }.build()
            }
        ) { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            resp.body.string()
        }
    }

    private suspend fun executeGetString(url: String): String? = runCatching {
        executeGetStringOrThrow(url)
    }.getOrNull()
}
