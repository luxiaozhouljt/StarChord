package com.starchord.app.viewmodel

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.data.ServerConnectionTestResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerCheckTest {
    private val server = RemoteServerConfig("one", "Fixture", RemoteServerType.NAVIDROME_SUBSONIC, "https://library.invalid")
    private val ok = ServerConnectionTestResult(true, 32, "在线", "")
    private val failure = ServerConnectionTestResult(false, 0, "不可用", "")

    @Test fun reenterUsesFreshResultAndRetriesFailuresSooner() {
        assertTrue(shouldCheckServer(server, null, false, false))
        assertFalse(shouldCheckServer(server, ok, false, false, ok.checkedAtNanos + 59_999_999_999L))
        assertTrue(shouldCheckServer(server, ok, false, false, ok.checkedAtNanos + 60_000_000_000L))
        assertFalse(shouldCheckServer(server, failure, false, false, failure.checkedAtNanos + 14_999_999_999L))
        assertTrue(shouldCheckServer(server, failure, false, false, failure.checkedAtNanos + 15_000_000_000L))
    }

    @Test fun manualCheckBypassesTtlButNeverDuplicatesInFlightWork() {
        assertTrue(shouldCheckServer(server, ok, false, true))
        assertFalse(shouldCheckServer(server, null, true, true))
        assertFalse(shouldCheckServer(server, failure, true, false))
    }

    @Test fun disabledAndUnapprovedServersNeverReceiveProbes() {
        val lan = server.copy(baseUrl = "http://192.168.1.10:4533")
        for (manual in listOf(true, false)) {
            assertFalse(shouldCheckServer(server.copy(enabled = false), null, false, manual))
            assertFalse(shouldCheckServer(lan, null, false, manual))
            assertFalse(shouldCheckServer(lan.copy(baseUrl = "http://203.0.113.5:4533", allowLocalHttp = true), null, false, manual))
            assertFalse(shouldCheckServer(lan.copy(isManagedCloud = true, allowLocalHttp = true), null, false, manual))
            assertTrue(shouldCheckServer(lan.copy(allowLocalHttp = true), null, false, manual))
        }
    }
}
