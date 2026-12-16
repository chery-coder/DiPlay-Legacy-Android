package com.shilapi.xcertplay

import com.shilapi.xcertplay.network.WirelessStartupFailure.FIRST_TCP_TIMEOUT
import com.shilapi.xcertplay.network.WirelessStartupFailure.HOTSPOT_NOT_READY
import org.junit.Assert.*
import org.junit.Test

class WirelessStartupRetryBudgetTest {
    @Test fun stopsAfterFiveRetriesWithExistingBackoff() {
        val budget = WirelessStartupRetryBudget()
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L), List(5) { budget.nextDelayMillis(FIRST_TCP_TIMEOUT) })
        assertNull(budget.nextDelayMillis(FIRST_TCP_TIMEOUT))
        assertEquals(5, budget.retries)
        budget.manualRetry()
        assertEquals(2_000L, budget.nextDelayMillis(FIRST_TCP_TIMEOUT))
    }

    @Test fun stableWirelessLossShortensOnlyTheIdleGapsEvenAcrossDuplicateTeardowns() {
        val budget = WirelessStartupRetryBudget()
        val session = Any()
        budget.firstFrame(session, 1_000, wireless = true)
        assertTrue(budget.resetIfStable(session, 61_000))
        assertTrue(budget.disconnected(70_000))
        // GitHub #1: session end, transport error and stack rebuild all
        // call disconnected(), including between the five failed attempts.
        val gaps = List(5) { attempt ->
            assertFalse(budget.disconnected(72_000L + attempt * 40_000L))
            budget.nextDelayMillis(FIRST_TCP_TIMEOUT)
        }
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 10_000L, 10_000L), gaps)
        assertNull(budget.nextDelayMillis(FIRST_TCP_TIMEOUT))
        budget.manualRetry()
        assertEquals(30_000L, List(5) { budget.nextDelayMillis(FIRST_TCP_TIMEOUT) }.last())
    }

    @Test fun wiredVideoShortSessionsAndHotspotReadinessKeepNormalBackoff() {
        fun loss(wireless: Boolean) = WirelessStartupRetryBudget().apply {
            firstFrame(Any(), 0, wireless)
            disconnected(60_000)
        }
        val wired = loss(wireless = false)
        assertEquals(30_000L, List(5) { wired.nextDelayMillis(FIRST_TCP_TIMEOUT) }.last())
        val hotspot = loss(wireless = true)
        assertEquals(30_000L, List(5) { hotspot.nextDelayMillis(HOTSPOT_NOT_READY) }.last())
        val short = loss(wireless = true)
        short.firstFrame(Any(), 70_000, wireless = true)
        assertFalse(short.disconnected(129_999))
        assertEquals(30_000L, List(5) { short.nextDelayMillis(FIRST_TCP_TIMEOUT) }.last())
    }

    @Test fun onlyContinuousVideoSessionResetsBudget() {
        val budget = WirelessStartupRetryBudget()
        budget.nextDelayMillis(FIRST_TCP_TIMEOUT)
        val one = Any()
        assertFalse(budget.resetIfStable(one, 120_000))
        assertTrue(budget.firstFrame(one, 100, wireless = true))
        assertFalse(budget.firstFrame(one, 200, wireless = true))
        assertFalse(budget.resetIfStable(one, 60_099))
        assertFalse(budget.disconnected(60_099))
        assertFalse(budget.resetIfStable(one, 60_100))
        val two = Any()
        assertTrue(budget.firstFrame(two, 70_000, wireless = true))
        assertFalse(budget.resetIfStable(one, 130_000))
        assertTrue(budget.resetIfStable(two, 130_000))
        assertEquals(0, budget.retries)
    }

    @Test fun stableSessionEndingResetsBudgetAtDisconnect() {
        // IKTCRS: the host's one-shot +60s check can miss its window; the
        // disconnect itself must settle a session that had been stable.
        val budget = WirelessStartupRetryBudget()
        budget.nextDelayMillis(FIRST_TCP_TIMEOUT)
        budget.nextDelayMillis(FIRST_TCP_TIMEOUT)
        assertEquals(2, budget.retries)
        val short = Any()
        assertTrue(budget.firstFrame(short, 1_000, wireless = true))
        // Ends before the stability window: nothing is earned back.
        assertFalse(budget.disconnected(30_000))
        assertEquals(2, budget.retries)
        val stable = Any()
        assertTrue(budget.firstFrame(stable, 100_000, wireless = true))
        // Ends after 60s of frames: budget restored without the timer.
        assertTrue(budget.disconnected(160_000))
        assertEquals(0, budget.retries)
        assertEquals(2_000L, budget.nextDelayMillis(FIRST_TCP_TIMEOUT))
    }
}
