package com.starchord.app.data

import com.starchord.app.core.portal.PortalProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

internal enum class AccountAction(val wire: String) {
    STATUS("status"), BIND_CODE("bindCode"), BIND("bind"),
    RESET_CODE("resetCode"), RESET("reset"), CHANGE("change");

    val changesPassword get() = this == CHANGE || this == RESET
    val reset get() = this == RESET || this == RESET_CODE
}

// Keep credentials out of generated toString(), saved instance state and request URLs.
internal class AccountInput(
    val action: AccountAction, val library: String, val username: String,
    val current: String = "", val email: String = "", val code: String = "",
    val password: String = "", val confirm: String = ""
) {
    fun validate(): String? = when {
        PortalProtocol.normalizePortalBaseUrl(library).isEmpty() -> "请刷新并确认 HTTPS 曲库地址"
        username.isBlank() -> "请输入云曲库账号"
        !action.reset && current.isEmpty() -> "请输入当前密码"
        action !in listOf(AccountAction.CHANGE, AccountAction.STATUS) &&
            !Regex("""[^@\s]+@[^@\s]+\.[^@\s]+""").matches(email) -> "请填写有效的邮箱地址"
        (action == AccountAction.BIND || action == AccountAction.RESET) &&
            !Regex("[0-9]{8}").matches(code) -> "请输入邮件中的 8 位验证码"
        action.changesPassword && (password.codePointCount(0, password.length) !in 8..64 ||
            password.trim() != password) -> "新密码须为 8–64 位，首尾不能有空格"
        action.changesPassword && password != confirm -> "两次输入的新密码不一致"
        action == AccountAction.CHANGE && current == password -> "新密码不能与当前密码相同"
        else -> null
    }

    fun payload(): Map<String, String> = buildMap {
        put("action", action.wire)
        put("username", username)
        put("libraryBaseUrl", library)
        if (!action.reset) put("currentPassword", current)
        if (action != AccountAction.CHANGE && action != AccountAction.STATUS) put("email", email)
        if (action == AccountAction.BIND || action == AccountAction.RESET) put("code", code)
        if (action.changesPassword) put("newPassword", password)
    }
}

internal typealias AccountHandler = (AccountInput, (Boolean, String) -> Unit) -> Unit

internal object CloudAccounts {
    private val http by lazy {
        PortalClient.apiHttpClient.newBuilder().retryOnConnectionFailure(false)
            .followRedirects(false).followSslRedirects(false).callTimeout(35, TimeUnit.SECONDS).build()
    }

    private suspend fun post(url: String, fields: Map<String, String>): Pair<Int, String> {
        val request = Request.Builder().url(url).header("Accept", "application/json")
            .post(Json.encodeToString(fields).toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        return RemoteLibraryClient.executeLibraryCall(http.newCall(request)) {
            it.code to if (it.header("Content-Type")?.startsWith("application/json") == true)
                it.body.readBoundedString(8192) else ""
        }
    }

    internal fun checkInfo(input: AccountInput, status: Int, body: String): String? {
        if (status in 500..599) return "公网入口或门户暂不可用，账号操作未提交。请稍后重试。"
        if (status == 429) return "请求过于频繁，请稍后重试"
        val info = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
        if (status != 200 || info?.get("version")?.jsonPrimitive?.intOrNull != 1 ||
            info["ok"]?.jsonPrimitive?.booleanOrNull != true
        ) return "门户暂不支持账号管理，请联系管理员升级。原账号仍可登录。"
        if (info["libraryBaseUrl"]?.jsonPrimitive?.content != input.library) return "曲库地址已变化，请刷新确认"
        if (input.action != AccountAction.CHANGE && info["mailReady"]?.jsonPrimitive?.booleanOrNull != true) {
            return "暂未启用邮件验证，请联系曲库管理员"
        }
        return null
    }

    // The existing portal deliberately uses the same response for a bad password and a
    // privileged account. A username (including "admin") is not proof of a role.
    internal fun failureHint(status: Int, message: String?): String? = when {
        status == 403 && message == "请核对普通曲库账号及当前密码" ->
            "管理员账号不支持此操作，请在 Navidrome 网页后台管理密码。普通账号请核对当前密码。"
        status == 429 -> "请求过于频繁，请稍后重试"
        else -> null
    }

    suspend fun submit(input: AccountInput): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val url = PortalProtocol.buildEndpoint(PortalClient.portalBaseUrl(), "/api/register/account")
        if (url.isEmpty()) return@withContext false to "门户地址无效"
        input.validate()?.let { return@withContext false to it }
        var sent = false
        try {
            // A legacy portal or wrong library must never receive the form.
            val (status, metadata) = post(url, mapOf("action" to "info"))
            checkInfo(input, status, metadata)?.let { return@withContext false to it }
            sent = true
            val (code, body) = post(url, input.payload())
            val result = Json.parseToJsonElement(body).jsonObject
            val ok = code == 200 && result["ok"]?.jsonPrimitive?.booleanOrNull == true
            val message = result["message"]?.jsonPrimitive?.content?.take(150)
            ok to (failureHint(code, message) ?: message ?: if (ok) "操作成功" else "操作未完成")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false to if (!sent) "暂时无法连接门户，账号操作未提交"
                else if (input.action.changesPassword) "未确认修改结果，请先用新密码核对登录，勿重复提交"
                else "未收到门户确认，请稍后重试"
        }
    }
}
