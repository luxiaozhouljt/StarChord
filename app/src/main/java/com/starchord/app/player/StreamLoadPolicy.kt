package com.starchord.app.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/** Leave interruptions and transient gateways to Media3, including range recovery after a partial read. */
@OptIn(UnstableApi::class)
internal object StreamLoadPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val http = loadErrorInfo.exception as? HttpDataSource.InvalidResponseCodeException
        if (http != null && !canRetryStream(http.responseCode, http.headerFields)) return C.TIME_UNSET
        return super.getRetryDelayMsFor(loadErrorInfo)
    }
}

internal fun canRetryStream(status: Int, headers: Map<String, List<String>>): Boolean = when (status) {
    400, 401, 403, 404, 405, 406, 410, 415, 422, 429, 501 -> false
    else -> headers.none { (name, values) ->
        name.equals("Retry-After", ignoreCase = true) && values.any { it != "0" }
    }
}
