package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.Track
import com.starchord.app.core.remote.SearchUnavailableException
import com.starchord.app.core.remote.SubsonicAlbumHeader
import com.starchord.app.core.remote.SubsonicProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import java.io.IOException

internal class UnsupportedCatalogMethod : IOException()

/** A scan owns its staging lists. Incomplete results never expose a candidate catalog. */
internal object NavidromeScan {
    private const val PAGE_SIZE = 500
    private const val MAX_PAGES = 60
    private const val LIMIT = PAGE_SIZE * MAX_PAGES
    private const val SEARCH_WINDOW = 3
    private const val ALBUM_BATCH_SIZE = 6

    suspend fun scan(
        server: RemoteServerConfig,
        expectedTrackCount: Int? = null,
        get: suspend (String) -> String
    ): CatalogResult = Scan(server, expectedTrackCount, get).run()

    private class Incomplete(val reason: String) : Exception()

    private class Scan(
        private val server: RemoteServerConfig,
        private val expectedTrackCount: Int?,
        private val get: suspend (String) -> String
    ) {
        private var stage = "曲目列表"
        private var hasRows = false

        suspend fun run(): CatalogResult = try {
            val songs = pages("曲目", { it.remoteSongId!! }, expectedTrackCount, ::search)
            // Some legacy servers do not implement empty-query search. Confirm an empty
            // library via the album API rather than treating an absent search result as proof.
            val tracks = songs.ifEmpty { scanAlbums() }
            currentCoroutineContext().ensureActive()
            CatalogResult.Complete(tracks)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            when (error) {
                is Incomplete -> CatalogResult.Partial(error.reason)
                else -> {
                    val reason = when (error) {
                        is InputLimitExceeded -> "$stage 响应超过大小上限"
                        is CatalogHttpException -> "$stage 请求失败（HTTP ${error.code}）"
                        is IOException -> "$stage 请求失败，请检查网络和服务状态"
                        else -> "$stage 响应无效或不完整"
                    }
                    if (hasRows) CatalogResult.Partial(reason) else CatalogResult.Failed(reason)
                }
            }
        }

        private suspend fun <T> pages(
            label: String,
            id: (T) -> String,
            expectedRows: Int? = null,
            fetch: suspend (offset: Int, count: Int) -> List<T>
        ): List<T> = supervisorScope {
            val rows = ArrayList<T>()
            val seen = HashSet<String>()
            val pending = ArrayDeque<Deferred<List<T>>>()
            var prefetchUntil = expectedRows ?: 0
            var pagesLeft = MAX_PAGES
            for (index in 0..MAX_PAGES) {
                currentCoroutineContext().ensureActive()
                // Scan status is only a scheduling hint. Wait for a full first page and
                // consume in order so a speculative failure only matters at a valid offset.
                while (rows.isNotEmpty() && pagesLeft > 0 && pending.size < SEARCH_WINDOW) {
                    val offset = rows.size + pending.size * PAGE_SIZE
                    // Include the expected terminal page when the count is an exact multiple.
                    // Its response still has to be consumed and validated in order.
                    if (offset > prefetchUntil) break
                    pending.addLast(async { fetch(offset, PAGE_SIZE) })
                    pagesLeft--
                }
                val atLimit = pagesLeft == 0 && pending.isEmpty()
                val size = if (atLimit) 1 else PAGE_SIZE
                stage = if (atLimit) "${label}上限检查" else "${label}第 ${index + 1} 页"
                val page = if (pending.isNotEmpty()) pending.removeFirst().await() else {
                    if (!atLimit) pagesLeft--
                    fetch(rows.size, size)
                }
                if (page.size < PAGE_SIZE) {
                    // Capped pages invalidate predicted offsets. Stay serial from the
                    // actual row count and keep discarded requests in the original budget.
                    pending.forEach { it.cancel() }
                    pending.clear()
                    prefetchUntil = 0
                    if (page.isEmpty()) return@supervisorScope rows
                }
                if (atLimit) {
                    val cap = if (rows.size == LIMIT) "$LIMIT 条" else "$MAX_PAGES 页"
                    throw Incomplete("${label}超过 $cap 同步上限")
                }
                if (page.size > size) throw Incomplete("${label}返回数量超出分页范围")
                for (row in page) {
                    if (!seen.add(id(row))) throw Incomplete("${label}标识重复，目录可能已发生变化")
                    rows.add(row)
                }
                hasRows = true
            }
            error("Limit check must terminate the scan")
        }

        private suspend fun search(offset: Int, count: Int): List<Track> {
            val url = SubsonicProtocol.buildEndpointUrl(
                server, "search3.view", mapOf(
                    "query" to "", "songCount" to count.toString(), "songOffset" to offset.toString(),
                    "albumCount" to "0", "artistCount" to "0"
                )
            )
            return try {
                SubsonicProtocol.parseSearchSongs(get(url), server)
            } catch (unsupported: UnsupportedCatalogMethod) {
                if (offset != 0) throw unsupported
                emptyList()
            } catch (unsupported: SearchUnavailableException) {
                if (offset != 0) throw unsupported
                emptyList()
            }
        }

        private suspend fun scanAlbums(): List<Track> {
            val albums = pages("专辑", SubsonicAlbumHeader::id) { offset, size ->
                val url = SubsonicProtocol.buildEndpointUrl(
                    server, "getAlbumList2.view", mapOf(
                        "type" to "alphabeticalByName", "size" to size.toString(), "offset" to offset.toString()
                    )
                )
                SubsonicProtocol.parseAlbumList(get(url))
            }
            stage = "专辑详情"
            val songs = ArrayList<Track>()
            val seen = hashSetOf<String>()
            // Bound both live requests and allocated coroutines. Propagate any detail failure
            // to the scan, canceling siblings instead of dropping just that album.
            for (batch in albums.chunked(ALBUM_BATCH_SIZE)) {
                currentCoroutineContext().ensureActive()
                val details = coroutineScope {
                    batch.map { album ->
                        async {
                            val url = SubsonicProtocol.buildEndpointUrl(
                                server, "getAlbum.view", mapOf("id" to album.id)
                            )
                            SubsonicProtocol.parseAlbumTracks(get(url), server, expectedAlbum = album)
                        }
                    }.awaitAll()
                }
                for (tracks in details) {
                    if (tracks.size > LIMIT - songs.size) throw Incomplete("曲目超过 $LIMIT 条同步上限")
                    for (song in tracks) {
                        if (!seen.add(song.remoteSongId!!)) throw Incomplete("专辑中的曲目标识重复")
                        songs.add(song)
                    }
                }
            }
            return songs
        }
    }
}
