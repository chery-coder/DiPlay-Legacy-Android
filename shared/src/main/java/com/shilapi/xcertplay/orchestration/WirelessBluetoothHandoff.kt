package com.shilapi.xcertplay.orchestration

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.os.SystemClock
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.bluetooth.CarPlayBluetoothManager
import com.shilapi.xcertplay.iap2.session.Iap2Session
import com.shilapi.xcertplay.orchestration.CarPlayController.Phase
import com.shilapi.xcertplay.transport.BlockingDuplexByteStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Owns the Bluetooth link and its handoff to tunneled iAP2. Both the watchdog and a
 * successful late tunnel use the transport's generation lock to guard replacement links.
 */
internal class WirelessBluetoothHandoff(
    private val runtime: CarPlayController.TransportHost,
    private val radio: CarPlayBluetoothBootstrap,
    private val wirelessResourceLock: Any,
    private val wirelessGeneration: AtomicInteger,
    private val wirelessFailureReported: AtomicBoolean,
    private val wirelessConnectionProof: WirelessConnectionProof<AirPlaySession>,
    private val closeStack: (Int) -> Unit,
) {
    private val appContext = runtime.appContext
    private val config = runtime.config
    private val mainHandler = runtime.mainHandler
    private val startupTimer = runtime.startupTimer
    private val closed get() = runtime.closed
    private val phase get() = runtime.phase
    private val activeSession get() = runtime.activeSession

    private val wirelessHandoffRequested = AtomicBoolean(false)
    private val wirelessTunnelReady = AtomicBoolean(false)
    private val wirelessActiveReported = AtomicBoolean(false)
    private val wirelessPostTransportConfigurationSent = AtomicBoolean(false)
    private val wirelessBootstrapReleaseScheduled = AtomicBoolean(false)
    private val handoffPower = BluetoothHandoffPower()
    private val wirelessAirPlayRequestsInFlight = AtomicInteger()
    private val wirelessLastAirPlayActivityMs = AtomicLong(0L)
    private val wirelessTcpAcceptedAtMs = AtomicLong(0L)
    /** Set when the handoff fell back and kept Bluetooth as the only iAP2 channel. */
    private val wirelessHandoffFellBack = AtomicBoolean(false)
    @Volatile private var csm: Iap2Session? = null
    @Volatile private var bluetoothSocket: BluetoothSocket? = null
    @Volatile private var bluetoothStream: BlockingDuplexByteStream? = null

    val requested get() = wirelessHandoffRequested.get()
    val ready get() = wirelessTunnelReady.get()
    val active get() = wirelessActiveReported.get()

    fun resetForStart() {
        wirelessHandoffRequested.set(false)
        wirelessTunnelReady.set(false)
        wirelessActiveReported.set(false)
        wirelessPostTransportConfigurationSent.set(false)
        wirelessBootstrapReleaseScheduled.set(false)
        wirelessTcpAcceptedAtMs.set(0L)
        wirelessHandoffFellBack.set(false)
    }

    fun resetForStop() {
        wirelessHandoffRequested.set(false)
        wirelessTunnelReady.set(false)
        wirelessActiveReported.set(false)
        wirelessHandoffFellBack.set(false)
    }

    fun attachChannel(channel: Iap2Session) {
        csm = channel
    }

    fun setStream(stream: BlockingDuplexByteStream?) {
        bluetoothStream = stream
    }

    fun onCommand(type: String) {
        if (isBluetoothHandoffCommand(type) && wirelessHandoffRequested.compareAndSet(false, true)) {
            runtime.debugLog(
                "wireless CarPlay Bluetooth handoff requested; " +
                    "waiting for tunnel iAP2 readiness",
            )
            // Issue #128: on head units with native Bluetooth music, the iPhone is often
            // also paired with that A2DP sink. iOS then resolves audio away from CarPlay
            // (kept on the phone) and never opens the AirPlay audio stream. This hint makes
            // the conflict visible in the report; the fix is user-side (forget the native
            // BT pairing), the app cannot re-route iOS audio.
            runtime.debugLog(
                "wireless audio route hint: if this iPhone is also paired with the head " +
                    "unit's native Bluetooth music, iOS may keep audio on the phone and " +
                    "never request the CarPlay audio stream; disconnect/forget that " +
                    "pairing so CarPlay is the only audio route",
            )
            armWirelessHandoffWatchdog(wirelessGeneration.get())
            maybeCompleteWirelessHandoff()
        }
    }

    fun tcpAccepted(generation: Int) {
        wirelessAirPlayRequestsInFlight.set(0)
        wirelessLastAirPlayActivityMs.set(SystemClock.elapsedRealtime())
        wirelessTcpAcceptedAtMs.set(SystemClock.elapsedRealtime())
        wirelessDiagnostic("tcp accepted; bootstrap-release quiet timer armed; inFlight=0")
        scheduleWirelessBootstrapQuietRelease(generation, WIRELESS_BOOTSTRAP_RELEASE_QUIET_MILLIS)
        scheduleWirelessSessionRecovery(generation, WIRELESS_SESSION_RECOVERY_INITIAL_MILLIS)
        maybeScheduleWirelessBluetoothBootstrapRelease(generation)
    }

    fun controlRequestStarted(method: String, path: String, cseq: String) {
        val inFlight = wirelessAirPlayRequestsInFlight.incrementAndGet()
        wirelessLastAirPlayActivityMs.set(SystemClock.elapsedRealtime())
        wirelessDiagnostic("RTSP request start method=$method path=$path cseq=$cseq inFlight=$inFlight")
    }

    fun controlRequestCompleted(method: String, path: String, cseq: String, elapsedMillis: Long) {
        val inFlight = wirelessAirPlayRequestsInFlight.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
        wirelessLastAirPlayActivityMs.set(SystemClock.elapsedRealtime())
        wirelessDiagnostic("RTSP handler done method=$method path=$path cseq=$cseq elapsedMs=$elapsedMillis inFlight=$inFlight")
    }

    fun configurationSent(generation: Int) {
        wirelessPostTransportConfigurationSent.set(true)
        wirelessDiagnostic("post-transport Wi-Fi config sent; eligible for USB Bluetooth release after AirPlay TCP")
        maybeScheduleWirelessBluetoothBootstrapRelease(generation)
    }

    private fun requestAdapterPower(adapter: BluetoothAdapter, enabled: Boolean): Boolean = try {
        if (enabled) adapter.enable() else adapter.disable()
    } catch (_: SecurityException) {
        runtime.debugLog("autoBtDisconnect=permission unavailable")
        false
    }

    private fun isBluetoothHandoffCommand(type: String): Boolean =
        type.equals("disableBluetooth", ignoreCase = true) ||
            type.equals("disable-bluetooth", ignoreCase = true)

    /**
     * Do not release Bluetooth while an AirPlay RTSP handler is still working.
     * Pair-setup and SETUP can take several seconds on this head unit.
     */
    private fun scheduleWirelessBootstrapQuietRelease(generation: Int, delayMillis: Long) {
        startupTimer.schedule({
            if (closed || phase != Phase.WIRELESS || generation != wirelessGeneration.get() ||
                activeSession != null || wirelessActiveReported.get()) return@schedule

            val inFlight = wirelessAirPlayRequestsInFlight.get()
            val quietFor = (SystemClock.elapsedRealtime() - wirelessLastAirPlayActivityMs.get()).coerceAtLeast(0L)
            if (inFlight > 0) {
                wirelessDiagnostic("bootstrap release deferred; RTSP handler still running inFlight=$inFlight quietMs=$quietFor")
                scheduleWirelessBootstrapQuietRelease(generation, WIRELESS_BOOTSTRAP_RELEASE_RECHECK_MILLIS)
                return@schedule
            }
            if (quietFor < WIRELESS_BOOTSTRAP_RELEASE_QUIET_MILLIS) {
                wirelessDiagnostic("bootstrap release deferred; RTSP activity recent quietMs=$quietFor")
                scheduleWirelessBootstrapQuietRelease(
                    generation,
                    (WIRELESS_BOOTSTRAP_RELEASE_QUIET_MILLIS - quietFor).coerceAtLeast(1L),
                )
                return@schedule
            }

            synchronized(wirelessResourceLock) {
                if (closed || phase != Phase.WIRELESS || generation != wirelessGeneration.get() ||
                    activeSession != null || wirelessActiveReported.get()) return@synchronized
                val lockedInFlight = wirelessAirPlayRequestsInFlight.get()
                val lockedQuietFor = (SystemClock.elapsedRealtime() - wirelessLastAirPlayActivityMs.get()).coerceAtLeast(0L)
                if (lockedInFlight > 0 || lockedQuietFor < WIRELESS_BOOTSTRAP_RELEASE_QUIET_MILLIS) {
                    wirelessDiagnostic("bootstrap release canceled after state recheck inFlight=$lockedInFlight quietMs=$lockedQuietFor")
                    scheduleWirelessBootstrapQuietRelease(
                        generation,
                        if (lockedInFlight > 0) WIRELESS_BOOTSTRAP_RELEASE_RECHECK_MILLIS
                        else (WIRELESS_BOOTSTRAP_RELEASE_QUIET_MILLIS - lockedQuietFor).coerceAtLeast(1L),
                    )
                    return@synchronized
                }
                wirelessDiagnostic("releasing Bluetooth bootstrap after RTSP quiet period quietMs=$lockedQuietFor")
                shutdownUsbBluetoothForStalledHandoff()
                closeBluetoothBootstrapTransport()
            }
        }, delayMillis, TimeUnit.MILLISECONDS)
    }

    private fun shutdownUsbBluetoothForStalledHandoff() {
        val dongle = CarPlayBluetoothManager.get(appContext).usbDongle
        if (dongle == null || !dongle.isSupported()) {
            wirelessDiagnostic("stalled handoff: no USB Bluetooth dongle; leaving other Bluetooth adapters unchanged")
            return
        }
        if (!dongle.isEnabled()) {
            wirelessDiagnostic("stalled handoff: USB Bluetooth dongle is already off")
            return
        }
        if (config.keepUsbBtStandbyAfterHandoff) {
            wirelessDiagnostic("stalled handoff: releasing USB Bluetooth RFCOMM/ACL while keeping dongle in standby (experimental)")
            val result = runCatching { dongle.releaseForWirelessHandoffStandby() }
            val stillEnabled = runCatching { dongle.isEnabled() }.getOrDefault(false)
            wirelessDiagnostic(
                "stalled handoff: USB Bluetooth standby release ${if (result.isSuccess && stillEnabled) "complete" else "incomplete"} " +
                    "failure=${result.exceptionOrNull()?.javaClass?.simpleName ?: "none"} stillEnabled=$stillEnabled " +
                    "steps=${result.getOrNull() ?: "unavailable"}",
            )
            return
        }
        wirelessDiagnostic("stalled handoff: orderly shutdown of USB Bluetooth RFCOMM/ACL/scan/controller to release iPhone from BT bootstrap")
        val result = runCatching { dongle.shutdownForWirelessHandoff() }
        val stillEnabled = runCatching { dongle.isEnabled() }.getOrDefault(true)
        wirelessDiagnostic(
            "stalled handoff: USB Bluetooth shutdown ${if (result.isSuccess && !stillEnabled) "complete" else "incomplete"} " +
                "failure=${result.exceptionOrNull()?.javaClass?.simpleName ?: "none"} stillEnabled=$stillEnabled " +
                "steps=${result.getOrNull() ?: "unavailable"}",
        )
    }

    private fun maybeScheduleWirelessBluetoothBootstrapRelease(generation: Int) {
        if (!wirelessPostTransportConfigurationSent.get() || wirelessTcpAcceptedAtMs.get() == 0L ||
            !wirelessBootstrapReleaseScheduled.compareAndSet(false, true)) return
        wirelessDiagnostic("post-transport config and AirPlay TCP are both present; USB Bluetooth release scheduled in ${WIRELESS_TCP_BT_RELEASE_DELAY_MILLIS}ms")
        scheduleWirelessBluetoothBootstrapRelease(generation, WIRELESS_TCP_BT_RELEASE_DELAY_MILLIS)
    }

    private fun scheduleWirelessBluetoothBootstrapRelease(generation: Int, delayMillis: Long) {
        startupTimer.schedule({
            if (closed || phase != Phase.WIRELESS || generation != wirelessGeneration.get() ||
                activeSession != null || wirelessActiveReported.get()) {
                wirelessDiagnostic("delayed USB Bluetooth release canceled: wireless state changed")
                return@schedule
            }
            // Issue #316: this fixed delay can fire in the middle of a long
            // RTSP handler — on the reporter's unit pair-setup took 18 s
            // while the release closed the bootstrap transport under it and
            // the control channel died with the request still unanswered.
            // A handler in flight is progress, not a stall: wait for it,
            // like the quiet-release path above does. If the handler truly
            // hangs, the session-recovery deadline still fails the session
            // and the state guard above cancels this release.
            val inFlight = wirelessAirPlayRequestsInFlight.get()
            if (inFlight > 0) {
                wirelessDiagnostic("delayed USB Bluetooth release deferred; RTSP handler still running inFlight=$inFlight")
                scheduleWirelessBluetoothBootstrapRelease(generation, WIRELESS_BOOTSTRAP_RELEASE_RECHECK_MILLIS)
                return@schedule
            }
            wirelessDiagnostic("releasing USB Bluetooth after post-transport AirPlay TCP; RTSP inFlight=${wirelessAirPlayRequestsInFlight.get()}")
            shutdownUsbBluetoothForStalledHandoff()
            closeBluetoothBootstrapTransport()
        }, delayMillis, TimeUnit.MILLISECONDS)
    }

    private fun wirelessDiagnostic(message: String) {
        runtime.debugLog(message)
    }

    private fun scheduleWirelessSessionRecovery(generation: Int, delayMillis: Long) {
        startupTimer.schedule({
            if (closed || phase != Phase.WIRELESS || generation != wirelessGeneration.get() ||
                activeSession != null || wirelessActiveReported.get()) return@schedule

            val elapsed = (SystemClock.elapsedRealtime() - wirelessTcpAcceptedAtMs.get()).coerceAtLeast(0L)
            val inFlight = wirelessAirPlayRequestsInFlight.get()
            if (inFlight > 0 && elapsed < WIRELESS_SESSION_RECOVERY_MAX_MILLIS) {
                wirelessDiagnostic("session recovery deferred; RTSP handler still running inFlight=$inFlight elapsedSinceTcpMs=$elapsed")
                scheduleWirelessSessionRecovery(generation, WIRELESS_SESSION_RECOVERY_RECHECK_MILLIS)
                return@schedule
            }
            wirelessDiagnostic("session recovery firing elapsedSinceTcpMs=$elapsed inFlight=$inFlight")
            runtime.fail(IOException("Wireless CarPlay session timed out waiting for RTSP after TCP accept"), generation)
        }, delayMillis, TimeUnit.MILLISECONDS)
    }

    fun onWirelessTunnelReady(generation: Int) {
        synchronized(wirelessResourceLock) {
            if (closed || phase != Phase.WIRELESS || generation != wirelessGeneration.get() ||
                wirelessFailureReported.get()) return
            wirelessTunnelReady.set(true)
        }
        wirelessConnectionProof.authenticated(generation)
        runtime.wirelessChain(9, "iAP2 tunnel ready (pairing/auth done)")
        runtime.debugLog("wireless iAP2 tunnel ready; handoffRequested=${wirelessHandoffRequested.get()}")
        maybeCompleteWirelessHandoff()
    }

    /** One owner releases Bluetooth, including when a rendered-video fallback gains a tunnel later. */
    fun maybeCompleteWirelessHandoff() {
        val generation = synchronized(wirelessResourceLock) {
            if (closed || phase != Phase.WIRELESS || wirelessFailureReported.get() ||
                !wirelessHandoffRequested.get() || !wirelessTunnelReady.get()) return
            val firstHandoff = wirelessActiveReported.compareAndSet(false, true)
            val promotesFallback = wirelessHandoffFellBack.compareAndSet(true, false)
            if (!firstHandoff && !promotesFallback) return
            wirelessGeneration.get()
        }
        Thread(
            {
                synchronized(wirelessResourceLock) {
                    // A queued completion must not close a replacement generation's bootstrap.
                    if (closed || phase != Phase.WIRELESS || generation != wirelessGeneration.get() ||
                        wirelessFailureReported.get() || !wirelessTunnelReady.get()) return@Thread
                    runtime.wirelessChain(10, "wireless handoff complete, Bluetooth bootstrap closing")
                    runtime.debugLog("wireless handoff ready; closing Bluetooth bootstrap transport")
                    closeBluetoothBootstrapTransport()
                    runtime.onStatus(CarPlayStatus.WirelessActive, generation)
                    // Issue #343: the session is now fully on Wi-Fi (tunnel ready,
                    // bootstrap transport closed by the app itself), so dropping the
                    // Bluetooth link cannot break the bootstrap anymore. With the
                    // experimental switch on, turn the head unit Bluetooth off to
                    // drop the phone's native Bluetooth link (the native call
                    // screen rides that link); it is turned back on at session end.
                    val handoffSession = activeSession
                    if (config.carplayAutoDisconnectBt && handoffSession != null) {
                        val adapter = runCatching { BluetoothAdapter.getDefaultAdapter() }.getOrNull()
                        if (adapter == null) {
                            runtime.debugLog("autoBtDisconnect=skipped (no Bluetooth adapter)")
                        } else if (!runCatching { adapter.isEnabled }.getOrDefault(false)) {
                            runtime.debugLog("autoBtDisconnect=skipped (adapter already off or unavailable)")
                        } else {
                            // Issue #343: prefer dropping just the HFP link (the
                            // native call screen rides it) over turning the whole
                            // adapter off; fall back to the adapter-off path when
                            // the HFP release is unavailable or unverified.
                            val hfpDevices = runCatching {
                                radio.connectedBluetoothDevices(adapter, BluetoothProfile.HEADSET, BluetoothHeadset::class.java)
                            }.getOrDefault(emptySet())
                            runtime.debugLog("autoBtDisconnect=hfpDevices=${hfpDevices.size}")
                            val hfpReleased = radio.releaseNativeBluetoothConnections(adapter, hfpDevices)
                            if (hfpReleased) {
                                runtime.debugLog("autoBtDisconnect=native-released (Honda DA+ / native phone link dropped, Bluetooth stays on)")
                            } else {
                                // HFP release can block while the session ends or the user changes power.
                                val disabled = handoffPower.disable(
                                    generation,
                                    request = {
                                        !closed && phase == Phase.WIRELESS && generation == wirelessGeneration.get() &&
                                            !wirelessFailureReported.get() && activeSession === handoffSession &&
                                            adapter.isEnabled && requestAdapterPower(adapter, false)
                                    },
                                    restore = {
                                        when (adapter.state) {
                                            BluetoothAdapter.STATE_ON, BluetoothAdapter.STATE_TURNING_ON -> true
                                            else -> requestAdapterPower(adapter, true)
                                        }
                                    },
                                )
                                runtime.debugLog(if (disabled) "autoBtDisconnect=disable requested" else "autoBtDisconnect=disable skipped or rejected")
                            }
                        }
                    }
                }
            },
            "xcertplay-wireless-handoff",
        ).apply {
            isDaemon = true
            start()
        }
    }

    fun keepBluetoothControlAlive(generation: Int): Boolean = synchronized(wirelessResourceLock) {
        !closed && phase == Phase.WIRELESS && generation == wirelessGeneration.get() &&
            !wirelessFailureReported.get() && activeSession != null &&
            wirelessConnectionProof.hasRenderedFrame(generation)
    }

    fun armWirelessHandoffWatchdog(generation: Int) {
        mainHandler.postDelayed(
            {
                if (
                    closed ||
                    phase != Phase.WIRELESS ||
                    generation != wirelessGeneration.get() ||
                    !wirelessHandoffRequested.get() ||
                    wirelessActiveReported.get()
                ) {
                    return@postDelayed
                }
                runtime.debugLog("wireless handoff timed out waiting for tunnel iAP2 readiness")
                Thread(
                    { handleWirelessHandoffTimeout(generation) },
                    "xcertplay-wireless-handoff-timeout",
                ).apply {
                    isDaemon = true
                    start()
                }
            },
            WIRELESS_HANDOFF_TIMEOUT_MILLIS,
        )
    }

    private fun handleWirelessHandoffTimeout(generation: Int) = synchronized(wirelessResourceLock) {
        if (closed || phase != Phase.WIRELESS || generation != wirelessGeneration.get() || wirelessFailureReported.get() ||
            !wirelessHandoffRequested.get() || wirelessActiveReported.get() || wirelessTunnelReady.get()) {
            return@synchronized
        }
        // Session establishment alone also occurs on black-screen failures. Only a rendered
        // frame proves that projection is usable when the optional tunneled control is absent.
        if (activeSession != null && wirelessConnectionProof.hasRenderedFrame(generation)) {
            if (!wirelessActiveReported.compareAndSet(false, true)) return@synchronized
            wirelessHandoffFellBack.set(true)
            // The Bluetooth link is the only iAP2 channel here. Closing it would stop NowPlaying,
            // route guidance and call updates for the rest of the session, so keep it until the
            // tunnel really takes over (see maybeCompleteWirelessHandoff).
            runtime.debugLog("wireless handoff fallback after rendered video; tunnel iAP2 unavailable; " +
                "preserving AirPlay and keeping the Bluetooth bootstrap for iAP2 control")
            runtime.onStatus(CarPlayStatus.WirelessActiveFallback, generation)
        } else {
            closeStack(generation)
            runtime.fail(IOException("Wireless CarPlay handoff timed out waiting for tunnel iAP2"), generation)
        }
    }

    fun closeBluetoothBootstrapTransport() {
        val activeCsm = csm
        csm = null
        if (activeCsm != null) runtime.teardown.closeBestEffort("wireless CSM") { activeCsm.close() }

        val activeStream = bluetoothStream
        bluetoothStream = null
        if (activeStream != null) runtime.teardown.closeBestEffort("wireless RFCOMM stream") { activeStream.close() }

        val activeSocket = bluetoothSocket
        bluetoothSocket = null
        if (activeSocket != null) runtime.teardown.closeBestEffort("wireless Bluetooth socket") { activeSocket.close() }
    }

    fun restoreHandoffBluetooth(generation: Int? = null) {
        when (handoffPower.restore(generation)) {
            true -> wirelessDiagnostic("autoBtDisconnect=restore accepted")
            false -> wirelessDiagnostic("autoBtDisconnect=restore rejected")
            null -> Unit
        }
    }


    companion object {
        private const val WIRELESS_HANDOFF_TIMEOUT_MILLIS = 45_000L
        private const val WIRELESS_BOOTSTRAP_RELEASE_QUIET_MILLIS = 2_500L
        private const val WIRELESS_BOOTSTRAP_RELEASE_RECHECK_MILLIS = 1_000L
        private const val WIRELESS_TCP_BT_RELEASE_DELAY_MILLIS = 1_000L
        private const val WIRELESS_SESSION_RECOVERY_INITIAL_MILLIS = 15_000L
        private const val WIRELESS_SESSION_RECOVERY_RECHECK_MILLIS = 5_000L
        private const val WIRELESS_SESSION_RECOVERY_MAX_MILLIS = 90_000L
    }
}
