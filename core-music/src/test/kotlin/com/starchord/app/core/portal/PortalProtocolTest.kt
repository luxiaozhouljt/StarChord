package com.starchord.app.core.portal

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.starchord.app.core.remote.LibraryTransport
import com.starchord.app.core.remote.SubsonicProtocol

class PortalProtocolTest {

    @Test fun automaticChecksNeedConsentAndAFullIntervalSinceTheLastCheck() {
        val now = 1_800_000_000_000L
        val interval = 12 * 60 * 60 * 1000L
        assertFalse(PortalProtocol.shouldRunAutoUpdateCheck(false, 0L, now))
        assertFalse(PortalProtocol.shouldRunAutoUpdateCheck(false, now - interval, now))
        assertTrue(PortalProtocol.shouldRunAutoUpdateCheck(true, 0L, now))
        assertFalse(PortalProtocol.shouldRunAutoUpdateCheck(true, now - interval + 1L, now))
        assertTrue(PortalProtocol.shouldRunAutoUpdateCheck(true, now - interval, now))
        assertTrue(PortalProtocol.shouldRunAutoUpdateCheck(true, now + 1L, now))
    }

    @Test
    fun `parses dynamic client config and normalizes library URL`() {
        val raw = """
            {
              "ok": true,
              "libraryBaseUrl": "https://music.lumastar.top/",
              "libraryName": "星弦云曲库",
              "registrationEnabled": true,
              "inviteCodeRequired": true
            }
        """.trimIndent()

        val parsed = PortalProtocol.parseClientConfig(raw)
        assertNotNull(parsed)
        assertEquals("https://music.lumastar.top", parsed!!.libraryBaseUrl)
        assertEquals("星弦云曲库", parsed.libraryName)
        assertTrue(parsed.registrationEnabled)
        assertTrue(parsed.inviteCodeRequired)
    }

    @Test
    fun `parses latest release and evaluates update eligibility with skip and force rules`() {
        val raw = """
            {
              "ok": true,
              "versionCode": 21,
              "versionName": "4.7.1",
              "notes": "修复若干问题",
              "downloadUrl": "https://r2.lumastar.top/StarChord-4.7.1-release.apk",
              "sha256": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
              "forceUpdate": false,
              "publishedAt": "2026-12-26 03:00:00"
            }
        """.trimIndent()

        val release = PortalProtocol.parseLatestRelease(raw)
        assertNotNull(release)
        assertTrue(PortalProtocol.isUpdateAvailable(release, currentVersionCode = 20))
        assertFalse(PortalProtocol.isUpdateAvailable(release, currentVersionCode = 21))

        // Skipped version suppresses automatic prompt, but manual check still prompts
        assertFalse(
            PortalProtocol.shouldPromptUpdate(
                release = release,
                currentVersionCode = 20,
                skippedVersionCode = 21,
                manualCheck = false
            )
        )
        assertTrue(
            PortalProtocol.shouldPromptUpdate(
                release = release,
                currentVersionCode = 20,
                skippedVersionCode = 21,
                manualCheck = true
            )
        )

        // Force update always prompts even if previously skipped
        assertTrue(
            PortalProtocol.shouldPromptUpdate(
                release = release!!.copy(forceUpdate = true),
                currentVersionCode = 20,
                skippedVersionCode = 21,
                manualCheck = false
            )
        )

        // Dismissed in current session suppresses automatic re-prompt for same version,
        // while a newer release or manual check still prompts
        assertFalse(
            PortalProtocol.shouldPromptUpdate(
                release = release,
                currentVersionCode = 20,
                skippedVersionCode = 0,
                manualCheck = false,
                dismissedInSessionVersionCode = 21
            )
        )
        assertTrue(
            PortalProtocol.shouldPromptUpdate(
                release = release.copy(versionCode = 22, versionName = "4.7.2"),
                currentVersionCode = 20,
                skippedVersionCode = 0,
                manualCheck = false,
                dismissedInSessionVersionCode = 21
            )
        )
        assertTrue(
            PortalProtocol.shouldPromptUpdate(
                release = release,
                currentVersionCode = 20,
                skippedVersionCode = 0,
                manualCheck = true,
                dismissedInSessionVersionCode = 21
            )
        )
    }

    @Test
    fun `verifies SHA-256 hex matching case-insensitively and rejects corrupted hex`() {
        val expected = "090195c62bee7bdd0b9c25bc4cbeb6a487d977f8a6be66dc4be85313271a8703"
        assertTrue(PortalProtocol.isSha256Match(expected, expected.uppercase()))
        assertFalse(PortalProtocol.isSha256Match(expected, "deadbeef"))
        assertFalse(PortalProtocol.isSha256Match("not-a-valid-sha256", expected))
        assertFalse(PortalProtocol.isSha256Match("", expected))
        assertFalse(PortalProtocol.isSha256Match("  ", ""))
        assertFalse(PortalProtocol.isSha256Match("a".repeat(63), "a".repeat(63)))
    }

    @Test
    fun `only a structurally valid release may prompt even when forced`() {
        val release = AppReleaseInfo(
            versionCode = 2, versionName = "2", sha256 = "f".repeat(64),
            downloadUrl = "https://cdn.example/app.apk", forceUpdate = true
        )
        assertTrue(PortalProtocol.isUpdateAvailable(release.copy(sizeBytes = PortalProtocol.MAX_APK_BYTES), 1))
        for (invalid in listOf(
            release.copy(sha256 = ""), release.copy(sha256 = "g".repeat(64)),
            release.copy(sizeBytes = 0), release.copy(sizeBytes = PortalProtocol.MAX_APK_BYTES + 1),
            release.copy(downloadUrl = "http://cdn.example/app.apk"),
            release.copy(downloadUrl = "https://user@cdn.example/app.apk"),
            release.copy(downloadUrl = "https://host:70000/app.apk")
        )) {
            assertFalse(PortalProtocol.shouldPromptUpdate(invalid, 1, 0, true))
        }
    }

    @Test
    fun `release parser distinguishes missing optional length from invalid metadata`() {
        val fields = """ "versionCode":2,"versionName":"v2","sha256":"${"A".repeat(64)}","downloadUrl":"https://cdn.example/app.apk" """
        assertNull(PortalProtocol.parseLatestRelease("{}"))
        assertEquals(0, PortalProtocol.parseLatestRelease("""{"ok":true,"versionCode":0}""")?.versionCode)
        assertEquals("a".repeat(64), PortalProtocol.parseLatestRelease("{$fields}")?.sha256)
        assertEquals(32L, PortalProtocol.parseLatestRelease("""{$fields,"sizeBytes":32}""")?.sizeBytes)
        for (invalid in listOf("-1", "0", "67108865", "null", "true", "1.2", "\"1\"")) {
            assertNull(PortalProtocol.parseLatestRelease("""{$fields,"sizeBytes":$invalid}"""))
        }
        assertNull(PortalProtocol.parseLatestRelease("""{$fields,"ok":false}"""))
        assertNull(PortalProtocol.parseLatestRelease("""{"versionCode":9,"forceUpdate":true}"""))
    }

    @Test
    fun `validates self-registration fields accurately`() {
        assertNull(
            PortalProtocol.validateRegistrationInput(
                username = "alice_01",
                password = "secret123",
                confirmPassword = "secret123",
                inviteCode = "STAR2026",
                inviteCodeRequired = true
            )
        )
        assertNotNull(
            PortalProtocol.validateRegistrationInput(
                username = "admin",
                password = "secret123",
                confirmPassword = "secret123",
                inviteCode = "STAR2026",
                inviteCodeRequired = true
            )
        )
        assertNotNull(
            PortalProtocol.validateRegistrationInput(
                username = "alice",
                password = "123",
                confirmPassword = "123",
                inviteCode = "STAR2026",
                inviteCodeRequired = true
            )
        )
        assertNotNull(
            PortalProtocol.validateRegistrationInput(
                username = "alice",
                password = "secret123",
                confirmPassword = "different",
                inviteCode = "STAR2026",
                inviteCodeRequired = true
            )
        )
        assertNotNull(
            PortalProtocol.validateRegistrationInput(
                username = "alice",
                password = "secret123",
                confirmPassword = "secret123",
                inviteCode = "",
                inviteCodeRequired = true
            )
        )
    }

    @Test
    fun `only migrates same origin for managed servers`() {
        val managed = RemoteServerConfig(
            id = PortalProtocol.BUILTIN_CLOUD_SERVER_ID,
            name = "星弦云曲库",
            type = RemoteServerType.NAVIDROME_SUBSONIC,
            baseUrl = "https://hk.lumastar.top:443/old",
            username = "alice",
            password = "pw",
            isManagedCloud = true
        )
        val custom = RemoteServerConfig(
            id = "srv_custom",
            name = "NAS",
            type = RemoteServerType.WEBDAV,
            baseUrl = "https://nas.local",
            username = "bob",
            password = "pw2",
            isManagedCloud = false
        )

        val (updated, changed) = PortalProtocol.applyManagedCloudUrl(
            servers = listOf(managed, custom),
            config = CloudPortalConfig(
                libraryBaseUrl = "https://hk.lumastar.top",
                libraryName = "星弦云曲库"
            )
        )
        for (target in listOf("https://other.example", "https://hk.lumastar.top:444", "http://hk.lumastar.top", "host")) {
            val result = PortalProtocol.applyManagedCloudUrl(listOf(managed), CloudPortalConfig(libraryBaseUrl = target))
            assertEquals(listOf(managed) to false, result)
        }
        assertTrue(changed)
        assertEquals("https://hk.lumastar.top", updated[0].baseUrl)
        assertEquals("alice", updated[0].username)
        assertEquals("pw", updated[0].password)
        assertEquals("https://nas.local", updated[1].baseUrl)

        val (_, secondChanged) = PortalProtocol.applyManagedCloudUrl(
            servers = updated,
            config = CloudPortalConfig(libraryBaseUrl = "https://hk.lumastar.top")
        )
        assertFalse(secondChanged)
    }

    @Test
    fun `formats Markdown release notes into clean readable plain text`() {
        val md = """
            ### 核心改进
            - **内置云曲库**：通过 `/api/client-config` 自动同步
              - 修复 `·  ·` 尾点问题
            - *普通项目*保持可读
        """.trimIndent()

        val formatted = PortalProtocol.formatReleaseNotesForDisplay(md)
        assertFalse(formatted.contains("###"))
        assertFalse(formatted.contains("**"))
        assertFalse(formatted.contains("`"))
        assertEquals(
            "核心改进\n• 内置云曲库：通过 /api/client-config 自动同步\n  · 修复 ·  · 尾点问题\n• *普通项目*保持可读",
            formatted
        )
    }

    @Test
    fun localHttpRequiresConsent() {
        val srv = RemoteServerConfig("custom", "test", RemoteServerType.WEBDAV, "http://192.168.1.1/dav")
        assertFalse(LibraryTransport.allowed(srv))
        assertTrue(LibraryTransport.allowed(srv.copy(allowLocalHttp = true)))
        assertFalse(LibraryTransport.allowed(srv.copy(allowLocalHttp = true, isManagedCloud = true)))
        assertTrue(LibraryTransport.isLocalHttp("http://100.64.0.8:4533"))
        assertEquals("https://host", SubsonicProtocol.normalizeBaseUrl("host"))
        for (url in listOf("http://example.org", "http://172.32.1.1", "http://10.0.0.1@example.com", "http://010.0.0.1")) {
            assertFalse(LibraryTransport.isLocalHttp(url))
        }
    }

    @Test
    fun invalidPortalTargetsAreRejected() {
        for (url in listOf("http://example.org", "https://user@example.org", "https://host:65536", "host")) {
            assertEquals("", PortalProtocol.buildEndpoint(url, "/api/register"))
            assertFalse(PortalProtocol.parseClientConfig("""{"libraryBaseUrl":"$url"}""")!!.hasLibraryEndpoint)
        }
    }
}
