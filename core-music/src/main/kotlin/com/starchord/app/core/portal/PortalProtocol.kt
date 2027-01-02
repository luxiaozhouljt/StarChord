package com.starchord.app.core.portal

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.remote.LibraryTransport
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class CloudPortalConfig(
    val libraryBaseUrl: String = "",
    val libraryName: String = DEFAULT_LIBRARY_NAME,
    val registrationEnabled: Boolean = false,
    val inviteCodeRequired: Boolean = true
) {
    val hasLibraryEndpoint: Boolean get() = LibraryTransport.isHttps(libraryBaseUrl)

    companion object {
        const val DEFAULT_LIBRARY_NAME = "星弦云曲库"
    }
}

@Serializable
data class AppReleaseInfo(
    val versionCode: Int = 0,
    val versionName: String = "",
    val notes: String = "",
    val downloadUrl: String = "",
    val sha256: String = "",
    val forceUpdate: Boolean = false,
    val publishedAt: String = "",
    val sizeBytes: Long? = null
)

object PortalProtocol {

    const val MAX_APK_BYTES = 64L * 1024 * 1024
    const val BUILTIN_CLOUD_SERVER_ID = "starchord_cloud_default"
    const val UPDATE_CHECK_COOLDOWN_MS = 12L * 60L * 60L * 1000L

    private val usernameRegex = Regex("^[A-Za-z0-9_.-]{3,32}$")
    private val reservedUsernames = setOf(
        "admin", "administrator", "root", "system", "starchord", "navidrome", "support", "null", "undefined"
    )
    private val sha256Regex = Regex("^[0-9a-fA-F]{64}$")
    private val json = Json { ignoreUnknownKeys = true }

    fun normalizePortalBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        return trimmed.takeIf(LibraryTransport::isHttps).orEmpty()
    }

    fun buildEndpoint(portalBaseUrl: String, path: String): String {
        val base = normalizePortalBaseUrl(portalBaseUrl)
        if (base.isEmpty()) return ""
        val cleanPath = if (path.startsWith("/")) path else "/$path"
        return "$base$cleanPath"
    }

    fun parseClientConfig(rawJson: String): CloudPortalConfig? {
        return runCatching {
            val obj = json.parseToJsonElement(rawJson).jsonObject
            val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: true
            if (!ok) return null
            val rawLibUrl = obj["libraryBaseUrl"]?.jsonPrimitive?.content?.trim().orEmpty()
            val normalizedLibUrl = normalizePortalBaseUrl(rawLibUrl)
            val libName = obj["libraryName"]?.jsonPrimitive?.content?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: CloudPortalConfig.DEFAULT_LIBRARY_NAME
            val regEnabled = obj["registrationEnabled"]?.jsonPrimitive?.booleanOrNull ?: false
            val inviteRequired = obj["inviteCodeRequired"]?.jsonPrimitive?.booleanOrNull ?: true
            CloudPortalConfig(
                libraryBaseUrl = normalizedLibUrl,
                libraryName = libName,
                registrationEnabled = regEnabled,
                inviteCodeRequired = inviteRequired
            )
        }.getOrNull()
    }

    fun parseLatestRelease(rawJson: String): AppReleaseInfo? {
        return runCatching {
            val obj = json.parseToJsonElement(rawJson).jsonObject
            if ("ok" in obj && obj["ok"]?.jsonPrimitive?.booleanOrNull != true) return null
            if ("versionCode" !in obj) return null
            // Older manifests may omit the byte count. An explicitly invalid value is never optional.
            obj["sizeBytes"]?.jsonPrimitive?.let {
                if (it.isString || it.longOrNull == null) return null
            }
            val release = json.decodeFromJsonElement(AppReleaseInfo.serializer(), obj)
            if (release.versionCode == 0 && release.downloadUrl.isEmpty() && !release.forceUpdate) return release
            release.copy(
                versionName = release.versionName.trim(),
                notes = release.notes.trim(),
                sha256 = release.sha256.lowercase()
            ).takeIf { isUpdateAvailable(it, currentVersionCode = 0) }
        }.getOrNull()
    }

    fun isUpdateAvailable(release: AppReleaseInfo?, currentVersionCode: Int): Boolean {
        return release != null && release.versionCode > currentVersionCode &&
            release.versionName.isNotBlank() && sha256Regex.matches(release.sha256) &&
            (release.sizeBytes == null || release.sizeBytes in 1..MAX_APK_BYTES) &&
            LibraryTransport.isHttps(release.downloadUrl)
    }

    fun shouldPromptUpdate(
        release: AppReleaseInfo?,
        currentVersionCode: Int,
        skippedVersionCode: Int,
        manualCheck: Boolean,
        dismissedInSessionVersionCode: Int = 0
    ): Boolean {
        if (!isUpdateAvailable(release, currentVersionCode)) return false
        val rel = release!!
        if (manualCheck || rel.forceUpdate) return true
        return rel.versionCode > skippedVersionCode && rel.versionCode > dismissedInSessionVersionCode
    }

    fun shouldRunAutoUpdateCheck(
        enabled: Boolean,
        lastCheckMs: Long,
        nowMs: Long
    ): Boolean {
        if (!enabled) return false
        if (lastCheckMs <= 0L || lastCheckMs > nowMs) return true
        return nowMs - lastCheckMs >= UPDATE_CHECK_COOLDOWN_MS
    }

    fun isSha256Match(expectedHex: String, actualHex: String): Boolean {
        val expected = expectedHex.trim().lowercase()
        if (!sha256Regex.matches(expected)) return false
        return expected == actualHex.trim().lowercase()
    }

    /**
     * Converts Markdown release notes (headings, bold markers, inline code backticks, bullet prefixes)
     * into clean plain text suitable for native AlertDialog display.
     */
    fun formatReleaseNotesForDisplay(rawNotes: String): String {
        if (rawNotes.isBlank()) return ""
        val cleanedLines = rawNotes
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .lineSequence()
            .map { rawLine ->
                var line = rawLine.trimEnd()
                line = line.replace(Regex("^\\s{0,3}#{1,6}\\s+"), "")
                line = when {
                    Regex("^\\s{2,}[-*+]\\s+").containsMatchIn(line) ->
                        line.replaceFirst(Regex("^\\s{2,}[-*+]\\s+"), "  · ")
                    Regex("^[-*+]\\s+").containsMatchIn(line) ->
                        line.replaceFirst(Regex("^[-*+]\\s+"), "• ")
                    else -> line
                }
                line = line
                    .replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")
                    .replace(Regex("__(.+?)__"), "$1")
                    .replace(Regex("`([^`]+)`"), "$1")
                line
            }
            .toList()
        return cleanedLines
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    fun validateRegistrationInput(
        username: String,
        password: String,
        confirmPassword: String,
        inviteCode: String,
        inviteCodeRequired: Boolean
    ): String? {
        val user = username.trim()
        if (user.isEmpty()) return "请输入用户名"
        if (!usernameRegex.matches(user) || user.lowercase() in reservedUsernames) {
            return "用户名须为 3–32 位字母、数字、下划线或连字符"
        }
        if (password.length < 6 || password.length > 64) {
            return "密码长度须在 6–64 位之间"
        }
        if (password != confirmPassword) {
            return "两次输入的密码不一致"
        }
        if (inviteCodeRequired && inviteCode.trim().isEmpty()) {
            return "请输入邀请码"
        }
        return null
    }

    // A different authority requires a fresh sign-in from the account sheet.
    fun applyManagedCloudUrl(
        servers: List<RemoteServerConfig>,
        config: CloudPortalConfig
    ): Pair<List<RemoteServerConfig>, Boolean> {
        val nextUrl = normalizePortalBaseUrl(config.libraryBaseUrl)
        if (nextUrl.isEmpty()) return servers to false
        val target = java.net.URI(nextUrl)
        val updated = servers.map { server ->
            if (!(server.isManagedCloud || server.id == BUILTIN_CLOUD_SERVER_ID) ||
                !LibraryTransport.isHttps(server.baseUrl)
            ) return@map server
            val current = java.net.URI(server.baseUrl)
            if (!current.host.equals(target.host, true) ||
                current.port.orDefaultHttps() != target.port.orDefaultHttps()
            ) return@map server
            server.copy(baseUrl = nextUrl, name = server.name.ifBlank { config.libraryName }, isManagedCloud = true)
        }
        return updated to (updated != servers)
    }

    private fun Int.orDefaultHttps(): Int = if (this == -1) 443 else this
}
