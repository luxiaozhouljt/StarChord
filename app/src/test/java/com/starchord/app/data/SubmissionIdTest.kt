package com.starchord.app.data

import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SubmissionIdTest {
    private fun id(json: String): UUID =
        UUID.fromString(Json.parseToJsonElement(json).jsonObject.getValue("requestId").jsonPrimitive.content)

    @Test fun feedbackTransportReplaysOneIdAndSeparateSubmissionsGetTheirOwnIds() {
        fun submit() = FeedbackClient.buildRequest(FeedbackCategory.BUG, "title", "detail", "", false)
        fun body(request: okhttp3.Request) = Buffer().use {
            requireNotNull(request.body).writeTo(it)
            it.readUtf8()
        }
        val request = submit()
        val identifier = id(body(request))
        assertEquals(identifier, id(body(request)))
        assertNotEquals(identifier, id(body(submit())))
    }

    @Test fun registrationIdSurvivesSerializationAndIsNotAnAccountIdentifier() {
        val json = Json { encodeDefaults = true }
        fun submit() = RegisterRequestPayload("fixture", "fixture-password", "fixture-code")
        val request = submit()
        val identifier = id(json.encodeToString(request))
        assertEquals(identifier, id(json.encodeToString(request)))
        assertNotEquals(identifier, id(json.encodeToString(submit())))
    }
}
