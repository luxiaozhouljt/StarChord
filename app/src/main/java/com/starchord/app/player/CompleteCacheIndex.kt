package com.starchord.app.player

import com.starchord.app.core.model.CellularBitratePolicy
import com.starchord.app.core.remote.SubsonicProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/** Full-file variants only. A time-offset key represents a suffix, never a whole song. */
internal fun offlineBaseKey(key: String): String? {
    if (!key.startsWith("NAVIDROME_SUBSONIC:")) return key
    val last = key.lastIndexOf(':')
    if (last <= key.indexOf(':', "NAVIDROME_SUBSONIC:".length)) return key
    val suffix = key.substring(last + 1)
    if (suffix == "raw") return key.substring(0, last)
    if (!suffix.startsWith("mp3_")) return key
    if (suffix.substringAfter("mp3_").toIntOrNull()?.let { it > 0 } != true) return null
    return key.substring(0, last)
}

/**
 * Reads never wait for the disk. Only a short map update runs under the evictor's lock.
 * Authoritative scans read outside this monitor and cannot resurrect an intervening eviction.
 */
internal class CompleteCacheIndex {
    private class Entries {
        val selected = ConcurrentHashMap<String, String>()
        val variants = hashMapOf<String, MutableSet<String>>()

        fun add(key: String) {
            val base = offlineBaseKey(key) ?: return
            variants.getOrPut(base) { hashSetOf() }.add(key)
            select(base)
        }

        fun remove(key: String) {
            val base = offlineBaseKey(key) ?: return
            if (variants[base]?.remove(key) != true) return
            select(base)
        }

        private fun select(base: String) {
            val keys = variants[base] ?: return
            val best = keys.maxByOrNull { key ->
                when (key) {
                    "$base:raw" -> Int.MAX_VALUE
                    base -> Int.MAX_VALUE - 1
                    else -> key.substringAfterLast("mp3_").toIntOrNull() ?: 0
                }
            }
            if (best == null) {
                variants.remove(base)
                selected.remove(base)
            } else selected[base] = best
        }
    }

    @Volatile private var entries = Entries()
    val selected: Map<String, String> get() = entries.selected
    private var revision = 0L
    private val changes = MutableStateFlow(0L)
    val version = changes.asStateFlow()

    @Synchronized fun add(key: String) {
        revision++
        entries.add(key)
        changes.value = revision
    }

    @Synchronized fun removed(key: String) {
        revision++
        val base = offlineBaseKey(key) ?: return
        val old = selected[base]
        entries.remove(key)
        if (old != selected[base]) changes.value = revision
    }

    /** Never guess ownership from a key prefix, or discard old / unrecognized variants. */
    @Synchronized fun replaceable(base: String, replacement: String): List<String> {
        if (!base.startsWith("NAVIDROME_SUBSONIC:")) return emptyList()
        val complete = entries.variants[base] ?: return emptyList()
        if (replacement !in complete || complete.size <= 1) return emptyList()
        val variants = CellularBitratePolicy.entries.map { "$base:${SubsonicProtocol.buildVariantKeyForPolicy(it)}" }
        if (replacement !in variants) return emptyList()
        return variants.filter { it != replacement && it in complete }
    }

    fun isReadable(key: String, verify: () -> Boolean): Boolean {
        val base = offlineBaseKey(key) ?: return false
        if (selected[base] != key) return false
        if (!verify()) {
            removed(key)
            return false
        }
        return selected[base] == key
    }

    fun refresh(readComplete: () -> Iterable<String>): Boolean {
        val start = synchronized(this) { revision }
        val fresh = Entries()
        readComplete().forEach(fresh::add)
        synchronized(this) {
            if (revision != start) return false
            entries = fresh
            changes.value = ++revision
            return true
        }
    }
}
