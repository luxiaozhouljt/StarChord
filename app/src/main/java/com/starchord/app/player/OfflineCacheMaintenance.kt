package com.starchord.app.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Serialize writes and startup pruning without ever waiting for a download under the state lock. */
internal class OfflineCacheMaintenance {
    private val writer = Mutex()

    suspend fun <T> download(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        writer.withLock { block() }
    }

    fun cleanIfIdle(offlineKeys: Set<String>, clean: () -> Unit) {
        if (offlineKeys.isEmpty() || !writer.tryLock()) return
        try {
            clean()
        } finally {
            writer.unlock()
        }
    }

    // A complete file might belong to a restored backup or a download whose state commit failed.
    fun canPrune(key: String, offlineKeys: Set<String>, length: Long, cached: Long): Boolean {
        if (offlineKeys.isEmpty() || length <= 0L || cached <= 0L || cached >= length) return false
        val suffix = key.substringAfterLast(':')
        val base = if (suffix == "raw" || suffix.startsWith("mp3_")) key.substringBeforeLast(':') else key
        return key !in offlineKeys && base !in offlineKeys
    }
}
