package com.shilapi.xcertplay

/** DiPlay's own UI theme mode. Stable preference values; never persist enum ordinals. */
enum class AppThemeMode(val key: String) {
    SYSTEM("system"),
    DARK("dark"),
    LIGHT("light");

    companion object {
        fun fromKey(key: String?): AppThemeMode = entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

/**
 * Resolves whether DiPlay's own UI renders dark. SYSTEM follows the head unit's reported
 * night state; when the unit reports undefined, the previously applied theme is kept
 * instead of flipping (see [nightModeOrNull]). DARK and LIGHT ignore the system state.
 */
internal fun resolveAppNight(mode: AppThemeMode, systemNight: Boolean?, fallbackNight: Boolean): Boolean =
    when (mode) {
        AppThemeMode.SYSTEM -> systemNight ?: fallbackNight
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
    }
