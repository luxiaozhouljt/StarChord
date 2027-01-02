package com.starchord.app.data

import com.starchord.app.core.library.RequestSequenceGuard
import com.starchord.app.core.model.QueueState
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import java.lang.ref.WeakReference

/** The repository still verifies that an eligible tick changes position alone. */
internal class PlaybackWrite(
    val progressOnly: Boolean,
    apply: (PersistedAppState) -> PersistedAppState
) : (PersistedAppState) -> PersistedAppState by apply

/** Capture order on Main. Apply in the repository transaction, even when IO starts out of order. */
internal class PlaybackWrites {
    private val requests = RequestSequenceGuard()

    // Only touched by the serialized transform. Never retain a former account's queue.
    private var source = WeakReference<List<Track>>(null)
    private var keys = WeakReference<List<String>>(null)
    private var fallback = WeakReference<List<Track>>(null)

    fun capture(
        queue: QueueState,
        positionMs: Long,
        speed: Float,
        recents: List<String>,
        progressOnly: Boolean = false
    ): (PersistedAppState) -> PersistedAppState {
        val token = requests.nextToken()
        return PlaybackWrite(progressOnly) { current ->
            if (!requests.isCurrent(token)) return@PlaybackWrite current
            val reusable = queue.tracks === source.get() && current.queueTrackKeys === keys.get() &&
                current.queueTracks === fallback.get()
            val queueKeys = if (reusable) current.queueTrackKeys else queue.tracks.map { it.stableKey }
            val queueFallback = if (reusable) current.queueTracks else queue.tracks.filter {
                it.sourceType != TrackSourceType.NAVIDROME_SUBSONIC && it.sourceType != TrackSourceType.WEBDAV
            }
            if (!reusable) {
                source = WeakReference(queue.tracks)
                keys = WeakReference(queueKeys)
                fallback = WeakReference(queueFallback)
            }
            current.copy(
                queueTrackKeys = queueKeys,
                queueTracks = queueFallback,
                currentTrackKey = queue.currentTrack?.stableKey,
                lastPositionMs = positionMs,
                playbackMode = queue.mode,
                playbackSpeed = speed,
                recentTrackKeys = recents
            )
        }
    }
}
