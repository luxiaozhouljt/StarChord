package com.starchord.app.player

import androidx.core.net.toUri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import com.starchord.app.core.model.TrackSourceType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Identity matters: an old dialog must not accept a later request, even for the same song.
class OriginalQualityOffer(val trackKey: String, val requestedKbps: Int)

data class StreamRecoveryState(
    val offer: OriginalQualityOffer? = null,
    val playingOriginalKey: String? = null
)

/** Runs on the service player's main thread, where the actual URI and HTTP error are available. */
@OptIn(UnstableApi::class)
internal class StreamRecovery : Player.Listener {
    private val mutableState = MutableStateFlow(StreamRecoveryState())
    val state = mutableState.asStateFlow()
    private var player: Player? = null
    private var failedItem: MediaItem? = null
    private var failedPosition = 0L
    private var previousItem: MediaItem? = null
    private val temporaryTag = Any()

    fun attach(target: Player?) {
        player?.removeListener(this)
        player = target
        previousItem = null
        failedItem = null
        mutableState.value = StreamRecoveryState()
        target?.addListener(this)
    }

    // MediaController can lose the nested HTTP exception. Match the service's current failure.
    fun httpStatus(error: PlaybackException, key: String?): Int? {
        if (error.errorCode != PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) return null
        error.responseStatus()?.let { return it }
        val current = player ?: return null
        if (key == null || current.currentMediaItem?.mediaId != key) return null
        return current.playerError?.takeIf {
            it.errorCode == error.errorCode && it.timestampMs == error.timestampMs
        }?.responseStatus()
    }

    override fun onPlayerError(error: PlaybackException) {
        val current = player ?: return
        val item = current.currentMediaItem ?: return
        if (!current.playWhenReady || !error.mayBeTranscodeFailure()) return
        val rate = item.transcodedRate() ?: return
        failedItem = item
        failedPosition = current.currentPosition.coerceAtLeast(0L)
        mutableState.value = StreamRecoveryState(offer = OriginalQualityOffer(item.mediaId, rate))
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_READY) {
            mutableState.value.offer?.let(::dismiss)
        }
    }

    fun dismiss(offer: OriginalQualityOffer) {
        if (mutableState.value.offer !== offer) return
        failedItem = null
        mutableState.value = StreamRecoveryState()
    }

    fun accept(offer: OriginalQualityOffer): Boolean {
        if (mutableState.value.offer !== offer) return false
        val current = player ?: return false
        val item = failedItem ?: return false
        dismiss(offer)
        if (current.currentMediaItem != item || current.playerError == null) return false
        val url = item.localConfiguration?.uri.toString().toHttpUrlOrNull() ?: return false
        val offsetSec = url.queryParameter("timeOffset")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val originalUrl = url.newBuilder()
            .setQueryParameter("format", "raw")
            .removeAllQueryParameters("maxBitRate")
            .removeAllQueryParameters("timeOffset")
            .build()
        val originalKey = WebDavMediaRoute.originalQualityKey(item.localConfiguration?.customCacheKey, item.mediaId)
            ?: return false
        val original = item.buildUpon()
            .setUri(originalUrl.toString().toUri())
            .setCustomCacheKey(originalKey)
            .setTag(temporaryTag)
            .build()
        // Restore the configured bitrate at the beginning, never at the failed seek offset.
        previousItem = item.withoutSeekOffset() ?: item
        mutableState.value = StreamRecoveryState(playingOriginalKey = item.mediaId)
        val index = current.currentMediaItemIndex
        current.replaceMediaItem(index, original)
        current.seekTo(index, failedPosition + offsetSec * 1000L)
        current.prepare()
        current.play()
        return true
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int
    ) {
        val index = oldPosition.mediaItemIndex
        if (!finishedPlaybackSlot(index, newPosition.mediaItemIndex, reason)) return
        val current = player ?: return
        val old = oldPosition.mediaItem ?: return
        // An account change or queue replacement may already have removed this exact slot.
        if (index !in 0 until current.mediaItemCount || current.getMediaItemAt(index) != old) return
        val replay = if (old.localConfiguration?.tag === temporaryTag) {
            val previous = previousItem ?: return
            previousItem = null
            mutableState.value = StreamRecoveryState()
            previous
        } else old.withoutSeekOffset() ?: return

        current.replaceMediaItem(index, replay)
        if (index == newPosition.mediaItemIndex) {
            // Natural repeat of one item. Respect the current pause state, including the sleep timer.
            current.seekTo(index, 0L)
        }
    }

    private fun MediaItem.withoutSeekOffset(): MediaItem? {
        if (mediaMetadata.extras?.getBoolean(ONLINE_TRANSCODE) != true) return null
        val config = localConfiguration ?: return null
        val replay = transcodeReplay(mediaId, config.uri.toString(), config.customCacheKey) ?: return null
        return buildUpon().setUri(replay.uri).setCustomCacheKey(replay.cacheKey).build()
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (mediaItem?.localConfiguration?.tag === temporaryTag) return
        failedItem = null
        mutableState.value = StreamRecoveryState()
        // Restore the old slot after a natural transition, including background playback.
        // Returning to it later must use the user's configured bitrate again.
        val old = previousItem ?: return
        previousItem = null
        val current = player ?: return
        val index = (0 until current.mediaItemCount).firstOrNull {
            current.getMediaItemAt(it).localConfiguration?.tag === temporaryTag
        } ?: return
        current.replaceMediaItem(index, old)
    }
}

internal const val ONLINE_TRANSCODE = "starchord.onlineTranscode"

internal fun finishedPlaybackSlot(from: Int, to: Int, reason: Int): Boolean = when (reason) {
    Player.DISCONTINUITY_REASON_AUTO_TRANSITION -> true
    Player.DISCONTINUITY_REASON_SEEK, Player.DISCONTINUITY_REASON_SKIP -> from != to
    else -> false
}

// Only a matched pair generated by AudioCacheHolder can be converted back into a full stream.
// Preserve the account handle, song, bitrate and authorization parameters without re-signing.
internal class TranscodeReplay(val uri: String, val cacheKey: String)

internal fun transcodeReplay(mediaId: String, uri: String, playbackKey: String?): TranscodeReplay? {
    val key = playbackKey ?: return null
    val cacheKey = WebDavMediaRoute.subsonicCacheKey(key) ?: return null
    if (!cacheKey.startsWith("$mediaId:mp3_") || "@t" !in cacheKey) return null
    val url = uri.toHttpUrlOrNull() ?: return null
    if (url.queryParameter("format") != "mp3") return null
    val rate = url.queryParameter("maxBitRate")?.toIntOrNull()?.takeIf { it > 0 } ?: return null
    val seconds = url.queryParameter("timeOffset")?.toIntOrNull()?.takeIf { it > 0 } ?: return null
    if (cacheKey != "$mediaId:mp3_$rate@t$seconds") return null
    if (WebDavMediaRoute.forPlayback(key, uri)?.client == null) return null
    val base = url.newBuilder().removeAllQueryParameters("timeOffset").build()
    return TranscodeReplay(base.toString(), key.removeSuffix("@t$seconds"))
}

internal fun MediaItem.transcodedRate(): Int? {
    if (mediaMetadata.extras?.getBoolean(ONLINE_TRANSCODE) != true) return null
    val config = localConfiguration ?: return null
    if (!mediaId.startsWith("${TrackSourceType.NAVIDROME_SUBSONIC}:")) return null
    if (config.uri.getQueryParameter("format") != "mp3") return null
    val kbps = config.uri.getQueryParameter("maxBitRate")?.toIntOrNull() ?: return null
    val cacheKey = WebDavMediaRoute.subsonicCacheKey(config.customCacheKey) ?: return null
    return kbps.takeIf {
        it > 0 && (cacheKey == "$mediaId:mp3_$it" || cacheKey.startsWith("$mediaId:mp3_$it@t"))
    }
}

@OptIn(UnstableApi::class)
private fun PlaybackException.responseStatus(): Int? = generateSequence(cause) { it.cause }
    .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode

private fun PlaybackException.mayBeTranscodeFailure(): Boolean = when (errorCode) {
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE -> true
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> responseStatus() in setOf(406, 415, 422, 500, 501)
    else -> false
}
