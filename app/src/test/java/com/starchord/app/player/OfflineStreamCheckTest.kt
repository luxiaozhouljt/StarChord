package com.starchord.app.player

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class OfflineStreamCheckTest {
    private fun response(mime: String, bytes: ByteArray, range: String? = null): Response =
        Response.Builder()
            .request(Request.Builder().url("https://fixture.invalid/song").build())
            .protocol(Protocol.HTTP_1_1)
            .code(if (range == null) 200 else 206)
            .message("OK")
            .header("Content-Type", mime)
            .apply { if (range != null) header("Content-Range", range) }
            .body(bytes.toResponseBody())
            .build()

    @Test fun unconvertedOrMislabeledResponsesAreRejectedBeforeCaching() {
        for (mime in listOf("audio/flac", "audio/x-wav", "audio/mpeg", "application/octet-stream", "text/html")) {
            assertThrows(IOException::class.java) {
                requireOfflineMp3(response(mime, "fLaC".encodeToByteArray()))
            }
        }
        assertThrows(IOException::class.java) { requireOfflineMp3(response("audio/mpeg", byteArrayOf())) }
    }

    @Test fun checkingTagOrFrameDoesNotConsumeAudioBytes() {
        for (bytes in listOf("ID3-header".encodeToByteArray(), byteArrayOf(-1, -5, -112, 0))) {
            for (type in listOf("audio/mpeg; charset=binary", "application/octet-stream")) {
                requireOfflineMp3(response(type, bytes)).use { assertArrayEquals(bytes, it.body.bytes()) }
            }
        }
    }

    @Test fun resumedDownloadRequiresTheExpectedMediaType() {
        val tail = byteArrayOf(1, 2, 3)
        val range = "bytes 20-22/23"
        requireOfflineMp3(response("audio/mpeg", tail, range)).use { assertArrayEquals(tail, it.body.bytes()) }
        assertThrows(IOException::class.java) { requireOfflineMp3(response("audio/flac", tail, range)) }
        assertThrows(IOException::class.java) { requireOfflineMp3(response("audio/mpeg", tail, "bytes 0-2/3")) }
    }
}
