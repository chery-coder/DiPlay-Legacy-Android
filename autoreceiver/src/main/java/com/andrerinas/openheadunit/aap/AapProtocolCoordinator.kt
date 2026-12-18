package com.andrerinas.openheadunit.aap

import android.content.Intent
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.connection.CommManager
import android.support.v4.media.session.MediaSessionCompat
import com.andrerinas.openheadunit.location.GpsLocationService
import com.andrerinas.openheadunit.utils.NightModeManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import android.os.SystemClock
import com.andrerinas.openheadunit.utils.Settings

internal class AapProtocolCoordinator(
    private val service: AapService,
    private val serviceScope: CoroutineScope,
    private val media: AapMediaSession,
    private val foreground: AapForeground,
    private val usb: AapUsbConnection,
    private val wireless: AapWirelessConnection,
    private val exitState: AapExitState,
    private val nightMode: () -> NightModeManager?,
) {
    private val commManager get() = App.provide(service).commManager

    private var hasEverConnected = false
    /**
     * Single observer for all [CommManager.ConnectionState] transitions.
     *
     * Uses [hasEverConnected] to skip the initial [ConnectionState.Disconnected] emission
     * from StateFlow replay, avoiding a spurious disconnect on startup.
     */
    fun observeConnectionState() {
        serviceScope.launch {
            commManager.connectionState.collect { state ->
                when (state) {
                    is CommManager.ConnectionState.Connected -> onConnected()
                    is CommManager.ConnectionState.HandshakeComplete -> {
                        foreground.launchAapProjectionActivity()
                    }
                    is CommManager.ConnectionState.TransportStarted -> {
                        hasEverConnected = true
                        usb.onTransportStarted()
                        service.sendBroadcast(Intent(AapService.ACTION_REQUEST_NIGHT_MODE_UPDATE).apply {
                            setPackage(service.packageName)
                        })
                    }
                    is CommManager.ConnectionState.Error -> {
                        // Nothing may be counted here, and nothing new may be hung off this branch.
                        // connectionState is a MutableStateFlow, so collection is conflated, and
                        // startHandshake() calls disconnect() with no suspension point after
                        // emitting Error — the value is already Disconnected by the time any
                        // collector resumes, so this branch does not run while the Disconnected one
                        // below runs normally. Anything that has to count failures counts them
                        // where they happen; the silent-peer streak lives in CommManager for that
                        // reason.
                        if (state.message.contains("Handshake failed")) {
                            usb.onHandshakeFailed()
                        }
                    }
                    is CommManager.ConnectionState.Disconnected -> {
                        if (hasEverConnected) onDisconnected(state)
                    }
                    else -> {}
                }
            }
        }
    }
    /**
     * Called by [CommManager.ConnectionState.Connected] observer:
     * 1. Refreshes the foreground notification.
     * 2. Activates a [MediaSessionCompat] so media keys are routed to Android Auto.
     * 3. Starts the SSL handshake ([CommManager.startHandshake]) **in parallel** with
     *    launching [AapProjectionActivity], hiding multi-second handshake latency behind
     *    activity-inflation time.
     *
     * The inbound message loop ([CommManager.startReading]) is intentionally NOT started
     * here. It is deferred until [AapProjectionActivity] confirms its render surface is
     * ready (via [CommManager.ConnectionState.HandshakeComplete] observer), guaranteeing
     * that [VideoDecoder.setSurface] is always called before the first video frame arrives.
     */
    private fun onConnected() {
        com.andrerinas.openheadunit.hud.BydNavigationOutputs.start(service)
        usb.finishSwitch()
        foreground.updateNotification()
        wireless.acquireWifiLock()

        // Silent audio hack removed to prevent mixing/resampling stuttering issues

        // Register the comprehensive steering wheel key receiver
        App.provide(service).carKeysManager.registerReceivers(service)

        media.onConnected()

        // Start GpsLocationService and NightModeManager sensor tracking
        AppLog.i("AapService: Starting GpsLocationService and NightModeManager since connection is established")
        service.startService(GpsLocationService.intent(service))
        nightMode()?.start()

        serviceScope.launch { commManager.startHandshake() }
    }

    /**
     * Called by [CommManager.ConnectionState.Disconnected] observer:
     * 1. Refreshing the notification (unless we are already tearing down)
     * 2. Releasing the [MediaSessionCompat]
     * 3. Stopping audio/video decoders on the IO thread
     * 4. Scheduling a reconnect attempt if applicable (see [scheduleReconnectIfNeeded])
     */
    private fun onDisconnected(state: CommManager.ConnectionState.Disconnected) {
        com.andrerinas.openheadunit.hud.BydNavigationOutputs.stop()
        usb.finishSwitch()
        wireless.releaseWifiLock()

        // Stop GpsLocationService and NightModeManager sensor tracking
        AppLog.i("AapService: Stopping GpsLocationService and NightModeManager since connection is disconnected")
        service.stopService(GpsLocationService.intent(service))
        nightMode()?.stop()

        // Release any permanent audio focus we may have requested when connected
        media.releasePermanentAudioFocus()
        App.provide(service).carKeysManager.unregisterReceivers()

        if (!service.isDestroying) foreground.updateNotification()
        media.onDisconnected()
        serviceScope.launch(Dispatchers.IO) {
            wireless.disconnectTransports(state)

            App.provide(service).audioDecoder.stop()
            App.provide(service).videoDecoder.stop("AapService::onDisconnect")
        }

        // [FIX] Set cooldown flag for ALL user exits (not just USB).
        // The WirelessServer checks this flag to reject instant reconnections.
        if (state.isUserExit) {
            exitState.exit(android.os.SystemClock.elapsedRealtime(), USER_EXIT_COOLDOWN_MS)
            AppLog.i("AapService: User exit cooldown active for ${USER_EXIT_COOLDOWN_MS}ms")
        }

        scheduleReconnectIfNeeded(state)
    }

    /**
     * Schedules a reconnect attempt 2 seconds after an unexpected disconnect:
     * - **Server mode** ([wirelessServer] != null): always restarts the discovery loop.
     * - **Auto WiFi mode** (mode == 1): triggers a one-shot scan on unclean disconnect only.
     *
     * [CommManager.ConnectionState.Disconnected.isClean] is `true` only when the phone
     * explicitly sends a `ByeByeRequest`. All other causes (USB detach, read error, explicit
     * disconnect) produce `isClean = false`.
     */
    private fun scheduleReconnectIfNeeded(state: CommManager.ConnectionState.Disconnected) {
        if (AapService.selfMode) {
            AppLog.i("AapService: Self Mode disconnected. Not restarting.")
            AapService.selfMode = false
            wireless.stopWirelessServer()
            return
        }

        val settings = App.provide(service).settings

        if (wireless.hasServer) {
            // Skip reconnect for user-initiated exits — the user explicitly wants to stop.
            if (state.isUserExit) {
                AppLog.i("AapService: User exit with wirelessServer active. Not restarting discovery.")
                return
            }
            AppLog.i("AapService: Disconnected. Restarting discovery loop in 2s...")
            wireless.restartDiscoveryAfterDisconnect(settings)
            return
        }

        val lastType = settings.lastConnectionType

        // USB auto-reconnect: try again after a delay to give dongles time to re-enumerate.
        // Skip if the user voluntarily exited AA — the dongle is likely still connected with
        // stale data, and reconnecting immediately just causes handshake failures. The next
        // USB attach event will re-trigger the flow cleanly.
        if (lastType == Settings.CONNECTION_TYPE_USB &&
            (settings.autoConnectLastSession || settings.autoConnectSingleUsbDevice)) {
            if (state.isUserExit && !(settings.autoStartOnUsb && settings.reopenOnReconnection)) {
                AppLog.i("AapService: USB disconnect after user Exit. Skipping auto-reconnect (waiting for dongle re-enumeration).")
                exitState.holdUntilAttach()
                return
            }
            if (state.isUserExit && settings.autoStartOnUsb && settings.reopenOnReconnection) {
                AppLog.i("AapService: USB disconnect after user Exit with reopenOnReconnection enabled. Will reconnect on next USB attach.")
                return
            }
            AppLog.i("AapService: USB disconnect. Scheduling reconnect check in ${USB_RECONNECT_DELAY_MS}ms...")
            serviceScope.launch {
                delay(USB_RECONNECT_DELAY_MS)
                if (!commManager.isConnected) usb.checkAlreadyConnectedUsb(force = true)
            }
        }

        if (!state.isClean) {
            val mode = settings.wifiConnectionMode
            if (mode == 1 && lastType != Settings.CONNECTION_TYPE_USB) {
                AppLog.i("AapService: Unclean WiFi disconnect in Auto Mode. Retrying discovery in 2s...")
                serviceScope.launch {
                    delay(2000)
                    if (!commManager.isConnected) wireless.startDiscovery(oneShot = true)
                }
            }
        }
    }

    private companion object {
        /** Delay before retrying USB connection after an unexpected disconnect. */
        private const val USB_RECONNECT_DELAY_MS = 3000L
        /** Cooldown period after user-initiated exit. During this window, the WirelessServer
         *  rejects incoming connections to prevent the phone from instantly reconnecting. */
        private const val USER_EXIT_COOLDOWN_MS = 5000L
    }
}

/** The USB exit latch and wireless cooldown have deliberately different reset rules. */
internal class AapExitState {
    @Volatile var userExitedAA = false
        private set
    @Volatile var cooldownUntil = 0L
        private set

    fun exit(now: Long, cooldownMs: Long) {
        userExitedAA = true
        cooldownUntil = now + cooldownMs
    }

    fun holdUntilAttach() {
        userExitedAA = true
    }

    fun onPhysicalLinkChanged() {
        userExitedAA = false
    }

    fun reset() {
        userExitedAA = false
        cooldownUntil = 0L
    }
}
