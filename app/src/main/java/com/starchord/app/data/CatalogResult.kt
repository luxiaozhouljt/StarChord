package com.starchord.app.data

import com.starchord.app.core.model.Track
import com.starchord.app.core.remote.SubsonicScanStatus
import java.io.IOException

/** Only a complete scan has a track list. Coroutine cancellation is propagated separately. */
internal sealed interface CatalogResult {
    data class Complete(val tracks: List<Track>, val verifiedVersion: String? = null) : CatalogResult
    data class Partial(val reason: String) : CatalogResult
    data class Failed(val reason: String) : CatalogResult
}

internal class CatalogHttpException(val code: Int) : IOException("HTTP $code")

/** Servers without scan status still use protocol-level completeness checks. */
internal fun CatalogResult.checkScanWindow(
    before: SubsonicScanStatus?,
    after: SubsonicScanStatus?
): CatalogResult = when {
    this !is CatalogResult.Complete -> this
    before?.scanning == true || after?.scanning == true ->
        CatalogResult.Partial("服务器正在扫描，请稍后重试")
    before?.scanFailed == true || after?.scanFailed == true ->
        CatalogResult.Partial("服务器上次扫描失败，请检查曲库")
    (before == null) != (after == null) ->
        CatalogResult.Partial("无法核对同步前后的目录版本，请重试")
    before != null && before.catalogVersionKey != after?.catalogVersionKey ->
        CatalogResult.Partial("同步期间目录发生变化，请重试")
    else -> copy(verifiedVersion = after?.reusableVersion(tracks.size))
}
