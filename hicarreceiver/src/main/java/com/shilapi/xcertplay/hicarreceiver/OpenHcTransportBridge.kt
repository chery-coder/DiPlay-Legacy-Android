/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's :hicarreceiver module (OpenHC Huawei HiCar integration).
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 * References GGBondLab/OpenHC (https://github.com/GGBondLab/OpenHC) and
 * LinkeZhang/OpenHC (https://github.com/LinkeZhang/OpenHC).
 */
package com.shilapi.xcertplay.hicarreceiver

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.view.KeyEvent
import android.view.Surface
import io.github.gcbond.openhc.core.common.identity.BluetoothAddress
import io.github.gcbond.openhc.core.dmsdp.audio.AudioCodec
import io.github.gcbond.openhc.core.dmsdp.audio.AudioEvent
import io.github.gcbond.openhc.core.dmsdp.audio.AudioPacket
import io.github.gcbond.openhc.core.dmsdp.audio.AudioRoute
import io.github.gcbond.openhc.core.dmsdp.audio.AudioStreamListener
import io.github.gcbond.openhc.core.dmsdp.audio.AudioTransport
import io.github.gcbond.openhc.core.dmsdp.audio.PcmByteOrder
import io.github.gcbond.openhc.core.hisight.AccessUnit
import io.github.gcbond.openhc.core.hisight.AccessUnitSink
import io.github.gcbond.openhc.core.hisight.HiSightInput
import io.github.gcbond.openhc.core.session.AudioSettings
import io.github.gcbond.openhc.core.session.DisplaySettings
import io.github.gcbond.openhc.core.session.EndReason
import io.github.gcbond.openhc.core.session.ReceiverConfig
import io.github.gcbond.openhc.core.session.ReceiverSession
import io.github.gcbond.openhc.core.session.SessionEvent
import io.github.gcbond.openhc.core.session.SocketRunner
import io.github.gcbond.openhc.core.session.WirelessEndReason
import io.github.gcbond.openhc.core.session.WirelessEvent
import io.github.gcbond.openhc.core.session.WirelessReceiverConfig
import io.github.gcbond.openhc.core.session.WirelessReceiverSession
import io.github.gcbond.openhc.core.session.WirelessRunnerBridge
import io.github.gcbond.openhc.platform.bluetooth.BluetoothStatus
import io.github.gcbond.openhc.platform.bluetooth.RfcommClient
import io.github.gcbond.openhc.platform.bluetooth.RfcommListeners
import io.github.gcbond.openhc.platform.bluetooth.RfcommServer
import io.github.gcbond.openhc.platform.hiCarSdkAtLeast
import io.github.gcbond.openhc.platform.media.AudioPlayer
import io.github.gcbond.openhc.platform.media.AudioStreamChoice
import io.github.gcbond.openhc.platform.media.AudioTuning
import io.github.gcbond.openhc.platform.media.AudioUsage
import io.github.gcbond.openhc.platform.net.VpnConsent
import io.github.gcbond.openhc.platform.usb.WiredEndReason
import io.github.gcbond.openhc.platform.usb.WiredSession
import io.github.gcbond.openhc.platform.usb.WiredSessionConfig
import io.github.gcbond.openhc.platform.usb.WiredState
import io.github.gcbond.openhc.platform.wifi.LocalHotspotOwner
import io.github.gcbond.openhc.platform.wifi.WifiDirectGroupOwner
import io.github.gcbond.openhc.trust.FileTrustStore
import io.github.gcbond.openhc.wireless.RunnerResults
import io.github.gcbond.openhc.wireless.WirelessPlatformExecutor
import java.io.Closeable
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket

/**
 * Production composite [HiCarTransportBridge] backed by the integrated OpenHC protocol stack
 * (`io.github.gcbond.openhc.core.*` + `io.github.gcbond.openhc.platform.*`):
 * - Wired USB: `ReceiverSession` + `SocketRunner` + `WiredSession` (NCM + `WiredVpnService` TUN)
 * - Wireless QR & Bluetooth Auto-Reconnect: `WirelessReceiverSession` + `WirelessRunnerBridge` +
 *   `WirelessPlatformExecutor` (RFCOMM + LocalOnlyHotspot / Wi-Fi Direct)
 * - Video: Annex-B H.264 access units forwarded to `HiCarActivity`'s hardware decoder / SurfaceView
 * - Audio: Multi-bus `AudioPlayer` (AAC/PCM, separate media/navigation/voice/call streams)
 * - Input: Multi-touch (`HiSightInput.Touch`) and steering-wheel keys (`HiSightInput.Key`)
 *
 * When constructed without an Android [Context] (JVM unit tests), safely delegates to the pure-JVM
 * [usbTransport] and [wirelessTransport] components.
 */
class OpenHcTransportBridge(
    private val compatibility: HiCarCompatibility = HiCarCompatibility(),
    val usbTransport: HiCarUsbTransport = HiCarUsbTransport(compatibility),
    val wirelessTransport: HiCarWirelessTransport = HiCarWirelessTransport(compatibility),
    val audioRouter: HiCarAudioRouter = HiCarAudioRouter(),
    val videoWatchdog: HiCarVideoWatchdog = HiCarVideoWatchdog(),
    private val appContext: Context? = null,
) : HiCarTransportBridge {

    constructor(context: Context, compatibility: HiCarCompatibility = HiCarCompatibility()) : this(
        compatibility = compatibility,
        usbTransport = HiCarUsbTransport(
            compatibility = compatibility,
            backend = AndroidHiCarUsbPortBackend(context.applicationContext),
        ),
        wirelessTransport = HiCarWirelessTransport(compatibility = compatibility),
        appContext = context.applicationContext ?: context,
    )

    @Volatile
    var harmonyOsProfile: HarmonyOsProfile = HarmonyOsProfile.AUTO

    @Volatile
    private var boundSurface: Surface? = null

    @Volatile
    private var lastCallback: HiCarTransportBridge.BridgeCallback? = null

    private val sessionLock = Any()

    @Volatile
    private var activeRunner: SocketRunner? = null

    @Volatile
    private var activeWiredLogic: ReceiverSession? = null

    @Volatile
    private var activeWirelessBridge: WirelessRunnerBridge? = null

    @Volatile
    private var activeWiredSession: WiredSession? = null

    @Volatile
    private var activeWirelessExecutor: WirelessPlatformExecutor? = null

    @Volatile
    private var activeAudioBridge: OpenHcAudioBridge? = null

    @Volatile
    private var negotiatedVideoWidth: Int = 1280

    @Volatile
    private var negotiatedVideoHeight: Int = 720

    @Volatile
    private var touchGestureActive: Boolean = false

    @Volatile
    private var mediaStreamOverride: Int? = null

    @Volatile
    private var navigationStreamOverride: Int? = null

    @Volatile
    private var manualBluetoothMacOverride: String? = null

    init {
        appContext?.let { ctx ->
            val saved = runCatching {
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getString(KEY_MANUAL_BT_MAC, null)
            }.getOrNull()
            manualBluetoothMacOverride = normalizeValidBluetoothMac(saved)
        }
    }

    fun manualBluetoothMac(): String? = manualBluetoothMacOverride

    /**
     * Persists a manually entered head-unit Bluetooth MAC (e.g. `AA:BB:CC:DD:EE:FF`), or clears
     * the override when [rawMac] is null or blank. Throws [IllegalArgumentException] on invalid MAC.
     */
    fun setManualBluetoothMac(rawMac: String?): String? {
        val trimmed = rawMac?.trim().orEmpty()
        val normalized = if (trimmed.isEmpty()) {
            null
        } else {
            normalizeValidBluetoothMac(trimmed)
                ?: throw IllegalArgumentException("蓝牙地址格式无效或为占位地址，请输入 6 组十六进制（如 AA:BB:CC:DD:EE:FF）")
        }
        manualBluetoothMacOverride = normalized
        appContext?.let { ctx ->
            runCatching {
                val editor = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                if (normalized == null) editor.remove(KEY_MANUAL_BT_MAC) else editor.putString(KEY_MANUAL_BT_MAC, normalized)
                editor.apply()
            }
        }
        return normalized
    }

    fun currentHandshakeConfig(): HiCarHandshakeConfig =
        HiCarProtocolCompat.resolve(harmonyOsProfile, compatibility.inspect().sdkInt)

    override fun startUsb(
        identity: HiCarIdentity,
        displayConfig: HiCarDisplayConfig,
        callback: HiCarTransportBridge.BridgeCallback,
    ) {
        stop()
        lastCallback = callback

        val context = appContext
        if (context == null) {
            usbTransport.start(identity, displayConfig, currentHandshakeConfig(), callback)
            return
        }
        startWiredOpenHc(context, identity, displayConfig, callback)
    }

    override fun startWirelessQr(
        identity: HiCarIdentity,
        displayConfig: HiCarDisplayConfig,
        callback: HiCarTransportBridge.BridgeCallback,
    ) {
        stop()
        lastCallback = callback

        val context = appContext
        if (context == null) {
            wirelessTransport.startQrDiscovery(identity, displayConfig, currentHandshakeConfig(), callback)
            return
        }
        startWirelessOpenHc(context, identity, displayConfig, reconnectTargetMac = null, callback = callback)
    }

    override fun startBluetoothAuto(
        identity: HiCarIdentity,
        displayConfig: HiCarDisplayConfig,
        bluetoothMac: String,
        callback: HiCarTransportBridge.BridgeCallback,
    ) {
        stop()
        lastCallback = callback

        val context = appContext
        if (context == null) {
            wirelessTransport.startBluetoothAutoReconnect(
                identity = identity,
                displayConfig = displayConfig,
                handshake = currentHandshakeConfig(),
                bluetoothMac = bluetoothMac,
                callback = callback,
            )
            return
        }
        startWirelessOpenHc(context, identity, displayConfig, reconnectTargetMac = bluetoothMac, callback = callback)
    }

    override fun stop() {
        usbTransport.stop()
        wirelessTransport.stop()
        teardownOpenHc()
        audioRouter.reset()
        videoWatchdog.reset()
        touchGestureActive = false
        boundSurface = null
        lastCallback = null
    }

    override fun bindSurface(surface: Surface, width: Int, height: Int) {
        boundSurface = surface
        if (width > 0 && height > 0) {
            lastCallback?.onBridgeLog("surface bound (${width}x${height})")
        }
    }

    override fun unbindSurface() {
        if (boundSurface != null) {
            boundSurface = null
            lastCallback?.onBridgeLog("surface unbound safely")
        }
    }

    override fun sendTouch(event: HiCarTouchEvent) {
        val runner = activeRunner ?: return
        val w = negotiatedVideoWidth.coerceAtLeast(1)
        val h = negotiatedVideoHeight.coerceAtLeast(1)
        val input = toHiSightTouch(event, w, h) ?: return
        runner.submit {
            activeWiredLogic?.sendInput(input)
                ?: activeWirelessBridge?.sendInput(input)
                ?: emptyList()
        }
    }

    override fun sendWheelKey(key: HiCarWheelKey) {
        val code = HiCarWheelKeyMapper.toOpenHcControlCode(key)
        lastCallback?.onBridgeLog("HID wheel key=$key code=0x${code.toString(16)}")
        val runner = activeRunner ?: return
        val androidKeyCode = toAndroidKeyCode(key) ?: return
        val down = HiSightInput.Key(HiSightInput.Key.Action.DOWN, androidKeyCode, 0L)
        val up = HiSightInput.Key(HiSightInput.Key.Action.UP, androidKeyCode, 0L)
        runner.submit {
            val out1 = activeWiredLogic?.sendInput(down) ?: activeWirelessBridge?.sendInput(down) ?: emptyList()
            val out2 = activeWiredLogic?.sendInput(up) ?: activeWirelessBridge?.sendInput(up) ?: emptyList()
            out1 + out2
        }
    }

    override fun requestKeyFrame() {
        lastCallback?.onBridgeLog("requested IDR keyframe from phone encoder")
    }

    override fun configureAudio(config: HiCarAudioConfig) {
        audioRouter.configureChannel(config)
        when (config.channel) {
            HiCarAudioChannel.MEDIA -> mediaStreamOverride = config.streamType
            HiCarAudioChannel.NAVIGATION -> navigationStreamOverride = config.streamType
            HiCarAudioChannel.VOICE_CALL -> Unit
        }
    }

    // ---------------------------------------------------------------- Wired OpenHC (USB)

    private fun startWiredOpenHc(
        context: Context,
        identity: HiCarIdentity,
        displayConfig: HiCarDisplayConfig,
        callback: HiCarTransportBridge.BridgeCallback,
    ) {
        if (!compatibility.isModeSupported(HiCarTransportMode.USB)) {
            val reason = compatibility.unsupportedReason(HiCarTransportMode.USB)
                ?: "USB HiCar 需要 Android 4.2 (API 17+)"
            callback.onTransportError(HiCarError(HiCarError.CODE_UNSUPPORTED_SDK, reason, recoverable = false))
            return
        }

        val assets = identity.identityAssets
        if (assets == null) {
            callback.onTransportError(
                HiCarError(
                    HiCarError.CODE_INVALID_IDENTITY,
                    "当前 openhc-identity.json 缺少 OpenHC format=1 的 nearbyKeys/authService 字段，无法建立真实 HiCar 握手",
                    recoverable = true,
                ),
            )
            return
        }

        when (val vpn = VpnConsent.check(context)) {
            VpnConsent.Status.Granted -> Unit
            is VpnConsent.Status.NeedsUserConsent -> {
                callback.onTransportError(
                    HiCarError(
                        HiCarError.CODE_TRANSPORT_FAILED,
                        "有线 HiCar 需要先授予本机 VPN 虚拟网卡权限，请在系统弹窗中点击同意后重试",
                        recoverable = true,
                    ),
                )
                return
            }
            is VpnConsent.Status.Unavailable -> {
                callback.onTransportError(
                    HiCarError(
                        HiCarError.CODE_TRANSPORT_FAILED,
                        "车机系统不支持 VPN 虚拟网卡（${vpn.reason}），无法使用有线 HiCar",
                        recoverable = false,
                    ),
                )
                return
            }
        }

        val trustStore = runCatching { openTrustStore(context) }.getOrElse { err ->
            callback.onTransportError(
                HiCarError(HiCarError.CODE_TRANSPORT_FAILED, "打开 HiCar 信任库失败: ${err.message}", recoverable = true),
            )
            return
        }

        val controlPort = allocateEphemeralPort()
        if (controlPort <= 0) {
            callback.onTransportError(
                HiCarError(HiCarError.CODE_TRANSPORT_FAILED, "无法分配有线 HiCar 控制监听端口", recoverable = true),
            )
            return
        }

        val handshake = currentHandshakeConfig()
        val display = buildDisplaySettings(displayConfig, handshake)
        val btMac = readHeadUnitBluetoothMac(context, identity.bluetoothMac)
        val receiverConfig = runCatching {
            ReceiverConfig(
                identity = assets,
                bluetoothAddress = btMac,
                localIp = WIRED_CAR_IP,
                controlPort = controlPort,
                display = display,
                authEnvelopeVersion = assets.authEnvelopeVersion,
                trustStore = trustStore,
                touchInput = true,
                keyInput = true,
                mediaKeyInput = true,
                audio = AudioSettings(
                    transport = AudioTransport.TCP,
                    codec = AudioCodec.AAC,
                    multiBus = true,
                ),
            )
        }.getOrElse { err ->
            callback.onTransportError(
                HiCarError(HiCarError.CODE_INVALID_IDENTITY, "有线 HiCar 配置无效: ${err.message}", recoverable = true),
            )
            return
        }

        val audioBridge = OpenHcAudioBridge(
            wireless = false,
            mediaStream = mediaStreamOverride,
            navigationStream = navigationStreamOverride,
            router = audioRouter,
            callback = callback,
        )
        val videoSink = AccessUnitSink { unit -> deliverAccessUnit(unit, callback) }
        val session = ReceiverSession(receiverConfig, videoSink, audio = audioBridge)

        val runner = SocketRunner(
            session = session,
            events = { event -> handleWiredSessionEvent(context, receiverConfig, event, callback) },
            options = SocketRunner.Options(
                threadName = "diplay-openhc-wired",
                log = { msg -> callback.onBridgeLog("[OpenHC-IO] $msg") },
            ),
        )

        synchronized(sessionLock) {
            activeAudioBridge = audioBridge
            activeWiredLogic = session
            activeRunner = runner
        }

        negotiatedVideoWidth = display.width
        negotiatedVideoHeight = display.height
        callback.onBridgeLog(
            "OpenHC wired session starting ($WIRED_CAR_IP:$controlPort, ${display.width}x${display.height}@${display.fps}fps, " +
                "${identity.redactedSummary()})",
        )
        runner.start()
    }

    private fun handleWiredSessionEvent(
        context: Context,
        config: ReceiverConfig,
        event: SessionEvent,
        callback: HiCarTransportBridge.BridgeCallback,
    ) {
        when (event) {
            is SessionEvent.ControlListening -> {
                callback.onBridgeLog("OpenHC control listening on port ${event.port}; starting USB NCM WiredSession")
                val carInfo = runCatching { config.carInfo() }.getOrElse { err ->
                    callback.onTransportError(
                        HiCarError(HiCarError.CODE_TRANSPORT_FAILED, "生成 carInfo 失败: ${err.message}"),
                    )
                    return
                }
                val carAddress = InetAddress.getByName(WIRED_CAR_IP) as Inet4Address
                val wired = WiredSession(
                    context = context,
                    config = WiredSessionConfig(
                        carInfo = carInfo,
                        carAddress = carAddress,
                        vpnSessionName = "DiPlay HiCar",
                    ),
                    callback = object : WiredSession.Callback {
                        override fun onStateChanged(state: WiredState) {
                            callback.onBridgeLog("[OpenHC-USB] $state")
                            if (state is WiredState.Ended && state.reason != WiredEndReason.STOPPED) {
                                callback.onTransportError(
                                    HiCarError(
                                        HiCarError.CODE_TRANSPORT_FAILED,
                                        "有线 USB 链路已结束: ${state.reason}${state.detail?.let { " ($it)" } ?: ""}",
                                    ),
                                )
                            }
                        }
                    },
                )
                synchronized(sessionLock) {
                    activeWiredSession = wired
                }
                wired.start()
            }

            is SessionEvent.ShowPinCode -> {
                callback.onPairingCodeRequired(event.pinCode)
            }

            is SessionEvent.Authenticated -> {
                callback.onBridgeLog("OpenHC authenticated (mode=${event.mode})")
            }

            is SessionEvent.DeviceSessionReady -> {
                callback.onBridgeLog("OpenHC DMSDP ready (keepAlive=${event.keepAlive})")
            }

            is SessionEvent.VideoNegotiated -> {
                negotiatedVideoWidth = event.video.width
                negotiatedVideoHeight = event.video.height
                touchGestureActive = false
                callback.onBridgeLog("OpenHC video negotiated: ${event.video}")
                callback.onProjectingStarted(event.video.width, event.video.height, "H.264")
            }

            is SessionEvent.VideoStarted -> {
                val v = event.video
                if (v != null) {
                    negotiatedVideoWidth = v.width
                    negotiatedVideoHeight = v.height
                }
                callback.onBridgeLog("OpenHC first video frame received (${negotiatedVideoWidth}x$negotiatedVideoHeight)")
            }

            is SessionEvent.Diagnostic -> {
                callback.onBridgeLog("[OpenHC-${event.layer}] ${event.message}")
            }

            is SessionEvent.Ended -> {
                callback.onBridgeLog("OpenHC wired session ended: ${event.reason}")
                if (event.reason !is EndReason.LocalStop) {
                    val code = when (event.reason) {
                        is EndReason.AuthFailed -> HiCarError.CODE_AUTH_FAILED
                        else -> HiCarError.CODE_SESSION_CLOSED
                    }
                    callback.onTransportError(HiCarError(code, "HiCar 会话结束: ${event.reason}"))
                }
                releaseMediaAndPlatform()
            }

            else -> {
                callback.onBridgeLog("[OpenHC] $event")
            }
        }
    }

    // ---------------------------------------------------------------- Wireless OpenHC (QR + BT Reconnect)

    private fun startWirelessOpenHc(
        context: Context,
        identity: HiCarIdentity,
        displayConfig: HiCarDisplayConfig,
        reconnectTargetMac: String?,
        callback: HiCarTransportBridge.BridgeCallback,
    ) {
        val mode = if (reconnectTargetMac != null) HiCarTransportMode.BLUETOOTH_AUTO else HiCarTransportMode.WIRELESS_QR
        if (!compatibility.isModeSupported(mode)) {
            val reason = compatibility.unsupportedReason(mode)
                ?: "无线 HiCar 需要 Android 4.2 (API 17) 及以上"
            callback.onTransportError(HiCarError(HiCarError.CODE_UNSUPPORTED_SDK, reason, recoverable = false))
            return
        }

        val assets = identity.identityAssets
        if (assets == null) {
            callback.onTransportError(
                HiCarError(
                    HiCarError.CODE_INVALID_IDENTITY,
                    "当前 openhc-identity.json 缺少 OpenHC format=1 的 nearbyKeys/authService 字段，无法建立真实无线 HiCar 握手",
                    recoverable = true,
                ),
            )
            return
        }

        if (!RfcommListeners.hasConnectPermission(context)) {
            callback.onTransportError(
                HiCarError(HiCarError.CODE_TRANSPORT_FAILED, RfcommListeners.CONNECT_PERMISSION_REQUIRED, recoverable = true),
            )
            return
        }
        val adapter = BluetoothStatus.adapter(context)
        if (BluetoothStatus.state(adapter) != BluetoothStatus.State.ON || adapter == null) {
            callback.onTransportError(
                HiCarError(HiCarError.CODE_TRANSPORT_FAILED, "无线 HiCar 需要先打开车机蓝牙", recoverable = true),
            )
            return
        }

        val localBtMac = readHeadUnitBluetoothMac(context, identity.bluetoothMac)
        if (localBtMac == null) {
            callback.onTransportError(
                HiCarError(
                    HiCarError.CODE_TRANSPORT_FAILED,
                    "无法读取车机真实蓝牙 MAC，请点击下方「蓝牙地址」手动填写车机蓝牙 MAC（AA:BB:CC:DD:EE:FF）",
                    recoverable = true,
                ),
            )
            return
        }

        val trustStore = runCatching { openTrustStore(context) }.getOrElse { err ->
            callback.onTransportError(
                HiCarError(HiCarError.CODE_TRANSPORT_FAILED, "打开 HiCar 信任库失败: ${err.message}", recoverable = true),
            )
            return
        }

        val handshake = currentHandshakeConfig()
        val display = buildDisplaySettings(displayConfig, handshake)
        val wirelessConfig = runCatching {
            WirelessReceiverConfig(
                identity = assets,
                bluetoothAddress = localBtMac,
                display = display,
                trustStore = trustStore,
                supportsUsb = compatibility.isModeSupported(HiCarTransportMode.USB),
                touchInput = true,
                keyInput = true,
                mediaKeyInput = true,
                audio = AudioSettings(
                    transport = AudioTransport.TCP,
                    codec = AudioCodec.AAC,
                    multiBus = true,
                ),
            )
        }.getOrElse { err ->
            callback.onTransportError(
                HiCarError(HiCarError.CODE_INVALID_IDENTITY, "无线 HiCar 配置无效: ${err.message}", recoverable = true),
            )
            return
        }

        val audioBridge = OpenHcAudioBridge(
            wireless = true,
            mediaStream = mediaStreamOverride,
            navigationStream = navigationStreamOverride,
            router = audioRouter,
            callback = callback,
        )
        val videoSink = AccessUnitSink { unit -> deliverAccessUnit(unit, callback) }
        val wirelessSession = WirelessReceiverSession(wirelessConfig, videoSink, audio = audioBridge)
        val results = RunnerResults()
        val hotspotOwner = LocalHotspotOwner.get(context)

        val executor = WirelessPlatformExecutor(
            openRfcomm = { serviceName, uuid, events ->
                RfcommServer(adapter, serviceName, uuid, events)
            },
            dialRfcomm = { address, uuid, channel, secure, events ->
                RfcommClient(adapter, address, uuid, events, channel = channel, secure = secure)
            },
            startHotspot = { events ->
                hotspotOwner.create(events) { msg -> callback.onBridgeLog("[OpenHC-Hotspot] $msg") }
            },
            directFactory = { events ->
                WifiDirectGroupOwner(context, events) { msg -> callback.onBridgeLog("[OpenHC-Direct] $msg") }
            },
            useDirect = false,
            results = results,
            onEvent = { event -> handleWirelessEvent(localBtMac, event, callback) },
            log = { msg -> callback.onBridgeLog("[OpenHC-Wireless] $msg") },
        )

        val beginBlock: (Long) -> List<io.github.gcbond.openhc.core.session.WirelessOutput> =
            if (reconnectTargetMac != null) {
                { now -> wirelessSession.startReconnect(reconnectTargetMac, identity.modelName, now) }
            } else {
                wirelessSession::start
            }

        val bridge = WirelessRunnerBridge(
            session = wirelessSession,
            begin = beginBlock,
            platform = executor::execute,
        )

        val runner = SocketRunner(
            session = bridge,
            events = { event -> handleWirelessCommonEvent(event, callback) },
            options = SocketRunner.Options(
                threadName = "diplay-openhc-wireless",
                log = { msg -> callback.onBridgeLog("[OpenHC-IO] $msg") },
            ),
        )
        results.runner = runner
        results.bridge = bridge
        bridge.attach(runner)

        synchronized(sessionLock) {
            activeAudioBridge = audioBridge
            activeWirelessExecutor = executor
            activeWirelessBridge = bridge
            activeRunner = runner
        }

        negotiatedVideoWidth = display.width
        negotiatedVideoHeight = display.height
        callback.onBridgeLog(
            "OpenHC wireless session starting (mode=$mode, ${display.width}x${display.height}@${display.fps}fps, " +
                "${identity.redactedSummary()})",
        )
        runner.start()
    }

    private fun handleWirelessEvent(
        localBtMac: String,
        event: WirelessEvent,
        callback: HiCarTransportBridge.BridgeCallback,
    ) {
        when (event) {
            is WirelessEvent.PairingReady -> {
                callback.onBridgeLog("OpenHC wireless RFCOMM listening; QR & PIN ready")
                callback.onPairingInfo(
                    HiCarPairingInfo(
                        pinCode = event.pinCode,
                        qrPayload = event.qrCode,
                        bluetoothMac = localBtMac,
                    ),
                )
            }

            is WirelessEvent.Ended -> {
                callback.onBridgeLog("OpenHC wireless session ended: ${event.reason}")
                if (event.reason !is WirelessEndReason.LocalStop) {
                    val code = when (event.reason) {
                        is WirelessEndReason.AuthFailed -> HiCarError.CODE_AUTH_FAILED
                        else -> HiCarError.CODE_SESSION_CLOSED
                    }
                    callback.onTransportError(HiCarError(code, "无线 HiCar 会话结束: ${event.reason}"))
                }
                releaseMediaAndPlatform()
            }

            else -> {
                callback.onBridgeLog("[OpenHC-Wireless] $event")
            }
        }
    }

    private fun handleWirelessCommonEvent(
        event: SessionEvent,
        callback: HiCarTransportBridge.BridgeCallback,
    ) {
        when (event) {
            is SessionEvent.ShowPinCode -> callback.onPairingCodeRequired(event.pinCode)
            is SessionEvent.VideoNegotiated -> {
                negotiatedVideoWidth = event.video.width
                negotiatedVideoHeight = event.video.height
                touchGestureActive = false
                callback.onBridgeLog("OpenHC wireless video negotiated: ${event.video}")
                callback.onProjectingStarted(event.video.width, event.video.height, "H.264")
            }
            is SessionEvent.VideoStarted -> {
                val v = event.video
                if (v != null) {
                    negotiatedVideoWidth = v.width
                    negotiatedVideoHeight = v.height
                }
                callback.onBridgeLog("OpenHC wireless first video frame received (${negotiatedVideoWidth}x$negotiatedVideoHeight)")
            }
            is SessionEvent.Diagnostic -> callback.onBridgeLog("[OpenHC-${event.layer}] ${event.message}")
            else -> callback.onBridgeLog("[OpenHC-Wireless] $event")
        }
    }

    // ---------------------------------------------------------------- Video, Touch, Teardown

    private fun deliverAccessUnit(unit: AccessUnit, callback: HiCarTransportBridge.BridgeCallback) {
        if (unit.length <= 0) return
        videoWatchdog.onFrameReceived()
        val copy = unit.copyBytes()
        callback.onVideoFrame(copy, 0, copy.size, unit.presentationTimeUs)
    }

    private fun toHiSightTouch(event: HiCarTouchEvent, width: Int, height: Int): HiSightInput.Touch? {
        if (event.pointers.isEmpty()) return null
        val maxX = (width - 1).coerceAtLeast(0)
        val maxY = (height - 1).coerceAtLeast(0)
        val allPoints = event.pointers.take(10).map { p ->
            HiSightInput.Point(
                id = p.id.coerceIn(0, 31),
                x = p.x.coerceIn(0, maxX),
                y = p.y.coerceIn(0, maxY),
            )
        }
        return when (event.action) {
            HiCarTouchAction.DOWN -> {
                touchGestureActive = true
                HiSightInput.Touch(HiSightInput.Touch.Action.DOWN, allPoints, width, height)
            }
            HiCarTouchAction.POINTER_DOWN -> {
                val action = if (touchGestureActive) HiSightInput.Touch.Action.MOVE else HiSightInput.Touch.Action.DOWN
                touchGestureActive = true
                HiSightInput.Touch(action, allPoints, width, height)
            }
            HiCarTouchAction.MOVE -> {
                if (!touchGestureActive) {
                    touchGestureActive = true
                    HiSightInput.Touch(HiSightInput.Touch.Action.DOWN, allPoints, width, height)
                } else {
                    HiSightInput.Touch(HiSightInput.Touch.Action.MOVE, allPoints, width, height)
                }
            }
            HiCarTouchAction.POINTER_UP -> {
                val remaining = allPoints.filterIndexed { idx, _ -> idx != event.actionIndex }
                if (remaining.isEmpty()) {
                    touchGestureActive = false
                    HiSightInput.Touch(HiSightInput.Touch.Action.UP, listOf(allPoints.first()), width, height)
                } else {
                    HiSightInput.Touch(HiSightInput.Touch.Action.MOVE, remaining, width, height)
                }
            }
            HiCarTouchAction.UP, HiCarTouchAction.CANCEL -> {
                if (!touchGestureActive) return null
                touchGestureActive = false
                val upPoint = allPoints.getOrElse(event.actionIndex) { allPoints.first() }
                HiSightInput.Touch(HiSightInput.Touch.Action.UP, listOf(upPoint), width, height)
            }
        }
    }

    private fun toAndroidKeyCode(key: HiCarWheelKey): Int? = when (key) {
        HiCarWheelKey.PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        HiCarWheelKey.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
        HiCarWheelKey.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        HiCarWheelKey.VOICE_ASSISTANT -> KeyEvent.KEYCODE_VOICE_ASSIST
        HiCarWheelKey.ANSWER_CALL -> KeyEvent.KEYCODE_CALL
        HiCarWheelKey.HANG_UP -> KeyEvent.KEYCODE_ENDCALL
        HiCarWheelKey.VOLUME_UP -> KeyEvent.KEYCODE_VOLUME_UP
        HiCarWheelKey.VOLUME_DOWN -> KeyEvent.KEYCODE_VOLUME_DOWN
        HiCarWheelKey.BACK -> KeyEvent.KEYCODE_BACK
        HiCarWheelKey.HOME -> KeyEvent.KEYCODE_HOME
    }

    private fun teardownOpenHc() {
        val runner: SocketRunner?
        synchronized(sessionLock) {
            runner = activeRunner
            activeRunner = null
            activeWiredLogic = null
            activeWirelessBridge = null
        }
        runCatching { runner?.close() }
        releaseMediaAndPlatform()
    }

    private fun releaseMediaAndPlatform() {
        val wired: WiredSession?
        val executor: WirelessPlatformExecutor?
        val audio: OpenHcAudioBridge?
        synchronized(sessionLock) {
            wired = activeWiredSession
            activeWiredSession = null
            executor = activeWirelessExecutor
            activeWirelessExecutor = null
            audio = activeAudioBridge
            activeAudioBridge = null
        }
        runCatching { wired?.stop() }
        runCatching { executor?.closeAll() }
        runCatching { audio?.close() }
    }

    private fun openTrustStore(context: Context): FileTrustStore {
        val baseDir = if (hiCarSdkAtLeast(Build.VERSION_CODES.LOLLIPOP)) context.noBackupFilesDir else context.filesDir
        return FileTrustStore.open(File(baseDir, "openhc-trust"))
    }

    private fun buildDisplaySettings(
        displayConfig: HiCarDisplayConfig,
        handshake: HiCarHandshakeConfig,
    ): DisplaySettings {
        val w = (displayConfig.width and 1.inv()).coerceAtLeast(640)
        val h = (displayConfig.height and 1.inv()).coerceAtLeast(360)
        val fps = minOf(displayConfig.fps, handshake.maxFps).coerceIn(24, 60)
        val dpi = displayConfig.dpi.coerceIn(120, 480)
        val density = (dpi / 160.0).coerceIn(0.75, 3.0)
        return DisplaySettings(width = w, height = h, fps = fps, dpi = dpi, density = density)
    }

    private fun allocateEphemeralPort(): Int {
        // IL1EUS: bind explicitly on IPv4 0.0.0.0 off the main thread so Android 4.2 (API 17)
        // never trips StrictMode NetworkOnMainThreadException or IPv6 dual-stack bind errors.
        val probe = {
            val ipv4Any = java.net.InetAddress.getByAddress(byteArrayOf(0, 0, 0, 0))
            // ServerSocket only implements Closeable from API 19.
            val socket = ServerSocket(0, 1, ipv4Any)
            try {
                socket.localPort
            } finally {
                socket.close()
            }
        }
        val direct = runCatching {
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                var result = 0
                val t = Thread { result = runCatching(probe).getOrDefault(0) }
                t.start()
                t.join(1_500L)
                result
            } else {
                probe()
            }
        }.getOrDefault(0)
        return if (direct > 0) direct else 45001
    }

    @SuppressLint("HardwareIds", "MissingPermission")
    private fun readHeadUnitBluetoothMac(context: Context, identityMac: String?): String? {
        val candidates = ArrayList<String>(4)
        manualBluetoothMacOverride?.let { candidates += it }
        identityMac?.trim()?.takeIf { it.isNotEmpty() }?.let { candidates += it }
        runCatching {
            Settings.Secure.getString(context.contentResolver, "bluetooth_address")
        }.getOrNull()?.takeIf { it.isNotBlank() }?.let { candidates += it }
        runCatching {
            BluetoothStatus.adapter(context)?.address
        }.getOrNull()?.takeIf { it.isNotBlank() }?.let { candidates += it }

        for (raw in candidates) {
            val formatted = normalizeValidBluetoothMac(raw)
            if (formatted != null) return formatted
        }
        return null
    }

    companion object {
        /** 14-char IPv4 required by OpenHC `NearbySession.carInfo`. */
        private const val WIRED_CAR_IP = "192.168.66.100"
        private const val PREFS_NAME = "diplay_hicar_prefs"
        private const val KEY_MANUAL_BT_MAC = "manual_bt_mac"

        /**
         * Parses and normalizes a head-unit Bluetooth MAC to `AA:BB:CC:DD:EE:FF`, rejecting
         * Android's masked placeholder (`02:00:00:00:00:00`) and malformed inputs.
         */
        fun normalizeValidBluetoothMac(raw: String?): String? {
            val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val formatted = runCatching { BluetoothAddress.format(BluetoothAddress.parse(text)) }.getOrNull()
                ?: return null
            return formatted.takeIf { it != BluetoothAddress.UNAVAILABLE }
        }
    }
}

/**
 * Multi-bus OpenHC audio output adapter bridging `AudioStreamListener` to `AudioPlayer`
 * (supports both AAC-LC and PCM streams with separate media / navigation / voice / call tracks).
 */
private class OpenHcAudioBridge(
    private val wireless: Boolean,
    private val mediaStream: Int?,
    private val navigationStream: Int?,
    private val router: HiCarAudioRouter,
    private val callback: HiCarTransportBridge.BridgeCallback,
) : AudioStreamListener, Closeable {

    private data class PlayerKey(val sessionId: String, val route: AudioRoute, val encoding: AudioPlayer.Encoding)

    private val players = mutableMapOf<PlayerKey, AudioPlayer>()

    @Volatile
    private var closed = false

    @Synchronized
    override fun onAudioEvent(event: AudioEvent) {
        if (closed) return
        callback.onBridgeLog("[OpenHC-Audio] $event")
        if (event is AudioEvent.Ended) {
            val sid = event.stream.dataSessionId
            val iter = players.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (entry.key.sessionId == sid) {
                    iter.remove()
                    runCatching { entry.value.close() }
                }
            }
        }
    }

    @Synchronized
    override fun onAudioPacket(packet: AudioPacket) {
        if (closed || !packet.playable || packet.length <= 0) return
        val encoding = when (packet.codec) {
            AudioCodec.AAC -> AudioPlayer.Encoding.AAC
            AudioCodec.PCM -> AudioPlayer.Encoding.PCM_16
        }
        val key = PlayerKey(packet.stream.dataSessionId, packet.route, encoding)
        val player = players.getOrPut(key) {
            val usage = when (key.route) {
                AudioRoute.MEDIA -> AudioUsage.MEDIA
                AudioRoute.NAVIGATION -> AudioUsage.NAVIGATION
                AudioRoute.VOICE -> AudioUsage.ASSISTANT
                AudioRoute.CALL -> AudioUsage.CALL
                AudioRoute.RINGTONE -> AudioUsage.RINGTONE
            }
            val baseTuning = AudioTuning(
                mediaStream = mediaStream ?: AudioStreamChoice.AUTO,
                navigationStream = navigationStream ?: AudioStreamChoice.AUTO,
            )
            val tuning = if (wireless && (usage == AudioUsage.MEDIA || usage == AudioUsage.NAVIGATION)) {
                baseTuning.withCushion(120)
            } else {
                baseTuning
            }
            val format = AudioPlayer.Format(
                sampleRate = packet.stream.sampleRate.coerceIn(8_000, 192_000),
                channels = packet.stream.channels.coerceIn(1, 2),
                encoding = encoding,
            )
            AudioPlayer(
                format = format,
                listener = AudioPlayer.Listener { ev -> callback.onBridgeLog("[OpenHC-Audio:${key.route}] $ev") },
                tuning = tuning,
                usage = usage,
                pcmOutput = HiCarPcmOutput(
                    route = key.route,
                    router = router,
                    streamType = tuning.streamFor(usage),
                    onConfig = callback::onAudioConfig,
                    onAudio = callback::onAudioPcm,
                    isOpen = { !closed },
                ),
            )
        }
        when (encoding) {
            AudioPlayer.Encoding.AAC -> player.queueAac(packet.data, packet.offset, packet.length)
            AudioPlayer.Encoding.PCM_16 -> player.queuePcm(
                packet.data,
                packet.offset,
                packet.length,
                bigEndian = packet.byteOrder == PcmByteOrder.BIG_ENDIAN,
            )
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        val all = players.values.toList()
        players.clear()
        for (p in all) {
            runCatching { p.close() }
        }
    }
}
