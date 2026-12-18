package com.shilapi.xcertplay

import android.os.Build
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.network.CarPlayVpnService
import com.shilapi.xcertplay.network.WirelessStartupFailure

/**
 * A single host's reconnection policy. The UI owns menu/generation latches and runs delayed work.
 * Counters here have different reset conditions from the persistent wireless pairing streak.
 */
internal class CarPlayHostRecovery(
    private val startupRetryBudget: WirelessStartupRetryBudget,
    private val appendLog: (String) -> Unit,
    private val onFirstTcpTimeout: () -> Unit,
) {
    sealed class Action {
        /** netd is wedged. Keep the diagnostic without arming another automatic retry. */
        object RebootRequired : Action()
        class Stop(val prompt: Int?, val slowRetry: Boolean = false) : Action()
        class Retry(val delayMillis: Long) : Action()
    }

    /** Issues #275/#243: consecutive wired no-TCP failures on pre-Lollipop units. */
    private var wiredNoTcpFailures = 0
    /** Issue #305: consecutive wired USB-busy (EBUSY) failures. */
    private var wiredUsbBusyFailures = 0
    private var wiredUsbStallFailures = 0

    fun resetWiredFailures() {
        wiredNoTcpFailures = 0
        wiredUsbBusyFailures = 0
        wiredUsbStallFailures = 0
    }

    /**
     * Issues #143/#144: the head unit's netd VPN state can wedge (stale fwmark uid/rule
     * from a previous session not cleaned up). The framework's establish() then fails
     * identically every time with "Invalid argument" / "Device or resource busy" / "No such
     * device" — the app cannot clear netd state, only a reboot (or app restart) recovers it.
     * Detect this from the translated hint text so the retry loop stops instead of hammering
     * a doomed establish forever.
     */
    private fun isUnrecoverableVpnState(reason: String): Boolean {
        val lower = reason.lowercase()
        // Matches the hints produced by CarPlayVpnService.withStaleUidRuleHint /
        // withWedgedVpnHint: netd rejected the fwmark rule and only a reboot recovers it.
        return lower.contains("netd") &&
            (lower.contains("invalid argument") ||
                lower.contains("device or resource busy") ||
                lower.contains("no such device")) &&
            lower.contains("reboot")
    }

    fun afterLoss(
        reason: String,
        startupFailure: WirelessStartupFailure?,
        wirelessEnabled: Boolean,
        restartGeneration: Int,
        reconnectAttempts: Int,
        sdk: Int,
    ): Action {
        // Issues #143/#144: when the head unit's netd VPN state is wedged (stale fwmark
        // uid/rule rejected with "Invalid argument" / "Device or resource busy" / "No such
        // device"), the app cannot clear it — every re-establish fails identically. Stop the
        // automatic retry loop instead of hammering a doomed establish; the user must reboot.
        if (isUnrecoverableVpnState(reason)) {
            appendLog("wired VPN netd state unrecoverable; automatic retry stopped, reboot required generation=$restartGeneration")
            return Action.RebootRequired
        }
        // Issues #275/#243: on pre-Lollipop units (T3 / Android 4.4 class) a wired
        // "No AirPlay TCP" failure is deterministic while the phone stays plugged in,
        // and every rebuild risks another USB re-enumeration cycle, which can wedge
        // the kernel USB hub and freeze the whole unit. Give it one automatic retry,
        // then stop and ask for a physical replug instead of looping forever. The
        // counter resets when a session activates, when the user taps Retry, or when
        // the controller reports it is waiting for a (re)plugged iPhone.
        if (!wirelessEnabled && sdk < Build.VERSION_CODES.LOLLIPOP &&
            reason.contains("No AirPlay TCP after CarPlay StartSession")
        ) {
            wiredNoTcpFailures += 1
            if (wiredNoTcpFailures >= WIRED_NO_TCP_FAILURE_LIMIT) {
                appendLog("wired no-TCP failures=$wiredNoTcpFailures on legacy API ${sdk}; automatic retry stopped, manual replug required generation=$restartGeneration")
                // Issue #298: mirror the wireless-exhausted branch — without this flag,
                // repeated failure reports kept re-entering here and re-logging.
                return Action.Stop(R.string.wired_no_tcp_replug_required)
            }
        }
        // Issue #305: a USB-busy (EBUSY) failure repeats identically while the
        // previous round's interface claim lingers — the outer retry loop
        // would otherwise hammer it forever with a growing backoff. Mirror
        // the wired-no-TCP stop: after a few consecutive busy failures, stop
        // the automatic loop and ask for a physical replug instead. The VPN
        // guard above already claimed "Device or resource busy" reasons, so
        // matching "usbfs" here only catches the USB-select path.
        if (!wirelessEnabled && reason.contains("usbfs", ignoreCase = true)) {
            wiredUsbBusyFailures += 1
            if (wiredUsbBusyFailures >= WIRED_USB_BUSY_FAILURE_LIMIT) {
                appendLog("wired USB busy failures=$wiredUsbBusyFailures; automatic retry stopped, manual replug required generation=$restartGeneration")
                return Action.Stop(R.string.usb_iphone_busy_or_occupied)
            }
        }
        // Issue #359: after an ENODEV drop the iPhone's USB state can wedge so
        // that every configuration request stalls outright; the outer loop then
        // repeats the identical failure forever (200+ STALLs in the reporter's
        // log, backoff already at its cap). Mirror the busy stop: after a few
        // consecutive all-stalled failures, stop the automatic loop and ask
        // for the phone-side reset that unwedges it (unplug + restart the
        // iPhone). The STALL hint only appears when every attempt of a
        // configuration request stalled, which is exactly the wedged state.
        if (!wirelessEnabled && reason.contains("USB STALL", ignoreCase = true)) {
            wiredUsbStallFailures += 1
            if (wiredUsbStallFailures >= WIRED_USB_STALL_FAILURE_LIMIT) {
                appendLog("wired USB stall failures=$wiredUsbStallFailures; automatic retry stopped, iPhone restart required generation=$restartGeneration")
                return Action.Stop(R.string.wired_usb_stall_replug_required)
            }
        }
        // Issue #290: count only genuine link-establishment failures (the
        // iPhone never opens AirPlay TCP). Hotspot-not-ready and
        // hotspot-configuration failures are car-side problems that
        // forgetting the device on the iPhone would not fix, so they do not
        // count. At the threshold the driver gets a visible prompt to forget
        // the device on the iPhone and re-pair.
        if (startupFailure == WirelessStartupFailure.FIRST_TCP_TIMEOUT) {
            onFirstTcpTimeout()
        }
        val startupDelay = if (startupFailure != null && startupFailure != WirelessStartupFailure.HOTSPOT_CONFIGURATION)
            startupRetryBudget.nextDelayMillis(startupFailure) else null
        if (startupFailure != null && startupDelay == null) {
            return Action.Stop(null, slowRetry = startupFailure != WirelessStartupFailure.HOTSPOT_CONFIGURATION)
        }
        val delayMillis = if (startupDelay != null) {
            startupDelay
        } else if (reason.contains("AirPlay iAP tunnel", ignoreCase = true)) {
            IAP_TUNNEL_RECONNECT_DELAY_MILLIS
        } else {
            (RECONNECT_DELAY_MILLIS * (1L shl reconnectAttempts.coerceAtMost(4))).coerceAtMost(30_000L)
        }
        return Action.Retry(delayMillis)
    }

    private companion object {
        const val RECONNECT_DELAY_MILLIS = 2_000L
        /** Issues #275/#243: automatic wired no-TCP retries allowed on pre-Lollipop units before asking for a physical replug. */
        const val WIRED_NO_TCP_FAILURE_LIMIT = 2
        /** Issue #305: automatic wired USB-busy retries allowed before asking for a physical replug. */
        const val WIRED_USB_BUSY_FAILURE_LIMIT = 3
        const val WIRED_USB_STALL_FAILURE_LIMIT = 3
        const val IAP_TUNNEL_RECONNECT_DELAY_MILLIS = 15_000L
    }
}
