package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.remote.LibraryTransport
import com.starchord.app.core.remote.SubsonicProtocol
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Only [state] may be serialized in the clear. Each light/catalog part has its own encrypted list. */
internal data class RedactedState(val state: PersistedAppState, val secrets: List<String>)

internal object StateRedaction {
    private const val SECRET = "starchord-private:"
    private const val COVER = "starchord-cover:"

    fun redact(
        state: PersistedAppState,
        servers: List<RemoteServerConfig> = state.remoteServers
    ): RedactedState {
        val mapper = Mapper(null)
        return RedactedState(mapper.map(state, servers), mapper.indices.keys.toList())
    }

    fun restore(
        state: PersistedAppState,
        secrets: List<String>,
        servers: List<RemoteServerConfig> = state.remoteServers
    ): PersistedAppState = Mapper(secrets).map(state, servers)

    private class Mapper(private val input: List<String>?) {
        val indices = linkedMapOf<String, Int>()
        private val covers = mutableMapOf<Pair<String, String>, String>()
        private var libraries = emptyMap<String, RemoteServerConfig>()

        private fun secret(value: String): String {
            if (value.isEmpty()) return value
            if (input == null) return SECRET + indices.getOrPut(value) { indices.size }
            val index = value.removePrefix(SECRET).toIntOrNull()
            require(value.startsWith(SECRET) && index != null && index in input.indices) {
                "Invalid state secret reference"
            }
            return input[index]
        }

        // Imported JSON can use a URL as a track ID, so a stable key can also contain it.
        // Escape literal references on write: a playlist label must never become a secret lookup.
        private fun text(value: String): String =
            if (value.startsWith(SECRET) || value.contains("://")) secret(value) else value

        private fun uri(value: String): String = when {
            // Local-only libraries should not require a keystore key.
            (value.startsWith("content://") || value.startsWith("file://") ||
                value.startsWith("android.resource://") ||
                (value.startsWith("/") && !value.startsWith("//"))) &&
                '?' !in value && '@' !in value && '#' !in value &&
                !value.contains("http://", ignoreCase = true) && !value.contains("https://", ignoreCase = true) -> value
            else -> secret(value)
        }

        fun map(state: PersistedAppState, servers: List<RemoteServerConfig>): PersistedAppState {
            val mapped = state.remoteServers.map {
                it.copy(
                    id = text(it.id), name = text(it.name), baseUrl = secret(it.baseUrl),
                    username = secret(it.username), password = secret(it.password),
                    rootPath = if (it.rootPath == "/") "/" else secret(it.rootPath)
                )
            }
            if (input != null) {
                libraries = mapped.ifEmpty { servers }.groupBy { it.id }.values.mapNotNull { group ->
                    group.singleOrNull()?.takeIf {
                        it.enabled && it.type == RemoteServerType.NAVIDROME_SUBSONIC && LibraryTransport.allowed(it)
                    }
                }.associateBy { it.id }
            }
            return state.copy(
                remoteServers = mapped,
                remoteTracksCache = state.remoteTracksCache.map(::track),
                queueTracks = state.queueTracks.map(::track),
                queueTrackKeys = state.queueTrackKeys.map(::text),
                currentTrackKey = state.currentTrackKey?.let(::text),
                favoriteKeys = state.favoriteKeys.mapTo(linkedSetOf(), ::text),
                pendingFavorites = state.pendingFavorites.mapKeys { text(it.key) },
                recentTrackKeys = state.recentTrackKeys.map(::text),
                listenCounts = state.listenCounts.mapKeys { text(it.key) },
                explicitOfflineTrackKeys = state.explicitOfflineTrackKeys.mapTo(linkedSetOf(), ::text),
                playlists = state.playlists.map {
                    it.copy(
                        id = text(it.id), name = text(it.name), sourceFormat = text(it.sourceFormat),
                        trackKeys = it.trackKeys.map(::text), importedTracks = it.importedTracks.map(::track),
                        unavailableTitles = it.unavailableTitles.entries.associate { (key, title) -> text(key) to text(title) }
                    )
                },
                detachedLibraries = state.detachedLibraries.map { library ->
                    library.copy(
                        serverId = text(library.serverId),
                        favoriteKeys = library.favoriteKeys.mapTo(linkedSetOf(), ::text),
                        pendingFavorites = library.pendingFavorites.mapKeys { text(it.key) },
                        recentTrackKeys = library.recentTrackKeys.map(::text),
                        listenCounts = library.listenCounts.mapKeys { text(it.key) },
                        explicitOfflineTrackKeys = library.explicitOfflineTrackKeys.mapTo(linkedSetOf(), ::text),
                        customLyricsByTrackKey = library.customLyricsByTrackKey.entries.associate { text(it.key) to secret(it.value) }
                    )
                },
                customLyricsByTrackKey = state.customLyricsByTrackKey.entries.associate { text(it.key) to text(it.value) },
                excludedFolders = state.excludedFolders.mapTo(linkedSetOf(), ::text),
                feedbackEndpointUrl = secret(state.feedbackEndpointUrl),
                cloudPortalConfig = state.cloudPortalConfig.copy(
                    libraryBaseUrl = secret(state.cloudPortalConfig.libraryBaseUrl),
                    libraryName = text(state.cloudPortalConfig.libraryName)
                )
            )
        }

        private fun track(t: Track): Track {
            val server = t.remoteServerId?.let(::text)
            val song = t.remoteSongId?.let(::text)
            val subsonic = t.sourceType == TrackSourceType.NAVIDROME_SUBSONIC && !server.isNullOrBlank()
            // Playback and downloads already resolve the URL against the current account and policy.
            // Keep a hierarchical URI for Android query access, with case-safe IDs for deduplication.
            val stream = if (subsonic && !song.isNullOrBlank()) {
                SubsonicProtocol.catalogStreamUri(server, song)
            } else uri(t.uri)
            return t.copy(
                id = text(t.id), title = text(t.title), artist = text(t.artist), album = text(t.album),
                uri = stream,
                artworkUri = t.artworkUri?.let { if (subsonic) cover(server, it) else uri(it) },
                sidecarLyricUri = t.sidecarLyricUri?.let(::uri),
                mimeType = t.mimeType?.let(::text), fileSuffix = t.fileSuffix?.let(::text),
                folderName = text(t.folderName), embeddedLyrics = t.embeddedLyrics?.let(::text),
                remoteServerId = server, remoteSongId = song, remoteAlbumId = t.remoteAlbumId?.let(::text),
                genre = text(t.genre)
            )
        }

        private fun cover(serverId: String, value: String): String = covers.getOrPut(serverId to value) {
            if (value.startsWith(COVER)) {
                val descriptor = value.removePrefix(COVER)
                val size = descriptor.substringBefore(':').toIntOrNull() ?: return@getOrPut secret(value)
                val id = text(descriptor.substringAfter(':'))
                val server = libraries[serverId] ?: return@getOrPut "${COVER}$size:$id"
                SubsonicProtocol.buildCoverArtUrl(server, id, size)
            } else {
                val url = if (input == null) value.toHttpUrlOrNull() else null
                val id = url?.queryParameter("id")
                if (url != null && id != null && url.encodedPath.endsWith("/rest/getCoverArt.view")) {
                    val size = url.queryParameter("size")?.toIntOrNull() ?: 600
                    "${COVER}$size:${text(id)}"
                } else uri(value)
            }
        }
    }
}
