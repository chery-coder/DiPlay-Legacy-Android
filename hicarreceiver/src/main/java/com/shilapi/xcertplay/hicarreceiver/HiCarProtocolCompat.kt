/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's :hicarreceiver module (OpenHC Huawei HiCar integration).
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 * References GGBondLab/OpenHC (https://github.com/GGBondLab/OpenHC) and
 * LinkeZhang/OpenHC (https://github.com/LinkeZhang/OpenHC).
 */
package com.shilapi.xcertplay.hicarreceiver

/**
 * Handshake compatibility target across HarmonyOS versions.
 *
 * - [AUTO]: Automatically negotiates NEXT features with safe fallback for HarmonyOS 4.x.
 * - [HARMONY_NEXT]: Aligns with upstream `GGBondLab/OpenHC` HarmonyOS 5/NEXT handshake.
 * - [HARMONY_4X]: Applies `LinkeZhang/OpenHC` HarmonyOS 4.x TLV framing and IPv4 SoftAP fallbacks.
 */
enum class HarmonyOsProfile {
    AUTO,
    HARMONY_NEXT,
    HARMONY_4X,
}

/**
 * Negotiated OpenHC protocol parameters derived from [HarmonyOsProfile] and head-unit Android SDK.
 */
data class HiCarHandshakeConfig(
    val profile: HarmonyOsProfile,
    val protocolVersion: String,
    val useLegacyAuthTlv: Boolean,
    val requireStrictPinSalt: Boolean,
    val preferIpv4SoftAp: Boolean,
    val maxFps: Int,
    val legacyAndroidWorkarounds: Boolean,
)

object HiCarProtocolCompat {

    fun resolve(profile: HarmonyOsProfile, sdkInt: Int): HiCarHandshakeConfig {
        val legacyAndroid = sdkInt in 23..28
        return when (profile) {
            HarmonyOsProfile.HARMONY_NEXT -> HiCarHandshakeConfig(
                profile = profile,
                protocolVersion = "3.0-next",
                useLegacyAuthTlv = false,
                requireStrictPinSalt = true,
                preferIpv4SoftAp = legacyAndroid,
                maxFps = if (legacyAndroid) 30 else 60,
                legacyAndroidWorkarounds = legacyAndroid,
            )

            HarmonyOsProfile.HARMONY_4X -> HiCarHandshakeConfig(
                profile = profile,
                protocolVersion = "2.1-hm4x",
                useLegacyAuthTlv = true,
                requireStrictPinSalt = false,
                preferIpv4SoftAp = true,
                maxFps = if (legacyAndroid) 30 else 60,
                legacyAndroidWorkarounds = legacyAndroid,
            )

            HarmonyOsProfile.AUTO -> HiCarHandshakeConfig(
                profile = profile,
                protocolVersion = "3.0-auto-hm4x",
                useLegacyAuthTlv = true,
                requireStrictPinSalt = false,
                preferIpv4SoftAp = true,
                maxFps = if (legacyAndroid) 30 else 60,
                legacyAndroidWorkarounds = legacyAndroid,
            )
        }
    }
}
