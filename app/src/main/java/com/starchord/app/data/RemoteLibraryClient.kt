package com.starchord.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.starchord.app.core.lyrics.LrcParser
import com.starchord.app.core.model.ParsedLyrics
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.remote.SubsonicProtocol
import com.starchord.app.core.remote.LibraryTransport
import com.starchord.app.core.remote.SubsonicScanStatus
import com.starchord.app.core.remote.WebDavListingLimitExceeded
import com.starchord.app.core.remote.WebDavProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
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
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

internal fun Response.retryableGateway() = code == 502 && headers("Retry-After").all { it == "0" }

data class ServerConnectionTestResult(
    val ok: Boolean,
    val latencyMs: Long,
    val summary: String,
    val detail: String
) {
    // In-memory only. Never restore an "online" badge after a process restart.
    internal val checkedAtNanos = System.nanoTime()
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

    private suspend fun <T> propfind(session: WebDavSession, url: String, depth: String = "1", handle: (Response) -> T): T {
        if (!session.allows(url)) throw IOException("WebDAV 目录未获授权")
        val request = Request.Builder().url(url)
            .method("PROPFIND", propfindBodyXml.toRequestBody(propfindMediaType))
            .header("Depth", depth).build()
        return executeRead(session.client, request, handle)
    }

    private fun httpFailure(code: Int, ms: Long, fallback: String) = when (code) {
        in 300..399 -> ServerConnectionTestResult(false, ms, "地址发生跳转（HTTP $code）",
            "请核对服务器地址，直接填写最终的 HTTPS 地址")
        404 -> ServerConnectionTestResult(false, ms, "找不到曲库路径（HTTP 404）",
            "请核对服务器地址与曲库根路径（HTTP 404）")
        502 -> ServerConnectionTestResult(false, ms, "曲库网关不可用（HTTP 502）",
            "网关无法连接曲库（HTTP 502）。请稍后重试，若持续失败请联系管理员检查曲库和转发服务。")
        else -> ServerConnectionTestResult(false, ms,
            if (code == 530) "公网入口不可用" else "HTTP $code", "$fallback（HTTP $code）")
    }

    suspend fun testConnection(
        server: RemoteServerConfig,
        editorProbe: Boolean = false,
        lightweight: Boolean = false
    ): ServerConnectionTestResult = withContext(Dispatchers.IO) {
        if (!LibraryTransport.allowed(server)) {
            return@withContext ServerConnectionTestResult(false, 0, "地址待确认", "请使用 HTTPS 或在设置中确认内网 HTTP")
        }
        val context = currentCoroutineContext()
        val start = System.nanoTime()
        fun elapsedMs() = ((System.nanoTime() - start) / 1_000_000).coerceAtLeast(1L)
        try {
            when (server.type) {
                RemoteServerType.NAVIDROME_SUBSONIC -> {
                    val url = SubsonicProtocol.buildEndpointUrl(server, "ping.view")
                    executeRead(RemoteAuthRegistry.probeClient, Request.Builder().url(url).build()) { resp ->
                        val latency = elapsedMs()
                        if (resp.code != 200) return@executeRead httpFailure(resp.code, latency, "服务器响应异常，请核对地址与端口")
                        val ping = SubsonicProtocol.parsePing(resp.body.readBoundedString(64 * 1024))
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
                        } else when (ping.errorCode) {
                            null -> ServerConnectionTestResult(false, latency, "请检查曲库地址",
                                "未收到有效的 Subsonic 响应，请核对服务器地址、端口和根路径")
                            40 -> ServerConnectionTestResult(false, latency, "鉴权失败", "请核对曲库账号和密码")
                            else -> ServerConnectionTestResult(false, latency, "曲库拒绝连接",
                                "曲库错误码 ${ping.errorCode}，请核对账户权限和协议支持")
                        }
                    }
                }

                RemoteServerType.WEBDAV -> {
                    val session = if (editorProbe) {
                        WebDavSession(server, editorProbe = true)
                    } else {
                        RemoteAuthRegistry.requireSession(server)
                    }
                    propfind(session, session.rootUrl, depth = if (lightweight) "0" else "1") { resp ->
                        val latency = elapsedMs()
                        when (resp.code) {
                            200, 207 -> {
                                val listing = WebDavProtocol.requireListing(
                                    resp.body.readBoundedString(MAX_CATALOG_PAGE_BYTES), resp.request.url.toString(), server
                                ) { context.ensureActive() }
                                ServerConnectionTestResult(
                                    ok = true,
                                    latencyMs = latency,
                                    summary = "在线 · ${latency}ms",
                                    detail = if (lightweight) "WebDAV 根目录可访问" else "WebDAV 已连通：根目录发现 ${listing.subdirectories.size} 个子目录与 ${listing.tracks.size} 首音频"
                                )
                            }
                            401, 403 -> ServerConnectionTestResult(
                                ok = false,
                                latencyMs = latency,
                                summary = "认证失败",
                                detail = "WebDAV 账号或密码无效（HTTP ${resp.code}）"
                            )
                            else -> httpFailure(resp.code, latency, "目标路径无法响应 WebDAV PROPFIND")
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Exception) {
            val message = when (t) {
                is InputLimitExceeded -> "服务器响应超过大小上限"
                is WebDavListingLimitExceeded -> "WebDAV 目录条目或层级超限"
                is SSLPeerUnverifiedException, is SSLHandshakeException -> "HTTPS 验证失败，请核对证书与访问地址"
                is UnknownHostException -> "无法解析服务器地址，请检查域名和网络"
                is ConnectException -> "无法连接，请检查服务是否启动及端口是否可达"
                is SocketTimeoutException -> "连接超时，请检查网络和端口"
                is SSLException -> "安全连接失败，请核对 HTTPS 端口"
                is IllegalArgumentException -> "服务器响应无效，请核对地址与目录"
                else -> "无法连接，请检查网络和服务器地址"
            }
            ServerConnectionTestResult(false, elapsedMs(), message, message)
        }
    }

    internal suspend fun syncServerTracks(
        server: RemoteServerConfig,
        expectedTrackCount: Int? = null
    ): CatalogResult = withContext(Dispatchers.IO) {
        if (!server.enabled || !LibraryTransport.allowed(server)) {
            return@withContext CatalogResult.Failed("曲库已停用或需要重新确认地址")
        }
        when (server.type) {
            RemoteServerType.NAVIDROME_SUBSONIC ->
                NavidromeScan.scan(server, expectedTrackCount) { executeGetStringOrThrow(it) }
            RemoteServerType.WEBDAV -> {
                val session = RemoteAuthRegistry.sessionFor(server.id)?.takeIf { it.matches(server) }
                    ?: return@withContext CatalogResult.Failed("WebDAV 连接已变更，请重新连接")
                val context = currentCoroutineContext()
                val result = WebDavScan.scan(session.rootUrl) { directory ->
                    propfind(session, directory) { response ->
                        if (response.code !in setOf(200, 207)) throw CatalogHttpException(response.code)
                        // Relative hrefs refer to the final directory after an authorized redirect.
                        WebDavProtocol.requireListing(
                            response.body.readBoundedString(MAX_CATALOG_PAGE_BYTES), response.request.url.toString(), server
                        ) { context.ensureActive() }
                    }
                }
                if (session.isCurrent()) result else CatalogResult.Failed("WebDAV 连接已变更，请重新同步")
            }
        }
    }

    suspend fun fetchRemoteLyrics(
        track: Track,
        servers: List<RemoteServerConfig>
    ): ParsedLyrics = withContext(Dispatchers.IO) {
        if (!AccountIsolation.isAvailable(track, servers)) return@withContext ParsedLyrics()
        val server = servers.firstOrNull { it.id == track.remoteServerId }
        if (server != null && (!server.enabled || !LibraryTransport.allowed(server))) return@withContext ParsedLyrics()

        val sources = mutableListOf<suspend () -> ParsedLyrics>()
        if (track.sourceType == TrackSourceType.NAVIDROME_SUBSONIC && server?.type == RemoteServerType.NAVIDROME_SUBSONIC && track.remoteSongId != null) {
            fun endpoint(method: String, params: Map<String, String>) {
                sources.add {
                    val url = SubsonicProtocol.buildEndpointUrl(server, endpoint = method, extraParams = params)
                    SubsonicProtocol.parseLyricsOrThrow(executeGetStringOrThrow(url, MAX_LYRICS_BYTES))
                }
            }
            endpoint("getLyricsBySongId.view", mapOf("id" to track.remoteSongId!!))
            endpoint("getLyrics.view", mapOf("artist" to track.artist, "title" to track.title))
        }
        track.sidecarLyricUri?.takeIf { it.isNotBlank() }?.let { url ->
            val client = if (track.sourceType == TrackSourceType.WEBDAV) {
                val session = RemoteAuthRegistry.sessionFor(track.remoteServerId)
                if (server == null || session == null || !session.matches(server) || !session.allows(url)) {
                    return@withContext ParsedLyrics()
                }
                session.client
            } else RemoteAuthRegistry.publicClient
            sources.add {
                val request = Request.Builder().url(url).get().build()
                executeLibraryCall(client.newCall(request)) { resp ->
                    if (resp.code == 404) return@executeLibraryCall ParsedLyrics()
                    if (!resp.isSuccessful) throw CatalogHttpException(resp.code)
                    LrcParser.parse(LrcParser.decodeBytes(resp.body.readLyricBytes()))
                }
            }
        }
        resolveRemoteLyrics(sources)
    }

    suspend fun fetchNavidromeScanStatus(server: RemoteServerConfig): SubsonicScanStatus? = withContext(Dispatchers.IO) {
        if (!server.enabled || server.type != RemoteServerType.NAVIDROME_SUBSONIC) return@withContext null
        val url = SubsonicProtocol.buildEndpointUrl(server, "getScanStatus.view")
        val body = executeGetString(url, 64 * 1024).getOrElse {
            // A gateway outage is not an unsupported endpoint. Do not start or commit a fallback scan.
            if (it is CatalogHttpException && it.code == 502) throw it
            return@withContext null
        }
        SubsonicProtocol.parseScanStatus(body)
    }

    suspend fun fetchNavidromeStarredIds(server: RemoteServerConfig): Set<String>? = withContext(Dispatchers.IO) {
        if (!server.enabled || server.type != RemoteServerType.NAVIDROME_SUBSONIC) return@withContext null
        val url = SubsonicProtocol.buildEndpointUrl(server, "getStarred2.view")
        val body = executeGetString(url).getOrNull() ?: return@withContext null
        SubsonicProtocol.parseStarredSongIds(body)
    }

    internal suspend fun syncFavoriteToServer(
        server: RemoteServerConfig, songId: String, starred: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        if (songId.isBlank() || server.type != RemoteServerType.NAVIDROME_SUBSONIC ||
            !server.enabled || !LibraryTransport.allowed(server)
        ) return@withContext false
        val endpoint = if (starred) "star.view" else "unstar.view"
        val url = SubsonicProtocol.buildEndpointUrl(server, endpoint, mapOf("id" to songId))
        val body = executeGetString(url, 64 * 1024, readOnly = false).getOrNull() ?: return@withContext false
        SubsonicProtocol.confirmsMutation(body)
    }

    private class GatewayUnavailable : IOException()

    private fun retryableReadFailure(error: IOException) = generateSequence<Throwable>(error) { it.cause }
        .firstNotNullOfOrNull {
            when (it) {
                is ConnectException, is SocketTimeoutException, is UnknownHostException,
                is SSLHandshakeException, is SSLPeerUnverifiedException -> false
                is GatewayUnavailable, is SocketException, is EOFException, is ProtocolException, is SSLException -> true
                else -> null
            }
        } == true

    // Only replay reads. Share one retry budget between a dropped socket and a gateway failure.
    internal suspend fun <T> executeRead(
        client: OkHttpClient,
        request: Request,
        handle: (Response) -> T
    ): T {
        try {
            return executeLibraryCall(client.newCall(request)) {
                if (it.retryableGateway()) throw GatewayUnavailable()
                handle(it)
            }
        } catch (error: IOException) {
            if (!retryableReadFailure(error)) throw error
            delay(150L)
            val retry = if (error is GatewayUnavailable) request else request.newBuilder().header("Connection", "close").build()
            return executeLibraryCall(client.newCall(retry), handle)
        }
    }

    // A canceled account must not leave the old page request running or schedule another page.
    internal suspend fun <T> executeLibraryCall(call: Call, handle: (Response) -> T): T {
        currentCoroutineContext().ensureActive()
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWith(Result.failure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    if (!continuation.isActive) response.close()
                    else continuation.resumeWith(runCatching { response.use(handle) })
                }
            })
        }
    }

    private suspend fun executeGetStringOrThrow(url: String, limit: Int = MAX_CATALOG_PAGE_BYTES, readOnly: Boolean = true): String {
        val request = Request.Builder().url(url).build()
        val client = RemoteAuthRegistry.publicClient
        fun body(resp: Response): String {
            if (resp.code == 404 || resp.code == 405 || resp.code == 501) throw UnsupportedCatalogMethod()
            if (resp.code != 200) throw CatalogHttpException(resp.code)
            return resp.body.readBoundedString(limit)
        }
        return if (readOnly) executeRead(client, request, ::body) else executeLibraryCall(client.newCall(request), ::body)
    }

    private suspend fun executeGetString(
        url: String, limit: Int = MAX_CATALOG_PAGE_BYTES, readOnly: Boolean = true
    ): Result<String> = try {
        Result.success(executeGetStringOrThrow(url, limit, readOnly))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }
}
