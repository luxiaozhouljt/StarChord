package com.starchord.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Test

class FeedbackClientTest {
    private val required = setOf("requestId", "type", "title", "detail")

    private fun body(category: FeedbackCategory, context: Boolean, contact: String = " 联系方式 ") =
        Buffer().use { buffer ->
            val request = FeedbackClient.buildRequest(category, " 标题 ", " 详情 ", contact, context)
            requireNotNull(request.body).writeTo(buffer)
            Json.parseToJsonElement(buffer.readUtf8()).jsonObject
        }

    @Test fun switchingToMissingSongOmitsBugDraftEvenWhenContextWasChecked() {
        val bug = body(FeedbackCategory.BUG, true)
        assertEquals("联系方式", bug.getValue("contact").jsonPrimitive.content)
        assertEquals(required + setOf("contact", "appVersion", "appVersionCode", "androidVersion",
            "deviceModel"), bug.keys)
        val song = body(FeedbackCategory.MISSING_SONG, true)
        assertEquals(required, song.keys)
        assertEquals("missing_song", song.getValue("type").jsonPrimitive.content)
        assertEquals("标题", song.getValue("title").jsonPrimitive.content)
        assertEquals("详情", song.getValue("detail").jsonPrimitive.content)
    }

    @Test fun optingOutOmitsAllContextAndKeepsOnlyExplicitContact() {
        assertEquals(required + "contact", body(FeedbackCategory.BUG, false).keys)
        assertEquals(required, body(FeedbackCategory.BUG, false, " ").keys)
        assertEquals(required, body(FeedbackCategory.MISSING_SONG, false).keys)
    }

    @Test fun noDiagnosticsOrContactByDefault() {
        val request = FeedbackClient.buildRequest(FeedbackCategory.BUG, "问题", "内容", "")
        val buffer = Buffer()
        requireNotNull(request.body).writeTo(buffer)
        assertEquals(required, Json.parseToJsonElement(buffer.readUtf8()).jsonObject.keys)
        assertEquals(FeedbackClient.recipientHost, request.url.host)
        assertEquals("https", request.url.scheme)
    }
}
