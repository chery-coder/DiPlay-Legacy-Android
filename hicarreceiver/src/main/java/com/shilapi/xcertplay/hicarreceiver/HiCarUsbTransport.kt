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
import android.hardware.usb.UsbManager
import android.os.Build
import io.github.gcbond.openhc.platform.hiCarSdkAtLeast
import io.github.gcbond.openhc.platform.hiCarSdkInt
import java.security.SecureRandom

/**
 * Pure-Kotlin snapshot of an attached USB device so discovery logic can be unit-tested on JVM.
 */
data class HiCarUsbDeviceInfo(
    val deviceId: Int,
    val vendorId: Int,
    val productId: Int,
    val productName: String? = null,
    val hasPermission: Boolean = false,
) {
    fun isHuaweiOrHonor(): Boolean =
        vendorId == VENDOR_HUAWEI || vendorId == VENDOR_HONOR || vendorId == VENDOR_HUAWEI_ALT

    companion object {
        const val VENDOR_HUAWEI = 0x12D1
        const val VENDOR_HUAWEI_ALT = 0x12D2
        const val VENDOR_HONOR = 0x35B3
    }
}

interface HiCarUsbPortBackend {
    fun listConnectedDevices(): List<HiCarUsbDeviceInfo>
    fun openChannel(deviceId: Int): Boolean
    fun closeChannel()
}

/**
 * Android [UsbManager] backend guarded safely for `minSdk = 17` (product names require API 21).
 */
class AndroidHiCarUsbPortBackend(
    private val context: Context,
    private val sdkIntProvider: () -> Int = { hiCarSdkInt() },
) : HiCarUsbPortBackend {

    @Volatile
    private var openedDeviceId: Int? = null

    override fun listConnectedDevices(): List<HiCarUsbDeviceInfo> {
        if (sdkIntProvider() < HiCarCompatibility.MIN_USB_SDK) return emptyList()
        val manager = context.applicationContext.getSystemService(Context.USB_SERVICE) as? UsbManager
            ?: return emptyList()
        return runCatching {
            manager.deviceList.values.map { device ->
                HiCarUsbDeviceInfo(
                    deviceId = device.deviceId,
                    vendorId = device.vendorId,
                    productId = device.productId,
                    productName = if (hiCarSdkAtLeast(Build.VERSION_CODES.LOLLIPOP) && sdkIntProvider() >= 21) {
                        // A missing descriptor or a vendor permission check must not hide other devices.
                        runCatching { device.productName }.getOrNull()
                    } else null,
                    hasPermission = manager.hasPermission(device),
                )
            }
        }.getOrDefault(emptyList())
    }

    override fun openChannel(deviceId: Int): Boolean {
        if (sdkIntProvider() < HiCarCompatibility.MIN_USB_SDK) return false
        openedDeviceId = deviceId
        return true
    }

    override fun closeChannel() {
        openedDeviceId = null
    }
}

/**
 * Wired USB transport for OpenHC (Huawei HiCar), available from Android 4.2 (API 17).
 *
 * Handles device discovery (filtering Huawei/Honor USB VIDs), 6-digit PIN pairing initiation,
 * handshake profile logging, and clean channel teardown on stop or detach.
 */
class HiCarUsbTransport(
    private val compatibility: HiCarCompatibility = HiCarCompatibility(),
    private val backend: HiCarUsbPortBackend? = null,
    private val pinGenerator: () -> String = { "%06d".format(SecureRandom().nextInt(1_000_000)) },
) {
    @Volatile
    var active: Boolean = false
        private set

    @Volatile
    var attachedDeviceId: Int? = null
        private set

    private var activeCallback: HiCarTransportBridge.BridgeCallback? = null
    private var activeIdentity: HiCarIdentity? = null
    private var activeHandshake: HiCarHandshakeConfig? = null

    fun start(
        identity: HiCarIdentity,
        displayConfig: HiCarDisplayConfig,
        handshake: HiCarHandshakeConfig,
        callback: HiCarTransportBridge.BridgeCallback,
    ): Boolean {
        if (!compatibility.isModeSupported(HiCarTransportMode.USB)) {
            val reason = compatibility.unsupportedReason(HiCarTransportMode.USB)
                ?: "USB HiCar requires Android 4.2 (API 17+)"
            callback.onTransportError(HiCarError(HiCarError.CODE_UNSUPPORTED_SDK, reason, recoverable = false))
            return false
        }

        stop()
        active = true
        activeCallback = callback
        activeIdentity = identity
        activeHandshake = handshake

        callback.onBridgeLog(
            "USB transport started (${displayConfig.width}x${displayConfig.height}@${minOf(displayConfig.fps, handshake.maxFps)}fps, " +
                "proto=${handshake.protocolVersion}, ${identity.redactedSummary()})",
        )

        val candidates = backend?.listConnectedDevices().orEmpty()
        val matched = candidates.firstOrNull { it.isHuaweiOrHonor() }
        if (matched != null) {
            onDeviceAttached(matched)
        }
        return true
    }

    fun onDeviceAttached(device: HiCarUsbDeviceInfo): Boolean {
        if (!active) return false
        val callback = activeCallback ?: return false
        if (!device.isHuaweiOrHonor()) {
            callback.onBridgeLog("USB ignoring non-Huawei device vid=0x${device.vendorId.toString(16)}")
            return false
        }
        val opened = backend?.openChannel(device.deviceId) ?: true
        if (!opened) {
            callback.onTransportError(
                HiCarError(HiCarError.CODE_TRANSPORT_FAILED, "无法打开 USB 通道 (deviceId=${device.deviceId})"),
            )
            return false
        }
        attachedDeviceId = device.deviceId
        val pin = pinGenerator()
        callback.onBridgeLog(
            "USB Huawei/Honor device attached (vid=0x${device.vendorId.toString(16)}, pid=0x${device.productId.toString(16)}, " +
                "legacyTlv=${activeHandshake?.useLegacyAuthTlv})",
        )
        callback.onPairingCodeRequired(pin)
        return true
    }

    fun onDeviceDetached(deviceId: Int) {
        if (attachedDeviceId != null && attachedDeviceId == deviceId) {
            activeCallback?.onBridgeLog("USB device detached (deviceId=$deviceId)")
            backend?.closeChannel()
            attachedDeviceId = null
        }
    }

    fun stop() {
        val wasActive = active
        active = false
        attachedDeviceId = null
        runCatching { backend?.closeChannel() }
        if (wasActive) {
            activeCallback?.onBridgeLog("USB transport stopped")
        }
        activeCallback = null
        activeIdentity = null
        activeHandshake = null
    }
}
