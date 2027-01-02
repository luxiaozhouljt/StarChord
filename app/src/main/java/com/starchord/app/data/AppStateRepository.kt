package com.starchord.app.data

import android.content.Context
import android.system.Os
import android.system.OsConstants
import com.starchord.app.core.library.TrackLibraryEngine
import com.starchord.app.core.model.CellularBitratePolicy
import com.starchord.app.core.model.OfflineCacheLimitPolicy
import com.starchord.app.core.model.PlaybackMode
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.UserPlaylist
import com.starchord.app.core.portal.CloudPortalConfig
import com.starchord.app.core.remote.SubsonicScanStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

@Serializable
data class PersistedAppState(
    val queueTrackKeys: List<String> = emptyList(),
    val queueTracks: List<Track> = emptyList(),
    val currentTrackKey: String? = null,
    val lastPositionMs: Long = 0L,
    val playbackMode: PlaybackMode = PlaybackMode.REPEAT_ALL,
    val playbackSpeed: Float = 1.0f,
    val favoriteKeys: Set<String> = emptySet(),
    val recentTrackKeys: List<String> = emptyList(),
    val explicitOfflineTrackKeys: Set<String> = emptySet(),
    val offlineCacheQuality: CellularBitratePolicy = CellularBitratePolicy.RAW_LOSSLESS,
    val offlineCacheLimit: OfflineCacheLimitPolicy = OfflineCacheLimitPolicy.GB_2,
    val playlists: List<UserPlaylist> = emptyList(),
    val remoteServers: List<RemoteServerConfig> = emptyList(),
    val remoteTracksCache: List<Track> = emptyList(),
    val customLyricsByTrackKey: Map<String, String> = emptyMap(),
    val eqEnabled: Boolean = false,
    val eqPresetIndex: Int = 0,
    val eqBandLevelsMb: List<Int> = emptyList(),
    val bassBoostEnabled: Boolean = false,
    val bassBoostStrength: Int = 450,
    val stereoBalance: Float = 0f,
    val localMinDurationMs: Long = 15_000L,
    val excludedFolders: Set<String> = emptySet(),
    val feedbackEndpointUrl: String = "",
    val cloudPortalConfig: CloudPortalConfig = CloudPortalConfig(),
    val skippedUpdateVersionCode: Int = 0,
    val lastUpdateCheckMs: Long = 0L,
    val automaticUpdateChecks: Boolean = false,
    val detachedLibraries: List<DetachedLibrary> = emptyList(),
    val pendingFavorites: Map<String, Boolean> = emptyMap(),
    val playbackQuality: PlaybackQuality? = null,
    val defaultPlaylistSeeded: Boolean = false,
    val listenCounts: Map<String, Int> = emptyMap()
)

internal class CatalogTicket(val serverId: String, val serverName: String)

// Playback quality and display names can change while a scan is in flight.
private fun RemoteServerConfig.sameLibrary(other: RemoteServerConfig): Boolean =
    id == other.id && type == other.type && baseUrl == other.baseUrl && rootPath == other.rootPath &&
        username == other.username && password == other.password && enabled == other.enabled &&
        allowLocalHttp == other.allowLocalHttp && isManagedCloud == other.isManagedCloud

enum class StorageStatus {
    FIRST_RUN, READY, CORRUPT, UNAVAILABLE, CREDENTIALS_LOCKED;

    val readOnly: Boolean get() = this != FIRST_RUN && this != READY
}

data class LoadedAppState(val state: PersistedAppState, val status: StorageStatus)

/**
 * One process-wide instance (VinylApplication) serializes startup, downloads, playback and cleanup.
 * Nothing can write before a successful load. A failed operation latches read-only until explicit reload.
 */
class AppStateRepository internal constructor(
    filesDir: File,
    noBackupDir: File,
    private val audioDir: File,
    cipher: StateCipher,
    now: () -> Long = System::currentTimeMillis,
    beforeReplace: (File) -> Unit = {},
    syncDirectory: (File) -> Unit = {}
) {
    constructor(context: Context) : this(
        context.filesDir, context.noBackupFilesDir, File(context.cacheDir, "audio_cache"), AndroidStateCipher(),
        syncDirectory = { directory ->
            val fd = Os.open(directory.path, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(fd)
            } finally {
                Os.close(fd)
            }
        }
    )

    private val store = StateSnapshotStore(File(noBackupDir, "starchord_v4"), cipher, beforeReplace, syncDirectory)
    private val legacy = LegacyStateFiles(filesDir, store, cipher, now)
    private val mutex = Mutex()
    private val pendingCatalogs = mutableMapOf<String, CatalogTicket>()
    private val versionCache = CatalogVersionCache(File(noBackupDir, "catalog-versions.json"))
    private var catalogVersions = emptyMap<String, String>()
    private var byServer: Map<String?, List<Track>>? = null

    // Under mutex. Never hand callers a mutable slice of the committed library.
    private fun serverTracks(id: String): List<Track> {
        val groups = byServer ?: cached.remoteTracksCache.groupBy { it.remoteServerId }
            .mapValues { java.util.Collections.unmodifiableList(it.value) }
            .also { byServer = it }
        return groups[id].orEmpty()
    }
    private val mutableFailure = MutableStateFlow<StorageStatus?>(null)
    val failure: StateFlow<StorageStatus?> = mutableFailure.asStateFlow()
    private var active: StateIndex? = null
    // One publication point for the UI and the download service. Readers never retain a
    // second, independently mutable copy of the last successful write.
    private val mutableListenCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    internal val listenCounts = mutableListenCounts.asStateFlow()

    @Volatile private var cached = PersistedAppState()
        set(value) {
            if (field.remoteTracksCache !== value.remoteTracksCache) byServer = null
            field = value
            mutableListenCounts.value = value.listenCounts
        }
    internal val committedLight: PersistedAppState get() = cached.copy(remoteTracksCache = emptyList())

    @Volatile
    var isWritable: Boolean = false
        private set

    private fun freeze(error: Exception): StorageStatus {
        if (error is CancellationException) throw error
        isWritable = false
        val status = when (error) {
            is StateKeyUnavailable -> StorageStatus.CREDENTIALS_LOCKED
            is IOException, is SecurityException, is android.system.ErrnoException -> StorageStatus.UNAVAILABLE
            else -> StorageStatus.CORRUPT
        }
        mutableFailure.value = status
        return status
    }

    private fun open(): LoadedAppState {
        if (!store.current.isAbsent()) {
            val index = store.index()
            val state = store.read(index)
            // A kill after index replacement can leave a subset of the old files in place.
            legacy.retire()
            legacy.expire()
            active = index
            return LoadedAppState(state, StorageStatus.READY)
        }

        require(active == null && store.previous.isAbsent())
        val original = legacy.capture()
        if (original.isEmpty()) {
            // A verified first save may have stopped at the final atomic rename.
            if (!store.pending.isAbsent() && !legacy.hasArchive) {
                val index = store.index(store.pending)
                val state = store.read(index)
                store.replace(store.current, store.pending.readBytes())
                require(store.index() == index)
                active = index
                return LoadedAppState(state, StorageStatus.READY)
            }
            // A lone catalog, backup or existing audio is not a clean install.
            require(store.directory.isAbsent() || store.directory.list()?.isEmpty() == true)
            require(audioDir.isAbsent() || audioDir.listFiles()?.all { it.isFile && it.name.endsWith(".uid") } == true)
            return LoadedAppState(PersistedAppState(), StorageStatus.FIRST_RUN)
        }

        val state = legacy.decode(original)
        legacy.protect(original)
        val index = store.commit(null, state, lightChanged = true, catalogChanged = true)
        val verified = store.read(index)
        legacy.retire(original)
        active = index
        return LoadedAppState(verified, StorageStatus.READY)
    }

    // Never promote a fallback to writable state. A damaged catalog must not hide readable playlists.
    private fun preview(): PersistedAppState {
        fun attempt(block: () -> PersistedAppState): PersistedAppState? = try {
            block()
        } catch (_: Exception) {
            null
        }
        fun legacyPreview(files: Map<String, ByteArray>) =
            StateRedaction.redact(legacy.decode(files, preview = true)).state
        return attempt { store.preview(store.index()) }
            ?: attempt { store.preview(store.index(store.previous)) }
            ?: attempt { legacyPreview(legacy.capture()) }
            ?: attempt { legacyPreview(legacy.recovery()) }
            ?: StateRedaction.redact(cached).state
    }

    suspend fun loadWithMeta(): LoadedAppState = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                pendingCatalogs.clear()
                val loaded = open()
                cached = loaded.state
                catalogVersions = active?.let { versionCache.read(it, cached.remoteServers) }.orEmpty()
                mutableFailure.value = null
                isWritable = true
                loaded
            } catch (error: Exception) {
                val status = freeze(error)
                LoadedAppState(preview(), status)
            }
        }
    }

    private fun commit(
        next: PersistedAppState, light: Boolean, catalog: Boolean, progressOnly: Boolean = false,
        versions: Map<String, String> = catalogVersions
    ): Boolean {
        if (!isWritable) return false
        val old = active
        return try {
            fun sameOwner(id: String, checkName: Boolean = false): Boolean {
                val previous = cached.remoteServers.singleOrNull { it.id == id } ?: return false
                val updated = next.remoteServers.singleOrNull { it.id == id } ?: return false
                return previous.sameLibrary(updated) && (!checkName || previous.name == updated.name)
            }
            val ownersChanged = next.remoteServers !== cached.remoteServers
            val index = store.commit(old, next, light, catalog, progressOnly)
            active = index
            if (ownersChanged) pendingCatalogs.keys.removeAll { !sameOwner(it) }
            val valid = if (ownersChanged) versions.filterKeys { sameOwner(it, checkName = true) } else versions
            if (valid != catalogVersions || (valid.isNotEmpty() && (light || catalog))) {
                versionCache.write(index, next.remoteServers, valid)
            }
            catalogVersions = valid
            cached = next
            if (index != old && !progressOnly) store.prune(index, old)
            true
        } catch (error: Exception) {
            freeze(error)
            false
        }
    }

    /** The transform sees the latest committed light state, never a failed or speculative value. */
    suspend fun updateLightState(transform: (PersistedAppState) -> PersistedAppState): PersistedAppState =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val base = committedLight
                if (!isWritable) return@withLock base
                val changed = transform(base)
                if (changed === base) return@withLock base
                val next = changed.copy(remoteTracksCache = cached.remoteTracksCache)
                // A pause or explicit checkpoint folds the prior tick into the full light state,
                // including a pause at exactly the same position. A track change always writes fully.
                val checkpoint = transform is PlaybackWrite && !transform.progressOnly && active?.progress != null
                if (next != cached || checkpoint) {
                    val tick = transform is PlaybackWrite && transform.progressOnly && active != null &&
                        next.currentTrackKey != null && next.lastPositionMs >= 0 &&
                        next.copy(lastPositionMs = cached.lastPositionMs) == cached
                    commit(next, light = !tick, catalog = false, progressOnly = tick)
                }
                committedLight
            }
        }

    internal suspend fun editPlaylists(
        transform: (List<UserPlaylist>) -> List<UserPlaylist>
    ): List<UserPlaylist> = updateLightState { latest ->
        latest.copy(playlists = transform(latest.playlists))
    }.playlists

    /**
     * Tickets are process-local, single-use identities. No credential or raw response is retained.
     * Different servers can fetch in parallel. Only the newest request for an account may commit.
     */
    internal suspend fun beginCatalogSync(server: RemoteServerConfig): CatalogTicket? = mutex.withLock {
        val owner = cached.remoteServers.singleOrNull { it.id == server.id }
        if (!isWritable || !server.enabled || owner == null || !owner.sameLibrary(server)) return@withLock null
        CatalogTicket(server.id, server.name).also { pendingCatalogs[server.id] = it }
    }

    /** Release abandoned requests without revoking a newer scan for the same server. */
    internal suspend fun finishCatalogSync(ticket: CatalogTicket) = withContext(NonCancellable) {
        mutex.withLock {
            if (pendingCatalogs[ticket.serverId] === ticket) pendingCatalogs.remove(ticket.serverId)
        }
    }

    internal suspend fun reusableCatalog(
        ticket: CatalogTicket, status: SubsonicScanStatus?
    ): CatalogResult.Complete? = withContext(Dispatchers.IO) {
        val id = ticket.serverId
        val version = status?.catalogVersionKey ?: return@withContext null
        val tracks = mutex.withLock {
            if (!isWritable || pendingCatalogs[id] !== ticket || catalogVersions[id] != version) return@withContext null
            serverTracks(id)
        }
        if (status.reusableVersion(tracks.size) != version) return@withContext null
        CatalogResult.Complete(tracks, version)
    }

    internal suspend fun commitCatalog(
        ticket: CatalogTicket,
        result: CatalogResult.Complete,
        starredIds: Set<String>? = null
    ): PersistedAppState? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val id = ticket.serverId
            if (!isWritable || pendingCatalogs[id] !== ticket) return@withLock null
            pendingCatalogs.remove(id)
            val owner = cached.remoteServers.singleOrNull { it.id == id && it.enabled } ?: return@withLock null
            val old = cached.remoteTracksCache
            val previous = serverTracks(id)
            val reused = result.tracks === previous
            val incoming = if (reused) previous else result.tracks.toList()
            if (!reused) {
                val owners = listOf(owner)
                val seen = hashSetOf<String>()
                for (track in incoming) {
                    if (!AccountIsolation.belongsTo(track, id) || !AccountIsolation.isAvailable(track, owners) ||
                        (owner.type == RemoteServerType.NAVIDROME_SUBSONIC && track.remoteSongId.isNullOrBlank()) ||
                        !seen.add(track.stableKey)
                    ) return@withLock null
                }
            }

            val changed = !reused && TrackLibraryEngine.hasServerCatalogChanged(previous, incoming)
            // Replace just this account at its previous position. Never deduplicate other owners away.
            val tracks = if (!changed) old else buildList {
                var inserted = false
                for (track in old) {
                    if (track.remoteServerId != id) add(track)
                    else if (!inserted) {
                        addAll(incoming)
                        inserted = true
                    }
                }
                if (!inserted) addAll(incoming)
            }
            val merged = if (starredIds != null) cached.mergeFavorites(id, starredIds) else cached
            val starsChanged = merged.favoriteKeys != cached.favoriteKeys
            currentCoroutineContext().ensureActive()
            val version = result.verifiedVersion?.takeIf { owner.name == ticket.serverName }
            val versionChanged = catalogVersions[id] != version
            if (!changed && !starsChanged && !versionChanged) return@withLock cached
            val versions = if (version == null) catalogVersions - id else catalogVersions + (id to version)
            val next = merged.copy(remoteTracksCache = tracks)
            if (commit(next, light = starsChanged, catalog = changed, versions = versions)) next else null
        }
    }

    /** Use the latest durable state, including any download that completed while playback stopped. */
    internal suspend fun changeAccount(change: AccountChange): PersistedAppState? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!isWritable) return@withLock null
            change.previous?.let { pendingCatalogs.remove(it.id) }
            val next = try {
                change.apply(cached) ?: return@withLock null
            } catch (error: Exception) {
                freeze(error)
                return@withLock null
            }
            if (commit(next, light = true, catalog = next.remoteTracksCache != cached.remoteTracksCache)) next else null
        }
    }

    suspend fun repairOnStartup(
        expected: PersistedAppState,
        repairedLight: PersistedAppState,
        repairedCatalog: List<Track>?
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (cached != expected || pendingCatalogs.isNotEmpty()) return@withLock false
            commit(
                repairedLight.copy(remoteTracksCache = repairedCatalog ?: cached.remoteTracksCache),
                light = true, catalog = repairedCatalog != null,
                versions = if (repairedCatalog == null) catalogVersions else emptyMap()
            )
        }
    }

    /** Do not allow a download completion between validating ownership and removing obsolete spans. */
    suspend fun withVerifiedOfflineKeys(cleanup: suspend (Set<String>) -> Unit) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = active ?: return@withLock
            if (!isWritable || cached.explicitOfflineTrackKeys.isEmpty()) return@withLock
            val keys = try {
                store.offlineKeys(index).also { require(it == cached.explicitOfflineTrackKeys) }
            } catch (error: Exception) {
                freeze(error)
                return@withLock
            }
            if (keys.isNotEmpty()) cleanup(keys)
        }
    }
}
