package com.starchord.app.data

import com.starchord.app.core.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class LocalMusicScannerTest {
    private val song = Track("a", "Song", "Singer", "", "content://media/a", durationMs = 30_000)

    @Test fun deniedAccessAndMidScanRevocationNeverPublishAnEmptyOrPartialList() = runBlocking {
        assertEquals(ScanLocalResult.PermissionMissing,
            LocalMusicScanner.collectAudio({ false }, 0, emptySet()) { _, _ -> error("must not query") })
        var allowed = true
        assertEquals(ScanLocalResult.PermissionMissing,
            LocalMusicScanner.collectAudio({ allowed }, 0, emptySet()) { rows, _ ->
                rows += song
                allowed = false
            })
        assertEquals(ScanLocalResult.PermissionMissing,
            LocalMusicScanner.collectAudio({ true }, 0, emptySet()) { _, _ -> throw SecurityException() })
    }

    @Test fun failedOpenAndInterruptedTraversalAreDistinctAndWithholdRows() = runBlocking {
        assertEquals(ScanLocalResult.Failed,
            LocalMusicScanner.collectAudio({ true }, 0, emptySet()) { _, _ -> throw IOException() })
        assertEquals(ScanLocalResult.Partial,
            LocalMusicScanner.collectAudio({ true }, 0, emptySet()) { rows, _ ->
                rows += song
                throw IOException()
            })
    }

    @Test fun completeScanUsesFiltersAndAllowsATrulyEmptyResult() = runBlocking {
        val result = LocalMusicScanner.collectAudio({ true }, 5000, setOf("hidden")) { rows, folders ->
            rows += song
            rows += song.copy(id = "b", uri = "content://media/b", durationMs = 3000)
            rows += song.copy(id = "c", uri = "content://media/c", folderName = "Hidden")
            folders.addAll(listOf("Visible", "Hidden"))
        }
        assertEquals(ScanLocalResult.Complete(listOf(song), listOf("Hidden", "Visible")), result)
        assertEquals(ScanLocalResult.Complete(emptyList(), emptyList()),
            LocalMusicScanner.collectAudio({ true }, 0, emptySet()) { _, _ -> })
    }

    @Test fun cancellationIsNotAScanFailure() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                LocalMusicScanner.collectAudio({ true }, 0, emptySet()) { rows, _ ->
                    rows += song
                    throw CancellationException()
                }
            }
        }
    }
}
