package com.starchord.app.data

import com.starchord.app.BuildConfig
import com.starchord.app.core.portal.CloudPortalConfig
import com.starchord.app.core.portal.PortalProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit

@Serializable
internal data class RegisterRequestPayload(
    val username: String,
    val password: String,
    val inviteCode: String = "",
    // One ID per submission. A transport retry reuses the already serialized body.
    val requestId: String = UUID.randomUUID().toString()
)

data class PortalConfigFetchResult(
    val ok: Boolean,
    val config: CloudPortalConfig? = null,
    val message: String = ""
)

data class CloudRegisterResult(
    val ok: Boolean,
    val message: String,
    val username: String = "",
    val libraryBaseUrl: String = "",
    val libraryName: String = CloudPortalConfig.DEFAULT_LIBRARY_NAME
)

object PortalClient {

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    internal val apiHttpClient by lazy {
        RemoteAuthRegistry.publicClient.newBuilder()
            .followRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    fun portalBaseUrl(): String = PortalProtocol.normalizePortalBaseUrl(BuildConfig.PORTAL_BASE_URL)

    suspend fun fetchClientConfig(): PortalConfigFetchResult = withContext(Dispatchers.IO) {
        val url = PortalProtocol.buildEndpoint(portalBaseUrl(), "/api/client-config")
        if (url.isEmpty()) return@withContext PortalConfigFetchResult(ok = false, message = "门户需要有效的 HTTPS 地址")
        val req = Request.Builder().url(url).header("Accept", "application/json").build()
        try {
            RemoteLibraryClient.executeRead(apiHttpClient, req) { resp ->
                if (!resp.isSuccessful) {
                    return@executeRead PortalConfigFetchResult(false, message = when (resp.code) {
                        404 -> "服务端尚未开启云曲库配置接口"
                        502 -> "门户网关不可用（HTTP 502），请稍后刷新配置"
                        else -> "获取云曲库配置失败（HTTP ${resp.code}）"
                    })
                }
                PortalProtocol.parseClientConfig(resp.body.readBoundedString(MAX_PORTAL_RESPONSE_BYTES))
                    ?.let { PortalConfigFetchResult(true, it) }
                    ?: PortalConfigFetchResult(false, message = "云曲库配置格式异常")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PortalConfigFetchResult(false, message = "暂时无法获取云曲库配置，请检查网络后重试")
        }
    }

    suspend fun registerAccount(
        username: String,
        password: String,
        inviteCode: String
    ): CloudRegisterResult = withContext(Dispatchers.IO) {
        val url = PortalProtocol.buildEndpoint(portalBaseUrl(), "/api/register")
        if (url.isEmpty()) return@withContext CloudRegisterResult(ok = false, message = "门户需要有效的 HTTPS 地址")
        val body = json.encodeToString(
            RegisterRequestPayload(
                username = username.trim(),
                password = password,
                inviteCode = inviteCode.trim()
            )
        )
        val req = Request.Builder()
            .url(url)
            .post(body.toRequestBody(jsonMediaType))
            .header("Accept", "application/json")
            .build()

        runCatching {
            apiHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body.readBoundedString(MAX_PORTAL_RESPONSE_BYTES)
                val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                val msg = obj?.get("message")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                if (resp.isSuccessful) {
                    val serverOk = obj?.get("ok")?.jsonPrimitive?.booleanOrNull == true
                    if (serverOk) {
                        CloudRegisterResult(
                            ok = true,
                            message = msg ?: "注册成功，正在连接曲库…",
                            username = obj.get("username")?.jsonPrimitive?.content?.trim().orEmpty()
                                .ifEmpty { username.trim() },
                            libraryBaseUrl = obj.get("libraryBaseUrl")?.jsonPrimitive?.content?.trim().orEmpty(),
                            libraryName = obj.get("libraryName")?.jsonPrimitive?.content?.trim().orEmpty()
                                .ifEmpty { CloudPortalConfig.DEFAULT_LIBRARY_NAME }
                        )
                    } else {
                        CloudRegisterResult(ok = false, message = msg ?: "注册失败")
                    }
                } else {
                    val fallback = when (resp.code) {
                        403 -> "邀请码无效或暂未开放注册"
                        404 -> "服务端尚未开启自助注册接口"
                        409 -> "该用户名已被注册"
                        429 -> "注册操作过于频繁，请稍后再试"
                        else -> "注册失败（HTTP ${resp.code}）"
                    }
                    CloudRegisterResult(ok = false, message = msg ?: fallback)
                }
            }
        }.getOrElse {
            CloudRegisterResult(
                ok = false,
                message = "未确认注册结果，请先尝试登录，避免重复注册"
            )
        }
    }
}
