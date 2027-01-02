package com.starchord.app.player

import org.junit.Assert.*
import org.junit.Test

class ListenSessionTest {
    @Test fun pausedAndBufferingTimeIsExcludedAndResumeDoesNotDoubleCount() {
        val session = ListenSession()
        assertEquals(5000L, session.update("a", true, 0))
        assertNull(session.update("a", false, 2300))
        assertFalse(session.claim("a", 52700))
        assertEquals(2700L, session.update("a", true, 50000))
        assertFalse(session.claim("a", 52699))
        assertEquals(0L, session.update("a", true, 52700))
        assertTrue(session.claim("a", 52700))
        assertFalse(session.claim("a", 52700))
        assertNull(session.update("a", false, 53000))
        assertNull(session.update("a", true, 56000))
    }

    @Test fun skipsOldTimerAndCountsNaturalRepeatAsANewPass() {
        val session = ListenSession()
        session.update("a", true, 0)
        assertEquals(5000L, session.update("b", true, 3000))
        assertFalse(session.claim("a", 52700))
        assertTrue(session.claim("b", 8000))
        assertNull(session.update("b", true, 9000))
        assertEquals(5000L, session.update("b", true, 14000, newPass = true))
        assertTrue(session.claim("b", 19000))
        assertNull(session.update(null, false, 20000))
        assertFalse(session.claim("b", 19000))
    }
}
