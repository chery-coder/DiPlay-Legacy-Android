package com.andrerinas.openheadunit.aap

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.widget.Toast
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.ToastUtils
import com.andrerinas.openheadunit.connection.CommManager
import com.andrerinas.openheadunit.connection.NetworkDiscovery
import com.andrerinas.openheadunit.connection.WifiDirectManager
import kotlinx.coroutines.*
import android.os.SystemClock
import com.andrerinas.openheadunit.utils.HotspotManager
import com.andrerinas.openheadunit.utils.VpnControl
import com.andrerinas.openheadunit.connection.NativeAaHandshakeManager
import com.andrerinas.openheadunit.connection.NearbyManager
import com.andrerinas.openheadunit.connection.SoftApCredentialsProvider
import com.andrerinas.openheadunit.connection.LocalHotspotCredentialsProvider
import com.andrerinas.openheadunit.utils.Settings
import java.net.ServerSocket

internal class AapWirelessConnection(
    private val service: AapService,
    private val serviceScope: CoroutineScope,
    private val exitState: AapExitState,
) {
    private val commManager get() = App.provide(service).commManager

    private var wifiDirectManager: WifiDirectManager? = null
    // The hotspot transport's credential source, the alternative to wifiDirectManager for mode 3.
    // Constructed alongside it so both can be wired once; only one of the two is start()ed.
    private var softApCredentialsProvider: SoftApCredentialsProvider? = null
    private var localHotspotCredentialsProvider: LocalHotspotCredentialsProvider? = null
    private var nativeAaHandshakeManager: NativeAaHandshakeManager? = null
    private var nearbyManager: NearbyManager? = null
    // @Volatile: the handshake can now ask for a repair from Dispatchers.IO, so this is no
    // longer read only from Main.
    @Volatile private var wirelessServer: WirelessServer? = null
    // Rebuild bookkeeping for WirelessServerRestartPolicy. The handshake asks about every 4s while a
    // phone keeps arriving, so without a bound a port that cannot bind becomes a rebuild loop.
    private var lastWirelessRebuildAtMs = 0L
    private var wirelessRebuildsInWindow = 0
    private var wirelessRebuildWindowStartedAtMs = 0L
    private var networkDiscovery: NetworkDiscovery? = null

    /** Last `NetworkCallback.onAvailable` we acted on, for the debounce in [registerNetworkMonitor]. */
    private var lastNetworkAvailableKickMs: Long = 0L

    /**
     * Set when a network-available kick found a sweep already in flight and was folded into it.
     * The sweep it joined was started for the *previous* network, so the one after it should not
     * wait out the ordinary re-arm. Consumed once, in the discovery listener's `onScanFinished`.
     */
    @Volatile
    private var rescanWithoutWaiting: Boolean = false

    /**
     * Set when a link-loss teardown closed the session because station WiFi was going away.
     *
     * The ordinary answer to a disconnect is to restart the discovery loop two seconds later, and
     * that is wrong here: the network it would scan is the one on its way down. What it finds is
     * whatever interface enumerates first — a modem bridge, typically — and it sweeps that subnet
     * every ten seconds until WiFi returns, which costs nothing but reads in a captured log
     * exactly like discovery probing the wrong network for real.
     *
     * Cleared when a network comes back, which is also what revives the loop: `onAvailable` calls
     * `startScan()` on the instance that is still there.
     */
    @Volatile
    private var discoveryDormantAfterWifiLoss: Boolean = false

    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private var wifiReadyCallback: ConnectivityManager.NetworkCallback? = null

    private var wifiReadyTimeoutJob: Job? = null
    private var wifiModeInitialized = false

    private var activeWifiMode = -1
    private var activeHelperStrategy = -1
    private var activeNativeTransport: NativeTransport? = null
    fun registerNetworkMonitor() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return
        val cm = service.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                AppLog.i("NetworkMonitor: Network available: $network")

                // [BUG_FIX] force start scan, now that we are connected — but do not stop the
                // scan already running to do it. stop() is cooperative, so the pair started a
                // second sweep beside the first, and two sweeps probing the head unit server's
                // port at once is how it ends up bound to a connection nobody owns.
                // startScan() is a no-op while a healthy scan is in flight, which is what this
                // wants: a scan is running, so the network is already being looked at.
                // onAvailable also fires repeatedly (per network, and again on re-validation),
                // hence the debounce.
                // Whatever else this network is, it ends the wait a WiFi teardown started. The
                // startScan() below is what actually revives the loop.
                if (discoveryDormantAfterWifiLoss) {
                    discoveryDormantAfterWifiLoss = false
                    AppLog.i("NetworkMonitor: network is back after a link-loss teardown; discovery resumes")
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastNetworkAvailableKickMs < NETWORK_AVAILABLE_DEBOUNCE_MS) {
                    AppLog.d("NetworkMonitor: Ignoring repeat onAvailable within debounce window")
                    return
                }
                lastNetworkAvailableKickMs = now
                serviceScope.launch {
                    delay(500)
                    val discovery = networkDiscovery ?: return@launch
                    if (!discovery.startScan()) {
                        // Folded into a sweep that was already running — which was started for the
                        // network we have just left. Do not cancel it; just do not make the next
                        // one wait ten seconds either.
                        rescanWithoutWaiting = true
                        AppLog.i("NetworkMonitor: a scan was already in flight; the next one will not wait")
                    }
                }
            }
            override fun onLost(network: Network) {
                AppLog.w("NetworkMonitor: Network lost: $network")
            }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                AppLog.d("NetworkMonitor: Capabilities changed: $network → $caps")
            }
        }
        networkCallback = callback
        val request = NetworkRequest.Builder().build()
        cm.registerNetworkCallback(request, callback)
        AppLog.i("NetworkMonitor: Registered network change listener")
    }

    private fun unregisterNetworkMonitor() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return
        networkCallback?.let {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                val cm = service.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                try { cm.unregisterNetworkCallback(it) } catch (e: Exception) { }
            }
            networkCallback = null
        }
    }

    /**
     * Decides whether to call [initWifiMode] immediately or wait for WiFi connectivity.
     *
     * When "Wait for WiFi before WiFi Direct" is enabled AND WiFi connection mode is 2
     * (Wireless Helper), registers a [ConnectivityManager.NetworkCallback] filtered to
     * TRANSPORT_WIFI. [initWifiMode] fires as soon as WiFi connects, or after the
     * configured timeout — whichever comes first.
     *
     * When the setting is disabled, or the mode is not 2, [initWifiMode] runs immediately.
     */
    fun initWifiModeWithOptionalWait() {
        val settings = App.provide(service).settings

        if (settings.wifiConnectionMode != 2 || settings.helperConnectionStrategy != 1 || !settings.waitForWifiBeforeWifiDirect) {
            initWifiMode()
            return
        }

        wifiModeInitialized = false

        val cm = service.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val isWifiConnected = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val activeNetwork = cm.activeNetwork
            val caps = if (activeNetwork != null) cm.getNetworkCapabilities(activeNetwork) else null
            caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        } else {
            @Suppress("DEPRECATION")
            val info = cm.activeNetworkInfo
            info != null && info.isConnected && info.type == ConnectivityManager.TYPE_WIFI
        }

        if (isWifiConnected || Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            if (isWifiConnected) AppLog.i("WifiWait: WiFi already connected, initializing immediately")
            else AppLog.i("WifiWait: Legacy device (API < 21), skipping wait.")

            wifiModeInitialized = true
            initWifiMode()
            return
        }

        val timeoutSec = settings.waitForWifiTimeout.toLong()
        AppLog.i("WifiWait: Waiting up to ${timeoutSec}s for WiFi before initializing WiFi Direct...")

        val callback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    AppLog.i("WifiWait: WiFi connected (network=$network)")
                    serviceScope.launch {
                        completeWifiWait("WiFi connected")
                    }
                }
            }
        } else null

        wifiReadyCallback = callback

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && callback != null) {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            cm.registerNetworkCallback(request, callback)
        }

        wifiReadyTimeoutJob = serviceScope.launch {
            delay(timeoutSec * 1000)
            completeWifiWait("timeout (${timeoutSec}s)")
        }
    }

    private fun completeWifiWait(reason: String) {
        if (wifiModeInitialized || service.isDestroying) return
        wifiModeInitialized = true

        AppLog.i("WifiWait: Completing (reason=$reason)")

        wifiReadyTimeoutJob?.cancel()
        wifiReadyTimeoutJob = null

        wifiReadyCallback?.let {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                val cm = service.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                try { cm.unregisterNetworkCallback(it) } catch (_: Exception) {}
            }
            wifiReadyCallback = null
        }

        initWifiMode()
    }

    /** Starts [WirelessServer] if the user has configured server WiFi mode. */
    fun initWifiMode(force: Boolean = false) {
        // Every automatic entry point lands here, including the Bluetooth auto-start that fires
        // when the phone comes into range — which on a looping unit would walk straight back into
        // the crash the guard was set to avoid. Explicit user actions release the pause first, so
        // this only ever blocks a start nobody asked for.
        if (Settings.isWirelessPausedByBootLoop(service)) {
            AppLog.w("AapService: Wireless bring-up requested, but it is paused by the boot-loop guard. Open the app to re-enable it.")
            return
        }

        val settings = App.provide(service).settings
        val storedMode = settings.wifiConnectionMode
        // The connection types decide whether wireless runs at all; the stored mode only says
        // which kind. Leaving WiFi out of them must not leave a hidden Native AA route running.
        val mode = WirelessScopePolicy.effectiveMode(storedMode, settings.connectionModes)
        if (mode != storedMode) {
            AppLog.i("AapService: WiFi is not among the chosen connection types; keeping wireless mode $storedMode down.")
        }
        val strategy = settings.helperConnectionStrategy

        if (!force && mode == activeWifiMode && strategy == activeHelperStrategy &&
            (mode != 3 || nativeTransport() == activeNativeTransport)) {
            AppLog.d("AapService: WiFi Mode $mode (Strategy: $strategy) is already initialized.")
            return
        }

        AppLog.i("AapService: Initializing WiFi Mode: $mode (Strategy: $strategy)")

        // stopWirelessServer() already stops the scan and nulls the field; the networkDiscovery
        // .stop() that used to sit here could never see anything to stop.
        stopWirelessServer()
        nearbyManager?.stop()
        nativeAaHandshakeManager?.stop()
        softApCredentialsProvider?.stop()
        localHotspotCredentialsProvider?.stop()

        val usesWifiDirect = WifiModePolicy.usesWifiDirect(mode, strategy, nativeTransport())
        if (!usesWifiDirect) {
            AppLog.i("AapService: New mode does not use WiFi Direct. Stopping WifiDirectManager...")
            wifiDirectManager?.stop()
        }
        // The system hotspot can carry another app's session. Bluetooth auto-start must not
        // switch it off. P2P waits until the user deliberately frees the radio in car settings.

        // Mode 1: Auto (Headunit Server), Mode 2: Helper (Wireless Launcher), Mode 3: Native AA
        if (mode == 1 || mode == 2 || mode == 3) {
            startWirelessServer()

            // Mode 1: Headunit Server Mode
            if (mode == 1) {
                // Auto discovery for standard server mode via NSD/mDNS
                startDiscovery(oneShot = false)
            }

            // Mode 2: Wireless Helper Mode
            if (mode == 2) {
                when (strategy) {
                    0 -> startDiscovery(oneShot = false) // Common Wifi (NSD)
                    1 -> { // WiFi Direct (P2P)
                        val wifiManager = service.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
                        if (wifiManager.isWifiEnabled) {
                            wifiDirectManager?.makeVisible()
                        }
                    }
                    2 -> { // Google Nearby
                        nearbyManager?.start()
                    }
                    3, 4 -> { /* Host/Passive - just wait for connection on WirelessServer port */ }
                }

                // Hotspot logic for Helper mode if enabled (only for Strategy 4: Headunit Hotspot)
                if (settings.autoEnableHotspot && strategy == 4) {
                    Thread {
                        AppLog.i("AapService: Auto-enabling hotspot for Helper mode...")
                        HotspotManager.setHotspotEnabled(service, true)
                    }.start()
                }
            }

            // Mode 3: Native AA Wireless
            if (mode == 3) {
                // Skip the whole route, not just the handshake, when the Bluetooth this unit's
                // phone is bonded to isn't reachable from here: with no Bluetooth channel there is
                // nobody to hand the credentials to, so hosting a P2P group or holding the hotspot
                // open would only churn the WiFi stack for nothing.
                val externalBt = NativeAaHandshakeManager.externalBtDiagnostic()
                if (externalBt != null) AppLog.e(externalBt)
                val blockedByExternalBt =
                    externalBt != null && !NativeAaHandshakeManager.externalBtOverridden(service)
                if (!blockedByExternalBt) {
                    if (nativeTransport() == NativeTransport.LOCAL_HOTSPOT) {
                        localHotspotCredentialsProvider?.start()
                    } else if (nativeTransport() == NativeTransport.HOTSPOT) {
                        // Read this device's own access point instead of hosting a P2P group. The AP
                        // itself is the user's to switch on; the provider only resolves and watches it.
                        AppLog.i("AapService: Native AA on the head unit hotspot — resolving access point credentials.")
                        softApCredentialsProvider?.start()
                    } else {
                        // Start WiFi Direct as a "quiet host" (P2P Group for phone to join)
                        // We let WifiDirectManager handle the WiFi state (enabling if needed)
                        wifiDirectManager?.startNativeAaQuietHost()
                    }

                    // Start the official Bluetooth handshake servers
                    nativeAaHandshakeManager?.start()
                }
            }
        }

        activeWifiMode = mode
        activeHelperStrategy = strategy
        activeNativeTransport = nativeTransport()
    }

    fun acquireWifiLock() {
        if (wifiLock == null) {
            val wifiManager = service.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiLock = wifiManager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "HeadunitRevived:Connection")
        }
        if (wifiLock?.isHeld == false) {
            wifiLock?.acquire()
            AppLog.i("WifiLock acquired (HIGH_PERF)")
        }
    }

    fun releaseWifiLock() {
        if (wifiLock?.isHeld == true) {
            wifiLock?.release()
            AppLog.i("WifiLock released")
        }
    }

    // -------------------------------------------------------------------------
    // Wireless
    // -------------------------------------------------------------------------

    /**
     * Starts the [WirelessServer] (TCP on port 5288) and kicks off the initial NSD scan.
     * No-op if the server is already running.
     */
    fun startWirelessServer() {
        val existing = wirelessServer
        val action = WirelessServerRestartPolicy.decide(
            assigned = existing != null,
            alive = existing?.isAlive == true,
            listening = existing?.isListening == true,
            nowMs = android.os.SystemClock.elapsedRealtime(),
            sessionBusy = commManager.isConnected,
            lastRebuildAtMs = lastWirelessRebuildAtMs,
            rebuildsInWindow = wirelessRebuildsInWindow,
            windowStartedAtMs = wirelessRebuildWindowStartedAtMs,
        )
        val why = WirelessServerRestartPolicy.describe(action, existing != null, existing?.isListening == true)
        when (action) {
            WirelessServerRestartPolicy.Action.NO_OP,
            WirelessServerRestartPolicy.Action.AWAIT -> {
                AppLog.d("AapService: Wireless server not started - $why.")
                return
            }
            WirelessServerRestartPolicy.Action.BACKOFF -> {
                // INFO, not DEBUG. This is the state a stuck unit sits in, and the reporter logs
                // that would have identified it are captured at INFO.
                AppLog.i("AapService: Wireless server on 5288 is not accepting connections - $why.")
                return
            }
            WirelessServerRestartPolicy.Action.REBUILD -> {
                val now = android.os.SystemClock.elapsedRealtime()
                wirelessRebuildsInWindow = WirelessServerRestartPolicy.nextRebuildCount(
                    now, wirelessRebuildWindowStartedAtMs, wirelessRebuildsInWindow
                )
                wirelessRebuildWindowStartedAtMs =
                    WirelessServerRestartPolicy.nextWindowStart(now, wirelessRebuildWindowStartedAtMs)
                lastWirelessRebuildAtMs = now
                AppLog.w("AapService: Rebuilding the wireless server on 5288 - $why (attempt $wirelessRebuildsInWindow).")
                // Only this object, never stopWirelessServer(): that also clears activeWifiMode and
                // activeHelperStrategy, and the mode has not changed - we are repairing inside it.
                try { existing?.stopServer() } catch (e: Exception) {
                    AppLog.d("AapService: Error stopping the previous wireless server: ${e.message}")
                }
                wirelessServer = null
            }
            WirelessServerRestartPolicy.Action.START -> {
                AppLog.d("AapService: Starting the wireless server on 5288 - $why.")
            }
        }
        val settings = App.provide(service).settings
        val mode = settings.wifiConnectionMode
        val strategy = settings.helperConnectionStrategy

        // Register NSD for Headunit Server (Auto), Helper Common Wifi (NSD), and the Hotspot
        // strategies (3, 4) — both devices share an IP network there too, and the companion
        // "Wireless Helper" app's discovery relies on this service record to trigger the
        // handoff instead of just blindly probing the TCP port.
        val shouldRegisterNsd = mode == 1 || (mode == 2 && (strategy == 0 || strategy == 3 || strategy == 4))

        wirelessServer = WirelessServer().apply { start(registerNsd = shouldRegisterNsd) }
        if (shouldRegisterNsd) {
            startDiscovery()
        }
    }

    /**
     * Triggers a refresh of the WiFi Direct "quiet host" state.
     * Called by NativeAaHandshakeManager if it's waiting for credentials that haven't arrived yet.
     */
    /**
     * Credentials for the network the phone should join, from whichever transport produced them.
     * Both mode-3 transports funnel through here so the poke rules stay in one place.
     */
    private fun onNativeCredentials(ssid: String, psk: String, ip: String, bssid: String) {
        val appSettings = App.provide(service).settings
        if (appSettings.wifiConnectionMode != 3) {
            AppLog.d("AapService: WiFi credentials received, but not in Native AA mode. Skipping HandshakeManager update.")
            return
        }
        AppLog.i("AapService: Received WiFi credentials from manager (SSID=$ssid, IP=$ip). Updating and Triggering Poke.")
        nativeAaHandshakeManager?.updateWifiCredentials(ssid, psk, ip, bssid)
        if (commManager.isConnected ||
            commManager.connectionState.value is CommManager.ConnectionState.Connecting) {
            AppLog.i("AapService: USB/other session already active. Skipping auto-poke to avoid pulling phone into wireless flow.")
        } else if (!exitState.userExitedAA) {
            nativeAaHandshakeManager?.triggerPoke()
        } else {
            AppLog.i("AapService: userExitedAA is true. Skipping auto-poke.")
        }
    }

    /**
     * Whether the AAP TCP port the phone will be sent to is bound and accepting.
     *
     * The Bluetooth handshake checks this before handing over credentials, mirroring the ordering
     * the reference head unit software uses: access point up, address resolved, port bound, and
     * only then talk to the phone.
     */
    fun isWirelessServerListening(): Boolean = wirelessServer?.isListening == true

    /**
     * Tries to get the AAP port bound, and reports whether it is.
     *
     * Called by the Bluetooth handshake when it finds the port unbound with credentials already in
     * hand. Until this existed the handshake could only give up, so a server that died once stayed
     * dead for the life of the mode: the phone was woken, told to join a network, and left dialling
     * a port nothing was listening on, every few seconds, indefinitely.
     *
     * The start is marshalled onto Main because every other caller of [startWirelessServer] runs
     * there. Without that, this one arrives from `Dispatchers.IO` and can pass the "nothing is
     * assigned" check at the same moment [initWifiMode] does, and both bind. `SO_REUSEADDR` does not
     * help there - it covers a port in TIME_WAIT, not one with a live listener on it - so the loser
     * throws and spends its retry budget losing to its own sibling.
     *
     * @param reason what asked, for the log.
     * @param timeoutMs how long to wait for the bind after asking.
     */
    suspend fun ensureWirelessServerListening(reason: String, timeoutMs: Long): Boolean {
        if (isWirelessServerListening()) return true
        AppLog.i("AapService: $reason found port 5288 unbound. Trying to start the wireless server.")
        withContext(Dispatchers.Main.immediate) { startWirelessServer() }

        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (isWirelessServerListening()) {
                AppLog.i("AapService: port 5288 is bound now.")
                return true
            }
            delay(250)
        }
        AppLog.w("AapService: port 5288 is still not bound ${timeoutMs}ms after trying to start it.")
        return false
    }

    /** The transport mode 3 is configured to use. Read fresh: the user can change it in settings. */
    private fun nativeTransport(): NativeTransport =
        NativeTransport.fromSetting(App.provide(service).settings.nativeApTransport)

    /**
     * Closes an active session while the link it rides still works.
     *
     * Android Auto's head unit server is wedged permanently by a peer that vanishes without
     * closing, and only a restart on the phone clears it. A session that closes properly does not
     * do that. The system warns us before some link losses and not others; this takes the ones it
     * does warn about.
     *
     * [pendingResult] keeps the broadcast alive while the teardown runs, because it does socket
     * work and the caller is a receiver on the main thread. It is always finished.
     */
    fun maybeTearDownBeforeLinkGoes(
        trigger: LinkLossTrigger,
        pendingResult: () -> BroadcastReceiver.PendingResult
    ) {
        if (!commManager.isConnected) return
        val settings = App.provide(service).settings
        if (!LinkLossTeardownPolicy.shouldTearDown(
                trigger,
                settings.wifiConnectionMode,
                settings.helperConnectionStrategy,
                nativeTransport(),
                // [BUG_FIX] Ask the session, not the settings. wifiConnectionMode is stored and
                // says nothing about what is running: a USB drive with a WiFi mode selected was
                // being disconnected by the user switching WiFi off, which the session never
                // rode in the first place.
                sessionIsWireless = commManager.isWirelessSession
            )
        ) {
            AppLog.i("AapService: $trigger, but this session does not ride that link; leaving it alone")
            return
        }

        // Only the WiFi trigger: a shutdown takes the whole device with it, so what the discovery
        // loop does in the two seconds it has left does not matter.
        if (trigger == LinkLossTrigger.WIFI_STATION_DISABLING) discoveryDormantAfterWifiLoss = true

        val pending = pendingResult()
        val startedAt = SystemClock.elapsedRealtime()
        AppLog.i(
            "AapService: $trigger with a live session — closing it now, while the link still " +
                "works. A session that just vanishes leaves the phone's head unit server holding a " +
                "peer that never came back, and only restarting it by hand clears that."
        )
        Thread {
            try {
                commManager.disconnectForLinkLoss(LINK_LOSS_TEARDOWN_BUDGET_MS)
                AppLog.i(
                    "AapService: link-loss teardown finished in " +
                        "${SystemClock.elapsedRealtime() - startedAt}ms"
                )
            } catch (e: Exception) {
                AppLog.e("AapService: link-loss teardown failed", e)
            } finally {
                try { pending.finish() } catch (e: Exception) {}
            }
        }.apply { name = "AapService-LinkLossTeardown"; start() }
    }

    fun refreshHotspotCredentialsAfterJoinFailure() {
        // A delayed report from an old handshake must not alter a live session or a transport
        // the user has since selected. This only re-reads the car AP; it never restarts its radio.
        if (commManager.isBusy || App.provide(service).settings.wifiConnectionMode != 3 ||
            nativeTransport() != NativeTransport.HOTSPOT) return
        AppLog.i("AapService: Phone could not join the hotspot — discarding credentials and resolving the access point again.")
        softApCredentialsProvider?.refresh()
    }

    fun triggerWifiDirectRefresh() {
        val mode = App.provide(service).settings.wifiConnectionMode
        if (mode != 3) return
        if (nativeTransport() == NativeTransport.LOCAL_HOTSPOT) {
            localHotspotCredentialsProvider?.refresh()
        } else if (nativeTransport() == NativeTransport.HOTSPOT) {
            AppLog.i("AapService: Access point refresh requested.")
            softApCredentialsProvider?.refresh()
        } else {
            AppLog.i("AapService: WiFi Direct refresh requested.")
            wifiDirectManager?.refreshNativeAaCredentials()
        }
    }

    /**
     * Starts an NSD (mDNS) scan for Android Auto Wireless services on the local network.
     *
     * @param oneShot if `true`, does not reschedule after the scan finishes —
     *                used for the "auto WiFi" reconnect case.
     */
    fun startDiscovery(oneShot: Boolean = false) {
        val settings = App.provide(service).settings
        val mode = settings.wifiConnectionMode
        val strategy = settings.helperConnectionStrategy

        if (!DiscoveryModePolicy.usesNetworkDiscovery(mode, strategy)) return
        // [BUG_FIX] isBusy, not isConnected. isConnected excludes Connecting, so a rescan landing
        // inside the connect-and-handshake window -- up to twelve seconds -- opened a second socket
        // to the head unit server, which connect() then refused at its own Connecting guard and
        // closed. That wedges the server just as thoroughly as leaking it would.
        //
        // Logged rather than returned silently: this gate and the re-arm below are the only two
        // ways the discovery loop can end without saying so, and a loop that stops for no visible
        // reason is the one thing a submitted log cannot be read for.
        if (commManager.isBusy) {
            AppLog.i("AapService: Discovery not started — a connection is live or being set up")
            return
        }
        if (wirelessServer == null && !oneShot) return

        AapService.scanningState.value = true

        // [BUG_FIX] Reused rather than rebuilt. This used to stop the old instance and replace it,
        // which defeated NetworkDiscovery's own guard: the replacement's scanJob is null, so it saw
        // no scan to wait for and probed the head unit server while the discarded instance still
        // had a probe in flight. Both reach port 5277, one of them is thrown away, and the server
        // binds to the connection nobody follows through -- deaf until the user restarts it by
        // hand. Keeping the instance lets startScan() serialise, which is what it was written for.
        // A real mode change still gets a fresh instance: stopWirelessServer() nulls this.
        val discovery = networkDiscovery ?: NetworkDiscovery(service, object : NetworkDiscovery.Listener {
            override fun onServiceFound(ip: String, port: Int, socket: java.net.Socket?) {
                if (commManager.isBusy) {
                    // Connected, or connecting, by the time this callback fired; discard the
                    // socket. isBusy rather than isConnected because handing it to connect()
                    // during a connect in flight only gets it closed one frame later.
                    try { socket?.close() } catch (e: Exception) {}
                    return
                }
                when (port) {
                    5277 -> {
                        // Headunit Server detected — reuse the pre-opened socket when possible
                        AppLog.i("Auto-connecting to Headunit Server at $ip:$port (reusing socket)")
                        serviceScope.launch {
                            if (socket != null && socket.isConnected)
                                commManager.connect(socket)
                            else
                                commManager.connect(ip, 5277)
                        }
                    }
                    5289 -> {
                        // WiFi Launcher detected. The wake (holding the probe socket open) already
                        // happened in NetworkDiscovery; here we just wait for the helper to launch
                        // and connect back to our WirelessServer on 5288.
                        AppLog.i("AapService: WiFi Launcher detected at $ip:$port; awaiting inbound helper connection on 5288")
                    }
                }
            }

            // The flag comes from the scan that finished, not from the call that built this
            // listener: the instance outlives any single request now, so capturing it here would
            // pin every later scan to the first caller's choice.
            override fun onScanFinished(wasOneShot: Boolean) {
                AapService.scanningState.value = false
                if (wasOneShot) {
                    AppLog.i("One-shot scan finished.")
                    return
                }
                // Reschedule the next scan to avoid hammering the network — and slow right down
                // when the peer we keep reaching accepts the connection and never answers, which
                // no amount of retrying fixes and which costs it a stranded socket each time.
                //
                // Unless the network changed while this sweep was running. Joining the phone's
                // network has to start a scan promptly — waiting out the loop is most of a
                // minute at the moment the user is starting a drive — and this is how that is
                // done safely. The kick must never cancel a live probe to get there: two sweeps
                // probing the head unit server at once is what wedges it, so the kick only makes
                // the *next* sweep immediate, on the network that has actually arrived.
                val delayMs = if (rescanWithoutWaiting) {
                    rescanWithoutWaiting = false
                    AppLog.i("AapService: network changed during the last scan; rescanning immediately")
                    0L
                } else {
                    UnresponsivePeerPolicy.rescanDelayMs(commManager.silentPeerFailures)
                }
                serviceScope.launch {
                    delay(delayMs)
                    if (wirelessServer == null) {
                        AppLog.i("AapService: Discovery loop ends — the wireless server is gone")
                    } else if (commManager.isBusy) {
                        AppLog.i("AapService: Discovery loop ends — a connection is live or being set up")
                    } else {
                        startDiscovery()
                    }
                }
            }
        })
        networkDiscovery = discovery
        discovery.startScan(oneShot)
    }

    fun stopWirelessServer() {
        activeWifiMode = -1
        activeHelperStrategy = -1
        activeNativeTransport = null
        networkDiscovery?.stop()
        networkDiscovery = null
        // Belongs to the discovery loop that is going away; a fresh one starts scanning at once
        // anyway and would only spend it on a sweep that needed no hurrying.
        rescanWithoutWaiting = false
        discoveryDormantAfterWifiLoss = false
        wirelessServer?.stopServer()
        wirelessServer = null
        AapService.scanningState.value = false
        VpnControl.stopVpn(service)
    }

    // -------------------------------------------------------------------------
    // WirelessServer
    // -------------------------------------------------------------------------

    /**
     * Coroutine-based server that listens for incoming TCP connections on port 5288.
     *
     * Registers the service over mDNS (NSD) as `_aawireless._tcp` so Android Auto
     * Wireless clients can discover it automatically. Each accepted socket is handed
     * off to [CommManager.connect] on the service coroutine scope. Only one connection
     * is allowed at a time; subsequent sockets are closed immediately.
     *
     * Uses [isActive] for cooperative cancellation. [stopServer] cancels the job and
     * closes the server socket to unblock the blocking [ServerSocket.accept] call.
     */
    private inner class WirelessServer {
        private var serverSocket: ServerSocket? = null
        private var nsdManager: NsdManager? = null
        private var registrationListener: NsdManager.RegistrationListener? = null
        private var job: Job? = null

        /**
         * Whether the TCP port the phone is told to dial is actually bound right now.
         *
         * start() only launches a coroutine; the bind happens inside it and can fail (the port
         * still held by a previous session is the usual way). Handing the phone credentials for a
         * port nothing is listening on produces the worst possible log: a clean handshake, a
         * successful WiFi join, and then silence.
         */
        @Volatile var isListening = false
            private set

        /**
         * Whether the coroutine that owns the bind is still running.
         *
         * [isListening] alone cannot separate "binding, give it a moment" from "died and will never
         * bind"; both are false. Replacing a server on the strength of that would tear down one that
         * was about to succeed, and the replacement would then race it for the same port.
         */
        val isAlive: Boolean get() = job?.isActive == true

        fun start(registerNsd: Boolean = true) {
            nsdManager = service.getSystemService(Context.NSD_SERVICE) as? NsdManager
            if (nsdManager == null) {
                AppLog.e("WirelessServer: NsdManager not available on this device.")
            } else if (registerNsd) {
                registerNsd()
            }

            // Outside the coroutine on purpose. Everything below runs on a scope that can already
            // be cancelled, in which case the block never executes and prints nothing at all; this
            // line is what tells a reader the difference between "never asked" and "asked, and the
            // answer never came". Two complete reporter captures could not be told apart without it.
            AppLog.i("WirelessServer: binding port 5288...")

            job = serviceScope.launch(Dispatchers.IO) {
                try {
                    // Unbound first, then the option, then bind. ServerSocket(int) binds inside the
                    // constructor, so setting reuseAddress after it is a no-op on a socket that is
                    // already bound - which is the whole failure this line was written to prevent.
                    // The previous peer's connection sits in TIME_WAIT for minutes after a session
                    // ends, so a re-init within that window threw BindException, isListening stayed
                    // false, and the next handshake woke the phone over Bluetooth and handed it
                    // nothing (NativeAaHandshakeManager aborts with "nothing is listening on 5288").
                    var bound: ServerSocket? = null
                    var attempt = 0
                    while (isActive && bound == null) {
                        attempt++
                        try {
                            bound = ServerSocket().apply {
                                reuseAddress = true
                                bind(java.net.InetSocketAddress(5288))
                            }
                        } catch (e: Exception) {
                            // The last attempt rethrows, so a permanent failure still reaches the
                            // catch below and is reported as an error rather than disappearing.
                            if (attempt >= BIND_ATTEMPTS) throw e
                            AppLog.w("WirelessServer: port 5288 did not bind on attempt $attempt of $BIND_ATTEMPTS (${e.javaClass.simpleName}: ${e.message}). Retrying in ${BIND_RETRY_DELAY_MS}ms.")
                            delay(BIND_RETRY_DELAY_MS)
                        }
                    }
                    if (bound == null) {
                        AppLog.i("WirelessServer: stopped before port 5288 could be bound.")
                        return@launch
                    }
                    serverSocket = bound
                    isListening = true
                    // A bind that worked ends the rebuild budget: the next failure, whenever it
                    // comes, is a fresh one and gets its own attempts.
                    lastWirelessRebuildAtMs = 0L
                    wirelessRebuildsInWindow = 0
                    wirelessRebuildWindowStartedAtMs = 0L
                    AppLog.i("Wireless Server listening on port 5288")
                    logLocalNetworkInterfaces()

                    while (isActive) {
                        AppLog.d("WirelessServer: Waiting for TCP connection on port 5288...")
                        val clientSocket = serverSocket?.accept() ?: break
                        AppLog.i("WirelessServer: Incoming connection detected from ${clientSocket.inetAddress}")
                        serviceScope.launch {
                            if (commManager.isConnected) {
                                AppLog.w("WirelessServer: Already connected, dropping client from ${clientSocket.inetAddress}")
                                withContext(Dispatchers.IO) {
                                    try { clientSocket.close() } catch (e: Exception) {}
                                }
                            } else if (android.os.SystemClock.elapsedRealtime() < exitState.cooldownUntil) {
                                // [FIX] User just exited AA — reject the instant reconnection.
                                AppLog.w("WirelessServer: Rejecting connection from ${clientSocket.inetAddress} — user exit cooldown active (${exitState.cooldownUntil - android.os.SystemClock.elapsedRealtime()}ms remaining)")
                                withContext(Dispatchers.IO) {
                                    try { clientSocket.close() } catch (e: Exception) {}
                                }
                            } else {
                                AppLog.i("WirelessServer: Accepted client connection from ${clientSocket.inetAddress}. Passing to CommManager...")
                                exitState.onPhysicalLinkChanged() // Clear flag on genuine new connection
                                commManager.connect(clientSocket)
                            }
                        }
                    }
                } catch (e: Exception) {
                    // The cancelled branch used to be silent, which made a server that was torn
                    // down indistinguishable from one that was never started.
                    if (isActive) AppLog.e("Wireless server error", e)
                    else AppLog.i("WirelessServer: port 5288 released (${e.javaClass.simpleName}).")
                } finally {
                    isListening = false
                    unregisterNsd()
                    try { serverSocket?.close() } catch (e: Exception) {}
                }
            }
        }

        /** Logs all non-loopback IPv4 addresses; useful for debugging connectivity issues. */
        private fun logLocalNetworkInterfaces() {
            try {
                val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
                while (interfaces.hasMoreElements()) {
                    val iface = interfaces.nextElement()
                    val addresses = iface.inetAddresses
                    while (addresses.hasMoreElements()) {
                        val addr = addresses.nextElement()
                        if (!addr.isLoopbackAddress && addr is java.net.Inet4Address) {
                            AppLog.i("Interface: ${iface.name}, IP: ${addr.hostAddress}")
                        }
                    }
                }
            } catch (e: Exception) {
                AppLog.e("Error logging interfaces", e)
            }
        }

        private fun registerNsd() {
            val serviceInfo = NsdServiceInfo().apply {
                serviceName = "AAWireless"
                serviceType = "_aawireless._tcp"
                port = 5288
            }
            registrationListener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) = AppLog.i("NSD Registered: ${info.serviceName}")
                override fun onRegistrationFailed(info: NsdServiceInfo, err: Int) = AppLog.e("NSD Reg Fail: $err")
                override fun onServiceUnregistered(info: NsdServiceInfo) = AppLog.i("NSD Unregistered")
                override fun onUnregistrationFailed(info: NsdServiceInfo, err: Int) = AppLog.e("NSD Unreg Fail: $err")
            }
            nsdManager?.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, registrationListener)
        }

        private fun unregisterNsd() {
            registrationListener?.let { nsdManager?.unregisterService(it) }
            registrationListener = null
        }

        fun stopServer() {
            job?.cancel()
            job = null
            // Close the socket to unblock the accept() call in the coroutine.
            try { serverSocket?.close() } catch (e: Exception) {}
        }
    }

    // -------------------------------------------------------------------------
    // Companion
    // -------------------------------------------------------------------------

    fun prepare() {
        nativeAaHandshakeManager = NativeAaHandshakeManager(service, serviceScope)
        wifiDirectManager = WifiDirectManager(service)
        softApCredentialsProvider = SoftApCredentialsProvider(service, serviceScope, App.provide(service).settings)
        localHotspotCredentialsProvider = LocalHotspotCredentialsProvider(service, serviceScope).also { provider ->
            provider.setCredentialsListener { ssid, psk, ip, bssid -> onNativeCredentials(ssid, psk, ip, bssid) }
            provider.setInvalidatedListener { nativeAaHandshakeManager?.invalidateCredentials() }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            try {
                nearbyManager = NearbyManager(service, serviceScope) { socket ->
                    val appSettings = App.provide(service).settings
                    appSettings.saveLastConnection(Settings.CONNECTION_TYPE_NEARBY)
                    serviceScope.launch(Dispatchers.IO) {
                        commManager.connect(socket)
                    }
                }
            } catch (e: Exception) {
                AppLog.e("AapService: Failed to init NearbyManager: ${e.message}")
            }
        }
    }

    fun bindCredentials() {
        wifiDirectManager?.setCredentialsListener { ssid, psk, ip, bssid ->
            onNativeCredentials(ssid, psk, ip, bssid)
        }
        // Settling counts as in-flight here: isHandshakeInFlight() goes false the instant Type 3
        // is written, but the phone still has to associate, do WPS and get a DHCP lease, and
        // recreating the group in that window hands it an SSID it can no longer join.
        wifiDirectManager?.setNativeHandshakeStateProvider {
            nativeAaHandshakeManager?.isHandshakeInFlight() == true ||
                nativeAaHandshakeManager?.isHandoffSettling() == true
        }
        wifiDirectManager?.setNativeSessionConnectedProvider { commManager.isConnected }
        wifiDirectManager?.setNativeGroupInvalidatedListener { nativeAaHandshakeManager?.invalidateCredentials() }
        softApCredentialsProvider?.setCredentialsListener { ssid, psk, ip, bssid ->
            onNativeCredentials(ssid, psk, ip, bssid)
        }
        softApCredentialsProvider?.setInvalidatedListener { nativeAaHandshakeManager?.invalidateCredentials() }
    }

    fun stopProvidersAndMonitoring() {
        // Before the hotspot goes, not after: SoftApCredentialsProvider watches
        // WIFI_AP_STATE_CHANGED and switches an access point it started back on when it sees one
        // drop. Left registered here it would treat this very teardown as the hotspot failing and
        // bring it back up as the service dies — leaving the access point running with nothing
        // left to serve it.
        softApCredentialsProvider?.stop()

        localHotspotCredentialsProvider?.stop()

        if (App.provide(service).settings.autoEnableHotspot &&
            UserExitHotspotPolicy.usesHeadUnitHotspot(service.settings.wifiConnectionMode, service.settings.helperConnectionStrategy, nativeTransport())) {
            AppLog.i("AapService: Auto-disabling hotspot...")
            HotspotManager.setHotspotEnabled(service, false)
        }

        wifiReadyTimeoutJob?.cancel()
        wifiReadyTimeoutJob = null
        wifiReadyCallback?.let {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                val cm = service.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                try { cm.unregisterNetworkCallback(it) } catch (_: Exception) {}
            }
            wifiReadyCallback = null
        }

        releaseWifiLock()
        unregisterNetworkMonitor()
    }

    fun stopTransports() {
        stopWirelessServer()
        wifiDirectManager?.stop()
        nearbyManager?.stop()
    }

    suspend fun disconnectTransports(state: CommManager.ConnectionState.Disconnected) {
        nearbyManager?.stop() // Disconnect Nearby tunnel

        val settings = App.provide(service).settings
        // Effective, not stored: with WiFi left out of the connection types nothing wireless
        // ran, so ending a USB session must not re-arm Native AA or bounce the hotspot.
        val mode = WirelessScopePolicy.effectiveMode(settings.wifiConnectionMode, settings.connectionModes)
        val strategy = settings.helperConnectionStrategy

        if (mode == 3) {
            if (state.isUserExit) {
                AppLog.i("AapService: Native AA user exit. Stopping handshake manager.")
                nativeAaHandshakeManager?.stop()
            } else {
                // Unexpected disconnect — reset and re-initialize for auto-reconnect.
                AppLog.i("AapService: Native AA Mode disconnected. Resetting manager and group in 1.5s...")
                nativeAaHandshakeManager?.stop()
                serviceScope.launch {
                    delay(1500) // Give hardware time to settle before re-initializing P2P
                    initWifiMode(force = true)
                }
            }
        }

        // [FIX] User-initiated disconnect while a WiFi-Direct-hosting mode was active: tear
        // down the P2P group so the phone's OS-level connection actually drops (previously
        // only the AA session ended — the WiFi Direct network stayed up, with nothing to
        // tell Wireless Helper the session had ended). Skipped on unexpected disconnects:
        // mode==3's re-init above and scheduleReconnectIfNeeded() both want to keep/reuse
        // the existing group for fast reconnection there. Must await CommManager's async
        // teardown first so we never remove the P2P interface while the
        // ByeByeRequest/socket-close is still in flight.
        if (state.isUserExit && WifiModePolicy.usesWifiDirect(mode, strategy, nativeTransport())) {
            commManager.awaitDisconnectComplete()
            AppLog.i("AapService: CommManager teardown complete. Stopping WiFi Direct group.")
            wifiDirectManager?.stop()
        } else if (state.isUserExit && mode == 3 && nativeTransport() == NativeTransport.LOCAL_HOTSPOT) {
            commManager.awaitDisconnectComplete()
            localHotspotCredentialsProvider?.stop()
        } else if (state.isUserExit) {
            // The same question for the routes that run on a soft AP instead of a P2P group.
            // Closing the socket does not make the phone leave the network — it stays
            // associated and Android Auto retries its wireless setup until it throttles itself
            // — so the access point has to go, and for the same reason as above only once
            // CommManager has finished. Unlike a P2P group the access point is usually the
            // user's own, and switching one back on is best effort, so it only comes down when
            // they have already handed the app that job.
            //
            // Restarted rather than left down. It has to disappear for the phone to be put off
            // it, but leaving it off charges the whole bring-up — measured at ~20s on a unit
            // that refuses setSoftApConfiguration() — to the next connection, with the phone
            // waiting through it. Paying it here spends the same seconds while the user is
            // already walking away.
            val action = UserExitHotspotPolicy.onUserExit(
                mode, strategy, nativeTransport(), settings.autoEnableHotspot,
                settings.hotspotTeardownProvenUnsafe
            )
            if (action != HotspotExitAction.NONE) {
                commManager.awaitDisconnectComplete()
                // Stop watching an access point nobody is connecting over, either way: this
                // holds a system broadcast receiver and can still re-enable the hotspot on its
                // own long after the user has finished with it.
                softApCredentialsProvider?.stop()
            }
            when (action) {
                HotspotExitAction.DISABLE -> {
                    AppLog.i("AapService: CommManager teardown complete. Restarting the hotspot so the phone leaves the network.")
                    if (!HotspotManager.restart(service)) {
                        // The one way to learn that this radio will not host an access point
                        // again once it has been taken down. Remembered so it costs the user
                        // one hotspot rather than one per session — from here on this device's
                        // access point is left alone and the phone is told, in the branch
                        // below, what that means.
                        settings.hotspotTeardownProvenUnsafe = true
                        AppLog.w(
                            "AapService: This device did not bring its access point back after " +
                                "the app took it down, so it will not be taken down again. " +
                                "Ending a session will leave the phone on the network from now " +
                                "on — end it from the phone's own Android Auto notification if " +
                                "that becomes a problem."
                        )
                    }
                }
                HotspotExitAction.WARN_LEFT_UP -> AppLog.w(
                    "AapService: Stopping the connection does not switch this device's hotspot " +
                        "off — either the app was not given charge of it, or this device has " +
                        "already shown it cannot switch one back on. So the phone stays " +
                        "joined to it and Android Auto may keep retrying until it throttles " +
                        "itself. Turn the hotspot off and on again to clear that, or end the " +
                        "session from the phone's own Android Auto notification instead, which " +
                        "makes it leave the network by itself."
                )
                HotspotExitAction.NONE -> {}
            }
        }
    }

    fun restartDiscoveryAfterDisconnect(settings: Settings) {
        serviceScope.launch {
            delay(2000)
            if (!commManager.isConnected) {
                if (settings.wifiConnectionMode == 2 && settings.helperConnectionStrategy == 2) {
                    nearbyManager?.start()
                } else if (settings.wifiConnectionMode == 2 && settings.helperConnectionStrategy == 1) {
                    val wifiManager = service.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
                    if (wifiManager.isWifiEnabled) {
                        wifiDirectManager?.makeVisible()
                    }
                } else if (discoveryDormantAfterWifiLoss) {
                    AppLog.i(
                        "AapService: link-loss teardown — leaving discovery down until a " +
                            "network comes back, rather than scanning the one that went away."
                    )
                } else {
                    startDiscovery()
                }
            }
        }
    }

    fun startManualScan() {
        val settings = App.provide(service).settings
        val mode = settings.wifiConnectionMode
        val strategy = settings.helperConnectionStrategy

        // [FIX] Reset exit flags on manual scan start
        exitState.reset()
        Settings.clearBootLoopState(service)
        initWifiMode(force = true)

        if (mode == 2 && strategy == 2) {
            AppLog.i("AapService: Force-starting Nearby discovery from UI")
            nearbyManager?.start()
        } else if (mode == 2 && strategy == 1) {
            AppLog.i("AapService: Force-starting WiFi Direct discovery from UI")
            val wifiManager = service.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
            if (wifiManager.isWifiEnabled) {
                wifiDirectManager?.makeVisible()
            } else {
                ToastUtils.showToast(service, service.getString(R.string.wifi_disabled_info), Toast.LENGTH_SHORT)
            }
        } else if (mode != 3) {
            startDiscovery(oneShot = (mode != 2))
        }
    }

    fun pokeNative(intent: Intent?) {
        val mac = intent?.getStringExtra(AapService.EXTRA_MAC)
        if (mac != null) {
            AppLog.i("AapService: Received manual Native-AA poke request for $mac")
            // [FIX] Reset exit flags so the subsequent connection is accepted
            exitState.reset()

            val settings = App.provide(service).settings
            if (activeWifiMode != 3 || settings.wifiConnectionMode != 3) {
                AppLog.i("AapService: Initializing Native AA mode before poke...")
                initWifiMode(force = true)
            } else if (nativeAaHandshakeManager?.isActive() != true) {
                // A completed handoff closes the AA listeners while leaving the manager
                // running, and start() returns immediately on isRunning - so calling it here
                // reopened nothing. The poke then woke the phone, the phone opened RFCOMM,
                // and nothing was listening: the button appeared to do nothing however many
                // times it was pressed. A full re-init is what reopens them, which is what
                // the Bluetooth auto-start path below already does for the same reason.
                AppLog.i("AapService: Native AA listeners are closed — re-arming before the poke.")
                initWifiMode(force = true)
            } else {
                AppLog.d("AapService: Already in Native AA mode, skipping re-init.")
                // Just ensure servers are running if they were stopped for some reason
                startWirelessServer()
                nativeAaHandshakeManager?.start()
            }

            nativeAaHandshakeManager?.manualPoke(mac)
        }
    }

    fun onBluetoothAutoStart() {
        // AutoStartReceiver fires this on ACL_CONNECTED from a trusted device. If the
        // service process was already alive (e.g. survived a prior disconnect/exit in
        // this same session), onCreate()'s initWifiMode() never re-runs, so a Native AA
        // mode that was stopped after a user exit (nativeAaHandshakeManager.stop() at
        // disconnect) would otherwise stay dead forever despite the phone reconnecting.
        // Only force a re-init when it's actually stopped — on a genuine cold start,
        // onCreate() already armed everything moments ago and re-running would tear
        // down and recreate the P2P group (new random SSID/passphrase) right as it's
        // being delivered to the phone.
        // A successful handoff closes the AA listeners, so isActive() is false for the
        // whole life of a working session — without the connection check below, any
        // later ACL_CONNECTED (the phone's own Bluetooth profiles reconnecting, or one
        // of our pokes) would tear down a session that is projecting fine.
        val settings = App.provide(service).settings
        val sessionUp = commManager.isConnected ||
            commManager.connectionState.value is CommManager.ConnectionState.Connecting
        val nativeAllowed = WirelessScopePolicy.effectiveMode(
            settings.wifiConnectionMode, settings.connectionModes) == 3
        if (nativeAllowed && !sessionUp &&
            nativeAaHandshakeManager?.isActive() != true &&
            nativeAaHandshakeManager?.isAttemptInFlight() != true) {
            AppLog.i("AapService: Bluetooth auto-start — Native AA handshake manager was stopped, re-arming.")
            exitState.reset()
            initWifiMode(force = true)
        }
    }

    fun connectNearby(intent: Intent?) {
        val endpointId = intent?.getStringExtra(AapService.EXTRA_ENDPOINT_ID)
        if (endpointId != null) {
            AppLog.i("AapService: Connecting to Nearby endpoint $endpointId")
            nearbyManager?.connectToEndpoint(endpointId)
        }
    }

    val waitingForWifi: Boolean get() = wifiReadyTimeoutJob?.isActive == true
    val hasServer: Boolean get() = wirelessServer != null

    fun stopHandshake() {
        nativeAaHandshakeManager?.stop()
    }

    private companion object {
        /** Bind attempts before the wireless server gives up and reports the port unusable. */
        private const val BIND_ATTEMPTS = 3

        /** Gap between them. A port released by a peer that just left frees within this. */
        private const val BIND_RETRY_DELAY_MS = 700L
        /**
         * `NetworkCallback.onAvailable` fires per network and again on re-validation, so a
         * single join can produce several. One discovery kick per join is what is wanted.
         */
        private const val NETWORK_AVAILABLE_DEBOUNCE_MS = 1000L

        /**
         * How long a link-loss teardown may take. The interface is already on its way down and the
         * broadcast is holding the system up, so this is a budget rather than a target: the
         * ByeBye and the socket close together take well under 200 ms when the link still works,
         * and when it does not there is nothing to wait for.
         */
        private const val LINK_LOSS_TEARDOWN_BUDGET_MS = 1500L
    }
}
