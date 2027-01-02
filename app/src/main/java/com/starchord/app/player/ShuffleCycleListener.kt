package com.starchord.app.player

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.starchord.app.core.queue.PlaybackQueueEngine

/** Runs in the service so a background queue keeps rotating without a ViewModel. */
@OptIn(UnstableApi::class)
internal class ShuffleCycleListener : Player.Listener {
    private val engine = PlaybackQueueEngine()
    private var wrappedFrom = -1

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int
    ) {
        val advanced = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION ||
            reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SKIP
        wrappedFrom = if (advanced && newPosition.mediaItemIndex == 0) oldPosition.mediaItemIndex else -1
    }

    // Run after the per-event callbacks that restore the previous slot's base stream URL.
    override fun onEvents(player: Player, events: Player.Events) {
        val size = player.mediaItemCount
        val crossedBoundary = wrappedFrom == size - 1
        wrappedFrom = -1
        if (!events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) || size < 3 ||
            !PlaybackServiceBridge.shuffleEnabled || player.shuffleModeEnabled ||
            player.repeatMode != Player.REPEAT_MODE_ALL
        ) return

        when (player.currentMediaItemIndex) {
            size - 1 -> {
                // Move one completed slot before automatic preloading. Keep the live slot intact.
                player.moveMediaItem(engine.nextShuffleSlot(size), 0)
            }
            0 -> if (crossedBoundary) {
                val order = engine.shuffledTail(size)
                if (order.indices.any { order[it] != it + 1 }) {
                    player.replaceMediaItems(1, size, order.map { player.getMediaItemAt(it) })
                }
            }
        }
    }
}
