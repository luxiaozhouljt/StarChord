package com.starchord.app.data

import android.os.Build
import com.starchord.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class FeedbackCategory(val wireValue: String, val label: String) {
    BUG("bug", "Bug 反馈"),
    MISSING_SONG("missing_song", "缺歌登记")
}

data class FeedbackSubmitResult(
    val ok: Boolean,
    val message: String
)

object FeedbackClient {

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    internal val feedbackHttpClient by lazy {
        RemoteAuthRegistry.publicClient.newBuilder()
            .followRedirects(false)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    val recipientHost: String
        get() = BuildConfig.DEFAULT_FEEDBACK_URL.toHttpUrlOrNull()?.host ?: "反馈服务器"

    internal fun buildRequest(
        category: FeedbackCategory,
        title: String,
        detail: String,
        contact: String,
        includeDeviceContext: Boolean = false
    ): Request {
        require(BuildConfig.DEFAULT_FEEDBACK_URL.toHttpUrlOrNull()?.isHttps == true) { "反馈接口需要 HTTPS" }
        val payload = buildJsonObject {
            put("requestId", UUID.randomUUID().toString())
            put("type", category.wireValue)
            put("title", title.trim().take(120))
            put("detail", detail.trim().take(2000))
            if (category == FeedbackCategory.BUG) {
                if (contact.isNotBlank()) put("contact", contact.trim().take(80))
                if (includeDeviceContext) {
                    put("appVersion", BuildConfig.VERSION_NAME)
                    put("appVersionCode", BuildConfig.VERSION_CODE)
                    put("androidVersion", "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                    put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                }
            }
        }
        return Request.Builder()
            .url(BuildConfig.DEFAULT_FEEDBACK_URL)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("Accept", "application/json")
            .build()
    }

    suspend fun submit(
        category: FeedbackCategory,
        title: String,
        detail: String,
        contact: String,
        includeDeviceContext: Boolean
    ): FeedbackSubmitResult = withContext(Dispatchers.IO) {
        runCatching {
            val request = buildRequest(category, title, detail, contact, includeDeviceContext)
            feedbackHttpClient.newCall(request).execute().use { resp ->
                val rawResp = resp.body.readBoundedString(MAX_PORTAL_RESPONSE_BYTES)
                val parsedObj = runCatching { Json.parseToJsonElement(rawResp).jsonObject }.getOrNull()
                val serverMsg = parsedObj?.get("message")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }

                when {
                    resp.isSuccessful -> {
                        val serverOk = parsedObj?.get("ok")?.jsonPrimitive?.booleanOrNull == true
                        if (serverOk) {
                            FeedbackSubmitResult(ok = true, message = serverMsg ?: "反馈已收到，感谢支持！")
                        } else {
                            FeedbackSubmitResult(ok = false, message = serverMsg ?: "提交未通过校验")
                        }
                    }
                    resp.code == 429 -> FeedbackSubmitResult(
                        ok = false,
                        message = serverMsg ?: "提交过于频繁，请稍后再试"
                    )
                    else -> FeedbackSubmitResult(
                        ok = false,
                        message = serverMsg ?: "提交失败（HTTP ${resp.code}）"
                    )
                }
            }
        }.getOrElse {
            FeedbackSubmitResult(
                ok = false,
                message = "未收到反馈服务的确认，请稍后重试"
            )
        }
    }
}
