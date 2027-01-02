package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/**
 * Optional hints kept outside the strict v4 schema so older clients can still read the library.
 * Bind them to both committed parts: account order and credentials come from light, songs from
 * catalog. Playback ticks change neither. No account IDs, URLs or credentials go in this file.
 */
internal class CatalogVersionCache(private val file: File) {
    @Serializable
    private data class Saved(val light: String, val catalog: String, val versions: List<String?>)

    fun read(index: StateIndex, servers: List<RemoteServerConfig>): Map<String, String> {
        val saved = try {
            if (!file.isFile || file.length() > 64 * 1024) return emptyMap()
            Json.decodeFromString<Saved>(file.readText())
        } catch (_: Exception) {
            return emptyMap()
        }
        if (saved.light != index.light || saved.catalog != index.catalog || saved.versions.size != servers.size) {
            return emptyMap()
        }
        return buildMap {
            servers.forEachIndexed { i, server -> saved.versions[i]?.let { put(server.id, it) } }
        }
    }

    fun write(index: StateIndex, servers: List<RemoteServerConfig>, versions: Map<String, String>) {
        val saved = Saved(index.light, index.catalog, servers.map { versions[it.id] })
        // A missing or interrupted write only costs a full refresh. Never freeze the user's library.
        try {
            file.writeText(Json.encodeToString(saved))
        } catch (_: IOException) {
        } catch (_: SecurityException) {
        }
    }
}
