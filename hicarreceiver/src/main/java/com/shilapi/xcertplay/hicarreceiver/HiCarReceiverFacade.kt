/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's :hicarreceiver module (OpenHC Huawei HiCar integration).
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 * References GGBondLab/OpenHC (https://github.com/GGBondLab/OpenHC) and
 * LinkeZhang/OpenHC (https://github.com/LinkeZhang/OpenHC).
 */
package com.shilapi.xcertplay.hicarreceiver

import android.content.Context
import android.view.Surface
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Primary facade for DiPlay's OpenHC (Huawei HiCar) receiver module.
 *
 * Owns:
 * - SDK compatibility gating ([HiCarCompatibility])
 * - `openhc-identity.json` loading and runtime import ([HiCarIdentityStore])
 * - Session state machine ([HiCarSessionState])
 * - Multi-touch, dual-channel audio configuration, and steering-wheel key forwarding
 * - Safe surface bind/unbind and clean teardown
 */
class HiCarReceiverFacade(
    private val identityStore: HiCarIdentityStore,
    private val compatibility: HiCarCompatibility = HiCarCompatibility(),
    private val bridge: HiCarTransportBridge = OpenHcTransportBridge(compatibility),
    val bluetoothAutoConnector: HiCarBluetoothAutoConnector = HiCarBluetoothAutoConnector(compatibility),
) {
    constructor(context: Context, compatibility: HiCarCompatibility = HiCarCompatibility()) : this(
        identityStore = HiCarIdentityStore(context),
        compatibility = compatibility,
        bridge = OpenHcTransportBridge(context, compatibility),
        bluetoothAutoConnector = HiCarBluetoothAutoConnector(compatibility),
    )

    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<HiCarSessionListener>()

    @Volatile
    var state: HiCarSessionState = HiCarSessionState.IDLE
        private set

    @Volatile
    var activeMode: HiCarTransportMode? = null
        private set

    @Volatile
    var currentPairingInfo: HiCarPairingInfo? = null
        private set

    @Volatile
    var loadedIdentitySource: IdentitySource? = null
        private set

    private var lastDisplayConfig: HiCarDisplayConfig = HiCarDisplayConfig(1280, 720)
    private var lastLoadedIdentity: HiCarIdentity? = null
    private val audioConfigs = mutableMapOf<HiCarAudioChannel, HiCarAudioConfig>()

    private val bridgeCallback = object : HiCarTransportBridge.BridgeCallback {
        override fun onPairingInfo(info: HiCarPairingInfo) {
            currentPairingInfo = info
            notifyAllListeners { it.onPairingInfoUpdated(info) }
        }

        override fun onPairingCodeRequired(pinCode: String) {
            val updated = (currentPairingInfo ?: HiCarPairingInfo()).copy(pinCode = pinCode)
            currentPairingInfo = updated
            transitionTo(HiCarSessionState.PAIRING_CODE, "请输入 6 位连接码: $pinCode")
            notifyAllListeners { it.onPairingInfoUpdated(updated) }
        }

        override fun onProjectingStarted(width: Int, height: Int, codec: String) {
            transitionTo(HiCarSessionState.PROJECTING, "HiCar 投屏中 ${width}x${height} ($codec)")
            notifyAllListeners { it.onVideoConfigChanged(width, height, codec) }
        }

        override fun onVideoCodecConfig(data: ByteArray, offset: Int, length: Int) {
            notifyAllListeners { it.onVideoCodecConfig(data, offset, length) }
        }

        override fun onVideoFrame(data: ByteArray, offset: Int, length: Int, presentationTimeUs: Long) {
            notifyAllListeners { it.onVideoFrame(data, offset, length, presentationTimeUs) }
        }

        override fun onAudioConfig(config: HiCarAudioConfig) {
            synchronized(lock) {
                audioConfigs[config.channel] = config
            }
            notifyAllListeners { it.onAudioConfigChanged(config) }
        }

        override fun onAudioPcm(channel: HiCarAudioChannel, pcm: ByteArray, offset: Int, length: Int) {
            notifyAllListeners { it.onAudioPcm(channel, pcm, offset, length) }
        }

        override fun onTransportError(error: HiCarError) {
            emitError(error)
        }

        override fun onBridgeLog(message: String) {
            emitLog(message)
        }
    }

    fun addListener(listener: HiCarSessionListener) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: HiCarSessionListener) {
        listeners.remove(listener)
    }

    fun compatibilityReport(): HiCarCompatibility.CompatibilityReport = compatibility.inspect()

    fun inspectIdentity(): IdentityLoadResult = identityStore.load()

    fun setHarmonyOsProfile(profile: HarmonyOsProfile) {
        (bridge as? OpenHcTransportBridge)?.harmonyOsProfile = profile
        emitLog("HarmonyOS handshake profile -> $profile")
    }

    fun harmonyOsProfile(): HarmonyOsProfile =
        (bridge as? OpenHcTransportBridge)?.harmonyOsProfile ?: HarmonyOsProfile.AUTO

    fun manualBluetoothMac(): String? =
        (bridge as? OpenHcTransportBridge)?.manualBluetoothMac()

    fun setManualBluetoothMac(rawMac: String?): String? {
        val normalized = (bridge as? OpenHcTransportBridge)?.setManualBluetoothMac(rawMac)
        emitLog(
            if (normalized != null) {
                "manual head-unit bluetooth MAC saved (${normalized.take(8)}:***)"
            } else {
                "manual head-unit bluetooth MAC cleared (auto-detect)"
            },
        )
        return normalized
    }

    fun audioRouter(): HiCarAudioRouter? = (bridge as? OpenHcTransportBridge)?.audioRouter

    fun videoWatchdog(): HiCarVideoWatchdog? = (bridge as? OpenHcTransportBridge)?.videoWatchdog

    /**
     * Starts a HiCar receiver session in [mode].
     *
     * Checks API compatibility first, then loads `openhc-identity.json`.
     * - Unsupported SDK -> transitions to [HiCarSessionState.ERROR] with [HiCarError.CODE_UNSUPPORTED_SDK].
     * - Missing/invalid identity -> transitions to [HiCarSessionState.WAITING_IDENTITY].
     * - Ready -> transitions to [HiCarSessionState.USB_WAITING] or [HiCarSessionState.WIRELESS_QR].
     */
    fun start(
        mode: HiCarTransportMode,
        displayConfig: HiCarDisplayConfig = lastDisplayConfig,
        bluetoothMac: String? = null,
    ): Boolean {
        synchronized(lock) {
            lastDisplayConfig = displayConfig
            activeMode = mode
            currentPairingInfo = null

            if (!compatibility.isModeSupported(mode)) {
                val reason = compatibility.unsupportedReason(mode) ?: "当前系统版本不支持 $mode"
                emitError(HiCarError(HiCarError.CODE_UNSUPPORTED_SDK, reason, recoverable = false))
                return false
            }

            when (val identityResult = identityStore.load()) {
                is IdentityLoadResult.MissingIdentity -> {
                    loadedIdentitySource = null
                    lastLoadedIdentity = null
                    emitLog("identity missing: ${identityResult.reason}")
                    transitionTo(HiCarSessionState.WAITING_IDENTITY, identityResult.reason)
                    return false
                }
                is IdentityLoadResult.InvalidIdentity -> {
                    loadedIdentitySource = null
                    lastLoadedIdentity = null
                    emitLog("identity invalid (${identityResult.source}): ${identityResult.error}")
                    transitionTo(HiCarSessionState.WAITING_IDENTITY, identityResult.error)
                    return false
                }
                is IdentityLoadResult.Loaded -> {
                    loadedIdentitySource = identityResult.source
                    lastLoadedIdentity = identityResult.identity
                    emitLog("identity loaded from ${identityResult.source}: ${identityResult.identity.redactedSummary()}")
                    bridge.stop()
                    when (mode) {
                        HiCarTransportMode.USB -> {
                            transitionTo(HiCarSessionState.USB_WAITING, "等待华为/鸿蒙手机 USB 连接")
                            bridge.startUsb(identityResult.identity, displayConfig, bridgeCallback)
                        }
                        HiCarTransportMode.WIRELESS_QR -> {
                            transitionTo(HiCarSessionState.WIRELESS_QR, "无线 HiCar 热点与扫码准备中")
                            bridge.startWirelessQr(identityResult.identity, displayConfig, bridgeCallback)
                        }
                        HiCarTransportMode.BLUETOOTH_AUTO -> {
                            val mac = bluetoothMac?.takeIf { it.isNotBlank() }
                                ?: identityResult.identity.bluetoothMac
                                ?: "00:00:00:00:00:00"
                            transitionTo(HiCarSessionState.WIRELESS_QR, "蓝牙自动回连无线 HiCar 中")
                            bridge.startBluetoothAuto(identityResult.identity, displayConfig, mac, bridgeCallback)
                        }
                    }
                    return true
                }
            }
        }
    }

    /**
     * Switches between wired USB and wireless QR modes cleanly.
     */
    fun switchMode(mode: HiCarTransportMode, displayConfig: HiCarDisplayConfig = lastDisplayConfig): Boolean {
        synchronized(lock) {
            bridge.stop()
            return start(mode, displayConfig)
        }
    }

    /**
     * Imports a user-supplied `openhc-identity.json` into app-private storage.
     * If the facade was waiting for identity and an [activeMode] was chosen, automatically restarts it.
     */
    fun importIdentity(rawJson: String, autoRestartIfWaiting: Boolean = true): IdentityLoadResult {
        val result = identityStore.importIdentity(rawJson)
        when (result) {
            is IdentityLoadResult.Loaded -> {
                emitLog("imported openhc-identity.json: ${result.identity.redactedSummary()}")
                val modeToRestart = synchronized(lock) {
                    if (autoRestartIfWaiting && state == HiCarSessionState.WAITING_IDENTITY) activeMode else null
                }
                if (modeToRestart != null) {
                    start(modeToRestart, lastDisplayConfig)
                }
            }
            is IdentityLoadResult.InvalidIdentity -> {
                emitLog("identity import rejected: ${result.error}")
            }
            is IdentityLoadResult.MissingIdentity -> Unit
        }
        return result
    }

    fun clearImportedIdentity(): Boolean {
        val cleared = identityStore.clearImportedIdentity()
        emitLog("cleared user-imported identity=$cleared")
        return cleared
    }

    fun stop() {
        synchronized(lock) {
            runCatching { bridge.unbindSurface() }
            runCatching { bridge.stop() }
            currentPairingInfo = null
            if (state != HiCarSessionState.IDLE) {
                transitionTo(HiCarSessionState.IDLE, "HiCar 会话已停止")
            }
        }
    }

    fun bindSurface(surface: Surface, width: Int, height: Int) {
        synchronized(lock) {
            if (width > 0 && height > 0) {
                lastDisplayConfig = lastDisplayConfig.copy(width = width, height = height)
            }
            bridge.bindSurface(surface, width, height)
        }
    }

    fun unbindSurface() {
        synchronized(lock) {
            bridge.unbindSurface()
        }
    }

    fun dispatchTouch(event: HiCarTouchEvent): Boolean {
        if (state != HiCarSessionState.PROJECTING) return false
        bridge.sendTouch(event)
        return true
    }

    fun sendWheelKey(key: HiCarWheelKey): Boolean {
        if (state != HiCarSessionState.PROJECTING) return false
        emitLog("wheel key -> $key")
        bridge.sendWheelKey(key)
        return true
    }

    fun requestKeyFrame() {
        emitLog("request keyframe / video refresh")
        bridge.requestKeyFrame()
    }

    fun configureAudioChannel(config: HiCarAudioConfig) {
        synchronized(lock) {
            audioConfigs[config.channel] = config
            bridge.configureAudio(config)
        }
        emitLog("audio channel configured: ${config.channel} stream=${config.streamType} ${config.sampleRateHz}Hz/${config.channelCount}ch")
    }

    fun audioConfigFor(channel: HiCarAudioChannel): HiCarAudioConfig? = synchronized(lock) {
        audioConfigs[channel]
    }

    /**
     * Hook for M2 Bluetooth auto-reconnect when a previously paired Huawei phone connects.
     */
    fun onBluetoothDeviceConnected(bluetoothMac: String, deviceName: String? = null): Boolean {
        if (state == HiCarSessionState.PROJECTING) return false
        val decision = bluetoothAutoConnector.onBluetoothConnected(bluetoothMac, deviceName) { mac, name ->
            emitLog("bluetooth connected: name=$name, triggering wireless auto-reconnect")
            start(HiCarTransportMode.BLUETOOTH_AUTO, lastDisplayConfig, bluetoothMac = mac)
        }
        if (decision is HiCarBluetoothAutoConnector.TriggerDecision.Ignored) {
            emitLog("bluetooth auto-reconnect ignored: ${decision.reason}")
            return false
        }
        return true
    }

    /**
     * Hook for USB device attach routing from DiPlay's USB dispatcher.
     */
    fun onUsbDeviceAttached(vendorId: Int, productId: Int, deviceId: Int = 1): Boolean {
        emitLog("usb attached: vid=0x${vendorId.toString(16)} pid=0x${productId.toString(16)}")
        if (state == HiCarSessionState.PROJECTING) return true
        val started = start(HiCarTransportMode.USB, lastDisplayConfig)
        if (started) {
            (bridge as? OpenHcTransportBridge)?.usbTransport?.onDeviceAttached(
                HiCarUsbDeviceInfo(deviceId = deviceId, vendorId = vendorId, productId = productId, hasPermission = true),
            )
        }
        return started
    }

    private fun transitionTo(newState: HiCarSessionState, detail: String?) {
        state = newState
        notifyAllListeners { it.onStateChanged(newState, detail) }
    }

    private fun emitError(error: HiCarError) {
        state = HiCarSessionState.ERROR
        emitLog("error[${error.code}]: ${error.message}")
        notifyAllListeners { it.onStateChanged(HiCarSessionState.ERROR, error.message) }
        notifyAllListeners { it.onError(error) }
    }

    private fun emitLog(message: String) {
        notifyAllListeners { it.onDiagnosticLog(message) }
    }

    private inline fun notifyAllListeners(action: (HiCarSessionListener) -> Unit) {
        for (listener in listeners) {
            runCatching { action(listener) }
        }
    }
}
