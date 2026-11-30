/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.shilapi.xcertplay.hicarreceiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HiCarTransportTest {

    private val testIdentity = HiCarIdentity(
        deviceId = "HC-TEST-11223344",
        modelId = "00010002",
        manufacturer = "DiPlay",
        modelName = "HeadUnit",
        bluetoothMac = "AA:BB:CC:DD:EE:FF",
        credentialField = "authKey",
        rawJson = "{}",
    )

    private class RecordingBridgeCallback : HiCarTransportBridge.BridgeCallback {
        var lastPairingInfo: HiCarPairingInfo? = null
        var lastPin: String? = null
        var lastError: HiCarError? = null
        val logs = mutableListOf<String>()

        override fun onPairingInfo(info: HiCarPairingInfo) { lastPairingInfo = info }
        override fun onPairingCodeRequired(pinCode: String) { lastPin = pinCode }
        override fun onProjectingStarted(width: Int, height: Int, codec: String) = Unit
        override fun onVideoCodecConfig(data: ByteArray, offset: Int, length: Int) = Unit
        override fun onVideoFrame(data: ByteArray, offset: Int, length: Int, presentationTimeUs: Long) = Unit
        override fun onAudioConfig(config: HiCarAudioConfig) = Unit
        override fun onAudioPcm(channel: HiCarAudioChannel, pcm: ByteArray, offset: Int, length: Int) = Unit
        override fun onTransportError(error: HiCarError) { lastError = error }
        override fun onBridgeLog(message: String) { logs.add(message) }
    }

    @Test
    fun usbTransportGatesApi16AndPairsHuaweiDeviceOnApi17Plus() {
        val cbLow = RecordingBridgeCallback()
        val lowUsb = HiCarUsbTransport(compatibility = HiCarCompatibility { 16 })
        assertFalse(
            lowUsb.start(
                testIdentity,
                HiCarDisplayConfig(1280, 720),
                HiCarProtocolCompat.resolve(HarmonyOsProfile.AUTO, 16),
                cbLow,
            ),
        )
        assertEquals(HiCarError.CODE_UNSUPPORTED_SDK, cbLow.lastError?.code)

        var openedId: Int? = null
        var closedCount = 0
        val backend = object : HiCarUsbPortBackend {
            override fun listConnectedDevices(): List<HiCarUsbDeviceInfo> = listOf(
                HiCarUsbDeviceInfo(deviceId = 7, vendorId = 0x18D1, productId = 0x4EE7), // non-Huawei
                HiCarUsbDeviceInfo(deviceId = 9, vendorId = HiCarUsbDeviceInfo.VENDOR_HUAWEI, productId = 0x107E, hasPermission = true),
            )
            override fun openChannel(deviceId: Int): Boolean {
                openedId = deviceId
                return true
            }
            override fun closeChannel() {
                closedCount++
            }
        }
        val cbHigh = RecordingBridgeCallback()
        val usb = HiCarUsbTransport(
            compatibility = HiCarCompatibility { 26 },
            backend = backend,
            pinGenerator = { "654321" },
        )
        assertTrue(
            usb.start(
                testIdentity,
                HiCarDisplayConfig(1280, 720),
                HiCarProtocolCompat.resolve(HarmonyOsProfile.HARMONY_4X, 26),
                cbHigh,
            ),
        )
        assertEquals(9, openedId)
        assertEquals("654321", cbHigh.lastPin)

        usb.onDeviceDetached(9)
        usb.stop()
        assertFalse(usb.active)
        assertTrue(closedCount >= 1)
    }

    @Test
    fun wirelessTransportGeneratesQrAndRestoresWifiOnStop() {
        val cbLow = RecordingBridgeCallback()
        val lowWireless = HiCarWirelessTransport(compatibility = HiCarCompatibility { 16 })
        assertFalse(
            lowWireless.startQrDiscovery(
                testIdentity,
                HiCarDisplayConfig(1280, 720),
                HiCarProtocolCompat.resolve(HarmonyOsProfile.AUTO, 16),
                cbLow,
            ),
        )
        assertEquals(HiCarError.CODE_UNSUPPORTED_SDK, cbLow.lastError?.code)

        val wifiBackend = DefaultHiCarWifiHotspotBackend()
        val cbHigh = RecordingBridgeCallback()
        val wireless = HiCarWirelessTransport(
            compatibility = HiCarCompatibility { 30 },
            wifiBackend = wifiBackend,
            secretGenerator = { "1234abcd" },
            pinGenerator = { "112233" },
        )

        assertTrue(
            wireless.startQrDiscovery(
                testIdentity,
                HiCarDisplayConfig(1280, 720),
                HiCarProtocolCompat.resolve(HarmonyOsProfile.HARMONY_NEXT, 30),
                cbHigh,
            ),
        )
        assertTrue(wifiBackend.hotspotActive)
        val pairing = cbHigh.lastPairingInfo
        assertNotNull(pairing)
        assertEquals("112233", pairing?.pinCode)
        assertEquals(
            "hicar://car/connect?devicename=HeadUnit&mac=AA:BB:CC:DD:EE:FF&moduleid=000100&submoduleid=00&pin=112233&ability=6",
            pairing?.qrPayload,
        )

        // Verify ZXing QR matrix generation works on pure JVM.
        val matrix = HiCarQrEncoder.encodeMatrix(pairing!!.qrPayload!!, sizePx = 128)
        assertEquals(128, matrix.width)
        assertEquals(128, matrix.height)
        assertTrue("QR matrix should contain dark modules", matrix.bits.any { it })

        wireless.stop()
        assertFalse(wifiBackend.hotspotActive)
        assertTrue(wireless.wifiRestoredOnLastStop)
        assertEquals(1, wifiBackend.wifiRestoreCount)
    }

    @Test
    fun bluetoothAutoConnectorEnforcesTrustSdkGateAndCooldown() {
        var now = 1_000L
        val connector = HiCarBluetoothAutoConnector(
            compatibility = HiCarCompatibility { 28 },
            clockMs = { now },
            reconnectCooldownMs = 5_000L,
        )

        // Untrusted device is ignored.
        val untrusted = connector.onBluetoothConnected("AA:BB:CC:DD:EE:01", "Mate 60") { _, _ -> true }
        assertTrue(untrusted is HiCarBluetoothAutoConnector.TriggerDecision.Ignored)

        connector.rememberPairedDevice("aa:bb:cc:dd:ee:01", "Mate 60 Pro")
        assertTrue(connector.isTrustedDevice("AA:BB:CC:DD:EE:01"))

        var triggeredCount = 0
        val first = connector.onBluetoothConnected("AA:BB:CC:DD:EE:01", "Mate 60 Pro") { _, _ ->
            triggeredCount++
            true
        }
        assertTrue(first is HiCarBluetoothAutoConnector.TriggerDecision.Triggered)
        assertEquals(1, triggeredCount)

        // Within cooldown -> ignored.
        now += 2_000L
        val duringCooldown = connector.onBluetoothConnected("AA:BB:CC:DD:EE:01", "Mate 60 Pro") { _, _ ->
            triggeredCount++
            true
        }
        assertTrue(duringCooldown is HiCarBluetoothAutoConnector.TriggerDecision.Ignored)
        assertEquals(1, triggeredCount)

        // After cooldown -> triggers again.
        now += 5_000L
        val afterCooldown = connector.onBluetoothConnected("AA:BB:CC:DD:EE:01", "Mate 60 Pro") { _, _ ->
            triggeredCount++
            true
        }
        assertTrue(afterCooldown is HiCarBluetoothAutoConnector.TriggerDecision.Triggered)
        assertEquals(2, triggeredCount)

        assertTrue(connector.forgetDevice("AA:BB:CC:DD:EE:01"))
        assertFalse(connector.isTrustedDevice("AA:BB:CC:DD:EE:01"))
    }

    @Test
    fun manualBluetoothMacNormalizesValidatesAndRejectsPlaceholder() {
        assertEquals("AA:BB:CC:DD:EE:FF", OpenHcTransportBridge.normalizeValidBluetoothMac("aa-bb-cc-dd-ee-ff"))
        assertEquals("11:22:33:44:55:66", OpenHcTransportBridge.normalizeValidBluetoothMac(" 11:22:33:44:55:66 "))
        assertEquals(null, OpenHcTransportBridge.normalizeValidBluetoothMac("02:00:00:00:00:00"))
        assertEquals(null, OpenHcTransportBridge.normalizeValidBluetoothMac("not-a-mac"))
        assertEquals(null, OpenHcTransportBridge.normalizeValidBluetoothMac(""))

        val bridge = OpenHcTransportBridge(compatibility = HiCarCompatibility { 29 })
        assertEquals("AA:BB:CC:DD:EE:FF", bridge.setManualBluetoothMac("aa:bb:cc:dd:ee:ff"))
        assertEquals("AA:BB:CC:DD:EE:FF", bridge.manualBluetoothMac())
        assertEquals(null, bridge.setManualBluetoothMac("   "))
        assertEquals(null, bridge.manualBluetoothMac())
    }
}
