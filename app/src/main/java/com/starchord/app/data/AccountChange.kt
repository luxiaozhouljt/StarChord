package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.portal.PortalProtocol
import java.util.UUID

/** A server ID is the namespace for tracks, lyrics, favorites and every Media3 cache variant. */
internal class AccountChange(
    val previous: RemoteServerConfig?,
    val candidate: RemoteServerConfig?,
    private val verified: Boolean,
    private val registration: Boolean = false
) {
    private fun RemoteServerConfig.endpoint() = baseUrl.trimEnd('/')

    private fun RemoteServerConfig.managed() = isManagedCloud || id == PortalProtocol.BUILTIN_CLOUD_SERVER_ID

    private fun sameOwner(old: RemoteServerConfig, next: RemoteServerConfig): Boolean =
        !registration && old.type == next.type && old.managed() == next.managed() &&
            old.username == next.username &&
            when (old.type) {
                RemoteServerType.NAVIDROME_SUBSONIC ->
                    old.endpoint() == next.endpoint() || (verified && old.username.isNotBlank())
                RemoteServerType.WEBDAV ->
                    old.endpoint() == next.endpoint() && old.rootPath == next.rootPath
            }

    fun apply(state: PersistedAppState): PersistedAppState? {
        val old = previous
        val next = candidate
        if (old != null && state.remoteServers.singleOrNull { it.id == old.id } != old) return null
        if (next == null) return old?.let { AccountIsolation.detach(state, it.id) }
        if (next.enabled && !verified) return null
        if (old != null && sameOwner(old, next)) {
            val replacement = next.copy(id = old.id)
            val updated = state.copy(remoteServers = state.remoteServers.map { if (it.id == old.id) replacement else it })
            return if (next.type == RemoteServerType.NAVIDROME_SUBSONIC &&
                (old.endpoint() != next.endpoint() || old.password != next.password || old.enabled != next.enabled)
            ) refreshNavidrome(updated, old.id) else updated
        }
        // Disabling cleartext transport may revoke access, but cannot claim a different library.
        if (!verified) return null
        val detached = old?.let { AccountIsolation.detach(state, it.id) } ?: state
        val fresh = next.copy(id = "library_" + UUID.randomUUID())
        // A newly registered account may have recycled a former username.
        return if (registration) detached.copy(remoteServers = listOf(fresh) + detached.remoteServers)
        else AccountIsolation.restoreVerified(detached, fresh)
    }

    private fun refreshNavidrome(state: PersistedAppState, id: String): PersistedAppState {
        // Rebuild standard artwork from its ID. Never carry a signed URL across a move.
        fun clean(track: Track): Track {
            if (track.sourceType != TrackSourceType.NAVIDROME_SUBSONIC || track.remoteServerId != id) return track
            val cover = track.artworkUri?.takeIf {
                it.startsWith("starchord-cover:") || it.substringBefore('?').endsWith("/rest/getCoverArt.view")
            }
            return track.copy(artworkUri = cover, sidecarLyricUri = null)
        }
        val sanitized = state.copy(
            remoteTracksCache = state.remoteTracksCache.map(::clean),
            queueTracks = state.queueTracks.map(::clean),
            playlists = state.playlists.map { it.copy(importedTracks = it.importedTracks.map(::clean)) }
        )
        val redacted = StateRedaction.redact(sanitized)
        return StateRedaction.restore(redacted.state, redacted.secrets)
    }
}
