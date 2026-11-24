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
    fun legacyApi17And22DegradeSafelyWithNoModesSupported() {
        for (sdk in listOf(17, 19, 22)) {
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
    fun api23To25AllowsUsbAndGatesWireless() {
        for (sdk in listOf(23, 24, 25)) {
            val compat = HiCarCompatibility { sdk }
            val report = compat.inspect()
            assertTrue(report.usbSupported)
            assertFalse(report.wirelessQrSupported)
            assertFalse(report.bluetoothAutoSupported)
            assertTrue(report.anyModeSupported)
            assertNull(report.usbReason)
            assertNotNull(report.wirelessReason)
            assertEquals(HiCarTransportMode.USB, compat.recommendedMode())
            assertTrue(compat.isModeSupported(HiCarTransportMode.USB))
            assertFalse(compat.isModeSupported(HiCarTransportMode.WIRELESS_QR))
            assertFalse(compat.isModeSupported(HiCarTransportMode.BLUETOOTH_AUTO))
        }
    }

    @Test
    fun api26AndAboveSupportsAllModes() {
        for (sdk in listOf(26, 29, 34)) {
            val compat = HiCarCompatibility { sdk }
            val report = compat.inspect()
            assertTrue(report.usbSupported)
            assertTrue(report.wirelessQrSupported)
            assertTrue(report.bluetoothAutoSupported)
            assertTrue(report.anyModeSupported)
            assertNull(report.usbReason)
            assertNull(report.wirelessReason)
            assertEquals(HiCarTransportMode.USB, compat.recommendedMode())
        }
    }
}
