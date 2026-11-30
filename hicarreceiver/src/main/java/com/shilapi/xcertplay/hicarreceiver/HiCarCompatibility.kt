/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's :hicarreceiver module (OpenHC Huawei HiCar integration).
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 * References GGBondLab/OpenHC (https://github.com/GGBondLab/OpenHC) and
 * LinkeZhang/OpenHC (https://github.com/LinkeZhang/OpenHC).
 */
package com.shilapi.xcertplay.hicarreceiver

import android.os.Build

/**
 * SDK version gate for Huawei HiCar (OpenHC) transports on DiPlay's `minSdk = 17` build.
 *
 * Backed by `LinkeZhang/OpenHC`'s `android4-support` (`minSdk = 16`) transport and platform stack:
 * - Wired USB (NCM + VpnService TUN) is supported from Android 4.2 (API 17+).
 * - Wireless hotspot QR & Bluetooth auto-reconnect (legacy personal hotspot + RFCOMM) are supported
 *   from Android 4.2 (API 17+).
 */
class HiCarCompatibility(
    private val sdkIntProvider: () -> Int = { defaultSdkInt() },
) {
    data class CompatibilityReport(
        val sdkInt: Int,
        val usbSupported: Boolean,
        val wirelessQrSupported: Boolean,
        val bluetoothAutoSupported: Boolean,
        val usbReason: String? = null,
        val wirelessReason: String? = null,
    ) {
        val anyModeSupported: Boolean
            get() = usbSupported || wirelessQrSupported || bluetoothAutoSupported
    }

    fun inspect(): CompatibilityReport {
        val sdk = sdkIntProvider()
        val usbOk = sdk >= MIN_USB_SDK
        val wirelessOk = sdk >= MIN_WIRELESS_SDK
        return CompatibilityReport(
            sdkInt = sdk,
            usbSupported = usbOk,
            wirelessQrSupported = wirelessOk,
            bluetoothAutoSupported = wirelessOk,
            usbReason = if (usbOk) null else "有线 USB HiCar 需要 Android 4.2 (API $MIN_USB_SDK) 及以上，当前为 API $sdk",
            wirelessReason = if (wirelessOk) null else "无线扫码/蓝牙回连 HiCar 需要 Android 4.2 (API $MIN_WIRELESS_SDK) 及以上，当前为 API $sdk",
        )
    }

    fun isModeSupported(mode: HiCarTransportMode): Boolean {
        val report = inspect()
        return when (mode) {
            HiCarTransportMode.USB -> report.usbSupported
            HiCarTransportMode.WIRELESS_QR -> report.wirelessQrSupported
            HiCarTransportMode.BLUETOOTH_AUTO -> report.bluetoothAutoSupported
        }
    }

    fun unsupportedReason(mode: HiCarTransportMode): String? {
        val report = inspect()
        return when (mode) {
            HiCarTransportMode.USB -> report.usbReason
            HiCarTransportMode.WIRELESS_QR,
            HiCarTransportMode.BLUETOOTH_AUTO -> report.wirelessReason
        }
    }

    fun recommendedMode(): HiCarTransportMode? {
        val report = inspect()
        return when {
            report.usbSupported -> HiCarTransportMode.USB
            report.wirelessQrSupported -> HiCarTransportMode.WIRELESS_QR
            else -> null
        }
    }

    companion object {
        const val MIN_USB_SDK = 17
        const val MIN_WIRELESS_SDK = 17

        private fun defaultSdkInt(): Int = runCatching { Build.VERSION.SDK_INT }.getOrDefault(17)
    }
}
