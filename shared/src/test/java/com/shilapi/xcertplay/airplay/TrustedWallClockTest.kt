package com.shilapi.xcertplay.airplay

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class TrustedWallClockTest {
    @After fun tearDown() {
        TrustedWallClock.resetForTests()
    }

    @Test fun usesSystemClockWhenAlreadyPlausible() {
        val realNow = 1_797_698_280_000L // 2026-12-19T16:38:00Z
        TrustedWallClock.resetForTests(systemClock = { realNow }, monoClock = { 10_000_000_000L })
        TrustedWallClock.recordExternalEpochMillis(realNow + 60_000L, "airplay-ntp")
        assertEquals(realNow, TrustedWallClock.currentTimeMillis())
    }

    @Test fun fallsBackToAnchoredExternalTimeWhenHeadUnitClockResetsTo2010() {
        val unsynced2010 = 1_262_304_000_000L // 2010-01-01T00:00:00Z (08:00 UTC+8)
        var monoNs = 5_000_000_000L
        var notifications = 0
        TrustedWallClock.resetForTests(systemClock = { unsynced2010 }, monoClock = { monoNs })
        TrustedWallClock.addListener { notifications++ }

        val phoneNow = 1_797_698_280_000L // 2026-12-19T16:38:00Z (00:38 UTC+8)
        assertTrue(TrustedWallClock.recordExternalEpochMillis(phoneNow, "airplay-ntp"))
        assertEquals(1, notifications)
        assertEquals(phoneNow, TrustedWallClock.currentTimeMillis())

        // Advances smoothly on the monotonic clock even while Android clock stays frozen in 2010.
        monoNs += 120_000_000_000L
        assertEquals(phoneNow + 120_000L, TrustedWallClock.currentTimeMillis())
    }

    @Test fun rejectsMonotonicUptimeTimestampsAsNonWallClock() {
        val unsynced2010 = 1_262_304_000_000L
        TrustedWallClock.resetForTests(systemClock = { unsynced2010 }, monoClock = { 0L })
        // Monotonic NTP uptime (~10 hours) converts to a negative Unix epoch and must be ignored.
        val monotonicNtp = BigInteger.valueOf(36_000L).shiftLeft(32)
        assertFalse(TrustedWallClock.recordExternalEpochMillis(ntpToUnixMillis(monotonicNtp), "airplay-ntp"))
        assertFalse(TrustedWallClock.hasTrustedExternalTime())
        assertEquals(unsynced2010, TrustedWallClock.currentTimeMillis())
    }

    @Test fun convertsWallClockNtp64ToUnixMillisAccurately() {
        val unixSecs = 1_797_698_280L
        val ntpSecs = unixSecs + 2_208_988_800L
        val halfSecondFrac = 1L shl 31
        val ntp64 = BigInteger.valueOf(ntpSecs).shiftLeft(32).or(BigInteger.valueOf(halfSecondFrac))
        assertEquals(unixSecs * 1_000L + 500L, ntpToUnixMillis(ntp64))
    }

    @Test fun overridesPlausibleYetSkewedHeadUnitClockAndUsesExternalTimezone() {
        val romBuild2022 = 1_651_363_200_000L // 2022-05-01T00:00:00Z (08:00 UTC+8)
        val phoneNow2026 = 1_797_854_280_000L // 2026-12-21T11:58:00Z (19:58 UTC+8)
        var notifications = 0
        TrustedWallClock.resetForTests(systemClock = { romBuild2022 }, monoClock = { 2_000_000_000L })
        TrustedWallClock.addListener { notifications++ }

        assertTrue(TrustedWallClock.recordExternalEpochMillis(phoneNow2026, "iap2-time", utcOffsetMinutes = 480))
        assertEquals(1, notifications)
        assertEquals(phoneNow2026, TrustedWallClock.currentTimeMillis())
        val cal = TrustedWallClock.localCalendar()
        assertEquals(19, cal.get(java.util.Calendar.HOUR_OF_DAY))
        assertEquals(58, cal.get(java.util.Calendar.MINUTE))
    }
}
