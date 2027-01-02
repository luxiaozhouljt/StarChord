package com.starchord.app.data

import com.starchord.app.core.model.Track
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable
private data class LegacyCatalog(val tracks: List<Track>)

/** The old AtomicFile reader can rename .bak and remove .new. Capture them without modifying anything. */
internal class LegacyStateFiles(
    private val files: File,
    private val store: StateSnapshotStore,
    private val cipher: StateCipher,
    private val now: () -> Long
) {
    private val archive = File(store.directory, "migration.bin")
    private val names = listOf(LIGHT, CATALOG, LEGACY).flatMap { listOf(it, "$it.bak", "$it.new") }

    fun capture(): Map<String, ByteArray> = buildMap {
        for (name in names) {
            val file = File(files, name)
            if (!file.isAbsent()) put(name, file.readBytes())
        }
    }

    fun decode(source: Map<String, ByteArray>, preview: Boolean = false): PersistedAppState {
        val json = Json { ignoreUnknownKeys = preview }
        fun payload(name: String) = (source["$name.bak"] ?: source[name])?.decodeToString(throwOnInvalidSequence = true)
        val light = payload(LIGHT)
        val catalog = payload(CATALOG)
        val raw = requireNotNull(light ?: payload(LEGACY))
        // All properties have defaults, but {} has never been emitted by the old writer.
        require('"' in raw)
        val state = json.decodeFromString<PersistedAppState>(raw)
        if (preview) return state
        // A partial v3 pair must never silently override an older library.
        require(light != null || (catalog == null && "$LIGHT.new" !in source))
        require(catalog != null || "$CATALOG.new" !in source)
        if (catalog == null) return state
        val tracks = json.decodeFromString<LegacyCatalog>(catalog).tracks
        require(state.remoteTracksCache.isEmpty() || state.remoteTracksCache == tracks)
        return state.copy(remoteTracksCache = tracks)
    }

    fun protect(source: Map<String, ByteArray>) {
        val packed = ByteArrayOutputStream()
        ZipOutputStream(packed).use { zip ->
            source.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        val until = now() + RETENTION_MS
        val sealed = withStateKey { cipher.encrypt(packed.toByteArray(), "migration-v4/$until") }
        store.replace(archive, ByteBuffer.allocate(Long.SIZE_BYTES + sealed.size).putLong(until).put(sealed).array())
        val verified = recovery()
        require(verified.keys == source.keys && source.all { (name, bytes) -> bytes.contentEquals(verified[name]) })
    }

    fun recovery(): Map<String, ByteArray> = unpack(verifyOnly = false)

    private fun unpack(verifyOnly: Boolean): Map<String, ByteArray> {
        if (archive.isAbsent()) return emptyMap()
        val input = ByteBuffer.wrap(archive.readBytes())
        val until = input.long
        if (!verifyOnly && now() >= until) return emptyMap()
        val sealed = ByteArray(input.remaining()).also { input.get(it) }
        val packed = withStateKey { cipher.decrypt(sealed, "migration-v4/$until") }
        return buildMap {
            ZipInputStream(packed.inputStream()).use { zip ->
                while (true) {
                    val name = zip.nextEntry?.name ?: break
                    require(name in names && name !in this)
                    put(name, zip.readBytes())
                }
            }
        }
    }

    /** Resume an interrupted cleanup only for exact, already protected originals. */
    fun retire(original: Map<String, ByteArray>? = null) {
        val remaining = capture()
        if (remaining.isEmpty()) return
        // An exit after commit can leave originals beyond the recovery deadline. An expired
        // archive is never exposed to recovery, only compared with the exact remaining bytes.
        val protected = original ?: unpack(verifyOnly = true)
        require(remaining.all { (name, bytes) -> bytes.contentEquals(protected[name]) })
        remaining.keys.forEach { java.nio.file.Files.delete(File(files, it).toPath()) }
    }

    val hasArchive: Boolean get() = !archive.isAbsent()

    fun expire() {
        if (!hasArchive) return
        try {
            val until = archive.inputStream().buffered().use { java.io.DataInputStream(it).readLong() }
            if (now() >= until) archive.delete()
        } catch (_: IOException) {
            // An unreadable optional recovery copy cannot make an independently verified v4 unusable.
        }
    }

    private companion object {
        const val LIGHT = "starchord_state_v3.json"
        const val CATALOG = "starchord_remote_catalog_v3.json"
        const val LEGACY = "vinyl_hifi_state_v2.json"
        const val RETENTION_MS = 7L * 24 * 60 * 60 * 1000
    }
}
