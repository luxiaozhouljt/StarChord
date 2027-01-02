package com.starchord.app.viewmodel

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogPollTest {
    @Test fun failedSameVersionRetriesWithoutAdvancingOrBlockingOtherOwners() {
        val poll = CatalogPoll()
        assertTrue(poll.shouldSync("a", "1", 1))
        poll.committed("a", "1")
        assertFalse(poll.shouldSync("a", "1", 2))
        poll.failed("a", 3)
        assertFalse(poll.shouldSync("a", "1", 4))
        assertTrue(poll.shouldSync("b", "1", 4))
        assertTrue(poll.shouldSync("a", "1", 15003))
        poll.committed("a", "2")
        assertFalse(poll.shouldSync("a", "2", 15004))
        poll.remove("a")
        assertTrue(poll.shouldSync("a", "2", 15005))
    }
}
