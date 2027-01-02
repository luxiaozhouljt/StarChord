package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Base64

/** Both immutable parts must be readable before this single commit record is installed. */
@Serializable
internal data class StateIndex(
    val version: Int,
    val light: String,
    val catalog: String,
    val progress: ProgressMarker? = null
)

@Serializable
internal data class ProgressMarker(val positionMs: Long, val checksum: String)

@Serializable
private data class StatePart(val kind: String, val data: PersistedAppState, val sealed: String?)

internal class StateKeyUnavailable : Exception()

internal inline fun <T> withStateKey(block: () -> T): T = try {
    block()
} catch (_: Exception) {
    // Never forward provider errors or serialized payloads to UI, logs or crash reporting.
    throw StateKeyUnavailable()
}

internal fun File.isAbsent(): Boolean = Files.notExists(toPath())

internal class StateSnapshotStore(
    val directory: File,
    private val cipher: StateCipher,
    private val beforeReplace: (File) -> Unit,
    private val syncDirectory: (File) -> Unit
) {
    val current = File(directory, "current.json")
    val previous = File(directory, "previous.json")
    val pending = File(directory, "current.json.pending")
    private var catalogStamp: BasicFileAttributes? = null
    private val json = Json { encodeDefaults = true }

    fun replace(file: File, bytes: ByteArray) {
        if (directory.isAbsent()) {
            Files.createDirectories(directory.toPath())
            syncDirectory(requireNotNull(directory.parentFile))
        }
        val pending = File(directory, file.name + ".pending")
        pending.outputStream().use {
            it.write(bytes)
            it.fd.sync()
        }
        if (!pending.readBytes().contentEquals(bytes)) throw IOException("Incomplete state write")
        beforeReplace(file)
        Files.move(
            pending.toPath(), file.toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING
        )
        syncDirectory(directory)
    }

    fun index(file: File = current): StateIndex {
        require(!file.isAbsent())
        val value = json.decodeFromString<StateIndex>(file.readBytes().decodeToString(throwOnInvalidSequence = true))
        require(value.version == 4 && digestPattern.matches(value.light) && digestPattern.matches(value.catalog))
        value.progress?.let { require(it == progress(value.light, it.positionMs)) }
        return value
    }

    // Bind to the exact light part containing the queue and current key. No media identifier,
    // signed URL or credential is written to either cleartext index.
    private fun progress(light: String, positionMs: Long): ProgressMarker {
        require(positionMs >= 0)
        val checksum = hash("starchord-v4/position/$light/$positionMs".encodeToByteArray())
        return ProgressMarker(positionMs, checksum)
    }

    private fun partFile(digest: String) = File(directory, "$digest.part")

    private fun readPart(kind: String, digest: String): StatePart {
        val file = partFile(digest)
        require(!file.isAbsent())
        val bytes = file.readBytes()
        require(hash(bytes) == digest)
        val part = json.decodeFromString<StatePart>(bytes.decodeToString(throwOnInvalidSequence = true))
        require(part.kind == kind)
        return part
    }

    private fun restore(part: StatePart, servers: List<RemoteServerConfig>?): PersistedAppState {
        val secrets = part.sealed?.let {
            val sealed = Base64.getDecoder().decode(it)
            val bytes = withStateKey { cipher.decrypt(sealed, "starchord-v4/${part.kind}") }
            json.decodeFromString<List<String>>(bytes.decodeToString(throwOnInvalidSequence = true))
        }.orEmpty()
        return StateRedaction.restore(part.data, secrets, servers ?: part.data.remoteServers)
    }

    private fun catalogMetadata(index: StateIndex): BasicFileAttributes =
        Files.readAttributes(partFile(index.catalog).toPath(), BasicFileAttributes::class.java)

    // Check unmodified parts without deserializing an entire library for every playback tick.
    private fun checkDigest(digest: String) {
        val md = MessageDigest.getInstance("SHA-256")
        partFile(digest).inputStream().use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                md.update(buffer, 0, count)
            }
        }
        require(Base64.getUrlEncoder().withoutPadding().encodeToString(md.digest()) == digest)
    }

    private fun checkBeforeRotation(old: StateIndex, catalogChanged: Boolean) {
        require(index() == old)
        checkDigest(old.light)
        val previous = catalogStamp
        val actual = catalogMetadata(old)
        if (catalogChanged || previous == null || previous.size() != actual.size() ||
            previous.lastModifiedTime() != actual.lastModifiedTime() || previous.fileKey() != actual.fileKey()
        ) checkDigest(old.catalog)
    }

    fun offlineKeys(index: StateIndex): Set<String> {
        require(index() == index)
        checkDigest(index.catalog)
        return restore(readPart("light", index.light), null).explicitOfflineTrackKeys
    }

    fun read(index: StateIndex): PersistedAppState {
        val stamp = catalogMetadata(index)
        val light = restore(readPart("light", index.light), null)
        val catalog = restore(readPart("catalog", index.catalog), light.remoteServers)
        catalogStamp = stamp
        return light.copy(
            remoteTracksCache = catalog.remoteTracksCache,
            lastPositionMs = index.progress?.positionMs ?: light.lastPositionMs
        )
    }

    fun preview(index: StateIndex): PersistedAppState {
        val light = readPart("light", index.light).data
        return index.progress?.let { light.copy(lastPositionMs = it.positionMs) } ?: light
    }

    private fun stage(kind: String, data: PersistedAppState, servers: List<RemoteServerConfig>?): String {
        val redacted = StateRedaction.redact(data, servers ?: data.remoteServers)
        val sealed = redacted.secrets.takeIf { it.isNotEmpty() }?.let {
            val bytes = json.encodeToString(it).encodeToByteArray()
            Base64.getEncoder().encodeToString(withStateKey { cipher.encrypt(bytes, "starchord-v4/$kind") })
        }
        // Catalog parts contain only tracks. Omit their default fields while keeping user
        // preferences explicit in the light part, even if a future release changes its defaults.
        val encoder = if (kind == "catalog") Json else json
        val bytes = encoder.encodeToString(StatePart(kind, redacted.state, sealed)).encodeToByteArray()
        val digest = hash(bytes)
        val target = partFile(digest)
        // Recreate an interrupted, uncommitted part if it failed readback on a prior attempt.
        if (target.isAbsent() || !target.readBytes().contentEquals(bytes)) replace(target, bytes)
        // Verify the real disk image, including decryption, before changing either index.
        val roundTrip = restore(readPart(kind, digest), servers)
        require(StateRedaction.redact(roundTrip, servers ?: roundTrip.remoteServers) == redacted)
        return digest
    }

    fun commit(
        old: StateIndex?, state: PersistedAppState, lightChanged: Boolean, catalogChanged: Boolean,
        progressOnly: Boolean = false
    ): StateIndex {
        require(!progressOnly || (old != null && !lightChanged && !catalogChanged))
        if (old != null) checkBeforeRotation(old, catalogChanged)
        val light = if (old == null || lightChanged) {
            stage("light", state.copy(remoteTracksCache = emptyList()), null)
        } else old.light
        val catalog = if (old == null || catalogChanged) {
            stage("catalog", PersistedAppState(remoteTracksCache = state.remoteTracksCache), state.remoteServers)
        } else old.catalog
        val marker = when {
            progressOnly -> progress(light, state.lastPositionMs)
            lightChanged -> null
            else -> old?.progress // Catalog-only updates must not rewind playback.
        }
        val next = StateIndex(4, light, catalog, marker)
        if (old != null) {
            require(index() == old)
            if (next == old) return old
            // A tick must not rotate away the previous structural recovery point.
            if (!progressOnly || previous.isAbsent()) {
                replace(previous, Json.encodeToString(old).encodeToByteArray())
            }
        } else {
            require(current.isAbsent() && previous.isAbsent())
        }
        // Leave out absent optional fields to preserve the original v4 index on full saves.
        replace(current, Json.encodeToString(next).encodeToByteArray())
        require(index() == next)
        catalogStamp = catalogMetadata(next)
        return next
    }

    // Only prune files from our own snapshot namespace after a verified commit.
    fun prune(active: StateIndex, backup: StateIndex?) {
        val keep = setOf(active.light, active.catalog, backup?.light, backup?.catalog)
        directory.listFiles()?.forEach { file ->
            val name = file.name
            val digest = name.substringBefore('.')
            if (digestPattern.matches(digest) &&
                (name == "$digest.part.pending" || (name == "$digest.part" && digest !in keep))
            ) file.delete()
        }
    }

    private fun hash(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))

    private companion object {
        val digestPattern = Regex("[a-zA-Z0-9_-]{43}")
    }
}
