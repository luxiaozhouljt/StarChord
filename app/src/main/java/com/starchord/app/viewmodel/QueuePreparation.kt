package com.starchord.app.viewmodel

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Prepare the immediate neighbours first. Only the player thread may apply the remaining ranges. */
internal class QueuePreparation(val size: Int, val index: Int) {
    init { require(index in 0 until size) }
    val deferred = size > 128
    val start = if (deferred) (index - 2).coerceAtLeast(0) else 0
    val end = if (deferred) (index + 4).coerceAtMost(size) else size
    val initial = start until end
    val activeSlot = index - start

    suspend fun <T> remaining(build: (Int) -> T): Pair<List<T>, List<T>> = withContext(Dispatchers.Default) {
        val context = currentCoroutineContext()
        fun prepare(range: IntRange) = range.map {
            context.ensureActive()
            build(it)
        }
        prepare(0 until start) to prepare(end until size)
    }
}
