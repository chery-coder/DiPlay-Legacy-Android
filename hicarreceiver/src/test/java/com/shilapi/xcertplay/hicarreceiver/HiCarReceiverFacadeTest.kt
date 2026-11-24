/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.shilapi.xcertplay.hicarreceiver

import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HiCarReceiverFacadeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val validIdentityJson = """
        {
          "deviceId": "HC-TEST-00112233",
          "modelId": "00010002",
          "manufacturer": "DiPlay",
          "modelName": "HeadUnit",
          "brMac": "11:22:33:44:55:66",
          "authKey": "SYNTHETIC_TEST_AUTH_KEY"
        }
    """.trimIndent()

    private class FakeTransportBridge : HiCarTransportBridge {
        var lastCallback: HiCarTransportBridge.BridgeCallback? = null
        var startedMode: HiCarTransportMode? = null
        var stopCount = 0
        var touchEvents = mutableListOf<HiCarTouchEvent>()
        var wheelKeys = mutableListOf<HiCarWheelKey>()
        var audioConfigs = mutableListOf<HiCarAudioConfig>()
        var keyFrameRequests = 0

        override fun startUsb(identity: HiCarIdentity, displayConfig: HiCarDisplayConfig, callback: HiCarTransportBridge.BridgeCallback) {
            startedMode = HiCarTransportMode.USB
            lastCallback = callback
        }

        override fun startWirelessQr(identity: HiCarIdentity, displayConfig: HiCarDisplayConfig, callback: HiCarTransportBridge.BridgeCallback) {
            startedMode = HiCarTransportMode.WIRELESS_QR
            lastCallback = callback
        }

        override fun startBluetoothAuto(
            identity: HiCarIdentity,
            displayConfig: HiCarDisplayConfig,
            bluetoothMac: String,
            callback: HiCarTransportBridge.BridgeCallback,
        ) {
            startedMode = HiCarTransportMode.BLUETOOTH_AUTO
            lastCallback = callback
        }

        override fun stop() {
            stopCount++
        }

        override fun bindSurface(surface: Surface, width: Int, height: Int) = Unit
        override fun unbindSurface() = Unit

        override fun sendTouch(event: HiCarTouchEvent) {
            touchEvents.add(event)
        }

        override fun sendWheelKey(key: HiCarWheelKey) {
            wheelKeys.add(key)
        }

        override fun requestKeyFrame() {
            keyFrameRequests++
        }

        override fun configureAudio(config: HiCarAudioConfig) {
            audioConfigs.add(config)
        }
    }

    @Test
    fun sdkGateBlocksUnsupportedModesCleanly() {
        val store = HiCarIdentityStore(File(tempFolder.root, "openhc/openhc-identity.json")) { validIdentityJson }
        val bridge = FakeTransportBridge()
        val facade = HiCarReceiverFacade(
            identityStore = store,
            compatibility = HiCarCompatibility { 22 },
            bridge = bridge,
        )

        val errors = mutableListOf<HiCarError>()
        facade.addListener(object : HiCarSessionListener {
            override fun onError(error: HiCarError) {
                errors.add(error)
            }
        })

        assertFalse(facade.start(HiCarTransportMode.USB))
        assertEquals(HiCarSessionState.ERROR, facade.state)
        assertEquals(1, errors.size)
        assertEquals(HiCarError.CODE_UNSUPPORTED_SDK, errors.first().code)
    }

    @Test
    fun missingIdentityEntersWaitingIdentityAndAutoResumesAfterImport() {
        val store = HiCarIdentityStore(File(tempFolder.root, "openhc/openhc-identity.json")) { null }
        val bridge = FakeTransportBridge()
        val facade = HiCarReceiverFacade(
            identityStore = store,
            compatibility = HiCarCompatibility { 30 },
            bridge = bridge,
        )

        val states = mutableListOf<HiCarSessionState>()
        facade.addListener(object : HiCarSessionListener {
            override fun onStateChanged(state: HiCarSessionState, detail: String?) {
                states.add(state)
            }
        })

        assertFalse(facade.start(HiCarTransportMode.USB))
        assertEquals(HiCarSessionState.WAITING_IDENTITY, facade.state)

        val importResult = facade.importIdentity(validIdentityJson, autoRestartIfWaiting = true)
        assertTrue(importResult is IdentityLoadResult.Loaded)
        assertEquals(HiCarSessionState.USB_WAITING, facade.state)
        assertEquals(HiCarTransportMode.USB, bridge.startedMode)
        assertEquals(listOf(HiCarSessionState.WAITING_IDENTITY, HiCarSessionState.USB_WAITING), states)
    }

    @Test
    fun fullStateMachineFlowMultiTouchDualAudioAndWheelKeys() {
        val store = HiCarIdentityStore(File(tempFolder.root, "openhc/openhc-identity.json")) { validIdentityJson }
        val bridge = FakeTransportBridge()
        val facade = HiCarReceiverFacade(
            identityStore = store,
            compatibility = HiCarCompatibility { 31 },
            bridge = bridge,
        )

        val states = mutableListOf<HiCarSessionState>()
        val audioByChannel = mutableMapOf<HiCarAudioChannel, Int>()
        var latestPairing: HiCarPairingInfo? = null

        facade.addListener(object : HiCarSessionListener {
            override fun onStateChanged(state: HiCarSessionState, detail: String?) {
                states.add(state)
            }

            override fun onPairingInfoUpdated(info: HiCarPairingInfo) {
                latestPairing = info
            }

            override fun onAudioPcm(channel: HiCarAudioChannel, pcm: ByteArray, offset: Int, length: Int) {
                audioByChannel[channel] = (audioByChannel[channel] ?: 0) + length
            }
        })

        assertTrue(facade.start(HiCarTransportMode.WIRELESS_QR))
        assertEquals(HiCarSessionState.WIRELESS_QR, facade.state)

        // Touch & wheel keys are ignored before PROJECTING.
        val sampleTouch = HiCarTouchEvent(
            action = HiCarTouchAction.POINTER_DOWN,
            actionIndex = 1,
            pointers = listOf(
                HiCarTouchPointer(id = 0, x = 200, y = 300),
                HiCarTouchPointer(id = 1, x = 600, y = 300),
            ),
        )
        assertFalse(facade.dispatchTouch(sampleTouch))
        assertFalse(facade.sendWheelKey(HiCarWheelKey.NEXT))

        // Transition to PAIRING_CODE -> PROJECTING.
        val cb = bridge.lastCallback!!
        cb.onPairingCodeRequired("482910")
        assertEquals(HiCarSessionState.PAIRING_CODE, facade.state)
        assertEquals("482910", latestPairing?.pinCode)

        cb.onProjectingStarted(1280, 720, "H.264")
        assertEquals(HiCarSessionState.PROJECTING, facade.state)

        // Multi-touch and wheel keys now pass through.
        assertTrue(facade.dispatchTouch(sampleTouch))
        assertEquals(1, bridge.touchEvents.size)
        assertEquals(2, bridge.touchEvents.first().pointers.size)

        assertTrue(facade.sendWheelKey(HiCarWheelKey.VOICE_ASSISTANT))
        assertEquals(listOf(HiCarWheelKey.VOICE_ASSISTANT), bridge.wheelKeys)

        // Dual-channel audio separation (MEDIA vs NAVIGATION).
        facade.configureAudioChannel(HiCarAudioConfig(HiCarAudioChannel.MEDIA, 48_000, 2, streamType = 3))
        facade.configureAudioChannel(HiCarAudioConfig(HiCarAudioChannel.NAVIGATION, 16_000, 1, streamType = 11))
        assertNotNull(facade.audioConfigFor(HiCarAudioChannel.MEDIA))
        assertNotNull(facade.audioConfigFor(HiCarAudioChannel.NAVIGATION))

        cb.onAudioPcm(HiCarAudioChannel.MEDIA, ByteArray(1024), 0, 1024)
        cb.onAudioPcm(HiCarAudioChannel.NAVIGATION, ByteArray(256), 0, 256)
        assertEquals(1024, audioByChannel[HiCarAudioChannel.MEDIA])
        assertEquals(256, audioByChannel[HiCarAudioChannel.NAVIGATION])

        facade.stop()
        assertEquals(HiCarSessionState.IDLE, facade.state)
        assertEquals(
            listOf(
                HiCarSessionState.WIRELESS_QR,
                HiCarSessionState.PAIRING_CODE,
                HiCarSessionState.PROJECTING,
                HiCarSessionState.IDLE,
            ),
            states,
        )
    }
}
