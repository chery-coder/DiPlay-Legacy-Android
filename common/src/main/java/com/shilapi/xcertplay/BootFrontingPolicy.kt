package com.shilapi.xcertplay

/**
 * Pure decision for the boot fronting watchdog (IKTCRS §1): after boot, DiPlay
 * may only re-pull itself forward when the foreground is a home screen — never
 * over another app the driver opened, and never once it is already in front.
 *
 * The foreground package is only knowable on pre-Lollipop units (see
 * [HomeScreenMonitor.foregroundPackage]); on API 21+ it is unknown, and the
 * watchdog keeps retrying as before rather than guessing.
 */
internal object BootFrontingPolicy {

    enum class Decision {
        /** Foreground is a home screen (or unknown): pull DiPlay forward. */
        RETRY,

        /** Foreground is another app: leave it alone this round. */
        SKIP,

        /** DiPlay itself is in front: stop watching. */
        STOP,
    }

    /**
     * Whether the host Activity's window currently holds input focus, as last
     * reported by CarPlayHostActivity.onWindowFocusChanged. Null before any
     * focus change (fresh process, or the Activity has not started yet).
     *
     * IKTCRS §1 (2026-11-19): on some head units the OEM desktop is drawn over
     * DiPlay while DiPlay's own task is still top, so getRunningTasks reports
     * the app as foreground even though the user sees the desktop. A resumed
     * Activity is not proof the user can see it — only window focus is. The
     * watchdog must not conclude "already in front" while the window is
     * unfocused (or its focus is still unknown at boot time); it re-pulls
     * instead, which is a no-op when the window really is front.
     */
    @Volatile
    var ownWindowFocused: Boolean? = null

    fun decide(
        foregroundPackage: String?,
        ownPackage: String,
        homePackages: Set<String>,
        ownWindowFocused: Boolean? = null,
    ): Decision =
        when {
            foregroundPackage == ownPackage && ownWindowFocused == true -> Decision.STOP
            foregroundPackage == ownPackage -> Decision.RETRY
            foregroundPackage == null -> Decision.RETRY
            foregroundPackage in homePackages -> Decision.RETRY
            else -> Decision.SKIP
        }
}
