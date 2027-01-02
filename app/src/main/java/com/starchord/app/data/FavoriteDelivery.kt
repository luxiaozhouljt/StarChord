package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.TrackSourceType
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/** Each server drains a snapshot in order. Re-read the latest intent before every request.
 * A failed request remains durable and will be retried on a later poll or manual sync. */
internal class FavoriteDelivery {
    private val locks = ConcurrentHashMap<String, Mutex>()

    suspend fun flush(
        server: RemoteServerConfig,
        current: () -> PersistedAppState,
        send: suspend (RemoteServerConfig, String, Boolean) -> Boolean,
        acknowledge: suspend (String, Boolean) -> Unit
    ): Boolean {
        if (!server.enabled || server.type != RemoteServerType.NAVIDROME_SUBSONIC) return true
        val prefix = "${TrackSourceType.NAVIDROME_SUBSONIC.name}:${server.id}:"
        return locks.getOrPut(server.id) { Mutex() }.withLock {
            for (key in current().pendingFavorites.keys) {
                if (!key.startsWith(prefix)) continue
                val latest = current()
                val target = latest.pendingFavorites[key] ?: continue
                if (server !in latest.remoteServers) return@withLock false
                if (!send(server, key.removePrefix(prefix), target)) return@withLock false
                acknowledge(key, target)
            }
            true
        }
    }
}
