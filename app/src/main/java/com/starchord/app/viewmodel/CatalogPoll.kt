package com.starchord.app.viewmodel

/** Only a committed snapshot advances the version. Manual sync bypasses automatic backoff. */
internal class CatalogPoll {
    private data class Entry(val version: String?, val failures: Int = 0, val retryAt: Long = 0)
    private val entries = mutableMapOf<String, Entry>()

    fun shouldSync(id: String, version: String?, now: Long): Boolean {
        val entry = entries[id] ?: return version != null
        if (entry.failures > 0) return now >= entry.retryAt
        return version != null && version != entry.version
    }

    fun committed(id: String, version: String?) { entries[id] = Entry(version) }

    fun failed(id: String, now: Long) {
        val previous = entries[id]
        val failures = ((previous?.failures ?: 0) + 1).coerceAtMost(6)
        val delay = (15_000L shl (failures - 1)).coerceAtMost(300_000L)
        entries[id] = Entry(previous?.version, failures, now + delay)
    }

    fun remove(id: String) { entries.remove(id) }
    fun clear() = entries.clear()
}
