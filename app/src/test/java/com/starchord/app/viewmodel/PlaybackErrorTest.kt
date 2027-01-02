package com.starchord.app.viewmodel

import androidx.media3.common.PlaybackException
import com.starchord.app.core.model.QueueState
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.player.OriginalQualityOffer
import com.starchord.app.player.StreamRecoveryState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackErrorTest {
    private val remote = Track("r", "Remote", "", "", "starchord-stream:/s/r",
        sourceType = TrackSourceType.NAVIDROME_SUBSONIC, remoteServerId = "s", remoteSongId = "r")
    private val local = Track("l", "Local", "", "", "content://local/l")
    private val state = MusicUiState(queueState = QueueState(listOf(remote, local), 0))
    private val complete = setOf(remote.stableKey)
    private val http = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
    private val network = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED

    @Test fun failedGatewayIdentifiesTheServerEvenIfConnectivityChanged() {
        val failure = state.playbackFailure(http, 502, offline = true)
        assertTrue("502" in failure.title && "转发" in failure.detail)
        assertTrue("权限" in state.playbackFailure(http, 403, false).detail)
        assertTrue("同步" in state.playbackFailure(http, 404, false).detail)
        assertTrue("502" !in state.playbackFailure(http, null, false).title)
    }

    @Test fun downloadOfThisTrackRetiresTheNetworkWarningButPreservesTheRetryIntent() {
        val failed = state.copy(playbackError = state.playbackFailure(network, null, true))
        assertEquals("未连接网络", failed.visiblePlaybackError?.title)
        assertNotNull(failed.copy(cachedTrackKeys = setOf(local.stableKey)).visiblePlaybackError)
        val downloaded = failed.copy(cachedTrackKeys = complete)
        assertNull(downloaded.visiblePlaybackError)
        assertNotNull(downloaded.playbackError)
        assertNull(failed.copy(queueState = state.queueState.copy(currentIndex = 1)).visiblePlaybackError)
    }

    @Test fun cachedLocalAndDecoderFailuresDoNotDisappearOnCacheUpdates() {
        val cached = state.copy(cachedTrackKeys = complete)
        val missing = cached.playbackFailure(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, null, true)
        assertNotNull(cached.copy(playbackError = missing).visiblePlaybackError)
        val decode = state.playbackFailure(PlaybackException.ERROR_CODE_DECODING_FAILED, null, true)
        assertNotNull(cached.copy(playbackError = decode).visiblePlaybackError)
        val localState = state.copy(queueState = state.queueState.copy(currentIndex = 1))
        val denied = localState.playbackFailure(PlaybackException.ERROR_CODE_IO_NO_PERMISSION, null, true)
        assertTrue("权限" in denied.detail && "网络" !in denied.title)
    }

    @Test fun originalOfferTakesPrecedenceAndNewTrackDoesNotInheritIt() {
        val offered = state.copy(
            recovery = StreamRecoveryState(offer = OriginalQualityOffer(remote.stableKey, 192)),
            remoteServers = listOf(RemoteServerConfig("s", "Test", RemoteServerType.NAVIDROME_SUBSONIC, "https://fixture.invalid"))
        )
        assertTrue("192" in offered.playbackFailure(http, 415, false).title)
        assertTrue("192" !in offered.copy(cachedTrackKeys = complete).playbackFailure(http, 415, false).title)
    }

    @Test fun unknownErrorsUseOnlyStaticUiText() {
        val failure = state.playbackFailure(Int.MAX_VALUE, 502, false)
        assertEquals("播放失败", failure.title)
        assertTrue("重试" in failure.detail)
    }
}
