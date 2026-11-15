package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Test

class AppThemeModeTest {
    @Test fun fromKeyMapsStableValuesAndDefaultsToSystem() {
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromKey("system"))
        assertEquals(AppThemeMode.DARK, AppThemeMode.fromKey("dark"))
        assertEquals(AppThemeMode.LIGHT, AppThemeMode.fromKey("light"))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromKey("bogus"))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromKey(null))
    }

    @Test fun systemModeFollowsTheReportedNightState() {
        assertEquals(true, resolveAppNight(AppThemeMode.SYSTEM, true, false))
        assertEquals(false, resolveAppNight(AppThemeMode.SYSTEM, false, true))
    }

    @Test fun systemModeKeepsThePreviousThemeWhenTheUnitReportsUndefined() {
        assertEquals(true, resolveAppNight(AppThemeMode.SYSTEM, null, true))
        assertEquals(false, resolveAppNight(AppThemeMode.SYSTEM, null, false))
    }

    @Test fun manualModesIgnoreTheSystemState() {
        for (systemNight in listOf(true, false, null)) {
            assertEquals(true, resolveAppNight(AppThemeMode.DARK, systemNight, false))
            assertEquals(false, resolveAppNight(AppThemeMode.LIGHT, systemNight, true))
        }
    }

    @Test fun timeWindowNightRunsFrom1830To0600() {
        assertEquals(true, isNightByTimeWindow(0))
        assertEquals(true, isNightByTimeWindow(359))
        assertEquals(false, isNightByTimeWindow(360))
        assertEquals(false, isNightByTimeWindow(720))
        assertEquals(false, isNightByTimeWindow(1109))
        assertEquals(true, isNightByTimeWindow(1110))
        assertEquals(true, isNightByTimeWindow(1439))
    }

    @Test fun timeWindowOnlyFillsAnUndefinedReportedState() {
        assertEquals(true, effectiveSystemNight(true, true, 720))
        assertEquals(false, effectiveSystemNight(false, true, 0))
        assertEquals(true, effectiveSystemNight(null, true, 0))
        assertEquals(false, effectiveSystemNight(null, true, 720))
        assertEquals(null, effectiveSystemNight(null, false, 0))
    }

    @Test fun boundaryDelayLandsOneSecondPastTheNextBoundary() {
        assertEquals(45_001_000L, millisUntilNextThemeBoundary(360, 0, 0))
        assertEquals(1_001L, millisUntilNextThemeBoundary(1109, 59, 999))
        assertEquals(41_401_000L, millisUntilNextThemeBoundary(1110, 0, 0))
        assertEquals(2_000L, millisUntilNextThemeBoundary(359, 59, 0))
        assertEquals(21_602_000L, millisUntilNextThemeBoundary(1439, 59, 0))
    }
}
