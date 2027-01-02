package com.starchord.app.data

import com.starchord.app.core.portal.CloudPortalConfig
import org.junit.Assert.*
import org.junit.Test

class PortalFormTest {
    private val open = CloudPortalConfig("https://fixture.invalid", registrationEnabled = true)

    @Test fun registrationNeedsCurrentConfigForAConfirmedLibrary() {
        assertEquals(RegistrationState.LOADING, open.registrationState(true, true))
        assertEquals(RegistrationState.UNAVAILABLE, open.registrationState(false, false))
        assertEquals(RegistrationState.CLOSED, open.copy(registrationEnabled = false).registrationState(false, true))
        assertEquals(RegistrationState.UNAVAILABLE, open.copy(libraryBaseUrl = "").registrationState(false, true))
        assertEquals(RegistrationState.OPEN, open.registrationState(false, true))
    }

    @Test fun changedFormAndStaleRequestsCannotReplaceTheLatestResult() {
        val probe = FormProbe()
        val initial = probe.start()
        probe.discard()
        assertFalse(probe.accept(initial))
        val second = probe.start()
        val third = probe.start()
        assertFalse(probe.accept(second))
        assertTrue(probe.accept(third))
        assertFalse(probe.accept(third))
    }
}
