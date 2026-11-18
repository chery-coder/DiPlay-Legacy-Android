package com.shilapi.xcertplay.orchestration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WirelessBootstrapTargetsTest {

    @Test
    fun candidatesWinOverDeviceAndManual() {
        val resolved = WirelessBootstrapTargets.resolve(
            deviceAddress = "AA:BB:CC:DD:EE:01",
            candidateAddresses = listOf("AA:BB:CC:DD:EE:02", "AA:BB:CC:DD:EE:03"),
            manualAddress = "AA:BB:CC:DD:EE:04",
        )
        assertEquals(listOf("AA:BB:CC:DD:EE:02", "AA:BB:CC:DD:EE:03"), resolved)
    }

    @Test
    fun invalidCandidatesAreFiltered() {
        val resolved = WirelessBootstrapTargets.resolve(
            deviceAddress = "AA:BB:CC:DD:EE:01",
            candidateAddresses = listOf("not-an-address", "AA:BB:CC:DD:EE:02", "13800138000"),
            manualAddress = null,
        )
        assertEquals(listOf("AA:BB:CC:DD:EE:02"), resolved)
    }

    @Test
    fun deviceFallsBackWhenNoCandidates() {
        val resolved = WirelessBootstrapTargets.resolve(
            deviceAddress = "AA:BB:CC:DD:EE:01",
            candidateAddresses = emptyList(),
            manualAddress = "AA:BB:CC:DD:EE:04",
        )
        assertEquals(listOf("AA:BB:CC:DD:EE:01"), resolved)
    }

    @Test
    fun manualFallsBackWhenNoDeviceAndNoCandidates() {
        val resolved = WirelessBootstrapTargets.resolve(
            deviceAddress = null,
            candidateAddresses = emptyList(),
            manualAddress = "AA:BB:CC:DD:EE:04",
        )
        assertEquals(listOf("AA:BB:CC:DD:EE:04"), resolved)
    }

    @Test
    fun emptyWhenNothingValid() {
        val resolved = WirelessBootstrapTargets.resolve(
            deviceAddress = null,
            candidateAddresses = listOf("garbage"),
            manualAddress = "  ",
        )
        assertTrue(resolved.isEmpty())
    }

    @Test
    fun addressValidationMatchesCheckBluetoothAddress() {
        assertTrue(WirelessBootstrapTargets.isBluetoothAddress("AA:BB:CC:DD:EE:FF"))
        assertTrue(WirelessBootstrapTargets.isBluetoothAddress("aa:bb:cc:dd:ee:ff"))
        assertTrue(WirelessBootstrapTargets.isBluetoothAddress("Aa:Bb:Cc:Dd:Ee:Ff"))
        assertFalse(WirelessBootstrapTargets.isBluetoothAddress(null))
        assertFalse(WirelessBootstrapTargets.isBluetoothAddress(""))
        assertFalse(WirelessBootstrapTargets.isBluetoothAddress("AA:BB:CC:DD:EE"))
        assertFalse(WirelessBootstrapTargets.isBluetoothAddress("AA:BB:CC:DD:EE:FF:00"))
        assertFalse(WirelessBootstrapTargets.isBluetoothAddress("AA-BB-CC-DD-EE-FF"))
        assertFalse(WirelessBootstrapTargets.isBluetoothAddress("GG:BB:CC:DD:EE:FF"))
        assertFalse(WirelessBootstrapTargets.isBluetoothAddress("AA:BB:CC:DD:EE:FF "))
        assertFalse(WirelessBootstrapTargets.isBluetoothAddress("13800138000"))
    }
}
