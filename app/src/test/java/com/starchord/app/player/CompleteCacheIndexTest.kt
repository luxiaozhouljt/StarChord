package com.starchord.app.player

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.data.RemoteAuthRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompleteCacheIndexTest {
    private val index = CompleteCacheIndex()
    private val base = "NAVIDROME_SUBSONIC:server:song"
    private val raw = "$base:raw"
    private val mp3 = "$base:mp3_192"

    @Test fun actualEvictionFallsBackToCompleteVariantButAnOrdinaryReadLeavesItAlone() {
        assertTrue(index.refresh { listOf(mp3, raw) })
        val version = index.version.value
        assertTrue(index.isReadable(raw) { true })
        assertEquals(version, index.version.value)
        index.removed(raw)
        assertEquals(mp3, index.selected[base])
        assertTrue(index.version.value > version)
        assertFalse(index.isReadable(raw) { error("must not read incomplete file") })
        assertTrue(index.isReadable(mp3) { true })
        index.removed(mp3)
        assertFalse(base in index.selected)
    }

    @Test fun changingQualityDuringEvictionPreservesTheNewCompleteKey() {
        index.add(mp3)
        index.add(raw)
        index.removed(mp3)
        assertEquals(raw, index.selected[base])
        assertFalse(index.isReadable(raw) { false })
        assertTrue(index.selected.isEmpty())
    }

    @Test fun staleFullScanCannotRestoreRemovedBytesOrUndoANewCommit() {
        index.add(raw)
        assertFalse(index.refresh {
            index.removed(raw)
            index.add(mp3)
            listOf(raw)
        })
        assertEquals(mapOf(base to mp3), index.selected)
    }

    @Test fun suffixesDoNotRepresentWholeSongsAndOtherOwnersStayDistinct() {
        val song = "NAVIDROME_SUBSONIC:server:raw"
        val dav = "WEBDAV:dav_id_001:abc"
        val other = "NAVIDROME_SUBSONIC:other:song"
        index.refresh { listOf("$mp3@t45", song, dav, "$other:mp3_128") }
        assertNull(index.selected[base])
        assertEquals(song, index.selected[song])
        assertEquals(dav, index.selected[dav])
        assertEquals("$other:mp3_128", index.selected[other])
        assertNull(offlineBaseKey("$mp3@t45"))
    }

    @Test fun replacementOnlyTargetsKnownCompleteVariantsForThisExactSong() {
        val replacement = "$base:mp3_128"
        val oldUnknown = "$base:mp3_96"
        val other = "$base:another:raw"
        index.refresh { listOf(base, raw, mp3, oldUnknown, other) }
        assertTrue(index.replaceable(base, replacement).isEmpty())
        index.add(replacement)
        assertEquals(setOf(mp3, raw), index.replaceable(base, replacement).toSet())
        assertTrue(index.replaceable(base, oldUnknown).isEmpty())
        index.removed(replacement)
        assertTrue(index.replaceable(base, replacement).isEmpty())
    }

    @Test fun anEvictedTrackUsesTheCurrentNetworkPolicyAndRestoresServerSeeking() {
        val server = RemoteServerConfig("server", "fixture", RemoteServerType.NAVIDROME_SUBSONIC,
            "https://fixture.invalid", "test", "fixture")
        val track = Track("song", "Song", "Author", "Album", "",
            sourceType = TrackSourceType.NAVIDROME_SUBSONIC, remoteServerId = server.id, remoteSongId = "song")
        val owners = listOf(server)
        RemoteAuthRegistry.updateServers(owners)
        try {
            index.add(raw)
            assertTrue(AudioCacheHolder.resolveStreamSpecFast(track, owners, false, index.selected).isAlreadyCached)
            index.removed(raw)
            val next = AudioCacheHolder.resolveStreamSpecFast(track, owners, false, index.selected, 27)
            assertFalse(next.isAlreadyCached)
            assertEquals("$mp3@t27", next.cacheKey)
            assertTrue("timeOffset=27" in next.uri)
            val wifi = AudioCacheHolder.resolveStreamSpecFast(track, owners, true, index.selected, 27)
            assertEquals(raw, wifi.cacheKey)
            assertFalse("timeOffset" in wifi.uri)
        } finally {
            RemoteAuthRegistry.updateServers(emptyList())
        }
    }
}
