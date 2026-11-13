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
}
