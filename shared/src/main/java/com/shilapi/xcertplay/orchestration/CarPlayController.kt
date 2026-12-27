package com.shilapi.xcertplay.orchestration

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.shilapi.xcertplay.airplay.AirPlayConfig
import com.shilapi.xcertplay.airplay.AirPlayContact
import com.shilapi.xcertplay.airplay.AirPlayDeviceInfo
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import com.shilapi.xcertplay.airplay.AirPlayKnobState
import com.shilapi.xcertplay.airplay.AirPlayMediaHandler
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.airplay.ChainKind
import com.shilapi.xcertplay.airplay.ChainStageEvent
import com.shilapi.xcertplay.airplay.PairingStore
import com.shilapi.xcertplay.airplay.VideoInCar
import com.shilapi.xcertplay.airplay.VideoPlaybackDelivery
import com.shilapi.xcertplay.bluetooth.CarPlayBluetoothManager
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import com.shilapi.xcertplay.hud.BydNavigationOutputs
import com.shilapi.xcertplay.media.musicVolumeWarning
import com.shilapi.xcertplay.network.CarPlayVpnService
import com.shilapi.xcertplay.network.WifiScanPause
import com.shilapi.xcertplay.network.WirelessStartupException
import com.shilapi.xcertplay.network.WirelessStartupFailure
import com.shilapi.xcertplay.transport.Iap2LocationProvider
import com.shilapi.xcertplay.transport.Iap2WiredControlClient
import com.shilapi.xcertplay.transport.IphoneCarPlayConfiguration
import com.shilapi.xcertplay.transport.IphoneUsbException
import com.shilapi.xcertplay.transport.LockdownPairRecord
import com.shilapi.xcertplay.util.safeStackTrace
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

sealed class CarPlayStatus {
    data object DiscoveringMfi : CarPlayStatus()
    data object WaitingForMfi : CarPlayStatus()
    data object RequestingMfiPermission : CarPlayStatus()
    data object MfiReady : CarPlayStatus()
    data object StartingHotspot : CarPlayStatus()
    data class HotspotReady(
        val ssid: String,
        val band: String,
        val channel: Int,
        val bssid: String,
        val address: String,
        val backend: String,
    ) : CarPlayStatus()
    data object WaitingForPairedIphone : CarPlayStatus()
    data object ConnectingBluetooth : CarPlayStatus()
    data object RunningWireless : CarPlayStatus()
    data object WirelessActive : CarPlayStatus()
    data object WirelessActiveFallback : CarPlayStatus()
    data object DiscoveringIphone : CarPlayStatus()
    data object WaitingForIphone : CarPlayStatus()
    data object RequestingIphonePermission : CarPlayStatus()
    data object WaitingForReenumeration : CarPlayStatus()
    data object SelectingConfiguration : CarPlayStatus()
    data object OpeningDataPaths : CarPlayStatus()
    data object Pairing : CarPlayStatus()
    data object ConnectingControl : CarPlayStatus()
    data object AttachingNetwork : CarPlayStatus()
    data object RunningControl : CarPlayStatus()
    data object ControlEnded : CarPlayStatus()
    data class Failed(
        val message: String,
        val wifiResetRequired: Boolean = false,
        val startupFailure: WirelessStartupFailure? = null,
        val hotspotFailureCause: com.shilapi.xcertplay.network.HotspotFailureCause? = null,
    ) : CarPlayStatus()
}

internal fun isWirelessHandoffInProgress(
    handoffRequested: Boolean,
    tunnelActive: Boolean,
    sessionActive: Boolean,
    startSessionSent: Boolean = false,
): Boolean = handoffRequested || tunnelActive || sessionActive || startSessionSent

/**
 * Wires the complete wired or wireless CarPlay path: MFi coprocessor discovery, iPhone bring-up,
 * iAP2 control, transport setup, and the AirPlay media/input sessions.
 *
 * All blocking USB/I2C work runs on one worker executor. Status callbacks are delivered on the
 * main thread. This class is the integration seam only and is not evidence of hardware operation.
 */
class CarPlayController(
    context: Context,
    private val config: CarPlayRuntimeConfig,
    private val airPlayConfig: AirPlayConfig,
    private val identity: AirPlayIdentity,
    private val pairings: PairingStore,
    listener: AirPlaySessionListener,
    private val media: AirPlayMediaHandler,
    reportStatus: (CarPlayStatus) -> Unit,
    loadPairRecord: () -> LockdownPairRecord? = { null },
    savePairRecord: (LockdownPairRecord) -> Unit = {},
    clearPairRecord: () -> Unit = {},
    private val locationProvider: Iap2LocationProvider? = null,
    private val vehicleStatusProvider: com.shilapi.xcertplay.transport.VehicleStatusProvider? = null,
) : Closeable {
    init {
        require(!config.locationReportingEnabled || locationProvider != null) {
            "A location provider is required when location reporting is enabled"
        }
        WifiScanPause.restoreIfNeeded(context.applicationContext)
        BydNavigationOutputs.start(context.applicationContext)
        BydNavigationOutputs.setClusterStreamControl(::applyClusterUi)
    }

    internal enum class Phase { IDLE, MFI, WIRELESS, IPHONE, REENUMERATION, DATAPATHS, CONTROL }

    private val appContext = context.applicationContext
    private val diagnosticAttempt = diagnosticAttempts.incrementAndGet()
    private val diagnosticRun = AtomicInteger()
    private val usbManager: UsbManager? = if (isRealSdkAtLeast(Build.VERSION_CODES.M)) {
        context.getSystemService(UsbManager::class.java)
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.USB_SERVICE) as? UsbManager
    }
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val touchExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val tunnelExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lifecycleLock = Any()
    @Volatile private var uiListener: AirPlaySessionListener? = listener
    @Volatile private var uiStatusReporter: ((CarPlayStatus) -> Unit)? = reportStatus
    private val permissionGrant = AtomicBoolean(false)
    // Issue #305: the session object whose MainAudio Untake has already been
    // sent. An Untake makes the phone re-decide its streams; bursts of them
    // (audio-focus flapping during establishment re-fires the callers) leave
    // keyframe requests unanswered and the picture frozen, the same injury
    // #293 proved for a wireless Untake. At most one Untake per session is
    // meaningful anyway — nothing on this side takes MainAudio back in
    // between — so repeats are suppressed per session identity.
    @Volatile private var mainAudioUntakeSession: AirPlaySession? = null
    private val availabilityPollGeneration = AtomicInteger(0)
    private var permissionPollGeneration = 0
    private var lastReportedStatus: CarPlayStatus? = null

    @Volatile var onPhoneConnected: ((address: String, name: String?) -> Unit)? = null

    @Volatile private var closed = false
    @Volatile private var phase = Phase.IDLE
    @Volatile private var activeSession: AirPlaySession? = null
    @Volatile private var requestedDashboardUrl: String? = airPlayConfig.cluster?.initialUrl
    private val clusterUiLock = Any()
    private var clusterUiStream: Pair<AirPlaySession, Int>? = null
    private var clusterUiShown = true
    // Immutable snapshots keep accessibility key filtering away from the network-writing UI lock.
    @Volatile private var clusterUiVisibility: Pair<Pair<AirPlaySession, Int>, Boolean>? = null
    @Volatile private var dashboardMapOutputVisible = false
    private val dashboardMapEpoch = AtomicInteger()
    private val playbackStatus = com.shilapi.xcertplay.media.CarPlayPlaybackStatus()

    /** Told when the iPhone starts or stops playing media; may run on any thread. */
    @Volatile var playbackListener: ((Boolean) -> Unit)? = null

    /** Told when retained iPhone now-playing metadata changes; may run on any thread. */
    @Volatile var nowPlayingListener: ((com.shilapi.xcertplay.media.CarPlayNowPlaying) -> Unit)? = null

    /** Told when an iAP2 Now Playing artwork transfer completes; may run on the link worker. */
    @Volatile var artworkListener: ((Int, ByteArray) -> Unit)? = null

    /** Video in car; set before [start] to offer it to the iPhone (with AirPlayConfig.videoInCar). */
    @Volatile var videoListener: CarPlayVideoListener? = null
    @Volatile private var videoGate: VideoInCarGate? = null

    /** Answers the iPhone on a video in car remote control session; a network write, any thread. */
    fun sendVideoMessage(streamId: Long, message: Map<String, Any?>): Boolean =
        activeSession?.sendRemoteControlMessage(streamId, message) ?: false

    private val startupTimer = java.util.concurrent.ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "diplay-first-tcp-timeout").apply { isDaemon = true }
    }.apply { if (isRealSdkAtLeast(21)) removeOnCancelPolicy = true }
    @Volatile private var vpnService: CarPlayVpnService? = null
    @Volatile private var vpnBound = false
    private var vpnLatch = CountDownLatch(1)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            vpnService = (binder as CarPlayVpnService.LocalBinder).service
            vpnLatch.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            vpnService = null
            fail(IphoneUsbException.DeviceUnavailable("CarPlay VPN service disconnected"))
        }
    }

    private val sessionListener = object : AirPlaySessionListener {
        override fun onSessionActive(session: AirPlaySession) {
            if (closed || (config.transport == CarPlayTransport.WIRED && wired.wiredAborted)) return
            val replacement = activeSession !== session
            if (replacement) {
                BydNavigationOutputs.start(appContext)
                BydNavigationOutputs.carPlaySessionStarted()
                com.shilapi.xcertplay.glance.CarPlayGlance.setConnected(true)
                // The gear may have changed since /info.
                if (videoListener != null) {
                    val delivery = session.setVideoPlaybackAllowed(VideoInCar.allowed)
                    debugLog("video in car session allowed=${VideoInCar.allowed} delivery=$delivery")
                }
            }
            activeSession = session
            if (replacement) restoreDashboardContent(session)
            // Issue #95: wired first-TCP watchdog — a session only becomes active after the
            // iPhone opened the AirPlay TCP connection and completed the handshake.
            if (config.transport != CarPlayTransport.WIRELESS) {
                wired.sessionActive()
            }
            if (config.transport == CarPlayTransport.WIRELESS) {
                wirelessChain(12, "SUCCESS: AirPlay session active")
            }
            debugLog(
                "AirPlay session active controller=${session.controllerId ?: "unknown"} " +
                    "peer=${session.host}",
            )
            if (config.transport == CarPlayTransport.WIRELESS) {
                val output = runCatching {
                    @Suppress("DEPRECATION")
                    val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
                    if (audio == null) "audioManager=unavailable" else {
                        @Suppress("DEPRECATION")
                        "a2dpOn=${audio.isBluetoothA2dpOn} musicActive=${audio.isMusicActive} " +
                            "musicVolume=${audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)}/" +
                            "${audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)}"
                    }
                }.getOrElse { "audioDiagnostics=${it.javaClass.simpleName}" }
                debugLog("wireless audio route at AirPlay session start: $output; " +
                    "OEM A2DP/MCU source selection may differ from Android routing APIs")
                // Issue #88: near-zero STREAM_MUSIC volume is the most common "packets flow
                // but no sound" cause on head units; surface it loudly at session start.
                runCatching {
                    val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
                    musicVolumeWarning(audio)?.let { debugLog(it) }
                }
            }
            uiListener?.onSessionActive(session)
        }

        override fun onSessionEnded(session: AirPlaySession) {
            // A closing reader can report its end after a replacement session
            // is active. It must not clear that session's UI or playback state.
            if (activeSession !== session) return
            if (activeSession === session) {
                activeSession = null
                BydNavigationOutputs.endNow(preserveTurnOverlay = !closed && config.transport == CarPlayTransport.WIRELESS)
                com.shilapi.xcertplay.glance.CarPlayGlance.setConnected(false)
                videoListener?.onVideoSessionEnded()
                synchronized(playbackStatus) {
                    val wasPlaying = playbackStatus.playing
                    playbackStatus.clearAll()?.let { it to wasPlaying }
                }?.let { (cleared, wasPlaying) ->
                    nowPlayingListener?.invoke(cleared)
                    if (wasPlaying) playbackListener?.invoke(false)
                }
            }
            debugLog("AirPlay session ended peer=${session.host}")
            uiListener?.onSessionEnded(session)
        }

        override fun onTransportError(message: String) {
            debugLog("AirPlay transport error: $message")
            uiListener?.onTransportError(message)
        }

        override fun onDeviceInfo(session: AirPlaySession, info: AirPlayDeviceInfo) {
            debugLog(
                "AirPlay device info name=${info.name} deviceId=${info.deviceId} " +
                    "wifiMac=${info.wifiMac} model=${info.model}",
            )
            uiListener?.onDeviceInfo(session, info)
        }

        // The user tapped the car icon in CarPlay: show the head unit's own menu, like its Home button.
        // The session keeps running in the background, so returning to DiPlay resumes CarPlay.
        override fun onHostUiRequested(session: AirPlaySession) {
            debugLog("CarPlay requested the car UI; opening the head-unit home screen")
            runCatching {
                appContext.startActivity(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }.onFailure { debugLog("Car home screen could not open: ${it.javaClass.simpleName}") }
            uiListener?.onHostUiRequested(session)
        }

        override fun onRemoteControlMessage(session: AirPlaySession, streamId: Long, message: Map<String, Any?>) {
            if (activeSession === session) videoListener?.onVideoMessage(streamId, message)
        }

        override fun onVideoPlaybackUiRequested(session: AirPlaySession) {
            debugLog("CarPlay requested the car's video player")
            if (activeSession === session) videoListener?.onVideoUiRequested()
        }

        override fun onCommand(session: AirPlaySession, type: String, params: Map<String, Any?>) {
            val deviceId = params["deviceID"] as? String ?: params["deviceIdentifier"] as? String
            debugLog(
                "AirPlay command type=$type params=${params.keys.sorted().joinToString(",")} deviceId=${if (deviceId != null) "[address]" else "none"}",
            )
            if (config.transport == CarPlayTransport.WIRELESS && !closed && activeSession === session) {
                wireless.onCommand(type)
            }
            uiListener?.onCommand(session, type, params)
        }

        override fun onModesChanged(
            session: AirPlaySession,
            appStates: List<Map<String, Any?>>,
            resources: List<Map<String, Any?>>,
        ) {
            debugLog("AirPlay modesChanged appStates=$appStates resources=$resources")
            uiListener?.onModesChanged(session, appStates, resources)
        }

        override fun onDebugLog(message: String) {
            debugLog(message)
        }
    }

    /**
     * Narrower than the controller: transport workers can report progress and ask for
     * live session data, but cannot replace UI listeners or drive controller lifecycle.
     * Keep references to the original volatile slots, never snapshot a session on construction.
     */
    internal inner class TransportHost {
        val appContext = this@CarPlayController.appContext
        val config = this@CarPlayController.config
        val airPlayConfig = this@CarPlayController.airPlayConfig
        val identity = this@CarPlayController.identity
        val pairings = this@CarPlayController.pairings
        val media = this@CarPlayController.media
        val locationProvider = this@CarPlayController.locationProvider
        val vehicleStatusProvider = this@CarPlayController.vehicleStatusProvider
        val sessionListener: AirPlaySessionListener = this@CarPlayController.sessionListener
        val executor = this@CarPlayController.executor
        val mainHandler = this@CarPlayController.mainHandler
        val startupTimer = this@CarPlayController.startupTimer
        val teardown = this@CarPlayController.teardown
        val controllerLock: Any get() = this@CarPlayController
        val usbManager = this@CarPlayController.usbManager
        val permissionGrant = this@CarPlayController.permissionGrant
        val availabilityPollGeneration = this@CarPlayController.availabilityPollGeneration
        var permissionPollGeneration: Int
            get() = this@CarPlayController.permissionPollGeneration
            set(value) { this@CarPlayController.permissionPollGeneration = value }

        val closed get() = this@CarPlayController.closed
        val activeSession get() = this@CarPlayController.activeSession
        val vpnService get() = this@CarPlayController.vpnService
        val mfiSession get() = this@CarPlayController.mfi.session
        val uiListener get() = this@CarPlayController.uiListener
        var phase: Phase
            get() = this@CarPlayController.phase
            set(value) { this@CarPlayController.phase = value }

        fun newAttempt() { diagnosticRun.incrementAndGet() }
        fun requireUsbManager() = this@CarPlayController.requireUsbManager()
        fun scheduleAvailabilityPoll(phase: Phase, check: () -> Unit) =
            this@CarPlayController.scheduleAvailabilityPoll(phase, check)
        fun awaitVpnService() = this@CarPlayController.awaitVpnService()
        fun controlLoopTimeoutMillis() = this@CarPlayController.controlLoopTimeoutMillis()
        fun phoneConnected(address: String, name: String?) { onPhoneConnected?.invoke(address, name) }
        fun onRouteFrame(frame: com.shilapi.xcertplay.iap2.wire.Iap2Frame) =
            this@CarPlayController.onRouteFrame(frame)
        fun onArtworkTransfer(transfer: com.shilapi.xcertplay.transport.Iap2ArtworkTransfer) =
            this@CarPlayController.onArtworkTransfer(transfer)
        fun onStatus(status: CarPlayStatus, generation: Int? = null) =
            this@CarPlayController.onStatus(status, generation)
        fun fail(error: Throwable, generation: Int? = null) = this@CarPlayController.fail(error, generation)
        fun wiredChain(step: Int, message: String) = this@CarPlayController.wiredChain(step, message)
        fun wirelessChain(step: Int, message: String) = this@CarPlayController.wirelessChain(step, message)
        fun connectionDiagnostic(message: String) = this@CarPlayController.connectionDiagnostic(message)
        fun debugLog(message: String) = this@CarPlayController.debugLog(message)
        fun debugLog(message: String, error: Throwable) = this@CarPlayController.debugLog(message, error)
        fun diagnosticFailureClass(error: Throwable) = this@CarPlayController.diagnosticFailureClass(error)
        fun elapsedMillis(startedNanos: Long) = this@CarPlayController.elapsedMillis(startedNanos)
    }

    private val teardown = ControllerTeardown(::connectionDiagnostic, ::debugLog, ::debugLog)
    private val transportHost = TransportHost()
    private val mfi = CarPlayMfiAuthenticator(transportHost, ::hasRequiredUsbService, ::startPhone)
    private val wired: WiredCarPlayConnection =
        WiredCarPlayConnection(transportHost, loadPairRecord, savePairRecord, clearPairRecord)
    private val wireless: WirelessCarPlayConnection = WirelessCarPlayConnection(transportHost, tunnelExecutor)

    fun currentAppStates(): List<Map<String, Any?>> = activeSession?.currentAppStates() ?: emptyList()

    fun changeModes(
        appStates: List<Map<String, Any?>> = emptyList(),
        resources: List<Map<String, Any?>> = emptyList(),
    ): Boolean {
        val session = activeSession ?: return false
        val params = linkedMapOf<String, Any?>()
        if (appStates.isNotEmpty()) params["appStates"] = appStates
        if (resources.isNotEmpty()) params["resources"] = resources
        return session.sendCommand(linkedMapOf(
            "type" to "changeModes",
            "params" to params,
        ))
    }

    /**
     * Yields MainAudio ownership back to iPhone (transferType=Untake) and reclaims Screen ownership
     * via CarPlay changeModes (transferType=Take).
     * Used when returning from native head unit media/radio or on audio focus recovery.
     */
    fun takeMainAudioAndScreen(): Boolean {
        val session = activeSession ?: return false
        if (config.transport == CarPlayTransport.WIRELESS) {
            debugLog("skipped resume changeModes for wireless session; retaining negotiated Screen and MainAudio ownership")
            return false
        }
        if (mainAudioUntakeSession === session) {
            // Issue #305: this session already yielded MainAudio once; the
            // video-recovery callers of this function need the Screen Take,
            // not a second Untake (see the field note).
            debugLog("requesting CarPlay Screen (Take) via changeModes; MainAudio Untake already sent for this session")
            return changeModes(
                resources = listOf(linkedMapOf("resourceID" to 1, "transferType" to 1)),
            )
        }
        val resources = listOf(
            linkedMapOf("resourceID" to 1, "transferType" to 1), // Take Screen
            linkedMapOf("resourceID" to 2, "transferType" to 2), // Untake MainAudio
        )
        debugLog("requesting CarPlay MainAudio (Untake) and Screen (Take) via changeModes")
        val sent = changeModes(resources = resources)
        if (sent) mainAudioUntakeSession = session
        return sent
    }

    /**
     * Yields MainAudio ownership back to iPhone via CarPlay changeModes (transferType=Untake).
     * In CarPlay protocol, transferType=1 (Take) means the accessory seizes the resource; sending
     * transferType=2 (Untake) instructs iOS to resume streaming audio over CarPlay.
     */
    fun takeMainAudio(): Boolean {
        val session = activeSession ?: return false
        // Issue #293: like takeMainAudioAndScreen(), a MainAudio Untake on a wireless
        // session makes the phone end the screen stream and close the session (seen
        // ~4 ms after the request, right after a touch, on two head units). The untake
        // exists for wired sessions returning to native media; wireless keeps ownership.
        if (config.transport == CarPlayTransport.WIRELESS) {
            debugLog("skipped MainAudio changeModes for wireless session; retaining negotiated MainAudio ownership")
            return false
        }
        // Issue #305: suppress Untake repeats within the same session (see
        // the field note) — the audio-focus listener and the touch reclaim
        // can otherwise fire several inside seconds while a session is
        // still establishing.
        if (mainAudioUntakeSession === session) {
            debugLog("skipped MainAudio changeModes; Untake already sent for this session")
            return false
        }
        val resources = listOf(
            linkedMapOf("resourceID" to 2, "transferType" to 2), // Untake MainAudio (iPhone outputs audio)
        )
        debugLog("requesting CarPlay MainAudio via changeModes (transferType=Untake)")
        val sent = changeModes(resources = resources)
        if (sent) mainAudioUntakeSession = session
        return sent
    }

    fun attachUi(
        listener: AirPlaySessionListener,
        reportStatus: (CarPlayStatus) -> Unit,
    ) {
        uiListener = listener
        uiStatusReporter = reportStatus
        mainHandler.post {
            if (uiListener === listener) lastReportedStatus?.let(reportStatus)
        }
    }

    fun isClosed(): Boolean = closed

    /** Nonblocking identity for wheel controls: only an unclosed phone with an accepted primary stream. */
    fun activeAirPlaySessionToken(): Any? {
        if (closed) return null
        val session = activeSession ?: return null
        val token = session.mainScreenSessionToken() ?: return null
        return token.takeIf { !closed && activeSession === session && session.mainScreenSessionToken() === token }
    }

    fun hasActiveAirPlayAttachment(): Boolean = synchronized(lifecycleLock) {
        !closed && vpnService?.isAttached() == true
    }

    fun start() {
        synchronized(this) {
            if (closed) return
        }
        connectionDiagnostic("start transport=${config.transport}")
        if (!hasRequiredUsbService()) return
        videoListener?.let { listener ->
            videoGate = VideoInCarGate(
                readParked = listener::readParked,
                onChanged = { allowed ->
                    val delivery = activeSession?.setVideoPlaybackAllowed(allowed)
                        ?: VideoPlaybackDelivery.QUEUED
                    debugLog("video in car allowed=$allowed delivery=$delivery")
                    listener.onVideoAllowedChanged(allowed)
                },
                onObserved = { parked ->
                    debugLog("video in car gear=${when (parked) { true -> "P"; false -> "not-P"; null -> "unknown" }}")
                },
            ).also { it.start() }
        }
        if (config.transport == CarPlayTransport.WIRED) {
            runCatching { CarPlayBluetoothManager.get(appContext).disable() }
            wired.registerReceivers()
        }
        mfi.start()
    }

    /** Reopens the CH341/MFi path without restarting the app. */
    fun reconnectMfi() = synchronized(lifecycleLock) {
        if (closed) return
        mfi.closeSession()
        mfi.start()
    }

    /** Re-runs iPhone discovery/bring-up using the already-open MFi session. */
    fun reconnectIphone() = synchronized(lifecycleLock) {
        if (closed) return
        if (mfi.session == null) {
            mfi.start()
        } else if (config.transport == CarPlayTransport.WIRELESS) {
            wireless.restartWireless()
        } else {
            wired.startIphone()
        }
    }

    /** Returns true if this wired controller is waiting for an iPhone to be plugged in or reconnected. */
    fun isWiredWaitingForIphone(): Boolean =
        config.transport == CarPlayTransport.WIRED && !closed && (phase == Phase.IPHONE || wired.wiredAborted)

    fun sendTouch(contacts: List<AirPlayContact>): Boolean {
        if (closed) return false
        val session = activeSession ?: return false
        return try {
            touchExecutor.execute { session.sendTouch(contacts) }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Moves CarPlay on the main screen to its declared view area [index], for example another dock edge. */
    fun showViewArea(index: Int): Boolean {
        if (closed) return false
        val session = activeSession ?: return false
        val token = session.mainScreenSessionToken() ?: return false
        return try {
            touchExecutor.execute {
                if (!closed && activeSession === session && session.mainScreenSessionToken() === token) {
                    debugLog("View area $index sent=${session.showViewArea(index)}")
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Sends a CarPlay knob/touchpad movement or button state through the AirPlay HID channel. */
    fun sendKnob(state: AirPlayKnobState, momentary: Boolean = true): Boolean {
        if (closed) return false
        val session = activeSession ?: return false
        val token = session.mainScreenSessionToken() ?: return false
        if (closed || activeSession !== session) return false
        return try {
            touchExecutor.execute {
                if (!closed && activeSession === session && session.mainScreenSessionToken() === token) {
                    session.sendKnob(state, momentary)
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Sends one CarPlay media-button press (an [com.shilapi.xcertplay.airplay.AirPlayHid] media index). */
    /** The host reports its physical cluster surface independently of the centre-map pause policy. */
    fun setDashboardMapOutputVisible(visible: Boolean) {
        val next = visible && !closed
        if (dashboardMapOutputVisible == next) return
        dashboardMapOutputVisible = next
        dashboardMapEpoch.incrementAndGet()
    }

    /** Immutable stream geometry retained when a new host adopts this background controller. */
    fun configuredClusterSize(): Pair<Int, Int>? = airPlayConfig.cluster?.let { it.widthPixels to it.heightPixels }

    /** A visible physical map and its session/stream generation; null for a paused/virtual/turn-card route. */
    fun dashboardMapRoute(): Any? {
        val session = activeSession ?: return null
        val content = session.clusterContentRoute() ?: return null
        val stream = content.first
        val route = session to stream
        val visibility = clusterUiVisibility
        val shown = visibility?.takeIf { it.first == route }?.second ?: true
        if (!DashboardMapEligibility.permits(content.second,
                dashboardMapOutputVisible, stream, shown, closed)) return null
        return Triple(session, stream, dashboardMapEpoch.get() to content.third)
    }

    /** Whether the wheel can currently control the visible dashboard map. */
    fun dashboardMapStreaming(): Boolean = dashboardMapRoute() != null

    /** One zoom step for the dashboard map, as the car's own zoom controls send it. */
    fun zoomDashboardMap(zoomIn: Boolean): Boolean {
        val route = dashboardMapRoute() ?: return false
        val session = activeSession ?: return false
        return try {
            touchExecutor.execute {
                if (activeSession === session && dashboardMapRoute() == route) session.changeMapZoomLevel(zoomIn)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Opens Siri on the iPhone, as the car's voice button does in CarPlay. */
    fun requestSiri(): Boolean {
        if (closed) return false
        val session = activeSession ?: return false
        return try {
            touchExecutor.execute { session.invokeSiri() }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Answers the ringing call on the iPhone (telephony Hook Switch), as the wheel's call button does. */
    fun answerCall(): Boolean = sendTelephony(TELEPHONY_HOOK_SWITCH)

    /** Ends the current call or declines the ringing one (telephony Drop). */
    fun endCall(): Boolean = sendTelephony(TELEPHONY_DROP)

    private fun sendTelephony(index: Int): Boolean {
        if (closed) return false
        val session = activeSession ?: return false
        return try {
            touchExecutor.execute { session.sendTelephony(index) }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun sendMediaButton(index: Int): Boolean {
        if (closed) return false
        val session = activeSession ?: return false
        return try {
            touchExecutor.execute { session.sendMedia(index) }
            true
        } catch (_: Exception) {
            false
        }
    }

    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
            dashboardMapOutputVisible = false
        }
        wireless.stopWatchdog()
        startupTimer.shutdownNow()
        wireless.cancelHotspotStartup()
        val teardownStarted = System.nanoTime()
        connectionDiagnostic("teardown begin transport=${config.transport}")
        videoGate?.close()
        BydNavigationOutputs.endNow()
        com.shilapi.xcertplay.glance.CarPlayGlance.setConnected(false)
        BydNavigationOutputs.clearClusterStreamControl(::applyClusterUi)
        closeReceivers()
        availabilityPollGeneration.incrementAndGet()
        wireless.invalidate()
        permissionPollGeneration += 1
        touchExecutor.shutdownNow()
        tunnelExecutor.shutdownNow()
        val service = vpnService
        val closeWired = wired.finalCleanup(service)
        unbindVpn()
        teardown.finish(executor, teardownStarted) {
            if (config.transport == CarPlayTransport.WIRELESS) wireless.close(service)
            closeWired()
            mfi.closeForTeardown(teardown)
            wireless.clearEndpoint()
            teardown.closeBestEffort("location provider") { locationProvider?.close() }
        }
    }

    /**
     * Switches what the dashboard shows to another of the iPhone's cluster contents without reconnecting;
     * a paused map stays paused and comes back with the new content. Completion reports delivery
     * or a retained paused selection; the settings UI can reconnect when delivery fails.
     */
    fun showDashboardContent(url: String, onComplete: (Boolean) -> Unit) {
        val session = activeSession
        val stream = session?.clusterStream ?: 0
        if (closed || session == null || stream <= 0) {
            onComplete(false)
            return
        }
        try {
            touchExecutor.execute {
                val sent = synchronized(clusterUiLock) {
                    if (closed || activeSession !== session || session.clusterStream != stream) {
                        return@synchronized false
                    }
                    // A cluster stream DiPlay has not paused yet starts with the map drawn.
                    val shown = clusterUiShown || clusterUiStream != session to stream
                    val delivered = session.setClusterUrl(url, send = shown)
                    val sent = delivered && !closed && activeSession === session && session.clusterStream == stream
                    // The wheel zoom follows what the dashboard shows now, so zoom mode starts over.
                    if (sent) {
                        requestedDashboardUrl = url
                        dashboardMapEpoch.incrementAndGet()
                    }
                    debugLog("Dashboard content: $url sent=$sent")
                    sent
                }
                onComplete(sent)
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            onComplete(false)
        }
    }

    /** A new phone inherits the last accepted selection; all command work stays off its listener. */
    private fun restoreDashboardContent(session: AirPlaySession) {
        try {
            touchExecutor.execute {
                synchronized(clusterUiLock) {
                    if (closed || activeSession !== session) return@synchronized
                    val url = requestedDashboardUrl ?: return@synchronized
                    val stream = session.clusterStream
                    val shown = clusterUiShown || clusterUiStream != session to stream
                    val restored = session.restoreClusterUrl(url, send = shown)
                    if (restored && !closed && activeSession === session && session.clusterStream == stream && stream > 0) {
                        dashboardMapEpoch.incrementAndGet()
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Closing the controller also discards the pending restore.
        }
    }

    // Each new cluster stream starts with the map drawn (its initialURL); send only real changes.
    private fun applyClusterUi(shown: Boolean) = synchronized(clusterUiLock) {
        val session = activeSession ?: return@synchronized
        val stream = session.clusterStream.takeIf { it > 0 } ?: return@synchronized
        if (clusterUiStream != session to stream) {
            clusterUiStream = session to stream
            clusterUiShown = true
            clusterUiVisibility = (session to stream) to true
        }
        if (shown == clusterUiShown && (!shown || session.clusterUrl() != null)) return@synchronized
        if (session.setClusterUiShown(shown)) {
            clusterUiShown = shown
            clusterUiVisibility = (session to stream) to shown
            dashboardMapEpoch.incrementAndGet()
            debugLog("Cluster map: ${if (shown) "showUI, the cluster shows the map" else "stopUI, the cluster hides the map"}")
        }
    }

    /** Waits for USB, iAP2, MFi and VPN teardown; intended for a non-main lifecycle thread. */
    fun awaitClosed(timeoutMillis: Long): Boolean = teardown.awaitClosed(timeoutMillis)

    // HUD (SOME/IP) and cluster (AMap broadcast) keep separate state so one failing cannot stall the other.
    private fun onRouteFrame(frame: com.shilapi.xcertplay.iap2.wire.Iap2Frame) {
        BydNavigationOutputs.onFrame(frame)
        com.shilapi.xcertplay.glance.CarPlayGlance.onFrame(frame)
        synchronized(playbackStatus) {
            val previousPlaying = playbackStatus.playing
            playbackStatus.acceptUpdate(frame)?.let { it to (it.playing != previousPlaying) }
        }?.let { (update, playingChanged) ->
            nowPlayingListener?.invoke(update)
            if (playingChanged) playbackListener?.invoke(update.playing)
        }
    }

    private fun onArtworkTransfer(transfer: com.shilapi.xcertplay.transport.Iap2ArtworkTransfer) {
        debugLog("iap2 artwork transfer id=0x${transfer.id.toString(16)} bytes=${transfer.bytes.size}")
        artworkListener?.invoke(transfer.id, transfer.bytes)
    }

    private fun startMfi() = mfi.start()

    private fun startPhone() {
        if (config.locationReportingEnabled) {
            val started = try {
                locationProvider?.start() == true
            } catch (error: Throwable) {
                Log.w(
                    IphoneCarPlayConfiguration.TAG,
                    "Could not prewarm the Android location provider",
                    error,
                )
                false
            }
            debugLog("location provider prewarmed=$started")
        }
        if (config.transport == CarPlayTransport.WIRELESS) {
            wireless.startWireless()
        } else {
            wired.startIphone()
        }
    }

    private fun scheduleAvailabilityPoll(phase: Phase, check: () -> Unit) {
        val generation = availabilityPollGeneration.get()
        mainHandler.postDelayed(
            {
                if (
                    !closed &&
                    this.phase == phase &&
                    generation == availabilityPollGeneration.get()
                ) {
                    check()
                }
            },
            DEVICE_AVAILABILITY_POLL_INTERVAL_MILLIS,
        )
    }

    private fun controlLoopTimeoutMillis(): Long = when {
        config.transport == CarPlayTransport.WIRED -> Iap2WiredControlClient.NO_TIMEOUT_MILLIS
        config.locationReportingEnabled -> LOCATION_CONTROL_LOOP_TIMEOUT_MILLIS
        // Identification/authentication remain bounded. The bootstrap loop can extend this
        // deadline only once this generation has actually rendered a CarPlay frame.
        else -> CONTROL_LOOP_TIMEOUT_MILLIS
    }

    private fun awaitVpnService(): CarPlayVpnService? {
        vpnService?.let { return it }
        bindVpn()
        return try {
            if (vpnLatch.await(VPN_CONNECT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) vpnService else null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        }
    }

    private fun bindVpn() {
        if (vpnBound) return
        // A failed earlier bind may have counted down the previous latch. Reset it
        // before each new bind or a reconnect can observe a stale completed latch.
        vpnLatch = CountDownLatch(1)
        vpnBound = true
        try {
            val intent = Intent(appContext, CarPlayVpnService::class.java)
            if (!appContext.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)) {
                vpnBound = false
                vpnLatch.countDown()
            }
        } catch (_: Throwable) {
            vpnBound = false
            vpnLatch.countDown()
        }
    }

    private fun unbindVpn() {
        if (!vpnBound) return
        vpnBound = false
        try {
            appContext.unbindService(serviceConnection)
        } catch (_: Exception) {
            // The service may have already been unbound.
        }
        vpnService = null
    }

    private fun closeReceivers() {
        wired.closeReceivers()
        mfi.closeReceivers()
    }

    private fun requireUsbManager(): UsbManager =
        usbManager ?: throw IOException("USB service is unavailable on this device")

    private fun hasRequiredUsbService(): Boolean {
        if (usbManager != null ||
            config.transport != CarPlayTransport.WIRED && config.mfiTarget != MfiTarget.USB_CH341) return true
        fail(IOException("USB service is unavailable on this device"))
        return false
    }

    private fun fail(error: Throwable, generation: Int? = null) {
        wireless.reportFailure(generation) { currentGeneration ->
            val seenCauses = HashSet<Throwable>()
            val causes = generateSequence(error) { it.cause }
                .takeWhile { seenCauses.add(it) }
                .toList()
            val startupError = causes.filterIsInstance<WirelessStartupException>().firstOrNull()
            onStatus(CarPlayStatus.Failed(error.message ?: error.javaClass.simpleName,
                causes.any { it is com.shilapi.xcertplay.network.P2pResetRequiredException },
                startupError?.reason,
                startupError?.knownCause),
                currentGeneration)
        }
    }

    /**
     * T3 有线全链路打点：从 USB 到 AirPlay 会话共 16 步，统一前缀方便 grep。
     * 哪一步没出现，下一步就不会来，直接定位断点。
     */
    private fun wiredChain(step: Int, message: String) {
        val line = "WIRED-CHAIN [$step/16] $message"
        debugLog(line)
        emitChainStage(ChainKind.WIRED, step, line)
    }

    /**
     * 无线全链路打点：从蓝牙到 AirPlay 会话共 12 步，统一前缀方便 grep。
     */
    private fun wirelessChain(step: Int, message: String) {
        val line = "WIRELESS-CHAIN [$step/12] $message"
        debugLog(line)
        emitChainStage(ChainKind.WIRELESS, step, line)
    }

    /** Stage events are diagnostics only: a listener failure must never disturb the chain. */
    private fun emitChainStage(kind: ChainKind, step: Int, rawLine: String) {
        runCatching {
            uiListener?.onChainStage(ChainStageEvent(kind, step, SystemClock.elapsedRealtime(), rawLine))
        }
    }

    private fun debugLog(message: String) {
        Log.i(IphoneCarPlayConfiguration.TAG, message)
        try {
            uiListener?.onDebugLog(message)
        } catch (error: Exception) {
            Log.w(IphoneCarPlayConfiguration.TAG, "debug log callback failed", error)
        }
    }

    private fun connectionDiagnostic(message: String) {
        try {
            // The redactor reserves "PHONE " for private phone-side log captures.
            val diagnosticPhase = if (phase == Phase.IPHONE) "USB_DISCOVERY" else phase.name
            debugLog("$CONNECTION_DIAGNOSTIC_PREFIX attempt=$diagnosticAttempt run=${diagnosticRun.get()} phase=$diagnosticPhase $message")
        } catch (_: Exception) {
            // Optional diagnostics must not change transport or shutdown behavior.
        }
    }

    private fun diagnosticFailureClass(error: Throwable): String =
        error.javaClass.simpleName.take(80).replace(Regex("[^A-Za-z0-9_$]"), "?")

    private fun elapsedMillis(startedNanos: Long): Long =
        ((System.nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(0)

    private fun debugLog(message: String, error: Throwable) {
        val safeTrace = runCatching { error.safeStackTrace(maxCauses = 4, maxFramesPerCause = 30) }.getOrNull()
        if (safeTrace != null) {
            Log.w(IphoneCarPlayConfiguration.TAG, "$message: ${describeThrowable(error)}\n$safeTrace")
        } else {
            Log.w(IphoneCarPlayConfiguration.TAG, "$message: ${describeThrowable(error)}")
        }
        try {
            uiListener?.onDebugLog("$message: ${describeThrowable(error)}")
        } catch (callbackError: Exception) {
            Log.w(IphoneCarPlayConfiguration.TAG, "debug log callback failed", callbackError)
        }
    }

    /**
     * Renders a throwable and its cause chain with the top stack frame of each, so failures that
     * are wrapped (e.g. "USBMUX read failed" hiding the real cause) are diagnosable from the session
     * log alone, without logcat. Bounded in depth; the redactor still runs on the result.
     */
    private fun describeThrowable(error: Throwable): String {
        val builder = StringBuilder()
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 5) {
            if (depth > 0) builder.append(" <- ")
            builder.append(current.javaClass.simpleName)
            current.message?.let { builder.append(": ").append(it) }
            current.stackTrace.firstOrNull()?.let { frame ->
                builder.append(" @ ").append(frame.className.substringAfterLast('.'))
                    .append('.').append(frame.methodName)
                    .append('(').append(frame.fileName).append(':').append(frame.lineNumber).append(')')
            }
            current = current.cause
            depth++
        }
        return builder.toString()
    }

    private fun onStatus(status: CarPlayStatus, generation: Int? = null) {
        if (closed) return
        mainHandler.post {
            if (!closed && (generation == null || wireless.isCurrent(generation)) && status != lastReportedStatus) {
                lastReportedStatus = status
                connectionDiagnostic("stage=${status.javaClass.simpleName}")
                uiListener?.onDebugLog(status.debugLogMessage())
                uiStatusReporter?.invoke(status)
            }
        }
    }

    private fun CarPlayStatus.debugLogMessage(): String = when (this) {
        CarPlayStatus.DiscoveringMfi ->
            "STEP mfi/start: preparing the configured MFi authentication provider"
        CarPlayStatus.WaitingForMfi ->
            "STEP mfi/wait: MFi coprocessor not present; polling"
        CarPlayStatus.RequestingMfiPermission ->
            "STEP mfi/permission: requesting CH341 USB access"
        CarPlayStatus.MfiReady ->
            "STEP mfi/ready: MFi authentication provider is ready"
        CarPlayStatus.StartingHotspot ->
            "STEP wifi/ap: starting the wireless CarPlay access point"
        is CarPlayStatus.HotspotReady ->
            "STEP wifi/ap-ready: backend=$backend ap-network=[configured] band=$band " +
                "channel=$channel bssid=$bssid address=$address"
        CarPlayStatus.WaitingForPairedIphone ->
            "STEP bt/select: waiting for a paired or connected iPhone"
        CarPlayStatus.ConnectingBluetooth ->
            "STEP bt/rfcomm: connecting to the iPhone iAP2 RFCOMM service"
        CarPlayStatus.RunningWireless ->
            "STEP iap2/wireless: Bluetooth control loop running"
        CarPlayStatus.WirelessActive ->
            "STEP handoff/complete: tunnel iAP2 ready; Bluetooth bootstrap released"
        CarPlayStatus.WirelessActiveFallback ->
            "STEP handoff/fallback: rendered video preserved; tunnel iAP2 unavailable; Bluetooth bootstrap preserved"
        CarPlayStatus.DiscoveringIphone ->
            "STEP usb/discover: searching for an iPhone USB device"
        CarPlayStatus.WaitingForIphone ->
            "STEP usb/wait: iPhone USB device not present; polling"
        CarPlayStatus.RequestingIphonePermission ->
            "STEP usb/permission: requesting USB access to the iPhone"
        CarPlayStatus.WaitingForReenumeration ->
            "STEP usb/reenum: waiting for the CarPlay USB configuration"
        CarPlayStatus.SelectingConfiguration ->
            "STEP usb/config: selecting the iPhone CarPlay configuration"
        CarPlayStatus.OpeningDataPaths ->
            "STEP usb/data: opening iAP2 and NCM USB data paths"
        CarPlayStatus.Pairing ->
            "STEP lockdown/pair: loading or creating the pairing record"
        CarPlayStatus.ConnectingControl ->
            "STEP lockdown/carkit: opening com.apple.carkit.service"
        CarPlayStatus.AttachingNetwork ->
            "STEP network/attach: attaching the AirPlay network transport"
        CarPlayStatus.RunningControl ->
            "STEP iap2/wired: wired iAP2 control loop running"
        CarPlayStatus.ControlEnded ->
            "STEP control/end: the control window ended"
        is CarPlayStatus.Failed ->
            "ERROR $message"
    }

    companion object {
        const val CONNECTION_DIAGNOSTIC_PREFIX = "CONNECTION_DIAGNOSTIC"
        // Indices in the telephony HID report (AirPlayHid.telephonyDescriptor).
        private const val TELEPHONY_HOOK_SWITCH = 1
        private const val TELEPHONY_DROP = 3
        private val diagnosticAttempts = AtomicInteger()
        private const val VPN_CONNECT_TIMEOUT_MILLIS = 10_000L
        private const val CONTROL_LOOP_TIMEOUT_MILLIS = 5 * 60_000L
        private const val LOCATION_CONTROL_LOOP_TIMEOUT_MILLIS = 24 * 60 * 60 * 1_000L
        private const val DEVICE_AVAILABILITY_POLL_INTERVAL_MILLIS = 2_000L
    }
}
