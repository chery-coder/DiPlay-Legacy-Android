package com.shilapi.xcertplay.orchestration

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.SystemClock
import com.shilapi.xcertplay.airplay.AirPlayMediaActivity
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import com.shilapi.xcertplay.compat.realSdkInt
import com.shilapi.xcertplay.iap2.session.Iap2Session
import com.shilapi.xcertplay.mfi.Iap2MfiAuthenticationClient
import com.shilapi.xcertplay.network.CarPlayVpnService
import com.shilapi.xcertplay.orchestration.CarPlayController.Phase
import com.shilapi.xcertplay.transport.BlockingDuplexByteStream
import com.shilapi.xcertplay.transport.Iap2UsbMuxHost
import com.shilapi.xcertplay.transport.Iap2UsbSession
import com.shilapi.xcertplay.transport.Iap2WiredCarPlayEndpoint
import com.shilapi.xcertplay.transport.Iap2WiredControlClient
import com.shilapi.xcertplay.transport.Iap2WiredControlTerminal
import com.shilapi.xcertplay.transport.IphoneCarPlayConfiguration
import com.shilapi.xcertplay.transport.IphoneUsbException
import com.shilapi.xcertplay.transport.IphoneUsbHost
import com.shilapi.xcertplay.transport.IphoneUsbMatcher
import com.shilapi.xcertplay.transport.LockdownCarKitClient
import com.shilapi.xcertplay.transport.LockdownPairRecord
import com.shilapi.xcertplay.transport.LockdownPairingClient
import com.shilapi.xcertplay.transport.NcmFunctionDiscovery
import com.shilapi.xcertplay.transport.NcmUsbBridge
import java.io.Closeable
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

// CH341 and iPhone permission requests share the same polling cadence and timeout.
internal const val PERMISSION_POLL_INTERVAL_MILLIS = 500L
internal const val PERMISSION_POLL_TIMEOUT_MILLIS = 120_000L

/** One controller's iPhone USB lifecycle from initial discovery to the detached-resource barrier. */
internal class WiredCarPlayConnection(
    private val runtime: CarPlayController.TransportHost,
    private val loadPairRecord: () -> LockdownPairRecord?,
    private val savePairRecord: (LockdownPairRecord) -> Unit,
    private val clearPairRecord: () -> Unit,
) {
    private val appContext = runtime.appContext
    private val config = runtime.config
    private val airPlayConfig = runtime.airPlayConfig
    private val executor = runtime.executor
    private val mainHandler = runtime.mainHandler
    private val startupTimer = runtime.startupTimer
    private val sessionListener = runtime.sessionListener
    private val permissionGrant = runtime.permissionGrant
    private val availabilityPollGeneration = runtime.availabilityPollGeneration
    private val closed get() = runtime.closed
    private var phase: Phase
        get() = runtime.phase
        set(value) { runtime.phase = value }
    private var permissionPollGeneration: Int
        get() = runtime.permissionPollGeneration
        set(value) { runtime.permissionPollGeneration = value }
    private val vpnService get() = runtime.vpnService
    private val activeSession get() = runtime.activeSession

    private val iphoneHost by lazy {
        IphoneUsbHost(
            appContext,
            runtime.requireUsbManager(),
            if (config.iphoneDevices.isNotEmpty()) {
                IphoneUsbMatcher(config.iphoneDevices)
            } else {
                IphoneUsbMatcher.appleVendor()
            },
            onDiagnostic = runtime::connectionDiagnostic,
        )
    }
    private val hostId = UUID.randomUUID().toString().uppercase(Locale.US)
    private val systemBuid = UUID.randomUUID().toString().uppercase(Locale.US)
    // Issue #305: deviceId of the iPhone whose USB permission request is
    // currently outstanding (0 = none); see doRequestIphonePermission.
    @Volatile private var iphonePermissionRequestDeviceId: Int = 0
    /** IKTCRS: when the outstanding permission request was issued, so the
     * grant can log the exposure window (an OEM service can claim the device
     * while the user is still reading the dialog). */
    @Volatile private var iphonePermissionRequestedAtMillis: Long = 0L
    private var reenumerationAttempts = 0
    private var lastNoIphoneDevicesLogNanos = 0L
    @Volatile var wiredAborted = false
        private set
    private val wiredResourceLock = Any()
    private val wiredTeardownPending = AtomicBoolean(false)
    private val wiredGeneration = AtomicInteger(0)
    @Volatile private var wiredUsbSession: Iap2UsbSession? = null
    @Volatile private var wiredNcm: NcmUsbBridge? = null
    /** Issue #266 direct mode: the sysfs identity of the phone a direct session runs on. */
    private val directAttemptRunning = AtomicBoolean(false)
    /** Issue #266: pacing for direct bring-up attempts; reset on a real detach. */
    @Volatile private var lastDirectAttemptStartNanos = 0L
    @Volatile private var directDevice: com.shilapi.xcertplay.transport.SysfsUsbDevice? = null
    @Volatile private var mux: Iap2UsbMuxHost? = null
    @Volatile private var csm: Iap2Session? = null
    /**
     * Issue #95: set when a wired AirPlay session becomes active, cleared when the wired
     * control loop sends StartSession. Lets the wired live loop fail fast when the iPhone
     * never opens the AirPlay TCP connection.
     */
    private val wiredTcpArrived = AtomicBoolean(false)
    private var permissionCloseable: Closeable? = null
    private var attachCloseable: Closeable? = null
    private var detachCloseable: Closeable? = null

    fun registerReceivers() {
        permissionCloseable = iphoneHost.registerPermissionReceiver(::onIphonePermission)
        attachCloseable = iphoneHost.registerAttachReceiver(::onIphoneAttached)
        detachCloseable = iphoneHost.registerDetachReceiver(::onIphoneDetached)
    }

    fun closeReceivers() {
        listOfNotNull(permissionCloseable, attachCloseable, detachCloseable).forEach {
            try {
                it.close()
            } catch (_: Exception) {
                // Receiver is already unregistered.
            }
        }
        permissionCloseable = null
        attachCloseable = null
        detachCloseable = null
    }

    fun sessionActive() {
        wiredTcpArrived.set(true)
        // The head unit can kill this process before the next reconnect (issue #269).
        persistWiredSessionCompleted(true)
    }

    /** Snapshot NCM before unbinding the VPN; detach only the retiring device's bridge. */
    fun finalCleanup(service: CarPlayVpnService?): () -> Unit {
        val retiringNcm = wiredNcm
        return {
            if (config.transport == CarPlayTransport.WIRED) {
                runtime.teardown.closeBestEffort("CSM") { csm?.close() }
                csm = null
            }
            runtime.teardown.closeBestEffort("USBMUX") { mux?.close() }
            mux = null
            if (config.transport == CarPlayTransport.WIRED && retiringNcm != null) {
                runtime.teardown.closeBestEffort("VPN/NCM") { service?.detachWired(retiringNcm) }
            }
        }
    }

    fun startIphone() {
        runtime.newAttempt()
        availabilityPollGeneration.incrementAndGet()
        phase = Phase.IPHONE
        reenumerationAttempts = 0
        runtime.onStatus(CarPlayStatus.DiscoveringIphone)
        checkIphoneAvailability()
    }

    private fun checkIphoneAvailability() {
        if (closed || phase != Phase.IPHONE) return
        if (wiredTeardownPending.get()) return // teardown completion resumes discovery
        val device = iphoneHost.discover().firstOrNull()
        if (device == null) {
            runtime.onStatus(CarPlayStatus.WaitingForIphone)
            logVisibleUsbDevicesThrottled()
            if (config.directUsbfsMode) {
                tryStartDirectAttempt()
            }
            runtime.scheduleAvailabilityPoll(Phase.IPHONE, ::checkIphoneAvailability)
        } else {
            runtime.debugLog(
                "wired iPhone discovered vid=0x${device.vendorId.toString(16)} " +
                    "pid=0x${device.productId.toString(16)}",
            )
            availabilityPollGeneration.incrementAndGet()
            requestIphonePermission(device)
        }
    }

    /**
     * Issue #266 direct mode: the framework discovery found nothing (on the target
     * ROMs it never will), so try the sysfs/usbfs path. Bring-up is blocking (descriptor
     * reads, a possible 30s re-enumeration wait), so it runs on the executor and posts
     * its outcome back here, mirroring openIap2UsbSessionAsync's callback shape.
     */
    private fun tryStartDirectAttempt() {
        if (closed || wiredTeardownPending.get()) return
        // Issue #266 field report: hammering bring-up attempts on every poll (~2 s)
        // makes the iPhone re-enumerate on every cycle — the node number climbs, the
        // kernel configuration falls back and node permissions reset, so the attempts
        // lock themselves out permanently. Pace direct attempts; a detach (a genuine
        // replug) resets the clock.
        val now = System.nanoTime()
        if (now - lastDirectAttemptStartNanos < DIRECT_ATTEMPT_MIN_INTERVAL_NANOS) return
        if (!directAttemptRunning.compareAndSet(false, true)) return
        lastDirectAttemptStartNanos = now
        val generation = availabilityPollGeneration.get()
        executor.execute {
            var posted = false
            try {
                val candidate = runCatching {
                    com.shilapi.xcertplay.transport.SysfsUsbEnumerator()
                        .findMatching(com.shilapi.xcertplay.transport.IphoneUsbMatcher.appleVendor())
                        .firstOrNull()
                }.getOrNull()
                if (candidate == null) {
                    runtime.debugLog("direct usbfs: sysfs scan found no iPhone; will retry on the next poll")
                    return@execute
                }
                runtime.debugLog("direct usbfs: sysfs found iPhone at ${candidate.usbfsPath}; starting direct bring-up")
                val host = com.shilapi.xcertplay.transport.DirectUsbHost(onDiagnostic = runtime::connectionDiagnostic)
                when (val result = host.openSession(candidate)) {
                    is com.shilapi.xcertplay.transport.DirectUsbHost.Result.Connected -> {
                        posted = true
                        mainHandler.post {
                            directAttemptRunning.set(false)
                            onDirectSessionConnected(result.session, result.device, generation)
                        }
                    }
                    is com.shilapi.xcertplay.transport.DirectUsbHost.Result.Failed -> {
                        posted = true
                        mainHandler.post {
                            directAttemptRunning.set(false)
                            if (!closed && !wiredTeardownPending.get() &&
                                generation == availabilityPollGeneration.get() && phase == Phase.IPHONE
                            ) {
                                runtime.fail(result.error)
                            }
                        }
                    }
                }
            } catch (error: Throwable) {
                posted = true
                mainHandler.post {
                    directAttemptRunning.set(false)
                    if (!closed && !wiredTeardownPending.get() && generation == availabilityPollGeneration.get() &&
                        phase == Phase.IPHONE
                    ) runtime.fail(error)
                }
            } finally {
                if (!posted) directAttemptRunning.set(false)
            }
        }
    }

    /** Integrates a direct-mode session into the wired state machine, then runs the stack. */
    private fun onDirectSessionConnected(
        session: Iap2UsbSession,
        device: com.shilapi.xcertplay.transport.SysfsUsbDevice,
        generation: Int,
    ) {
        if (closed || wiredTeardownPending.get() ||
            generation != availabilityPollGeneration.get() || phase != Phase.IPHONE
        ) {
            closeStaleDirectSession(session)
            return
        }
        val gen = startWiredDataPaths()
        directDevice = device
        runtime.onStatus(CarPlayStatus.OpeningDataPaths)
        // The control loop may live for the entire drive. Arm detach first, and leave
        // the main looper free to deliver the VPN service binder as well as UI events.
        startDirectDetachWatch(gen)
        try {
            executor.execute {
                openWiredStack(device.vendorId, session, gen, "direct usbfs")
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            closeStaleDirectSession(session)
        }
    }

    private fun closeStaleDirectSession(session: Iap2UsbSession) {
        session.markAborted()
        // An abandoned usbfs descriptor can still block in a vendor close().
        Thread({ runCatching { session.close() } }, "direct-usbfs-close").apply { isDaemon = true }.start()
    }

    /**
     * Direct mode has no USB detach broadcast to rely on (the USB service that would
     * send it is the broken component), so poll sysfs while a direct session is live
     * and tear down through the normal path when the phone vanishes.
     */
    private fun startDirectDetachWatch(generation: Int) {
        val device = directDevice ?: return
        val poll = object : Runnable {
            override fun run() {
                if (!wiredCurrent(generation)) return
                val enumerator = com.shilapi.xcertplay.transport.SysfsUsbEnumerator()
                val stillThere = runCatching {
                    enumerator.enumerate().any {
                        it.busNumber == device.busNumber && it.deviceNumber == device.deviceNumber
                    }
                }.getOrDefault(true) // a sysfs read error must not flap the session
                if (!stillThere) {
                    mainHandler.post {
                        if (!wiredCurrent(generation)) return@post
                        runtime.debugLog("direct usbfs: iPhone vanished from sysfs; tearing down the direct session")
                        lastDirectAttemptStartNanos = 0L
                        beginWiredTeardown()
                    }
                } else if (wiredCurrent(generation)) {
                    schedule()
                }
            }

            // Independent of the control executor, and never read sysfs on the UI thread.
            fun schedule() {
                try {
                    startupTimer.schedule(this, DIRECT_DETACH_POLL_MILLIS, TimeUnit.MILLISECONDS)
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    // The controller closed between the generation check and scheduling.
                }
            }
        }
        poll.schedule()
    }

    private fun requestIphonePermission(device: UsbDevice) {
        mainHandler.post { doRequestIphonePermission(device) }
    }

    private fun doRequestIphonePermission(device: UsbDevice) {
        if (closed || wiredTeardownPending.get()) return
        // Issue #305: several discovery/attach paths can ask for the same
        // device within milliseconds (the reporter's log shows two requests
        // 12 ms apart). Every extra system request replaces the previous
        // one's dialog bookkeeping on these firmwares, and a detach racing
        // the swap is then recorded as a denial. One outstanding request
        // per device is enough — its result broadcast and poller are
        // already running.
        if (iphonePermissionRequestDeviceId == device.deviceId &&
            !runCatching { runtime.requireUsbManager().hasPermission(device) }.getOrDefault(false)) {
            runtime.debugLog("wired iPhone USB permission request already in flight for device ${device.deviceId}; not re-requesting")
            return
        }
        try {
            when (val request = iphoneHost.requestPermission(device)) {
                is IphoneUsbHost.PermissionRequest.AlreadyGranted -> {
                    runtime.debugLog("wired iPhone USB permission already granted")
                    iphonePermissionRequestDeviceId = 0
                    permissionGrant.set(false)
                    onIphonePermission(IphoneUsbHost.PermissionResult.Granted(request.device))
                }
                is IphoneUsbHost.PermissionRequest.Requested -> {
                    runtime.debugLog("wired iPhone USB permission requested")
                    iphonePermissionRequestDeviceId = device.deviceId
                    iphonePermissionRequestedAtMillis = System.currentTimeMillis()
                    permissionGrant.set(false)
                    runtime.onStatus(CarPlayStatus.RequestingIphonePermission)
                    pollIphonePermission(device)
                }
            }
        } catch (error: Throwable) {
            runtime.fail(error)
        }
    }

    private fun onIphonePermission(result: IphoneUsbHost.PermissionResult) {
        // Issue #305: whichever way the request resolved, it is no longer
        // outstanding, so a later attach may ask again.
        iphonePermissionRequestDeviceId = 0
        if (closed || wiredTeardownPending.get()) return
        try {
            when (result) {
                is IphoneUsbHost.PermissionResult.Granted -> {
                    // The system broadcast and the polling fallback can both observe the grant.
                    if (!permissionGrant.compareAndSet(false, true)) return
                    runtime.wiredChain(2, "USB permission granted")
                    val requestedAt = iphonePermissionRequestedAtMillis
                    if (requestedAt > 0L) {
                        iphonePermissionRequestedAtMillis = 0L
                        runtime.debugLog("wired iPhone USB permission granted after ${System.currentTimeMillis() - requestedAt}ms")
                    } else {
                        runtime.debugLog("wired iPhone USB permission granted")
                    }
                    permissionPollGeneration++
                    when (phase) {
                        Phase.REENUMERATION, Phase.IPHONE -> {
                            if (!isRealSdkAtLeast(21)) {
                                val attempts = reenumerationAttempts
                                val permissionGeneration = permissionPollGeneration
                                mainHandler.postDelayed({
                                    if (closed || reenumerationAttempts != attempts ||
                                        permissionPollGeneration != permissionGeneration ||
                                        (phase != Phase.REENUMERATION && phase != Phase.IPHONE)) return@postDelayed
                                    iphoneHost.inspectCarPlayConfigurationAsync(result.device, executor) { configuration ->
                                        mainHandler.post {
                                            try {
                                                if (!closed && reenumerationAttempts == attempts &&
                                                    permissionPollGeneration == permissionGeneration &&
                                                    (phase == Phase.REENUMERATION || phase == Phase.IPHONE)) {
                                                    useIphoneConfiguration(result.device, configuration)
                                                }
                                            } catch (error: Throwable) {
                                                runtime.fail(error)
                                            }
                                        }
                                    }
                                }, 400L)
                                return
                            }
                            val configuration = runCatching { IphoneCarPlayConfiguration.find(result.device) }.getOrNull()
                            runtime.connectionDiagnostic(
                                "USB configuration ready=${configuration != null} " +
                                    "configurationId=${configuration?.id ?: "none"} " +
                                    "reenumerationAttempts=$reenumerationAttempts " +
                                    "action=${when {
                                        configuration != null -> "reuse-descriptors"
                                        reenumerationAttempts < MAXIMUM_REENUMERATION_ATTEMPTS -> "request-transition"
                                        else -> "reject-missing-configuration"
                                    }}",
                            )
                            if (configuration != null) {
                                if (shouldForceReenumerationBeforeReuse() &&
                                    reenumerationAttempts < MAXIMUM_REENUMERATION_ATTEMPTS
                                ) {
                                    forcedReenumerationForAttach = true
                                    runtime.connectionDiagnostic(
                                        "Previous wired session completed this run; forcing one vendor " +
                                            "re-enumeration before reusing configuration ${configuration.id} (issue #275)",
                                    )
                                    beginReenumeration(result.device)
                                } else {
                                    openDataPaths(result.device, configuration)
                                }
                            } else if (reenumerationAttempts < MAXIMUM_REENUMERATION_ATTEMPTS) {
                                beginReenumeration(result.device)
                            } else {
                                runtime.fail(
                                    IphoneUsbException.Protocol(
                                        "iPhone did not expose a complete CarPlay USB configuration",
                                    ),
                                )
                            }
                        }
                        else -> Unit
                    }
                }
                is IphoneUsbHost.PermissionResult.Denied -> {
                    if (phase != Phase.IPHONE && phase != Phase.REENUMERATION) {
                        runtime.connectionDiagnostic("Ignoring stale USB permission denial while phase=$phase")
                        return
                    }
                    val currentGranted = runCatching { runtime.requireUsbManager().hasPermission(result.device) }.getOrDefault(false) ||
                        runCatching { iphoneHost.discover().any { runtime.requireUsbManager().hasPermission(it) } }.getOrDefault(false)
                    if (currentGranted) {
                        runtime.connectionDiagnostic("Ignoring USB permission denial because UsbManager reports granted for matching iPhone")
                        return
                    }
                    if (permissionGrant.get()) {
                        runtime.connectionDiagnostic("Ignoring USB permission denial because permission was already granted")
                        return
                    }
                    permissionGrant.set(true)
                    runtime.onStatus(CarPlayStatus.Failed("iPhone USB permission was denied"))
                }
            }
        } catch (error: Throwable) {
            runtime.fail(error)
        }
    }

    /** Some Android builds grant the dialog without delivering the permission broadcast. */
    private fun pollIphonePermission(device: UsbDevice) {
        val generation = ++permissionPollGeneration
        val deadlineNanos = System.nanoTime() + PERMISSION_POLL_TIMEOUT_MILLIS * 1_000_000L
        val check = object : Runnable {
            override fun run() {
                try {
                    if (closed || generation != permissionPollGeneration) return
                    val hasPerm = runCatching { runtime.requireUsbManager().hasPermission(device) }.getOrDefault(false)
                    if (hasPerm) {
                        onIphonePermission(IphoneUsbHost.PermissionResult.Granted(device))
                        return
                    }
                    if (System.nanoTime() >= deadlineNanos) {
                        iphonePermissionRequestDeviceId = 0
                        if (permissionGrant.compareAndSet(false, true)) {
                            runtime.onStatus(
                                CarPlayStatus.Failed(
                                    "iPhone USB permission was not granted; tap Reconnect iPhone to retry",
                                ),
                            )
                        }
                        return
                    }
                    mainHandler.postDelayed(this, PERMISSION_POLL_INTERVAL_MILLIS)
                } catch (error: Throwable) {
                    runtime.fail(error)
                }
            }
        }
        mainHandler.postDelayed(check, PERMISSION_POLL_INTERVAL_MILLIS)
    }

    private fun beginReenumeration(device: UsbDevice) {
        phase = Phase.REENUMERATION
        reenumerationAttempts += 1
        reenumeratedThisAttach = true
        val generation = availabilityPollGeneration.incrementAndGet()
        runtime.onStatus(CarPlayStatus.SelectingConfiguration)

        // Issue #205/#211/#217/#219:
        // When reconnecting rapidly or after an in-place session restart, an already-trusted iPhone
        // may keep its CarPlay configuration active across USB events, but Android descriptor parsing
        // may need a brief moment to settle. Perform a fast non-blocking probe (up to 800ms).
        // If a valid CarPlay configuration is already present, open data paths directly without an unnecessary
        // vendor re-enumeration request. If probe finishes without a configuration, proceed with the standard
        // Apple vendor re-enumeration request so the iPhone receives the 0x51 control transfer and prompts/switches.
        probeCarPlayConfigurationOrReenumerate(device, generation)
    }

    private fun probeCarPlayConfigurationOrReenumerate(device: UsbDevice, generation: Int) {
        val deadlineNanos = System.nanoTime() + CARPLAY_MODE_DESCRIPTOR_PROBE_TIMEOUT_MILLIS * 1_000_000L
        fun attempt() {
            try {
                if (closed || generation != availabilityPollGeneration.get() || phase != Phase.REENUMERATION) return
                iphoneHost.inspectCarPlayConfigurationAsync(device, executor) { configuration ->
                    mainHandler.post {
                        try {
                            if (closed || generation != availabilityPollGeneration.get() || phase != Phase.REENUMERATION) return@post
                            if (configuration != null && !forcedReenumerationForAttach) {
                                runtime.connectionDiagnostic("CarPlay configuration ready from fast probe; skipping vendor request")
                                useIphoneConfiguration(device, configuration)
                            } else if (forcedReenumerationForAttach) {
                                // Issue #335: the #275 forced re-enumeration was defeated
                                // here — the fast probe found the stale configuration and
                                // skipped the vendor request, so the phone never saw the
                                // 0x51 transition and the reconnect reused the dead state.
                                // A forced pass must issue the vendor request even when a
                                // configuration is already visible.
                                runtime.connectionDiagnostic("Forced re-enumeration active; requesting vendor re-enumeration despite fast-probe configuration (issue #275)")
                                requestVendorReenumerationWithLegacySettle(device, generation)
                            } else if (System.nanoTime() < deadlineNanos) {
                                mainHandler.postDelayed({ attempt() }, CARPLAY_MODE_DESCRIPTOR_PROBE_INTERVAL_MILLIS)
                            } else {
                                runtime.connectionDiagnostic("No pre-existing CarPlay configuration found after probe; requesting vendor re-enumeration")
                                requestVendorReenumerationWithLegacySettle(device, generation)
                            }
                        } catch (error: Throwable) {
                            runtime.fail(error)
                        }
                    }
                }
            } catch (error: Throwable) {
                runtime.fail(error)
            }
        }
        attempt()
    }

    private fun requestVendorReenumerationWithLegacySettle(device: UsbDevice, generation: Int) {
        // On legacy Android 4.x / API <= 19 (e.g. Allwinner T3, issues #311, #318),
        // allow the kernel usbfs driver a settle delay after closing the previous connection
        // before issuing vendor control transfer to avoid sw_usb spinlock lockups.
        // Note: MUST use realSdkInt() instead of Build.VERSION.SDK_INT because T3 ROMs fake SDK_INT.
        if (realSdkInt() <= Build.VERSION_CODES.KITKAT) {
            mainHandler.postDelayed({
                if (!closed && generation == availabilityPollGeneration.get() && phase == Phase.REENUMERATION) {
                    requestVendorReenumeration(device, generation)
                }
            }, 250)
        } else {
            requestVendorReenumeration(device, generation)
        }
    }

    private fun requestVendorReenumeration(device: UsbDevice, generation: Int) {
        if (closed || phase != Phase.REENUMERATION || generation != availabilityPollGeneration.get()) return
        runtime.connectionDiagnostic("USB transition requested count=$reenumerationAttempts")
        runtime.onStatus(CarPlayStatus.SelectingConfiguration)
        iphoneHost.requestCarPlayReenumerationAsync(device, executor) { transition ->
            when (transition) {
                IphoneUsbHost.TransitionResult.ReenumerationRequested -> {
                    if (closed || phase != Phase.REENUMERATION || generation != availabilityPollGeneration.get()) return@requestCarPlayReenumerationAsync
                    runtime.onStatus(CarPlayStatus.WaitingForReenumeration)
                    pollReenumeration(device)
                }
                is IphoneUsbHost.TransitionResult.Failed -> {
                    // If vendor request failed (e.g. STALL because the device was already in CarPlay mode
                    // or in transition), perform a fallback descriptor inspection before failing.
                    iphoneHost.inspectCarPlayConfigurationAsync(device, executor) { fallbackConfig ->
                        mainHandler.post {
                            if (closed || phase != Phase.REENUMERATION || generation != availabilityPollGeneration.get()) return@post
                            if (fallbackConfig != null) {
                                runtime.connectionDiagnostic("Recovered CarPlay configuration after vendor request stall")
                                useIphoneConfiguration(device, fallbackConfig)
                            } else {
                                runtime.fail(transition.error)
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Issue #275 (extended by #269): force exactly one vendor re-enumeration per
     * physical attach when a previous session reached activation, because the phone
     * keeps a zombie accessory session after an unclean end and then never answers
     * the new control channel (or never opens TCP). The "a session completed" fact
     * is persisted on purpose: #269's log showed the head unit killing the app
     * process between the successful session and the reconnect, so process-level
     * state forgot it — preferences are the only memory that survives, and a real
     * detach (handled in onIphoneDetached) clears it again.
     */
    private fun shouldForceReenumerationBeforeReuse(): Boolean =
        !forcedReenumerationForAttach && !reenumeratedThisAttach && runCatching {
            appContext.getSharedPreferences(WIRED_SESSION_PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_WIRED_SESSION_COMPLETED, false)
        }.getOrDefault(false)

    private fun persistWiredSessionCompleted(completed: Boolean) {
        runCatching {
            appContext.getSharedPreferences(WIRED_SESSION_PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_WIRED_SESSION_COMPLETED, completed).apply()
        }
    }

    private fun useIphoneConfiguration(device: UsbDevice, configuration: com.shilapi.xcertplay.transport.CarPlayUsbConfiguration?) {
        runtime.connectionDiagnostic("USB descriptor inspection sdk=${Build.VERSION.SDK_INT} " +
            "configuration=${configuration?.id ?: "none"} transitions=$reenumerationAttempts")
        if (configuration != null) {
            if (shouldForceReenumerationBeforeReuse() &&
                reenumerationAttempts < MAXIMUM_REENUMERATION_ATTEMPTS
            ) {
                forcedReenumerationForAttach = true
                runtime.connectionDiagnostic(
                    "Previous wired session completed this run; forcing one vendor " +
                        "re-enumeration before reusing configuration ${configuration.id} (issue #275)",
                )
                beginReenumeration(device)
                return
            }
            openDataPaths(device, configuration)
        }
        else if (reenumerationAttempts < MAXIMUM_REENUMERATION_ATTEMPTS) beginReenumeration(device)
        else runtime.fail(IphoneUsbException.Protocol("iPhone did not expose a complete CarPlay USB configuration"))
    }

    /** Old vendor USB services sometimes omit ATTACHED after the phone switches configuration. */
    private fun pollReenumeration(previous: UsbDevice) {
        val generation = availabilityPollGeneration.incrementAndGet()
        val started = System.nanoTime()
        val poll = object : Runnable {
            override fun run() {
                try {
                    if (closed || phase != Phase.REENUMERATION || generation != availabilityPollGeneration.get()) return
                    val elapsed = (System.nanoTime() - started) / 1_000_000
                    val found = runCatching { iphoneHost.discover().firstOrNull() }.getOrNull()
                    val hasCarPlayConfig = found != null && runCatching { IphoneCarPlayConfiguration.find(found) != null }.getOrDefault(false)
                    val isNewDevice = found != null && (found.deviceId != previous.deviceId || found.deviceName != previous.deviceName)
                    if (found != null && (hasCarPlayConfig || isNewDevice || elapsed >= 800)) {
                        availabilityPollGeneration.incrementAndGet()
                        runtime.connectionDiagnostic("USB transition polling found device after ${elapsed}ms (hasCarPlayConfig=$hasCarPlayConfig isNewDevice=$isNewDevice)")
                        requestIphonePermission(found)
                        return
                    }
                    if (elapsed >= 30000) {
                        runtime.fail(IphoneUsbException.DeviceUnavailable("iPhone USB re-enumeration timed out after 30 seconds"))
                        return
                    }
                    mainHandler.postDelayed(this, 250)
                } catch (error: Throwable) {
                    runtime.fail(error)
                }
            }
        }
        mainHandler.postDelayed(poll, 250)
    }

    private fun onIphoneAttached(device: UsbDevice) {
        runtime.wiredChain(1, "USB iPhone attached vid=0x${device.vendorId.toString(16)} pid=0x${device.productId.toString(16)}")
        if (closed || wiredTeardownPending.get()) return
        when (phase) {
            Phase.REENUMERATION, Phase.IPHONE -> {
                availabilityPollGeneration.incrementAndGet()
                requestIphonePermission(device)
            }
            Phase.DATAPATHS, Phase.CONTROL -> {
                runtime.debugLog("wired iPhone attached while in $phase; aborting stale session and requesting permission")
                phase = Phase.IPHONE
                beginWiredTeardown()
            }
            Phase.WIRELESS, Phase.IDLE -> {
                runtime.debugLog("wired iPhone attached while in $phase; transport=${config.transport}")
                if (config.transport == CarPlayTransport.WIRED) {
                    phase = Phase.IPHONE
                    availabilityPollGeneration.incrementAndGet()
                    requestIphonePermission(device)
                }
            }
            else -> Unit
        }
    }

    private fun onIphoneDetached(device: UsbDevice) {
        val ncm = wiredNcm
        val session = wiredUsbSession
        val ncmInAgo = ncm?.bulkInSuccessAgoMs ?: -1L
        val ncmOutAgo = ncm?.bulkOutSuccessAgoMs ?: -1L
        val ncmSummary = ncm?.writeSummary ?: "none"
        val muxInAgo = session?.readSuccessAgoMs ?: -1L
        val muxOutAgo = session?.writeSuccessAgoMs ?: -1L
        runtime.debugLog(
            "wired USB detached: vid=0x${device.vendorId.toString(16)} pid=0x${device.productId.toString(16)} dev=${device.deviceName} " +
                "lastMuxIn=${muxInAgo}ms lastMuxOut=${muxOutAgo}ms lastNcmIn=${ncmInAgo}ms lastNcmOut=${ncmOutAgo}ms ncmWrite=[$ncmSummary]",
        )
        if (closed) return
        when (phase) {
            Phase.REENUMERATION -> {
                runtime.debugLog("wired iPhone detached during expected re-enumeration transition")
            }
            Phase.IPHONE, Phase.DATAPATHS, Phase.CONTROL -> {
                runtime.debugLog("wired iPhone detached; resetting to waiting for iPhone")
                // A real detach ends the attach episode: the next plug may need its
                // own forced re-enumeration after a completed session (issue #275).
                forcedReenumerationForAttach = false
                reenumeratedThisAttach = false
                persistWiredSessionCompleted(false)
                // A replug is a fresh start, not a retry: direct pacing restarts too.
                lastDirectAttemptStartNanos = 0L
                phase = Phase.IPHONE
                beginWiredTeardown()
                mainHandler.post {
                    if (!closed) {
                        runtime.onStatus(CarPlayStatus.WaitingForIphone)
                    }
                }
            }
            else -> Unit
        }
    }

    private data class DetachedWiredResources(
        val active: AirPlaySession?,
        val channel: Iap2Session?,
        val multiplexor: Iap2UsbMuxHost?,
        val ncm: NcmUsbBridge?,
        val usb: Iap2UsbSession?,
        val service: CarPlayVpnService?,
    )

    private fun beginWiredTeardown() {
        // Publish and retire USB resources under the same short lock. Never hold it
        // during I/O: a vendor close can outlast the barrier and the next attach.
        val generation: Int
        val old = synchronized(wiredResourceLock) {
            if (!wiredTeardownPending.compareAndSet(false, true)) return
            wiredAborted = true
            generation = wiredGeneration.incrementAndGet()
            availabilityPollGeneration.incrementAndGet()
            permissionPollGeneration++
            permissionGrant.set(false)
            directDevice = null
            DetachedWiredResources(activeSession, csm, mux, wiredNcm, wiredUsbSession, vpnService).also {
                csm = null
                mux = null
                wiredNcm = null
                wiredUsbSession = null
            }
        }
        old.usb?.markAborted()
        old.ncm?.markAborted()
        old.multiplexor?.markAborted()
        old.service?.markWiredAborted()

        val watchdog = Runnable { finishWiredTeardown(generation, timedOut = true) }
        mainHandler.postDelayed(watchdog, 2500L)
        // Closing behind the control loop would wait for the loop we need to stop.
        Thread({
            abortActiveWiredSession(old)
            try {
                executor.execute {
                    mainHandler.removeCallbacks(watchdog)
                    mainHandler.post { finishWiredTeardown(generation, timedOut = false) }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                mainHandler.removeCallbacks(watchdog)
                mainHandler.post { finishWiredTeardown(generation, timedOut = false) }
            }
        }, "wired-detach-teardown").apply { isDaemon = true }.start()
    }

    /** Both completions run on the main looper. Only one may reopen discovery. */
    private fun finishWiredTeardown(generation: Int, timedOut: Boolean) {
        if (generation != wiredGeneration.get() || !wiredTeardownPending.compareAndSet(true, false)) return
        if (timedOut) runtime.debugLog("wired teardown barrier timed out after 2500ms; forcing reset")
        if (closed) return
        phase = Phase.IPHONE
        checkIphoneAvailability()
    }

    private fun abortActiveWiredSession(old: DetachedWiredResources) {
        runtime.debugLog("wired abortActiveWiredSession: closing active wired session, csm, mux, and vpn")
        runtime.teardown.closeBestEffort("activeSession") {
            old.active?.let {
                sessionListener.onSessionEnded(it)
                it.close()
            }
        }
        runtime.teardown.closeBestEffort("CSM") { old.channel?.close() }
        runtime.teardown.closeBestEffort("USBMUX") { old.multiplexor?.close() }
        old.ncm?.let { ncm ->
            runtime.teardown.closeBestEffort("VPN/NCM") { old.service?.detachWired(ncm, isAborted = true) }
            runtime.teardown.closeBestEffort("detached NCM") { ncm.close() }
        }
        runtime.teardown.closeBestEffort("detached USB") { old.usb?.close() }
    }

    /**
     * Throttled diagnostic for the "iPhone not found" wait loop: records what the OS actually
     * sees on the USB bus, so a future report instantly distinguishes "the iPhone never
     * enumerated" (cable / port / iPhone USB-accessories locked) from "it enumerated but was
     * filtered out". VID/PID only; no serials or identities.
     */
    private fun logVisibleUsbDevicesThrottled() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastNoIphoneDevicesLogNanos < NO_IPHONE_DEVICES_LOG_INTERVAL_MILLIS) return
        lastNoIphoneDevicesLogNanos = now
        val devices = runCatching { runtime.usbManager?.deviceList?.values?.toList().orEmpty() }.getOrDefault(emptyList())
        val summary = devices.joinToString(" | ") { dev ->
            val isApple = dev.vendorId == IphoneUsbMatcher.APPLE_VENDOR_ID
            val typeHint = when {
                isApple -> "Apple/iPhone"
                dev.deviceClass == 0x0e || (0 until dev.interfaceCount).any { dev.getInterface(it).interfaceClass == 0x0e } -> "Dashcam/Video"
                dev.deviceClass == 0x08 || (0 until dev.interfaceCount).any { dev.getInterface(it).interfaceClass == 0x08 } -> "MassStorage/UDisk"
                else -> "Peripheral"
            }
            "vid=0x${dev.vendorId.toString(16)} pid=0x${dev.productId.toString(16)} ($typeHint dev=${dev.deviceName})"
        }
        val hasNonApplePeripheral = devices.any { it.vendorId != IphoneUsbMatcher.APPLE_VENDOR_ID }
        if (hasNonApplePeripheral) {
            runtime.debugLog("wired waiting for iPhone on available USB port; non-Apple peripheral(s) detected: [$summary]")
        } else {
            runtime.debugLog("wired waiting for iPhone; visible USB devices: [$summary]")
        }
    }

    private fun startWiredDataPaths(): Int {
        wiredAborted = false
        val generation = wiredGeneration.incrementAndGet()
        phase = Phase.DATAPATHS
        availabilityPollGeneration.incrementAndGet()
        return generation
    }

    private fun wiredCurrent(generation: Int): Boolean =
        !closed && !wiredAborted && generation == wiredGeneration.get()

    private inline fun publishWired(generation: Int, publish: () -> Unit): Boolean =
        synchronized(wiredResourceLock) {
            if (!wiredCurrent(generation)) return@synchronized false
            publish()
            true
        }

    private fun openDataPaths(device: UsbDevice, knownConfiguration: com.shilapi.xcertplay.transport.CarPlayUsbConfiguration? = null) {
        if (closed || wiredTeardownPending.get()) return
        val generation = startWiredDataPaths()
        runtime.debugLog("wired opening iPhone USB data paths")
        runtime.onStatus(CarPlayStatus.SelectingConfiguration)
        runtime.onStatus(CarPlayStatus.OpeningDataPaths)
        iphoneHost.openIap2UsbSessionAsync(device, executor, knownConfiguration) { result ->
            when (result) {
                is IphoneUsbHost.Iap2SessionResult.Connected ->
                    openWiredStack(device.vendorId, result.session, generation, "USBMUX")
                is IphoneUsbHost.Iap2SessionResult.Failed ->
                    if (wiredCurrent(generation)) runtime.fail(result.error)
            }
        }
    }

    /** Runs on the control executor for both UsbManager and direct usbfs connections. */
    private fun openWiredStack(vendorId: Int, usb: Iap2UsbSession, generation: Int, source: String) {
        if (!publishWired(generation) { wiredUsbSession = usb }) {
            usb.markAborted()
            usb.close()
            return
        }
        runtime.wiredChain(3, "iAP2 USB session opened ($source fd ready)")
        try {
            val ncm = openNcm(vendorId, usb)
            if (!publishWired(generation) { wiredNcm = ncm }) {
                ncm.markAborted()
                ncm.close()
                usb.markAborted()
                usb.close()
                return
            }
            runStack(usb, ncm, generation)
        } catch (error: Throwable) {
            usb.close()
            if (wiredCurrent(generation)) runtime.fail(error)
        }
    }

    private fun openNcm(vendorId: Int, usbSession: Iap2UsbSession): NcmUsbBridge {
        // Sessions are only built after a CarPlay configuration was resolved (framework
        // inspector or direct-mode descriptor read), so the configuration is always
        // carried by the session itself.
        val configuration = usbSession.carPlayConfiguration
            ?: throw IphoneUsbException.Protocol(
                "iPhone exposes no CarPlay configuration for NCM",
            )
        val function = NcmFunctionDiscovery.find(configuration)
            ?: throw IphoneUsbException.Protocol("iPhone configuration does not expose an NCM function")
        runtime.wiredChain(4, "NCM config=${configuration.id} function found")
        runtime.debugLog(
            "ncm config=${configuration.id} control=${function.control.id}/${IphoneCarPlayConfiguration.alternateSetting(function.control)}" +
                " data=${function.data.id}/${IphoneCarPlayConfiguration.alternateSetting(function.data)}" +
                " status=${function.statusIn?.address?.let { "0x${it.toString(16)}" } ?: "none"}" +
                " in=0x${function.bulkIn.address.toString(16)} out=0x${function.bulkOut.address.toString(16)}",
        )
        // Keep USBMUX and NCM on the same authorized usbfs fd. Several Android 7/T3
        // kernels reject interface claims made through a second openDevice() fd even
        // though the CarPlay configuration is active; usbfs then reports ENOENT.
        val sharedConnection = usbSession.retainConnectionForNcm()
        runtime.debugLog("ncm sharing USBMUX UsbDeviceConnection")
        // The async UsbRequest path needs the platform requestWait(timeout) overload or
        // the API 24/25 worker. Android 4.x (Dalvik) runs synchronous bulk reads, exactly
        // like the vendor stack: its UsbRequest JNI queues a global ref per queue() and
        // frees requests through REAPURB, which aborts the process on any lifecycle slip.
        val bridge = NcmUsbBridge.open(
            sharedConnection = sharedConnection,
            function = function,
            expectedConfiguration = configuration.id,
            vendorId = vendorId,
            useAsyncRead = realSdkInt() >= ASYNC_USB_READ_MIN_SDK,
            onDiagnostic = runtime::connectionDiagnostic,
        )
        runtime.wiredChain(5, "NCM bridge opened (bulk endpoints claimed)")
        return bridge
    }

    private fun runStack(usbSession: Iap2UsbSession, ncm: NcmUsbBridge, generation: Int) {
        var ncmOwnedLocally = true
        try {
            if (!publishWired(generation) { phase = Phase.CONTROL }) return
            val mux = Iap2UsbMuxHost.open(usbSession, onDiagnostic = runtime::connectionDiagnostic)
            if (!publishWired(generation) { this.mux = mux }) {
                mux.markAborted()
                mux.close()
                return
            }
            runtime.wiredChain(6, "USBMUX host opened")
            runtime.debugLog("wired USBMUX host opened")
            runtime.onStatus(CarPlayStatus.Pairing)
            val pairingClient = LockdownPairingClient(mux)
            val savedPairRecord = loadPairRecord()
            var pairRecord = savedPairRecord ?: pairNewRecord(pairingClient)
            runtime.wiredChain(7, if (savedPairRecord != null) "Lockdown pairing ok (saved record)" else "Lockdown pairing ok (new record)")
            runtime.debugLog(
                if (savedPairRecord != null) {
                    "wired using saved Lockdown pair record"
                } else {
                    "wired created a new Lockdown pair record"
                },
            )
            runtime.onStatus(CarPlayStatus.ConnectingControl)
            val carKitClient = LockdownCarKitClient(mux)
            // Keep the lab-only syslog relay disabled in production builds. Opening an additional
            // USBMUX service on legacy head units increases USB-host concurrency during bring-up.
            if (ENABLE_PHONE_DIAGNOSTIC_CAPTURE) try {
                val relay = carKitClient.openService(pairRecord, config.label, "com.apple.syslog_relay")
                Thread({
                    try {
                        relay.use {
                            val deadline = System.nanoTime() + 120_000_000_000L
                            val pending = StringBuilder()
                            val relevant = Regex(" (accessoryd|ACCCarPlayService|iap2d|CarPlay)([\\[(])", RegexOption.IGNORE_CASE)
                            while (!closed && System.nanoTime() < deadline) {
                                val bytes = relay.recv(8192, 1000) ?: continue
                                if (bytes.isEmpty()) break
                                pending.append(bytes.toString(Charsets.UTF_8).replace('\u0000', '\n'))
                                while (true) {
                                    val end = pending.indexOf("\n")
                                    if (end < 0) break
                                    val line = pending.substring(0, end)
                                    pending.delete(0, end + 1)
                                    if (relevant.containsMatchIn(line)) runtime.debugLog("PHONE ${line.take(2000)}")
                                }
                                if (pending.length > 65536) pending.clear()
                            }
                        }
                        runtime.debugLog("phone authentication diagnostic capture ended")
                    } catch (error: Exception) {
                        runtime.debugLog("phone authentication diagnostic capture ended: ${error.javaClass.simpleName}")
                    }
                }, "carplay-lab-phone-diagnostics").apply { isDaemon = true; start() }
                runtime.debugLog("phone authentication diagnostic capture started")
            } catch (error: Exception) {
                runtime.debugLog("phone authentication diagnostics unavailable: ${error.message}")
            }
            val carkit = try {
                carKitClient.open(pairRecord, config.label)
            } catch (error: Throwable) {
                val rejection = rejectedPairRecordError(error)
                if (savedPairRecord != null && rejection != null) {
                    runtime.debugLog("saved Lockdown pair record rejected by iPhone ($rejection); clearing and pairing again")
                    clearPairRecord()
                    pairRecord = pairNewRecord(pairingClient)
                    carKitClient.open(pairRecord, config.label)
                } else {
                    throw error
                }
            }
            runtime.wiredChain(8, "CarKit service opened")
            runtime.debugLog("wired com.apple.carkit.service stream opened")
            // Lab transport diagnostics: packet headers only, never certificate or challenge data.
            fun wireSummary(bytes: ByteArray): String {
                if (bytes.size < 9 || bytes[0].toInt() and 0xff != 0xff ||
                    bytes[1].toInt() and 0xff != 0x5a) return "bytes=${bytes.size}"
                fun value(index: Int) = bytes[index].toInt() and 0xff
                return "bytes=${bytes.size} length=${(value(2) shl 8) or value(3)} " +
                    "flags=${value(4)} seq=${value(5)} ack=${value(6)} session=${value(7)}"
            }
            val tracedCarkit = object : BlockingDuplexByteStream {
                private val io = ConnectionIoDiagnostics(runtime::connectionDiagnostic)
                override fun send(data: ByteArray) {
                    val started = System.nanoTime()
                    var result = ConnectionIoDiagnostics.Result.FAILED
                    try {
                        runtime.debugLog("wired link TX begin ${wireSummary(data)}")
                        // Bound each TLS write while diagnosing the stalled certificate transfer.
                        for (offset in data.indices step 256) {
                            carkit.send(data.copyOfRange(offset, minOf(offset + 256, data.size)))
                        }
                        runtime.debugLog("wired link TX completed bytes=${data.size}")
                        result = ConnectionIoDiagnostics.Result.COMPLETED
                    } finally {
                        io.record(ConnectionIoDiagnostics.Operation.WRITE, result, runtime.elapsedMillis(started))
                    }
                }
                override fun recv(maxBytes: Int, timeoutMillis: Long): ByteArray? {
                    val started = System.nanoTime()
                    var result = ConnectionIoDiagnostics.Result.FAILED
                    try {
                        return carkit.recv(maxBytes, timeoutMillis).also { bytes ->
                            result = when {
                                bytes == null -> ConnectionIoDiagnostics.Result.TIMED_OUT
                                bytes.isEmpty() -> ConnectionIoDiagnostics.Result.ENDED
                                else -> ConnectionIoDiagnostics.Result.COMPLETED
                            }
                            if (bytes != null) runtime.debugLog("wired link RX ${wireSummary(bytes)}")
                        }
                    } finally {
                        io.record(ConnectionIoDiagnostics.Operation.READ, result, runtime.elapsedMillis(started))
                    }
                }
                override fun close() {
                    try { carkit.close() } finally { io.finish() }
                }
            }
            val csm = Iap2Session.open(
                tracedCarkit,
                traceContext = "wired",
                onTrace = runtime::debugLog,
                onArtwork = runtime::onArtworkTransfer,
            )
            if (!publishWired(generation) { this.csm = csm }) {
                csm.close()
                return
            }
            runtime.wiredChain(9, "iAP2 CSM channel opened")
            runtime.debugLog("wired iAP2 CSM channel opened")

            val ncmHostMac = ncm.hostMac ?: config.hostMac
            if (!wiredCurrent(generation)) return
            runtime.debugLog("ncm using hostMac=${ncmHostMac.macString()}")
            val vpnAttachError = attachVpn(ncm, ncmHostMac, generation)
            if (vpnAttachError != null) {
                throw IphoneUsbException.DeviceUnavailable("Could not attach the NCM/VPN AirPlay transport: $vpnAttachError")
            }
            ncmOwnedLocally = false
            runtime.debugLog("wired NCM/VPN AirPlay transport attached")
            // Issue #137: capture the attached service for the NO_AIRPLAY_TCP watchdog.
            // The vpnService field can be cleared by teardown before the watchdog fires,
            // and `?.let` was silently dropping the TCP snapshot that distinguishes
            // SYN-ACK loss from a broken loopback relay.
            val watchdogSnapshotService = vpnService
            if (!wiredCurrent(generation)) {
                watchdogSnapshotService?.detachWired(ncm, isAborted = true)
                return
            }

            val mfi = runtime.mfiSession?.client
                ?: throw IphoneUsbException.DeviceUnavailable("MFi coprocessor client is unavailable")
            runtime.wiredChain(12, "MFi coprocessor client ready")
            val endpoint = Iap2WiredCarPlayEndpoint(
                ipv6Addresses = listOf(config.linkLocal),
                airPlayPort = vpnService?.boundPort() ?: airPlayConfig.port,
                publicKey = runtime.identity.publicKeyHex,
                sourceVersion = airPlayConfig.sourceVersion,
                deviceIdentifier = ncmHostMac.macString(),
            )
            runtime.onStatus(CarPlayStatus.RunningControl)
            runtime.debugLog(
                "wired iAP2 runtime control starting " +
                    "location=${config.identification.locationInformationEnabled} " +
                    "vehicleStatus=${config.identification.vehicleStatusEnabled}",
            )
            val result = Iap2WiredControlClient(csm, Iap2MfiAuthenticationClient(mfi)).run(
                identification = config.identification,
                endpoint = endpoint,
                availableCurrentMilliAmps = config.availableCurrentMilliAmps,
                timeoutMillis = runtime.controlLoopTimeoutMillis(),
                locationProvider = runtime.locationProvider,
                vehicleStatusProvider = runtime.vehicleStatusProvider,
                onIncoming = runtime::onRouteFrame,
                onProgress = { message ->
                    runtime.debugLog("wired $message")
                    // Issue #187: match the exact send event only. The watchdog's own
                    // timeout message ("... after carplay-start-session") must not re-arm
                    // the chain, re-send the NA, or clear wiredTcpArrived.
                    if (message == "iap2 tx=0x4301 carplay-start-session") {
                        runtime.wiredChain(14, "iAP2 StartSession (0x4301) sent; waiting for iPhone mDNS/TCP")
                        vpnService?.sendUnsolicitedNeighborAdvertisement(force = true)
                        // Issue #95: arm the first-TCP watchdog — a new StartSession means any
                        // previous session no longer counts.
                        // Issue #208: do NOT reset if a session is already active (e.g. iPhone
                        // re-sent availability after screen-off); the old TCP is still alive and
                        // resetting here causes a false-positive watchdog reset.
                        if (activeSession == null) wiredTcpArrived.set(false)
                    }
                },
                airPlayTcpArrived = { wiredTcpArrived.get() },
                // Issue #134: the peer-silence reset must not tear down a session whose media is still
                // arriving; the NTDA3's iPhone stops sending iAP2 frames for minutes at a time.
                airPlayDataRecent = { AirPlayMediaActivity.recent() },
            )
            if (!wiredCurrent(generation) || phase == Phase.IPHONE) {
                runtime.debugLog("wired control loop finished after abort/detach")
                return
            }
            runtime.onStatus(
                when (result.terminal) {
                    Iap2WiredControlTerminal.TIMED_OUT ->
                        CarPlayStatus.Failed("Wired CarPlay control timed out at ${result.stage}; StartSession sent=${result.carPlayStartSessionsSent}")
                    Iap2WiredControlTerminal.CHANNEL_CLOSED ->
                        CarPlayStatus.Failed("CarPlay control channel closed")
                    // Issue #84/#61: the iPhone went quiet long after StartSession — the old
                    // code spun here forever on "控制通道运行中". Fail loudly so the existing
                    // reconnect path rebuilds the link instead.
                    Iap2WiredControlTerminal.PEER_SILENT ->
                        CarPlayStatus.Failed("Wired CarPlay peer silent; resetting link")
                    // Issue #95: iPhone alive on iAP2 but never opened the AirPlay TCP
                    // connection — fail fast instead of idling until USB wedges.
                    // Issue #155/#123: capture the kernel TCP-table snapshot here so the
                    // report shows whether injected SYNs ever reached the TCP stack.
                    Iap2WiredControlTerminal.NO_AIRPLAY_TCP -> {
                        val service = watchdogSnapshotService ?: vpnService
                        if (service != null) {
                            runtime.debugLog("wired ${service.tunTcpSnapshot()}")
                        } else {
                            runtime.debugLog("wired NO_AIRPLAY_TCP: transport snapshot unavailable (vpn service reference lost)")
                        }
                        CarPlayStatus.Failed("No AirPlay TCP after CarPlay StartSession; resetting link")
                    }
                },
            )
        } catch (error: Throwable) {
            if (!wiredCurrent(generation) || phase == Phase.IPHONE) {
                runtime.debugLog("wired bring-up aborted due to detach: ${error.message}")
                if (!ncmOwnedLocally) vpnService?.detachWired(ncm)
                return
            }
            runtime.debugLog("wired bring-up failed", error)
            if (!ncmOwnedLocally) vpnService?.detachWired(ncm)
            runtime.fail(error)
        } finally {
            if (ncmOwnedLocally) ncm.close()
        }
    }

    private fun pairNewRecord(client: LockdownPairingClient): LockdownPairRecord =
        client.pair(
            label = config.label,
            hostId = hostId,
            systemBuid = systemBuid,
            totalTimeoutMillis = PAIR_TIMEOUT_MILLIS,
            isCancelled = { closed },
        ).pairRecord.also(savePairRecord)

    private fun rejectedPairRecordError(error: Throwable): String? {
        var cause: Throwable? = error
        while (cause != null) {
            val message = cause.message.orEmpty()
            if (message.contains("InvalidPairRecord", ignoreCase = true)) return "InvalidPairRecord"
            if (message.contains("InvalidHostID", ignoreCase = true)) return "InvalidHostID"
            cause = cause.cause
        }
        return null
    }

    private fun wiredSessionListener(generation: Int) = object : AirPlaySessionListener by sessionListener {
        override fun onSessionActive(session: AirPlaySession) {
            if (wiredCurrent(generation)) sessionListener.onSessionActive(session) else session.close()
        }

        override fun onTransportError(message: String) {
            if (wiredCurrent(generation)) sessionListener.onTransportError(message)
        }
    }

    private fun attachVpn(ncm: NcmUsbBridge, hostMac: ByteArray, generation: Int): String? {
        runtime.onStatus(CarPlayStatus.AttachingNetwork)
        val service = runtime.awaitVpnService() ?: run {
            runtime.debugLog("wired VPN service bind failed")
            ncm.close()
            return "VPN service bind timed out or was unavailable"
        }
        if (!wiredCurrent(generation)) return "USB detached during VPN bind"
        runtime.wiredChain(10, "VPN service bound")
        runtime.debugLog("wired network attach; userspaceNetworkEnabled=${config.userspaceNetworkEnabled}")
        // An old TCP reader can finish its handshake while slow USB cleanup is
        // still draining. The replacement must remain the only active session.
        val listener = wiredSessionListener(generation)
        val result = try {
            if (config.userspaceNetworkEnabled) {
                service.attachUserspace(
                    ncm = ncm,
                    linkLocal = config.linkLocal,
                    hostMac = hostMac,
                    config = airPlayConfig,
                    identity = runtime.identity,
                    pairings = runtime.pairings,
                    mfi = runtime.mfiSession?.client,
                    listener = listener,
                    media = runtime.media,
                )
            } else {
                service.attach(
                    ncm = ncm,
                    linkLocal = config.linkLocal,
                    hostMac = hostMac,
                    config = airPlayConfig,
                    identity = runtime.identity,
                    pairings = runtime.pairings,
                    mfi = runtime.mfiSession?.client,
                    listener = listener,
                    media = runtime.media,
                )
            }
        } catch (error: Throwable) {
            ncm.close()
            if (wiredCurrent(generation)) runtime.onStatus(CarPlayStatus.Failed(error.message ?: error.javaClass.simpleName))
            return "VPN service attach raised ${error.javaClass.simpleName}: ${error.message ?: "unknown"}"
        }
        if (!wiredCurrent(generation)) {
            service.detachWired(ncm, isAborted = true)
            return "USB detached during VPN attach"
        }
        return when (result) {
            is CarPlayVpnService.AttachResult.Started -> {
                runtime.wiredChain(11, "VPN/NCM transport attached (TUN up)")
                runtime.debugLog("wired VPN/NCM transport attach result=started")
                null
            }
            CarPlayVpnService.AttachResult.Reused -> {
                // TUN reused, NCM bridge swapped. The old NCM is closed by the
                // service when the bridge was swapped; do not close the new one.
                runtime.wiredChain(11, "VPN/NCM transport attached (TUN reused)")
                runtime.debugLog("wired VPN/NCM transport attach result=reused (TUN kept, fwmark preserved)")
                null
            }
            CarPlayVpnService.AttachResult.AlreadyStarted -> {
                runtime.debugLog("wired VPN/NCM transport attach result=already-started")
                ncm.close()
                "VPN/NCM attachment was already started"
            }
            is CarPlayVpnService.AttachResult.Failed -> {
                runtime.wiredChain(11, "VPN/NCM transport attach FAILED: ${result.message}")
                runtime.debugLog("wired VPN/NCM transport attach result=failed ${result.message}")
                service.lastAttachFailure?.let { runtime.debugLog("wired VPN/NCM root failure $it") }
                ncm.close()
                runtime.onStatus(CarPlayStatus.Failed(result.message))
                result.message
            }
        }
    }

    private fun ByteArray.macString(): String =
        joinToString(":") { byte -> "%02x".format(byte.toInt() and 0xff) }

    companion object {
        private const val ENABLE_PHONE_DIAGNOSTIC_CAPTURE = false
        // Android 4.x uses synchronous USB bulk reads; see openNcm().
        private const val ASYNC_USB_READ_MIN_SDK = Build.VERSION_CODES.N
        private const val PAIR_TIMEOUT_MILLIS = 5 * 60_000L
        /** Issue #205/#211/#217/#219: fast descriptor settle probe before sending vendor re-enumeration request. */
        private const val CARPLAY_MODE_DESCRIPTOR_PROBE_INTERVAL_MILLIS = 200L
        private const val CARPLAY_MODE_DESCRIPTOR_PROBE_TIMEOUT_MILLIS = 800L
        /** Issue #266: sysfs detach-watch cadence while a direct-mode session is live. */
        private const val DIRECT_DETACH_POLL_MILLIS = 2_000L
        private const val NO_IPHONE_DEVICES_LOG_INTERVAL_MILLIS = 10_000L
        private const val MAXIMUM_REENUMERATION_ATTEMPTS = 2
        /** Issue #266: minimum spacing between direct usbfs bring-up attempts. */
        private const val DIRECT_ATTEMPT_MIN_INTERVAL_NANOS = 10_000_000_000L
        /** Issues #275/#269: persisted "a wired session completed" marker + its store. */
        private const val WIRED_SESSION_PREFS = "wired_session_state"
        private const val KEY_WIRED_SESSION_COMPLETED = "wired_session_completed"
        /** Issues #275/#269: the one forced re-enumeration latch for this attach episode. */
        @Volatile private var forcedReenumerationForAttach = false

        /**
         * Issue #368: any re-enumeration already performed for this attach
         * (companion-scoped like [forcedReenumerationForAttach], reset on a
         * real detach). A vendor transition the phone just performed at our
         * request already replaced its accessory state, so the #275 forced
         * pass has nothing left to flush and must not stack a second
         * transition onto the same attach.
         */
        @Volatile private var reenumeratedThisAttach = false
    }
}
