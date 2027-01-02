package com.starchord.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

internal const val MAX_PORTAL_RESPONSE_BYTES = 128 * 1024
internal const val MAX_PLAYLIST_BYTES = 8 * 1024 * 1024
internal const val MAX_LYRICS_BYTES = 2 * 1024 * 1024
internal const val MAX_CATALOG_PAGE_BYTES = 8 * 1024 * 1024

internal class InputLimitExceeded(val limit: Int) : IOException("Input exceeds $limit bytes")

/** The caller owns the stream. Never allocate from available() or a provider's length hint. */
internal suspend fun InputStream.readImportBytes(limit: Int): ByteArray {
    require(limit > 0)
    val context = currentCoroutineContext()
    return runInterruptible(Dispatchers.IO) {
        val buffer = ByteArray(minOf(DEFAULT_BUFFER_SIZE, limit))
        val output = ByteArrayOutputStream(buffer.size)
        while (true) {
            context.ensureActive()
            val remaining = limit - output.size()
            val count = read(buffer, 0, if (remaining < buffer.size) remaining + 1 else buffer.size)
            if (count == -1) break
            if (count <= 0) throw IOException("Input stream made no progress")
            if (count > remaining) throw InputLimitExceeded(limit)
            output.write(buffer, 0, count)
        }
        context.ensureActive()
        output.toByteArray()
    }
}

// OkHttp's buffered source is already decompressed. Probe one byte past the cap without
// consuming it, preserving OkHttp's normal BOM and charset handling for accepted responses.
internal fun ResponseBody.readBoundedString(limit: Int): String = use {
    if (source().request(limit.toLong() + 1)) throw InputLimitExceeded(limit)
    string()
}

internal fun ResponseBody.readLyricBytes(): ByteArray = use {
    if (source().request(MAX_LYRICS_BYTES.toLong() + 1)) throw InputLimitExceeded(MAX_LYRICS_BYTES)
    source().readByteArray()
}
