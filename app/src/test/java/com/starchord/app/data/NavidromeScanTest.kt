package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.remote.SubsonicProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class NavidromeScanTest {
    private val server = RemoteServerConfig(
        "nav", "Fixture", RemoteServerType.NAVIDROME_SUBSONIC, "https://fixture.invalid", "user", "hidden"
    )
    private val rejected = """{"subsonic-response":{"status":"failed","error":{"code":40,"message":"hidden"}}}"""
    private val unsupported = """{"subsonic-response":{"status":"failed","error":{"code":30}}}"""
    private val noAlbums = ok(""""albumList2":{}""")
    private val albumList = ok(""""albumList2":{"album":[{"id":"a","songCount":1},{"id":"b","songCount":1}]}""")

    private fun ok(body: String) = """{"subsonic-response":{"status":"ok",$body}}"""
    private fun String.query(name: String) = substringAfter("&$name=").substringBefore('&')
    private fun songs(offset: Int, count: Int): String {
        val rows = (offset until offset + count).joinToString(",") { """{"id":"$it","title":"Same"}""" }
        return ok(""""searchResult3":{"song":[$rows]}""")
    }
    private fun album(id: String) = ok(""""album":{"id":"$id","song":[{"id":"song-$id"}]}""")
    private fun scan(get: suspend (String) -> String) = runBlocking { NavidromeScan.scan(server, get = get) }

    @Test fun catalogDefersSigningAndPlaybackUsesTheActivePolicyAndAccount() {
        val json = ok(""""searchResult3":{"song":[{"id":"a &/","coverArt":"front"},{"id":"b","coverArt":"front"}]}""")
        val page = scan { if (it.query("songOffset") == "0") json else songs(2, 0) } as CatalogResult.Complete
        val track = page.tracks.first()
        assertEquals("starchord-stream:/6e6176/6120262f", track.uri)
        assertEquals(SubsonicProtocol.buildCoverArtUrl(server, "front"), track.artworkUri)
        assertEquals(track.artworkUri, page.tracks.last().artworkUri)
        val next = server.copy(username = "next", password = "another")
        for (wifi in listOf(true, false)) {
            assertEquals(SubsonicProtocol.buildStreamUrl(next, "a &/", wifi, "fixed"),
                SubsonicProtocol.resolvePlaybackUri(track, listOf(next), wifi, "fixed"))
        }
        assertEquals("", SubsonicProtocol.resolvePlaybackUri(track, emptyList(), true))
    }

    @Test fun exactPageBoundaryOverlapsTheEndCheckButStillRequiresItToSucceed() = runBlocking {
        var checkingEnd = false
        val result = NavidromeScan.scan(server, expectedTrackCount = 1_000) { url ->
            when (url.query("songOffset").toInt()) {
                0 -> songs(0, 500)
                500 -> {
                    yield()
                    assertTrue("terminal page should be in flight", checkingEnd)
                    songs(500, 500)
                }
                1_000 -> {
                    checkingEnd = true
                    throw CatalogHttpException(502)
                }
                else -> error("past end")
            }
        }
        assertTrue(result is CatalogResult.Partial && "502" in result.reason)
    }

    @Test fun fullPagesOverlapWithinThreeRequestsAndMergeByOffsetPastTheHint() = runBlocking {
        var active = 0
        var peak = 0
        val finished = mutableListOf<Int>()
        val result = NavidromeScan.scan(server, expectedTrackCount = 2_500) { url ->
            val offset = url.query("songOffset").toInt()
            active++
            peak = maxOf(peak, active)
            if (offset > 0) assertTrue(0 in finished)
            repeat(if (offset == 500) 2 else 1) { yield() }
            active--
            finished.add(offset)
            songs(offset, minOf(500, 2_501 - offset))
        } as CatalogResult.Complete
        assertEquals(3, peak)
        assertTrue(finished.indexOf(1_000) < finished.indexOf(500))
        assertEquals(listOf(0, 500, 1_000, 1_500, 2_000, 2_500, 2_501), finished.sorted())
        assertEquals((0..2_500).map(Int::toString), result.tracks.map { it.remoteSongId })
    }

    @Test(timeout = 10_000) fun shortPageCancelsObsoleteOffsetsAndResumesFromActualRows() = runBlocking {
        var cancelled = false
        val result = NavidromeScan.scan(server, expectedTrackCount = 2_000) { url ->
            when (val offset = url.query("songOffset").toInt()) {
                0 -> songs(0, 500)
                500 -> {
                    yield()
                    songs(500, 2)
                }
                1_000 -> throw IOException("outside this library")
                1_500 -> try { awaitCancellation() } finally { cancelled = true }
                502 -> songs(502, 1)
                503 -> songs(503, 0)
                else -> throw AssertionError("unexpected offset $offset")
            }
        } as CatalogResult.Complete
        assertTrue(cancelled)
        assertEquals((0..502).map(Int::toString), result.tracks.map { it.remoteSongId })
    }

    @Test fun discardedPredictionsStillCountTowardsThePageBudget() = runBlocking {
        val sizes = mutableListOf<Int>()
        val result = NavidromeScan.scan(server, expectedTrackCount = Int.MAX_VALUE) { url ->
            val offset = url.query("songOffset").toInt()
            sizes.add(url.query("songCount").toInt())
            if (offset == 500) yield()
            songs(offset, if (offset == 0) 500 else 1)
        }
        assertTrue(result is CatalogResult.Partial)
        assertEquals(List(60) { 500 } + 1, sizes)
    }

    @Test fun aRequiredPrefetchedPageMustSucceedAndContainNewSongs() {
        fun withThirdPage(response: () -> String) = runBlocking {
            NavidromeScan.scan(server, expectedTrackCount = 2_000) { url ->
                when (val offset = url.query("songOffset").toInt()) {
                    0, 500 -> songs(offset, 500)
                    1_000 -> response()
                    else -> songs(offset, 0)
                }
            }
        }
        val failure = withThirdPage { throw CatalogHttpException(503) } as CatalogResult.Partial
        assertTrue("第 3 页" in failure.reason && "503" in failure.reason)
        assertTrue(withThirdPage { songs(499, 1) } is CatalogResult.Partial)
        assertThrows(CancellationException::class.java) {
            withThirdPage { throw CancellationException() }
        }
    }

    @Test fun firstPageFailuresNeverStartFallbackOrExposeServerData() {
        for (bad in listOf(rejected, "not json", """{"subsonic-response":{"status":"ok"}}""")) {
            val result = scan { url ->
                check("search3.view" in url)
                bad
            }
            assertTrue(result is CatalogResult.Failed)
            assertFalse((result as CatalogResult.Failed).reason.contains("hidden"))
        }
        val failed = scan { throw CatalogHttpException(503) } as CatalogResult.Failed
        assertTrue("503" in failed.reason)
    }

    @Test fun middleAndTerminalPageFailuresWithholdAllPreviouslyReadRows() {
        for (failureAt in listOf(500, 1000)) {
            val result = scan { url ->
                val offset = url.query("songOffset").toInt()
                if (offset < failureAt) songs(offset, 500)
                else if (failureAt == 500) rejected
                else throw IOException("hidden $url")
            }
            assertTrue(result is CatalogResult.Partial)
            assertFalse((result as CatalogResult.Partial).reason.contains("hidden"))
        }
    }

    @Test fun exactlyOneFullPageIsFollowedByAnEmptyPage() {
        val offsets = mutableListOf<Int>()
        val result = scan { url ->
            val offset = url.query("songOffset").toInt()
            offsets.add(offset)
            songs(offset, if (offset == 0) 500 else 0)
        } as CatalogResult.Complete
        assertEquals(listOf(0, 500), offsets)
        assertEquals(500, result.tracks.size)
        assertEquals("499", result.tracks.last().remoteSongId)
    }

    @Test fun shortPagesAreFollowedToTheActualEndOrAnExplicitFailure() {
        val offsets = mutableListOf<Int>()
        val complete = scan { url ->
            val offset = url.query("songOffset").toInt()
            offsets.add(offset)
            songs(offset, minOf(3, 5 - offset))
        } as CatalogResult.Complete
        assertEquals(listOf(0, 3, 5), offsets)
        assertEquals(5, complete.tracks.size)
        val failed = scan { url -> if (url.query("songOffset") == "0") songs(0, 2) else rejected }
        assertTrue(failed is CatalogResult.Partial)
    }

    @Test fun aServerReturningTinyPagesCannotBypassTheRequestBudget() {
        var calls = 0
        val result = scan { url ->
            calls++
            songs(url.query("songOffset").toInt(), 1)
        }
        assertEquals(61, calls)
        assertTrue(result is CatalogResult.Partial)
    }

    @Test fun exactLimitNeedsOneSuccessfulProbeAndOverflowCannotPublish() {
        for (total in listOf(30_000, 30_001)) {
            var calls = 0
            val result = scan { url ->
                calls++
                val offset = url.query("songOffset").toInt()
                val size = url.query("songCount").toInt()
                assertEquals(if (offset < 30_000) 500 else 1, size)
                songs(offset, minOf(total - offset, size))
            }
            assertEquals(61, calls)
            if (total == 30_000) assertEquals(total, (result as CatalogResult.Complete).tracks.size)
            else assertTrue(result is CatalogResult.Partial)
        }
    }

    @Test fun aRepeatedPageOrRowDoesNotSilentlyShrinkTheLibrary() {
        var calls = 0
        val duplicate = scan {
            calls++
            songs(0, 500)
        }
        assertEquals(2, calls)
        assertTrue(duplicate is CatalogResult.Partial)
        assertTrue(scan { ok(""""searchResult3":{"song":[{"id":"a"},{"id":"a"}]}""") } is CatalogResult.Partial)
    }

    @Test fun trueEmptyRequiresTheAlbumFallbackToCompleteToo() {
        val empty = scan { if ("search3.view" in it) songs(0, 0) else noAlbums }
        assertTrue((empty as CatalogResult.Complete).tracks.isEmpty())
        val refused = scan { if ("search3.view" in it) songs(0, 0) else rejected }
        assertTrue(refused is CatalogResult.Failed)
    }

    @Test fun anExplicitUnsupportedFirstSearchCanUseLegacyAlbumsButNotAfterReceivingSongs() {
        for (http in listOf(false, true)) {
            val result = scan { url ->
                when {
                    "search3.view" in url -> if (http) throw UnsupportedCatalogMethod() else unsupported
                    "getAlbumList2.view" in url -> if (url.query("offset") == "0") albumList else noAlbums
                    else -> album(url.query("id"))
                }
            } as CatalogResult.Complete
            assertEquals(listOf("song-a", "song-b"), result.tracks.map { it.remoteSongId })
        }
        val partial = scan { url ->
            check("search3.view" in url)
            if (url.query("songOffset") == "0") songs(0, 500) else unsupported
        }
        assertTrue(partial is CatalogResult.Partial)
    }

    @Test fun brokenDetailsCannotSkipAnAlbum() {
        for (http in listOf(false, true)) {
            val result = scan { url ->
                when {
                    "search3.view" in url -> songs(0, 0)
                    "getAlbumList2.view" in url -> if (url.query("offset") == "0") albumList else noAlbums
                    url.query("id") == "a" -> album("a")
                    http -> throw CatalogHttpException(503)
                    else -> rejected
                }
            }
            assertTrue(result is CatalogResult.Partial)
        }
    }

    @Test fun failedFinalAlbumListPageNeverStartsDetailDownloads() {
        val albums = (0 until 500).joinToString(",") { """{"id":"$it"}""" }
        val result = scan { url ->
            when {
                "search3.view" in url -> songs(0, 0)
                "getAlbumList2.view" !in url -> throw AssertionError("unexpected detail request")
                url.query("offset") == "0" -> ok(""""albumList2":{"album":[$albums]}""")
                else -> rejected
            }
        }
        assertTrue(result is CatalogResult.Partial)
    }

    @Test fun cancellationDuringEitherPathPropagates() {
        for (album in listOf(false, true)) {
            assertThrows(CancellationException::class.java) {
                scan { url ->
                    when {
                        !album -> throw CancellationException()
                        "search3.view" in url -> songs(0, 0)
                        "getAlbumList2.view" in url -> if (url.query("offset") == "0") albumList else noAlbums
                        else -> throw CancellationException()
                    }
                }
            }
        }
    }
}
