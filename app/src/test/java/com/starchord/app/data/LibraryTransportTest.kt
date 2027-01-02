package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.remote.LibraryTransport
import com.starchord.app.core.remote.SubsonicProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class LibraryTransportTest {
    private val local = RemoteServerConfig(
        "nas", "NAS", RemoteServerType.WEBDAV, "http://192.168.1.2:4533/dav", allowLocalHttp = true
    )

    @After fun clearRegistry() = RemoteAuthRegistry.updateServers(emptyList())

    @Test fun ipAndPortUseHttpsByDefaultAndDoNotChangeExistingTransportRules() {
        for (kind in RemoteServerType.entries) {
            val nas = local.copy(type = kind)
            val public = "203.0.113.8:8443"
            assertEquals("https://$public", SubsonicProtocol.normalizeBaseUrl(public))
            assertTrue(LibraryTransport.allowed(nas.copy(baseUrl = public)))
            assertFalse(LibraryTransport.allowed(nas.copy(baseUrl = "http://$public")))
            for (host in listOf("10.1.2.3", "192.168.1.8", "172.31.0.1", "100.64.5.6")) {
                val ip = nas.copy(baseUrl = "http://$host:14533")
                assertTrue(LibraryTransport.allowed(ip))
                assertFalse(LibraryTransport.allowed(ip.copy(allowLocalHttp = false)))
                assertFalse(LibraryTransport.allowed(ip.copy(isManagedCloud = true)))
            }
            for (bad in listOf("https://203.0.113.8:65536", "http://192.168.1.5:0", "http://192.168.1.5:",
                "http://user:secret@192.168.1.5", "https://example.org/?token=private", "http://172.32.0.1")) {
                assertFalse(bad, LibraryTransport.allowed(nas.copy(baseUrl = bad)))
            }
        }
    }

    @Test fun cachedUrlsRequireTheExactApprovedServerAndPath() {
        RemoteAuthRegistry.updateServers(listOf(local))
        RemoteAuthRegistry.requireAllowedTransport("${local.baseUrl}/cover.jpg".toHttpUrl())
        for (url in listOf("http://192.168.1.2:4534/dav", "http://192.168.1.2:4533/dav2",
            "http://192.168.1.3:4533/dav", "http://example.org/dav")) {
            assertThrows(IOException::class.java) { RemoteAuthRegistry.requireAllowedTransport(url.toHttpUrl()) }
        }
    }

    @Test fun revocationAndManagedConfigBlockOldHttpRequests() {
        val cached = "${local.baseUrl}/song.mp3".toHttpUrl()
        for (server in listOf(local.copy(enabled = false), local.copy(allowLocalHttp = false),
            local.copy(isManagedCloud = true))) {
            RemoteAuthRegistry.updateServers(listOf(local))
            RemoteAuthRegistry.requireAllowedTransport(cached)
            RemoteAuthRegistry.updateServers(listOf(server))
            assertThrows(IOException::class.java) { RemoteAuthRegistry.requireAllowedTransport(cached) }
        }
        RemoteAuthRegistry.requireAllowedTransport("https://example.org/cover.jpg".toHttpUrl())
    }
}
