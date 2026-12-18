package com.shilapi.xcertplay

import com.shilapi.xcertplay.CarPlayHostRecovery.Action
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.network.WirelessStartupFailure
import com.shilapi.xcertplay.network.WirelessStartupPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPlayHostRecoveryTest {
    private val budget = WirelessStartupRetryBudget()
    private var linkFailures = 0
    private val policy = CarPlayHostRecovery(budget, {}, { linkFailures++ })

    private fun wired(reason: String, sdk: Int = 17, retries: Int = 0) =
        policy.afterLoss(reason, null, false, 7, retries, sdk)

    @Test fun noTcpRequiresReplugAfterOneRetryOnJellyBeanAndKitKatOnly() {
        val problem = "No AirPlay TCP after CarPlay StartSession"
        for (sdk in listOf(17, 19)) {
            policy.resetWiredFailures()
            assertTrue(wired(problem, sdk) is Action.Retry)
            val stop = wired(problem, sdk) as Action.Stop
            assertEquals(R.string.wired_no_tcp_replug_required, stop.prompt)
            assertFalse(stop.slowRetry)
        }
        assertTrue(wired(problem, 21) is Action.Retry)
        assertTrue(wired(problem, 21) is Action.Retry)
    }

    @Test fun usbFaultsHaveIndependentBudgetsAndRebootHintTakesPrecedence() {
        val busy = "usbfs device or resource busy"
        val stall = "USB STALL"
        repeat(2) {
            assertTrue(wired(busy) is Action.Retry)
            assertTrue(wired(stall) is Action.Retry)
        }
        assertSame(Action.RebootRequired, wired("netd $busy. Please reboot"))
        assertEquals(R.string.usb_iphone_busy_or_occupied, (wired(busy) as Action.Stop).prompt)
        assertEquals(R.string.wired_usb_stall_replug_required, (wired(stall) as Action.Stop).prompt)
        policy.resetWiredFailures()
        assertTrue(wired(busy) is Action.Retry)
        assertTrue(wired(stall) is Action.Retry)
    }

    @Test fun genericRetryIsCappedAndIapTunnelUsesItsOwnDelay() {
        assertEquals(listOf(2000L, 4000L, 8000L, 16000L, 30000L, 30000L),
            (0..5).map { (wired("lost", retries = it) as Action.Retry).delayMillis })
        assertEquals(15000L, (wired("AirPlay iAP tunnel failed", retries = 7) as Action.Retry).delayMillis)
    }

    @Test fun onlyPhoneTimeoutCountsTowardPairingPromptAndConfigurationNeverStartsSlowRetry() {
        fun wifi(failure: WirelessStartupFailure) =
            policy.afterLoss("wireless", failure, true, 3, 0, 19)
        assertFalse((wifi(WirelessStartupFailure.HOTSPOT_CONFIGURATION) as Action.Stop).slowRetry)
        assertEquals(0, budget.retries)
        repeat(WirelessStartupPolicy.MAX_STARTUP_RETRIES) {
            assertTrue(wifi(WirelessStartupFailure.HOTSPOT_NOT_READY) is Action.Retry)
        }
        assertEquals(0, linkFailures)
        assertTrue((wifi(WirelessStartupFailure.FIRST_TCP_TIMEOUT) as Action.Stop).slowRetry)
        assertEquals(1, linkFailures)
    }
}
