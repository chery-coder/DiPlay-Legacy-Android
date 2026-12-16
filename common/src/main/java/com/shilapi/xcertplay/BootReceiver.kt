package com.shilapi.xcertplay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.shilapi.xcertplay.network.CarHotspotSettings
import com.shilapi.xcertplay.network.CarHotspotStatus
import com.shilapi.xcertplay.network.CarHotspotTethering
import com.shilapi.xcertplay.network.WirelessStartupPolicy

/** Starts the CarPlay host after boot when the user has enabled the startup option. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val launchEnabled = AirPlayPersistence.loadAutoStartOnBoot(context)
        // IKTCRS: the driver may have opened DiPlay minutes before BOOT_COMPLETED.
        // A later "already-front" observation cannot tell us that by itself.
        val elapsedSinceBootMs = android.os.SystemClock.elapsedRealtime()
        val ownTask = if (launchEnabled) {
            HomeScreenMonitor.foregroundPackage(context)?.let { it == context.packageName }
        } else null
        val hostFocus = if (launchEnabled) BootFrontingPolicy.ownWindowFocused else null
        StartupDiagnosticSnapshot.received(context, launchEnabled, elapsedSinceBootMs, ownTask, hostFocus)
        appendBootLog(
            context,
            "BootReceiver onReceive action=${intent.action} launchEnabled=$launchEnabled " +
                "elapsedSinceBootMs=$elapsedSinceBootMs pid=${android.os.Process.myPid()} " +
                "ownTaskBeforeLaunch=${ownTask ?: "unknown"} hostFocusBeforeLaunch=${hostFocus ?: "unknown"}",
        )
        if (launchEnabled) {
            // REORDER_TO_FRONT: on some OEM launchers the started activity stays
            // covered by the desktop after boot. Bringing an existing instance
            // forward covers that case; it is a no-op when there is none.
            val launch = Intent(context, DiPlayActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                )
            }
            try {
                context.startActivity(launch)
                StartupDiagnosticSnapshot.launchResult(context)
                appendBootLog(context, "BootReceiver startActivity ok elapsedSinceBootMs=${android.os.SystemClock.elapsedRealtime()}")
                startBootFrontingWatchdog(context.applicationContext)
            } catch (error: RuntimeException) {
                StartupDiagnosticSnapshot.launchResult(context, error)
                appendBootLog(context, "BootReceiver startActivity failed=${error.javaClass.simpleName}")
                Log.w(TAG, "Boot auto-start could not launch DiPlayActivity", error)
            }
            // With the Bluetooth-music switch on, open the car's Bluetooth
            // music app so the audio source is already on Bluetooth when
            // CarPlay connects; DiPlay is brought back to the front after
            // a short delay. Only when DiPlay itself auto-starts at boot.
            BluetoothMusicOpener.openIfConfigured(
                context,
                { line ->
                    Log.i(TAG, "Boot $line")
                    StartupDiagnosticSnapshot.bluetoothMusic(context, line)
                },
            ) {
                runCatching { context.startActivity(launch) }
            }
        }

        healHotspotIfOptedIn(context)

        // IKUZ2R: a dongle or USB network device that was already plugged in
        // at boot never fires the attach broadcast the auto-launch receiver
        // listens for. When DiPlay itself is not auto-starting at boot but
        // the USB auto-launch switch is on, scan the already-attached
        // devices once; best-effort, since USB enumeration may not have
        // settled yet this early in boot.
        if (!launchEnabled && DiPlayPreferences.usbDeviceAutoLaunch(context)) {
            val found = runCatching { UsbDeviceAutoLaunchReceiver.scanForAutoLaunchDevice(context) }
                .getOrDefault(false)
            if (found) {
                Log.i(TAG, "Boot USB scan found an auto-launch device; opening DiPlay")
                val launch = Intent(context, DiPlayActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    )
                }
                runCatching { context.startActivity(launch) }
                    .onFailure { Log.w(TAG, "Boot USB auto-launch could not open DiPlayActivity", it) }
            }
        }
    }

    /**
     * Issue #315 follow-up: boot-time hotspot self-healing. Some head units
     * (e.g. Zhangxun PF8227) never bring their own hotspot up after boot, so
     * the phone has no AP to join and wireless CarPlay cannot start until
     * the driver opens system settings by hand. When the user has opted into
     * automatic hotspot startup (the same gate as the launch-time path —
     * auto_enable on, wireless on, manual mode, valid saved SSID/passphrase;
     * there is no session at boot), bring the AP up here, independent of
     * whether the DiPlay UI itself auto-launches. The enable call blocks
     * (up to the boot hotspot budget) so it runs on a worker thread behind
     * goAsync; failures only log — the per-connection auto-enable path
     * remains the fallback, and nothing is ever prompted for at boot.
     */
    private fun healHotspotIfOptedIn(context: Context) {
        if (!CarHotspotSetup.shouldStartOnLaunch(context, hasSession = false)) return
        if (CarHotspotStatus.isEnabled(context) == true) {
            Log.i(TAG, "Boot hotspot self-heal: hotspot already on, nothing to do")
            return
        }
        val pending = goAsync()
        Thread({
            try {
                val result = CarHotspotTethering.enable(
                    context,
                    isCancelled = { !CarHotspotSettings.enabled(context) },
                    timeoutMillis = WirelessStartupPolicy.BOOT_HOTSPOT_READY_MILLIS,
                    log = { Log.i(TAG, "Boot hotspot self-heal: $it") },
                )
                Log.i(TAG, "Boot hotspot self-heal finished: $result")
            } catch (error: Throwable) {
                Log.w(TAG, "Boot hotspot self-heal failed", error)
            } finally {
                pending.finish()
            }
        }, "boot-hotspot-heal").start()
    }

    /**
     * Boot fronting watchdog (IKTCRS §1): BOOT_COMPLETED fires before some OEM
     * desktops finish loading, so the first launch can end up covered by the
     * desktop even though startActivity returned. Re-check a few times after
     * boot; each check only re-pulls when the foreground is a home screen
     * (or unknown on API 21+), never over another app, and stops as soon as
     * DiPlay itself is in front. Every decision is logged, and the last
     * outcome lands in the boot diagnostics snapshot.
     */
    private fun startBootFrontingWatchdog(context: Context) {
        val appContext = context.applicationContext
        Thread({
            val checkDelays = longArrayOf(6_000L, 8_000L, 10_000L)
            val homePackages = HomeScreenMonitor.queryHomePackages(appContext)
            var outcome = "retries-exhausted"
            for (delay in checkDelays) {
                try {
                    Thread.sleep(delay)
                } catch (_: InterruptedException) {
                    break
                }
                if (!AirPlayPersistence.loadAutoStartOnBoot(appContext)) {
                    outcome = "disabled"
                    break
                }
                val foreground = HomeScreenMonitor.foregroundPackage(appContext)
                val windowFocused = BootFrontingPolicy.ownWindowFocused
                val decision = BootFrontingPolicy.decide(foreground, appContext.packageName, homePackages, windowFocused)
                val fgLabel = foreground ?: "unknown"
                val focusLabel = windowFocused?.toString() ?: "unknown"
                val line = "Boot fronting watchdog: foreground=$fgLabel windowFocused=$focusLabel home=$homePackages decision=$decision elapsedSinceBootMs=${android.os.SystemClock.elapsedRealtime()}"
                Log.i(TAG, line)
                appendBootLog(appContext, line)
                when (decision) {
                    BootFrontingPolicy.Decision.STOP -> {
                        outcome = "already-front(fg=$fgLabel,focus=$focusLabel)"
                        break
                    }
                    BootFrontingPolicy.Decision.SKIP -> {
                        outcome = "skipped:other-app(fg=$fgLabel,focus=$focusLabel)"
                    }
                    BootFrontingPolicy.Decision.RETRY -> {
                        WifiForegroundTrigger.bringToForeground(appContext)
                        outcome = "re-pulled(fg=$fgLabel,focus=$focusLabel)"
                    }
                }
            }
            StartupDiagnosticSnapshot.bootWatchdog(appContext, outcome)
        }, "boot-fronting-watchdog").apply { isDaemon = true; start() }
    }

    private fun appendBootLog(context: Context, message: String) {
        runCatching {
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US)
                .format(java.util.Date())
            val logFile = java.io.File(java.io.File(context.filesDir, "logs"), "diplay.log")
            logFile.parentFile?.mkdirs()
            SessionLogFile(logFile).append("$stamp  $message")
        }
    }

    private companion object {
        const val TAG = "xcertplay-boot"
    }
}
