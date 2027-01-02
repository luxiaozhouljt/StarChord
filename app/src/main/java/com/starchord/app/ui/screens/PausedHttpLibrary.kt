package com.starchord.app.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.Track
import com.starchord.app.core.portal.PortalProtocol
import com.starchord.app.core.remote.LibraryTransport
import com.starchord.app.viewmodel.MusicUiState

internal val RemoteServerConfig.needsLocalHttpConsent: Boolean
    get() = !allowLocalHttp && !isManagedCloud && id != PortalProtocol.BUILTIN_CLOUD_SERVER_ID &&
        LibraryTransport.isLocalHttp(baseUrl)

internal fun pausedHttpTrackCount(servers: List<RemoteServerConfig>, tracks: List<Track>): Int {
    val paused = servers.filter { it.needsLocalHttpConsent }.mapTo(mutableSetOf()) { it.id }
    return if (paused.isEmpty()) 0 else tracks.count { it.remoteServerId in paused }
}

@Composable
internal fun MusicUiState.pausedHttpNotice(): String? = remember(remoteServers, remoteTracks) {
    val count = pausedHttpTrackCount(remoteServers, remoteTracks)
    if (count == 0) null else "本机仍保留 $count 首歌曲的记录。这些歌暂不计入曲库、歌单和收藏。"
}

internal const val PAUSED_HTTP_TITLE = "内网 HTTP 曲库已停用"
internal const val REVIEW_LIBRARY_SETTINGS = "查看曲库设置"
