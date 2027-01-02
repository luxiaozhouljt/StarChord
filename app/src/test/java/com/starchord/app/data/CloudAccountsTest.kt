package com.starchord.app.data

import org.junit.Assert.*
import org.junit.Test

class CloudAccountsTest {
    private val library = "https://library.invalid"
    private val info = """{"version":1,"ok":true,"libraryBaseUrl":"$library","mailReady":true}"""
    private fun form(op: AccountAction, email: String = "alice@example.invalid",
                     code: String = "00012345", confirm: String = "new sample") =
        AccountInput(op, library, "Alice", "old sample", email, code, "new sample", confirm)

    @Test fun legacyPortalOrChangedLibraryDoesNotReceiveSecrets() {
        val input = form(AccountAction.CHANGE)
        assertNotNull(CloudAccounts.checkInfo(input, 404, ""))
        assertNotNull(CloudAccounts.checkInfo(input, 200, """{"ok":true}"""))
        assertNotNull(CloudAccounts.checkInfo(input, 200, info.replace("library.invalid", "other.invalid")))
        assertNull(CloudAccounts.checkInfo(input, 200, info))
    }

    @Test fun oldPortalDeniedLoginExplainsBothCasesWithoutGuessingRole() {
        val old = "请核对普通曲库账号及当前密码"
        val hint = CloudAccounts.failureHint(403, old)!!
        assertTrue(hint.contains("管理员"))
        assertTrue(hint.contains("普通账号"))
        assertNull(CloudAccounts.failureHint(403, "需要安全的 HTTPS 连接"))
        assertNull(CloudAccounts.failureHint(200, old))
        assertTrue(CloudAccounts.failureHint(429, null)!!.contains("频繁"))
        assertNull(AccountInput(AccountAction.STATUS, library, "admin", current = "sample").validate())
    }

    @Test fun unavailableTunnelIsNotAnInvalidPasswordOrLegacyPortal() {
        listOf(502, 503, 530).forEach {
            val message = CloudAccounts.checkInfo(form(AccountAction.CHANGE), it, "<html>unavailable</html>")!!
            assertTrue(message.contains("未提交"))
            assertFalse(message.contains("密码"))
        }
    }

    @Test fun currentPasswordChangeDoesNotDependOnMail() {
        val disabled = info.replace("mailReady\":true", "mailReady\":false")
        assertNull(CloudAccounts.checkInfo(form(AccountAction.CHANGE), 200, disabled))
        assertNotNull(CloudAccounts.checkInfo(form(AccountAction.RESET_CODE), 200, disabled))
    }

    @Test fun eachOperationSendsOnlyItsOwnFields() {
        val common = setOf("action", "username", "libraryBaseUrl")
        val expected = mapOf(
            AccountAction.STATUS to setOf("currentPassword"),
            AccountAction.BIND_CODE to setOf("currentPassword", "email"),
            AccountAction.BIND to setOf("currentPassword", "email", "code"),
            AccountAction.RESET_CODE to setOf("email"),
            AccountAction.RESET to setOf("email", "code", "newPassword"),
            AccountAction.CHANGE to setOf("currentPassword", "newPassword")
        )
        expected.forEach { (action, fields) ->
            val input = form(action)
            assertNull(input.validate())
            assertEquals(common + fields, input.payload().keys)
            assertFalse(input.toString().contains("sample"))
        }
    }

    @Test fun invalidMailCodeAndMismatchAreRejectedBeforeSubmission() {
        assertNotNull(form(AccountAction.BIND_CODE, email = "bad").validate())
        assertNotNull(form(AccountAction.RESET, code = "123").validate())
        assertNotNull(form(AccountAction.CHANGE, confirm = "different").validate())
        assertNull(form(AccountAction.BIND, code = "00012345").validate())
    }
}
