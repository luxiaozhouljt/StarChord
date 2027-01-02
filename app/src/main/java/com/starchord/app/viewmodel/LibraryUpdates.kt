package com.starchord.app.viewmodel

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Network requests and MediaStore scans run outside this lock. A completed source acquires it
 * before reading the other sources, and releases it after the derived UI has been published.
 */
internal class LibraryUpdates(private val state: StateFlow<MusicUiState>) {
    private val mutex = Mutex()

    suspend fun publish(
        isCurrent: () -> Boolean = { true },
        apply: suspend (MusicUiState) -> Unit
    ) = mutex.withLock {
        if (isCurrent()) apply(state.value)
    }
}
