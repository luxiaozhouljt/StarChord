package com.starchord.app.data

import com.starchord.app.core.library.TrackLibraryEngine
import com.starchord.app.core.model.Track
import com.starchord.app.core.remote.WebDavDirectoryListing
import com.starchord.app.core.remote.WebDavListingLimitExceeded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.net.URI

/** Stage a breadth-first scan. Only draining the entire pending queue permits publication. */
internal object WebDavScan {
    private const val MAX_DEPTH = 4
    private const val MAX_DIRECTORIES = 100

    suspend fun scan(
        rootUrl: String,
        fetch: suspend (String) -> WebDavDirectoryListing
    ): CatalogResult {
        val context = currentCoroutineContext()
        val collected = mutableListOf<Track>()
        val pending = ArrayDeque<Pair<String, Int>>()
        // All URLs have passed WebDavScope. Compare decoded, case-sensitive paths to avoid
        // counting aliases, optional default ports, and links back to ancestors as new directories.
        val scheduled = mutableSetOf(URI(rootUrl).path.trimEnd('/'))
        pending.add(rootUrl to 0)
        while (pending.isNotEmpty()) {
            context.ensureActive()
            val (url, depth) = pending.removeFirst()
            val listing = try {
                fetch(url)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                context.ensureActive()
                val reason = when (failure) {
                    is InputLimitExceeded -> "响应超过大小上限"
                    is WebDavListingLimitExceeded -> "条目或层级超限"
                    is CatalogHttpException -> "请求失败（HTTP ${failure.code}）"
                    is IllegalArgumentException -> "响应无效或不完整"
                    else -> "读取失败"
                }
                return if (depth == 0) CatalogResult.Failed("WebDAV 根目录$reason")
                else CatalogResult.Partial("WebDAV 子目录$reason")
            }
            context.ensureActive()
            collected.addAll(listing.tracks)
            for (entry in listing.subdirectories) {
                if (!scheduled.add(URI(entry.absoluteUrl).path.trimEnd('/'))) continue
                if (depth >= MAX_DEPTH) return CatalogResult.Partial("WebDAV 子目录超过 $MAX_DEPTH 层，扫描未完成")
                if (scheduled.size > MAX_DIRECTORIES) {
                    return CatalogResult.Partial("WebDAV 目录超过 $MAX_DIRECTORIES 个（含根目录），扫描未完成")
                }
                pending.add((entry.absoluteUrl.trimEnd('/') + "/") to (depth + 1))
            }
        }
        val tracks = TrackLibraryEngine.deduplicate(collected)
        context.ensureActive()
        return CatalogResult.Complete(tracks)
    }
}
