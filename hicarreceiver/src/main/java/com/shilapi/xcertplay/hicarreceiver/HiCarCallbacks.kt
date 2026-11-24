/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's :hicarreceiver module (OpenHC Huawei HiCar integration).
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 * References GGBondLab/OpenHC (https://github.com/GGBondLab/OpenHC) and
 * LinkeZhang/OpenHC (https://github.com/LinkeZhang/OpenHC).
 */
package com.shilapi.xcertplay.hicarreceiver

import android.view.Surface

/**
 * Callback interface delivered by [HiCarReceiverFacade] to UI (`HiCarActivity`) and service layers.
 */
interface HiCarSessionListener {
    fun onStateChanged(state: HiCarSessionState, detail: String? = null) {}

    /** Invoked when a 6-digit PIN code or wireless QR payload is ready for display. */
    fun onPairingInfoUpdated(info: HiCarPairingInfo) {}

    /** Invoked when HiSight negotiates or changes the video stream geometry. */
    fun onVideoConfigChanged(width: Int, height: Int, codec: String = "H.264") {}

    /** Invoked when Annex-B codec config (SPS/PPS) arrives for external decoding. */
    fun onVideoCodecConfig(data: ByteArray, offset: Int = 0, length: Int = data.size) {}

    /** Invoked for each Annex-B encoded video access unit. */
    fun onVideoFrame(data: ByteArray, offset: Int, length: Int, presentationTimeUs: Long) {}

    /** Invoked when DMSDP opens or updates a dual-channel audio stream (MEDIA / NAVIGATION). */
    fun onAudioConfigChanged(config: HiCarAudioConfig) {}

    /**
     * Invoked when PCM audio data arrives on [channel].
     * Media and navigation streams are separated so DiPlay can route them to distinct audio channels.
     */
    fun onAudioPcm(channel: HiCarAudioChannel, pcm: ByteArray, offset: Int, length: Int) {}

    /** Invoked on recoverable or fatal errors. */
    fun onError(error: HiCarError) {}

    /** Redacted diagnostic log line safe for UI display and diagnostic exports. */
    fun onDiagnosticLog(message: String) {}
}

/**
 * Bridge between [HiCarReceiverFacade] and the underlying OpenHC protocol/platform driver
 * (`:core:{nearby,auth,dmsdp,hisight,session}` + Android USB/Hotspot/BT transport).
 *
 * Keeping this interface explicit allows M0/M1 tests and UI shells to run cleanly without
 * bundling private credentials or hardware dependencies, and lets M1/M2 swap in the full
 * OpenHC USB/Wireless protocol engine without touching `HiCarActivity`.
 */
interface HiCarTransportBridge {
    interface BridgeCallback {
        fun onPairingInfo(info: HiCarPairingInfo)
        fun onPairingCodeRequired(pinCode: String)
        fun onProjectingStarted(width: Int, height: Int, codec: String = "H.264")
        fun onVideoCodecConfig(data: ByteArray, offset: Int, length: Int)
        fun onVideoFrame(data: ByteArray, offset: Int, length: Int, presentationTimeUs: Long)
        fun onAudioConfig(config: HiCarAudioConfig)
        fun onAudioPcm(channel: HiCarAudioChannel, pcm: ByteArray, offset: Int, length: Int)
        fun onTransportError(error: HiCarError)
        fun onBridgeLog(message: String)
    }

    fun startUsb(identity: HiCarIdentity, displayConfig: HiCarDisplayConfig, callback: BridgeCallback)
    fun startWirelessQr(identity: HiCarIdentity, displayConfig: HiCarDisplayConfig, callback: BridgeCallback)
    fun startBluetoothAuto(
        identity: HiCarIdentity,
        displayConfig: HiCarDisplayConfig,
        bluetoothMac: String,
        callback: BridgeCallback,
    )
    fun stop()
    fun bindSurface(surface: Surface, width: Int, height: Int)
    fun unbindSurface()
    fun sendTouch(event: HiCarTouchEvent)
    fun sendWheelKey(key: HiCarWheelKey)
    fun requestKeyFrame()
    fun configureAudio(config: HiCarAudioConfig)
}

/**
 * Default M0/M1 skeleton bridge that logs lifecycle calls and exposes waiting/QR placeholders
 * until the native OpenHC USB/Wireless protocol stack is wired in M1/M2.
 */
class StubHiCarTransportBridge : HiCarTransportBridge {
    override fun startUsb(identity: HiCarIdentity, displayConfig: HiCarDisplayConfig, callback: HiCarTransportBridge.BridgeCallback) {
        callback.onBridgeLog("USB listener ready (${displayConfig.width}x${displayConfig.height}@${displayConfig.fps}fps, ${identity.redactedSummary()})")
    }

    override fun startWirelessQr(identity: HiCarIdentity, displayConfig: HiCarDisplayConfig, callback: HiCarTransportBridge.BridgeCallback) {
        val ssid = "HiCar-${identity.modelId.take(6)}"
        val qrPayload = "hicar://pair?model=${identity.modelId}&ssid=$ssid"
        callback.onBridgeLog("Wireless QR listener ready (ssid=$ssid, ${identity.redactedSummary()})")
        callback.onPairingInfo(
            HiCarPairingInfo(
                qrPayload = qrPayload,
                hotspotSsid = ssid,
                bluetoothMac = identity.bluetoothMac,
            ),
        )
    }

    override fun startBluetoothAuto(
        identity: HiCarIdentity,
        displayConfig: HiCarDisplayConfig,
        bluetoothMac: String,
        callback: HiCarTransportBridge.BridgeCallback,
    ) {
        callback.onBridgeLog("Bluetooth auto-reconnect triggered (mac=${bluetoothMac.take(8)}***, ${identity.redactedSummary()})")
    }

    override fun stop() = Unit
    override fun bindSurface(surface: Surface, width: Int, height: Int) = Unit
    override fun unbindSurface() = Unit
    override fun sendTouch(event: HiCarTouchEvent) = Unit
    override fun sendWheelKey(key: HiCarWheelKey) = Unit
    override fun requestKeyFrame() = Unit
    override fun configureAudio(config: HiCarAudioConfig) = Unit
}
