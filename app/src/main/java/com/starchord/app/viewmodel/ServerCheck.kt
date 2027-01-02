package com.starchord.app.viewmodel

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.remote.LibraryTransport
import com.starchord.app.data.ServerConnectionTestResult

internal fun shouldCheckServer(
    server: RemoteServerConfig,
    previous: ServerConnectionTestResult?,
    checking: Boolean,
    manual: Boolean,
    nowNanos: Long = System.nanoTime()
): Boolean {
    if (!server.enabled || !LibraryTransport.allowed(server) || checking) return false
    if (manual || previous == null) return true
    val ttl = if (previous.ok) 60_000_000_000L else 15_000_000_000L
    return nowNanos - previous.checkedAtNanos !in 0L until ttl
}
