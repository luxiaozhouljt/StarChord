package com.starchord.app.player

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import com.starchord.app.core.queue.StartupReserve

internal fun PlaybackAccess.needsOriginalBuffer(mediaId: String, key: String?, complete: Boolean) =
    permitsStreaming && !complete &&
        WebDavMediaRoute.subsonicCacheKey(key) == "$mediaId:raw"

/** Absorb network jitter without changing the stream, the read-ahead limit or local playback. */
@OptIn(UnstableApi::class)
internal class OriginalStreamLoadControl(private val access: () -> PlaybackAccess) : DefaultLoadControl() {
    private val reserve = StartupReserve()
    private val period = Timeline.Period()
    private val window = Timeline.Window()

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        if (!super.shouldStartPlayback(parameters)) return false
        val link = access()
        if (!link.permitsStreaming) return true
        val p = parameters
        val aheadUs = Util.getPlayoutDurationForMediaDuration(p.bufferedDurationUs, p.playbackSpeed)
        if (aheadUs >= 6_000_000L) return true

        val periodIndex = p.timeline.getIndexOfPeriod(p.mediaPeriodId.periodUid)
        if (periodIndex < 0) return true
        val index = p.timeline.getPeriod(periodIndex, period).windowIndex
        val item = p.timeline.getWindow(index, window).mediaItem
        val complete = item.mediaId in AudioCacheHolder.getCachedCompleteKeyMap()
        if (!link.needsOriginalBuffer(item.mediaId, item.localConfiguration?.customCacheKey, complete)) return true
        val bytes = getAllocator(p.playerId).totalBytesAllocated
        // Never wait on a full allocator. At 2x, even 6 seconds of high-rate PCM can exceed it.
        if (bytes >= DEFAULT_MIN_BUFFER_SIZE) return true
        // At least 1 MiB for the first four seconds signals a large stream or fast playback.
        if (p.rebuffering) return false
        if (bytes >= 1_048_576) return aheadUs >= 5_500_000L
        return aheadUs >= 4_000_000L ||
            reserve.canStartEarly(item.mediaId, SystemClock.elapsedRealtime(), aheadUs / 1_000)
    }
}
