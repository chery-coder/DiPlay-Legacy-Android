package com.shilapi.xcertplay.carlink.contract

/**
 * Structured reason when ICCOA CarLink cannot run on the current head unit or build.
 */
enum class CarLinkUnavailableReason {
    NONE,
    UNSUPPORTED_ABI_32BIT,
    SDK_NOT_INJECTED,
    BLUETOOTH_UNAVAILABLE,
    WIFI_P2P_UNAVAILABLE,
}

/**
 * Runtime capability report for ICCOA CarLink.
 *
 * ICCOA native libraries only ship for 64-bit ARM (`arm64-v8a`), and closed-source runtime
 * binaries (`icar-sdk.dex` / `.so`) are injected only in local builds via `local.properties`.
 * Legacy 32-bit head units or builds without the external SDK degrade gracefully instead of
 * crashing.
 */
data class CarLinkAvailability(
    val supported64BitAbis: List<String>,
    val sdkPresent: Boolean,
    val sdkEntryClass: String? = null,
    val unavailableReason: CarLinkUnavailableReason = CarLinkUnavailableReason.NONE,
    val detail: String = "",
) {
    val hasArm64Abi: Boolean
        get() = supported64BitAbis.any { it.equals(REQUIRED_ABI, ignoreCase = true) }

    val isAvailable: Boolean
        get() = hasArm64Abi && sdkPresent && unavailableReason == CarLinkUnavailableReason.NONE

    companion object {
        const val REQUIRED_ABI = "arm64-v8a"
    }
}
