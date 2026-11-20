package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Test

class BootFrontingPolicyTest {

    private val home = setOf("com.android.launcher3", "com.example.desktop")

    @Test fun ownPackageStopsTheWatchdogWhenWindowFocused() {
        assertEquals(
            BootFrontingPolicy.Decision.STOP,
            BootFrontingPolicy.decide("com.shihab.diplay", "com.shihab.diplay", home, ownWindowFocused = true),
        )
    }

    @Test fun ownPackageWithoutFocusRetries() {
        // IKTCRS §1 (2026-11-19): the OEM desktop can cover DiPlay while its
        // task is still top, so a resumed Activity is not proof the user can
        // see it. An unfocused window must re-pull, not stop the watchdog.
        assertEquals(
            BootFrontingPolicy.Decision.RETRY,
            BootFrontingPolicy.decide("com.shihab.diplay", "com.shihab.diplay", home, ownWindowFocused = false),
        )
    }

    @Test fun ownPackageWithUnknownFocusRetries() {
        // Focus not yet reported (fresh process, Activity not started): same
        // as unknown foreground — re-pull, which is a no-op when the window
        // really is front.
        assertEquals(
            BootFrontingPolicy.Decision.RETRY,
            BootFrontingPolicy.decide("com.shihab.diplay", "com.shihab.diplay", home, ownWindowFocused = null),
        )
    }

    @Test fun launcherPackageRetries() {
        assertEquals(
            BootFrontingPolicy.Decision.RETRY,
            BootFrontingPolicy.decide("com.android.launcher3", "com.shihab.diplay", home),
        )
    }

    @Test fun otherAppIsSkipped() {
        assertEquals(
            BootFrontingPolicy.Decision.SKIP,
            BootFrontingPolicy.decide("com.example.music", "com.shihab.diplay", home),
        )
    }

    @Test fun unknownForegroundRetries() {
        assertEquals(
            BootFrontingPolicy.Decision.RETRY,
            BootFrontingPolicy.decide(null, "com.shihab.diplay", home),
        )
    }

    @Test fun ownPackageWinsOverHomeSet() {
        assertEquals(
            BootFrontingPolicy.Decision.STOP,
            BootFrontingPolicy.decide(
                "com.shihab.diplay",
                "com.shihab.diplay",
                home + "com.shihab.diplay",
                ownWindowFocused = true,
            ),
        )
    }
}
