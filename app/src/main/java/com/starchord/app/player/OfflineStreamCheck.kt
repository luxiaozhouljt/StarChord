package com.starchord.app.player

import okhttp3.Response
import java.io.IOException

/** Validate the transcode before CacheWriter sees a byte. The requested bitrate is a ceiling. */
internal fun requireOfflineMp3(response: Response): Response {
    if (!response.isSuccessful) return response // OkHttpDataSource reports HTTP errors.
    try {
        val type = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
        val declaredMp3 = type in mp3ContentTypes
        val partial = response.code == 206 && !response.header("Content-Range").orEmpty()
            .startsWith("bytes 0-", ignoreCase = true)
        if (response.body.contentLength() == 0L || (!declaredMp3 && (partial || type !in genericTypes))) {
            throw IOException("服务器未返回请求的 MP3 音频")
        }
        if (!partial) {
            val bytes = response.peekBody(4).bytes()
            if (!hasMp3Header(bytes)) throw IOException("服务器未返回请求的 MP3 音频")
        }
        return response
    } catch (error: IOException) {
        response.close()
        throw error
    }
}

private val mp3ContentTypes = setOf("audio/mpeg", "audio/mp3", "audio/x-mp3", "audio/x-mpeg", "audio/mpeg3")
private val genericTypes = setOf(null, "", "application/octet-stream", "binary/octet-stream")

private fun hasMp3Header(bytes: ByteArray): Boolean {
    if (bytes.size < 4) return false
    if (bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte()) return true
    // Frame sync, MPEG version, Layer III, valid bitrate and sample-rate indices.
    val second = bytes[1].toInt() and 0xff
    val third = bytes[2].toInt() and 0xff
    return bytes[0].toInt() == -1 && (second and 0xe6) == 0xe2 && (second and 0x18) != 0x08 &&
        (third and 0xf0) != 0xf0 && (third and 0x0c) != 0x0c
}
