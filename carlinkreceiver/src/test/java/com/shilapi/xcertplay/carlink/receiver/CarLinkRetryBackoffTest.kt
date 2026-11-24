package com.shilapi.xcertplay.carlink.receiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarLinkRetryBackoffTest {

    @Test
    fun followsExponentialScheduleCappedAt8Seconds() {
        val backoff = CarLinkRetryBackoff()

        assertTrue(backoff.isRetryable(CarLinkRetryBackoff.ERROR_P2P_BUSY))
        assertTrue(backoff.isRetryable(CarLinkRetryBackoff.ERROR_HANDSHAKE_TIMEOUT))
        assertTrue(backoff.isRetryable(CarLinkRetryBackoff.ERROR_CHANNEL_RESET))
        assertFalse(backoff.isRetryable(99999))

        assertEquals(1_200L, backoff.recordFailure(10003))
        assertEquals(2_400L, backoff.recordFailure(10006))
        assertEquals(4_800L, backoff.recordFailure(10008))
        assertEquals(8_000L, backoff.recordFailure(10003))
        assertEquals(8_000L, backoff.recordFailure(10006))
        assertEquals(5, backoff.attemptCount())
    }

    @Test
    fun returnsNullForNonRetryableErrorAndResetsCleanly() {
        val backoff = CarLinkRetryBackoff()
        assertEquals(1_200L, backoff.recordFailure(10003))
        assertNull(backoff.recordFailure(404))
        assertEquals(1, backoff.attemptCount())

        backoff.reset()
        assertEquals(0, backoff.attemptCount())
        assertEquals(1_200L, backoff.recordFailure(10008))
    }
}
