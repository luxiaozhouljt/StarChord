package com.starchord.app.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamLoadPolicyTest {
    @Test fun unchangedCredentialsAndRejectedFormatsAreNotSentAgain() {
        for (code in listOf(400, 401, 403, 404, 405, 406, 410, 415, 422, 429, 501)) {
            assertFalse(canRetryStream(code, emptyMap()))
        }
    }

    @Test fun transientFailuresRetainPlaybackRecoveryUnlessTheServerRequestsAWait() {
        for (code in listOf(408, 500, 502, 503, 504)) {
            assertTrue(canRetryStream(code, emptyMap()))
            assertTrue(canRetryStream(code, mapOf("X-Other" to listOf("30"), "Retry-After" to listOf("0"))))
            for (value in listOf("2", "Wed, 21 Oct 2099 07:28:00 GMT", "invalid", "")) {
                assertFalse(canRetryStream(code, mapOf("rEtRy-AfTeR" to listOf("0", value))))
            }
        }
    }
}
