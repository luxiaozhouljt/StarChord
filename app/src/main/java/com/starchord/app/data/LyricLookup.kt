package com.starchord.app.data

import com.starchord.app.core.model.ParsedLyrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.IOException

/** An empty fallback cannot prove the primary source was empty when that request failed. */
internal suspend fun resolveRemoteLyrics(
    sources: List<suspend () -> ParsedLyrics>,
    backoff: suspend () -> Unit = { delay(800) }
): ParsedLyrics {
    var failure: Exception? = null
    for (load in sources) {
        for (attempt in 0..1) {
            currentCoroutineContext().ensureActive()
            try {
                val lyrics = load()
                if (!lyrics.isEmpty) return lyrics
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: InputLimitExceeded) {
                throw e
            } catch (_: UnsupportedCatalogMethod) {
                break // Older servers can lack the structured lyrics endpoint.
            } catch (e: Exception) {
                val transient = when (e) {
                    is CatalogHttpException -> e.code == 408 || e.code in 500..599
                    else -> e is IOException
                }
                if (attempt == 0 && transient) {
                    backoff()
                } else {
                    failure = e
                    break
                }
            }
        }
    }
    failure?.let { throw it }
    return ParsedLyrics()
}
