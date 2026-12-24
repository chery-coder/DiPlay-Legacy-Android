package com.shilapi.xcertplay

/** DiPlay's own UI theme mode. Stable preference values; never persist enum ordinals. */
enum class AppThemeMode(val key: String) {
    SYSTEM("system"),
    CARPLAY("carplay"),
    DARK("dark"),
    LIGHT("light"),
    AMAP("amap");

    companion object {
        fun fromKey(key: String?): AppThemeMode = entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

/**
 * Resolves whether DiPlay's own UI renders dark. SYSTEM follows the head unit's reported
 * night state; when the unit reports undefined, the previously applied theme is kept
 * instead of flipping (see [nightModeOrNull]). CARPLAY mirrors CarPlay's day/night mode.
 * DARK and LIGHT ignore the system state. AMAP follows the last Amap Auto day/night broadcast,
 * falling back to system/previous state until the first broadcast arrives.
 */
internal fun resolveAppNight(
    mode: AppThemeMode,
    systemNight: Boolean?,
    fallbackNight: Boolean,
    amapNight: Boolean? = AmapDayNightObserver.lastKnownNight,
    carPlayNight: Boolean? = null,
): Boolean =
    when (mode) {
        AppThemeMode.SYSTEM -> systemNight ?: fallbackNight
        AppThemeMode.CARPLAY -> carPlayNight ?: systemNight ?: fallbackNight
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
        AppThemeMode.AMAP -> amapNight ?: systemNight ?: fallbackNight
    }

/** Resolves CarPlay's current day/night polarity for DiPlay UI surfaces following CarPlay mode. */
internal fun resolveCarPlayNightForApp(
    carPlayMode: CarPlayNightMode,
    rawSystemNight: Boolean?,
    fallbackNight: Boolean,
    schedule: CarPlayNightSchedule,
    minuteOfDay: Int = currentMinuteOfDay(),
    amapNight: Boolean? = AmapDayNightObserver.lastKnownNight,
    liveCarPlayNight: Boolean? = CarPlayNightState.lastKnownNight,
): Boolean {
    // When CarPlayHostActivity is alive it records the exact night value last applied
    // to the iPhone. "Follow CarPlay day/night" must mirror that state even if a
    // recomputation from a mode/schedule or the head unit's uiMode disagrees.
    if (liveCarPlayNight != null) return liveCarPlayNight
    return when (carPlayMode) {
        CarPlayNightMode.DAY -> false
        CarPlayNightMode.NIGHT -> true
        CarPlayNightMode.SCHEDULE -> schedule.isNight(minuteOfDay)
        CarPlayNightMode.AMAP -> amapNight ?: rawSystemNight ?: fallbackNight
        CarPlayNightMode.AMBIENT -> rawSystemNight ?: fallbackNight
        CarPlayNightMode.SYSTEM -> rawSystemNight ?: fallbackNight
    }
}

/** Single entry point for resolving DiPlay's own UI night mode from persisted preferences. */
internal fun resolveAppNightForContext(
    context: android.content.Context,
    uiMode: Int = context.resources.configuration.uiMode,
    fallbackNight: Boolean = true,
): Boolean {
    val rawSystemNight = nightModeOrNull(uiMode)
    val appMode = AirPlayPersistence.loadAppThemeMode(context)
    val effectiveSystem = effectiveSystemNight(
        rawSystemNight,
        AirPlayPersistence.loadAppThemeTimeWindow(context),
        window = AirPlayPersistence.loadAppThemeNightWindow(context),
    )
    val carPlayNight = if (appMode == AppThemeMode.CARPLAY) {
        resolveCarPlayNightForApp(
            carPlayMode = AirPlayPersistence.loadCarPlayNightMode(context),
            rawSystemNight = rawSystemNight,
            fallbackNight = fallbackNight,
            schedule = AirPlayPersistence.loadCarPlayNightSchedule(context),
        )
    } else null
    return resolveAppNight(
        mode = appMode,
        systemNight = effectiveSystem,
        fallbackNight = fallbackNight,
        carPlayNight = carPlayNight,
    )
}

/** Default local-time night window for the app-theme fallback, in minutes after midnight. */
internal const val APP_THEME_TIME_WINDOW_NIGHT_START_MINUTES = 18 * 60 + 30
internal const val APP_THEME_TIME_WINDOW_NIGHT_END_MINUTES = 6 * 60
private const val MINUTES_PER_DAY = 24 * 60

/**
 * The user-adjustable night window for the app-theme fallback. Semantics
 * mirror [CarPlayNightSchedule]: a window whose start equals its end is
 * empty (always day); otherwise night runs from start (inclusive) to end
 * (exclusive), wrapping past midnight when start is after end.
 */
data class AppThemeNightWindow(
    val startMinute: Int = APP_THEME_TIME_WINDOW_NIGHT_START_MINUTES,
    val endMinute: Int = APP_THEME_TIME_WINDOW_NIGHT_END_MINUTES,
) {
    init {
        require(startMinute in 0 until MINUTES_PER_DAY && endMinute in 0 until MINUTES_PER_DAY)
    }

    fun isNight(minuteOfDay: Int): Boolean = when {
        startMinute == endMinute -> false
        startMinute < endMinute -> minuteOfDay in startMinute until endMinute
        else -> minuteOfDay >= startMinute || minuteOfDay < endMinute
    }
}

/** Pure window check: [minuteOfDay] is local minutes after midnight, 0..1439. */
internal fun isNightByTimeWindow(
    minuteOfDay: Int,
    window: AppThemeNightWindow = AppThemeNightWindow(),
): Boolean = window.isNight(minuteOfDay)

internal fun currentMinuteOfDay(): Int {
    val calendar = com.shilapi.xcertplay.airplay.TrustedWallClock.localCalendar()
    return calendar.get(java.util.Calendar.HOUR_OF_DAY) * 60 +
        calendar.get(java.util.Calendar.MINUTE)
}

/**
 * Decides the night state for Follow-system mode. With the time window
 * enabled, the window always wins — the head unit's reported state is
 * ignored, because some units report a stuck value (constant night)
 * that would otherwise keep the fallback from ever engaging. With the
 * window off, the reported state passes through untouched, and null
 * stays null so the caller keeps the previously applied theme.
 */
internal fun effectiveSystemNight(
    systemNight: Boolean?,
    useTimeWindow: Boolean,
    minuteOfDay: Int = currentMinuteOfDay(),
    window: AppThemeNightWindow = AppThemeNightWindow(),
): Boolean? = if (useTimeWindow) isNightByTimeWindow(minuteOfDay, window) else systemNight

/**
 * Milliseconds from the given local wall-clock reading until the next
 * window boundary (the window's start or end, whichever comes first),
 * landing one second past it so the minute has actually turned over.
 * Always positive.
 */
internal fun millisUntilNextThemeBoundary(
    minuteOfDay: Int,
    secondOfMinute: Int,
    millisecondOfSecond: Int,
    window: AppThemeNightWindow = AppThemeNightWindow(),
): Long {
    val first = minOf(window.startMinute, window.endMinute)
    val second = maxOf(window.startMinute, window.endMinute)
    val nextBoundary = when {
        minuteOfDay < first -> first
        minuteOfDay < second -> second
        else -> first + MINUTES_PER_DAY
    }
    return (nextBoundary - minuteOfDay) * 60_000L -
        secondOfMinute * 1_000L - millisecondOfSecond + 1_000L
}
