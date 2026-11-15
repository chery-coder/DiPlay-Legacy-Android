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

/** Local-time night window for the app-theme fallback, in minutes after midnight. */
internal const val APP_THEME_TIME_WINDOW_NIGHT_START_MINUTES = 18 * 60 + 30
internal const val APP_THEME_TIME_WINDOW_NIGHT_END_MINUTES = 6 * 60
private const val MINUTES_PER_DAY = 24 * 60

/** Pure window check: [minuteOfDay] is local minutes after midnight, 0..1439. */
internal fun isNightByTimeWindow(minuteOfDay: Int): Boolean =
    minuteOfDay >= APP_THEME_TIME_WINDOW_NIGHT_START_MINUTES ||
        minuteOfDay < APP_THEME_TIME_WINDOW_NIGHT_END_MINUTES

internal fun currentMinuteOfDay(): Int {
    val calendar = java.util.Calendar.getInstance()
    return calendar.get(java.util.Calendar.HOUR_OF_DAY) * 60 +
        calendar.get(java.util.Calendar.MINUTE)
}

/**
 * Fills a missing reported night state from the local-time window when the
 * user enabled the fallback. A reported state (true/false) is returned
 * untouched — the head unit's own day/night state always wins. With the
 * fallback off, null stays null and the caller keeps the previously
 * applied theme.
 */
internal fun effectiveSystemNight(
    systemNight: Boolean?,
    useTimeWindow: Boolean,
    minuteOfDay: Int = currentMinuteOfDay(),
): Boolean? = systemNight ?: if (useTimeWindow) isNightByTimeWindow(minuteOfDay) else null

/**
 * Milliseconds from the given local wall-clock reading until the next
 * window boundary (06:00 or 18:30), landing one second past it so the
 * minute has actually turned over. Always positive.
 */
internal fun millisUntilNextThemeBoundary(
    minuteOfDay: Int,
    secondOfMinute: Int,
    millisecondOfSecond: Int,
): Long {
    val nextBoundary = when {
        minuteOfDay < APP_THEME_TIME_WINDOW_NIGHT_END_MINUTES -> APP_THEME_TIME_WINDOW_NIGHT_END_MINUTES
        minuteOfDay < APP_THEME_TIME_WINDOW_NIGHT_START_MINUTES -> APP_THEME_TIME_WINDOW_NIGHT_START_MINUTES
        else -> APP_THEME_TIME_WINDOW_NIGHT_END_MINUTES + MINUTES_PER_DAY
    }
    return (nextBoundary - minuteOfDay) * 60_000L -
        secondOfMinute * 1_000L - millisecondOfSecond + 1_000L
}
