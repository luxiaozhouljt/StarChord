package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.remote.SubsonicProtocol
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FavoriteDeliveryTest {
    @Test fun httpSuccessRequiresProtocolAcknowledgement() {
        assertFalse(SubsonicProtocol.confirmsMutation("""{"subsonic-response":{"status":"failed"}}"""))
        assertFalse(SubsonicProtocol.confirmsMutation("oops"))
        assertFalse(SubsonicProtocol.confirmsMutation("""{"subsonic-response":{"status":"ok","error":{}}}"""))
        assertTrue(SubsonicProtocol.confirmsMutation("""{"subsonic-response":{"status":"ok"}}"""))
    }

    @Test fun interruptedOrReversedWritesSurviveAndRetryTheLastIntentOnly() = runBlocking {
        val server = RemoteServerConfig("a", "server", RemoteServerType.NAVIDROME_SUBSONIC, "https://fixture.invalid")
        val key = "NAVIDROME_SUBSONIC:a:x:y"
        val other = "NAVIDROME_SUBSONIC:b:x:y"
        var state = PersistedAppState(remoteServers = listOf(server), pendingFavorites = mapOf(key to true, other to true))
        val delivery = FavoriteDelivery()
        suspend fun flush(send: (Boolean) -> Boolean) = delivery.flush(server, { state }, { _, id, star ->
            assertEquals("x:y", id)
            send(star)
        }) { key, added -> state = state.ackFavorite(key, added) }
        assertFalse(flush { false })
        assertEquals(true, state.pendingFavorites[key])
        assertTrue(flush {
            state = state.copy(pendingFavorites = state.pendingFavorites + (key to false))
            true
        })
        assertEquals(false, state.pendingFavorites[key])
        assertTrue(flush { !it })
        assertEquals(mapOf(other to true), state.pendingFavorites)
    }
}
