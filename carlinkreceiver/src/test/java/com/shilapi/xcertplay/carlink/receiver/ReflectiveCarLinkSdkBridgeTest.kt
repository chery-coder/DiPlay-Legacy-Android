/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's ICCOA CarLink receiver module (:carlinkreceiver),
 * licensed under the GNU Affero General Public License v3.0 (AGPL-3.0).
 */
package com.shilapi.xcertplay.carlink.receiver

import com.shilapi.xcertplay.carlink.contract.CarLinkAudioChannel
import com.shilapi.xcertplay.carlink.contract.CarLinkCanvasSize
import com.shilapi.xcertplay.carlink.contract.CarLinkConfig
import com.shilapi.xcertplay.carlink.contract.CarLinkTouchAction
import com.shilapi.xcertplay.carlink.contract.CarLinkTouchEvent
import com.shilapi.xcertplay.carlink.contract.CarLinkTouchPointer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReflectiveCarLinkSdkBridgeTest {

    private class RecordingListener : CarLinkSdkBridge.Listener {
        var pinCode: String? = null
        var lastStateCode: Int? = null
        var lastStateDetail: String? = null
        var lastErrorCode: Int? = null
        var lastErrorMessage: String? = null
        var firstFrameRendered = false
        val logs = mutableListOf<String>()

        override fun onPairingCodeGenerated(pinCode: String) {
            this.pinCode = pinCode
        }

        override fun onNativeStateChanged(nativeStateCode: Int, detail: String?) {
            lastStateCode = nativeStateCode
            lastStateDetail = detail
        }

        override fun onVideoSizeChanged(width: Int, height: Int) = Unit

        override fun onFirstFrameRendered() {
            firstFrameRendered = true
        }

        override fun onNativeError(errorCode: Int, message: String) {
            lastErrorCode = errorCode
            lastErrorMessage = message
        }

        override fun onLog(message: String) {
            logs.add(message)
        }
    }

    class MockCustomSdk {
        companion object {
            var configuredW = 0
            var configuredH = 0
            var configuredFps = 0
            var configuredHotspot = true
            var advertisedDevice = ""
            var advertisedPin = ""
            var stoppedAdv = false
            var uibcBytes: ByteArray? = null
            var lastKeyCode = 0
            var lastKeyAction = 0
            var duckApplied: Boolean? = null
            var muteApplied: Boolean? = null
            var released = false

            fun reset() {
                configuredW = 0
                configuredH = 0
                configuredFps = 0
                configuredHotspot = true
                advertisedDevice = ""
                advertisedPin = ""
                stoppedAdv = false
                uibcBytes = null
                lastKeyCode = 0
                lastKeyAction = 0
                duckApplied = null
                muteApplied = null
                released = false
            }

            @JvmStatic
            fun getInstance(): MockCustomSdk = MockCustomSdk()
        }

        fun configure(w: Int, h: Int, fps: Int, hotspot: Boolean) {
            configuredW = w
            configuredH = h
            configuredFps = fps
            configuredHotspot = hotspot
        }

        fun startAdvertising(deviceName: String, pinCode: String) {
            advertisedDevice = deviceName
            advertisedPin = pinCode
        }

        fun stopAdvertising() {
            stoppedAdv = true
        }

        fun sendUibcTouch(packet: ByteArray): Boolean {
            uibcBytes = packet
            return true
        }

        fun sendKeyEvent(keyCode: Int, action: Int): Boolean {
            lastKeyCode = keyCode
            lastKeyAction = action
            return true
        }

        fun setAudioDucking(duck: Boolean) {
            duckApplied = duck
        }

        fun setAudioMuted(mute: Boolean) {
            muteApplied = mute
        }

        fun release() {
            released = true
        }
    }

    @Test
    fun returnsFalseGracefullyWhenSdkMissing() {
        val bridge = ReflectiveCarLinkSdkBridge(
            context = null,
            entryClassName = "com.nonexistent.fake.SdkEntry",
        )
        val listener = RecordingListener()
        val success = bridge.initialize(CarLinkConfig(), listener)
        assertFalse(success)
        assertTrue(listener.logs.any { it.contains("staying in standby") || it.contains("failed to initialize") })
    }

    @Test
    fun dispatchesNativeStatusDistinguishingErrorsFromStateCodes() {
        val bridge = ReflectiveCarLinkSdkBridge()
        val listener = RecordingListener()
        bridge.initialize(CarLinkConfig(), listener)

        // Retryable error codes: 10003, 10006, 10008 -> onNativeError
        bridge.dispatchNativeStatus(10003, 0, "p2p busy")
        assertEquals(10003, listener.lastErrorCode)
        assertEquals("p2p busy", listener.lastErrorMessage)

        bridge.dispatchNativeStatus(10006, 0, "handshake timeout")
        assertEquals(10006, listener.lastErrorCode)

        bridge.dispatchNativeStatus(10008, 0, "channel reset")
        assertEquals(10008, listener.lastErrorCode)

        // Normal state code: 4 -> onNativeStateChanged
        bridge.dispatchNativeStatus(CarLinkSdkBridge.NATIVE_STATE_PROJECTING, 0, "projecting")
        assertEquals(CarLinkSdkBridge.NATIVE_STATE_PROJECTING, listener.lastStateCode)
    }

    @Test
    fun invokesCustomMockSdkMethodsViaReflection() {
        MockCustomSdk.reset()
        val bridge = ReflectiveCarLinkSdkBridge(
            context = null,
            entryClassName = MockCustomSdk::class.java.name,
        )
        val listener = RecordingListener()
        val config = CarLinkConfig(
            canvas = CarLinkCanvasSize(1920, 1080),
            fps = 60,
            deviceName = "DiPlay-CarLink",
            advertiseCarHotspot = false,
        )

        assertTrue(bridge.initialize(config, listener))
        assertEquals(1920, MockCustomSdk.configuredW)
        assertEquals(1080, MockCustomSdk.configuredH)
        assertEquals(60, MockCustomSdk.configuredFps)
        assertFalse(MockCustomSdk.configuredHotspot)

        assertTrue(bridge.startAdvertising("DiPlay-CarLink", "654321"))
        assertEquals("DiPlay-CarLink", MockCustomSdk.advertisedDevice)
        assertEquals("654321", MockCustomSdk.advertisedPin)

        bridge.stopAdvertising()
        assertTrue(MockCustomSdk.stoppedAdv)

        val touchEvent = CarLinkTouchEvent(
            action = CarLinkTouchAction.DOWN,
            actionIndex = 0,
            pointers = listOf(CarLinkTouchPointer(0, 100, 200)),
            eventTimeMs = 50L,
        )
        val dummyBytes = byteArrayOf(1, 2, 3, 4)
        assertTrue(bridge.sendUibcTouch(touchEvent, dummyBytes))
        assertEquals(dummyBytes, MockCustomSdk.uibcBytes)

        assertTrue(bridge.sendKeyEvent(19, 0))
        assertEquals(19, MockCustomSdk.lastKeyCode)
        assertEquals(0, MockCustomSdk.lastKeyAction)

        bridge.setAudioDucking(true)
        assertEquals(true, MockCustomSdk.duckApplied)

        bridge.setAudioMuted(true)
        assertEquals(true, MockCustomSdk.muteApplied)

        bridge.release()
        assertTrue(MockCustomSdk.released)
    }
}
