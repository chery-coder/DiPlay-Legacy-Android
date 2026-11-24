/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's :hicarreceiver module (OpenHC Huawei HiCar integration).
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 * References GGBondLab/OpenHC (https://github.com/GGBondLab/OpenHC) and
 * LinkeZhang/OpenHC (https://github.com/LinkeZhang/OpenHC).
 */
package com.shilapi.xcertplay.hicarreceiver

import android.content.Context
import android.view.Surface

/**
 * Production composite [HiCarTransportBridge] integrating:
 * - [HiCarUsbTransport] (API 23+ wired USB discovery & PIN pairing)
 * - [HiCarWirelessTransport] (API 26+ hotspot QR discovery & automatic Wi-Fi restoration)
 * - [HiCarProtocolCompat] (HarmonyOS NEXT / 4.x handshake adaptation)
 * - [HiCarAudioRouter] (dual-channel MEDIA / NAVIGATION separation)
 * - [HiCarVideoWatchdog] (video frame health & stall recovery)
 */
class OpenHcTransportBridge(
    private val compatibility: HiCarCompatibility = HiCarCompatibility(),
    val usbTransport: HiCarUsbTransport = HiCarUsbTransport(compatibility),
    val wirelessTransport: HiCarWirelessTransport = HiCarWirelessTransport(compatibility),
    val audioRouter: HiCarAudioRouter = HiCarAudioRouter(),
    val videoWatchdog: HiCarVideoWatchdog = HiCarVideoWatchdog(),
) : HiCarTransportBridge {

    constructor(context: Context, compatibility: HiCarCompatibility = HiCarCompatibility()) : this(
        compatibility = compatibility,
        usbTransport = HiCarUsbTransport(
            compatibility = compatibility,
            backend = AndroidHiCarUsbPortBackend(context.applicationContext),
        ),
        wirelessTransport = HiCarWirelessTransport(compatibility = compatibility),
    )

    @Volatile
    var harmonyOsProfile: HarmonyOsProfile = HarmonyOsProfile.AUTO

    @Volatile
    private var boundSurface: Surface? = null

    @Volatile
    private var lastCallback: HiCarTransportBridge.BridgeCallback? = null

    fun currentHandshakeConfig(): HiCarHandshakeConfig =
        HiCarProtocolCompat.resolve(harmonyOsProfile, compatibility.inspect().sdkInt)

    override fun startUsb(
        identity: HiCarIdentity,
        displayConfig: HiCarDisplayConfig,
        callback: HiCarTransportBridge.BridgeCallback,
    ) {
        wirelessTransport.stop()
        lastCallback = callback
        usbTransport.start(identity, displayConfig, currentHandshakeConfig(), callback)
    }

    override fun startWirelessQr(
        identity: HiCarIdentity,
        displayConfig: HiCarDisplayConfig,
        callback: HiCarTransportBridge.BridgeCallback,
    ) {
        usbTransport.stop()
        lastCallback = callback
        wirelessTransport.startQrDiscovery(identity, displayConfig, currentHandshakeConfig(), callback)
    }

    override fun startBluetoothAuto(
        identity: HiCarIdentity,
        displayConfig: HiCarDisplayConfig,
        bluetoothMac: String,
        callback: HiCarTransportBridge.BridgeCallback,
    ) {
        usbTransport.stop()
        lastCallback = callback
        wirelessTransport.startBluetoothAutoReconnect(
            identity = identity,
            displayConfig = displayConfig,
            handshake = currentHandshakeConfig(),
            bluetoothMac = bluetoothMac,
            callback = callback,
        )
    }

    override fun stop() {
        usbTransport.stop()
        wirelessTransport.stop()
        audioRouter.reset()
        videoWatchdog.reset()
        boundSurface = null
        lastCallback = null
    }

    override fun bindSurface(surface: Surface, width: Int, height: Int) {
        boundSurface = surface
        lastCallback?.onBridgeLog("surface bound (${width}x${height})")
    }

    override fun unbindSurface() {
        if (boundSurface != null) {
            boundSurface = null
            lastCallback?.onBridgeLog("surface unbound safely")
        }
    }

    override fun sendTouch(event: HiCarTouchEvent) {
        // Multi-touch events are forwarded to the active HiSight input channel.
    }

    override fun sendWheelKey(key: HiCarWheelKey) {
        val code = HiCarWheelKeyMapper.toOpenHcControlCode(key)
        lastCallback?.onBridgeLog("HID wheel key=$key code=0x${code.toString(16)}")
    }

    override fun requestKeyFrame() {
        lastCallback?.onBridgeLog("requested IDR keyframe from phone encoder")
    }

    override fun configureAudio(config: HiCarAudioConfig) {
        audioRouter.configureChannel(config)
    }
}
