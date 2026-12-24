package com.shilapi.xcertplay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.SurfaceView
import android.view.View
import androidx.core.content.ContextCompat
import com.shilapi.xcertplay.media.AndroidMediaSink

/** Owns the camera broadcast allowlist and decoder recovery timers for a single window. */
internal class CarPlayReverseCamera(
    private val activity: CarPlayHostActivity,
    private val mainHandler: Handler,
    private val sessionActive: () -> Boolean,
    private val fallbackView: () -> SurfaceView?,
    private val sink: () -> AndroidMediaSink?,
    private val isCameraActive: () -> Boolean,
    private val setCameraActive: (Boolean) -> Unit,
    private val reapplyVideoLayout: () -> Unit,
    private val appendLog: (String) -> Unit,
) {
    // Issues #300/#302/#307: listen for reverse camera exit broadcasts sent by head unit ROMs
    // (Yecon, Mstar, TS, SYU, etc.) to immediately refresh video and reapply layout.
    // Issue #315 adds the enter half for the legacy cold-start strategy.
    val receiver: BroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                "com.yecon.action.BACKCAR_STOP",
                "android.intent.action.BACK_CAR_STOP",
                "com.mstar.backcar.stop",
                "android.intent.action.BACKCAR_OFF",
                "com.autochips.backcar.stop",
                "xy.android.intent.action.BACKCAR_OFF",
                "com.xy.backcar.stop",
                "action.backcar.stop" -> {
                    handleReverseCameraExit(action)
                }
                "com.yecon.action.BACKCAR_START",
                "android.intent.action.BACK_CAR_START",
                "com.mstar.backcar.start",
                "android.intent.action.BACKCAR_ON",
                "com.autochips.backcar.start",
                "xy.android.intent.action.BACKCAR_ON",
                "com.xy.backcar.start",
                "action.backcar.start" -> {
                    handleReverseCameraEnter(action)
                }
                "com.syu.canbus.action.BACKCAR",
                "com.android.internal.car.ACTION_CAMERA_STATUS",
                "com.ts.car.backcar" -> {
                    val state = intent.getIntExtra("state", -1).takeIf { it != -1 }
                        ?: intent.getIntExtra("status", -1).takeIf { it != -1 }
                        ?: intent.getIntExtra("camerastatus", -1)
                    if (state == 0) {
                        handleReverseCameraExit("$action(state=$state)")
                    } else if (state == 1) {
                        // State-carrying broadcasts use 1 for camera-on by the
                        // same convention that reads 0 as camera-off above.
                        handleReverseCameraEnter("$action(state=$state)")
                    }
                }
            }
        }
    }

    /** Issue #315: true between a legacy reverse-enter and its delayed cold start. */
    private var legacyReverseActive = false
    /** Decoder released + SurfaceView hidden by the legacy reverse path. */
    private var legacyReverseSuspended = false
    /** Exit broadcast arrived; waiting for window focus to restore the legacy decoder. */
    private var legacyReverseExitPending = false
    private var legacyReverseExitAtMs = 0L
    private var legacyMissingExitCheckScheduled = false
    private var reverseCameraActiveSinceMs = 0L
    private var reverseExitRestoreAttempts = 0
    private var legacyReverseResumeAttempts = 0

    fun blocksFocusRefresh(): Boolean = isCameraActive() &&
        SystemClock.elapsedRealtime() - reverseCameraActiveSinceMs < REVERSE_ACTIVE_GATE_CAP_MILLIS

    /** If an exit broadcast never arrives, focus returning to DiPlay is the fallback cue. */
    private val legacyMissingExitFallbackRunnable = Runnable {
        legacyMissingExitCheckScheduled = false
        if (!sessionActive() || activity.isDestroyed || activity.isFinishing) return@Runnable
        if (!legacyReverseActive || !legacyReverseSuspended || !isCameraActive()) return@Runnable
        if (!activity.hasWindowFocus()) return@Runnable
        // performLegacyRestore() owns clearing legacyReverseActive as well.
        appendLog("Display: legacy reverse exit broadcast missing; restoring after focus returned")
        performLegacyRestore()
    }

    /**
     * Post-exit picture restore. An exit broadcast is a claim, not a proof:
     * CAN status broadcasts flap (a momentary camera-off state in the
     * middle of a manoeuvre), and rebuilding the video surface the instant
     * one arrives lets the returning CarPlay picture displace a reverse
     * camera that is still up — which then does not come back until the
     * next gear change, leaving CarPlay on screen for the rest of the
     * manoeuvre. So the restore waits briefly, runs only while this window
     * actually holds focus (the camera owns focus while it is up),
     * re-checks a few times, and is cancelled outright if reverse
     * re-engages. When it stands down unfocused, the focus-gain refresh
     * remains as the fallback for the genuine exit.
     */
    private val reverseExitRestoreRunnable: Runnable = Runnable {
        if (activity.isDestroyed || activity.isFinishing || !sessionActive()) {
            setCameraActive(false)
            return@Runnable
        }
        if (!activity.hasWindowFocus()) {
            if (++reverseExitRestoreAttempts <= REVERSE_EXIT_RESTORE_MAX_ATTEMPTS) {
                mainHandler.postDelayed(reverseExitRestoreRunnable, REVERSE_EXIT_RESTORE_RECHECK_MILLIS)
            } else {
                setCameraActive(false)
            }
            return@Runnable
        }
        setCameraActive(false)
        fallbackView()?.visibility = View.VISIBLE
        sink()?.refreshPicture(SCREEN_TYPE_MAIN)
        reapplyVideoLayout()
        fallbackView()?.invalidate()
        mainHandler.postDelayed({
            if (sessionActive() && !activity.isDestroyed && !activity.isFinishing && activity.hasWindowFocus()) {
                sink()?.refreshPicture(SCREEN_TYPE_MAIN)
            }
        }, 300)
    }

    /** Issue #315: delayed cold start after reverse exit; cancelled if reverse re-engages. */
    private val legacyReverseResumeRunnable: Runnable = Runnable {
        if (activity.isDestroyed || activity.isFinishing) {
            setCameraActive(false)
            return@Runnable
        }
        if (!sessionActive()) {
            // The CarPlay session ended while reversing. The next session gets a
            // fresh decoder, but the shared SurfaceView must not stay invisible.
            setCameraActive(false)
            legacyReverseExitPending = false
            legacyReverseSuspended = false
            fallbackView()?.visibility = View.VISIBLE
            return@Runnable
        }
        // Same discipline as the post-exit restore: the delayed cold start
        // must not rebuild the video while the camera still owns the
        // screen (a flapped exit broadcast schedules it just the same).
        // If focus has still not returned after this budget, keep the pending
        // restore state: onWindowFocusGained() resumes the decoder when the
        // user finally returns to DiPlay instead of leaving the SurfaceView
        // invisible and the decoder suspended forever.
        if (!activity.hasWindowFocus()) {
            if (++legacyReverseResumeAttempts <= LEGACY_REVERSE_RESUME_MAX_ATTEMPTS) {
                mainHandler.postDelayed(legacyReverseResumeRunnable, LEGACY_REVERSE_RESUME_RECHECK_MILLIS)
            } else {
                setCameraActive(false)
            }
            return@Runnable
        }
        performLegacyRestore()
    }

    private fun performLegacyRestore() {
        mainHandler.removeCallbacks(legacyReverseResumeRunnable)
        mainHandler.removeCallbacks(legacyMissingExitFallbackRunnable)
        legacyMissingExitCheckScheduled = false
        legacyReverseExitPending = false
        legacyReverseSuspended = false
        legacyReverseActive = false
        setCameraActive(false)
        fallbackView()?.visibility = View.VISIBLE
        if (sessionActive()) sink()?.resumeVideoFromReverse(SCREEN_TYPE_MAIN)
        reapplyVideoLayout()
        fallbackView()?.invalidate()
    }

    /**
     * Called when CarPlayHostActivity regains window focus. Completes a legacy
     * restore that timed out while another window owned focus, and catches
     * head units whose reverse-exit broadcast is never delivered.
     */
    fun onWindowFocusGained() {
        if (activity.isDestroyed || activity.isFinishing) return
        if (legacyReverseExitPending) {
            val sinceExit = SystemClock.elapsedRealtime() - legacyReverseExitAtMs
            if (sinceExit >= LEGACY_REVERSE_COLD_START_DELAY_MILLIS) {
                if (sessionActive()) performLegacyRestore() else {
                    legacyReverseExitPending = false
                    legacyReverseSuspended = false
                    setCameraActive(false)
                    fallbackView()?.visibility = View.VISIBLE
                }
            }
            return
        }
        if (legacyReverseActive && legacyReverseSuspended && isCameraActive() &&
            !legacyMissingExitCheckScheduled
        ) {
            legacyMissingExitCheckScheduled = true
            mainHandler.removeCallbacks(legacyMissingExitFallbackRunnable)
            mainHandler.postDelayed(
                legacyMissingExitFallbackRunnable,
                LEGACY_REVERSE_MISSING_EXIT_GRACE_MILLIS,
            )
        }
    }

    fun register() {
        val reverseFilter = IntentFilter().apply {
            addAction("com.yecon.action.BACKCAR_STOP")
            addAction("android.intent.action.BACK_CAR_STOP")
            addAction("com.mstar.backcar.stop")
            addAction("android.intent.action.BACKCAR_OFF")
            addAction("com.autochips.backcar.stop")
            addAction("xy.android.intent.action.BACKCAR_OFF")
            addAction("com.xy.backcar.stop")
            addAction("action.backcar.stop")
            // Issue #315: legacy cold start also needs the enter half, so the
            // codec can be released before the reverse layer takes over.
            addAction("com.yecon.action.BACKCAR_START")
            addAction("android.intent.action.BACK_CAR_START")
            addAction("com.mstar.backcar.start")
            addAction("android.intent.action.BACKCAR_ON")
            addAction("com.autochips.backcar.start")
            addAction("xy.android.intent.action.BACKCAR_ON")
            addAction("com.xy.backcar.start")
            addAction("action.backcar.start")
            addAction("com.syu.canbus.action.BACKCAR")
            addAction("com.android.internal.car.ACTION_CAMERA_STATUS")
            addAction("com.ts.car.backcar")
        }
        // These actions originate in the OEM's separate camera / CAN service.
        // Keep only the exact allowlisted actions and retain the focus check before restoration.
        runCatching {
            ContextCompat.registerReceiver(activity, receiver, reverseFilter, ContextCompat.RECEIVER_EXPORTED)
        }.onFailure { error ->
            Log.w(TAG, "Reverse camera broadcasts unavailable", error)
            appendLog("Display: reverse camera registration failed: ${error.javaClass.simpleName}")
        }
    }

    private fun handleReverseCameraEnter(source: String) {
        // A (re-)engagement cancels any post-exit restore or cold start
        // still waiting to run, whatever recovery strategy is enabled.
        mainHandler.removeCallbacks(reverseExitRestoreRunnable)
        mainHandler.removeCallbacks(legacyReverseResumeRunnable)
        mainHandler.removeCallbacks(legacyMissingExitFallbackRunnable)
        legacyMissingExitCheckScheduled = false
        legacyReverseExitPending = false
        reverseExitRestoreAttempts = 0
        legacyReverseResumeAttempts = 0
        if (!isCameraActive()) {
            setCameraActive(true)
            reverseCameraActiveSinceMs = SystemClock.elapsedRealtime()
            appendLog("Display: reverse camera started by broadcast source=$source")
        }
        if (!AirPlayPersistence.loadLegacyReverseColdStart(activity)) return
        if (!sessionActive() || activity.isDestroyed || activity.isFinishing) return
        if (legacyReverseActive && legacyReverseSuspended) return
        legacyReverseActive = true
        if (!legacyReverseSuspended) {
            appendLog("Display: reverse camera started by broadcast source=$source; legacy cold start: decoder released")
            sink()?.suspendVideoForReverse(SCREEN_TYPE_MAIN)
            // Issue #315: on legacy chips/head units (e.g. PF8227/MTK 8227L), active SurfaceView hardware overlay
            // collides with the system reverse camera and dynamic trajectory layer in the GPU/hardware composer.
            // Hide the SurfaceView overlay during reverse so the car camera gets dedicated layer ownership.
            fallbackView()?.visibility = View.INVISIBLE
            legacyReverseSuspended = true
        }
    }

    private fun handleReverseCameraExit(source: String) {
        appendLog("Display: reverse camera stopped by broadcast source=$source")
        val destroyed = activity.isDestroyed || activity.isFinishing
        if (destroyed) return
        val legacy = AirPlayPersistence.loadLegacyReverseColdStart(activity) &&
            (legacyReverseActive || legacyReverseExitPending || legacyReverseSuspended)
        legacyReverseActive = false
        if (!sessionActive()) {
            // Do not leave the shared SurfaceView hidden behind a dead session.
            mainHandler.removeCallbacks(legacyReverseResumeRunnable)
            mainHandler.removeCallbacks(reverseExitRestoreRunnable)
            mainHandler.removeCallbacks(legacyMissingExitFallbackRunnable)
            legacyMissingExitCheckScheduled = false
            legacyReverseExitPending = false
            legacyReverseSuspended = false
            setCameraActive(false)
            fallbackView()?.visibility = View.VISIBLE
            return
        }
        if (legacy) {
            legacyReverseResumeAttempts = 0
            mainHandler.removeCallbacks(legacyReverseResumeRunnable)
            mainHandler.removeCallbacks(legacyMissingExitFallbackRunnable)
            legacyMissingExitCheckScheduled = false
            legacyReverseExitPending = true
            legacyReverseExitAtMs = SystemClock.elapsedRealtime()
            // Issue #315: on PF8227/MTK 8227L the hardware video channel
            // races the system reverse layer if the decoder comes back
            // immediately; wait for the system UI and Surface to settle,
            // then cold-start the decoder and request a fresh keyframe.
            appendLog("Display: legacy cold start: decoder restart delayed ${LEGACY_REVERSE_COLD_START_DELAY_MILLIS}ms after reverse exit")
            mainHandler.postDelayed(legacyReverseResumeRunnable, LEGACY_REVERSE_COLD_START_DELAY_MILLIS)
            return
        }
        // Not the immediate rebuild this used to be: see the restore
        // runnable's note. The exit claim is debounced and focus-confirmed
        // so a flapped broadcast cannot displace a camera that is still up.
        reverseExitRestoreAttempts = 0
        mainHandler.removeCallbacks(reverseExitRestoreRunnable)
        mainHandler.postDelayed(reverseExitRestoreRunnable, REVERSE_EXIT_RESTORE_DELAY_MILLIS)
    }

    private companion object {
        const val TAG = "xcertplay-usb"
        const val SCREEN_TYPE_MAIN = 110
        /** Issue #315: legacy reverse cold start waits this long after reverse exit before restarting the decoder. */
        const val LEGACY_REVERSE_COLD_START_DELAY_MILLIS = 2_500L
        /** Post-exit restore: debounce before the first focus check, then
         * the recheck cadence and budget while the camera may still be up. */
        const val REVERSE_EXIT_RESTORE_DELAY_MILLIS = 600L
        const val REVERSE_EXIT_RESTORE_RECHECK_MILLIS = 500L
        const val REVERSE_EXIT_RESTORE_MAX_ATTEMPTS = 5
        const val LEGACY_REVERSE_RESUME_RECHECK_MILLIS = 800L
        const val LEGACY_REVERSE_RESUME_MAX_ATTEMPTS = 4
        /** Focus regained without an exit broadcast: restore after this grace. */
        const val LEGACY_REVERSE_MISSING_EXIT_GRACE_MILLIS = 3_000L
        /** A reverse manoeuvre never lasts this long; a reverse-active flag
         * older than this is a missed exit broadcast, not a camera. */
        const val REVERSE_ACTIVE_GATE_CAP_MILLIS = 120_000L
    }
}
