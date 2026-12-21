package com.shilapi.xcertplay.transport

import com.shilapi.xcertplay.airplay.TrustedWallClock
import com.shilapi.xcertplay.iap2.catalog.Iap2Endpoints
import com.shilapi.xcertplay.iap2.message.Iap2Messages
import com.shilapi.xcertplay.iap2.wire.Iap2Frame
import com.shilapi.xcertplay.iap2.wire.Iap2ParameterList
import com.shilapi.xcertplay.iap2.wire.Iap2WireCodec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class Iap2DeviceTimeTest {
    @After fun tearDown() {
        TrustedWallClock.resetForTests()
    }

    @Test fun identificationDeclaresDeviceTimeUpdateInWiredAndWireless() {
        val wiredConfig = Iap2IdentificationConfig(
            name = "DiPlay",
            modelIdentifier = "DiPlay",
            manufacturer = "DiPlay",
            serialNumber = "0001",
            firmwareVersion = "1.0.0",
            hardwareVersion = "1.0",
            carPlayUsbInterfaceNumber = 3,
        )
        val wirelessConfig = wiredConfig.copy(
            wireless = Iap2WirelessIdentification("02:11:22:33:44:55", "CarHotspot"),
        )
        for (cfg in listOf(wiredConfig, wirelessConfig)) {
            val params = Iap2ParameterList.parse(Iap2IdentificationClient.identificationInformation(cfg).payload)
            val received = Iap2WireCodec.readU16List(params.require(7).payload)
            assertTrue(Iap2DeviceTime.DEVICE_TIME_UPDATE in received)
        }
    }

    @Test fun decodesApple2001EpochWithTimezoneAndAnchorsTrustedWallClock() {
        val unsynced2010 = 1_262_304_600_000L // 2010-01-01 08:10 UTC+8
        var notifications = 0
        TrustedWallClock.resetForTests(systemClock = { unsynced2010 }, monoClock = { 10_000_000_000L })
        TrustedWallClock.addListener { notifications++ }

        // 2026-12-21T11:58:00Z = 2026-12-21 19:58 UTC+8
        val unixSeconds = 1_797_854_280L
        val appleSeconds = unixSeconds - Iap2DeviceTime.APPLE_REFERENCE_EPOCH_OFFSET_SECONDS
        val frame = Iap2Messages.build(Iap2Endpoints.DEVICE_TIME_UPDATE) {
            u64(0, appleSeconds)
            i16(1, 480)
            i8(2, 0)
        }

        val logs = mutableListOf<String>()
        val decoded = Iap2DeviceTime.decode(frame)
        assertNotNull(decoded)
        assertEquals("apple-2001-sec", decoded!!.epochKind)
        assertEquals(unixSeconds * 1_000L, decoded.epochMillis)
        assertEquals(480, decoded.totalUtcOffsetMinutes)

        assertTrue(Iap2DeviceTime.recordFrame(frame) { logs += it })
        assertEquals(1, notifications)
        assertEquals("iap2-time", TrustedWallClock.activeSource())
        assertTrue(logs.single().contains("iap2 rx=0x4e0b device-time-update"))
        assertTrue(logs.single().contains("local=2026-12-21 19:58"))

        val prevTz = TimeZone.getDefault()
        try {
            // Even if the head unit's Android timezone reset to UTC, iPhone's +480 offset yields 19:58.
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val cal = TrustedWallClock.localCalendar()
            assertEquals(19, cal.get(Calendar.HOUR_OF_DAY))
            assertEquals(58, cal.get(Calendar.MINUTE))
        } finally {
            TimeZone.setDefault(prevTz)
        }
    }

    @Test fun decodesUnix1970EpochWithDstOffset() {
        val unixSeconds = 1_797_854_280L
        val frame = Iap2Messages.build(Iap2Endpoints.DEVICE_TIME_UPDATE) {
            u64(0, unixSeconds)
            i16(1, -480)
            i8(2, 60)
        }

        val decoded = Iap2DeviceTime.decode(frame)
        assertNotNull(decoded)
        assertEquals("unix-sec", decoded!!.epochKind)
        assertEquals(unixSeconds * 1_000L, decoded.epochMillis)
        assertEquals(-420, decoded.totalUtcOffsetMinutes)
    }

    @Test fun malformedOrImplausibleDeviceTimeNeverThrows() {
        val zeroFrame = Iap2Messages.build(Iap2Endpoints.DEVICE_TIME_UPDATE) {
            u64(0, 0L)
        }
        assertNull(Iap2DeviceTime.decode(zeroFrame))
        val logs = mutableListOf<String>()
        assertFalse(Iap2DeviceTime.recordFrame(zeroFrame) { logs += it })
        assertTrue(logs.single().contains("skipped"))

        val corruptFrame = Iap2Frame(Iap2DeviceTime.DEVICE_TIME_UPDATE, byteArrayOf(0x00, 0x01))
        val logs2 = mutableListOf<String>()
        assertFalse(Iap2DeviceTime.recordFrame(corruptFrame) { logs2 += it })
        assertTrue(logs2.single().contains("error="))
    }
}
