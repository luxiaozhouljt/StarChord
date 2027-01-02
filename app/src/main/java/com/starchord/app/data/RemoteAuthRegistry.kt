package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.remote.LibraryTransport
import com.starchord.app.core.remote.SubsonicProtocol
import com.starchord.app.core.remote.WebDavProtocol
import com.starchord.app.core.remote.WebDavScope
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Publish the transport grants and account sessions atomically. Never infer an account from a URL. */
internal object RemoteAuthRegistry {
    private class Snapshot(
        val sessions: Map<String, WebDavSession> = emptyMap(),
        val navidrome: Map<String, SubsonicSession> = emptyMap(),
        val localSubsonic: List<HttpUrl> = emptyList()
    )

    @Volatile private var snapshot = Snapshot()

    // Clients share the same transport. DAV authentication is installed per account.
    private val transport by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(5, 45, TimeUnit.SECONDS))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .followRedirects(false)
            .build()
    }

    val publicClient by lazy {
        transport.newBuilder()
            .followRedirects(true)
            .addInterceptor { chain ->
                requireAllowedTransport(chain.request().url)
                chain.proceed(chain.request().newBuilder().removeHeader("Authorization").build())
            }
            .addNetworkInterceptor { chain ->
                requireAllowedTransport(chain.request().url)
                chain.proceed(chain.request())
            }
            .build()
    }

    // The editor may test a new local address after explicit approval, before saving it.
    val probeClient: OkHttpClient get() = transport

    fun requireAllowedTransport(url: HttpUrl) {
        if (url.isHttps) return
        val current = snapshot
        val allowed = current.localSubsonic.any { base ->
            val root = base.encodedPath.trimEnd('/')
            base.host == url.host && base.port == url.port &&
                (url.encodedPath == root || url.encodedPath.startsWith("$root/"))
        } || current.sessions.values.any { it.allows(url.toString()) }
        if (!allowed) throw IOException("此地址未获准使用内网 HTTP，请在远程曲库设置中确认")
    }

    @Synchronized
    fun updateServers(servers: List<RemoteServerConfig>) {
        val sessions = mutableMapOf<String, WebDavSession>()
        val local = mutableListOf<HttpUrl>()
        val navidrome = mutableMapOf<String, SubsonicSession>()
        for ((id, configs) in servers.groupBy { it.id }) {
            val server = configs.singleOrNull() ?: continue
            if (id.isBlank() || !server.enabled || !LibraryTransport.allowed(server)) continue
            if (server.type == RemoteServerType.WEBDAV) {
                val existing = snapshot.sessions[id]
                sessions[id] = if (existing != null && existing.matches(server)) existing else try {
                    WebDavSession(server)
                } catch (_: IllegalArgumentException) {
                    // A malformed saved root must not disable other libraries or grant fallback access.
                    continue
                }
            } else {
                navidrome[id] = snapshot.navidrome[id]?.takeIf { it.matches(server) } ?: SubsonicSession(server)
                if (server.allowLocalHttp && LibraryTransport.isLocalHttp(server.baseUrl)) {
                    server.baseUrl.toHttpUrlOrNull()?.let(local::add)
                }
            }
        }
        snapshot = Snapshot(sessions, navidrome, local)
    }

    fun subsonicFor(serverId: String?): SubsonicSession? = serverId?.let { snapshot.navidrome[it] }

    fun subsonicByKey(key: String): SubsonicSession? = snapshot.navidrome.values.firstOrNull { it.key == key }

    fun subsonicByArtworkKey(key: String): SubsonicSession? =
        snapshot.navidrome.values.firstOrNull { it.artworkKey == key }

    fun sessionFor(serverId: String?): WebDavSession? = serverId?.let { snapshot.sessions[it] }

    fun sessionByKey(key: String): WebDavSession? = snapshot.sessions.values.firstOrNull { it.key == key }

    fun sessionByArtworkKey(artworkKey: String): WebDavSession? =
        snapshot.sessions.values.firstOrNull { it.artworkKey == artworkKey }

    fun requireSession(server: RemoteServerConfig): WebDavSession =
        sessionFor(server.id)?.takeIf { it.matches(server) }
            ?: throw IOException("WebDAV 账户或目录已变更，请重新连接")
}

/** Handles are deliberately distinct for artwork and audio, and expire on logout or relocation. */
internal abstract class LibrarySession(protected val server: RemoteServerConfig) {
    val serverId get() = server.id
    val key: String = UUID.randomUUID().toString()
    val artworkKey: String = UUID.randomUUID().toString()
    abstract val rootUrl: String
    abstract val client: OkHttpClient
    open val playbackClient: OkHttpClient get() = client
    abstract fun isCurrent(): Boolean

    // Stable across process restarts for offline artwork only. Never grants network access.
    val artworkCacheScope by lazy {
        val identity = listOf(server.id, rootUrl, server.username).joinToString("") { "${it.length}:$it" }
        MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).toHexString()
    }

    fun matches(candidate: RemoteServerConfig): Boolean =
        candidate.id == server.id && candidate.type == server.type && candidate.enabled &&
            candidate.baseUrl == server.baseUrl && candidate.rootPath == server.rootPath &&
            candidate.username == server.username && candidate.password == server.password &&
            candidate.allowLocalHttp == server.allowLocalHttp && candidate.isManagedCloud == server.isManagedCloud
}

internal class SubsonicSession(server: RemoteServerConfig) : LibrarySession(server) {
    override val rootUrl = SubsonicProtocol.normalizeBaseUrl(server.baseUrl)
    private val base = rootUrl.toHttpUrlOrNull()

    override fun isCurrent(): Boolean = RemoteAuthRegistry.subsonicFor(server.id) === this

    // Never reuse an embedded token for an old origin, user or song. Construct covers
    // for the current endpoint from the non-secret cover ID, including after relocation.
    fun artworkUrl(id: String, size: Int): String =
        SubsonicProtocol.buildCoverArtUrl(server, id, size)

    fun allowsStream(url: String, cacheKey: String): Boolean {
        if (!isCurrent()) return false
        val target = url.toHttpUrlOrNull() ?: return false
        val origin = base ?: return false
        if (target.scheme != origin.scheme || target.host != origin.host || target.port != origin.port ||
            target.encodedPath != origin.encodedPath.trimEnd('/') + "/rest/stream.view" ||
            target.queryParameter("u") != server.username
        ) return false
        val id = target.queryParameter("id")?.takeIf { it.isNotBlank() } ?: return false
        val stableKey = SubsonicProtocol.stableKeyForNavidromeSong(server.id, id)
        return cacheKey == stableKey || cacheKey.startsWith("$stableKey:")
    }

    private fun checkAccount(chain: Interceptor.Chain): Response {
        if (!isCurrent()) throw IOException("曲库账号已变更")
        return chain.proceed(chain.request())
    }

    // Media3 schedules playback retries. Check both before connecting and on every network attempt.
    override val playbackClient: OkHttpClient by lazy {
        RemoteAuthRegistry.publicClient.newBuilder()
            .addInterceptor(::checkAccount)
            .addNetworkInterceptor(::checkAccount)
            .build()
    }

    override val client: OkHttpClient by lazy {
        playbackClient.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            val response = chain.proceed(request)
            if (request.method != "GET" || !request.url.encodedPath.endsWith("/rest/stream.view") ||
                !response.retryableGateway() || chain.call().isCanceled()
            ) return@addInterceptor response
            response.close()
            chain.proceed(request)
        }.build()
    }
}

/** An in-memory handle binds a queued request to the exact account and root that created it. */
internal class WebDavSession(
    server: RemoteServerConfig,
    private val editorProbe: Boolean = false
) : LibrarySession(server) {
    private val scope = WebDavScope(server)
    override val rootUrl: String get() = scope.rootUrl
    override fun isCurrent(): Boolean = editorProbe || RemoteAuthRegistry.sessionFor(server.id) === this

    fun allows(url: String): Boolean =
        isCurrent() && scope.contains(url)

    override val client: OkHttpClient by lazy {
        val header = WebDavProtocol.buildBasicAuthHeader(server.username, server.password)
        RemoteAuthRegistry.probeClient.newBuilder()
            .addInterceptor(::followWithinRoot)
            .addNetworkInterceptor { chain ->
                // Recheck after DNS/connect and for each retry, immediately before writing the request.
                val original = chain.request()
                if (!allows(original.url.toString())) throw denied()
                val builder = original.newBuilder().removeHeader("Authorization")
                if (header != null) builder.header("Authorization", header)
                chain.proceed(builder.build())
            }
            .build()
    }

    // Follow redirects explicitly so a PROPFIND keeps its method and body, and validation precedes I/O.
    private fun followWithinRoot(chain: Interceptor.Chain): Response {
        var request = chain.request()
        repeat(6) {
            val url = request.url.toString()
            if (!allows(url)) throw denied()
            val response = chain.proceed(request)
            when (response.code) {
                301, 302, 307, 308 -> Unit
                303 -> if (request.method != "GET" && request.method != "HEAD") return response
                else -> return response
            }
            val location = response.header("Location") ?: return response
            response.close()
            val next = scope.resolve(url, location)?.toHttpUrlOrNull() ?: throw denied()
            request = request.newBuilder().url(next).build()
        }
        throw IOException("WebDAV 跳转次数过多")
    }

    private fun denied() = IOException("WebDAV 请求超出已授权的目录或账户已变更")
}
