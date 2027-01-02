package com.starchord.app.player

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class PlaybackControllerPolicyTest {
    private fun access(
        uid: Int = 42,
        name: String = "fixture",
        verified: Boolean = true,
        trusted: Boolean = false,
        notification: Boolean = false
    ) = controllerAccess(42, "fixture", uid, name, verified, trusted, notification)

    @Test fun onlyOurVerifiedControllerCanReplaceThePlaybackQueue() {
        assertEquals(ControllerAccess.APP, access())
        assertEquals(ControllerAccess.DENIED, access(verified = false))
        assertEquals(ControllerAccess.DENIED, access(uid = 43))
        assertEquals(ControllerAccess.DENIED, access(name = "other"))
        assertEquals(ControllerAccess.TRANSPORT, access(name = "other", trusted = true))
    }

    @Test fun notificationGetsTransportAndAHintAloneIsNotAnIdentity() {
        assertEquals(ControllerAccess.TRANSPORT, access(notification = true))
        assertEquals(ControllerAccess.DENIED, access(uid = 99, notification = true))
        assertEquals(ControllerAccess.DENIED, access(verified = false, notification = true))
    }

    @Test fun trustedPlatformControllersWorkEvenWithoutLegacyPackageVerification() {
        for (name in listOf("com.android.systemui", "com.android.bluetooth", "com.android.car.media", "other")) {
            assertEquals(ControllerAccess.TRANSPORT, access(uid = 1000, name = name, trusted = true))
            assertEquals(ControllerAccess.DENIED, access(uid = 99, name = name))
        }
        assertEquals(ControllerAccess.TRANSPORT, access(uid = -1, verified = false, trusted = true))
        assertEquals(ControllerAccess.DENIED, access(uid = -1, verified = false))
    }

    @Test fun transportCanSeekAndSkipButCannotSupplyUrisOrChangeAudioRouting() {
        val available = transportCommands().toSet()
        for (command in listOf(
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_METADATA, Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_STOP, Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
        )) assertTrue(command in available)
        for (command in listOf(
            Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS, Player.COMMAND_SET_PLAYLIST_METADATA,
            Player.COMMAND_SET_AUDIO_ATTRIBUTES, Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS,
            Player.COMMAND_SET_VIDEO_SURFACE, Player.COMMAND_RELEASE
        )) assertFalse(command in available)
    }
}
