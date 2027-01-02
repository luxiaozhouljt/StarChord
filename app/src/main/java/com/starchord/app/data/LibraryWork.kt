package com.starchord.app.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** Jobs that may publish a snapshot of an old library. Transitions and launches run on Main. */
internal class LibraryWork(private val scope: CoroutineScope) {
    private val active = ConcurrentHashMap.newKeySet<Job>()
    var revision = 0L
        private set
    var paused = false
        private set

    fun launch(block: suspend CoroutineScope.() -> Unit): Job {
        val job = scope.launch(start = CoroutineStart.LAZY, block = block)
        if (paused) {
            job.cancel()
        } else {
            active.add(job)
            job.invokeOnCompletion { active.remove(job) }
            job.start()
        }
        return job
    }

    suspend fun stop() {
        paused = true
        revision++
        val snapshot = active.toList()
        snapshot.forEach { it.cancel() }
        snapshot.joinAll()
    }

    fun resume() {
        paused = false
    }
}
