package com.shilapi.xcertplay.mirroring

/**
 * Which mobile phone platform is the driver's primary setup.
 *
 * Configured during first-run onboarding or changed in Settings > Connection.
 */
enum class PrimaryPlatform(val key: String) {
    /** Apple iOS (CarPlay). */
    IOS("ios"),

    /** Android (Baidu CarLife+ Socket & Android Auto). */
    ANDROID("android"),
    ;

    companion object {
        fun fromKey(key: String?): PrimaryPlatform? =
            entries.firstOrNull { it.key == key }
    }
}
