package com.starchord.app.core.remote

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.portal.PortalProtocol
import java.net.URI

object LibraryTransport {
    private fun endpoint(raw: String): URI? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (uri.host.isNullOrBlank() || uri.rawUserInfo != null || uri.rawQuery != null ||
            uri.rawFragment != null || uri.port == 0 || uri.port > 65535 || uri.rawAuthority.endsWith(":")
        ) return null
        return uri
    }

    fun isHttps(raw: String): Boolean = endpoint(raw)?.scheme.equals("https", ignoreCase = true)

    // Avoid DNS lookups and ambiguous short, octal or integer representations of IPv4.
    fun isLocalHttp(raw: String): Boolean {
        val uri = endpoint(raw) ?: return false
        if (!uri.scheme.equals("http", true)) return false
        if (uri.host == "[::1]") return true
        val parts = uri.host.split('.')
        if (parts.size != 4) return false
        val octets = parts.map {
            val value = it.toIntOrNull() ?: return false
            if (value !in 0..255 || value.toString() != it) return false
            value
        }
        return when (octets[0]) {
            10, 127 -> true
            172 -> octets[1] in 16..31
            192 -> octets[1] == 168
            100 -> octets[1] in 64..127
            else -> false
        }
    }

    fun allowed(server: RemoteServerConfig): Boolean {
        if (server.isManagedCloud || server.id == PortalProtocol.BUILTIN_CLOUD_SERVER_ID) {
            return isHttps(server.baseUrl)
        }
        return isHttps(SubsonicProtocol.normalizeBaseUrl(server.baseUrl)) ||
            (server.allowLocalHttp && isLocalHttp(server.baseUrl))
    }
}
