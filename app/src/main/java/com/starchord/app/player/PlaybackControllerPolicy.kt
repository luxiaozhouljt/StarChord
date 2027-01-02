package com.starchord.app.player

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommands
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

internal enum class ControllerAccess { APP, TRANSPORT, DENIED }

internal fun controllerAccess(
    appUid: Int,
    appPackage: String,
    uid: Int,
    packageName: String,
    packageVerified: Boolean,
    trusted: Boolean,
    notification: Boolean
): ControllerAccess {
    val own = uid >= 0 && uid == appUid && packageVerified && packageName == appPackage
    return when {
        own && !notification -> ControllerAccess.APP
        // System UI, headsets and trusted car controllers may use legacy sessions without a UID.
        own || trusted -> ControllerAccess.TRANSPORT
        else -> ControllerAccess.DENIED
    }
}

// The system notification controller also configures the shared platform session. Keep transport
// controls, but never allow an external controller to supply arbitrary items to the data source.
@OptIn(UnstableApi::class)
internal fun transportCommands() = intArrayOf(
    Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP,
    Player.COMMAND_SEEK_TO_DEFAULT_POSITION, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS,
    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT,
    Player.COMMAND_SEEK_TO_MEDIA_ITEM, Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD,
    Player.COMMAND_SET_SPEED_AND_PITCH, Player.COMMAND_SET_SHUFFLE_MODE, Player.COMMAND_SET_REPEAT_MODE,
    Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA,
    Player.COMMAND_GET_VOLUME, Player.COMMAND_GET_DEVICE_VOLUME, Player.COMMAND_SET_VOLUME,
    Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS, Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS
)

@OptIn(UnstableApi::class)
internal class PlaybackControllerPolicy(
    private val appUid: Int,
    private val appPackage: String
) : MediaSession.Callback {
    private fun access(controller: MediaSession.ControllerInfo, notification: Boolean) = controllerAccess(
        appUid, appPackage, controller.uid, controller.packageName, controller.isPackageNameVerified,
        controller.isTrusted, notification
    )

    // MediaSessionService routes media-button intents using a synthetic controller with uid -1.
    // Routing is not a grant. The session still checks every controller at connection time.
    fun canRoute(controller: MediaSession.ControllerInfo): Boolean =
        controller.uid < 0 || access(controller, notification = false) != ControllerAccess.DENIED

    override fun onConnectAsync(
        session: MediaSession,
        controller: MediaSession.ControllerInfo
    ): ListenableFuture<MediaSession.ConnectionResult> {
        val result = when (access(controller, session.isMediaNotificationController(controller))) {
            ControllerAccess.APP -> MediaSession.ConnectionResult.accept(
                MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS,
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
            )
            ControllerAccess.TRANSPORT -> MediaSession.ConnectionResult.accept(
                SessionCommands.EMPTY,
                Player.Commands.Builder().addAll(*transportCommands()).build()
            )
            ControllerAccess.DENIED -> MediaSession.ConnectionResult.reject()
        }
        return Futures.immediateFuture(result)
    }
}
