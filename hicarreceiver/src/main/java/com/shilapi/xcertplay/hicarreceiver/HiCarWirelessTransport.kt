/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's :hicarreceiver module (OpenHC Huawei HiCar integration).
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 * References GGBondLab/OpenHC (https://github.com/GGBondLab/OpenHC) and
 * LinkeZhang/OpenHC (https://github.com/LinkeZhang/OpenHC).
 */
package com.shilapi.xcertplay.hicarreceiver

import java.security.SecureRandom

/**
 * Abstraction for head-unit SoftAP / Wi-Fi P2P lifecycle and automatic Wi-Fi restoration on exit.
 */
interface HiCarWifiHotspotBackend {
    /** Captures whether head-unit station Wi-Fi was enabled before HiCar started its hotspot. */
    fun isStationWifiEnabled(): Boolean

    /** Starts a local SoftAP / P2P group for wireless HiCar projection. */
    fun startHotspot(ssid: String, passphrase: String, preferIpv4: Boolean): Boolean

    /** Stops the HiCar hotspot / P2P group. */
    fun stopHotspot()

    /** Restores head-unit station Wi-Fi to its previous state after HiCar exits. */
    fun restoreStationWifi(wasEnabled: Boolean)
}

/**
 * Lightweight no-op default backend used when platform Wi-Fi control is managed externally.
 */
class DefaultHiCarWifiHotspotBackend : HiCarWifiHotspotBackend {
    private var wifiEnabled = true
    var hotspotActive = false
        private set
    var wifiRestoreCount = 0
        private set

    override fun isStationWifiEnabled(): Boolean = wifiEnabled

    override fun startHotspot(ssid: String, passphrase: String, preferIpv4: Boolean): Boolean {
        hotspotActive = true
        return true
    }

    override fun stopHotspot() {
        hotspotActive = false
    }

    override fun restoreStationWifi(wasEnabled: Boolean) {
        wifiEnabled = wasEnabled
        wifiRestoreCount++
    }
}

/**
 * Wireless Hotspot QR + Bluetooth-assisted Wi-Fi transport for OpenHC (Huawei HiCar).
 *
 * - Strictly gated to Android 8.0 (API 26+).
 * - Generates a deterministic/verifiable QR pairing payload (`hicar://pair?...`) and 6-digit PIN.
 * - Captures head-unit Wi-Fi state before starting SoftAP and automatically restores it on [stop].
 */
class HiCarWirelessTransport(
    private val compatibility: HiCarCompatibility = HiCarCompatibility(),
    private val wifiBackend: HiCarWifiHotspotBackend = DefaultHiCarWifiHotspotBackend(),
    private val secretGenerator: () -> String = { "%08x".format(SecureRandom().nextInt()) },
    private val pinGenerator: () -> String = { "%06d".format(SecureRandom().nextInt(1_000_000)) },
) {
    @Volatile
    var active: Boolean = false
        private set

    @Volatile
    var lastPairingInfo: HiCarPairingInfo? = null
        private set

    @Volatile
    var wifiRestoredOnLastStop: Boolean = false
        private set

    private var stationWifiWasEnabled: Boolean = false
    private var activeCallback: HiCarTransportBridge.BridgeCallback? = null

    fun startQrDiscovery(
        identity: HiCarIdentity,
        displayConfig: HiCarDisplayConfig,
        handshake: HiCarHandshakeConfig,
        callback: HiCarTransportBridge.BridgeCallback,
    ): Boolean {
        return startInternal(
            identity = identity,
            displayConfig = displayConfig,
            handshake = handshake,
            bluetoothMacOverride = null,
            callback = callback,
        )
    }

    fun startBluetoothAutoReconnect(
        identity: HiCarIdentity,
        displayConfig: HiCarDisplayConfig,
        handshake: HiCarHandshakeConfig,
        bluetoothMac: String,
        callback: HiCarTransportBridge.BridgeCallback,
    ): Boolean {
        return startInternal(
            identity = identity,
            displayConfig = displayConfig,
            handshake = handshake,
            bluetoothMacOverride = bluetoothMac,
            callback = callback,
        )
    }

    private fun startInternal(
        identity: HiCarIdentity,
        displayConfig: HiCarDisplayConfig,
        handshake: HiCarHandshakeConfig,
        bluetoothMacOverride: String?,
        callback: HiCarTransportBridge.BridgeCallback,
    ): Boolean {
        val mode = if (bluetoothMacOverride != null) {
            HiCarTransportMode.BLUETOOTH_AUTO
        } else {
            HiCarTransportMode.WIRELESS_QR
        }
        if (!compatibility.isModeSupported(mode)) {
            val reason = compatibility.unsupportedReason(mode)
                ?: "无线 HiCar 需要 Android 8.0 (API 26) 及以上"
            callback.onTransportError(HiCarError(HiCarError.CODE_UNSUPPORTED_SDK, reason, recoverable = false))
            return false
        }

        stop()
        stationWifiWasEnabled = runCatching { wifiBackend.isStationWifiEnabled() }.getOrDefault(false)
        wifiRestoredOnLastStop = false

        val ssid = "HiCar-${identity.modelId.take(6)}"
        val passphrase = "hc${secretGenerator()}"
        val started = runCatching {
            wifiBackend.startHotspot(ssid, passphrase, handshake.preferIpv4SoftAp)
        }.getOrDefault(false)

        if (!started) {
            runCatching { wifiBackend.restoreStationWifi(stationWifiWasEnabled) }
            wifiRestoredOnLastStop = true
            callback.onTransportError(
                HiCarError(HiCarError.CODE_TRANSPORT_FAILED, "启动无线 HiCar 热点失败，已恢复车机 Wi-Fi"),
            )
            return false
        }

        active = true
        activeCallback = callback

        val pin = pinGenerator()
        val btMac = (bluetoothMacOverride?.takeIf { it.isNotBlank() } ?: identity.bluetoothMac)?.uppercase()
        val qrPayload = buildQrPayload(
            deviceName = identity.modelName,
            bluetoothMac = btMac,
            modelId = identity.modelId,
            subModelId = identity.subModelId,
            pinCode = pin,
            ability = identity.ability,
        )

        val info = HiCarPairingInfo(
            pinCode = pin,
            qrPayload = qrPayload,
            hotspotSsid = ssid,
            bluetoothMac = btMac,
        )
        lastPairingInfo = info

        callback.onBridgeLog(
            "Wireless transport active (ssid=$ssid, proto=${handshake.protocolVersion}, " +
                "ipv4SoftAp=${handshake.preferIpv4SoftAp}, ${displayConfig.width}x${displayConfig.height}, " +
                "${identity.redactedSummary()})",
        )
        callback.onPairingInfo(info)
        return true
    }

    fun stop() {
        if (!active) return
        active = false
        runCatching { wifiBackend.stopHotspot() }
        runCatching { wifiBackend.restoreStationWifi(stationWifiWasEnabled) }
        wifiRestoredOnLastStop = true
        activeCallback?.onBridgeLog("Wireless transport stopped; head-unit Wi-Fi restored=$stationWifiWasEnabled")
        activeCallback = null
    }

    companion object {
        /**
         * Builds the standard Huawei HiCar / upstream OpenHC connection QR URI:
         * `hicar://car/connect?devicename=<name>&mac=<BT_MAC>&moduleid=<6-digit>&submoduleid=<2-digit>&pin=<6-digit>&ability=<mask>`
         */
        fun buildQrPayload(
            deviceName: String = "OpenHC",
            bluetoothMac: String? = null,
            modelId: String,
            subModelId: String = HiCarIdentity.DEFAULT_SUB_MODEL_ID,
            pinCode: String,
            ability: Int = HiCarIdentity.DEFAULT_ABILITY,
        ): String {
            val safeName = runCatching {
                java.net.URLEncoder.encode(deviceName.trim().ifEmpty { "OpenHC" }, "UTF-8").replace("+", "%20")
            }.getOrDefault("OpenHC")
            val normalizedMac = bluetoothMac?.trim()?.uppercase().orEmpty()
            val normalizedModuleId = modelId.trim().let { raw ->
                if (raw.length >= 6) raw.take(6) else raw.padStart(6, '0')
            }
            val normalizedSubModuleId = subModelId.trim().ifEmpty { HiCarIdentity.DEFAULT_SUB_MODEL_ID }
                .let { raw -> if (raw.length >= 2) raw.take(2) else raw.padStart(2, '0') }

            val sb = StringBuilder("hicar://car/connect?")
            sb.append("devicename=").append(safeName)
            if (normalizedMac.isNotEmpty()) {
                sb.append("&mac=").append(normalizedMac)
            }
            sb.append("&moduleid=").append(normalizedModuleId)
            sb.append("&submoduleid=").append(normalizedSubModuleId)
            sb.append("&pin=").append(pinCode.trim())
            sb.append("&ability=").append(ability.coerceAtLeast(1))
            return sb.toString()
        }
    }
}
