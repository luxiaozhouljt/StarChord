package com.starchord.app.viewmodel

import androidx.media3.common.PlaybackException

data class PlaybackErrorUi(val trackKey: String?, val title: String, val detail: String, val streamReadFailed: Boolean)

// Keep the failed player state for a manual retry, which rebuilds the queue using the new file.
internal val MusicUiState.visiblePlaybackError: PlaybackErrorUi?
    get() = playbackError?.takeIf {
        it.trackKey == currentTrack?.stableKey && !(it.streamReadFailed && it.trackKey in cachedTrackKeys)
    }

// Only bounded, known messages belong on screen. Exception text can contain a signed URL.
internal fun MusicUiState.playbackFailure(code: Int, status: Int?, offline: Boolean): PlaybackErrorUi {
    val key = currentTrack?.stableKey
    val streaming = currentTrack?.isRemoteStream == true && key !in cachedTrackKeys
    fun failure(title: String, detail: String, streamReadFailed: Boolean = false) =
        PlaybackErrorUi(key, title, detail, streamReadFailed)

    originalOffer?.let { return failure("${it.requestedKbps} kbps 暂不可用", "请重试或更换音质") }
    return when (code) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> when (status) {
            502 -> failure("网关错误 502", "请检查曲库转发", streaming)
            503, 504 -> failure("服务异常 $status", "请稍后重试", streaming)
            401, 403 -> failure("访问受限 $status", "请核对账号和权限", streaming)
            404 -> failure("找不到音频 404", "请重新同步曲库", streaming)
            else -> failure("音频请求失败", "请检查服务器", streaming)
        }
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            if (offline && streaming) failure("未连接网络", "联网后重试", true)
            else failure("连接失败", "请检查网络或服务器", streaming)
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> failure("无法读取音频", "请检查访问权限")
        PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> failure("连接被阻止", "请检查 HTTPS 设置", streaming)
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED ->
            if (streaming) failure("读取失败", "请检查曲库连接", true)
            else failure("读取失败", "请检查本地文件")
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE ->
            failure("无法解码音频", if (streaming) "请尝试其他音质" else "请检查文件格式")
        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED -> failure("音频输出失败", "请检查播放设备")
        else -> failure("播放失败", "请重试或切换歌曲")
    }
}
