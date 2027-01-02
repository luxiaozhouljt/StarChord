package com.starchord.app.core.remote

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import java.net.URI
import java.net.URISyntaxException

/** A single WebDAV origin and directory tree. Holds no account credentials. */
class WebDavScope(server: RemoteServerConfig) {
    val rootUrl: String
    private val root: URI
    private val rootPath: String

    init {
        require(server.type == RemoteServerType.WEBDAV && LibraryTransport.allowed(server)) {
            "请确认 WebDAV 地址和连接方式"
        }
        rootUrl = WebDavProtocol.buildDirectoryUrl(server)
        root = requireNotNull(parse(rootUrl)) { "请检查 WebDAV 根目录" }
        rootPath = root.path.trimEnd('/')
    }

    fun contains(url: String): Boolean = checkedUri(url) != null

    fun resolve(baseUrl: String, reference: String): String? {
        val base = checkedUri(baseUrl) ?: return null
        return resolve(base, reference)?.toASCIIString()
    }

    internal fun checkedUri(url: String): URI? = parse(url)?.takeIf(::inScope)

    internal fun resolve(base: URI, reference: String): URI? {
        if (reference.isBlank()) return null
        val escaped = reference.replace(" ", "%20")
        // URI.resolve("?…") drops the filename on the JVM. A query-only redirect keeps the same file.
        if (escaped.startsWith('?')) return checkedUri(base.toString().substringBefore('?') + escaped)
        // Validate before resolve() can collapse ambiguous directory segments.
        val ref = parse(escaped) ?: return null
        return base.resolve(ref).takeIf(::inScope)
    }

    private fun inScope(uri: URI): Boolean {
        if (!root.scheme.equals(uri.scheme, true) || !root.host.equals(uri.host, true) ||
            root.effectivePort() != uri.effectivePort()
        ) return false
        val path = uri.path
        return path == rootPath || path.startsWith("$rootPath/")
    }

    private fun URI.effectivePort() = when {
        port != -1 -> port
        scheme.equals("https", true) -> 443
        else -> 80
    }

    private fun parse(value: String): URI? {
        val uri = try {
            URI(value)
        } catch (_: URISyntaxException) {
            return null
        }
        if (uri.isOpaque || uri.rawUserInfo != null || uri.rawFragment != null ||
            uri.rawAuthority?.endsWith(':') == true || value.startsWith("///")
        ) return null
        // URI.path decodes UTF-8 once without interpreting literal '+' as a space.
        val path = uri.path
        val segments = if (uri.rawPath.startsWith("./")) path.drop(2) else path
        if (uri.rawPath.contains("%2f", ignoreCase = true) || '\\' in path || "//" in path ||
            path.any { it.isISOControl() || it == '\uFFFD' } || encodedEscape.containsMatchIn(path) ||
            segments.split('/').any { it.substringBefore(';') in dotSegments }
        ) return null
        return uri
    }

    private companion object {
        val dotSegments = setOf(".", "..")
        val encodedEscape = Regex("%[0-9a-fA-F]{2}")
    }
}
