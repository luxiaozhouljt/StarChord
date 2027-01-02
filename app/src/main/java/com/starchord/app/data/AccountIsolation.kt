package com.starchord.app.data

import com.starchord.app.core.library.TrackLibraryEngine
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.model.UserPlaylist
import com.starchord.app.core.portal.PortalProtocol
import kotlinx.serialization.Serializable
import java.security.MessageDigest

/** Inactive references only. A partition never retains credentials, a Track or a playable URI. */
@Serializable
data class DetachedLibrary(
    val serverId: String,
    val fingerprint: String,
    val favoriteKeys: Set<String> = emptySet(),
    val recentTrackKeys: List<String> = emptyList(),
    val explicitOfflineTrackKeys: Set<String> = emptySet(),
    val customLyricsByTrackKey: Map<String, String> = emptyMap(),
    val pendingFavorites: Map<String, Boolean> = emptyMap(),
    val listenCounts: Map<String, Int> = emptyMap()
)

internal object AccountIsolation {
    private const val NAV = "NAVIDROME_SUBSONIC:"
    private const val DAV = "WEBDAV:"

    private val Track.libraryType: RemoteServerType?
        get() = when (sourceType) {
            TrackSourceType.NAVIDROME_SUBSONIC -> RemoteServerType.NAVIDROME_SUBSONIC
            TrackSourceType.WEBDAV -> RemoteServerType.WEBDAV
            else -> null
        }

    fun belongsTo(track: Track, serverId: String): Boolean =
        track.libraryType != null && track.remoteServerId == serverId

    fun isAvailable(track: Track, servers: List<RemoteServerConfig>): Boolean {
        val type = track.libraryType ?: return true
        if (track.remoteServerId.isNullOrBlank()) return false
        val owner = servers.singleOrNull { it.id == track.remoteServerId } ?: return false
        return owner.type == type && owner.enabled
    }

    fun detach(state: PersistedAppState, serverId: String): PersistedAppState =
        partition(state, serverId)

    /** Old releases could leave remote copies in importedTracks after deleting a server. */
    fun sanitize(state: PersistedAppState): PersistedAppState = partition(state, null)

    private fun partition(state: PersistedAppState, departingId: String?): PersistedAppState {
        val remaining = state.remoteServers.filterNot { it.id == departingId }
        val owners = remaining.groupBy { it.id }.mapValues { it.value.singleOrNull()?.type }
        // A disabled server is still owned. Its data must survive re-enabling, but isAvailable blocks use.
        fun inactive(track: Track): Boolean {
            val type = track.libraryType ?: return false
            return track.remoteServerId.isNullOrBlank() || owners[track.remoteServerId] != type
        }

        val retiredTracks = mutableMapOf<String, Track>()
        val legacyIds = mutableMapOf<String, Track>()
        val orphanIds = mutableSetOf<String>()
        fun index(track: Track) {
            if (!inactive(track)) return
            retiredTracks[track.stableKey] = track
            if (track.sourceType == TrackSourceType.NAVIDROME_SUBSONIC) legacyIds[track.id] = track
            track.remoteServerId?.let { orphanIds.add(it) }
        }
        state.remoteTracksCache.forEach(::index)
        state.queueTracks.forEach(::index)
        state.playlists.forEach { it.importedTracks.forEach(::index) }
        val legacyOwners = (state.remoteServers.map { it.id } + state.detachedLibraries.map { it.serverId } + orphanIds)
            .filter { it.isNotEmpty() }.distinct().sortedByDescending { it.length }

        // Null means active or unrelated. An empty ID is an orphan with no proof of ownership:
        // preserve its records without ever allowing automatic reattachment.
        fun retiredOwner(key: String): String? {
            retiredTracks[key]?.let { return it.remoteServerId.orEmpty() }
            if (key.startsWith(NAV)) {
                val id = key.removePrefix(NAV).substringBefore(':')
                if (owners[id] == RemoteServerType.NAVIDROME_SUBSONIC) return null
                if (!id.startsWith("sub_")) return id
                val legacyId = key.removePrefix(NAV).substringBeforeLast(':')
                legacyIds[legacyId]?.let { return it.remoteServerId.orEmpty() }
                val owner = legacyOwners.firstOrNull { legacyId.startsWith("sub_${it}_") } ?: return ""
                return if (owners[owner] == RemoteServerType.NAVIDROME_SUBSONIC) null else owner
            }
            if (key.startsWith(DAV)) {
                // dav_<server id>_<file hash>:<uri hash>. IDs can themselves contain underscores.
                val id = key.removePrefix(DAV).substringBeforeLast(':')
                if (id.startsWith("dav_")) {
                    val owner = id.removePrefix("dav_").substringBeforeLast('_', "")
                    return if (owners[owner] == RemoteServerType.WEBDAV) null else owner
                }
            }
            return null
        }
        fun retired(key: String) = retiredOwner(key) != null

        val playlists = state.playlists.map { pl ->
            val surviving = pl.importedTracks.filterNot(::inactive)
            val keys = if (pl.trackKeys.isEmpty() && surviving.size != pl.importedTracks.size) {
                pl.importedTracks.map { it.stableKey }
            } else pl.trackKeys
            val titles = pl.unavailableTitles.toMutableMap()
            for (key in keys) {
                if (key in titles || !retired(key)) continue
                val song = retiredTracks[key] ?: legacyIds[key.removePrefix(NAV).substringBeforeLast(':')]
                titles[key] = song?.title?.takeIf { it.isNotBlank() && !it.contains("://") }
                    ?: "已失效的远程曲目"
            }
            pl.copy(trackKeys = keys, importedTracks = surviving, unavailableTitles = titles)
        }

        val queue = state.queueTrackKeys.filterNot(::retired)
        val fallback = state.queueTracks.filterNot(::inactive)
        val oldKey = state.currentTrackKey
        val lostCurrent = oldKey?.let(::retired)
            ?: (state.queueTrackKeys.firstOrNull()?.let(::retired)
                ?: state.queueTracks.firstOrNull()?.let(::inactive) ?: false)
        val nextKey = if (lostCurrent) {
            val source = state.queueTrackKeys.ifEmpty { state.queueTracks.map { it.stableKey } }
            val offset = oldKey?.let { source.indexOf(it).coerceAtLeast(0) } ?: 0
            source.asSequence().drop(offset).firstOrNull { !retired(it) } ?: source.lastOrNull { !retired(it) }
        } else oldKey

        // Split each collection once, keeping the active records in the null bucket.
        val favorites = state.favoriteKeys.groupBy(::retiredOwner)
        val pending = state.pendingFavorites.entries.groupBy { retiredOwner(it.key) }
        val recents = state.recentTrackKeys.groupBy(::retiredOwner)
        val listens = state.listenCounts.entries.groupBy { retiredOwner(it.key) }
        val offline = state.explicitOfflineTrackKeys.groupBy(::retiredOwner)
        val lyrics = state.customLyricsByTrackKey.entries.groupBy { retiredOwner(it.key) }
        val archived = state.detachedLibraries.toMutableList()
        val existing = archived.mapTo(hashSetOf()) { it.serverId }
        val departures = favorites.keys + pending.keys + recents.keys + listens.keys + offline.keys + lyrics.keys + departingId
        for (id in departures) {
            if (id == null || id in existing) continue
            val original = state.remoteServers.singleOrNull { it.id == departingId && it.id == id }
            archived += DetachedLibrary(
                serverId = id,
                fingerprint = original?.let(::fingerprint).orEmpty(),
                favoriteKeys = favorites[id].orEmpty().toSet(),
                pendingFavorites = pending[id].orEmpty().associate { it.toPair() },
                recentTrackKeys = recents[id].orEmpty(),
                listenCounts = listens[id].orEmpty().associate { it.toPair() },
                explicitOfflineTrackKeys = offline[id].orEmpty().toSet(),
                customLyricsByTrackKey = lyrics[id].orEmpty().associate { it.toPair() }
            )
        }
        return state.copy(
            remoteServers = remaining,
            remoteTracksCache = state.remoteTracksCache.filterNot(::inactive),
            playlists = playlists,
            queueTrackKeys = queue,
            queueTracks = fallback,
            currentTrackKey = nextKey,
            lastPositionMs = if (lostCurrent) 0L else state.lastPositionMs,
            favoriteKeys = favorites[null].orEmpty().toSet(),
            pendingFavorites = pending[null].orEmpty().associate { it.toPair() },
            recentTrackKeys = recents[null].orEmpty(),
            listenCounts = listens[null].orEmpty().associate { it.toPair() },
            explicitOfflineTrackKeys = offline[null].orEmpty().toSet(),
            customLyricsByTrackKey = lyrics[null].orEmpty().associate { it.toPair() },
            detachedLibraries = archived
        )
    }

    // This digest is a matching hint after verification, never proof of a successful sign-in.
    // Compare exact values including path and username case. Do not retain the password.
    private fun fingerprint(server: RemoteServerConfig): String {
        if (server.username.isBlank()) return ""
        val managed = server.isManagedCloud || server.id == PortalProtocol.BUILTIN_CLOUD_SERVER_ID
        val parts = listOf(server.type.name, server.baseUrl, server.username, server.rootPath, managed.toString())
        val bytes = parts.joinToString("") { "${it.length}:$it" }.encodeToByteArray()
        return MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
    }

    /** Only call after a successful connection check. A new user always gets a fresh server ID. */
    fun restoreVerified(state: PersistedAppState, candidate: RemoteServerConfig): PersistedAppState {
        val identity = fingerprint(candidate)
        val saved = state.detachedLibraries.singleOrNull { it.fingerprint == identity }?.takeIf { record ->
            identity.isNotEmpty() && candidate.enabled && record.serverId.isNotBlank() &&
                state.remoteServers.none { it.id == record.serverId || fingerprint(it) == identity } &&
                state.detachedLibraries.count { it.serverId == record.serverId } == 1
        }
        val id = saved?.serverId ?: candidate.id
        require(id.isNotBlank() && state.remoteServers.none { it.id == id })
        require(saved != null || state.detachedLibraries.none { it.serverId == id })
        val servers = listOf(candidate.copy(id = id)) + state.remoteServers
        if (saved == null) return state.copy(remoteServers = servers)
        return state.copy(
            remoteServers = servers,
            detachedLibraries = state.detachedLibraries - saved,
            favoriteKeys = state.favoriteKeys + saved.favoriteKeys,
            pendingFavorites = saved.pendingFavorites + state.pendingFavorites,
            recentTrackKeys = (state.recentTrackKeys + saved.recentTrackKeys).distinct().take(30),
            listenCounts = saved.listenCounts + state.listenCounts,
            explicitOfflineTrackKeys = state.explicitOfflineTrackKeys + saved.explicitOfflineTrackKeys,
            customLyricsByTrackKey = saved.customLyricsByTrackKey + state.customLyricsByTrackKey
        )
    }

    /** Re-authentication alone does not make a removed song playable. Wait for its new catalog entry. */
    fun reconcile(playlists: List<UserPlaylist>, catalog: List<Track>): List<UserPlaylist> {
        if (playlists.none { it.unavailableTitles.isNotEmpty() }) return playlists
        val available = catalog.mapTo(hashSetOf()) { it.stableKey }
        val legacy by lazy { TrackLibraryEngine.LegacyTrackKeyMigrator(catalog) }
        return playlists.map { playlist ->
            if (playlist.unavailableTitles.isEmpty()) playlist
            else {
                val titles = playlist.unavailableTitles.toMutableMap()
                val keys = playlist.trackKeys.map { key ->
                    if (key !in titles) key
                    else {
                        val live = if (key.startsWith("${NAV}sub_")) legacy.migrate(key) else key
                        if (live in available) titles.remove(key)
                        live
                    }
                }
                playlist.copy(trackKeys = keys, unavailableTitles = titles)
            }
        }
    }
}
