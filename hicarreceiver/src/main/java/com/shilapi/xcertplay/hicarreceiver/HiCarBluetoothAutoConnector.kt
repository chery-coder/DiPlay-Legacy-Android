/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's :hicarreceiver module (OpenHC Huawei HiCar integration).
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 * References GGBondLab/OpenHC (https://github.com/GGBondLab/OpenHC) and
 * LinkeZhang/OpenHC (https://github.com/LinkeZhang/OpenHC).
 */
package com.shilapi.xcertplay.hicarreceiver

import java.util.Locale

/**
 * Bluetooth auto-reconnect coordinator for wireless Huawei HiCar (API 26+).
 *
 * Remembers previously paired HiCar phones, applies a cooldown window to prevent rapid
 * duplicate reconnect triggers from noisy head-unit Bluetooth stacks, and fires wireless
 * auto-reconnect only when the device is trusted and API 26+ is satisfied.
 */
class HiCarBluetoothAutoConnector(
    private val compatibility: HiCarCompatibility = HiCarCompatibility(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val reconnectCooldownMs: Long = DEFAULT_COOLDOWN_MS,
) {
    data class PairedDevice(
        val mac: String,
        val name: String,
        val lastConnectedMs: Long,
    )

    sealed class TriggerDecision {
        data class Triggered(val mac: String, val name: String) : TriggerDecision()
        data class Ignored(val reason: String) : TriggerDecision()
    }

    private val lock = Any()
    private val trustedDevices = LinkedHashMap<String, PairedDevice>()
    private val lastTriggerByMac = HashMap<String, Long>()

    @Volatile
    var enabled: Boolean = true

    @Volatile
    var lastConnectedDevice: PairedDevice? = null
        private set

    fun rememberPairedDevice(mac: String, name: String = "Huawei Phone") {
        val normalized = normalizeMac(mac) ?: return
        synchronized(lock) {
            trustedDevices[normalized] = PairedDevice(
                mac = normalized,
                name = name.ifBlank { "Huawei Phone" },
                lastConnectedMs = clockMs(),
            )
        }
    }

    fun forgetDevice(mac: String): Boolean {
        val normalized = normalizeMac(mac) ?: return false
        synchronized(lock) {
            lastTriggerByMac.remove(normalized)
            return trustedDevices.remove(normalized) != null
        }
    }

    fun isTrustedDevice(mac: String): Boolean {
        val normalized = normalizeMac(mac) ?: return false
        synchronized(lock) {
            return trustedDevices.containsKey(normalized)
        }
    }

    fun trustedDevices(): List<PairedDevice> = synchronized(lock) {
        trustedDevices.values.toList()
    }

    /**
     * Evaluates an incoming head-unit Bluetooth connection event and invokes [onAutoReconnect]
     * if auto-reconnect is enabled, API 26+ is met, the MAC is trusted, and cooldown has elapsed.
     */
    fun onBluetoothConnected(
        mac: String,
        deviceName: String? = null,
        onAutoReconnect: (mac: String, name: String) -> Boolean,
    ): TriggerDecision {
        if (!enabled) {
            return TriggerDecision.Ignored("bluetooth_auto_disabled")
        }
        if (!compatibility.isModeSupported(HiCarTransportMode.BLUETOOTH_AUTO)) {
            return TriggerDecision.Ignored("unsupported_sdk")
        }
        val normalized = normalizeMac(mac)
            ?: return TriggerDecision.Ignored("invalid_mac")

        val now = clockMs()
        val resolvedName: String
        synchronized(lock) {
            val paired = trustedDevices[normalized]
                ?: return TriggerDecision.Ignored("untrusted_device")
            val lastAttempt = lastTriggerByMac[normalized]
            if (lastAttempt != null && now - lastAttempt < reconnectCooldownMs) {
                return TriggerDecision.Ignored("cooldown_active")
            }
            lastTriggerByMac[normalized] = now
            resolvedName = deviceName?.takeIf { it.isNotBlank() } ?: paired.name
            val updated = paired.copy(name = resolvedName, lastConnectedMs = now)
            trustedDevices[normalized] = updated
            lastConnectedDevice = updated
        }

        val accepted = onAutoReconnect(normalized, resolvedName)
        return if (accepted) {
            TriggerDecision.Triggered(normalized, resolvedName)
        } else {
            TriggerDecision.Ignored("session_rejected")
        }
    }

    fun onBluetoothDisconnected(mac: String) {
        val normalized = normalizeMac(mac) ?: return
        synchronized(lock) {
            if (lastConnectedDevice?.mac == normalized) {
                lastConnectedDevice = null
            }
        }
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 10_000L

        fun normalizeMac(raw: String): String? {
            val cleaned = raw.trim().uppercase(Locale.US)
            return if (Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$").matches(cleaned)) cleaned else null
        }
    }
}
