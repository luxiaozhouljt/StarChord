package com.starchord.app.data

import com.starchord.app.core.model.Track

/** Only test fixtures can seed a complete multi-owner state. Sync uses a one-owner ticket. */
internal suspend fun AppStateRepository.saveRemoteCatalog(tracks: List<Track>): Boolean {
    if (!isWritable) return false
    val loaded = loadWithMeta()
    return !loaded.status.readOnly && repairOnStartup(loaded.state, loaded.state, tracks)
}
