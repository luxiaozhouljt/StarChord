package com.starchord.app.viewmodel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QueuePreparationTest {
    @Test fun edgeAndMiddleSelectionsKeepExactOrderWithoutRebuildingTheActiveSlot() = runBlocking {
        for (size in listOf(1, 128, 129, 500, 5000, 30000)) {
            for (index in setOf(0, size / 2, size - 1)) {
                val plan = QueuePreparation(size, index)
                val initial = plan.initial.toList()
                assertEquals(index, initial[plan.activeSlot])
                if (size > 128) assertTrue(initial.size <= 6)
                val (before, after) = plan.remaining { it }
                assertEquals((0 until size).toList(), before + initial + after)
            }
        }
    }

    @Test fun obsoletePreparationIsCancelledWithoutAnIncompleteTail() {
        assertThrows(CancellationException::class.java) {
            runBlocking { QueuePreparation(5000, 23).remaining { throw CancellationException() } }
        }
    }
}
