/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's ICCOA CarLink receiver module (:carlinkreceiver),
 * licensed under the GNU Affero General Public License v3.0 (AGPL-3.0).
 * Informed by PiggyBackBayonet/MiAuto and guo-zhc/MiAuto (AGPL-3.0).
 */
package com.shilapi.xcertplay.carlink.receiver

import android.os.Build
import com.shilapi.xcertplay.carlink.contract.CarLinkAvailability
import com.shilapi.xcertplay.carlink.contract.CarLinkUnavailableReason

/**
 * Runtime ABI and SDK availability guard for ICCOA CarLink.
 *
 * ICCOA native libraries only ship for 64-bit ARM (`arm64-v8a`), and `icar-sdk.dex` is injected
 * only in local builds configured with `iccoa.sdk.dir` in `local.properties`. On 32-bit legacy
 * head units (`armeabi-v7a`) or builds without the injected SDK, this checker returns a structured
 * unavailable report so the UI can guide the driver cleanly without crashing.
 */
class CarLinkAvailabilityChecker(
    private val abiProvider: () -> Array<String> = DEFAULT_ABI_PROVIDER,
    private val sdkEntryCandidates: List<String> = DEFAULT_SDK_ENTRY_CLASSES,
    private val sdkClassProbe: (String) -> Boolean = DEFAULT_CLASS_PROBE,
) {

    fun check(): CarLinkAvailability {
        val abis = runCatching { abiProvider().filter { it.isNotBlank() } }.getOrDefault(emptyList())
        val hasArm64 = abis.any { it.equals(CarLinkAvailability.REQUIRED_ABI, ignoreCase = true) }
        if (!hasArm64) {
            return CarLinkAvailability(
                supported64BitAbis = abis,
                sdkPresent = false,
                sdkEntryClass = null,
                unavailableReason = CarLinkUnavailableReason.UNSUPPORTED_ABI_32BIT,
                detail = "ICCOA CarLink requires 64-bit arm64-v8a head-unit hardware " +
                    "(detected 64-bit ABIs: ${if (abis.isEmpty()) "none/32-bit" else abis.joinToString()}). " +
                    "Please use Baidu CarLife+ on 32-bit head units.",
            )
        }

        val foundClass = sdkEntryCandidates.firstOrNull { candidate ->
            runCatching { sdkClassProbe(candidate) }.getOrDefault(false)
        }
        if (foundClass == null) {
            return CarLinkAvailability(
                supported64BitAbis = abis,
                sdkPresent = false,
                sdkEntryClass = null,
                unavailableReason = CarLinkUnavailableReason.SDK_NOT_INJECTED,
                detail = "ICCOA CarLink runtime (icar-sdk.dex) is not injected in this build. " +
                    "Configure iccoa.sdk.dir in local.properties to inject local SDK binaries.",
            )
        }

        return CarLinkAvailability(
            supported64BitAbis = abis,
            sdkPresent = true,
            sdkEntryClass = foundClass,
            unavailableReason = CarLinkUnavailableReason.NONE,
            detail = "ICCOA CarLink ready ($foundClass, arm64-v8a)",
        )
    }

    companion object {
        val DEFAULT_SDK_ENTRY_CLASSES: List<String> = listOf(
            "com.ucar.vehiclesdk.UCarAdapter",
            "com.iccoa.carlink.CarLinkManager",
            "com.iccoa.icar.ICarManager",
            "com.iccoa.sdk.ICarLinkSdk",
            "com.xiaomi.carlink.CarLinkSdk",
        )

        val DEFAULT_ABI_PROVIDER: () -> Array<String> = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                Build.SUPPORTED_64_BIT_ABIS ?: emptyArray()
            } else {
                emptyArray()
            }
        }

        val DEFAULT_CLASS_PROBE: (String) -> Boolean = { className ->
            runCatching {
                Class.forName(className, false, CarLinkAvailabilityChecker::class.java.classLoader)
                true
            }.getOrDefault(false)
        }
    }
}
