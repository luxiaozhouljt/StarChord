package com.starchord.app.core.queue

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupReserveTest {
    private val reserve = StartupReserve()

    @Test fun sustainedDeliveryCanStartBeforeFourSeconds() {
        assertFalse(reserve.canStartEarly("a", 1000, 1000))
        assertFalse(reserve.canStartEarly("a", 1500, 1630))
        assertFalse(reserve.canStartEarly("a", 2000, 2250))
        assertTrue(reserve.canStartEarly("a", 2250, 2550))
    }

    @Test fun aFastBurstFollowedBySilenceNeverLooksLikeSustainedDelivery() {
        assertFalse(reserve.canStartEarly("a", 0, 1000))
        assertFalse(reserve.canStartEarly("a", 400, 2000))
        assertFalse(reserve.canStartEarly("a", 800, 3000))
        assertFalse(reserve.canStartEarly("a", 1250, 3000))
        assertFalse(reserve.canStartEarly("a", 5400, 3300))
    }

    @Test fun slowDeliveryTrackChangeAndSeekingDiscardTheEstimate() {
        for (i in 0L..4L) assertFalse(reserve.canStartEarly("a", i * 500, 1000 + i * 400))
        assertFalse(reserve.canStartEarly("b", 2250, 3500))
        assertFalse(reserve.canStartEarly("b", 2300, 1000))
        assertFalse(reserve.canStartEarly("b", 2700, 2800))
    }
}
