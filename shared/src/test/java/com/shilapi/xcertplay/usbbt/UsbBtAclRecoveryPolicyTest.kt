package com.shilapi.xcertplay.usbbt

import org.junit.Assert.assertEquals
import org.junit.Test

class UsbBtAclRecoveryPolicyTest {

    @Test
    fun nonLimitedResourcesFailureResetsStreakAndReturnsNone() {
        val policy = UsbBtAclRecoveryPolicy(resetThreshold = 3, cooldownMs = 1_500L)

        assertEquals(
            UsbBtAclRecoveryPolicy.Action.Cooldown(consecutiveCount = 1, delayMs = 1_500L),
            policy.recordFailure(UsbBtAclRecoveryPolicy.HCI_ERR_LIMITED_RESOURCES),
        )
        assertEquals(
            UsbBtAclRecoveryPolicy.Action.PageTimeoutCooldown(
                UsbBtAclRecoveryPolicy.PAGE_TIMEOUT_COOLDOWN_MS,
            ),
            policy.recordFailure(0x04), // Page Timeout backs off, keeps 0x0d streak reset below
        )
        assertEquals(
            UsbBtAclRecoveryPolicy.Action.Cooldown(consecutiveCount = 1, delayMs = 1_500L),
            policy.recordFailure(UsbBtAclRecoveryPolicy.HCI_ERR_LIMITED_RESOURCES),
        )
    }

    @Test
    fun consecutiveLimitedResourcesReachesThresholdAndTriggersRecovery() {
        val policy = UsbBtAclRecoveryPolicy(resetThreshold = 3, cooldownMs = 1_200L)

        assertEquals(
            UsbBtAclRecoveryPolicy.Action.Cooldown(consecutiveCount = 1, delayMs = 1_200L),
            policy.recordFailure(UsbBtAclRecoveryPolicy.HCI_ERR_LIMITED_RESOURCES),
        )
        assertEquals(
            UsbBtAclRecoveryPolicy.Action.Cooldown(consecutiveCount = 2, delayMs = 1_200L),
            policy.recordFailure(UsbBtAclRecoveryPolicy.HCI_ERR_LIMITED_RESOURCES),
        )
        assertEquals(
            UsbBtAclRecoveryPolicy.Action.RecoverController(consecutiveCount = 3, delayMs = 1_200L),
            policy.recordFailure(UsbBtAclRecoveryPolicy.HCI_ERR_LIMITED_RESOURCES),
        )
        // Counter resets after triggering recovery so the next failure starts a fresh cycle.
        assertEquals(
            UsbBtAclRecoveryPolicy.Action.Cooldown(consecutiveCount = 1, delayMs = 1_200L),
            policy.recordFailure(UsbBtAclRecoveryPolicy.HCI_ERR_LIMITED_RESOURCES),
        )
    }

    @Test
    fun successResetsConsecutiveLimitedResourcesCount() {
        val policy = UsbBtAclRecoveryPolicy(resetThreshold = 3, cooldownMs = 1_500L)

        policy.recordFailure(UsbBtAclRecoveryPolicy.HCI_ERR_LIMITED_RESOURCES)
        policy.recordFailure(UsbBtAclRecoveryPolicy.HCI_ERR_LIMITED_RESOURCES)
        policy.recordSuccess()

        assertEquals(
            UsbBtAclRecoveryPolicy.Action.Cooldown(consecutiveCount = 1, delayMs = 1_500L),
            policy.recordFailure(UsbBtAclRecoveryPolicy.HCI_ERR_LIMITED_RESOURCES),
        )
    }
}
