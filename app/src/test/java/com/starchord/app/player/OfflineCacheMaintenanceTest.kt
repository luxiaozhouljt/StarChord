package com.starchord.app.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineCacheMaintenanceTest {
    private val maintenance = OfflineCacheMaintenance()

    @Test fun emptyOrAmbiguousStateNeverPrunesAudio() {
        maintenance.cleanIfIdle(emptySet()) { error("Missing keys must not touch the cache") }
        val keys = setOf("other")
        assertFalse(maintenance.canPrune("song", keys, length = -1, cached = 80))
        assertFalse(maintenance.canPrune("song", keys, length = 100, cached = 100))
        assertFalse(maintenance.canPrune("song", keys, length = 100, cached = 0))
        assertTrue(maintenance.canPrune("song", keys, length = 100, cached = 80))
    }

    @Test fun verifiedKeysProtectEveryQualityVariant() {
        val key = "NAVIDROME_SUBSONIC:server:song"
        val keys = setOf(key)
        for (variant in listOf(key, "$key:raw", "$key:mp3_192")) {
            assertFalse(maintenance.canPrune(variant, keys, length = 100, cached = 80))
        }
        assertFalse(maintenance.canPrune("$key:raw", setOf("$key:raw"), length = 100, cached = 80))
    }

    @Test fun pruningSkipsBusyWriterWithoutWaitingForItsStateCommit() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val allowCommit = CompletableDeferred<Unit>()
        val download = launch {
            maintenance.download {
                started.complete(Unit)
                allowCommit.await()
            }
        }
        started.await()
        try {
            maintenance.cleanIfIdle(setOf("prior")) { error("Cannot prune during download") }
        } finally {
            allowCommit.complete(Unit)
        }
        download.join()
        var ran = false
        maintenance.cleanIfIdle(setOf("prior", "new")) { ran = true }
        assertTrue(ran)
    }
}
