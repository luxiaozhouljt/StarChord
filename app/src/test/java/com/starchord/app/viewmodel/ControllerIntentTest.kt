package com.starchord.app.viewmodel

import org.junit.Assert.*
import org.junit.Test

class ControllerIntentTest {
    private val pending = ControllerIntent()

    @Test fun lastSelectionWinsWithoutRestartingAnAlreadyPlayingSelection() {
        pending.select("a", true)
        pending.select("b", true)
        pending.select("b", true, resumeOnly = true)
        assertEquals(ControllerIntent.Action("b", true, false), pending.take("b"))
        assertNull(pending.take("b"))
        pending.select("b", true, resumeOnly = true)
        assertTrue(pending.take("b")!!.resumeOnly)
    }

    @Test fun pauseAndSeekBeforeAttachmentUseTheFinalDesiredState() {
        pending.toggle("a")
        pending.seek("a")
        pending.toggle("a")
        assertEquals(ControllerIntent.Action("a", false, false), pending.take("a"))
    }

    @Test fun accountChangeOrReplacedTrackCannotReplayOldIntent() {
        pending.select("a", true)
        assertNull(pending.take("b"))
        pending.toggle("a")
        pending.clear()
        assertNull(pending.take("a"))
    }
}
