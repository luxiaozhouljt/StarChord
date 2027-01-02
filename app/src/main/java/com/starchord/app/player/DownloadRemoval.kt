package com.starchord.app.player

import com.starchord.app.core.model.Track

/** Match the visible library, the durable download list and the actual full-file index. */
internal fun removableDownloads(
    requested: Set<String>,
    visible: Set<String>,
    recorded: Set<String>,
    complete: Set<String>,
    protected: Set<String>,
    findTrack: (String) -> Track?,
    accessible: (Track) -> Boolean
): Set<String> = requested.filterTo(linkedSetOf()) { key ->
    val track = findTrack(key)
    key !in protected && key in visible && key in recorded && key in complete &&
        track != null && track.isRemoteStream && track.stableKey == key && accessible(track)
}

/** Scan SimpleCache once, matching exact owners even when song IDs share a prefix. */
internal fun removeDownloadFiles(
    selected: Set<String>,
    resources: Iterable<String>,
    skip: (String) -> Boolean = { false },
    remove: (String) -> Boolean
): Set<String> {
    val failed = mutableSetOf<String>()
    for (resource in resources) {
        val owner = offlineBaseKey(resource) ?: continue
        if (owner in selected && !skip(owner) && !remove(resource)) failed.add(owner)
    }
    return failed
}

internal fun downloadRemovalMessage(total: Int, selected: Int, failed: Int): String {
    if (selected == 0) return "已跳过正在播放、下载中或已失效的歌曲"
    return buildList {
        if (selected > failed) add("已删除 ${selected - failed} 首下载歌曲")
        if (failed > 0) add("$failed 首清理失败")
        if (total > selected) add("跳过 ${total - selected} 首占用或失效歌曲")
    }.joinToString("，")
}
