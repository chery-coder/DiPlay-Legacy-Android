package com.shilapi.xcertplay.orchestration

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.shilapi.xcertplay.airplay.AirPlayListenerIdentity
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.airplay.AirPlayTcpAccepted
import com.shilapi.xcertplay.bluetooth.CarPlayBluetoothManager
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import com.shilapi.xcertplay.compat.realSdkInt
import com.shilapi.xcertplay.iap2.session.Iap2Session
import com.shilapi.xcertplay.mfi.Iap2MfiAuthenticationClient
import com.shilapi.xcertplay.network.CarPlayBonjour
import com.shilapi.xcertplay.network.CarPlayVpnService
import com.shilapi.xcertplay.network.ExistingWifiManager
import com.shilapi.xcertplay.network.HostapdHotspotManager
import com.shilapi.xcertplay.network.HotspotAddressPolicy
import com.shilapi.xcertplay.network.HotspotAddressRecovery
import com.shilapi.xcertplay.network.LegacyWifiP2pGroupManager
import com.shilapi.xcertplay.network.LocalOnlyHotspotManager
import com.shilapi.xcertplay.network.ManualHotspotManager
import com.shilapi.xcertplay.network.MdnsSniffer
import com.shilapi.xcertplay.network.PhoneProbe
import com.shilapi.xcertplay.network.WifiP2pGroupManager
import com.shilapi.xcertplay.network.WifiScanPause
import com.shilapi.xcertplay.network.WirelessHotspotBackend
import com.shilapi.xcertplay.network.WirelessHotspotInfo
import com.shilapi.xcertplay.network.WirelessHotspotManager
import com.shilapi.xcertplay.network.WirelessInterfaceDiagnostics
import com.shilapi.xcertplay.network.WirelessReceiveDiagnostics
import com.shilapi.xcertplay.network.WirelessStartupDiagnostics
import com.shilapi.xcertplay.network.WirelessStartupException
import com.shilapi.xcertplay.network.WirelessStartupFailure
import com.shilapi.xcertplay.network.WirelessStartupPolicy
import com.shilapi.xcertplay.network.diagnosticSummary
import com.shilapi.xcertplay.orchestration.CarPlayController.Phase
import com.shilapi.xcertplay.transport.BlockingDuplexByteStream
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import com.shilapi.xcertplay.transport.Iap2WirelessCarPlayEndpoint
import com.shilapi.xcertplay.transport.Iap2WirelessControlClient
import com.shilapi.xcertplay.transport.Iap2WirelessControlResult
import com.shilapi.xcertplay.transport.Iap2WirelessControlTerminal
import com.shilapi.xcertplay.transport.Iap2WirelessIdentification
import com.shilapi.xcertplay.transport.Iap2WirelessLinkRole
import com.shilapi.xcertplay.transport.forWirelessLink
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Owns the generation, network attachment and listener of each wireless connection attempt. */
internal class WirelessCarPlayConnection(
    private val runtime: CarPlayController.TransportHost,
    private val tunnelExecutor: ExecutorService,
) {
    private val appContext = runtime.appContext
    private val config = runtime.config
    private val airPlayConfig = runtime.airPlayConfig
    private val identity = runtime.identity
    private val pairings = runtime.pairings
    private val media = runtime.media
    private val executor = runtime.executor
    private val startupTimer = runtime.startupTimer
    private val sessionListener = runtime.sessionListener
    private val activeSession get() = runtime.activeSession
    private val closed get() = runtime.closed
    private val phase get() = runtime.phase

    @Volatile private var hotspot: WirelessHotspotManager? = null
    @Volatile private var wifiScanPause: WifiScanPause? = null
    @Volatile private var bonjour: CarPlayBonjour? = null
    private val wirelessResourceLock = Any()
    private val wirelessFailureReported = AtomicBoolean(false)
    @Volatile private var firstTcpWatchdog: FirstTcpWatchdog? = null
    // Issue #293 (upstream port): the address family advertised to the phone, its
    // alternate-family candidate, and the recovery sampler used to flip families
    // after a first-TCP timeout. Without the flip every retry re-advertised the
    // same family and repeated the identical failure.
    @Volatile private var wirelessPublishedAddress: InetAddress? = null
    @Volatile private var wirelessAlternateAddress: InetAddress? = null
    @Volatile private var wirelessAddressRecovery: HotspotAddressRecovery? = null
    @Volatile private var wirelessDiagnostics: WirelessStartupDiagnostics? = null
    @Volatile private var wirelessTunnelChannel: Iap2Session? = null
    @Volatile private var wirelessRuntimeIdentification: Iap2IdentificationConfig? = null
    @Volatile private var wirelessAirPlayEndpoint: Iap2WirelessCarPlayEndpoint? = null
    private val wirelessGeneration = AtomicInteger(0)
    private val wirelessConnectionProof = WirelessConnectionProof<AirPlaySession>()

    private val radio = CarPlayBluetoothBootstrap(runtime)
    private val handoff: WirelessBluetoothHandoff = WirelessBluetoothHandoff(
        runtime, radio, wirelessResourceLock, wirelessGeneration, wirelessFailureReported, wirelessConnectionProof,
    ) { generation -> closeWirelessStack(generation = generation) }

    fun onCommand(type: String) = handoff.onCommand(type)
    fun isCurrent(generation: Int) = generation == wirelessGeneration.get()

    /** Keep generation validation, failure publication and any teardown in the same lock order. */
    fun reportFailure(generation: Int?, report: (Int?) -> Unit) {
        synchronized(wirelessResourceLock) {
            if (closed || generation != null && !isCurrent(generation)) return
            val isWireless = config.transport == CarPlayTransport.WIRELESS
            if (isWireless) {
                if (!wirelessFailureReported.compareAndSet(false, true)) return
                handoff.restoreHandoffBluetooth(wirelessGeneration.get())
                firstTcpWatchdog?.terminate()
            }
            report(if (isWireless) wirelessGeneration.get() else null)
        }
    }

    fun stopWatchdog() { firstTcpWatchdog?.terminate() }
    fun cancelHotspotStartup() { (hotspot as? ManualHotspotManager)?.close() }
    fun invalidate() { wirelessGeneration.incrementAndGet() }

    fun close(service: CarPlayVpnService?) {
        runtime.teardown.closeBestEffort("wireless stack") { closeWirelessStack(service) }
        runtime.teardown.closeBestEffort("Wi-Fi scan pause") { wifiScanPause?.close() }
        wifiScanPause = null
    }

    fun clearEndpoint() {
        wirelessRuntimeIdentification = null
        wirelessAirPlayEndpoint = null
    }

    fun startWireless(expectedGeneration: Int? = null) {
        val generation = synchronized(wirelessResourceLock) {
            if (closed || expectedGeneration != null && expectedGeneration != wirelessGeneration.get()) return
            wirelessFailureReported.set(false)
            runtime.newAttempt()
            runtime.availabilityPollGeneration.incrementAndGet()
            runtime.phase = Phase.WIRELESS
            handoff.resetForStart()
            val next = wirelessGeneration.incrementAndGet()
            runtime.onStatus(CarPlayStatus.StartingHotspot, next)
            next
        }
        executor.execute { runWireless(generation) }
    }

    /**
     * 上报设备加入/离开 Wi-Fi Direct 组（port 自 ding2548-ui/DiPlay@main）。
     *
     * 两种无线失败在其他日志里看起来一模一样——"手机没加入我们的 Wi-Fi"和
     * "手机加入了但没连 AirPlay"都以没有 `airplay connection accepted from`
     * 收尾，但修法完全相反。这几行是唯一能区分它们的证据，因此在整个
     * 建连窗口内运行，每次变化都记一笔。
     */
    private fun startWirelessClientWatch(
        generation: Int,
        manager: WirelessHotspotManager,
        interfaceName: String?,
    ) {
        Thread(
            {
                var lastReported = -1
                val deadline = System.nanoTime() +
                    WIRELESS_CLIENT_WATCH_MILLIS * 1_000_000L
                while (
                    !closed &&
                    generation == wirelessGeneration.get() &&
                    System.nanoTime() < deadline
                ) {
                    val count = manager.joinedClientCount()
                    if (count != null && count != lastReported) {
                        val justJoined = count > 0 && lastReported == 0
                        lastReported = count
                        runtime.debugLog(
                            if (count == 0) {
                                "wireless group clients=0；手机尚未加入本机 Wi-Fi"
                            } else {
                                "wireless group clients=$count；已有设备加入本机 Wi-Fi"
                            },
                        )
                        if (justJoined) {
                            // 手机刚入网：它到底拿没拿到 IP、mDNS 栈活没活？
                            // 没有这一问，"手机无流量"分不清是 DHCP 失败还是手机侧 CarPlay 策略静默。
                            PhoneProbe.start(interfaceName) { runtime.debugLog(it) }
                        }
                    }
                    try {
                        Thread.sleep(WIRELESS_CLIENT_WATCH_POLL_MILLIS)
                    } catch (_: InterruptedException) {
                        return@Thread
                    }
                }
            },
            "xcertplay-wifi-clients",
        ).apply { isDaemon = true }.start()
    }

    fun restartWireless() {
        val generation = synchronized(wirelessResourceLock) {
            firstTcpWatchdog?.terminate()
            wirelessGeneration.incrementAndGet()
        }
        Thread(
            {
                closeWirelessStack(generation = generation)
                startWireless(generation)
            },
            "xcertplay-wireless-restart",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun runWireless(generation: Int) {
        var stage = "hotspot startup"
        // IKU53B: the AirPlay session object of a previous run can still be
        // referenced when a restart begins (onSessionEnded arrives
        // asynchronously). The bootstrap must not treat that dying session
        // as a live one, or the loop and the late poll both exit at once
        // and the run reports success over Wi-Fi while video is dead.
        // Snapshot the session this run starts with; only a DIFFERENT
        // session counts as active for this run.
        val sessionAtStart = activeSession
        fun isNewSessionActive(): Boolean =
            (activeSession != null && activeSession !== sessionAtStart) || handoff.active
        try {
            runtime.debugLog("wireless bring-up generation=$generation starting")
            radio.awaitAdapter { isStaleWirelessRun(generation) }
            closeWirelessStack(generation = generation)
            if (
                closed ||
                phase != Phase.WIRELESS ||
                generation != wirelessGeneration.get()
            ) {
                return
            }

            val listenerIdentity = AirPlayListenerIdentity(generation)
            val watchdog = FirstTcpWatchdog(
                listener = listenerIdentity,
                schedule = { delay, action ->
                    val future = startupTimer.schedule({ action() }, delay, TimeUnit.MILLISECONDS)
                    val cancel: () -> Unit = { future.cancel(false); Unit }
                    cancel
                },
                onTimeout = {
                    if (!closed && generation == wirelessGeneration.get()) {
                        flipWirelessAddressFamily(generation)
                        runtime.fail(WirelessStartupException(WirelessStartupFailure.FIRST_TCP_TIMEOUT,
                            "No AirPlay TCP after CarPlay StartSession"), generation)
                        Thread({ closeWirelessStack(generation = generation) }, "diplay-startup-cleanup")
                            .apply { isDaemon = true; start() }
                    }
                },
                log = { runtime.debugLog("wireless startup generation=$generation listener=${listenerIdentity.id} $it") },
            )
            firstTcpWatchdog = watchdog
            val mfi = runtime.mfiSession?.client
                ?: throw IOException("MFi coprocessor client is unavailable")
            runtime.wirelessChain(5, "starting hotspot")
            val hotspotInfo = startWirelessHotspot(generation)
            if (isStaleWirelessRun(generation)) {
                return
            }
            pauseWifiScans(hotspotInfo.backend)
            val startedHotspot = hotspot
            wirelessConnectionProof.begin(generation) {
                if (!isStaleWirelessRun(generation)) startedHotspot?.onCarPlayConfirmed()
            }
            val preferredFamily = HotspotAddressPolicy.parseFamily(
                appContext.getSharedPreferences(WIRELESS_PREFS, Context.MODE_PRIVATE)
                    .getString(HOTSPOT_FAMILY_PREFERENCE_KEY, null),
            )
            val addressRecovery = HotspotAddressRecovery(
                sample = { hotspotCandidates(hotspotInfo, fallbackToSnapshot = false) },
                cancelled = { isStaleWirelessRun(generation) },
                pause = Thread::sleep,
                log = { if (!isStaleWirelessRun(generation)) runtime.debugLog(it) },
            )
            val candidates = addressRecovery.awaitCandidates(hotspotCandidates(hotspotInfo), preferredFamily)
            val hostAddress = HotspotAddressPolicy.select(candidates, preferredFamily)
                ?: hotspotInfo.hostAddress
                ?: throw IOException(
                    "Wireless hotspot did not provide a usable host address",
                )
            synchronized(wirelessResourceLock) {
                if (isStaleWirelessRun(generation)) return
                wirelessPublishedAddress = hostAddress
                wirelessAlternateAddress = HotspotAddressPolicy.alternateFamilyCandidate(candidates, hostAddress)
                wirelessAddressRecovery = addressRecovery
            }
            if (
                hostAddress is Inet6Address &&
                (!hostAddress.isLinkLocalAddress || hostAddress.scopeId == 0)
            ) {
                throw IOException(
                    "Wireless hotspot link-local IPv6 address is not scoped",
                )
            }
            val hostAddressText = hostAddressText(hostAddress)
            val deviceIdentifier = hotspotInfo.bssid
                ?.takeUnless { it.equals(ADAPTER_ADDRESS_PLACEHOLDER, ignoreCase = true) }
                ?: airPlayConfig.deviceId
            runtime.wirelessChain(6, "hotspot ready backend=${hotspotInfo.backend.label} iface=${hotspotInfo.interfaceName ?: "unknown"}")
            runtime.debugLog(
                "wireless hotspot backend=${hotspotInfo.backend.label} " +
                    "iface=${hotspotInfo.interfaceName ?: "unknown"} " +
                    "family=${if (hostAddress is Inet6Address) "IPv6" else "IPv4"} " +
                    "preference=${preferredFamily ?: "default"} " +
                    "alternate=${wirelessAlternateAddress != null} " +
                    "identitySource=${if (deviceIdentifier == hotspotInfo.bssid) "interface" else "saved"} " +
                    "host=$hostAddressText " +
                    "band=${hotspotInfo.bandLabel} channel=${hotspotInfo.channel} " +
                    "frequency=${hotspotInfo.frequencyMHz?.toString() ?: "unknown"}MHz",
            )
            var startedBonjour: CarPlayBonjour? = null
            val receiveDiagnostics = WirelessReceiveDiagnostics(hotspotInfo.interfaceName)
            val diagnostics = WirelessStartupDiagnostics(
                sample = {
                    "${WirelessInterfaceDiagnostics.snapshot(hotspotInfo.interfaceName)} " +
                        "${startedHotspot?.connectionDiagnosticSnapshot() ?: "association=unknown"} " +
                        (startedBonjour?.diagnosticSnapshot() ?: "bonjour=not_started") + "\n" +
                        receiveDiagnostics.snapshot()
                },
                log = { message -> if (!isStaleWirelessRun(generation)) runtime.debugLog(message) },
            )
            wirelessDiagnostics = diagnostics
            runtime.onStatus(
                CarPlayStatus.HotspotReady(
                    ssid = hotspotInfo.ssid,
                    band = hotspotInfo.bandLabel,
                    channel = hotspotInfo.channel,
                    bssid = deviceIdentifier,
                    address = hostAddressText,
                    backend = hotspotInfo.backend.label,
                ),
            )
            runtime.onStatus(CarPlayStatus.WaitingForPairedIphone)
            hotspot?.let { startWirelessClientWatch(generation, it, hotspotInfo.interfaceName) }
            stage = "Bluetooth device selection"

            val hybridAdapter = CarPlayBluetoothManager.get(appContext)
            val adapter = radio.enableAdapter()
            // Bring up the Hybrid stacks too. The system BluetoothAdapter
            // above does NOT enable the USB dongle stack: on T3 the dongle
            // is the only data-capable Bluetooth, and without this call it
            // stays disabled and wireless can never reach it (P0-1).
            runCatching { hybridAdapter.enable() }
            // Issue #157: on vendor stacks (e.g. YunOS) the framework and hybrid adapters
            // may both report disabled while the user already entered the iPhone MAC
            // manually. radio.selectWirelessBluetoothDevice() consumes the manual address itself
            // (getRemoteDevice needs no enabled adapter), so let it run in that case.
            val manualPhoneAddress = config.wirelessBluetoothDeviceAddress
            val hasManualPhoneAddress = !manualPhoneAddress.isNullOrBlank() &&
                BluetoothAdapter.checkBluetoothAddress(manualPhoneAddress)
            val device = try {
                if (adapter != null &&
                    (adapter.isEnabled || hybridAdapter.isEnabled() || hasManualPhoneAddress)
                ) {
                    radio.selectWirelessBluetoothDevice(adapter)
                } else {
                    null
                }
            } catch (error: Throwable) {
                runtime.debugLog("wireless Bluetooth device selection not available: ${error.message}; proceeding with Wi-Fi discovery")
                null
            }
            val hostBluetoothMac = radio.accessoryBluetoothMac()
            // IKUZ2R: the bootstrap pages addresses, not framework devices.
            // Resolve the page list once: known phones first, then the
            // selected device, then the manually entered address. Units
            // without a system Bluetooth adapter still get a list here.
            val bootstrapTargets = WirelessBootstrapTargets.resolve(
                deviceAddress = device?.address,
                candidateAddresses = config.wirelessCandidateAddresses,
                manualAddress = config.wirelessBluetoothDeviceAddress,
            )
            runtime.debugLog(
                "wireless selected Bluetooth target targetAddress=${device?.address ?: "none"} localBt=$hostBluetoothMac candidates=${bootstrapTargets.size}",
            )
            val wirelessAirPlayConfig = airPlayConfig.copy(
                deviceId = deviceIdentifier,
                btMac = hostBluetoothMac,
            )

            runtime.onStatus(CarPlayStatus.AttachingNetwork)
            stage = "AirPlay listener startup"
            val service = runtime.awaitVpnService()
                ?: throw IOException("Could not bind the CarPlay AirPlay service")
            synchronized(wirelessResourceLock) {
                if (isStaleWirelessRun(generation)) return
                startedHotspot?.validateReady()
                when (
                    val result = service.attachWireless(
                        bindAddress = hostAddress,
                        config = wirelessAirPlayConfig,
                        identity = identity,
                        pairings = pairings,
                        mfi = mfi,
                        listener = wirelessSessionListener(generation, watchdog),
                        listenerIdentity = watchdog.listener,
                        media = media,
                        additionalBindAddresses = (candidates + hotspotInfo.hostAddresses).filter { it != hostAddress }.distinct(),
                    )
                ) {
                    is CarPlayVpnService.AttachResult.Started -> runtime.wirelessChain(11, "wireless AirPlay transport attached, waiting for iPhone TCP")
                    CarPlayVpnService.AttachResult.AlreadyStarted ->
                        throw IOException("Wireless AirPlay transport is already attached")
                    CarPlayVpnService.AttachResult.Reused -> Unit
                    is CarPlayVpnService.AttachResult.Failed ->
                        throw IOException(result.message)
                }
            }
            val listenerPort = service.boundPort() ?: wirelessAirPlayConfig.port
            val advertisedAirPlayConfig = wirelessAirPlayConfig.copy(port = listenerPort)
            runtime.debugLog(
                "wireless AirPlay listener attached bind=$hostAddressText " +
                    "port=$listenerPort" +
                    (if (listenerPort != airPlayConfig.port) " (preferred ${airPlayConfig.port} in use)" else ""),
            )
            if (isStaleWirelessRun(generation)) {
                return
            }

            val wirelessIdentification = Iap2WirelessIdentification(hostBluetoothMac, hotspotInfo.ssid)
            val bootstrapIdentification = config.identification.forWirelessLink(
                Iap2WirelessLinkRole.BLUETOOTH_BOOTSTRAP,
                wirelessIdentification,
            )
            val runtimeIdentification = config.identification.forWirelessLink(
                Iap2WirelessLinkRole.RUNTIME_TUNNEL,
                wirelessIdentification,
            )
            val endpoint = Iap2WirelessCarPlayEndpoint(
                ssid = hotspotInfo.ssid,
                passphrase = hotspotInfo.passphrase,
                channel = hotspotInfo.channel,
                security = hotspotInfo.security,
                ipAddresses = HotspotAddressPolicy.offeredAddresses(hostAddress, candidates + hotspotInfo.hostAddresses)
                    .map(::hostAddressText)
                    .filter { it.isNotBlank() }
                    .distinct(),
                airPlayPort = listenerPort,
                deviceIdentifier = deviceIdentifier,
                publicKey = identity.publicKeyHex,
                sourceVersion = airPlayConfig.sourceVersion,
                accessPointBssid = hotspotInfo.accessPointBssid,
            )
            wirelessRuntimeIdentification = runtimeIdentification
            wirelessAirPlayEndpoint = endpoint
            runtime.debugLog(
                "wireless endpoint addressCount=${endpoint.ipAddresses.size} " +
                    "addresses=${endpoint.ipAddresses.joinToString(",")} " +
                    "family=${if (hostAddress is Inet6Address) "IPv6" else "IPv4"} " +
                    "port=${endpoint.airPlayPort} channel=${endpoint.channel} security=${endpoint.security}",
            )
            media.setIapTunnelHandler(::startWirelessTunnelControl)

            stage = "Bonjour discovery startup"
            val bonjourClient = CarPlayBonjour(
                context = appContext,
                config = advertisedAirPlayConfig,
                identity = identity,
                advertisedHost = hostAddress.hostAddress,
                // Bind discovery and its connect probe to the same AP/address family as AirPlay.
                // The car hotspot previously used system NSD, which could resolve another interface
                // or IPv6 while the listener/probe was bound to the AP's IPv4 address.
                // Some KitKat head units have no working servicediscovery system service.
                // Use bundled JmDNS instead of crashing in NsdManager.getMessenger().
                useInterfaceMdns = com.shilapi.xcertplay.network.useBundledCarPlayMdns(realSdkInt()),
                onEvent = { event -> runtime.debugLog("wireless bonjour: ${event.diagnosticSummary()}") },
                // Ported from dagou888/DiPlay-UIS8141E@9741cac: some Android 8.1
                // head units are much more reliable when the Personal Hotspot session
                // stays on one IPv4 interface; don't let JmDNS create an IPv6
                // responder on a second address family during the CarPlay handoff.
                additionalAddresses = hotspotInfo.hostAddresses.filter {
                    it != hostAddress && (
                        realSdkInt() > Build.VERSION_CODES.P ||
                            hotspotInfo.backend != WirelessHotspotBackend.EXISTING_WIFI ||
                            it is java.net.Inet4Address
                        )
                },
            )
            synchronized(wirelessResourceLock) {
                if (isStaleWirelessRun(generation)) return
                bonjour = bonjourClient
                startedHotspot?.validateReady()
            }
            startedBonjour = bonjourClient
            diagnostics.start()
            // Issue #293: the NSD registration confirmation inside start()
            // can block for seconds (a consistent ~3 s on a field unit), and
            // the Bluetooth bootstrap does not depend on it — the phone only
            // needs the advertisement once it joins the hotspot Wi-Fi, which
            // the bootstrap itself triggers and which takes seconds on the
            // phone side. Start it concurrently so the wait overlaps the
            // bootstrap instead of preceding it. A start failure surfaces in
            // the log; the first-TCP wait still bounds the run.
            Thread({
                try {
                    bonjourClient.start()
                    runtime.wirelessChain(7, "Bonjour/mDNS advertisement started")
                } catch (error: Throwable) {
                    runtime.debugLog("wireless bonjour start failed: ${error.message}")
                }
            }, "wireless-bonjour-start").apply { isDaemon = true }.start()
            runtime.debugLog("wireless Bonjour services started mode=interface iface=${hotspotInfo.interfaceName ?: "unknown"}")
            // 被动观察手机侧 mDNS 流量：回答"手机的查询/广播到底有没有到达我们"。
            // 与 Bonjour 客户端并行，只收不发；失败只记一行日志，不影响建连。
            MdnsSniffer.start(hotspotInfo.interfaceName) { runtime.debugLog(it) }
            if (isStaleWirelessRun(generation)) {
                return
            }

            // IKUZ2R: recording state for this wireless run. The phone is
            // recorded when an RFCOMM bootstrap connects (loop or late
            // poll); when the session arrives over Wi-Fi without any
            // bootstrap completing, the fallback below records the last
            // paged address once instead of losing the phone entirely.
            // A null name preserves the stored name for a known phone.
            var phoneRecordedThisRun = false
            var lastPagedAddress: String? = null
            fun recordPhoneConnectedOnce(address: String, name: String?) {
                phoneRecordedThisRun = true
                runtime.phoneConnected(address, name)
            }
            fun recordSessionActiveFallback() {
                if (phoneRecordedThisRun) return
                val address = lastPagedAddress
                    ?: config.wirelessBluetoothDeviceAddress
                        ?.takeIf { BluetoothAdapter.checkBluetoothAddress(it) }
                    ?: return
                phoneRecordedThisRun = true
                runtime.debugLog("wireless phone recorded on session-active fallback address=$address")
                runtime.phoneConnected(address, null)
            }

            fun pollLateBluetoothBootstrap(deadlineNanos: Long, initialError: Throwable?) {
                var lateStream: BlockingDuplexByteStream? = null
                var lateChannel: Iap2Session? = null
                var lateBootstrapDone = false
                var lastLateAttemptNanos = System.nanoTime() - 60_000_000_000L
                var lateRetryBackoffMillis = 3500L
                var lastEnableAttemptNanos = System.nanoTime() - 60_000_000_000L
                var enableRetryCount = 0
                var lateAttemptedTarget = false
                while (!isNewSessionActive() && System.nanoTime() < deadlineNanos && !isStaleWirelessRun(generation)) {
                    val nowNanos = System.nanoTime()
                    if (!lateBootstrapDone && !hybridAdapter.isEnabled() &&
                        hybridAdapter.usbDongle?.isSupported() == true &&
                        enableRetryCount < 2 && (nowNanos - lastEnableAttemptNanos) / 1_000_000L >= 15_000L
                    ) {
                        // IKT54J: a session teardown can leave the USB dongle
                        // stack shut down, and every active reconnect attempt
                        // below gates on isEnabled() — a stack that never comes
                        // back turns this whole window into a passive wait and
                        // the iPhone is never paged. Retry enable() (bounded
                        // and throttled; USB permission, if missing, is
                        // requested by the dongle stack itself).
                        lastEnableAttemptNanos = nowNanos
                        enableRetryCount++
                        val enabled = runCatching { hybridAdapter.enable() }.getOrDefault(false)
                        runtime.debugLog("wireless late bootstrap: Bluetooth stack not enabled; enable() retry $enableRetryCount -> $enabled")
                    }
                    if (!lateBootstrapDone && hybridAdapter.isEnabled() && ((nowNanos - lastLateAttemptNanos) / 1_000_000L >= lateRetryBackoffMillis)) {
                        val connectedDev = runCatching { hybridAdapter.getConnectedDevice() }.getOrNull()
                        val targetDev = connectedDev ?: run {
                            // Issue #247: If no device is connected yet or connection dropped while iPhone was asleep,
                            // periodically retry connecting to target device (or a paired iPhone) to send Bluetooth paging
                            // packets that wake up iOS power-management Bluetooth background sleep state without requiring
                            // the user to manually toggle Bluetooth off and on on the phone.
                            if (device != null) {
                                com.shilapi.xcertplay.bluetooth.CarPlayBluetoothDevice(
                                    name = radio.deviceName(device) ?: "iPhone (${device.address})",
                                    address = device.address,
                                    isConnected = false,
                                )
                            } else {
                                val paired = runCatching { hybridAdapter.getPairedDevices() }.getOrDefault(emptyList())
                                paired.firstOrNull { it.name.contains("iPhone", ignoreCase = true) }
                                    ?: (if (paired.size == 1) paired.first() else null)
                                    // Vendor-stack head units (e.g. ANW-only) expose no paired
                                    // list and no framework adapter, so device selection
                                    // above cannot run; a manually entered iPhone address
                                    // is the only target. Same #157 rationale as the
                                    // enable gate: discovery is not needed when the
                                    // address is already known.
                                    ?: config.wirelessBluetoothDeviceAddress
                                        ?.takeIf { BluetoothAdapter.checkBluetoothAddress(it) }
                                        ?.let {
                                            com.shilapi.xcertplay.bluetooth.CarPlayBluetoothDevice(
                                                name = "iPhone",
                                                address = it,
                                                isConnected = false,
                                            )
                                        }
                            }
                        }
                        if (targetDev != null && BluetoothAdapter.checkBluetoothAddress(targetDev.address)) {
                            lastLateAttemptNanos = nowNanos
                            lateAttemptedTarget = true
                            runtime.debugLog("wireless incoming/paired Bluetooth device detected: ${targetDev.name} (${targetDev.address}); bootstrapping iAP2 over RFCOMM")
                            try {
                                runtime.onStatus(CarPlayStatus.ConnectingBluetooth)
                                stage = "Bluetooth RFCOMM connection (inbound/connected)"
                                lastPagedAddress = targetDev.address
                                val s = hybridAdapter.openRfcommStream(targetDev.address, IAP2_IPHONE_UUID)
                                recordPhoneConnectedOnce(targetDev.address, targetDev.name)
                                lateStream = s
                                try { Thread.sleep(150L) } catch (_: InterruptedException) { if (isStaleWirelessRun(generation)) break }
                                val ch = Iap2Session.openWireless(
                                    s,
                                    traceContext = "wireless-rfcomm-late",
                                    onTrace = runtime::debugLog,
                                    onArtwork = runtime::onArtworkTransfer,
                                )
                                synchronized(wirelessResourceLock) {
                                    if (isStaleWirelessRun(generation)) {
                                        ch.close()
                                        return
                                    }
                                    handoff.attachChannel(ch)
                                    lateChannel = ch
                                }
                                runtime.onStatus(CarPlayStatus.RunningWireless)
                                startedHotspot?.validateReady()
                                Iap2WirelessControlClient(
                                    session = ch,
                                    mfi = Iap2MfiAuthenticationClient(mfi),
                                ).run(
                                    identification = bootstrapIdentification,
                                    endpoint = endpoint,
                                    timeoutMillis = WIRELESS_BOOTSTRAP_TIMEOUT_MILLIS,
                                    keepAliveAfterDeadline = { handoff.keepBluetoothControlAlive(generation) },
                                    beforeStartSession = { startedHotspot?.validateReady() },
                                    onStartSessionSent = { watchdog.startSessionSent(it.sentAtNanos) },
                                    onPostTransportWiFiConfigurationSent = {
                                        handoff.configurationSent(generation)
                                    },
                                    onIncoming = runtime::onRouteFrame,
                                    onProgress = { message ->
                                        diagnostics.controlProgress(message)
                                        runtime.debugLog(message)
                                    },
                                )
                                lateBootstrapDone = true
                                lateRetryBackoffMillis = 3500L
                                runtime.debugLog("late Bluetooth bootstrap completed successfully for ${targetDev.address}")
                            } catch (e: Throwable) {
                                val msg = e.message.orEmpty()
                                val isBusyOrPageTimeout = msg.contains("busy", ignoreCase = true) ||
                                    msg.contains("status=0x4", ignoreCase = true)
                                lateRetryBackoffMillis = if (isBusyOrPageTimeout) 5000L else 3500L
                                // IKZXH8: record failure completion time rather than attempt start time.
                                // HCI_Create_Connection Page Timeout (status=0x4) takes ~5.12s, so
                                // timestamping before the call made the 3.5s backoff expire immediately
                                // and locked USB Bluetooth dongles (e.g. CM591) into continuous outbound
                                // paging with almost no Page Scan window for the iPhone to reconnect.
                                lastLateAttemptNanos = System.nanoTime()
                                runtime.debugLog("late Bluetooth bootstrap attempt failed (backoff=${lateRetryBackoffMillis}ms)", e)
                                runCatching { lateChannel?.close() }
                                lateChannel = null
                                runCatching { lateStream?.close() }
                                lateStream = null
                            }
                        }
                    }
                    try {
                        Thread.sleep(500L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
                if (!lateBootstrapDone && !lateAttemptedTarget && activeSession == null &&
                    !handoff.active && !isStaleWirelessRun(generation)
                ) {
                    // IKT54J: the window produced no attempt at all — record
                    // why (stack still down? no target?) so the next report
                    // can tell a passive wait apart from failed attempts.
                    runtime.debugLog(
                        "wireless late bootstrap window ended without an attempt: " +
                            "btEnabled=${hybridAdapter.isEnabled()} " +
                            "paired=${runCatching { hybridAdapter.getPairedDevices().size }.getOrDefault(-1)} " +
                            "initialError=${initialError?.message}",
                    )
                }
            }

            // IKUZ2R: the gate is "there is an address to page", not "there
            // is a framework device". Units without a system Bluetooth
            // adapter reach this loop through the known phones or the
            // manually entered address; units with one behave as before.
            if (bootstrapTargets.isNotEmpty()) {
                runtime.onStatus(CarPlayStatus.ConnectingBluetooth)
                stage = "Bluetooth RFCOMM connection"
                runtime.debugLog(
                    "wireless RFCOMM connecting address=${bootstrapTargets.first()} " +
                        "uuid=$IAP2_IPHONE_UUID",
                )
                if (device != null) {
                    radio.logBluetoothConnectionSnapshot(device, "before-connect")
                } else {
                    radio.logBluetoothConnectionSnapshot(bootstrapTargets.first(), "before-connect")
                }
                val bluetoothStarted = System.nanoTime()

                var stream: BlockingDuplexByteStream? = null
                var channel: Iap2Session? = null
                var controlResult: Iap2WirelessControlResult? = null
                var lastBootstrapError: Throwable? = null
                var attempt = 0
                val maxAttempts = 4

                val candidateAddresses = bootstrapTargets

                while (attempt < maxAttempts && !isStaleWirelessRun(generation)) {
                    attempt++
                    if (isNewSessionActive()) {
                        runtime.debugLog("AirPlay session active over Wi-Fi; continuing without Bluetooth bootstrap")
                        break
                    }
                    val targetAddr = candidateAddresses[(attempt - 1) % candidateAddresses.size]
                    // The framework device is only used for the snapshot and
                    // the display name; without a system adapter there is
                    // none, and the loop pages the address directly (IKUZ2R).
                    val targetDevice = if (adapter != null) {
                        runCatching { adapter.getRemoteDevice(targetAddr) }.getOrNull()
                    } else {
                        null
                    }
                    try {
                        runtime.onStatus(CarPlayStatus.ConnectingBluetooth)
                        stage = "Bluetooth RFCOMM connection"
                        runtime.wirelessChain(3, "RFCOMM connecting to iPhone (attempt $attempt/$maxAttempts)")
                        runtime.debugLog("wireless RFCOMM connecting (attempt $attempt/$maxAttempts) address=$targetAddr uuid=$IAP2_IPHONE_UUID")
                        if (targetDevice != null) {
                            radio.logBluetoothConnectionSnapshot(targetDevice, "before-connect-$attempt")
                        } else {
                            radio.logBluetoothConnectionSnapshot(targetAddr, "before-connect-$attempt")
                        }
                        lastPagedAddress = targetAddr
                        val currentStream = hybridAdapter.openRfcommStream(targetAddr, IAP2_IPHONE_UUID)
                        handoff.setStream(currentStream)
                        stream = currentStream
                        runtime.debugLog("wireless RFCOMM connected address=$targetAddr")
                        recordPhoneConnectedOnce(targetAddr, targetDevice?.let(radio::deviceName))

                        // Issue #218: GOC and serial-bridged Bluetooth modules on legacy head units
                        // (e.g. Allwinner Astar Y3 / KitKat) need a brief settling period after RFCOMM
                        // socket connect before transmitting data over the UART bridge; writing
                        // immediately causes buffer overflow, packet collision, or peer reset.
                        try {
                            Thread.sleep(150L)
                        } catch (_: InterruptedException) {
                            if (isStaleWirelessRun(generation)) break
                        }

                        val currentChannel = Iap2Session.openWireless(
                            currentStream,
                            traceContext = "wireless-rfcomm",
                            onTrace = runtime::debugLog,
                            onArtwork = runtime::onArtworkTransfer,
                        )
                        synchronized(wirelessResourceLock) {
                            if (isStaleWirelessRun(generation)) {
                                currentChannel.close()
                                return
                            }
                            handoff.attachChannel(currentChannel)
                            channel = currentChannel
                        }
                        runtime.wirelessChain(4, "iAP2 CSM channel opened over RFCOMM")
                        runtime.debugLog("wireless iAP2 CSM channel opened over RFCOMM")
                        if (isStaleWirelessRun(generation)) return

                        runtime.onStatus(CarPlayStatus.RunningWireless)
                        runtime.debugLog(
                            "wireless Bluetooth iAP2 bootstrap starting " +
                                "location=false vehicleStatus=false",
                        )
                        startedHotspot?.validateReady()
                        val result = Iap2WirelessControlClient(
                            session = currentChannel,
                            mfi = Iap2MfiAuthenticationClient(mfi),
                        ).run(
                            identification = bootstrapIdentification,
                            endpoint = endpoint,
                            timeoutMillis = WIRELESS_BOOTSTRAP_TIMEOUT_MILLIS,
                            keepAliveAfterDeadline = { handoff.keepBluetoothControlAlive(generation) },
                            beforeStartSession = { startedHotspot?.validateReady() },
                            onStartSessionSent = { watchdog.startSessionSent(it.sentAtNanos) },
                            onPostTransportWiFiConfigurationSent = {
                                handoff.configurationSent(generation)
                            },
                            onIncoming = runtime::onRouteFrame,
                            onProgress = { message ->
                                diagnostics.controlProgress(message)
                                runtime.debugLog(message)
                            },
                        )
                        controlResult = result
                        break
                    } catch (e: Throwable) {
                        lastBootstrapError = e
                        // Issue #293: the A14 log carried only "Could not connect RFCOMM" —
                        // the wrapped socket cause (refused/timeout/permission) was dropped
                        // by the message-only overload. Pass the throwable so the report
                        // keeps the cause chain.
                        runtime.debugLog("wireless Bluetooth bootstrap attempt $attempt failed", e)
                        runCatching { channel?.close() }
                        channel = null
                        runCatching { stream?.close() }
                        stream = null
                        handoff.setStream(null)
                        if (isNewSessionActive() || isStaleWirelessRun(generation)) {
                            break
                        }
                        if (attempt < maxAttempts) {
                            val isBusy = lastBootstrapError?.message?.contains("busy", ignoreCase = true) == true
                            val delay = if (isBusy) 3000L else 1500L
                            try {
                                Thread.sleep(delay)
                            } catch (_: InterruptedException) {
                                break
                            }
                        }
                    }
                }

                if (isStaleWirelessRun(generation)) {
                    closeWirelessStack(generation = generation)
                    return
                }

                if (controlResult != null) {
                    val result = controlResult
                    when (result.terminal) {
                        Iap2WirelessControlTerminal.CHANNEL_CLOSED -> {
                            runtime.debugLog(
                                "wireless RFCOMM EOF: iap2State=${result.stage} " +
                                    "wirelessCarPlayAvailable=${result.wirelessCarPlayAvailableSeen} " +
                                    "transportIdentifier=${result.transportNotificationSeen} " +
                                    "carPlayStartSessions=${result.carPlayStartSessionsSent} " +
                                    "postTransportConfigs=${result.postTransportWiFiConfigurationsSent} " +
                                    "handoffRequested=${handoff.requested} " +
                                    "tunnelReady=${handoff.ready} " +
                                    "wirelessActive=${handoff.active}",
                            )
                            if (!handoff.active) {
                                val handoffInProgress = isWirelessHandoffInProgress(
                                    handoffRequested = handoff.requested,
                                    tunnelActive = wirelessTunnelChannel != null,
                                    sessionActive = activeSession != null,
                                    startSessionSent = result.carPlayStartSessionsSent > 0,
                                )
                                if (!handoffInProgress) {
                                    throw IOException(
                                        "Wireless CarPlay control channel closed before tunnel iAP2 ready",
                                    )
                                }
                                if (result.carPlayStartSessionsSent > 0 && !handoff.requested) {
                                    handoff.armWirelessHandoffWatchdog(generation)
                                }
                                runtime.debugLog(
                                    "wireless Bluetooth bootstrap closed during handoff; " +
                                        "keeping the Wi-Fi AirPlay tunnel alive",
                                )
                            }
                        }
                        Iap2WirelessControlTerminal.TIMED_OUT ->
                            if (!handoff.active) {
                                throw IOException("Wireless iAP2 bootstrap timeout after ${WIRELESS_BOOTSTRAP_TIMEOUT_MILLIS}ms " +
                                    "stage=${result.stage} startSessions=${result.carPlayStartSessionsSent} " +
                                    "wifiConfigs=${result.wifiConfigurationsSent} " +
                                    "transportNotified=${result.transportNotificationSeen}; " +
                                    "check iPhone Bluetooth pairing, Wi-Fi and diagnostic log")
                            }
                    }
                } else {
                    runtime.debugLog("wireless Bluetooth bootstrap failed or unavailable (${lastBootstrapError?.message}); falling back to Wi-Fi discovery")
                    pollLateBluetoothBootstrap(System.nanoTime() + WIRELESS_LATE_BOOTSTRAP_WAIT_MILLIS * 1_000_000L, lastBootstrapError)
                    if (isStaleWirelessRun(generation)) {
                        closeWirelessStack(generation = generation)
                        return
                    }
                    if (isNewSessionActive()) {
                        runtime.debugLog("AirPlay session active over Wi-Fi without Bluetooth bootstrap")
                        recordSessionActiveFallback()
                        runtime.onStatus(CarPlayStatus.WirelessActive)
                        return
                    }
                    throw (lastBootstrapError ?: IOException(
                        "Timed out at the Bluetooth iAP2 stage: the iPhone did not complete " +
                            "Bluetooth authentication (the Wi-Fi hotspot itself was up); " +
                            "check the iPhone Bluetooth pairing and the diagnostic log",
                    ))
                }
            } else {
                runtime.debugLog("wireless Bluetooth bootstrap unavailable; waiting for AirPlay connection over Wi-Fi")
                pollLateBluetoothBootstrap(System.nanoTime() + WIRELESS_LATE_BOOTSTRAP_WAIT_MILLIS * 1_000_000L, null)
                if (isStaleWirelessRun(generation)) {
                    closeWirelessStack(generation = generation)
                    return
                }
                if (isNewSessionActive()) {
                    runtime.debugLog("AirPlay session active over Wi-Fi without Bluetooth bootstrap")
                    recordSessionActiveFallback()
                    runtime.onStatus(CarPlayStatus.WirelessActive)
                    return
                }
                // IKT54J: name the stage that actually timed out. The hotspot
                // was up for this whole wait; what never arrived was the iPhone
                // at the Bluetooth/discovery stage, and the old "Wi-Fi hotspot"
                // wording sent troubleshooting in the wrong direction.
                throw IOException(
                    "Timed out waiting for the iPhone at the Bluetooth stage: no Bluetooth " +
                        "bootstrap completed and no AirPlay session arrived (the Wi-Fi hotspot " +
                        "was up the whole time); check that iPhone Bluetooth is on and the " +
                        "pairing with this head unit still exists",
                )
            }
        } catch (error: Throwable) {
            if (isStaleWirelessRun(generation)) {
                return
            }
            if (handoff.active && error !is Error) {
                runtime.debugLog("wireless RFCOMM control ended after tunnel handoff: ${error.message}")
            } else {
                runtime.debugLog("wireless bring-up failed", error)
                if (error is Error) throw error
                runtime.fail(error, generation)
                closeWirelessStack(generation = generation)
            }
        }
    }

    private fun startWirelessTunnelControl(stream: BlockingDuplexByteStream): Boolean {
        if (closed || config.transport != CarPlayTransport.WIRELESS) return false
        val identification = wirelessRuntimeIdentification ?: return false
        val endpoint = wirelessAirPlayEndpoint ?: return false
        val mfi = runtime.mfiSession?.client ?: return false
        runtime.debugLog("wireless type-130 tunnel data stream accepted")
        val channel = try {
            Iap2Session.openTunnel(
                stream,
                traceContext = "wireless-tunnel",
                onTrace = runtime::debugLog,
                onArtwork = runtime::onArtworkTransfer,
            )
        } catch (error: Throwable) {
            runtime.debugLog("Could not open the tunneled iAP2 link", error)
            return false
        }
        wirelessTunnelChannel = channel
        runtime.wirelessChain(8, "iAP2 tunnel opened (iPhone on hotspot WiFi)")
        val generation = wirelessGeneration.get()
        runtime.debugLog(
            "wireless iAP2 runtime tunnel control starting " +
                "location=${identification.locationInformationEnabled} " +
                "vehicleStatus=${identification.vehicleStatusEnabled}",
        )
        return try {
            tunnelExecutor.execute {
                try {
                    val result = Iap2WirelessControlClient(
                        session = channel,
                        mfi = Iap2MfiAuthenticationClient(mfi),
                    ).run(
                        identification = identification,
                        endpoint = endpoint,
                        timeoutMillis = Iap2WirelessControlClient.NO_TIMEOUT_MILLIS,
                        locationProvider = runtime.locationProvider,
                        vehicleStatusProvider = runtime.vehicleStatusProvider,
                        onReady = {
                            handoff.onWirelessTunnelReady(generation)
                        },
                        onIncoming = runtime::onRouteFrame,
                        onProgress = { message -> runtime.debugLog("iAP tunnel $message") },
                    )
                    if (closed || generation != wirelessGeneration.get()) return@execute
                    when (result.terminal) {
                        Iap2WirelessControlTerminal.TIMED_OUT ->
                            runtime.onStatus(CarPlayStatus.ControlEnded)
                        Iap2WirelessControlTerminal.CHANNEL_CLOSED ->
                            runtime.onStatus(CarPlayStatus.Failed("Wireless iAP2 tunnel closed"))
                    }
                } catch (error: Throwable) {
                    if (!closed && generation == wirelessGeneration.get()) {
                        runtime.debugLog("tunneled iAP2 control failed", error)
                        runtime.onStatus(
                            CarPlayStatus.Failed(
                                error.message ?: error.javaClass.simpleName,
                            ),
                        )
                    }
                } finally {
                    if (wirelessTunnelChannel === channel) wirelessTunnelChannel = null
                }
            }
            true
        } catch (error: Throwable) {
            if (wirelessTunnelChannel === channel) wirelessTunnelChannel = null
            runtime.teardown.closeBestEffort("tunneled iAP2 link") { channel.close() }
            runtime.debugLog("iAP2 tunnel executor rejected the link", error)
            false
        }
    }

    private fun wirelessSessionListener(generation: Int, watchdog: FirstTcpWatchdog): AirPlaySessionListener =
        object : AirPlaySessionListener by sessionListener {
            private var reportedFrameSession: AirPlaySession? = null

            override fun onTcpAccepted(event: AirPlayTcpAccepted) {
                if (isStaleWirelessRun(generation)) return
                if (watchdog.accepted(event)) {
                    wirelessDiagnostics?.connectionAccepted()
                    handoff.tcpAccepted(generation)
                }
            }

            override fun onControlRequestStarted(method: String, path: String, cseq: String) {
                if (isStaleWirelessRun(generation)) return
                handoff.controlRequestStarted(method, path, cseq)
            }

            override fun onControlRequestCompleted(method: String, path: String, cseq: String, elapsedMillis: Long) {
                if (isStaleWirelessRun(generation)) return
                handoff.controlRequestCompleted(method, path, cseq, elapsedMillis)
            }

            override fun onTransportError(message: String) {
                if (isStaleWirelessRun(generation)) return
                watchdog.terminate()
                sessionListener.onTransportError(message)
            }

            override fun onSessionActive(session: AirPlaySession) {
                if (isStaleWirelessRun(generation)) return
                if (!watchdog.sessionEstablished()) return
                runtime.debugLog("AirPlay session active; Bluetooth bootstrap retained until tunnel handoff")
                wirelessDiagnostics?.let {
                    it.sessionActive()
                    it.close()
                }
                wirelessConnectionProof.activate(generation, session)
                // Keep wirelessActiveReported false until handoff.maybeCompleteWirelessHandoff() closes
                // the Bluetooth bootstrap after the tunneled iAP2 channel is ready.
                sessionListener.onSessionActive(session)
            }

            override fun onSessionEnded(session: AirPlaySession) {
                if (isStaleWirelessRun(generation)) return
                val endedActive = activeSession === session
                runtime.debugLog("AirPlay session ended activeSessionPresent=${activeSession != null}")
                if (activeSession == null) {
                    session.lastCloseSummary?.let { runtime.uiListener?.onPreActiveControlClosed(it) }
                    watchdog.onTcpClosedBeforeEstablished()
                }
                wirelessConnectionProof.end(generation, session)
                try {
                    sessionListener.onSessionEnded(session)
                } finally {
                    if (endedActive) handoff.restoreHandoffBluetooth(generation)
                }
            }

            override fun onVideoFrameRendered(session: AirPlaySession) {
                if (isStaleWirelessRun(generation) || activeSession !== session) return
                if (!watchdog.sessionEstablished()) return
                wirelessConnectionProof.rendered(generation, session)
                val firstFrame = synchronized(this) {
                    if (reportedFrameSession === session) false else {
                        reportedFrameSession = session
                        true
                    }
                }
                if (firstFrame) runtime.uiListener?.onVideoFrameRendered(session)
            }

            override fun onDebugLog(message: String) {
                if (isStaleWirelessRun(generation)) return
                sessionListener.onDebugLog(message)
            }

            // Passed on explicitly: without these the car's video player never opened over Wi-Fi.
            override fun onRemoteControlMessage(session: AirPlaySession, streamId: Long, message: Map<String, Any?>) =
                sessionListener.onRemoteControlMessage(session, streamId, message)

            override fun onVideoPlaybackUiRequested(session: AirPlaySession) =
                sessionListener.onVideoPlaybackUiRequested(session)
        }

    private fun startWirelessHotspot(generation: Int): WirelessHotspotInfo {
        // Use realSdkInt(): T3 fakes SDK_INT=27, so the raw value would
        // disagree with the realSdkInt() check below (P1-5).
        if (config.wirelessHotspotMode == WirelessHotspotMode.WIFI_P2P && !isRealSdkAtLeast(28)) {
            return startLegacyWifiDirectWithFallback(generation)
        }
        // Within the first minutes after a cold boot the car hotspot may simply
        // not exist yet (the vendor service brings it up well after apps start),
        // so both the auto-enable step and the readiness observation below get
        // the longer boot budget instead of failing attempts against a hotspot
        // that is still starting. Manual connects later in the session keep the
        // regular budget.
        val bootGrace = SystemClock.elapsedRealtime() < WirelessStartupPolicy.BOOT_GRACE_MILLIS
        val readyMillis = if (bootGrace) {
            WirelessStartupPolicy.BOOT_HOTSPOT_READY_MILLIS
        } else {
            WirelessStartupPolicy.HOTSPOT_READY_MILLIS
        }
        if (bootGrace) {
            runtime.debugLog("generation=$generation hotspot readiness on boot budget ${readyMillis}ms")
        }
        val readyDeadline = System.nanoTime() + readyMillis * 1_000_000
        val hotspotMode = config.wirelessHotspotMode
        if (com.shilapi.xcertplay.network.CarHotspotSettings.shouldEnable(
                appContext, config.transport == CarPlayTransport.WIRELESS, hotspotMode,
            )
        ) {
            val result = com.shilapi.xcertplay.network.CarHotspotTethering.enable(
                appContext,
                isCancelled = { isStaleWirelessRun(generation) ||
                    !com.shilapi.xcertplay.network.CarHotspotSettings.enabled(appContext) },
                timeoutMillis = ((readyDeadline - System.nanoTime()) / 1_000_000).coerceAtLeast(1),
                log = { runtime.debugLog("generation=$generation atNs=${System.nanoTime()} $it; awaiting hotspot interface") },
            )
            // Issue #271: in manual mode the driver runs the hotspot themselves, so a
            // failed auto-enable must not hard-block the attempt — some vendor ROMs
            // run the AP outside the framework and report it off while phones are
            // connected to it. The manual manager is the readiness authority there:
            // it samples the interfaces itself and times out precisely if the AP is
            // genuinely absent.
            val knownOff = com.shilapi.xcertplay.network.CarHotspotStatus.isEnabled(appContext) == false
            val blockedByConfig = knownOff && (
                result == com.shilapi.xcertplay.network.CarHotspotTethering.Result.UNSUPPORTED ||
                result == com.shilapi.xcertplay.network.CarHotspotTethering.Result.PERMISSION_REQUIRED
            )
            val manualFallback = hotspotMode == WirelessHotspotMode.MANUAL &&
                result != com.shilapi.xcertplay.network.CarHotspotTethering.Result.READY &&
                result != com.shilapi.xcertplay.network.CarHotspotTethering.Result.CANCELLED &&
                !blockedByConfig
            if (manualFallback) {
                runtime.debugLog("car hotspot auto-enable ended with $result; continuing with the manual hotspot manager (issue #271)")
            }
            if (result != com.shilapi.xcertplay.network.CarHotspotTethering.Result.READY && !manualFallback) {
                throw WirelessStartupException(
                    if (result == com.shilapi.xcertplay.network.CarHotspotTethering.Result.TIMED_OUT ||
                        result == com.shilapi.xcertplay.network.CarHotspotTethering.Result.FAILED)
                        WirelessStartupFailure.HOTSPOT_NOT_READY else WirelessStartupFailure.HOTSPOT_CONFIGURATION,
                    "${result.diagnostic}. Open the car hotspot settings and connect again.")
            }
        }
        if (realSdkInt() > 28 && hotspotMode == WirelessHotspotMode.MANUAL) {
            // Port of upstream #789: respect the driver's choice to trust the hotspot over Android's report.
            val state = com.shilapi.xcertplay.network.CarHotspotStatus.isEnabled(appContext)
            if (com.shilapi.xcertplay.network.CarHotspotSettings.reportedOff(appContext, state)) {
                throw WirelessStartupException(WirelessStartupFailure.HOTSPOT_CONFIGURATION,
                    "The car hotspot is off. Turn it on in the car settings and connect again.")
            }
            if (state == false) runtime.debugLog("car hotspot: Android reports it off; connecting anyway, as the driver chose")
        }
        val manager: WirelessHotspotManager = when (hotspotMode) {
            WirelessHotspotMode.WIFI_P2P -> {
                if (!isRealSdkAtLeast(28)) error("Wi-Fi Direct requires the legacy manager below Android 9")
                WifiP2pGroupManager(appContext, runtime::debugLog, preferredChannel = config.wifiP2pPreferredChannel)
            }
            WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> {
                if (!isRealSdkAtLeast(26)) error("Local hotspot requires Android 8; choose Wi-Fi Direct or Car hotspot")
                LocalOnlyHotspotManager(appContext, runtime::debugLog)
            }
            WirelessHotspotMode.EXISTING_WIFI -> ExistingWifiManager(
                appContext, config.existingWifiSsid, config.existingWifiPassphrase, runtime::debugLog,
                onNetworkChanged = { if (!isStaleWirelessRun(generation)) restartWireless() },
            )
            WirelessHotspotMode.MANUAL -> ManualHotspotManager(
                context = appContext,
                ssid = config.manualHotspotSsid
                    ?: throw WirelessStartupException(WirelessStartupFailure.HOTSPOT_CONFIGURATION, "Manual hotspot SSID is not configured"),
                passphrase = config.manualHotspotPassphrase.orEmpty(),
                band = config.manualHotspotBand,
                channel = config.manualHotspotChannel,
                security = config.manualHotspotSecurity,
                onDiagnostic = { runtime.debugLog("generation=$generation $it") },
                isCancelled = { isStaleWirelessRun(generation) },
            )
            WirelessHotspotMode.HOSTAPD -> HostapdHotspotManager(
                context = appContext,
                ssid = config.hostapdSsid
                    ?: throw WirelessStartupException(WirelessStartupFailure.HOTSPOT_CONFIGURATION, "Hostapd hotspot SSID is not configured"),
                passphrase = config.hostapdPassphrase.orEmpty(),
                channel = config.hostapdChannel,
                appleVendorIe = config.hostapdAppleVendorIe,
                skipRadioReload = config.skipHostapdRadioReload,
                onDiagnostic = { runtime.debugLog("generation=$generation $it") },
                isCancelled = { isStaleWirelessRun(generation) },
            )
        }
        synchronized(wirelessResourceLock) {
            if (isStaleWirelessRun(generation)) {
                manager.close()
                throw java.io.InterruptedIOException("Hotspot startup cancelled")
            }
            hotspot = manager
        }
        val timeoutMillis = if (hotspotMode == WirelessHotspotMode.WIFI_P2P) {
            WIFI_P2P_START_TIMEOUT_MILLIS
        } else if (hotspotMode == WirelessHotspotMode.HOSTAPD) {
            // The root backend sequences several root shell steps (stale
            // process cleanup, radio bring-up, hostapd + dnsmasq start, and a
            // Bluetooth stack reset); give it more room than the framework
            // backends before the outer retry policy takes over.
            HOSTAPD_START_TIMEOUT_MILLIS
        } else if (hotspotMode == WirelessHotspotMode.MANUAL) {
            // Issue #284: the observation budget used to be whatever remained of the
            // shared 15 s after the auto-enable step ate its share. On slow head
            // units (Changan CS75 Plus) enabling takes most of it, the interface is
            // then never observed stable in time, and the attempt fails even though
            // the hotspot came up seconds later — retries only succeed when the two
            // phases happen to interleave favourably (~90 s in the report). Give the
            // observation phase its own full readiness budget; the outer retry cap
            // still bounds the total. On the boot budget both phases get the longer
            // window (see bootGrace above).
            readyMillis
        } else {
            HOTSPOT_START_TIMEOUT_MILLIS
        }
        return try {
            manager.start(timeoutMillis)
        } catch (failure: Exception) {
            if (hotspot === manager) hotspot = null
            runtime.teardown.closeBestEffort(hotspotMode.name) { manager.close() }
            if (isStaleWirelessRun(generation)) throw failure
            throw IOException(
                "Could not establish ${hotspotMode.name} hotspot: " +
                    (failure.message ?: failure.javaClass.simpleName),
                failure,
            )
        }
    }

    private fun startLegacyWifiDirectWithFallback(generation: Int): WirelessHotspotInfo {
        var primary: WirelessHotspotManager? = null
        try {
            primary = LegacyWifiP2pGroupManager(appContext, runtime::debugLog)
            hotspot = primary
            runtime.debugLog("wireless legacy Wi-Fi Direct starting")
            return primary.start(LEGACY_WIFI_P2P_START_TIMEOUT_MILLIS)
        } catch (primaryFailure: Exception) {
            if (hotspot === primary) hotspot = null
            runtime.teardown.closeBestEffort("legacy-wifi-p2p") { primary?.close() }
            if (isStaleWirelessRun(generation)) throw primaryFailure
            if (!isRealSdkAtLeast(26)) {
                val causeMessage = primaryFailure.message ?: primaryFailure.javaClass.simpleName
                // Issue #331: keep an already-actionable unsupported message
                // (from checkPrerequisites) instead of overwriting it with
                // the car-hotspot hint, and never blame "Android 7" on a
                // device running another version.
                if (causeMessage.contains("is not supported on this head unit")) throw primaryFailure
                if (causeMessage.contains("code=1")) throw IOException(
                    "Wi-Fi Direct is not supported on this head unit (createGroup code=1); " +
                        "use Existing Wi-Fi / Same LAN or a wired connection instead: $causeMessage",
                    primaryFailure,
                )
                throw IOException(
                    "Wi-Fi Direct could not start on this device; use the car hotspot: $causeMessage", primaryFailure,
                )
            }
            runtime.debugLog(
                "legacy Wi-Fi Direct failed; falling back to LocalOnlyHotspot: " +
                    (primaryFailure.message ?: primaryFailure.javaClass.simpleName),
            )

            val fallback = LocalOnlyHotspotManager(appContext, runtime::debugLog)
            hotspot = fallback
            try {
                return fallback.start(HOTSPOT_START_TIMEOUT_MILLIS)
            } catch (fallbackFailure: Exception) {
                if (hotspot === fallback) hotspot = null
                runtime.teardown.closeBestEffort("legacy-local-hotspot-fallback") { fallback.close() }
                if (isStaleWirelessRun(generation)) throw fallbackFailure
                fallbackFailure.addSuppressed(primaryFailure)
                throw IOException(
                    "Wi-Fi Direct failed (${primaryFailure.message ?: primaryFailure.javaClass.simpleName}); " +
                        "local hotspot fallback also failed " +
                        "(${fallbackFailure.message ?: fallbackFailure.javaClass.simpleName})",
                    fallbackFailure,
                )
            }
        }
    }

    private fun isStaleWirelessRun(generation: Int): Boolean =
        closed || phase != Phase.WIRELESS || generation != wirelessGeneration.get() || wirelessFailureReported.get()

    // Kept across reconnects within this controller: resuming between attempts would start a scan.
    private fun pauseWifiScans(backend: WirelessHotspotBackend) = synchronized(runtime.controllerLock) {
        if (closed || !WifiScanPause.eligible(backend)) return@synchronized
        (wifiScanPause ?: WifiScanPause(appContext, runtime::debugLog).also { wifiScanPause = it }).pause()
    }

    private fun closeWirelessStack(service: CarPlayVpnService? = runtime.vpnService, generation: Int? = null) =
        synchronized(wirelessResourceLock) {
            if (generation != null && generation != wirelessGeneration.get()) return@synchronized
            // close() and restart invalidate the listener generation before closing the stack.
            handoff.restoreHandoffBluetooth()
            val owner = firstTcpWatchdog?.listener
            firstTcpWatchdog?.terminate()
            val diagnostics = wirelessDiagnostics
            wirelessDiagnostics = null
            diagnostics?.close()
            wirelessConnectionProof.clear()
            media.setIapTunnelHandler(null)
            val activeTunnel = wirelessTunnelChannel
            wirelessTunnelChannel = null
            if (activeTunnel != null) runtime.teardown.closeBestEffort("tunneled iAP2 link") { activeTunnel.close() }

            handoff.closeBluetoothBootstrapTransport()

            val activeBonjour = bonjour
            bonjour = null
            if (activeBonjour != null) runtime.teardown.closeBestEffort("Bonjour") { activeBonjour.close() }
            runtime.teardown.closeBestEffort("mdns sniff") { MdnsSniffer.stop() }

            val activeHotspot = hotspot
            hotspot = null
            if (activeHotspot != null) runtime.teardown.closeBestEffort("wireless hotspot") { activeHotspot.close() }
            clearEndpoint()
            wirelessPublishedAddress = null
            wirelessAlternateAddress = null
            wirelessAddressRecovery = null
            handoff.resetForStop()

            if (service != null && owner != null) runtime.teardown.closeBestEffort("AirPlay service") { service.detachWireless(owner) }
        }

    private fun hostAddressText(address: InetAddress): String {
        val text = address.hostAddress?.substringBefore('%')
        if (text.isNullOrBlank()) {
            throw IOException("LocalOnlyHotspot host address is unavailable")
        }
        return text
    }

    /** Issue #293 (upstream port): after a first-TCP timeout, advertise the other address family next time. */
    private fun flipWirelessAddressFamily(generation: Int) = synchronized(wirelessResourceLock) {
        if (isStaleWirelessRun(generation)) return@synchronized
        val published = wirelessPublishedAddress
        val next = published?.let { wirelessAddressRecovery?.nextFamily(it) }
        val from = published?.let {
            if (it is Inet6Address) HotspotAddressPolicy.FAMILY_IPV6 else HotspotAddressPolicy.FAMILY_IPV4
        }
        if (isStaleWirelessRun(generation)) return@synchronized
        if (next == null || from == null) {
            runtime.debugLog(
                "wireless address family flip skipped published=${from ?: "none"} " +
                    "alternate=${next != null}",
            )
            return@synchronized
        }
        appContext.getSharedPreferences(WIRELESS_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(HOTSPOT_FAMILY_PREFERENCE_KEY, next)
            .apply()
        runtime.debugLog("wireless address family flip published=$from next=$next")
    }

    private fun hotspotCandidates(info: WirelessHotspotInfo, fallbackToSnapshot: Boolean = true): List<InetAddress> {
        val name = info.interfaceName ?: return info.hostAddresses
        val scanned = try {
            NetworkInterface.getByName(name)?.inetAddresses?.toList().orEmpty()
        } catch (error: Exception) {
            runtime.debugLog("wireless interface scan failed iface=$name error=${error.javaClass.simpleName}")
            emptyList()
        }
        return if (scanned.isEmpty() && fallbackToSnapshot) info.hostAddresses else scanned
    }


    companion object {
        const val IAP2_IPHONE_UUID = "00000000-deca-fade-deca-deafdecacafe"
        private const val HOTSPOT_START_TIMEOUT_MILLIS = 60_000L
        private const val HOSTAPD_START_TIMEOUT_MILLIS = 90_000L
        private const val WIFI_P2P_START_TIMEOUT_MILLIS = 20_000L
        private const val LEGACY_WIFI_P2P_START_TIMEOUT_MILLIS = 25_000L
        private const val WIRELESS_BOOTSTRAP_TIMEOUT_MILLIS = 90_000L
        /** IKT54J: passive/late-bootstrap wait window per bring-up generation.
         * Was a literal 60_000 at both call sites; the host retry loop supplies
         * further attempts, so a shorter window surfaces the failing stage sooner. */
        private const val WIRELESS_LATE_BOOTSTRAP_WAIT_MILLIS = 30_000L
        /** 无线建连持续观察设备入网的时长（port 自 ding2548-ui/DiPlay@main）。 */
        private const val WIRELESS_CLIENT_WATCH_MILLIS = 120_000L
        private const val WIRELESS_CLIENT_WATCH_POLL_MILLIS = 2_000L
        private const val WIRELESS_PREFS = "diplay_wireless"
        private const val HOTSPOT_FAMILY_PREFERENCE_KEY = "hotspot_address_family"
        private const val ADAPTER_ADDRESS_PLACEHOLDER = "02:00:00:00:00:00"
    }
}
