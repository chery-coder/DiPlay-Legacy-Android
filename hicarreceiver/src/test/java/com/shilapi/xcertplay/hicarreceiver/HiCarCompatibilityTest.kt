/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.shilapi.xcertplay.hicarreceiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HiCarCompatibilityTest {

    @Test
    fun belowApi17DegradesSafelyWithNoModesSupported() {
        for (sdk in listOf(15, 16)) {
            val compat = HiCarCompatibility { sdk }
            val report = compat.inspect()
            assertEquals(sdk, report.sdkInt)
            assertFalse(report.usbSupported)
            assertFalse(report.wirelessQrSupported)
            assertFalse(report.bluetoothAutoSupported)
            assertFalse(report.anyModeSupported)
            assertNotNull(report.usbReason)
            assertNotNull(report.wirelessReason)
            assertNull(compat.recommendedMode())
        }
    }

    @Test
    fun android42ThroughModernApiSupportsAllModes() {
        for (sdk in listOf(17, 19, 21, 23, 26, 29, 34)) {
            val compat = HiCarCompatibility { sdk }
            val report = compat.inspect()
            assertEquals(sdk, report.sdkInt)
            assertTrue(report.usbSupported)
            assertTrue(report.wirelessQrSupported)
            assertTrue(report.bluetoothAutoSupported)
            assertTrue(report.anyModeSupported)
            assertNull(report.usbReason)
            assertNull(report.wirelessReason)
            assertEquals(HiCarTransportMode.USB, compat.recommendedMode())
            assertTrue(compat.isModeSupported(HiCarTransportMode.USB))
            assertTrue(compat.isModeSupported(HiCarTransportMode.WIRELESS_QR))
            assertTrue(compat.isModeSupported(HiCarTransportMode.BLUETOOTH_AUTO))
        }
    }
}
